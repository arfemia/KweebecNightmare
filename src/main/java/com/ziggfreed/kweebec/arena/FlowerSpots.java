package com.ziggfreed.kweebec.arena;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.IntBinaryOperator;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

/**
 * Where the flowers around a shrine go: on open ground a player can walk to, never on the roof or in a walled-in
 * pocket of the building the shrine stands in. The buildings differ in size and worldgen turns each a random way,
 * so no fixed distance is right for all of them; each flower starts at the ring and walks outward along its own
 * direction until the ground lies about level with the shrine's own and leads on, step by step, away from it.
 * Pure arithmetic over a column-height reading, so a unit test reaches it.
 */
final class FlowerSpots {

    /** Where the ring starts, in blocks from the shrine. */
    private static final double RING = 2.5;
    /** The farthest a flower walks out: past the corner of the largest host (14 blocks either way). */
    private static final double FARTHEST = 21.5;
    /** How many blocks of the way on must be walkable for the ground to count as open. */
    private static final int OPEN_STEPS = 3;
    /** How far below the shrine's marker the ground may lie; its top block is never above the marker. */
    private static final int DROP = 4;
    /** The directions tried for one flower, its own first, before it is given up. */
    private static final int TURNS = 8;

    /** Every block a search reads lies within this many blocks of the shrine, on either axis. */
    static final int REACH = (int) Math.ceil(FARTHEST) + OPEN_STEPS + 1;

    private FlowerSpots() {
    }

    /**
     * {@code count} spots around the shrine marker at block {@code (x, markerY, z)}, evenly turned, each once; fewer
     * only where no direction leads to open ground.
     *
     * @param topAt the top solid block's Y at {@code (x, z)}, {@code Integer.MIN_VALUE} for none
     * @return each spot as {@code {x, z}}
     */
    @Nonnull
    static List<int[]> around(int x, int markerY, int z, int count, @Nonnull IntBinaryOperator topAt) {
        List<int[]> spots = new ArrayList<>();
        Set<List<Integer>> used = new HashSet<>();
        for (int i = 0; i < count; i++) {
            double theta = 2.0 * Math.PI * i / count;
            for (int turn = 0; turn < TURNS; turn++) {
                int[] spot = outward(x, markerY, z, theta + 2.0 * Math.PI * turn / TURNS, topAt, used);
                if (spot != null) {
                    used.add(List.of(spot[0], spot[1]));
                    spots.add(spot);
                    break;
                }
            }
        }
        return spots;
    }

    /** The first open, unused spot along {@code theta}, or null. */
    @Nullable
    private static int[] outward(int x, int markerY, int z, double theta, @Nonnull IntBinaryOperator topAt,
                                 @Nonnull Set<List<Integer>> used) {
        for (double r = RING; r <= FARTHEST; r++) {
            int[] at = along(x, z, theta, r);
            int top = topAt.applyAsInt(at[0], at[1]);
            if (top <= markerY && top >= markerY - DROP && !used.contains(List.of(at[0], at[1]))
                    && leadsOn(x, z, theta, r, top, topAt)) {
                return at;
            }
        }
        return null;
    }

    /** Whether the next blocks outward each rise or fall by one at most, so a player can walk in from there. */
    private static boolean leadsOn(int x, int z, double theta, double r, int top, @Nonnull IntBinaryOperator topAt) {
        long previous = top;
        for (int step = 1; step <= OPEN_STEPS; step++) {
            int[] at = along(x, z, theta, r + step);
            long next = topAt.applyAsInt(at[0], at[1]);
            if (Math.abs(next - previous) > 1) {
                return false;
            }
            previous = next;
        }
        return true;
    }

    @Nonnull
    private static int[] along(int x, int z, double theta, double r) {
        return new int[]{(int) Math.floor(x + 0.5 + r * Math.sin(theta)), (int) Math.floor(z + 0.5 + r * Math.cos(theta))};
    }
}
