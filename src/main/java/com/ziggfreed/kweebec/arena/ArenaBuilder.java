package com.ziggfreed.kweebec.arena;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.IntBinaryOperator;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import org.joml.Vector3i;

import com.hypixel.hytale.common.util.ExceptionUtil;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.asset.type.blocktype.config.Rotation;
import com.hypixel.hytale.server.core.prefab.PrefabStore;
import com.hypixel.hytale.server.core.prefab.selection.buffer.PrefabBufferUtil;
import com.hypixel.hytale.server.core.prefab.selection.buffer.impl.IPrefabBuffer;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.ziggfreed.common.util.ZigScheduler;
import com.ziggfreed.common.world.BlockTypeLists;
import com.ziggfreed.common.world.SurfaceProbe;
import com.ziggfreed.kweebec.KweebecNightmarePlugin;
import com.ziggfreed.kweebec.asset.GroveThrowableAsset;
import com.ziggfreed.kweebec.asset.GroveThrowableConfig;
import com.ziggfreed.kweebec.mode.chase.ChaseState;
import com.ziggfreed.kweebec.round.RoundInstance;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * Stamps the authored horror beats (shrine pillars, the Heartwood Gate, the exit)
 * onto the procedurally-generated grove via {@code PrefabUtil.paste} at the
 * {@link ArenaLayout} anchors. Best-effort: prefab resolution does blocking I/O
 * off the world thread, then each paste hops onto the world thread. Missing
 * prefabs are logged and skipped - the round is fully playable off the anchors
 * regardless (the geometry is a visual layer, never a logic dependency).
 *
 * <p>Verification note: that a JSON-content instance generates a floor and that
 * {@code PrefabUtil.paste} renders faithfully into a fresh instance are both on
 * the in-game handoff checklist.
 */
public final class ArenaBuilder {

    /**
     * The co-op extraction platform (the reworked exit) the survivor group holds together to escape: a vanilla
     * Frost Elemental Circle medallion copied into the pack (see {@code tools/build_extraction_pad.py}), an
     * 11x11 standable basalt-and-blue-crystal ring with a raised center, anchored so its walkable plane
     * floor-snaps flush to the surface at {@link ArenaLayout#ESCAPE}. Replaces the old 3x3 orange-light pad.
     */
    private static final String EXIT_PREFAB = "KweebecNightmare/Extraction_Pad";
    /**
     * The corruption-repainted Kweebec well pasted as the grove's village-ruin CENTERPIECE (the hybrid
     * "ruined village in a dead forest" identity). Offset SOUTH of spawn (+z) so it never traps a
     * spawning player and stays clear of the gate corridor (-z). Cycle-3 swaps the old healthy-green
     * {@code Npc/Kweebec/Oak/Well} for the committed {@code KweebecNightmare/Corrupted_Well} (the
     * build-time block-swap repaint) so the centerpiece reads as blight. Pasted ONCE (not in the
     * objective re-paste loop) so it never stacks on its own pasted top the way a re-probed cave shaft
     * would.
     */
    private static final String CENTERPIECE_PREFAB = "KweebecNightmare/Corrupted_Well";
    private static final double CENTERPIECE_Z_OFFSET = 10.0;
    /**
     * The underground cave-shrine descent prefab(s): a carved shaft + lit chamber + the baked cave shrine
     * furnace deep at the chamber, force-carved into the solid grove by {@link #pasteCaveShaft} (which
     * ignores the anchor Y and surface-snaps the prefab top, so a deeper descent just carves deeper).
     * Currently the facing-independent spiral staircase; indexed by cave so more styles can be alternated.
     *
     * <p>The multi-level underground DUNGEON ({@code Shrine_Dungeon_Underground_01}) that briefly lived here
     * was MOVED to the WORLDGEN biome scatter: a {@code Type:Prefab} prop (KweebecNightmare_Grove,
     * {@code KN_ShrineDungeon}) writes its {@code Empty} descent cells at generation time, carving the shaft
     * straight out of the rock with no runtime force-paste and no worldgen race. It is no longer cave-carved
     * here.
     */
    private static final String[] SHAFT_PREFABS = {
            "KweebecNightmare/Relight_Shaft",  // spiral staircase (the runtime force-carved cave style)
    };
    /**
     * The Warden's spawn markers, stamped as BLOCKS at {@link ArenaLayout#GATE}: one
     * {@code KweebecNightmare_Warden_Spawner} the Warden rises from and four
     * {@code KweebecNightmare_Blight_Spawner} its adds rise from, each a block whose
     * {@code SpawnMarkerBlock} component keeps a live manual-trigger spawn marker standing over it. The
     * native encounter script the round stands up at the same anchor fires them ({@code TriggerSpawners}
     * measures its range from the encounter entity, so the five blocks sit within a few blocks of it, all
     * inside the encounter's own chunk, which the framework keeps ticking while the fight is open). Stamped
     * at arena build rather than at the escape beat: a manual marker never spawns on its own, so an early
     * stamp costs nothing and the markers have long synthesized by the time the fight asks for them. Rides
     * the objective re-paste loop because a marker block clobbered by chunk generation would mean a fight
     * with nothing to raise.
     */
    private static final String WARDEN_SPAWNERS_PREFAB = "KweebecNightmare/Warden_Spawners";

    /** The single Moonbloom plant prefab (one harvestable glowing-mushroom block, floor-snapped per paste). */
    private static final String MOONBLOOM_PREFAB = "KweebecNightmare/Moonbloom";
    /** Min / max scatter radius (blocks) from spawn for grove-scattered Moonbloom (inside the r112 edge cliff, clear of the r6 spawn courtyard). */
    private static final double MOONBLOOM_SCATTER_MIN_R = 12.0;
    private static final double MOONBLOOM_SCATTER_MAX_R = 90.0;

    /**
     * Engine {@code BlockTypeList} ids whose blocks are SURFACE DECORATION the worldgen scatters ON TOP of
     * the terrain (the grove's dead trees - trunks/branches/leaves - plus ground scatter: grass, bushes,
     * sticks, mushrooms), NOT the real ground. The {@link SurfaceProbe} skips them so every runtime paste
     * floor-snaps to the genuine surface UNDER the canopy instead of anchoring on a tree trunk or a leaf
     * block (the cave shaft / spiral / ladder were landing on foliage). Worldgen's own height snap never
     * hit this because it runs against the terrain buffer BEFORE the tree/prop phase; the runtime probe
     * runs after, so it must scan past the decoration. Asset-driven: the lists are vanilla data resolved
     * via {@link BlockTypeLists#keys(String...)}, so new tree/scatter blocks are skipped automatically.
     */
    private static final String[] SURFACE_DECORATION_LISTS = {"TreeWoodAndLeaves", "AllScatter"};

    // The decorative dead/blighted grove TREES are now scattered by the worldgen biome itself
    // (KweebecNightmare_Grove Props[] - a Type:Prefab prop over native Poisoned / Ash_twisted /
    // Petrified_Dead / Dry_Dead / Ash_Dead prefabs, floor-snapped by the biome scanner), per the
    // design's "trees from worldgen, not manual paste". The old runtime foliage ring is gone: it cost
    // a synchronous world-thread paste stall at round start and contended with the worldgen chunk
    // race, both of which the biome scatter avoids. ArenaBuilder now stamps ONLY the gameplay beats.

    private ArenaBuilder() {
    }

    /**
     * The foliage-skip block-key set ({@link #SURFACE_DECORATION_LISTS}, resolved + cached via
     * {@link BlockTypeLists}): the worldgen-scattered trees and ground scatter a runtime surface probe must
     * scan PAST to reach the genuine ground under the grove canopy. The ONE authority any runtime
     * spawn/paste shares (the arena pastes, the hunter spawn, and the Warden encounter's rise point) so a
     * placement never anchors on a tree trunk or a leaf. World-thread / post-asset-load (the engine lists
     * resolve lazily).
     */
    @Nonnull
    public static Set<String> surfaceDecorationKeys() {
        return BlockTypeLists.keys(SURFACE_DECORATION_LISTS);
    }

    /**
     * Resolve + paste the arena prefabs. Safe to call from the instance world
     * thread; the blocking prefab I/O runs on a background thread first.
     */
    /** Seconds after the initial paste to re-stamp the objective prefabs, beating the worldgen race. */
    private static final long[] OBJECTIVE_REPASTE_DELAYS_SEC = {4L, 9L};

    public static void build(@Nonnull RoundInstance round, @Nonnull World world) {
        ChaseState chase = round.chaseState();
        if (chase == null) {
            return;
        }
        // Immediate pass: the gameplay objective beats + the village-ruin centerpiece + the seeded
        // corrupted-structure ruins (all pasted once). Ambient grove trees are scattered by the
        // worldgen biome (KweebecNightmare_Grove Props[]); these are the GAMEPLAY-anchored ruins.
        CompletableFuture.runAsync(() -> {
            pasteWardenSpawners(world);
            pasteCenterpiece(world);
            pasteStructures(round, world);
        });
        // Re-stamp the OBJECTIVES a couple of times during PREP. On a busy relaunch the first paste
        // can be overwritten by chunk generation still filling those chunks (the objectives paste
        // before their chunks finish; the later foliage already survives). Pastes are idempotent
        // (fixed anchors + seeded RNG), so a re-paste is a safe no-op once the prefab has stuck.
        for (long delay : OBJECTIVE_REPASTE_DELAYS_SEC) {
            ZigScheduler.schedule(() -> {
                World w = round.world();
                // A round that is over, or whose world has gone under it, needs no more passes.
                if (!round.isOver() && w != null && w.isAlive()) {
                    CompletableFuture.runAsync(() -> {
                        carveCaves(round, w);
                        pasteWardenSpawners(w);
                    });
                }
            }, delay, TimeUnit.SECONDS);
        }
        // Detect the WORLDGEN-scattered surface shrines, top up ONLY the missing ones (spaced),
        // carve the cave shafts clear of them, publish their real positions onto ChaseState, and THEN plant
        // the initial Moonbloom supply
        // clustered at those real shrines. Self-sequences off a force-load of the play core (so it runs
        // after chunk-gen has placed the shrine hosts); see ShrinePlacement. Best-effort: if detection
        // finds nothing it pastes the full target at spaced anchors, and a paste that does not land is
        // logged and not published. With no position published at all, Moonbloom falls back to the
        // authored WORLDGEN_SHRINE_XZ spots, where no shrine need stand.
        ShrinePlacement.detectAndTopUp(round, world);
    }

    /**
     * Stamp Moonbloom plants into the grove (the canonical cluster planter): a thin delegate over the
     * generalized {@link #plantClusters} with the Moonbloom prefab. {@code perShrine} rings EACH surface
     * shrine (the guaranteed cleanse supply); {@code scatter} seeds grove positions (the exploration
     * supply); reused for the initial supply and each mid-match respawn wave.
     */
    public static void plantMoonbloom(@Nonnull RoundInstance round, @Nonnull World world,
                                      int perShrine, int scatter, long seedSalt) {
        plantClusters(round, world, MOONBLOOM_PREFAB, perShrine, scatter, seedSalt);
    }

    /**
     * GENERALIZED cluster planter (the Moonbloom planter, parameterized on the plant-cluster prefab): paste
     * {@code perShrine} of {@code prefabKey} on the open ground round EACH surface shrine ({@link #ringShrine}) plus {@code scatter} at
     * seed-deterministic grove positions. ONE core so Moonbloom, the data-driven grove throwables, and (via
     * {@link #plantClusterRing}) the boss-phase Emberbloom all share it. Best-effort: the blocking prefab
     * load runs off-thread, then each plant floor-snaps + pastes on the world thread (a missing prefab or
     * unplantable column is skipped). Safe to call from any thread; {@code seedSalt} varies the scatter per
     * wave (and per prefab, so two throwables do not stack on the same scattered tile).
     */
    public static void plantClusters(@Nonnull RoundInstance round, @Nonnull World world,
                                     @Nonnull String prefabKey, int perShrine, int scatter, long seedSalt) {
        if (perShrine <= 0 && scatter <= 0) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                IPrefabBuffer buffer = load(prefabKey);
                if (buffer == null) {
                    return; // load() already WARNs the missing key
                }
                // Cluster the guaranteed supply at the REAL surface shrines resolved by ShrinePlacement
                // (worldgen-detected hosts + any runtime top-up). Falls back to the authored
                // WORLDGEN_SHRINE_XZ guesses while no position is published: detection has not finished,
                // or it found no shrine and no top-up landed.
                if (perShrine > 0) {
                    ChaseState chase = round.chaseState();
                    if (chase != null && !chase.surfaceShrinePositions().isEmpty()) {
                        for (Vector3i s : chase.surfaceShrinePositions()) {
                            ringShrine(world, buffer, s.x(), s.y(), s.z(), perShrine);
                        }
                    } else {
                        for (double[] xz : ArenaLayout.WORLDGEN_SHRINE_XZ) {
                            ringShrine(world, buffer, (int) Math.floor(xz[0]), null, (int) Math.floor(xz[1]), perShrine);
                        }
                    }
                }
                // Scatter across the grove, deterministic off the round seed + the per-wave/per-prefab salt.
                if (scatter > 0) {
                    Random rng = new Random(round.worldSeed() ^ (0x4D6F6F6EL + seedSalt + prefabKey.hashCode()));
                    for (int i = 0; i < scatter; i++) {
                        double r = MOONBLOOM_SCATTER_MIN_R
                                + rng.nextDouble() * (MOONBLOOM_SCATTER_MAX_R - MOONBLOOM_SCATTER_MIN_R);
                        double theta = rng.nextDouble() * 2.0 * Math.PI;
                        double px = ArenaLayout.SPAWN.x() + r * Math.sin(theta);
                        double pz = ArenaLayout.SPAWN.z() + r * Math.cos(theta);
                        paste(world, buffer, new Anchor(px, ArenaLayout.STAND_Y, pz, 0f), false, false);
                    }
                }
                SafeLog.info("[Kweebec] planted clusters (prefab=" + prefabKey + ", perShrine=" + perShrine
                        + ", scatter=" + scatter + ", wave=" + seedSalt + ") in " + round.roundId());
            } catch (Throwable t) {
                SafeLog.warn("[Kweebec] cluster planting failed (" + prefabKey + "): " + t.getMessage());
            }
        });
    }

    /**
     * Paste {@code count} plants around the shrine at block {@code (x, z)}, each on ground a player can walk to
     * ({@link FlowerSpots}), once the ground the search reads is in memory. {@code markerY} is the shrine marker's
     * block Y, or {@code null} for a guessed spot where no shrine need stand, whose own surface then stands in.
     */
    private static void ringShrine(@Nonnull World world, @Nonnull IPrefabBuffer buffer,
                                   int x, @Nullable Integer markerY, int z, int count) {
        ColumnLoads.settled(world, "shrine flowers", x, z, FlowerSpots.REACH, PASTE_FORCE_LOAD_TIMEOUT_SEC)
                .thenAcceptAsync(loaded -> {
                    if (!loaded) {
                        if (world.isAlive()) {
                            SafeLog.warn("[Kweebec] no flowers round the shrine at (" + x + "," + z
                                    + "): its ground did not load within " + PASTE_FORCE_LOAD_TIMEOUT_SEC + "s");
                        }
                        return;
                    }
                    Set<String> decoration = surfaceDecorationKeys();
                    IntBinaryOperator topAt = (bx, bz) ->
                            SurfaceProbe.topSolidY(world, bx, bz, Integer.MIN_VALUE, decoration);
                    int level = markerY != null ? markerY : topAt.applyAsInt(x, z) + 1;
                    for (int[] spot : FlowerSpots.around(x, level, z, count, topAt)) {
                        paste(world, buffer, new Anchor(spot[0], ArenaLayout.STAND_Y, spot[1], 0f), false, false);
                    }
                }, world).whenComplete(ColumnLoads.logFailure("shrine flowers"));
    }

    /**
     * Paste {@code count} of {@code prefabKey} in a ring of {@code radius} blocks around {@code (cx, cz)},
     * each floor-snapped to the local surface - the boss-phase Emberbloom cluster placer
     * ({@code boss/BossEncounter} rings these around the Warden as each phase begins). Best-effort +
     * thread-safe like {@link #plantClusters} (blocking load off-thread, each paste hops to the world thread).
     */
    public static void plantClusterRing(@Nonnull World world, @Nonnull String prefabKey,
                                        double cx, double cz, double radius, int count) {
        plantClusterRing(world, prefabKey, cx, cz, radius, count, 0.0);
    }

    /**
     * {@link #plantClusterRing(World, String, double, double, double, int)} rotated by {@code angleOffset}
     * radians, so a caller placing successive rings around the SAME point (the boss-phase Emberbloom respawn
     * waves) can offset each wave's slots and land on FRESH tiles instead of stacking the new ring exactly
     * atop the previous one. A {@code 0} offset is the canonical unrotated ring.
     */
    public static void plantClusterRing(@Nonnull World world, @Nonnull String prefabKey,
                                        double cx, double cz, double radius, int count, double angleOffset) {
        if (count <= 0) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                IPrefabBuffer buffer = load(prefabKey);
                if (buffer == null) {
                    return;
                }
                for (int i = 0; i < count; i++) {
                    double theta = angleOffset + 2.0 * Math.PI * i / count;
                    double px = cx + radius * Math.sin(theta);
                    double pz = cz + radius * Math.cos(theta);
                    paste(world, buffer, new Anchor(px, ArenaLayout.STAND_Y, pz, 0f), false, false);
                }
            } catch (Throwable t) {
                SafeLog.warn("[Kweebec] cluster-ring planting failed (" + prefabKey + "): " + t.getMessage());
            }
        });
    }

    /**
     * Paste one {@code prefabKey} plant-cluster at EACH explicit XZ point (the PvP pickup anchors), each
     * floor-snapped to the local surface. The Clash / Domination periodic-pickup placer; same best-effort +
     * thread-safe idiom as {@link #plantClusters} (blocking load off-thread, each paste hops to the world
     * thread). No-op for an empty list / missing prefab.
     */
    public static void plantAtPoints(@Nonnull World world, @Nonnull String prefabKey,
                                     @Nonnull List<double[]> pointsXz) {
        if (pointsXz.isEmpty()) {
            return;
        }
        CompletableFuture.runAsync(() -> {
            try {
                IPrefabBuffer buffer = load(prefabKey);
                if (buffer == null) {
                    return;
                }
                for (double[] xz : pointsXz) {
                    paste(world, buffer, new Anchor(xz[0], ArenaLayout.STAND_Y, xz[1], 0f), false, false);
                }
            } catch (Throwable t) {
                SafeLog.warn("[Kweebec] plantAtPoints failed (" + prefabKey + "): " + t.getMessage());
            }
        });
    }

    /**
     * Distribute every ENABLED + placeable {@link GroveThrowableConfig} entry (the data-driven utility
     * glow-throwables - Gust/Mire + any pack-authored variant), each gated by its {@code MinCorruptionTier}
     * against the round's current corruption tier. Called for the initial supply (from {@code ShrinePlacement}
     * once shrine positions resolve, {@code wavesOnly=false}) and each Moonbloom respawn wave (from
     * {@code ChaseMode}, {@code wavesOnly=true} so only {@code RespawnWithWaves} entries regrow). A no-op when
     * nothing is enabled (the shipped default), so the gather loop ships dormant. World-thread caller OK.
     */
    public static void plantGroveThrowables(@Nonnull RoundInstance round, @Nonnull World world,
                                            long seedSalt, boolean wavesOnly) {
        ChaseState chase = round.chaseState();
        int tier = chase != null ? chase.corruptionTier() : 0;
        for (GroveThrowableAsset gt : GroveThrowableConfig.getInstance().placeable()) {
            if (wavesOnly && !gt.respawnWithWaves()) {
                continue;
            }
            if (tier < gt.minCorruptionTier()) {
                continue;
            }
            String prefabKey = gt.prefabKey();
            if (prefabKey == null || prefabKey.isBlank()) {
                continue;
            }
            plantClusters(round, world, prefabKey, gt.perShrineCount(), gt.scatterCount(), seedSalt);
        }
    }

    /**
     * Resolve + carve the underground cave-shrine shafts, where {@link ShrinePlacement} chose to put them once it
     * knew which hosts the grove holds (nothing until then). Reads prefab files, so never on a world thread. The
     * exit platform is deliberately NOT pasted here - it is revealed only at the gate-open beat
     * via {@link #pasteExit(World)} (so it does not stand at the escape from the very start of the round).
     */
    static void carveCaves(@Nonnull RoundInstance round, @Nonnull World world) {
        ChaseState chase = round.chaseState();
        List<Anchor> caves = chase == null ? null : chase.caves();
        if (caves == null || caves.isEmpty()) {
            return;
        }
        try {
            IPrefabBuffer[] shafts = new IPrefabBuffer[SHAFT_PREFABS.length];
            for (int i = 0; i < SHAFT_PREFABS.length; i++) {
                shafts[i] = load(SHAFT_PREFABS[i]);
            }

            // SURFACE shrines are WORLDGEN-placed (the furnace baked into copied vanilla host prefabs by the
            // KweebecNightmare_Grove biome shrine-host List props) and discovered via their interaction -
            // ArenaBuilder no longer rings them. ArenaBuilder still CARVES the cave shrines (force-paste into
            // solid terrain so the descent is reachable); their furnace is BAKED into the shaft prefab too
            // (no runtime block placement, no cyan beam). Both kinds are discovered by ChaseState.shrineForBlock
            // when a survivor offers Moonbloom at the furnace, so neither needs a pre-tracked position here.
            for (int caveIndex = 0; caveIndex < caves.size(); caveIndex++) {
                IPrefabBuffer shaft = shafts[caveIndex % shafts.length];
                if (shaft != null) {
                    pasteCaveShaft(world, shaft, caves.get(caveIndex), caveIndex, chase);
                }
            }
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log(
                    "[Kweebec] cave shaft carving failed: " + t.getMessage());
        }
    }

    /**
     * Stamp the Warden's spawn-marker blocks at the gate ({@link #WARDEN_SPAWNERS_PREFAB}), floor-snapped to
     * the surface at the anchor and {@code force}d so the five cells are written whatever the worldgen put
     * there (a bramble on a tree cell is still a bramble). Idempotent: re-stamping the same blocks on the
     * same cells is how the re-paste loop beats a chunk-generation clobber. A missing prefab is logged; the
     * fight then has nothing to raise and its own no-show beat opens the gate, so the round still ends.
     */
    private static void pasteWardenSpawners(@Nonnull World world) {
        IPrefabBuffer spawners = load(WARDEN_SPAWNERS_PREFAB);
        if (spawners != null) {
            paste(world, spawners, ArenaLayout.GATE, true, true);
        }
    }

    /** Chunk radius (chunks) force-loaded around {@code ESCAPE} before the exit reveal, and its timeout. */
    private static final int EXIT_CHUNK_RADIUS = 1;
    private static final long EXIT_FORCE_LOAD_TIMEOUT_SEC = 8L;

    /**
     * Reveal the exit platform - called from {@code ChaseMode.openGate} when every shrine is lit, so it
     * appears only at the climactic gate-open beat (it never stands at the escape from round start).
     *
     * <p>By gate-open the party is at the LAST SHRINE, not the escape, so the {@link ArenaLayout#ESCAPE}
     * chunk may be UNLOADED (the instance unloads chunks) and a bare paste would silently no-op (the
     * symptom: "the prefab did not spawn but the exit still worked"). So we FORCE-LOAD the chunks around
     * ESCAPE first, the platform's whole footprint, through {@link ColumnLoads}, then paste once they
     * settle. The paste asks for its own ground again, so a first load that timed out gets a second wait;
     * when the ground is still missing after that, nothing is pasted and a WARN says so. The paste is {@code force=true} so the prefab's Empty "carve" cells dig the recess for a lowered platform
     * (a {@code force=false} paste ignores Empty and would bury a lowered circle under the terrain). The
     * win is the pure-anchor co-op hold, so a missing/failed prefab only costs the visual, never the win.
     */
    public static void pasteExit(@Nonnull World world) {
        ColumnLoads.settled(world, "exit",
                        ChunkColumns.around(ArenaLayout.ESCAPE.x(), ArenaLayout.ESCAPE.z(), EXIT_CHUNK_RADIUS),
                        EXIT_FORCE_LOAD_TIMEOUT_SEC)
                .thenRunAsync(() -> doPasteExit(world)); // off the world thread: it reads the prefab file
    }

    private static void doPasteExit(@Nonnull World world) {
        try {
            IPrefabBuffer exit = load(EXIT_PREFAB);
            if (exit != null) {
                // force=true: write every cell incl. the Empty carve cells so a lowered platform digs a
                // clean recess instead of burying under the terrain.
                paste(world, exit, ArenaLayout.ESCAPE, true, true);
            } else {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] exit reveal: prefab '" + EXIT_PREFAB + "' not found");
            }
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log(
                    "[Kweebec] exit reveal paste failed: " + t.getMessage());
        }
    }

    /**
     * Paste the village-ruin centerpiece ONCE (never re-pasted), surface-snapped and offset south of
     * spawn. Purely decorative: a missing prefab is logged + skipped, and an occasional worldgen-race
     * clobber only costs the cosmetic - the round plays regardless.
     */
    private static void pasteCenterpiece(@Nonnull World world) {
        try {
            IPrefabBuffer centerpiece = load(CENTERPIECE_PREFAB);
            if (centerpiece != null) {
                paste(world, centerpiece, new Anchor(ArenaLayout.SPAWN.x(),
                        ArenaLayout.STAND_Y, ArenaLayout.SPAWN.z() + CENTERPIECE_Z_OFFSET, 0f));
            }
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log(
                    "[Kweebec] centerpiece paste failed: " + t.getMessage());
        }
    }

    /**
     * Paste the seeded corrupted-structure ruins ONCE (never re-pasted, like the centerpiece - these
     * are decorative cover / chokepoints / beacons / landmarks, never a logic dependency). Best-effort:
     * a missing prefab or a worldgen-race clobber only costs the cosmetic; the round plays regardless.
     *
     * <p>Deterministic per round: uses the per-round world seed ({@code round.worldSeed()}, the same
     * coherent source as the terrain and the seeded shrine layout), asks {@link StructureCatalog} for the
     * seed-shuffled subset whose footprint clears the shared {@link ExclusionMask}, and floor-snaps each via the existing
     * {@code paste(...)} surface path ({@code force=false}, like the centerpiece). Each structure's
     * FACING is varied by the same seed (one of the four cardinal {@link Rotation}s) so the chosen set
     * AND orientation differ per round.
     */
    private static void pasteStructures(@Nonnull RoundInstance round, @Nonnull World world) {
        try {
            // The per-round world seed: the SAME coherent source as the terrain and the seeded shrine
            // layout (ChaseState), so the structure subset + facing match this round's terrain. Set by
            // RoundService.onInstanceReady from the instance world's getWorldConfig().getSeed().
            long seed = round.worldSeed();
            ExclusionMask mask = ExclusionMask.defaultMask();
            List<StructureCatalog.Placement> placements = StructureCatalog.select(seed, mask);
            if (placements.isEmpty()) {
                SafeLog.info("[Kweebec] no corrupted structures selected for round " + round.roundId());
                return;
            }
            // A second RNG off the same seed drives the per-placement facing, independent of the
            // selection shuffle so adding/removing candidates does not rotate the kept ones.
            Random facingRng = new Random(seed * 0x9E3779B97F4A7C15L);
            for (StructureCatalog.Placement p : placements) {
                IPrefabBuffer buffer = load(p.prefabKey());
                if (buffer == null) {
                    // load() already WARNs the missing key; skip best-effort.
                    continue;
                }
                Rotation yaw = Rotation.NORMAL[facingRng.nextInt(Rotation.NORMAL.length)];
                SafeLog.info("[Kweebec] placing corrupted structure '" + p.prefabKey() + "' ("
                        + p.role() + ") at (" + p.x() + "," + p.z() + ") yaw=" + yaw);
                // Surface-decoration paste: floor-snapped, force=false (only adds blocks), facing varied.
                Anchor at = new Anchor(p.x(), ArenaLayout.STAND_Y, p.z(), 0f);
                paste(world, buffer, at, true, false, yaw);
            }
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] corrupted structure placement failed: " + t.getMessage());
        }
    }

    @Nullable
    static IPrefabBuffer load(@Nonnull String key) {
        try {
            // findAssetPrefabPath does Files.exists on the literal key, so the
            // extension-less key never matches '<name>.prefab.json'. Mirror the
            // vanilla resolver (PastePrefabEffect.resolveDirectPrefabPath): try
            // the key, then fall back to key + ".prefab.json".
            Path path = PrefabStore.get().findAssetPrefabPath(key);
            if (path == null && !key.endsWith(".prefab.json")) {
                path = PrefabStore.get().findAssetPrefabPath(key + ".prefab.json");
            }
            if (path == null) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] prefab '" + key + "' NOT FOUND (no Server/Prefabs/" + key
                                + ".prefab.json in any loaded pack)");
                return null;
            }
            IPrefabBuffer buffer = PrefabBufferUtil.getCached(path);
            KweebecNightmarePlugin.LOGGER.atInfo().log(
                    "[Kweebec] prefab '" + key + "' resolved -> " + path);
            return buffer;
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log(
                    "[Kweebec] prefab '" + key + "' load failed: " + ExceptionUtil.combineMessages(t, " <- "));
            return null;
        }
    }

    private static void paste(@Nonnull World world, @Nonnull IPrefabBuffer buffer, @Nonnull Anchor at) {
        paste(world, buffer, at, true, false);
    }

    /**
     * {@link #paste(World, IPrefabBuffer, Anchor, boolean, boolean, Rotation)}, unrotated. The answer is
     * where the prefab's anchor landed, null when nothing was written.
     */
    @Nonnull
    static CompletableFuture<Vector3i> paste(@Nonnull World world, @Nonnull IPrefabBuffer buffer,
                                            @Nonnull Anchor at, boolean verbose, boolean force) {
        return paste(world, buffer, at, verbose, force, Rotation.None);
    }

    /** Seconds a paste waits for the ground under it to load before it gives up and writes nothing. */
    private static final long PASTE_FORCE_LOAD_TIMEOUT_SEC = 15L;

    /**
     * Paste an authored beat (shrine / exit / gate / structure) at an anchor, FLOOR-SNAPPED to the real
     * generated surface, rotated by {@code rotation} (one of the four cardinal {@link Rotation}s).
     * {@code verbose} INFO-logs the placement; a FAILURE always WARNs.
     *
     * <p>Placement: prefab buffer coords are stored ANCHOR-RELATIVE (the authored anchor sits at stored
     * (0,0,0)), and {@code PrefabUtil.paste} places stored (0,0,0) exactly at {@code position}. The
     * grove is now natural rolling terrain (the flat play disc is gone), so a hardcoded Y would float
     * or bury every beat; instead we probe the LOCAL top-solid Y with {@link SurfaceProbe} on the world
     * thread, once the ground under the whole prefab has been force-loaded ({@link ColumnLoads}), and land
     * the anchor there. A probe that finds no ground there degrades to the anchor's authored floor block
     * ({@code at.y - 1}).
     *
     * @return completes on the world thread: the block the anchor landed on (the ground's own top block) when the
     *         prefab was written, {@code null} when its ground did not come in (the engine drops a paste's cells there without a word, so none is tried)
     *         or the paste threw
     */
    @Nonnull
    private static CompletableFuture<Vector3i> paste(@Nonnull World world, @Nonnull IPrefabBuffer buffer,
                                                    @Nonnull Anchor at, boolean verbose, boolean force,
                                                    @Nonnull Rotation rotation) {
        int x = (int) Math.floor(at.x());
        int z = (int) Math.floor(at.z());
        int fallbackTop = (int) Math.floor(at.y() - 1.0);
        // Most pastes land where no player stands (fixed anchors at round start, grove-wide scatter on a
        // timer), and both the probe and the paste touch only sections in memory, so load the ground first.
        return ColumnLoads.settled(world, "prefab paste", x, z, footprintRadius(buffer),
                PASTE_FORCE_LOAD_TIMEOUT_SEC).thenApplyAsync(loaded -> {
            if (!loaded) {
                if (world.isAlive()) {
                    KweebecNightmarePlugin.LOGGER.atWarning().log("[Kweebec] prefab not pasted at (" + x + "," + z
                            + "): its ground did not load within " + PASTE_FORCE_LOAD_TIMEOUT_SEC + "s");
                }
                return null;
            }
            try {
                int topY = SurfaceProbe.topSolidY(world, x, z, fallbackTop,
                        BlockTypeLists.keys(SURFACE_DECORATION_LISTS));
                Vector3i pos = new Vector3i(x, topY, z);
                Store<EntityStore> store = world.getEntityStore().getStore();
                PrefabUtilPaste.paste(buffer, world, pos, store, force, rotation);
                if (verbose) {
                    KweebecNightmarePlugin.LOGGER.atInfo().log(
                            "[Kweebec] prefab pasted at " + pos + " (surface-snapped, rot=" + rotation + ")");
                }
                return pos;
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] prefab paste failed at (" + x + "," + z + "): " + t.getMessage());
                return null;
            }
        }, world);
    }

    /** The farthest a prefab reaches from its anchor on either horizontal axis, whichever way it is turned. */
    private static int footprintRadius(@Nonnull IPrefabBuffer buffer) {
        return Math.max(Math.max(Math.abs(buffer.getMinX()), Math.abs(buffer.getMaxX())),
                Math.max(Math.abs(buffer.getMinZ()), Math.abs(buffer.getMaxZ())));
    }

    /**
     * Seconds a cave shaft pass waits for its ground to load. A pass whose ground is still missing carves
     * nothing, and a cave never carved leaves its shrine unreachable, while the wait costs nothing (the
     * shaft is not needed until a survivor walks to it).
     */
    private static final long CAVE_FORCE_LOAD_TIMEOUT_SEC = 15L;

    /**
     * Carve one underground shrine's descent shaft + chamber into the solid grove, floor-snapped to the
     * rolling surface: once the ground under the whole shaft is in memory ({@link ColumnLoads}: the probe and
     * the carve touch only loaded sections, and no player need stand there at round start), probe the LOCAL top-solid Y and
     * force-paste the shaft top there (so the entrance meets the surface). The shrine FURNACE is BAKED into
     * the shaft prefab at the chamber (no runtime block placement, no cyan beam) and discovered via its
     * interaction when a survivor descends and offers Moonbloom. Idempotent across the +4s/+9s re-carve: the
     * resolved surface Y is remembered per cave ({@code ChaseState.caveCarveY}) so a re-paste reuses it
     * instead of re-probing the already-carved surface (which would stack a second shaft). It is remembered
     * only from a probe over loaded ground, so it is the real surface: a pass whose load did not complete
     * carves nothing, remembers nothing and leaves the cave to the next pass. On a probe miss over loaded
     * ground it falls back to the flat-disc floor.
     */
    private static void pasteCaveShaft(@Nonnull World world, @Nonnull IPrefabBuffer shaft,
                                       @Nonnull Anchor a, int caveIndex, @Nonnull ChaseState chase) {
        int x = (int) Math.floor(a.x());
        int z = (int) Math.floor(a.z());
        int fallbackTop = (int) Math.floor(ArenaLayout.FLOOR_Y);
        ColumnLoads.settled(world, "cave shaft", x, z, footprintRadius(shaft),
                CAVE_FORCE_LOAD_TIMEOUT_SEC).thenAcceptAsync(loaded -> {
            if (!loaded) {
                if (world.isAlive()) {
                    KweebecNightmarePlugin.LOGGER.atWarning().log("[Kweebec] cave shaft ground at (" + x + "," + z
                            + ") did not load within " + CAVE_FORCE_LOAD_TIMEOUT_SEC + "s; this pass carves nothing");
                }
                return;
            }
            try {
                Integer stored = chase.caveCarveY(caveIndex);
                int topY;
                if (stored != null) {
                    topY = stored;
                } else {
                    topY = SurfaceProbe.topSolidY(world, x, z, fallbackTop,
                            BlockTypeLists.keys(SURFACE_DECORATION_LISTS));
                    chase.setCaveCarveY(caveIndex, topY);
                }
                Vector3i pos = new Vector3i(x, topY, z);
                Store<EntityStore> store = world.getEntityStore().getStore();
                // force=true so the shaft's Empty cells UNCONDITIONALLY carve the rock (PrefabUtil setBlock
                // path) - the descend-and-return shrine MUST be reachable or allShrinesLit() never fires.
                PrefabUtilPaste.paste(shaft, world, pos, store, true);
                KweebecNightmarePlugin.LOGGER.atInfo().log("[Kweebec] cave shaft carved at " + pos);
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] cave shaft carve failed at (" + x + "," + z + "): " + t.getMessage());
            }
        }, world);
    }

    /** Tiny indirection so the verified paste signature lives in one place. */
    private static final class PrefabUtilPaste {
        private static final Random RNG = new Random(0xC0C0L);

        /** Unrotated paste (the cave-shaft / facing-independent path). */
        static void paste(@Nonnull IPrefabBuffer buffer, @Nonnull World world,
                          @Nonnull Vector3i pos, @Nonnull Store<EntityStore> store, boolean force) {
            paste(buffer, world, pos, store, force, Rotation.None);
        }

        /**
         * @param force    {@code true} routes the paste through {@code chunk.setBlock} (UNCONDITIONAL -
         *                 writes every cell incl. {@code Empty}, so the prefab can CARVE solid terrain);
         *                 {@code false} uses {@code placeBlock} (respects placement rules, for surface
         *                 decoration that only adds blocks).
         * @param rotation the cardinal yaw the prefab is rotated by before pasting.
         */
        static void paste(@Nonnull IPrefabBuffer buffer, @Nonnull World world,
                          @Nonnull Vector3i pos, @Nonnull Store<EntityStore> store, boolean force,
                          @Nonnull Rotation rotation) {
            // NO_ENTITIES always: the engine's default is to paste a prefab's baked entities, and
            // five shrine prefabs carry NPC_Path_Marker entities that would spawn (and duplicate on
            // the +4s/+9s re-stamp passes). Arena pastes place BLOCKS only; markers are detected
            // from worldgen, never spawned by us.
            int pasteFlags = com.hypixel.hytale.server.core.util.PrefabUtil.Flags.NO_ENTITIES
                    | (force ? com.hypixel.hytale.server.core.util.PrefabUtil.Flags.FORCE
                            : com.hypixel.hytale.server.core.util.PrefabUtil.Flags.NONE);
            com.hypixel.hytale.server.core.util.PrefabUtil.paste(
                    buffer, world, pos, rotation, RNG, pasteFlags,
                    com.hypixel.hytale.server.core.universe.world.SetBlockSettings.NONE, store);
        }
    }
}
