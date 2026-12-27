package com.ziggfreed.kweebec.round;

import java.nio.file.Path;
import java.util.UUID;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.component.Ref;
import com.hypixel.hytale.component.Store;
import com.hypixel.hytale.server.core.entity.UUIDComponent;
import com.hypixel.hytale.server.core.event.events.player.PlayerReadyEvent;
import com.hypixel.hytale.server.core.modules.entity.damage.DeathComponent;
import com.hypixel.hytale.server.core.universe.world.storage.EntityStore;
import com.ziggfreed.common.health.StatShareStore;
import com.ziggfreed.common.inventory.InventorySnapshotStore;
import com.ziggfreed.common.inventory.InventoryStripPolicy;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * What a round borrows from a player, and holds until they are home: their inventory (ziggfreed-common's
 * {@link InventorySnapshotStore}) and how full their stats stood (its {@link StatShareStore}). Kweebec STRIPS THE
 * WHOLE inventory on entry ({@link InventoryStripPolicy#STRIP_ALL}) - survivors enter the nightmare with nothing
 * and get their exact overworld gear back on exit; any loot gained in-round is dropped (round rewards come through
 * the separate reward model, not the inventory). The stat shares are taken in every mode, {@link InventoryMode#KEEP}
 * included, since a round costs health whatever a player wears.
 *
 * <p>Both records are on disk BEFORE the live inventory is touched and dropped only once given back, so a crash,
 * disconnect or restart mid-round never eats gear. WHEN each is given back is {@link RoundService}'s to say (one
 * place, whatever way a player left); this class only takes and gives. All of it runs on the player's world thread.
 */
public final class RoundInventoryGuard {

    private static final InventorySnapshotStore STORE = new InventorySnapshotStore("inventory-snapshots");
    private static final StatShareStore SHARES = new StatShareStore("stat-shares");

    private RoundInventoryGuard() {
    }

    /** Resolve the persisted files under the plugin data dir + reload any leftovers. Call once at setup. */
    public static void init(@Nullable Path dataDir) {
        STORE.init(dataDir);
        SHARES.init(dataDir);
    }

    /**
     * On round entry: record how full the player's stats stand, then, unless the mode is
     * {@link InventoryMode#KEEP}, snapshot + persist + strip their inventory. Run on the player's CURRENT world
     * thread (store/ref valid), BEFORE the teleport into the instance, so they arrive empty and a crash leaves the
     * records on disk. Gear still held from an earlier round goes back on first, so the new snapshot can never
     * replace it with the bag that round left them.
     */
    public static void onEnter(@Nonnull UUID uuid, @Nonnull Store<EntityStore> store,
                               @Nonnull Ref<EntityStore> ref, @Nonnull InventoryMode mode) {
        try {
            SHARES.capture(store, ref, uuid);
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] stat capture failed for " + uuid + ": " + t.getMessage());
        }
        try {
            STORE.restoreAndClear(store, ref, uuid);
            if (mode != InventoryMode.KEEP) {
                STORE.captureAndStrip(store, ref, uuid, InventoryStripPolicy.STRIP_ALL);
            }
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] inventory capture/strip failed for " + uuid + ": " + t.getMessage());
        }
    }

    /** Whether anything of {@code uuid}'s is still held. */
    static boolean holds(@Nonnull UUID uuid) {
        return STORE.has(uuid) || SHARES.has(uuid);
    }

    /** Put the held inventory back on (dropping in-round loot). No-op if none is held. World thread only. */
    static void giveGearBack(@Nonnull Store<EntityStore> store, @Nonnull Ref<EntityStore> ref, @Nonnull UUID uuid) {
        try {
            STORE.restoreAndClear(store, ref, uuid);
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] inventory restore failed for " + uuid + ": " + t.getMessage());
        }
    }

    /**
     * Raise the player's stats to the shares they went in with. Run it in a LATER world task than
     * {@link #giveGearBack}, once the gear's room is back in their maxima. A player who died at home in between is
     * left to the respawn, which fills them. No-op if nothing is held. World thread only.
     */
    static void giveStatsBack(@Nonnull Store<EntityStore> store, @Nonnull Ref<EntityStore> ref, @Nonnull UUID uuid) {
        try {
            if (store.getComponent(ref, DeathComponent.getComponentType()) != null) {
                SHARES.forget(uuid);
                return;
            }
            SHARES.restoreAndClear(store, ref, uuid);
        } catch (Throwable t) {
            SafeLog.warn("[Kweebec] stat restore failed for " + uuid + ": " + t.getMessage());
        }
    }

    /**
     * The net under every exit: whenever a player is ready in a world, {@link RoundService#onPlayerReady} hears
     * where they stand. A player who crashed, disconnected or rode a server restart out of a round (so the normal
     * exit never reached them) gets what is held back here.
     */
    public static void onPlayerReady(@Nonnull PlayerReadyEvent event) {
        // PlayerReadyEvent fires on the world thread, so the Store read is legal right here.
        Ref<EntityStore> ref = event.getPlayerRef();
        if (ref == null || !ref.isValid()) {
            return;
        }
        Store<EntityStore> store = ref.getStore();
        UUIDComponent uuidComponent = store.getComponent(ref, UUIDComponent.getComponentType());
        if (uuidComponent != null) {
            RoundService.getInstance().onPlayerReady(uuidComponent.getUuid(), store.getExternalData().getWorld());
        }
    }
}
