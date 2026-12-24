package com.ziggfreed.kweebec.arena;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import javax.annotation.Nonnull;

import com.hypixel.hytale.math.util.ChunkUtil;
import com.hypixel.hytale.server.core.universe.world.World;
import com.ziggfreed.common.world.SurfaceProbe;
import com.ziggfreed.common.world.TickingSections;

/**
 * A rectangle of chunk columns, every bound inclusive: the ground a force-load asks the chunk store for.
 * A Hytale chunk is {@code ChunkUtil.SIZE} (32) blocks wide, and the engine files a block under the chunk
 * {@code ChunkUtil.chunkCoordinate} names, an arithmetic shift, so a negative coordinate floors (blocks -1
 * and -32 are in chunk -1, block -33 in chunk -2). Every bound here comes from that same function, so a
 * span holds exactly the columns the engine keeps its blocks in. The arithmetic needs no world, so a unit
 * test reaches it; only {@link #forceLoad} and {@link #ticking} touch one.
 *
 * @param minX the lowest chunk x in the span
 * @param maxX the highest chunk x in the span
 * @param minZ the lowest chunk z in the span
 * @param maxZ the highest chunk z in the span
 */
record ChunkColumns(int minX, int maxX, int minZ, int maxZ) {

    /** The lowest section a force-load brings in: the one holding block 0, where the surface probe stops. */
    static final int LOWEST_SECTION = 0;

    /**
     * The highest: the one holding the block the surface probe starts its scan from. The two bounds hold every
     * block the probe reads, and with them every shrine, cave, paste and marker of the grove.
     */
    static final int HIGHEST_SECTION = ChunkUtil.chunkCoordinate(SurfaceProbe.DEFAULT_SCAN_TOP);

    /**
     * The column that holds the block at world {@code (x, z)}, plus {@code chunkRadius} columns either side
     * of it on both axes: {@code (2r+1)^2} columns.
     */
    @Nonnull
    static ChunkColumns around(double x, double z, int chunkRadius) {
        int cx = ChunkUtil.chunkCoordinate((int) Math.floor(x));
        int cz = ChunkUtil.chunkCoordinate((int) Math.floor(z));
        return new ChunkColumns(cx - chunkRadius, cx + chunkRadius, cz - chunkRadius, cz + chunkRadius);
    }

    /**
     * Every column that holds a block within {@code blockRadius} blocks, on either axis, of the block at
     * world {@code (centreX, centreZ)}.
     */
    @Nonnull
    static ChunkColumns covering(double centreX, double centreZ, int blockRadius) {
        int bx = (int) Math.floor(centreX);
        int bz = (int) Math.floor(centreZ);
        return new ChunkColumns(
                ChunkUtil.chunkCoordinate(bx - blockRadius), ChunkUtil.chunkCoordinate(bx + blockRadius),
                ChunkUtil.chunkCoordinate(bz - blockRadius), ChunkUtil.chunkCoordinate(bz + blockRadius));
    }

    /** Whether the column {@code (chunkX, chunkZ)} lies in this span. */
    boolean contains(int chunkX, int chunkZ) {
        return chunkX >= minX && chunkX <= maxX && chunkZ >= minZ && chunkZ <= maxZ;
    }

    /** Every column of the span as {@code {chunkX, chunkZ}}, each once, x-major. */
    @Nonnull
    List<int[]> columns() {
        List<int[]> out = new ArrayList<>();
        for (int chX = minX; chX <= maxX; chX++) {
            for (int chZ = minZ; chZ <= maxZ; chZ++) {
                out.add(new int[]{chX, chZ});
            }
        }
        return out;
    }

    /**
     * Bring in (generating if missing) and wake every section of the span, {@link #LOWEST_SECTION} to
     * {@link #HIGHEST_SECTION} of each column: one future per section of that section's reference. A column's
     * own load leaves its blocks and its baked entities parked in the column, out of every read, paste and
     * query, until each section is asked for; the section request loads the column itself. The chunk store
     * completes a future with null, not a failure, when no section came of it;
     * {@link ColumnLoads#allReferenced} reads that. World thread, outside any system's tick (a wake puts the
     * section's entities in the store).
     */
    @Nonnull
    List<CompletableFuture<?>> forceLoad(@Nonnull World world) {
        List<CompletableFuture<?>> futures = new ArrayList<>();
        for (int[] column : columns()) {
            for (int section = LOWEST_SECTION; section <= HIGHEST_SECTION; section++) {
                futures.add(TickingSections.wake(world, firstBlock(column[0]), firstBlock(section),
                        firstBlock(column[1])));
            }
        }
        return futures;
    }

    /**
     * Whether every section {@link #forceLoad} asks for is in memory and ticks now, waking again one that fell
     * asleep while the others loaded (the engine rests a section with no player near after some seconds). Same
     * thread rule as {@link #forceLoad}.
     */
    boolean ticking(@Nonnull World world) {
        boolean all = true;
        for (int[] column : columns()) {
            for (int section = LOWEST_SECTION; section <= HIGHEST_SECTION; section++) {
                all &= TickingSections.ensureTicking(world, firstBlock(column[0]), firstBlock(section),
                        firstBlock(column[1]));
            }
        }
        return all;
    }

    /** The lowest block of a chunk coordinate, on any axis. */
    private static int firstBlock(int chunkCoordinate) {
        return chunkCoordinate * ChunkUtil.SIZE;
    }
}
