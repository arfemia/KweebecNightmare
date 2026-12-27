package com.ziggfreed.kweebec.round;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.builtin.instances.config.InstanceWorldConfig;
import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.logger.sentry.SkipSentryException;
import com.hypixel.hytale.math.vector.Transform;
import com.hypixel.hytale.server.core.modules.entity.component.TransformComponent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import com.hypixel.hytale.server.core.universe.Universe;
import com.hypixel.hytale.server.core.universe.world.World;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.ziggfreed.common.health.HealthUtil;
import com.ziggfreed.common.instance.result.ResultKind;
import com.ziggfreed.common.util.ZigScheduler;
import com.ziggfreed.kweebec.KweebecNightmarePlugin;
import com.ziggfreed.kweebec.api.RoundCompletedEvent;
import com.ziggfreed.kweebec.atmosphere.MusicBedService;
import com.ziggfreed.kweebec.death.CocoonService;
import com.ziggfreed.kweebec.event.RoundEvents;
import com.ziggfreed.kweebec.feedback.HeartbeatService;
import com.ziggfreed.kweebec.feedback.RoundFeedback;
import com.ziggfreed.kweebec.feedback.ScareDirector;
import com.ziggfreed.kweebec.integration.KweebecNightmareAPI;

/**
 * The mutating authority over all rounds: spawn (Path A instance + teleport-in),
 * resolve (win/lose teardown), and voluntary exit. Public methods are safe to call
 * from any thread; world-bound work is dispatched via {@code world.execute}.
 *
 * <p>The engine has no party API, so this service owns party/role/lifecycle state
 * via {@link RoundRegistry}. It is MODE-AGNOSTIC: every mode-specific call (stand-up,
 * tick, resolve, teardown) routes through the {@link ModeRegistry} so a new mode is one
 * {@link RoundMode} + one registration, with no edit here.
 */
public final class RoundService {

    /** The pack hostile Kweebec role the Chase hunter uses (read by {@code ChaseRoundMode}). */
    public static final String HUNTER_ROLE = "KweebecNightmare_Blight";

    /** Delay between showing the result and ejecting players, so the banner is seen. */
    private static final long RESULT_HOLD_SECONDS = 6;

    private static final RoundService INSTANCE = new RoundService();

    @Nonnull
    public static RoundService getInstance() {
        return INSTANCE;
    }

    private final RoundRegistry registry = new RoundRegistry();
    private final RoundStateMachine stateMachine = new RoundStateMachine(this);
    private final CleanupTicker cleanupTicker = new CleanupTicker(this);

    /** Every instance this run has spawned a round from: a world of one of these names is a round's ground, never home. */
    private final Set<String> roundInstanceNames = ConcurrentHashMap.newKeySet();

    private RoundService() {
    }

    @Nonnull
    public RoundRegistry registry() {
        return registry;
    }

    public void startup() {
        stateMachine.start();
        cleanupTicker.start();
        KweebecNightmarePlugin.LOGGER.atInfo().log("[Kweebec] round service started.");
    }

    public void shutdown() {
        stateMachine.stop();
        cleanupTicker.stop();
        HeartbeatService.shutdown();
        ScareDirector.shutdown();
        InstanceLifecycle.shutdown();
    }

    // --- start ---

    /**
     * Start a round of any {@code mode} for a party (the initiator is included). Spawns a fresh instance
     * (the {@link ArenaResolver} picks the instance world) and teleports each member in. Returns the round
     * id, or a failed future on a validation error.
     *
     * <p>The preset id resolves through {@link KweebecNightmareAPI#resolveRuleSet}, composing all four
     * difficulty tiers ({@code defaults < pack < owner < runtime}). The resulting {@link RuleSet} is the
     * round's immutable runtime value object. Per-mode stand-up (mode state, actors, arena, teams, atmosphere)
     * happens in the mode's {@link RoundMode#onStart} from {@link #onInstanceReady}.
     */
    @Nonnull
    public CompletableFuture<String> startRound(@Nonnull UUID initiator,
                                                @Nonnull List<UUID> party,
                                                @Nullable String presetId,
                                                @Nonnull KweebecMode mode) {
        if (!ModeRegistry.has(mode)) {
            return CompletableFuture.failedFuture(new IllegalStateException("mode not built: " + mode.id()));
        }
        if (registry.isInRound(initiator)) {
            return CompletableFuture.failedFuture(new IllegalStateException("already in a round"));
        }
        PlayerRef initRef = Universe.get().getPlayer(initiator);
        if (initRef == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("initiator offline"));
        }
        World fromWorld = Universe.get().getWorld(initRef.getWorldUuid());
        if (fromWorld == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("initiator has no world"));
        }

        // Four-tier resolve: defaults < pack < owner (PresetConfig) < runtime (API).
        RuleSet ruleSet = KweebecNightmareAPI.resolveRuleSet(presetId);
        String roundId = UUID.randomUUID().toString();
        RoundInstance round = new RoundInstance(roundId, mode, ruleSet, System.currentTimeMillis());
        registry.add(round);

        // Bind every eligible member (online + not already in a round).
        for (UUID member : party) {
            if (registry.isInRound(member) && registry.forPlayer(member) != round) {
                continue;
            }
            if (Universe.get().getPlayer(member) == null) {
                continue;
            }
            round.addPlayer(member);
            registry.bindPlayer(member, roundId);
        }
        if (round.partySize() == 0) {
            registry.remove(roundId);
            return CompletableFuture.failedFuture(new IllegalStateException("no eligible players"));
        }

        // Resolve which instance world to spawn (and, for PvP, the chosen arena) BEFORE spawning it.
        ArenaResolver.Resolved arena = ArenaResolver.resolve(round);
        round.setArena(arena.arena());
        roundInstanceNames.add(arena.instanceName());

        CompletableFuture<String> result = new CompletableFuture<>();
        fromWorld.execute(() -> {
            try {
                Store<EntityStore> store = fromWorld.getEntityStore().getStore();
                Ref<EntityStore> ref = initRef.getReference();
                Transform returnPoint = captureReturn(store, ref);

                CompletableFuture<World> worldFuture =
                        InstanceLifecycle.spawnInstance(arena.instanceName(), fromWorld, returnPoint);

                // Teleport the initiator in immediately (same world thread), returning
                // them to where they were on exit.
                if (ref != null && ref.isValid()) {
                    // Snapshot + persist + strip the initiator's inventory before they enter
                    // (restored exactly on exit; persisted so a crash never eats gear).
                    RoundInventoryGuard.onEnter(initiator, store, ref, ruleSet.inventoryMode());
                    InstanceLifecycle.teleportIn(ref, store, worldFuture, returnPoint);
                }
                // Teleport the rest, each on their own current world thread.
                teleportParty(round, initiator, worldFuture);

                worldFuture.whenComplete((instWorld, err) -> {
                    if (err != null || instWorld == null) {
                        KweebecNightmarePlugin.LOGGER.atSevere().log(
                                "[Kweebec] spawnInstance failed: "
                                        + (err != null ? err.getMessage() : "null world"));
                        // The instance never came up; give every stripped player their gear back.
                        giveBackToAll(round);
                        registry.remove(roundId);
                        result.completeExceptionally(err != null ? err
                                : new IllegalStateException("null instance world"));
                        return;
                    }
                    onInstanceReady(round, instWorld);
                    result.complete(roundId);
                });
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atSevere().log("[Kweebec] startRound failed: " + t.getMessage());
                giveBackToAll(round);
                registry.remove(roundId);
                result.completeExceptionally(t);
            }
        });
        return result;
    }

    private void teleportParty(@Nonnull RoundInstance round, @Nonnull UUID initiator,
                               @Nonnull CompletableFuture<World> worldFuture) {
        for (UUID member : round.participants()) {
            if (member.equals(initiator)) {
                continue;
            }
            PlayerRef mref = Universe.get().getPlayer(member);
            if (mref == null) {
                dropMember(round, member);
                continue;
            }
            World mWorld = Universe.get().getWorld(mref.getWorldUuid());
            if (mWorld == null) {
                dropMember(round, member);
                continue;
            }
            mWorld.execute(() -> {
                try {
                    Store<EntityStore> ms = mWorld.getEntityStore().getStore();
                    Ref<EntityStore> mer = mref.getReference();
                    if (mer != null && mer.isValid()) {
                        // Each member returns to their OWN captured spot, not the initiator's.
                        Transform memberReturn = captureReturn(ms, mer);
                        // Snapshot + persist + strip this member's inventory before they enter.
                        RoundInventoryGuard.onEnter(member, ms, mer, round.ruleSet().inventoryMode());
                        InstanceLifecycle.teleportIn(mer, ms, worldFuture, memberReturn);
                    } else {
                        dropMember(round, member);
                    }
                } catch (Throwable t) {
                    KweebecNightmarePlugin.LOGGER.atWarning().log(
                            "[Kweebec] teleport member failed: " + t.getMessage());
                    dropMember(round, member);
                }
            });
        }
    }

    /**
     * A player is out of the round without having walked out of it (they never arrived, they disconnected, they
     * turned up at home): mark them left, free their binding and give back what the round holds, at once when they
     * are online at home, else when they next are. The one drop path, whichever mode or step noticed. Any thread.
     */
    public void dropMember(@Nonnull RoundInstance round, @Nonnull UUID member) {
        round.markLeft(member);
        round.removeHud(member);
        registry.unbindPlayer(member);
        giveBackAtHome(round, member);
    }

    private void onInstanceReady(@Nonnull RoundInstance round, @Nonnull World instWorld) {
        instWorld.execute(() -> {
            try {
                // The round may have been force-resolved/removed (e.g. /kweebec endall)
                // during the async instance load - dispose the orphan world and bail.
                if (round.isResolved() || registry.byId(round.roundId()) == null) {
                    InstanceLifecycle.removeWorldOffThread(instWorld);
                    return;
                }
                round.setWorld(instWorld);
                // Read back the instance world's actual generation seed (the hardcoded instance.bson Seed
                // was removed so each round auto-seeds from currentTimeMillis) and stamp it BEFORE the mode
                // stands up, so the layout / structures all vary off ONE coherent seed.
                round.setWorldSeed(instWorld.getWorldConfig().getSeed());
                Store<EntityStore> store = instWorld.getEntityStore().getStore();
                RoundMode mode = ModeRegistry.get(round.mode());
                if (mode == null) {
                    KweebecNightmarePlugin.LOGGER.atSevere().log(
                            "[Kweebec] no RoundMode for " + round.mode().id() + "; disposing instance.");
                    InstanceLifecycle.removeWorldOffThread(instWorld);
                    registry.remove(round.roundId());
                    return;
                }
                // Mode stand-up owns ALL mode-specific setup (state, actors, arena, atmosphere, teams,
                // markers, model swaps). Runs before the round goes ACTIVE so the first tick sees it.
                mode.onStart(round, instWorld, store);
                round.setState(InstanceState.ACTIVE);

                RoundEvents.fireRoundStarted(round.roundId(), round.mode().id(),
                        round.ruleSet().presetId(), round.participantList());

                KweebecNightmarePlugin.LOGGER.atInfo().log(
                        "[Kweebec] round " + round.roundId() + " active ("
                                + round.mode().id() + ", " + round.partySize() + "p, "
                                + round.ruleSet().presetId() + ").");
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atSevere().log(
                        "[Kweebec] onInstanceReady failed: " + t.getMessage());
            }
        });
    }

    // --- resolve (win/lose) ---

    /** End a round with an outcome. Idempotent (first call wins). Mode-agnostic: the scoring / results /
     *  titles are the mode's {@link RoundMode#onResolve}. */
    public void resolve(@Nonnull RoundInstance round, @Nonnull RoundCompletedEvent.Outcome outcome) {
        if (!round.claimResolution(outcome)) {
            return;
        }
        RoundMode mode = ModeRegistry.get(round.mode());
        boolean win = mode != null ? mode.isWin(outcome) : isWinFallback(outcome);
        round.setState(win ? InstanceState.WON : InstanceState.LOST);
        HeartbeatService.stop(round.roundId());
        MusicBedService.clear(round);

        int duration = round.durationSeconds();
        int difficultyScore = mode != null ? mode.difficultyScore(round.ruleSet()) : 0;
        int progress = mode != null ? mode.objectiveProgress(round) : 0;
        Integer winnerTeam = mode != null ? mode.winnerTeam(round, outcome) : null;
        List<UUID> participants = round.participantList();
        World world = round.world();
        ResultKind resultKind = resolveResultKind(outcome, win);
        List<UUID> instanceWinners = resolveWinners(round, win, winnerTeam, participants);

        KweebecNightmarePlugin.LOGGER.atInfo().log(
                "[Kweebec] round " + round.roundId() + " resolved: " + outcome
                        + " (" + duration + "s, progress " + progress + ").");

        if (world == null) {
            RoundEvents.fireRoundCompleted(round.roundId(), round.mode().id(), outcome,
                    participants, duration, progress, difficultyScore, winnerTeam);
            RoundEvents.fireInstanceCompleted(round.mode().id(), round.ruleSet().presetId(), difficultyScore,
                    duration, resultKind, participants, instanceWinners);
            if (mode != null) {
                mode.onResolve(round, outcome, duration, difficultyScore, null, null);
            }
            registry.remove(round.roundId());
            return;
        }

        world.execute(() -> {
            // Fire the native events on the world thread so listeners can hop safely.
            RoundEvents.fireRoundCompleted(round.roundId(), round.mode().id(), outcome,
                    participants, duration, progress, difficultyScore, winnerTeam);
            RoundEvents.fireInstanceCompleted(round.mode().id(), round.ruleSet().presetId(), difficultyScore,
                    duration, resultKind, participants, instanceWinners);
            Store<EntityStore> store = world.getEntityStore().getStore();
            if (mode != null) {
                mode.onResolve(round, outcome, duration, difficultyScore, world, store);
            }
            teardown(round, world);
        });

        ZigScheduler.schedule(
                () -> finalizeAndEject(round, world, win),
                RESULT_HOLD_SECONDS, TimeUnit.SECONDS);
    }

    private static boolean isWinFallback(@Nonnull RoundCompletedEvent.Outcome outcome) {
        return outcome == RoundCompletedEvent.Outcome.ESCAPED
                || outcome == RoundCompletedEvent.Outcome.SURVIVED;
    }

    /** Maps this mod's own {@code Outcome} onto the generic {@code ResultKind} the shared instance event
     *  carries: WIN on a mode win (co-op escape/survive, or a resolved PvP winning team), ABORT on a
     *  force-ended round, LOSS for everything else (caught, timed out, or a PvP draw). */
    @Nonnull
    private static ResultKind resolveResultKind(@Nonnull RoundCompletedEvent.Outcome outcome, boolean win) {
        if (outcome == RoundCompletedEvent.Outcome.ABORTED) {
            return ResultKind.ABORT;
        }
        return win ? ResultKind.WIN : ResultKind.LOSS;
    }

    /** Resolves the {@code winners} list for the generic shared instance event: empty on a loss/abort;
     *  on a PvP win, just the winning team's still-present members ({@code round.membersOfTeam}, filtered
     *  by the same {@code !hasLeftRound} rule {@code ClashRoundMode}/{@code DominationRoundMode} already
     *  apply for their own end-of-round titles); on a co-op win ({@code winnerTeam == null}), every
     *  participant, but ONLY when the round genuinely assigned no teams at all - a co-op round with an
     *  unresolved {@code winnerTeam} is not "everybody won", it is a mode that has not said who did. */
    @Nonnull
    private static List<UUID> resolveWinners(@Nonnull RoundInstance round, boolean win,
                                             @Nullable Integer winnerTeam, @Nonnull List<UUID> participants) {
        if (!win) {
            return List.of();
        }
        if (winnerTeam != null) {
            List<UUID> winners = new ArrayList<>();
            for (UUID member : round.membersOfTeam(winnerTeam)) {
                PlayerRoundState st = round.playerState(member);
                if (st != null && !st.hasLeftRound()) {
                    winners.add(member);
                }
            }
            return winners;
        }
        boolean anyTeamAssigned = participants.stream().anyMatch(p -> round.teamOf(p) != -1);
        return anyTeamAssigned ? List.of() : participants;
    }

    private void teardown(@Nonnull RoundInstance round, @Nonnull World world) {
        try {
            Store<EntityStore> store = world.getEntityStore().getStore();
            // Mode-specific teardown (Chase: hunter/boss/scare/markers; Clash: model restore + markers).
            RoundMode mode = ModeRegistry.get(round.mode());
            if (mode != null) {
                mode.onTeardown(round, world, store);
            }
            // Generic per-player HUD restore, for whoever still stands in this world.
            UUID worldUuid = world.getWorldConfig().getUuid();
            for (PlayerRoundState st : round.playerStates()) {
                Ref<EntityStore> ref = RoundModeSupport.presentRef(st.playerId(), worldUuid);
                if (ref != null && ref.isValid()) {
                    RoundFeedback.restoreHud(store, ref, round.hud(st.playerId()));
                }
                round.removeHud(st.playerId());
            }
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log("[Kweebec] teardown failed: " + t.getMessage());
        }
    }

    private void finalizeAndEject(@Nonnull RoundInstance round, @Nonnull World world, boolean fullHeal) {
        // The last player can leave during the result hold, and the emptied world is then already removed:
        // everyone is home, so what is left is to give back what is still held and drop the round's own entry.
        if (!runIn(world, () -> ejectAll(round, world, fullHeal))) {
            giveBackToAll(round);
            registry.remove(round.roundId());
        }
    }

    /** Hand {@code task} to {@code world}; false, with nothing run, when that world has stopped or is stopping. */
    private static boolean runIn(@Nonnull World world, @Nonnull Runnable task) {
        if (!world.isAlive()) {
            return false;
        }
        try {
            world.execute(task);
            return true;
        } catch (SkipSentryException stopped) {
            // The world stopped between the check and the hand-over (World.execute's refusal).
            return false;
        }
    }

    /** World-thread: send every player still in the round home, then queue the instance for removal. */
    private void ejectAll(@Nonnull RoundInstance round, @Nonnull World world, boolean fullHeal) {
        try {
            Store<EntityStore> store = world.getEntityStore().getStore();
            UUID worldUuid = world.getWorldConfig().getUuid();
            for (PlayerRoundState st : round.playerStates()) {
                // One player's failed exit never keeps the others in the instance.
                try {
                    Ref<EntityStore> ref = RoundModeSupport.presentRef(st.playerId(), worldUuid);
                    if (ref != null && ref.isValid()) {
                        reviveThenExit(round, world, store, ref, fullHeal);
                    } else {
                        giveBackAtHome(round, st.playerId());
                    }
                } catch (Throwable t) {
                    KweebecNightmarePlugin.LOGGER.atWarning().log(
                            "[Kweebec] eject failed for " + st.playerId() + ": " + t.getMessage());
                }
            }
            round.setState(InstanceState.EVICTING);
            // Flag the instance for removal-when-empty; the cleanup ticker is the backstop.
            InstanceLifecycle.safeRemove(world);
        } catch (Throwable t) {
            KweebecNightmarePlugin.LOGGER.atWarning().log("[Kweebec] eject failed: " + t.getMessage());
        }
    }

    /** Ticks for the in-instance revive to fully apply before the cross-world exit (see {@link #reviveThenExit}). */
    private static final long REVIVE_SETTLE_MS = 500;

    /**
     * Restore a dead player to ALIVE (remove their {@link DeathComponent} via the engine
     * respawn path) and THEN teleport them out of the instance, so a cocooned
     * (dead-in-place) player never arrives in the overworld with a lingering death state -
     * which the engine PlayerAddedSystem turns into a respawn/death menu.
     *
     * <p>CRITICAL: the revive (health/stat reset, effect + UI clear) is NOT synchronous - it is
     * driven by the engine's {@code RespawnSystems} firing on {@link DeathComponent} REMOVAL,
     * which {@code DeathComponent.respawn} only SCHEDULES ({@code respawnPlayer} returns an
     * already-completed future). Those systems run over the next instance-world ticks. Exiting
     * cross-world immediately interrupts them, so the {@code DeathComponent} rides along and the
     * player arrives still dead until relog. So for a dead player we let the revive settle in the
     * instance ({@link #REVIVE_SETTLE_MS}) BEFORE the exit. An already-alive player exits immediately.
     *
     * <p>Runs on the instance world thread; the exit re-hops via {@code world.execute}.
     */
    private void reviveThenExit(@Nonnull RoundInstance round, @Nonnull World world, @Nonnull Store<EntityStore> store,
                               @Nonnull Ref<EntityStore> ref, boolean fullHeal) {
        // Capture the UUID now: the cross-world exit invalidates this ref, so the
        // post-exit heal must re-resolve the player by UUID in the overworld.
        UUID uuid = null;
        boolean dead = false;
        try {
            PlayerRef pr = store.getComponent(ref, PlayerRef.getComponentType());
            if (pr != null) {
                uuid = pr.getUuid();
            }
            dead = store.getComponent(ref, DeathComponent.getComponentType()) != null;
        } catch (Throwable ignored) {
            // best effort
        }
        final UUID playerId = uuid;
        final boolean wasDead = dead;
        try {
            DeathComponent.respawn(store, ref).whenComplete((v, err) -> {
                if (err != null) {
                    KweebecNightmarePlugin.LOGGER.atWarning().log(
                            "[Kweebec] revive-before-exit respawn failed: " + err.getMessage());
                }
                if (wasDead) {
                    ZigScheduler.schedule(
                            () -> exitFromInstance(round, world, ref, playerId, fullHeal),
                            REVIVE_SETTLE_MS, TimeUnit.MILLISECONDS);
                } else {
                    exitFromInstance(round, world, ref, playerId, fullHeal);
                }
            });
        } catch (Throwable t) {
            // Last-resort: if the respawn call itself throws, still get the player out.
            KweebecNightmarePlugin.LOGGER.atWarning().log(
                    "[Kweebec] reviveThenExit failed, exiting directly: " + t.getMessage());
            if (ref.isValid()) {
                InstanceLifecycle.exit(ref, store)
                        .whenComplete((v2, e2) -> scheduleOverworldResync(round, playerId, fullHeal));
            }
        }
    }

    /** Cross-world exit on the instance world thread, then resync (and, on a win, full-heal) once back in the overworld. */
    private void exitFromInstance(@Nonnull RoundInstance round, @Nonnull World world,
                                  @Nonnull Ref<EntityStore> ref, @Nullable UUID playerId, boolean fullHeal) {
        world.execute(() -> {
            try {
                Store<EntityStore> ws = world.getEntityStore().getStore();
                if (ref.isValid()) {
                    InstanceLifecycle.exit(ref, ws)
                            .whenComplete((v2, e2) -> scheduleOverworldResync(round, playerId, fullHeal));
                }
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] exit-after-revive failed: " + t.getMessage());
            }
        });
    }

    /**
     * After a player has fully returned to the overworld, clear any stale {@code PendingTeleport} left over
     * from the death respawn's same-world teleport, then clear the cocoon root + give back what the round
     * borrowed ({@link #giveBack}; on a round WIN, {@code fullHeal}, with full health). A player who is not
     * home yet, or already in another round, is left alone: what is held waits for their next ready world.
     * Best-effort; never throws.
     */
    private void scheduleOverworldResync(@Nonnull RoundInstance round, @Nullable UUID uuid, boolean fullHeal) {
        if (uuid == null) {
            return;
        }
        ZigScheduler.schedule(() -> {
            try {
                PlayerRef back = Universe.get().getPlayer(uuid);
                if (back == null) {
                    return;
                }
                World w = Universe.get().getWorld(back.getWorldUuid());
                if (w == null) {
                    return;
                }
                w.execute(() -> {
                    Ref<EntityStore> r = back.getReference();
                    if (r != null && r.isValid() && isHome(round, uuid, w)) {
                        Store<EntityStore> ws = w.getEntityStore().getStore();
                        PlayerResync.clearPendingTeleport(r, ws);
                        // Clear the cocoon root + any round effect HERE (in the overworld) so the removal syncs.
                        CocoonService.clearEffects(r, ws);
                        giveBack(round, w, ws, r, uuid, fullHeal);
                    }
                });
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atFine().log(
                        "[Kweebec] clear-pending-teleport after exit failed: " + t.getMessage());
            }
        }, 500, TimeUnit.MILLISECONDS);
    }

    // --- giving back what a round borrowed ---

    /** After the gear is back on, how long the player's maxima get to follow it (the engine's next stat pass). */
    private static final long STATS_SETTLE_MS = 1000;

    /**
     * World-thread, at home: put the player's gear back on, then, once their maxima have followed it, raise their
     * stats to the shares they went in with, or to full health on a win. What was given back is no longer held, so a
     * second call changes nothing; a player gone before the second step still has their shares held for the next
     * {@link #onPlayerReady}.
     */
    private void giveBack(@Nullable RoundInstance round, @Nonnull World world, @Nonnull Store<EntityStore> store,
                          @Nonnull Ref<EntityStore> ref, @Nonnull UUID uuid, boolean fullHeal) {
        RoundInventoryGuard.giveGearBack(store, ref, uuid);
        ZigScheduler.schedule(() -> {
            Ref<EntityStore> now = RoundModeSupport.presentRef(uuid, world.getWorldConfig().getUuid());
            if (now == null || !now.isValid() || !isHome(round, uuid, world)) {
                return;
            }
            Store<EntityStore> ws = world.getEntityStore().getStore();
            RoundInventoryGuard.giveStatsBack(ws, now, uuid);
            if (fullHeal) {
                // The survivor of a win comes home whole, however they went in.
                HealthUtil.fullHeal(ws, now);
            }
        }, STATS_SETTLE_MS, TimeUnit.MILLISECONDS, world);
    }

    /**
     * Give back what is held for a player who left {@code round} without its own exit sending them home. A no-op
     * with nothing held, for a player who is offline (their next {@link #onPlayerReady} does it), and for one not
     * home. Any thread.
     */
    private void giveBackAtHome(@Nullable RoundInstance round, @Nonnull UUID uuid) {
        if (!RoundInventoryGuard.holds(uuid)) {
            return;
        }
        PlayerRef pr = Universe.get().getPlayer(uuid);
        World world = pr == null ? null : Universe.get().getWorld(pr.getWorldUuid());
        if (world == null) {
            return;
        }
        runIn(world, () -> {
            Ref<EntityStore> ref = pr.getReference();
            if (ref != null && ref.isValid() && isHome(round, uuid, world)) {
                giveBack(round, world, world.getEntityStore().getStore(), ref, uuid, false);
            }
        });
    }

    private void giveBackToAll(@Nonnull RoundInstance round) {
        for (UUID member : round.participantList()) {
            giveBackAtHome(round, member);
        }
    }

    /**
     * Whether a player in {@code world}, on their way out of {@code round} ({@code null} for none), may have their
     * things back there: not on any round's ground, which saves no player and is deleted with what they carry, and
     * not bound to another round, which holds them for its own exit.
     */
    private boolean isHome(@Nullable RoundInstance round, @Nonnull UUID uuid, @Nonnull World world) {
        RoundInstance bound = registry.forPlayer(uuid);
        return (bound == null || bound == round) && !isRoundGround(world);
    }

    private boolean isRoundGround(@Nonnull World world) {
        InstanceWorldConfig instance = InstanceWorldConfig.get(world.getWorldConfig());
        String name = instance == null ? null : instance.getInstanceName();
        return name != null && roundInstanceNames.contains(name);
    }

    /**
     * World-thread: a player is ready in {@code world}. On a round's ground nothing happens. Anywhere else they are
     * home: one still bound to a round that is up has left it (a rejoin lands at home, never back inside), so it
     * lets them go; and whatever is held is given back. A round still loading keeps its members, who stand at home
     * until it is ready.
     */
    void onPlayerReady(@Nonnull UUID uuid, @Nonnull World world) {
        if (isRoundGround(world)) {
            return;
        }
        RoundInstance bound = registry.forPlayer(uuid);
        if (bound == null) {
            giveBackAtHome(null, uuid);
        } else if (bound.world() != null) {
            dropMember(bound, uuid);
        }
    }

    // --- voluntary exit ---

    /** A player leaves their current round (and is teleported back out). */
    public void exit(@Nonnull UUID uuid) {
        RoundInstance round = registry.forPlayer(uuid);
        if (round == null) {
            return;
        }
        round.markLeft(uuid);
        registry.unbindPlayer(uuid);
        World world = round.world();
        PlayerRef pr = Universe.get().getPlayer(uuid);
        if (world == null || pr == null) {
            return;
        }
        boolean handed = runIn(world, () -> {
            try {
                Store<EntityStore> store = world.getEntityStore().getStore();
                Ref<EntityStore> ref = RoundModeSupport.presentRef(uuid, world.getWorldConfig().getUuid());
                // The handle goes with the HUD, so a revive that throws leaves no tick pushing to a dropped HUD.
                Object hud = round.hud(uuid);
                round.removeHud(uuid);
                if (ref != null && ref.isValid()) {
                    RoundFeedback.restoreHud(store, ref, hud);
                    // A swapped model is restored by the PlayerReady catch-all when this player reaches the
                    // overworld (the robust path covering exit / disconnect / relog / crash); not here.
                    // A voluntary leave is not a win, so no full-heal on return.
                    reviveThenExit(round, world, store, ref, false);
                } else {
                    giveBackAtHome(round, uuid);
                }
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log("[Kweebec] exit failed: " + t.getMessage());
            }
        });
        if (!handed) {
            giveBackAtHome(round, uuid);
        }
    }

    /**
     * Last-resort recovery for a round whose per-tick loop is PERSISTENTLY throwing (the state-machine
     * watchdog calls this). Such a round can never reach {@link ChaseMode#tick}'s outcome resolution, so a
     * cocooned (dead-in-place) player would stay frozen under the infinite {@code DisableAll} cocoon
     * forever. This frees every player WITHOUT touching {@link RoundCompletedEvent.Outcome} - which may
     * itself be the unloadable class behind the failure - by routing each through the normal voluntary
     * {@link #exit} path (revive -> cross-world exit -> overworld resync clears the cocoon), then tearing
     * the round down. It deliberately skips scoring + the {@code RoundCompleted} event (a wedged round has
     * no trustworthy outcome). Flips the round out of {@code ACTIVE} and drops it from the registry so the
     * state machine stops ticking it.
     */
    void forceAbort(@Nonnull RoundInstance round) {
        KweebecNightmarePlugin.LOGGER.atSevere().log(
                "[Kweebec] force-aborting wedged round " + round.roundId()
                        + " (tick persistently failing); freeing its players.");
        round.setState(InstanceState.EVICTING);
        HeartbeatService.stop(round.roundId());
        MusicBedService.clear(round);
        World world = round.world();
        // Mode actor + scheduler teardown (despawn hunters/boss, stop whispers, drop markers). All
        // Outcome-free; best-effort so a failure here never blocks freeing the players below.
        if (world != null) {
            try {
                RoundMode mode = ModeRegistry.get(round.mode());
                if (mode != null) {
                    mode.onTeardown(round, world, world.getEntityStore().getStore());
                }
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] force-abort teardown failed for " + round.roundId() + ": " + t.getMessage());
            }
        }
        // Free every bound player on the standard exit path (clears the cocoon on overworld return).
        for (UUID id : round.participantList()) {
            try {
                exit(id);
            } catch (Throwable t) {
                KweebecNightmarePlugin.LOGGER.atWarning().log(
                        "[Kweebec] force-abort exit failed for " + id + ": " + t.getMessage());
            }
        }
        // Flag the instance for removal-when-empty (players leave via exit above); drop the round so the
        // state machine no longer sees it.
        if (world != null) {
            InstanceLifecycle.safeRemove(world);
        }
        registry.remove(round.roundId());
    }

    /** Admin force-end of every live round. Returns how many were ended. */
    public int endAll() {
        int n = 0;
        for (RoundInstance round : registry.all()) {
            if (!round.isResolved()) {
                resolve(round, RoundCompletedEvent.Outcome.ABORTED);
                n++;
            }
        }
        return n;
    }

    @Nonnull
    private static Transform captureReturn(@Nonnull Store<EntityStore> store, @Nullable Ref<EntityStore> ref) {
        try {
            if (ref != null && ref.isValid()) {
                TransformComponent tc = store.getComponent(ref, TransformComponent.getComponentType());
                if (tc != null) {
                    return tc.getTransform().clone();
                }
            }
        } catch (Throwable ignored) {
            // fall through to origin
        }
        return new Transform();
    }
}
