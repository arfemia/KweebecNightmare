package com.ziggfreed.kweebec.arena;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;

import com.ziggfreed.kweebec.arena.ShrinePlacement.Footprint;

/**
 * A topped-up crypt was pasted into the large crypt worldgen had already placed, and a flower of the ring stood on
 * a crypt's roof. Both are plain arithmetic over where the buildings are, checked here over many seeds.
 */
class ShrinePlacementTest {

    private static final int SEEDS = 500;

    @Test
    void theMissingShrinesAlwaysFindRoomClearOfEveryBuilding() {
        for (long seed = 0; seed < SEEDS; seed++) {
            // Two hosts on the shrine ring itself, the worst a round that still misses one can hold.
            double angle = seed * 0.37;
            List<Footprint> taken = List.of(
                    new Footprint(26 * Math.sin(angle), 26 * Math.cos(angle), ShrinePlacement.HOST_REACH),
                    new Footprint(-26 * Math.sin(angle), -26 * Math.cos(angle), ShrinePlacement.HOST_REACH));
            List<Anchor> planned = ShrinePlacement.planTopUp(taken, 3, seed);
            assertEquals(3, planned.size(), "seed " + seed);
            for (int i = 0; i < planned.size(); i++) {
                Anchor at = planned.get(i);
                for (Footprint building : taken) {
                    assertTrue(building.clears(at.x(), at.z(), ShrinePlacement.TOPUP_REACH), "seed " + seed);
                }
                for (Anchor other : planned.subList(i + 1, planned.size())) {
                    assertTrue(new Footprint(at.x(), at.z(), ShrinePlacement.TOPUP_REACH)
                            .clears(other.x(), other.z(), ShrinePlacement.TOPUP_REACH), "seed " + seed);
                }
            }
        }
    }

    @Test
    void aCaveUnderABuildingIsTakenOnlyWhenTooFewAreClear() {
        Anchor first = ArenaLayout.SHRINE_CAVE;
        List<Footprint> taken = List.of(new Footprint(first.x(), first.z(), ShrinePlacement.HOST_REACH));
        for (long seed = 0; seed < SEEDS; seed++) {
            assertTrue(ShrinePlacement.planCaves(taken, 2, seed).stream()
                    .noneMatch(cave -> cave.x() == first.x() && cave.z() == first.z()), "seed " + seed);
            assertEquals(4, ShrinePlacement.planCaves(taken, 4, seed).size());
        }
    }

    @Test
    void aFlowerStandsOnOpenGroundNeverOnTheRoofOrInAWalledPocket() {
        int ground = 80;
        // A building 14 blocks either way with a low walled-in court beside the shrine.
        IntBinaryOperator top = (x, z) -> {
            if (Math.abs(x) > 14 || Math.abs(z) > 14) {
                return ground;
            }
            return Math.abs(x) <= 1 && z >= 2 && z <= 4 ? ground : ground + 12;
        };
        List<int[]> spots = FlowerSpots.around(0, ground + 2, 0, 3, top);
        assertEquals(3, spots.size());
        for (int[] spot : spots) {
            assertTrue(Math.abs(spot[0]) > 14 || Math.abs(spot[1]) > 14, spot[0] + "," + spot[1]);
        }
    }
}
