package com.ziggfreed.kweebec.arena;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nonnull;

import org.joml.Vector3d;
import org.joml.Vector3i;

import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.component.query.Query;
import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.modules.entity.component.FromPrefabInstance;
import com.hypixel.hytale.server.core.modules.entity.component.PersistentDisplayName;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.ziggfreed.kweebec.mode.chase.ChaseState;
import com.ziggfreed.kweebec.round.RoundInstance;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * Efficiently reconciles the SURFACE shrine count for a Chase round: it detects how many shrine-host
 * prefabs the {@code KweebecNightmare_Grove} biome actually scattered (and where), then runtime-places
 * ONLY the missing ones, spaced out, so every round has at least {@link ArenaLayout#SURFACE_WORLDGEN_SHRINES}
 * reachable, well-distributed surface shrines, none of them cut into another building. The cave shafts are
 * chosen in the same step, clear of the same hosts ({@link #planCaves}).
 *
 * <p><b>Why this exists.</b> Surface shrines are random {@code Mesh2D} biome scatter (no count or spacing
 * guarantee). Rather than blindly over-provision, we DETECT the real placements and top up the deficit.
 *
 * <p><b>How detection stays super-efficient.</b> Each shrine-host prefab bakes ONE hidden MARKER entity
 * at the shrine (a {@link PersistentDisplayName} carrying the {@link #MARKER_SENTINEL} raw text; see the
 * {@code Shrine_*} prefab {@code entities} arrays). Worldgen tags every baked entity with
 * {@link FromPrefabInstance}, which stays on it for life (its sibling {@code FromWorldGen} is stripped as the
 * entity joins the store, so no query ever finds it). A SINGLE {@code store.forEachChunk} query over
 * {@code Query.and(FromPrefabInstance, PersistentDisplayName)} - filtered to the sentinel - yields every
 * shrine position in O(matching entities), no block scan.
 *
 * <p><b>The one catch (handled here): queries see only entities whose chunk SECTION is awake</b>. A generated
 * column keeps its baked entities parked in its sections until each section is asked for, and the Chase
 * instance unloads ground no player is near ({@code IsUnloadingChunks:true}). So we first bring in and wake
 * the play core ({@link #DETECT_RADIUS}) through {@link ColumnLoads} (generates if missing), then query on the
 * world thread once the load settles. A timeout backstops a slow/hung load; the summary line then reads
 * {@code ground=incomplete}.
 *
 * <p><b>Degrade-to-deterministic safety.</b> If detection finds nothing (load slow, marker missing), the
 * deficit equals the full target and we paste all of them at spaced anchors. A position is published only for
 * a paste that landed; a host prefab that does not load, or ground that does not come in, is logged and leaves
 * the round that many shrines short. Best-effort throughout: every failure path logs and continues.
 *
 * <p>Threading: the force-load is async; all entity/chunk reads and prefab pastes run on the world thread
 * (via {@link World#execute}). Mutates {@link ChaseState} (world-thread only) to publish the resolved
 * positions, then plants the initial Moonbloom supply clustered at them.
 */
public final class ShrinePlacement {

    /**
     * The {@link PersistentDisplayName} raw-text sentinel baked into each shrine-host prefab's marker
     * entity. MUST stay in sync with the {@code PersistentDisplayName.DisplayName.RawText} authored in the
     * {@code entities} array of every {@code Shrine_*} prefab the biome scatters. Distinct from the houses' patrol-marker names so the query filters those out.
     */
    static final String MARKER_SENTINEL = "kn_shrine_marker";

    /** The gameplay-core radius (blocks) we force-load + detect within. Shrines beyond it are left to worldgen. */
    private static final double DETECT_RADIUS = 70.0;
    private static final double DETECT_RADIUS_SQ = DETECT_RADIUS * DETECT_RADIUS;

    /**
     * How far (blocks) a worldgen host reaches from its marker, sized to the largest, {@code Shrine_Crypt_Large}:
     * the marker does not say which host it stands in, and too much room costs nothing.
     */
    static final double HOST_REACH = 14.0;

    /** How far {@link #TOPUP_HOST_PREFAB} reaches from its anchor. */
    static final double TOPUP_REACH = 6.0;

    /** Room kept beyond that between two topped-up shrines, so the party has to move between them. */
    private static final double TOPUP_SPREAD = 5.0;

    /** How far a cave shaft reaches from its anchor. */
    private static final double SHAFT_REACH = 3.0;

    /**
     * The rings (blocks from spawn) a top-up is tried on, the shrine ring first. The outermost still leaves a host's
     * reach and its own inside the awake core, so every building it could touch has been seen.
     */
    private static final double[] TOPUP_RINGS = {ArenaLayout.SHRINE_RING_RADIUS, 32.0, 38.0, 44.0, 49.0};

    /** The fewest spots tried on each ring. */
    private static final int RING_SPOTS = 32;

    /** Backstop so a slow/hung force-load never blocks the round: detect on whatever loaded after this. */
    private static final long FORCE_LOAD_TIMEOUT_SEC = 8L;

    /**
     * The host prefab pasted to top up a missing surface shrine (carries the baked furnace). Names the FILE
     * inside the {@code Shrine_Crypt_01} folder: the biome's props take the folder, a runtime load does not.
     */
    private static final String TOPUP_HOST_PREFAB = "KweebecNightmare/Shrine_Crypt_01/Shrine_Crypt_01";

    private ShrinePlacement() {
    }

    /**
     * Kick off detect -> top-up -> publish -> plant-Moonbloom for a round. Safe to call from any thread:
     * force-loads the play core asynchronously, then hops to the world thread for the query + pastes.
     */
    public static void detectAndTopUp(@Nonnull RoundInstance round, @Nonnull World world) {
        // A load that cannot start, fails or times out still detects, on whatever is already loaded.
        ColumnLoads.settled(world, "shrine", coreColumns(), FORCE_LOAD_TIMEOUT_SEC)
                .thenAcceptAsync(loaded -> detectAndPlace(round, world, loaded), world)
                .whenComplete(ColumnLoads.logFailure("shrine"));
    }

    /** Every chunk column overlapping the play core: the ground the detection query must see loaded. */
    @Nonnull
    private static ChunkColumns coreColumns() {
        return ChunkColumns.covering(ArenaLayout.SPAWN.x(), ArenaLayout.SPAWN.z(), (int) Math.ceil(DETECT_RADIUS));
    }

    /**
     * World-thread: query the baked shrine markers and paste the deficit, then {@link #publish} once every
     * paste has landed or failed. {@code coreLoaded} is whether the whole play core was awake for the query.
     */
    private static void detectAndPlace(@Nonnull RoundInstance round, @Nonnull World world, boolean coreLoaded) {
        if (round.isOver()) {
            return;
        }
        ChaseState chase = round.chaseState();
        if (chase == null) {
            return;
        }
        try {
            List<Vector3i> found = detectMarkers(world);
            List<Footprint> taken = new ArrayList<>();
            for (Vector3i host : found) {
                taken.add(footprintOf(host));
            }
            // The caves are chosen here, not at round start, so a shaft is carved clear of the hosts where it can be.
            List<Anchor> caves = planCaves(taken, round.ruleSet().caveShrineCount(), round.worldSeed());
            chase.setCaves(caves);
            CompletableFuture.runAsync(() -> ArenaBuilder.carveCaves(round, world));
            // A host outside the core is left to worldgen, and one a shaft still has to cut into may lose its
            // furnace, so neither counts as a shrine.
            List<Vector3i> detected = new ArrayList<>();
            for (Vector3i host : found) {
                Footprint footprint = footprintOf(host);
                if (inCore(host) && caves.stream().allMatch(cave -> footprint.clears(cave.x(), cave.z(), SHAFT_REACH))) {
                    detected.add(host);
                }
            }
            int target = ArenaLayout.SURFACE_WORLDGEN_SHRINES;
            int deficit = Math.max(0, target - detected.size());
            List<Anchor> anchors = List.of();
            List<CompletableFuture<Vector3i>> pastes = new ArrayList<>();
            if (deficit > 0) {
                IPrefabBuffer host = ArenaBuilder.load(TOPUP_HOST_PREFAB);
                if (host == null) {
                    SafeLog.warn("[Kweebec] surface shrine top-up skipped, its prefab did not load: " + deficit
                            + " of " + target + " shrines missing, round=" + round.roundId());
                } else {
                    // The ruins the arena pastes stand outside the shrine ring, where an outer spot could meet one.
                    for (StructureCatalog.Placement ruin
                            : StructureCatalog.select(round.worldSeed(), ExclusionMask.defaultMask())) {
                        taken.add(new Footprint(ruin.x(), ruin.z(), StructureCatalog.FOOTPRINT_RADIUS));
                    }
                    anchors = planTopUp(taken, deficit, round.worldSeed());
                    if (anchors.size() < deficit) {
                        SafeLog.warn("[Kweebec] surface shrine top-up found room for " + anchors.size() + " of "
                                + deficit + " missing shrines, round=" + round.roundId());
                    }
                    for (Anchor a : anchors) {
                        // Floor-snapped and forced, every cell written as worldgen writes the same host: an
                        // unforced paste leaves the furnace out wherever a slope or a trunk fills its cells.
                        pastes.add(ArenaBuilder.paste(world, host, a, true, true));
                    }
                }
            }
            List<Anchor> planned = anchors;
            CompletableFuture.allOf(pastes.toArray(new CompletableFuture<?>[0]))
                    .thenRunAsync(() -> publish(round, world, chase, detected, planned, pastes, coreLoaded), world)
                    .whenComplete(ColumnLoads.logFailure("shrine top-up"));
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] shrine detect/top-up failed: " + t.getMessage());
        }
    }

    /**
     * World-thread, once every top-up paste has settled: publish the detected shrines and the top-ups that
     * landed, then plant the initial Moonbloom supply around them. A top-up that did not land is not
     * published, so no Moonbloom marks its empty spot; with nothing published at all, the planter falls back
     * to the authored {@link ArenaLayout#WORLDGEN_SHRINE_XZ} spots.
     */
    private static void publish(@Nonnull RoundInstance round, @Nonnull World world, @Nonnull ChaseState chase,
                                @Nonnull List<Vector3i> detected, @Nonnull List<Anchor> planned,
                                @Nonnull List<CompletableFuture<Vector3i>> pastes, boolean coreLoaded) {
        if (round.isOver()) {
            return;
        }
        List<Vector3i> resolved = new ArrayList<>(detected);
        for (int i = 0; i < planned.size(); i++) {
            Vector3i landed = pastes.get(i).join();
            if (landed != null) {
                // One above the anchor, where the host's own marker stands (a paste carries no entities).
                resolved.add(new Vector3i(landed.x(), landed.y() + 1, landed.z()));
            }
        }
        int target = ArenaLayout.SURFACE_WORLDGEN_SHRINES;
        int toppedUp = resolved.size() - detected.size();
        chase.setSurfaceShrinePositions(resolved);
        SafeLog.info("[Kweebec] surface shrines: detected=" + detected.size() + " target=" + target
                + " toppedUp=" + toppedUp + " ground=" + (coreLoaded ? "ready" : "incomplete")
                + " round=" + round.roundId());
        if (toppedUp < planned.size()) {
            SafeLog.warn("[Kweebec] surface shrine top-up: " + (planned.size() - toppedUp) + " of "
                    + planned.size() + " pastes did not land, round=" + round.roundId());
        }

        // Positions are known: plant the initial Moonbloom supply clustered at the REAL shrines, plus
        // the initial supply of any ENABLED grove throwable (Gust/Mire; dormant by default).
        ArenaBuilder.plantMoonbloom(round, world, round.ruleSet().moonbloomPerShrine(),
                round.ruleSet().moonbloomScatter(), 0L);
        ArenaBuilder.plantGroveThrowables(round, world, 0L, false);
    }

    /** Whether a host stands near enough to count as one of the round's shrines. */
    private static boolean inCore(@Nonnull Vector3i marker) {
        double dx = marker.x() + 0.5 - ArenaLayout.SPAWN.x();
        double dz = marker.z() + 0.5 - ArenaLayout.SPAWN.z();
        return dx * dx + dz * dz <= DETECT_RADIUS_SQ;
    }

    /** The ground a detected host covers, round its marker's block. */
    @Nonnull
    private static Footprint footprintOf(@Nonnull Vector3i marker) {
        return new Footprint(marker.x() + 0.5, marker.z() + 0.5, HOST_REACH);
    }

    /** {@link #queryMarkers}, or none when the query fails: the round still gets its caves and its top-ups. */
    @Nonnull
    private static List<Vector3i> detectMarkers(@Nonnull World world) {
        try {
            return queryMarkers(world);
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] shrine marker query failed: " + t.getMessage());
            return List.of();
        }
    }

    /** One ECS query for every baked shrine marker awake, the play core's and any just outside it; their positions. */
    @Nonnull
    private static List<Vector3i> queryMarkers(@Nonnull World world) {
        List<Vector3i> found = new ArrayList<>();
        Store<EntityStore> store = world.getEntityStore().getStore();
        Query<EntityStore> query = Query.and(
                FromPrefabInstance.getComponentType(), PersistentDisplayName.getComponentType());
        store.forEachChunk(query, (chunk, buffer) -> {
            int n = chunk.size();
            for (int i = 0; i < n; i++) {
                PersistentDisplayName name = chunk.getComponent(i, PersistentDisplayName.getComponentType());
                if (name == null) {
                    continue;
                }
                Message msg = name.getDisplayName();
                if (msg == null || !MARKER_SENTINEL.equals(msg.getRawText())) {
                    continue;
                }
                TransformComponent transform = chunk.getComponent(i, TransformComponent.getComponentType());
                if (transform == null) {
                    continue;
                }
                Vector3d p = transform.getPosition();
                found.add(new Vector3i((int) Math.floor(p.x()), (int) Math.floor(p.y()), (int) Math.floor(p.z())));
            }
        });
        return found;
    }

    /**
     * Pick {@code count} spots for the missing shrines: on the shrine ring where it has room, else on the next ring
     * out, always clear of the gameplay beats ({@link ExclusionMask#shrinePlacementMask()}), of every building in
     * {@code taken} and of each other. A spot that would cut into a building is never taken; the outer rings are
     * what keeps the count. Pure (engine-free) math, so it is unit-testable.
     */
    @Nonnull
    static List<Anchor> planTopUp(@Nonnull List<Footprint> taken, int count, long seed) {
        ExclusionMask mask = ExclusionMask.shrinePlacementMask();
        List<Footprint> avoid = new ArrayList<>(taken);
        List<Anchor> chosen = new ArrayList<>(count);
        for (double radius : TOPUP_RINGS) {
            for (Anchor cand : ArenaLayout.shrineAnchors(Math.max(RING_SPOTS, count * 3), seed, radius)) {
                if (chosen.size() >= count) {
                    return chosen;
                }
                if (mask.isClear(cand.x(), cand.z(), TOPUP_REACH) && clearOf(avoid, cand, TOPUP_REACH)) {
                    chosen.add(cand);
                    avoid.add(new Footprint(cand.x(), cand.z(), TOPUP_REACH + TOPUP_SPREAD));
                }
            }
        }
        return chosen;
    }

    /**
     * The round's {@code count} cave shafts, in the seed's order, the spots clear of every building in {@code taken}
     * first: a shaft carves whatever stands on it. One that is not clear is taken only when too few are.
     */
    @Nonnull
    static List<Anchor> planCaves(@Nonnull List<Footprint> taken, int count, long seed) {
        List<Anchor> chosen = new ArrayList<>();
        List<Anchor> cutting = new ArrayList<>();
        for (Anchor cave : ArenaLayout.caveShrineAnchors(Integer.MAX_VALUE, seed)) {
            (clearOf(taken, cave, SHAFT_REACH) ? chosen : cutting).add(cave);
        }
        chosen.addAll(cutting);
        return new ArrayList<>(chosen.subList(0, Math.max(0, Math.min(count, chosen.size()))));
    }

    /** Whether a building at {@code at}, reaching {@code reach} blocks, stands clear of all of {@code taken}. */
    private static boolean clearOf(@Nonnull List<Footprint> taken, @Nonnull Anchor at, double reach) {
        for (Footprint footprint : taken) {
            if (!footprint.clears(at.x(), at.z(), reach)) {
                return false;
            }
        }
        return true;
    }

    /** The ground one building covers: a square {@code reach} blocks either way of its centre, however it is turned. */
    record Footprint(double x, double z, double reach) {

        /** Whether a square of {@code otherReach} round {@code (otherX, otherZ)} leaves at least a block between. */
        boolean clears(double otherX, double otherZ, double otherReach) {
            return Math.max(Math.abs(otherX - x), Math.abs(otherZ - z)) >= reach + otherReach + 1.0;
        }
    }
}
