package com.ziggfreed.kweebec.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.ziggfreed.common.owner.OwnerAssetFile;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * The authority for round mutators, folded {@code defaults < pack < owner}. Mirrors
 * {@link HunterArchetypeConfig}: the jar ships the baseline mutators (see
 * {@link DefaultMutators}); a pack's {@code Server/KweebecNightmare/Mutators/*.json}
 * overlays by id (last-pack-wins, or {@code replace} drops the defaults for that
 * type); the server owner's {@code mutators.json} lands over both leaf by leaf
 * ({@link OwnerAssetFile}).
 *
 * <p>A {@link RoundPresetAsset}'s authored {@code Mutators} ids resolve against this
 * config in {@link PresetConfig#resolve(String)}, which stacks each one's additive
 * deltas onto the preset's base {@link com.ziggfreed.kweebec.round.RuleSet}. An
 * unknown mutator id is skipped (logged once), never fatal.
 */
public final class MutatorConfig {

    private static MutatorConfig instance;

    /** Effective mutators by lowercase id (defaults < pack < owner), rebuilt from {@link #assets} after every read. */
    private final ConcurrentHashMap<String, MutatorAsset> mutators = new ConcurrentHashMap<>();

    /** The {@code defaults < pack < owner} fold of the mutator ASSETS; the owner form edits this one. */
    private final OwnerAssetFile.Fold<MutatorAsset> assets = new OwnerAssetFile.Fold<>();
    private final OwnerAssetFile<MutatorAsset> owner = new OwnerAssetFile<>(KweebecOwnerMenu.FOLDER,
            "mutators.json", "mutator", MutatorAsset.class, MutatorAsset.CODEC, assets, this::refold);

    private MutatorConfig() {
        loadDefaults(false);
        refold();
    }

    @Nonnull
    public static synchronized MutatorConfig getInstance() {
        if (instance == null) {
            instance = new MutatorConfig();
        }
        return instance;
    }

    // ==================== defaults ====================

    /** Seed the jar floor of the fold, or leave it empty when a pack declares {@code replace}. */
    private void loadDefaults(boolean replace) {
        Map<String, MutatorAsset> floor = new LinkedHashMap<>();
        if (!replace) {
            for (MutatorAsset a : DefaultMutators.all()) {
                floor.put(a.getId().toLowerCase(Locale.ROOT), a);
            }
        }
        assets.loadDefaults(floor);
    }

    // ==================== pack layer ====================

    /**
     * Entry point for {@code KweebecAssetRegistrar}'s mutator-load listener. The handler hands in each pack
     * {@link MutatorAsset} keyed by lowercase id (decoded by the engine via the shared {@code MutatorAsset.CODEC});
     * the server owner's {@code mutators.json} is read over them leaf by leaf ({@link OwnerAssetFile}).
     *
     * @param layer   decoded mutators by lowercase id
     * @param replace {@code true} to drop the jar defaults for the mutators type
     */
    public synchronized void mergePackLayer(@Nonnull Map<String, MutatorAsset> layer, boolean replace) {
        loadDefaults(replace);
        owner.mergePackLayer(layer);
        SafeLog.info("[Kweebec][AssetPacks] Mutator layer applied (" + layer.size()
                + " entries, mode=" + (replace ? "replace" : "add") + ") - "
                + mutators.size() + " effective");
    }

    /** The owner file this config's form writes (registered once at setup). */
    @Nonnull
    public OwnerAssetFile<MutatorAsset> owner() {
        return owner;
    }

    private synchronized void refold() {
        Map<String, MutatorAsset> eff = new LinkedHashMap<>();
        for (Map.Entry<String, MutatorAsset> entry : assets.all().entrySet()) {
            if (entry.getValue() != null) {
                eff.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        mutators.clear();
        mutators.putAll(eff);
    }

    // ==================== resolve / queries ====================

    /**
     * Resolve a mutator id to its asset, or {@code null} if unknown. A preset's
     * {@code Mutators} list resolves each id here; a {@code null} return means the id
     * is skipped during the preset fold (never fatal). Mutators have no DEFAULT
     * fallback - an absent mutator simply contributes no deltas.
     */
    @Nullable
    public MutatorAsset resolve(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return mutators.get(id.toLowerCase(Locale.ROOT));
    }

    /** A mutator by id, or {@code null} if unknown (alias of {@link #resolve(String)}). */
    @Nullable
    public MutatorAsset byId(@Nullable String id) {
        return resolve(id);
    }

    /** All effective mutator ids (lowercase), sorted for stable listing. */
    @Nonnull
    public List<String> list() {
        return mutators.keySet().stream().sorted().toList();
    }
}
