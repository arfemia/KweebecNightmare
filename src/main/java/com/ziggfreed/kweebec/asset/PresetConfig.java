package com.ziggfreed.kweebec.asset;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.ziggfreed.common.instance.preset.InstancePreset;
import com.ziggfreed.common.instance.preset.InstancePresetConfig;
import com.ziggfreed.common.owner.OwnerAssetFile;
import com.ziggfreed.common.owner.OwnerLifts;
import com.ziggfreed.kweebec.round.RuleSet;
import com.ziggfreed.kweebec.util.SafeLog;

/**
 * The authority for round presets. The presets ARE the pack-authored
 * {@code Server/KweebecNightmare/Presets/*.json} (the JSON is the single source of
 * truth - there are NO Java-baked default presets); the engine's asset system folds
 * the bundled defaults with any external pack overlay (by id, last-pack-wins or the
 * Control {@code replace} mode) BEFORE {@code KweebecAssetRegistrar}'s preset-load
 * listener hands the decoded set here via {@link #mergePackLayer}, and the server
 * owner's {@code presets.json} lands over it leaf by leaf ({@link OwnerAssetFile}).
 *
 * <p>A 4th <b>runtime</b> tier lives above this in {@code RoundService} via
 * {@code KweebecNightmareAPI} (an installed MMO calls
 * {@code overridePreset}/{@code scaleRuleSet} BEFORE the round builds its RuleSet).
 *
 * <p><b>Read lazily / post-load.</b> The presets are populated by the asset
 * {@code LoadedAssetsEvent} AFTER plugin {@code setup()}; {@link #resolve} is called at
 * round start (post-load). If a preset is queried before its JSON has loaded (or the
 * Presets folder is missing entirely), {@link #resolve} falls back to a schema-default
 * {@link RuleSet} (the value object's own field defaults, NOT a content preset) so a
 * round can still start - and logs a warning so the missing JSON is obvious.
 */
public final class PresetConfig {

    /** The preset id used when none is specified. */
    public static final String DEFAULT = "nightmare";

    private static PresetConfig instance;

    /**
     * Effective BASE presets by lowercase id, BEFORE the mutator fold. The JSON-decoded
     * set handed in by {@link #mergePackLayer}. {@link #resolve(String)} stacks each
     * preset's authored mutators on top of its base at resolve time (lazily, so it is
     * robust to the order the preset and mutator load handlers fire in).
     */
    private final ConcurrentHashMap<String, RuleSet> presets = new ConcurrentHashMap<>();
    /** Authored mutator ids per preset (lowercase id -> ordered mutator ids), stacked at resolve. */
    private final ConcurrentHashMap<String, String[]> mutatorIds = new ConcurrentHashMap<>();

    /** The {@code defaults < pack < owner} fold of the preset ASSETS; the owner form edits this one. */
    private final OwnerAssetFile.Fold<RoundPresetAsset> assets = new OwnerAssetFile.Fold<>();
    private final OwnerAssetFile<RoundPresetAsset> owner = new OwnerAssetFile<>(KweebecOwnerMenu.FOLDER,
            "presets.json", "preset", RoundPresetAsset.class, RoundPresetAsset.CODEC, assets, this::refold, List.of(
                    // The two maps of bloom item id to a number, and the list of regrow times, as words a form can type.
                    OwnerLifts.mapWords("ThrowableDamageWords", "ThrowableDamage", null),
                    OwnerLifts.mapWords("GatherHealthRestoreWords", "GatherHealthRestore", null),
                    NumberListLift.whole("MoonbloomRespawnAtSecondsWords", "MoonbloomRespawnAtSeconds")));

    private PresetConfig() {
        // No Java defaults: presets are loaded from Server/KweebecNightmare/Presets/*.json
        // via mergePackLayer when the asset LoadedAssetsEvent fires (post-setup).
    }

    @Nonnull
    public static synchronized PresetConfig getInstance() {
        if (instance == null) {
            instance = new PresetConfig();
        }
        return instance;
    }

    // ==================== pack/JSON layer ====================

    /**
     * Entry point for {@code KweebecAssetRegistrar}'s preset-load listener. The handler hands in every loaded
     * {@code RoundPresetAsset} (the bundled defaults AND any external pack overlay, already merged by the engine's asset
     * system) as the pack layer; the server owner's {@code presets.json} is read over it leaf by leaf
     * ({@link OwnerAssetFile}), and the folded result is decoded into the RuleSets {@link #resolve} answers. It REPLACES
     * the effective set wholesale (the incoming map is the complete, already-merged result).
     *
     * @param layer   the loaded preset assets by lowercase id
     * @param replace unused (the engine's asset merge + Control mode already decided add/replace before this fires);
     *                kept for call-site symmetry
     */
    public void mergePackLayer(@Nonnull Map<String, RoundPresetAsset> layer, boolean replace) {
        owner.mergePackLayer(layer);
        SafeLog.info("[Kweebec][AssetPacks] Presets loaded from JSON (" + presets.size() + " effective).");
    }

    /** The binding the owner form writes {@code presets.json} through (registered once at setup). */
    @Nonnull
    public OwnerAssetFile<RoundPresetAsset> owner() {
        return owner;
    }

    /**
     * Rebuild the runtime view from the folded assets (owner over pack): each preset's base RuleSet and its authored
     * mutator ids. Runs after every owner read, so a saved number lands for the next round to start; a round already
     * running holds the RuleSet it was built with.
     */
    private synchronized void refold() {
        Map<String, RuleSet> layer = new LinkedHashMap<>();
        Map<String, String[]> ids = new LinkedHashMap<>();
        for (Map.Entry<String, RoundPresetAsset> entry : assets.all().entrySet()) {
            RoundPresetAsset asset = entry.getValue();
            if (asset == null) {
                continue;
            }
            String key = entry.getKey().toLowerCase(Locale.ROOT);
            layer.put(key, asset.toRuleSet(key));
            ids.put(key, asset.mutators());
        }
        presets.clear();
        presets.putAll(layer);
        mutatorIds.clear();
        mutatorIds.putAll(ids);
    }

    // ==================== resolve / queries ====================

    /**
     * Resolve a preset id to its fully-folded {@link RuleSet}. {@code null} / blank /
     * unknown falls back to {@link #DEFAULT}; if even that is not loaded (no Presets JSON
     * yet / missing), a schema-default {@link RuleSet} is returned so a round can start.
     * Returns the preset's base {@link RuleSet} with the preset's authored mutators
     * STACKED on top (the mutator fold) - sitting between the JSON layer and the runtime
     * SCALE tier (the MMO API tier applies last, above this in RoundService).
     */
    @Nonnull
    public RuleSet resolve(@Nullable String id) {
        String key = (id != null && !id.isBlank()) ? id.toLowerCase(Locale.ROOT) : DEFAULT;
        RuleSet rs = presets.get(key);
        if (rs == null && !key.equals(DEFAULT)) {
            rs = presets.get(DEFAULT);
        }
        if (rs == null) {
            SafeLog.warn("[Kweebec][AssetPacks] preset '" + key + "' not loaded from JSON "
                    + "(Server/KweebecNightmare/Presets/*.json missing or not yet loaded); "
                    + "using a schema-default RuleSet so the round can still start.");
            return RuleSet.builder(key).build();
        }
        return applyMutators(key, rs);
    }

    /**
     * Stack the preset's authored mutators onto its base {@link RuleSet}. Each id
     * resolves against {@link MutatorConfig}; an unknown id is skipped (logged once,
     * never fatal). The deltas are additive + commutative, so list order does not
     * matter. A preset with no mutators returns its base unchanged.
     */
    @Nonnull
    private RuleSet applyMutators(@Nonnull String presetKey, @Nonnull RuleSet base) {
        String[] ids = mutatorIds.get(presetKey);
        if (ids == null || ids.length == 0) {
            return base;
        }
        RuleSet result = base;
        MutatorConfig mc = MutatorConfig.getInstance();
        for (String mutId : ids) {
            if (mutId == null || mutId.isBlank()) {
                continue;
            }
            MutatorAsset m = mc.resolve(mutId);
            if (m == null) {
                SafeLog.warn("[Kweebec][AssetPacks] preset '" + presetKey
                        + "' names unknown mutator '" + mutId + "'; skipped.");
                continue;
            }
            result = m.apply(result);
        }
        return result;
    }

    /** A preset RuleSet by id, or {@code null} if unknown (no default fallback). */
    @Nullable
    public RuleSet byId(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return presets.get(id.toLowerCase(Locale.ROOT));
    }

    /**
     * Display name key for a preset id. The name is a CROSS-CUTTING field owned by the
     * co-keyed common {@link InstancePreset} ({@code Server/ZiggfreedCommon/Instances/}); this
     * delegates to its authored {@code NameKey}, falling back to the by-convention key
     * {@code kweebecnightmare.preset.<id>.name} when the InstancePreset is absent / authors none.
     */
    @Nonnull
    public String nameKey(@Nonnull String id) {
        String key = id.toLowerCase(Locale.ROOT);
        InstancePreset ip = InstancePresetConfig.getInstance().resolve(key);
        if (ip != null && ip.nameKey() != null && !ip.nameKey().isBlank()) {
            return ip.nameKey();
        }
        return "kweebecnightmare.preset." + key + ".name";
    }

    /** All effective preset ids (lowercase), sorted for stable listing. */
    @Nonnull
    public List<String> list() {
        return presets.keySet().stream().sorted().toList();
    }
}
