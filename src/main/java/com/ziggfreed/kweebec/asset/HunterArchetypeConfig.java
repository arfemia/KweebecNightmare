package com.ziggfreed.kweebec.asset;

import java.util.Collections;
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
 * The authority for hunter archetypes, folded {@code defaults < pack < owner}.
 * Mirrors {@link PresetConfig}: the jar ships the {@code stalker} baseline (the
 * single hardcoded hunter, see {@link DefaultHunters}); a pack's
 * {@code Server/KweebecNightmare/Hunters/*.json} overlays by id (last-pack-wins, or
 * {@code replace} drops the defaults for that type); the server owner's {@code hunters.json}
 * lands over both leaf by leaf ({@link OwnerAssetFile}).
 *
 * <p>{@code AiHunterController} does NOT consume this yet (Phase 2A wires the
 * roster); the config is the data home a {@link com.ziggfreed.kweebec.round.RuleSet}'s
 * {@code hunterArchetype} id resolves against once it does.
 */
public final class HunterArchetypeConfig {

    /** The archetype id used when a rule-set names none. Preserves the hardcoded hunter. */
    public static final String DEFAULT = DefaultHunters.DEFAULT;

    private static HunterArchetypeConfig instance;

    /** Effective archetypes by lowercase id (defaults < pack < owner), rebuilt from {@link #assets} after every read. */
    private final ConcurrentHashMap<String, HunterArchetypeAsset> archetypes = new ConcurrentHashMap<>();

    /** The {@code defaults < pack < owner} fold of the archetype ASSETS; the owner form edits this one. */
    private final OwnerAssetFile.Fold<HunterArchetypeAsset> assets = new OwnerAssetFile.Fold<>();
    private final OwnerAssetFile<HunterArchetypeAsset> owner = new OwnerAssetFile<>(KweebecOwnerMenu.FOLDER,
            "hunters.json", "hunter", HunterArchetypeAsset.class, HunterArchetypeAsset.CODEC, assets, this::refold);

    private HunterArchetypeConfig() {
        loadDefaults(false);
        refold();
    }

    @Nonnull
    public static synchronized HunterArchetypeConfig getInstance() {
        if (instance == null) {
            instance = new HunterArchetypeConfig();
        }
        return instance;
    }

    // ==================== defaults ====================

    /** Seed the jar floor of the fold, or leave it empty when a pack declares {@code replace}. */
    private void loadDefaults(boolean replace) {
        Map<String, HunterArchetypeAsset> floor = new LinkedHashMap<>();
        if (!replace) {
            for (HunterArchetypeAsset a : DefaultHunters.all()) {
                floor.put(a.getId().toLowerCase(Locale.ROOT), a);
            }
        }
        assets.loadDefaults(floor);
    }

    // ==================== pack layer ====================

    /**
     * Entry point for {@code KweebecAssetRegistrar}'s hunter-load listener. The handler hands in each pack
     * {@link HunterArchetypeAsset} keyed by lowercase id (decoded by the engine via the shared
     * {@code HunterArchetypeAsset.CODEC}); the server owner's {@code hunters.json} is read over them leaf by leaf
     * ({@link OwnerAssetFile}).
     *
     * @param layer   decoded archetypes by lowercase id
     * @param replace {@code true} to drop the jar defaults for the hunters type
     */
    public synchronized void mergePackLayer(@Nonnull Map<String, HunterArchetypeAsset> layer, boolean replace) {
        loadDefaults(replace);
        owner.mergePackLayer(layer);
        SafeLog.info("[Kweebec][AssetPacks] Hunter layer applied (" + layer.size()
                + " entries, mode=" + (replace ? "replace" : "add") + ") - "
                + archetypes.size() + " effective");
    }

    /** The owner file this config's form writes (registered once at setup). */
    @Nonnull
    public OwnerAssetFile<HunterArchetypeAsset> owner() {
        return owner;
    }

    private synchronized void refold() {
        Map<String, HunterArchetypeAsset> eff = new LinkedHashMap<>();
        for (Map.Entry<String, HunterArchetypeAsset> entry : assets.all().entrySet()) {
            if (entry.getValue() != null) {
                eff.put(entry.getKey().toLowerCase(Locale.ROOT), entry.getValue());
            }
        }
        archetypes.clear();
        archetypes.putAll(eff);
        // Guarantee the default archetype always resolves (a replace pack without
        // "stalker" falls back to the jar baseline so a hunter can always spawn).
        if (!archetypes.containsKey(DEFAULT)) {
            archetypes.put(DEFAULT, DefaultHunters.stalker());
            SafeLog.warn("[Kweebec][AssetPacks] no '" + DEFAULT
                    + "' hunter after fold; restored jar baseline so a hunter can spawn.");
        }
    }

    // ==================== resolve / queries ====================

    /**
     * Resolve an archetype id to its asset. {@code null} / blank / unknown falls
     * back to {@link #DEFAULT}.
     */
    @Nonnull
    public HunterArchetypeAsset resolve(@Nullable String id) {
        if (id != null && !id.isBlank()) {
            HunterArchetypeAsset a = archetypes.get(id.toLowerCase(Locale.ROOT));
            if (a != null) {
                return a;
            }
        }
        HunterArchetypeAsset def = archetypes.get(DEFAULT);
        return def != null ? def : DefaultHunters.stalker();
    }

    /** An archetype by id, or {@code null} if unknown (no default fallback). */
    @Nullable
    public HunterArchetypeAsset byId(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return archetypes.get(id.toLowerCase(Locale.ROOT));
    }

    /** All effective archetype ids (lowercase), sorted for stable listing. */
    @Nonnull
    public List<String> list() {
        return archetypes.keySet().stream().sorted().toList();
    }

    /** All effective archetypes by id (unmodifiable). */
    @Nonnull
    public Map<String, HunterArchetypeAsset> getArchetypes() {
        return Collections.unmodifiableMap(archetypes);
    }
}
