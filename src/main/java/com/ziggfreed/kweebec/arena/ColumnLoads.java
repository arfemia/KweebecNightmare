package com.ziggfreed.kweebec.arena;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import javax.annotation.Nonnull;

import com.hypixel.hytale.logger.sentry.SkipSentryException;
import com.hypixel.hytale.server.core.universe.world.World;
import com.ziggfreed.kweebec.KweebecNightmarePlugin;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * The one way this mod reads ground no player need be near: bring in and wake the chunk sections of the
 * columns the read touches, then act once the load settles. Ziggfreed Common's {@code SurfaceProbe} and
 * {@code SpawnPlacement} read only chunk sections already in memory, so over ground that is not they answer the
 * caller's fallback height; a prefab paste writes nothing into a section that is not in memory, and an entity
 * query misses the entities parked in it. A paste at a fixed anchor, a spawn at the den or the gate, and a wave
 * around the party's centre therefore load first.
 *
 * <p>The future answered here never fails. A load that completes, fails, outlasts its timeout or cannot even
 * start (logged, unless the world has stopped: a round that is over needs no ground) settles it all the same, answering {@code true} only when every section came in and ticks. A
 * reader that can live with its own fallback acts on either answer; one that cannot (a prefab paste, a height
 * kept for later) acts only on {@code true}. A load can complete with ground still missing: the chunk store
 * answers a section it could not bring into memory with a null reference rather than a failure, and that
 * settles {@code false} as a failure does.
 * Chain the read on the world thread, where the probes must run, and end a chain whose failure nothing else
 * logs with {@link #logFailure(String)}:
 * {@code settled(...).thenRunAsync(() -> { probe; act }, world).whenComplete(logFailure(what))}.
 */
public final class ColumnLoads {

    private ColumnLoads() {
    }

    /**
     * Bring in (generating if missing) and wake the sections ({@link ChunkColumns#forceLoad}) of every chunk
     * column that holds a block within {@code blockRadius} blocks, on either axis, of world {@code (x, z)};
     * settles {@code true} once every one is in memory and ticks, or {@code false} once one came back with
     * nothing, the load failed, or it outlasted {@code timeoutSeconds}. A radius of 0 is the column of
     * {@code (x, z)} alone. {@code what} names the read in the line a failed kickoff logs. Safe from any
     * thread, a system's tick included: the wakes run in a world task of their own.
     */
    @Nonnull
    public static CompletableFuture<Boolean> settled(@Nonnull World world, @Nonnull String what,
                                                     double x, double z, int blockRadius, long timeoutSeconds) {
        return settled(world, what, ChunkColumns.covering(x, z, blockRadius), timeoutSeconds);
    }

    /** {@link #settled(World, String, double, double, int, long)} over a span of columns the caller names. */
    @Nonnull
    static CompletableFuture<Boolean> settled(@Nonnull World world, @Nonnull String what,
                                              @Nonnull ChunkColumns columns, long timeoutSeconds) {
        if (!world.isAlive()) {
            return CompletableFuture.completedFuture(false);
        }
        try {
            CompletableFuture<Boolean> load = CompletableFuture
                    .supplyAsync(() -> columns.forceLoad(world), world)
                    .thenCompose(ColumnLoads::allReferenced)
                    .thenApplyAsync(cameIn -> cameIn && columns.ticking(world), world);
            return settle(load, timeoutSeconds);
        } catch (Throwable t) {
            // Could not even start the load. A stopping world takes no task, which is no fault.
            if (!worldStopped(t)) {
                SafeLog.warn("[Kweebec] " + what + " force-load kickoff failed: " + t.getMessage());
            }
            return CompletableFuture.completedFuture(false);
        }
    }

    /**
     * Whether every section came in, once each of {@code references} (one section's reference each) has
     * completed: {@code true} when every one holds a reference, {@code false} when one completed with null,
     * the chunk store's answer for a section it could not bring in. Fails when one of them failed.
     * Package-private for the test.
     */
    @Nonnull
    static CompletableFuture<Boolean> allReferenced(@Nonnull List<? extends CompletableFuture<?>> references) {
        return CompletableFuture.allOf(references.toArray(new CompletableFuture<?>[0]))
                .thenApply(allCompleted -> references.stream().allMatch(reference -> reference.join() != null));
    }

    /**
     * {@code load}'s answer, settled normally however it ends or once {@code timeoutSeconds} pass:
     * {@code true} when it answered {@code true} (every section came in and ticks), {@code false} when it
     * answered {@code false} or nothing, failed or timed out. Package-private for the test.
     */
    @Nonnull
    static CompletableFuture<Boolean> settle(@Nonnull CompletableFuture<Boolean> load, long timeoutSeconds) {
        return load.orTimeout(timeoutSeconds, TimeUnit.SECONDS)
                .handle((loaded, error) -> error == null && Boolean.TRUE.equals(loaded));
    }

    /**
     * The last stage of a chain started on {@link #settled}: logs a throw from the read chained after the load
     * as a WARN naming {@code what}. A throw inside a chained stage only fails the future that stage returns,
     * so a chain nobody observes, or one whose observer logs only some failures, drops it without a line. A
     * read the world refused because it is stopping is not logged: its round is gone.
     * Chained with {@code whenComplete}, it leaves the chain's answer or failure as it was.
     */
    @Nonnull
    public static BiConsumer<Object, Throwable> logFailure(@Nonnull String what) {
        return logFailure(what, line -> KweebecNightmarePlugin.LOGGER.atWarning().log(line));
    }

    /**
     * {@link #logFailure(String)} into {@code log}, naming the read's own throw rather than the
     * {@link CompletionException} the chain wraps it in. Package-private for the test.
     */
    @Nonnull
    static BiConsumer<Object, Throwable> logFailure(@Nonnull String what, @Nonnull Consumer<String> log) {
        return (answer, error) -> {
            if (error != null) {
                Throwable thrown = error instanceof CompletionException && error.getCause() != null
                        ? error.getCause() : error;
                if (worldStopped(thrown)) {
                    return;
                }
                log.accept("[Kweebec] " + what + " read after its force-load failed: " + thrown);
            }
        };
    }

    /** Whether {@code thrown} is {@code World.execute}'s refusal of a task because the world is stopping. */
    private static boolean worldStopped(@Nonnull Throwable thrown) {
        return thrown instanceof SkipSentryException && thrown.getCause() instanceof IllegalThreadStateException;
    }
}
