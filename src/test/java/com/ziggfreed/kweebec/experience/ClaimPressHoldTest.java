package com.ziggfreed.kweebec.experience;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.ziggfreed.common.instance.reward.GrantOutcome;
import com.ziggfreed.common.instance.reward.InstanceReward;
import com.ziggfreed.common.instance.reward.PendingRewardStore;
import com.ziggfreed.common.loot.reward.RewardGrants;
import com.ziggfreed.common.loot.reward.RewardSpec;

/**
 * What a Claim press puts back in Kweebec's pending store: a reward whose command the server does not have stays
 * owed, held once however many presses and runs meet it and no more than CommonLib's kept Claim holds; a reward
 * the press handed over never goes back; what a full bag blocked goes back whole, as it always did. The press's
 * grant needs a live player, so each press here is the drain and the outcome a grant of those rewards would
 * answer, put back through the store the mod keeps (in memory: a store with no data folder writes nothing).
 */
class ClaimPressHoldTest {

    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000b7");

    /** A reward a loot table deferred from a registered kind, its line naming a command the server lacks. */
    private static InstanceReward missing(String what) {
        String line = "nosuchcmd {player} " + what;
        return InstanceReward.command(line, 1, null, null, RewardSpec.of("Command", Map.of("Command", line)));
    }

    private static InstanceReward item(String id, int count) {
        return InstanceReward.item(id, count, null);
    }

    /** A press over {@code due} where {@code blocked} did not fit, {@code unpaid} did not land, the rest landed. */
    private static GrantOutcome pressed(List<InstanceReward> due, List<InstanceReward> blocked,
                                        List<InstanceReward> unpaid) {
        int granted = due.size() - blocked.size() - unpaid.size();
        return new GrantOutcome(granted, blocked.size(), unpaid.size(), blocked, unpaid);
    }

    @Test
    void aRewardThatDidNotLandIsHeldOnceAcrossPressesAndRuns() {
        PendingRewardStore store = new PendingRewardStore("pending-rewards");
        InstanceReward owed = missing("1");
        store.queue(PLAYER, List.of(owed));

        List<InstanceReward> first = store.drain(PLAYER);
        KweebecExperience.HeldAfterPress afterFirst =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(first, List.of(), first));
        assertEquals(1, afterFirst.owed());
        assertEquals(0, afterFirst.lost());
        assertTrue(store.has(PLAYER), "the reward still waits, so the Claim button stays");

        // Two more runs roll the same reward before the next press: the press meets three copies.
        store.queue(PLAYER, List.of(missing("1")));
        store.queue(PLAYER, List.of(missing("1")));
        List<InstanceReward> second = store.drain(PLAYER);
        assertEquals(3, second.size());
        KweebecExperience.HeldAfterPress afterSecond =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(second, List.of(), second));

        assertEquals(1, afterSecond.owed(), "the held copy and the two new rolls are one reward");
        assertEquals(2, afterSecond.lost());
        assertEquals(List.of(owed), store.drain(PLAYER), "what waits reads back as the reward first rolled");
    }

    @Test
    void theHeldRewardsStopAtCommonLibsKeptBound() {
        PendingRewardStore store = new PendingRewardStore("pending-rewards");
        List<InstanceReward> due = new ArrayList<>();
        for (int i = 0; i < RewardGrants.KEPT_MAX_ROWS + 8; i++) {
            due.add(missing(Integer.toString(i)));
        }

        KweebecExperience.HeldAfterPress held =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(due, List.of(), due));

        assertEquals(RewardGrants.KEPT_MAX_ROWS, held.owed());
        assertEquals(8, held.lost());
        assertEquals(due.subList(0, RewardGrants.KEPT_MAX_ROWS), store.drain(PLAYER),
                "the first ones the press met wait, in order");
    }

    @Test
    void aRewardThePressHandedOverIsNeverPutBack() {
        PendingRewardStore store = new PendingRewardStore("pending-rewards");
        InstanceReward landedItem = item("Plant_Moonbloom", 9);
        InstanceReward landedCommand = InstanceReward.command("give {player} Plant_Moonbloom", null);
        InstanceReward blocked = item("Weapon_Sword_Iron", 1);
        InstanceReward owed = missing("1");
        List<InstanceReward> due = List.of(landedItem, landedCommand, blocked, owed);

        KweebecExperience.HeldAfterPress held =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(due, List.of(blocked), List.of(owed)));

        List<InstanceReward> waiting = store.drain(PLAYER);
        assertEquals(List.of(blocked, owed), waiting);
        assertFalse(waiting.contains(landedItem));
        assertFalse(waiting.contains(landedCommand));
        assertEquals(waiting, held.back());
    }

    @Test
    void whatAFullBagBlockedGoesBackWholeAsItAlwaysDid() {
        PendingRewardStore store = new PendingRewardStore("pending-rewards");
        List<InstanceReward> blocked = new ArrayList<>(Collections.nCopies(3, item("Plant_Moonbloom", 9)));
        for (int i = 0; i < RewardGrants.KEPT_MAX_ROWS + 8; i++) {
            blocked.add(item("Ingredient_Bar_" + i, 1));
        }

        KweebecExperience.HeldAfterPress held =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(blocked, blocked, List.of()));

        assertEquals(0, held.owed());
        assertEquals(0, held.lost());
        assertEquals(blocked, store.drain(PLAYER), "no repeat is dropped and no bound applies to a full bag");
    }

    @Test
    void aPressThatHandedEverythingOverLeavesNothingWaiting() {
        PendingRewardStore store = new PendingRewardStore("pending-rewards");
        List<InstanceReward> due = List.of(item("Plant_Moonbloom", 9),
                InstanceReward.command("give {player} Plant_Moonbloom", null));

        KweebecExperience.HeldAfterPress held =
                KweebecExperience.holdAfterPress(store, PLAYER, pressed(due, List.of(), List.of()));

        assertTrue(held.back().isEmpty());
        assertFalse(store.has(PLAYER), "nothing waits, so the Claim button hides");
    }
}
