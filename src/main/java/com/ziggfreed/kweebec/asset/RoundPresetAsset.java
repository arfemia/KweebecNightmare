package com.ziggfreed.kweebec.asset;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.assetstore.AssetExtraInfo;
import com.hypixel.hytale.assetstore.codec.AssetBuilderCodec;
import com.hypixel.hytale.assetstore.map.DefaultAssetMap;
import com.hypixel.hytale.assetstore.map.JsonAssetWithMap;
import com.hypixel.hytale.codec.Codec;
import com.hypixel.hytale.codec.KeyedCodec;
import com.ziggfreed.common.codec.InheritMapCodec;
import com.ziggfreed.common.instance.zone.ContestRule;
import com.ziggfreed.common.worldmap.DiscoveryMode;
import com.ziggfreed.common.worldmap.MapDiscovery;
import com.ziggfreed.kweebec.round.ExtractionMode;
import com.ziggfreed.kweebec.round.InventoryMode;
import com.ziggfreed.kweebec.round.RespawnPolicy;
import com.ziggfreed.kweebec.round.ReviveStyle;
import com.ziggfreed.kweebec.round.RuleSet;
import com.ziggfreed.kweebec.round.ThrowMode;
import com.ziggfreed.kweebec.round.WinCondition;
import com.ziggfreed.kweebec.score.ScoringConfig;

/**
 * A pack-authorable round preset, loaded from a pack's
 * {@code Server/KweebecNightmare/Presets/*.json}. The data source for the
 * difficulty {@link RuleSet} an installed MMO can override at runtime, and the schema
 * authority for a preset.
 *
 * <p><b>Pattern A - full structured asset</b> (mirrors hyMMO's {@code QuestGiverAsset}).
 * A preset is a flat, self-contained record with no template DSL, so the engine
 * decodes it DIRECTLY into typed fields via {@link #CODEC} - the codec IS the single
 * schema authority on both the pack layer (engine asset load) and the owner layer
 * ({@code presets.json} in the mod's data folder, decoded through the same CODEC over the pack's own
 * preset leaf by leaf, so an entry that writes one number keeps the rest; see {@link PresetConfig}).
 *
 * <p>Every {@code KeyedCodec} field name is PascalCase (the constructor rejects a
 * lower-case first letter at static init, throwing at server start). The 13
 * {@link RuleSet} knobs map straight onto the unchanged {@link RuleSet} builder via
 * {@link #toRuleSet(String)}; {@code InventoryMode} / {@code HunterArchetype} are the
 * preset-level gameplay metadata. The CROSS-CUTTING {@code NameKey} / {@code Enabled} /
 * {@code RewardOnExit} live ONLY on the co-keyed common {@code InstancePresetAsset}
 * ({@code Server/ZiggfreedCommon/Instances/}), never here - the two are field-disjoint
 * over the shared preset id.
 *
 * <p>Pack JSON shape (all fields optional; absent = the Nightmare-baseline default
 * from the {@link RuleSet} builder):
 * <pre>{@code
 * { "Name": "Nightmare",
 *   "ReviveStyle": "COOP_RESCUE", "MaxDowns": 1, "BleedOutSeconds": 30,
 *   "HunterCount": 1, "HunterSpeedBase": 1.0, "HunterSpeedMax": 1.35,
 *   "ShrineBase": 2, "ShrinePerPlayer": 1, "CaveShrineCount": 2,
 *   "RoundCapSeconds": 900, "PrepSeconds": 30, "CorruptionPerSecond": 0.0014,
 *   "CorruptionPerShrine": 0.12, "ShrineRelightSeconds": 6.0,
 *   "InventoryMode": "PRESERVE_AND_STRIP", "HunterArchetype": "stalker",
 *   "Baseline": 1000, "ParTimeSeconds": 420, "TimePointsPerSecond": 5.0,
 *   "DamagePointsPerHp": 8.0, "DamageBudget": 200.0, "StunBonusPer": 50,
 *   "ShrineBonusPer": 75, "AllShrinesBonus": 500,
 *   "JumpscareEnabled": true, "JumpscareBeatId": "jumpscare",
 *   "JumpscareShakeIntensity": 0.7, "JumpscareCooldownSeconds": 12,
 *   "WinSoundId": "SFX_Discovery_Z1_Medium", "LoseSoundId": "SFX_Hedera_Scream" }
 * }</pre>
 *
 * <p>{@code WinSoundId} is the {@code SoundEvent} id played to each survivor on a round win (the
 * extraction fanfare; absent = the {@link RuleSet} default {@code SFX_Discovery_Z1_Medium}), and
 * {@code LoseSoundId} the id played to each present survivor on a round loss (the defeat stinger;
 * absent = the {@link RuleSet} default {@code SFX_Hedera_Scream}, a vanilla Void scream). Both play
 * through the ziggfreed-common {@code Sound3D} seam in {@code ChaseRoundMode.onResolve}.
 *
 * <p>The 4 jumpscare knobs are per-game-mode: {@code JumpscareEnabled} toggles the proximity/alert
 * scare; {@code JumpscareBeatId} names a ziggfreed-common {@code BandedEffect} one-shot (overlay
 * {@code EntityEffect} + scream + camera shake bundled), so a preset can use a different overlay/shake
 * beat per mode (absent = the first authored one-shot); {@code JumpscareShakeIntensity} overrides that
 * beat's shake strength (0..1); {@code JumpscareCooldownSeconds} throttles it. Read by {@code ScareDirector}.
 *
 * <p>The 8 scoring knobs ({@code Baseline}..{@code AllShrinesBonus}) drive the asset-driven,
 * per-difficulty round scoring (see {@code score/ScoringConfig}): each absent keeps the
 * {@link ScoringConfig} default, so a preset can reward speed/caution/aggression/devotion
 * differently. {@code toRuleSet} folds them into the {@link RuleSet}'s {@link RuleSet#scoring()}.
 */
public final class RoundPresetAsset
        implements JsonAssetWithMap<String, DefaultAssetMap<String, RoundPresetAsset>> {

    /** Sentinel for "field absent" on the optional int / long / double knobs (MIN_VALUE / NaN = use the builder default). */
    private static final int UNSET_INT = Integer.MIN_VALUE;
    private static final long UNSET_LONG = Long.MIN_VALUE;
    private static final double UNSET_DOUBLE = Double.NaN;

    private String id;
    private AssetExtraInfo.Data data;

    @Nullable private String worldStructure;
    @Nullable private String reviveStyle;
    @Nullable private String inventoryMode;
    @Nullable private String hunterArchetype;
    @Nullable private String[] mutators;

    private int maxDowns = UNSET_INT;
    private int bleedOutSeconds = UNSET_INT;
    private int hunterCount = UNSET_INT;
    private int maxHunters = UNSET_INT;
    private double hunterSpeedBase = UNSET_DOUBLE;
    private double hunterSpeedMax = UNSET_DOUBLE;
    private int shrineBase = UNSET_INT;
    private int shrinePerPlayer = UNSET_INT;
    private int caveShrineCount = UNSET_INT;
    private int roundCapSeconds = UNSET_INT;
    private int prepSeconds = UNSET_INT;
    private double corruptionPerSecond = UNSET_DOUBLE;
    private double corruptionPerShrine = UNSET_DOUBLE;
    private double shrineRelightSeconds = UNSET_DOUBLE;
    // 1.4.0 Moonbloom loop knobs.
    private int cleanseCost = UNSET_INT;
    private long stunDurationMs = UNSET_LONG;
    // Per-throwable damage overrides keyed by hit tag, the thrown item's id that its burst carries in
    // "Tags": {"Hit": [...]} (null = absent = each burst's authored damage stands).
    @Nullable private Map<String, Double> throwableDamage;
    // Per-gather health-restore overrides keyed by gathered shroom item id (null = absent = no gather heal).
    @Nullable private Map<String, Double> gatherHealthRestore;
    @Nullable private String throwMode;
    private int moonbloomPerShrine = UNSET_INT;
    private int moonbloomScatter = UNSET_INT;
    private int moonbloomRespawnCount = UNSET_INT;
    @Nullable private int[] moonbloomRespawnAtSeconds;
    // Matchmaking party knobs (the queue's min/max seats; max clamps to the arena budget).
    private int minParty = UNSET_INT;
    private int maxParty = UNSET_INT;
    // Exit map marker toggle (null = absent = the RuleSet default = on; Hardcore authors false).
    @Nullable private Boolean exitMarker;
    // Shrine-discovery marker knobs (null/NaN = absent = the RuleSet default). ShrineDiscovery is the
    // trigger (OFF/ON_INTERACT/PROXIMITY); ShrineDiscoveryVisibility is who sees it (SELF/ALL aliases,
    // or PER_PLAYER/SHARED); ShrineDiscoveryRadius is the PROXIMITY reveal distance.
    @Nullable private String shrineDiscovery;
    @Nullable private String shrineDiscoveryVisibility;
    private double shrineDiscoveryRadius = UNSET_DOUBLE;
    // Co-op extraction knobs (null/NaN = absent = the RuleSet default). ExtractionMode is WHO must hold
    // the platform (ALL_MOBILE / EVERYONE); ExtractionHoldSeconds is how long the group holds it together.
    @Nullable private String extractionMode;
    private double extractionHoldSeconds = UNSET_DOUBLE;
    // Boss capstone toggle + id (null = absent = the RuleSet default = off / no boss). The harder presets
    // author BossEnabled=true; BossId is the ENCOUNTER SCRIPT id the round stands up at the gate (the file
    // name under Server/EncounterManager, case-sensitive, e.g. KweebecNightmare_Warden_Encounter; a script
    // shares its id namespace with every NPC role, so it can never carry a role's name); BossBarsGate=true
    // holds the Heartwood Gate shut until the boss is defeated (else the boss is a pure obstacle beside an
    // already-open gate). BossMarker toggles the boss world-map marker (default on, mirrors ExitMarker);
    // BossHealthMultiplier is the per-difficulty flat MAX-health scale (default 1.0), handed to the
    // framework as the run multiplier its binding row's party scale composes with.
    @Nullable private Boolean bossEnabled;
    @Nullable private String bossId;
    @Nullable private Boolean bossBarsGate;
    @Nullable private Boolean bossMarker;
    private double bossHealthMultiplier = UNSET_DOUBLE;
    // Jumpscare beat knobs (null/UNSET = absent = the RuleSet default). JumpscareEnabled toggles the
    // proximity/alert scare; JumpscareBeatId names a ziggfreed-common BandedEffect one-shot (overlay
    // EntityEffect + scream + camera shake) so a preset can use a different overlay/intensity per mode;
    // JumpscareShakeIntensity overrides the beat's shake strength; JumpscareCooldownSeconds throttles it.
    @Nullable private Boolean jumpscareEnabled;
    @Nullable private String jumpscareBeatId;
    private double jumpscareShakeIntensity = UNSET_DOUBLE;
    private int jumpscareCooldownSeconds = UNSET_INT;
    // Win fanfare SoundEvent id played to each survivor on a round win (null/blank = the RuleSet default).
    @Nullable private String winSoundId;
    // Lose stinger SoundEvent id played to each present survivor on a round loss (null/blank = the RuleSet default).
    @Nullable private String loseSoundId;
    // Per-preset scoring weights (each absent = the ScoringConfig default). The asset-driven
    // scoring calculation: a preset may reward speed/caution/aggression/devotion differently.
    private int scoreBaseline = UNSET_INT;
    private int parTimeSeconds = UNSET_INT;
    private double timePointsPerSecond = UNSET_DOUBLE;
    private double damagePointsPerHp = UNSET_DOUBLE;
    private double damageBudget = UNSET_DOUBLE;
    private int stunBonusPer = UNSET_INT;
    private int shrineBonusPer = UNSET_INT;
    private int allShrinesBonus = UNSET_INT;
    // --- PvP shared (Clash + Domination): null/UNSET = absent = the RuleSet default ---
    private int teamSize = UNSET_INT;
    @Nullable private Boolean friendlyFire;
    @Nullable private String modelSwapId;
    private double modelSwapScale = UNSET_DOUBLE;
    @Nullable private String arenaId;
    @Nullable private String arenaTag;
    // --- Clash knobs ---
    @Nullable private String winCondition;
    @Nullable private String respawnPolicy;
    private int respawnDelaySeconds = UNSET_INT;
    private int maxLives = UNSET_INT;
    private int scoreToWin = UNSET_INT;
    private int suddenDeathSeconds = UNSET_INT;
    private int mushroomCadenceSeconds = UNSET_INT;
    private int mushroomWaveCount = UNSET_INT;
    private int mushroomMaxAlive = UNSET_INT;
    @Nullable private String[] mushroomCycle;
    // --- Domination knobs ---
    private int dominationScoreToWin = UNSET_INT;
    private double dominationPointHoldSeconds = UNSET_DOUBLE;
    private int dominationAccrualPerSecond = UNSET_INT;
    private double dominationPointRadius = UNSET_DOUBLE;
    @Nullable private String dominationContestRule;
    @Nullable private Boolean dominationCaptureNeutralizes;
    private int dominationRespawnDelaySeconds = UNSET_INT;

    public static final AssetBuilderCodec<String, RoundPresetAsset> CODEC = AssetBuilderCodec.builder(
                    RoundPresetAsset.class,
                    RoundPresetAsset::new,
                    Codec.STRING,
                    (a, id) -> a.id = id,
                    a -> a.id,
                    (a, extra) -> a.data = extra,
                    a -> a.data)
            // Name is an optional human-readable echo of the asset key (the
            // authoritative key is the filename) - consumed by a no-op setter so it
            // doesn't trip the "Unused key(s)" warning, and emitted on encode.
            .append(new KeyedCodec<>("Name", Codec.STRING, false),
                    (a, name) -> { /* no-op - id already comes from the filename */ },
                    a -> a.id)
            .add()
            .appendInherited(new KeyedCodec<>("WorldStructure", Codec.STRING, false), (a, v) -> a.worldStructure = v, a -> a.worldStructure, (a, p) -> a.worldStructure = p.worldStructure)
            .add()
            .appendInherited(new KeyedCodec<>("ReviveStyle", Codec.STRING, false), (a, v) -> a.reviveStyle = v, a -> a.reviveStyle, (a, p) -> a.reviveStyle = p.reviveStyle)
            .add()
            .appendInherited(new KeyedCodec<>("MaxDowns", Codec.INTEGER, false), (a, v) -> a.maxDowns = v, a -> opt(a.maxDowns), (a, p) -> a.maxDowns = p.maxDowns)
            .add()
            .appendInherited(new KeyedCodec<>("BleedOutSeconds", Codec.INTEGER, false), (a, v) -> a.bleedOutSeconds = v, a -> opt(a.bleedOutSeconds), (a, p) -> a.bleedOutSeconds = p.bleedOutSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("HunterCount", Codec.INTEGER, false), (a, v) -> a.hunterCount = v, a -> opt(a.hunterCount), (a, p) -> a.hunterCount = p.hunterCount)
            .add()
            .appendInherited(new KeyedCodec<>("MaxHunters", Codec.INTEGER, false), (a, v) -> a.maxHunters = v, a -> opt(a.maxHunters), (a, p) -> a.maxHunters = p.maxHunters)
            .add()
            .appendInherited(new KeyedCodec<>("HunterSpeedBase", Codec.DOUBLE, false), (a, v) -> a.hunterSpeedBase = v, a -> opt(a.hunterSpeedBase), (a, p) -> a.hunterSpeedBase = p.hunterSpeedBase)
            .add()
            .appendInherited(new KeyedCodec<>("HunterSpeedMax", Codec.DOUBLE, false), (a, v) -> a.hunterSpeedMax = v, a -> opt(a.hunterSpeedMax), (a, p) -> a.hunterSpeedMax = p.hunterSpeedMax)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineBase", Codec.INTEGER, false), (a, v) -> a.shrineBase = v, a -> opt(a.shrineBase), (a, p) -> a.shrineBase = p.shrineBase)
            .add()
            .appendInherited(new KeyedCodec<>("ShrinePerPlayer", Codec.INTEGER, false), (a, v) -> a.shrinePerPlayer = v, a -> opt(a.shrinePerPlayer), (a, p) -> a.shrinePerPlayer = p.shrinePerPlayer)
            .add()
            .appendInherited(new KeyedCodec<>("CaveShrineCount", Codec.INTEGER, false), (a, v) -> a.caveShrineCount = v, a -> opt(a.caveShrineCount), (a, p) -> a.caveShrineCount = p.caveShrineCount)
            .add()
            .appendInherited(new KeyedCodec<>("RoundCapSeconds", Codec.INTEGER, false), (a, v) -> a.roundCapSeconds = v, a -> opt(a.roundCapSeconds), (a, p) -> a.roundCapSeconds = p.roundCapSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("PrepSeconds", Codec.INTEGER, false), (a, v) -> a.prepSeconds = v, a -> opt(a.prepSeconds), (a, p) -> a.prepSeconds = p.prepSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("CorruptionPerSecond", Codec.DOUBLE, false), (a, v) -> a.corruptionPerSecond = v, a -> opt(a.corruptionPerSecond), (a, p) -> a.corruptionPerSecond = p.corruptionPerSecond)
            .add()
            .appendInherited(new KeyedCodec<>("CorruptionPerShrine", Codec.DOUBLE, false), (a, v) -> a.corruptionPerShrine = v, a -> opt(a.corruptionPerShrine), (a, p) -> a.corruptionPerShrine = p.corruptionPerShrine)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineRelightSeconds", Codec.DOUBLE, false), (a, v) -> a.shrineRelightSeconds = v, a -> opt(a.shrineRelightSeconds), (a, p) -> a.shrineRelightSeconds = p.shrineRelightSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("InventoryMode", Codec.STRING, false), (a, v) -> a.inventoryMode = v, a -> a.inventoryMode, (a, p) -> a.inventoryMode = p.inventoryMode)
            .add()
            .appendInherited(new KeyedCodec<>("HunterArchetype", Codec.STRING, false), (a, v) -> a.hunterArchetype = v, a -> a.hunterArchetype, (a, p) -> a.hunterArchetype = p.hunterArchetype)
            .add()
            .appendInherited(new KeyedCodec<>("Mutators", Codec.STRING_ARRAY, false), (a, v) -> a.mutators = v, a -> a.mutators, (a, p) -> a.mutators = p.mutators)
            .add()
            .appendInherited(new KeyedCodec<>("CleanseCost", Codec.INTEGER, false), (a, v) -> a.cleanseCost = v, a -> opt(a.cleanseCost), (a, p) -> a.cleanseCost = p.cleanseCost)
            .add()
            .appendInherited(new KeyedCodec<>("StunDurationMs", Codec.LONG, false), (a, v) -> a.stunDurationMs = v, a -> opt(a.stunDurationMs), (a, p) -> a.stunDurationMs = p.stunDurationMs)
            .add()
            .appendInherited(new KeyedCodec<>("ThrowableDamage", new InheritMapCodec<>(Codec.DOUBLE, HashMap::new), false), (a, v) -> a.throwableDamage = v, a -> a.throwableDamage, (a, p) -> a.throwableDamage = p.throwableDamage)
            .documentation("The damage a thrown bloom's hit deals to a mob in this preset's rounds, keyed by the hit tag its burst carries (the thrown item's id, such as KweebecNightmare_Emberbloom). A bloom left out keeps its burst's own damage.")
            .add()
            .appendInherited(new KeyedCodec<>("GatherHealthRestore", new InheritMapCodec<>(Codec.DOUBLE, HashMap::new), false), (a, v) -> a.gatherHealthRestore = v, a -> a.gatherHealthRestore, (a, p) -> a.gatherHealthRestore = p.gatherHealthRestore)
            .add()
            .appendInherited(new KeyedCodec<>("ThrowMode", Codec.STRING, false), (a, v) -> a.throwMode = v, a -> a.throwMode, (a, p) -> a.throwMode = p.throwMode)
            .add()
            .appendInherited(new KeyedCodec<>("MoonbloomPerShrine", Codec.INTEGER, false), (a, v) -> a.moonbloomPerShrine = v, a -> opt(a.moonbloomPerShrine), (a, p) -> a.moonbloomPerShrine = p.moonbloomPerShrine)
            .add()
            .appendInherited(new KeyedCodec<>("MoonbloomScatter", Codec.INTEGER, false), (a, v) -> a.moonbloomScatter = v, a -> opt(a.moonbloomScatter), (a, p) -> a.moonbloomScatter = p.moonbloomScatter)
            .add()
            .appendInherited(new KeyedCodec<>("MoonbloomRespawnCount", Codec.INTEGER, false), (a, v) -> a.moonbloomRespawnCount = v, a -> opt(a.moonbloomRespawnCount), (a, p) -> a.moonbloomRespawnCount = p.moonbloomRespawnCount)
            .add()
            .appendInherited(new KeyedCodec<>("MoonbloomRespawnAtSeconds", Codec.INT_ARRAY, false), (a, v) -> a.moonbloomRespawnAtSeconds = v, a -> a.moonbloomRespawnAtSeconds, (a, p) -> a.moonbloomRespawnAtSeconds = p.moonbloomRespawnAtSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("MinParty", Codec.INTEGER, false), (a, v) -> a.minParty = v, a -> opt(a.minParty), (a, p) -> a.minParty = p.minParty)
            .add()
            .appendInherited(new KeyedCodec<>("MaxParty", Codec.INTEGER, false), (a, v) -> a.maxParty = v, a -> opt(a.maxParty), (a, p) -> a.maxParty = p.maxParty)
            .add()
            .appendInherited(new KeyedCodec<>("ExitMarker", Codec.BOOLEAN, false), (a, v) -> a.exitMarker = v, a -> a.exitMarker, (a, p) -> a.exitMarker = p.exitMarker)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineDiscovery", Codec.STRING, false), (a, v) -> a.shrineDiscovery = v, a -> a.shrineDiscovery, (a, p) -> a.shrineDiscovery = p.shrineDiscovery)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineDiscoveryVisibility", Codec.STRING, false), (a, v) -> a.shrineDiscoveryVisibility = v, a -> a.shrineDiscoveryVisibility, (a, p) -> a.shrineDiscoveryVisibility = p.shrineDiscoveryVisibility)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineDiscoveryRadius", Codec.DOUBLE, false), (a, v) -> a.shrineDiscoveryRadius = v, a -> opt(a.shrineDiscoveryRadius), (a, p) -> a.shrineDiscoveryRadius = p.shrineDiscoveryRadius)
            .add()
            .appendInherited(new KeyedCodec<>("ExtractionMode", Codec.STRING, false), (a, v) -> a.extractionMode = v, a -> a.extractionMode, (a, p) -> a.extractionMode = p.extractionMode)
            .add()
            .appendInherited(new KeyedCodec<>("ExtractionHoldSeconds", Codec.DOUBLE, false), (a, v) -> a.extractionHoldSeconds = v, a -> opt(a.extractionHoldSeconds), (a, p) -> a.extractionHoldSeconds = p.extractionHoldSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("BossEnabled", Codec.BOOLEAN, false), (a, v) -> a.bossEnabled = v, a -> a.bossEnabled, (a, p) -> a.bossEnabled = p.bossEnabled)
            .add()
            .appendInherited(new KeyedCodec<>("BossId", Codec.STRING, false), (a, v) -> a.bossId = v, a -> a.bossId, (a, p) -> a.bossId = p.bossId)
            .add()
            .appendInherited(new KeyedCodec<>("BossBarsGate", Codec.BOOLEAN, false), (a, v) -> a.bossBarsGate = v, a -> a.bossBarsGate, (a, p) -> a.bossBarsGate = p.bossBarsGate)
            .add()
            .appendInherited(new KeyedCodec<>("BossMarker", Codec.BOOLEAN, false), (a, v) -> a.bossMarker = v, a -> a.bossMarker, (a, p) -> a.bossMarker = p.bossMarker)
            .add()
            .appendInherited(new KeyedCodec<>("BossHealthMultiplier", Codec.DOUBLE, false), (a, v) -> a.bossHealthMultiplier = v, a -> opt(a.bossHealthMultiplier), (a, p) -> a.bossHealthMultiplier = p.bossHealthMultiplier)
            .add()
            .appendInherited(new KeyedCodec<>("JumpscareEnabled", Codec.BOOLEAN, false), (a, v) -> a.jumpscareEnabled = v, a -> a.jumpscareEnabled, (a, p) -> a.jumpscareEnabled = p.jumpscareEnabled)
            .add()
            .appendInherited(new KeyedCodec<>("JumpscareBeatId", Codec.STRING, false), (a, v) -> a.jumpscareBeatId = v, a -> a.jumpscareBeatId, (a, p) -> a.jumpscareBeatId = p.jumpscareBeatId)
            .add()
            .appendInherited(new KeyedCodec<>("JumpscareShakeIntensity", Codec.DOUBLE, false), (a, v) -> a.jumpscareShakeIntensity = v, a -> opt(a.jumpscareShakeIntensity), (a, p) -> a.jumpscareShakeIntensity = p.jumpscareShakeIntensity)
            .add()
            .appendInherited(new KeyedCodec<>("JumpscareCooldownSeconds", Codec.INTEGER, false), (a, v) -> a.jumpscareCooldownSeconds = v, a -> opt(a.jumpscareCooldownSeconds), (a, p) -> a.jumpscareCooldownSeconds = p.jumpscareCooldownSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("WinSoundId", Codec.STRING, false), (a, v) -> a.winSoundId = v, a -> a.winSoundId, (a, p) -> a.winSoundId = p.winSoundId)
            .add()
            .appendInherited(new KeyedCodec<>("LoseSoundId", Codec.STRING, false), (a, v) -> a.loseSoundId = v, a -> a.loseSoundId, (a, p) -> a.loseSoundId = p.loseSoundId)
            .add()
            .appendInherited(new KeyedCodec<>("Baseline", Codec.INTEGER, false), (a, v) -> a.scoreBaseline = v, a -> opt(a.scoreBaseline), (a, p) -> a.scoreBaseline = p.scoreBaseline)
            .add()
            .appendInherited(new KeyedCodec<>("ParTimeSeconds", Codec.INTEGER, false), (a, v) -> a.parTimeSeconds = v, a -> opt(a.parTimeSeconds), (a, p) -> a.parTimeSeconds = p.parTimeSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("TimePointsPerSecond", Codec.DOUBLE, false), (a, v) -> a.timePointsPerSecond = v, a -> opt(a.timePointsPerSecond), (a, p) -> a.timePointsPerSecond = p.timePointsPerSecond)
            .add()
            .appendInherited(new KeyedCodec<>("DamagePointsPerHp", Codec.DOUBLE, false), (a, v) -> a.damagePointsPerHp = v, a -> opt(a.damagePointsPerHp), (a, p) -> a.damagePointsPerHp = p.damagePointsPerHp)
            .add()
            .appendInherited(new KeyedCodec<>("DamageBudget", Codec.DOUBLE, false), (a, v) -> a.damageBudget = v, a -> opt(a.damageBudget), (a, p) -> a.damageBudget = p.damageBudget)
            .add()
            .appendInherited(new KeyedCodec<>("StunBonusPer", Codec.INTEGER, false), (a, v) -> a.stunBonusPer = v, a -> opt(a.stunBonusPer), (a, p) -> a.stunBonusPer = p.stunBonusPer)
            .add()
            .appendInherited(new KeyedCodec<>("ShrineBonusPer", Codec.INTEGER, false), (a, v) -> a.shrineBonusPer = v, a -> opt(a.shrineBonusPer), (a, p) -> a.shrineBonusPer = p.shrineBonusPer)
            .add()
            .appendInherited(new KeyedCodec<>("AllShrinesBonus", Codec.INTEGER, false), (a, v) -> a.allShrinesBonus = v, a -> opt(a.allShrinesBonus), (a, p) -> a.allShrinesBonus = p.allShrinesBonus)
            .add()
            // --- PvP shared (Clash + Domination) ---
            .appendInherited(new KeyedCodec<>("TeamSize", Codec.INTEGER, false), (a, v) -> a.teamSize = v, a -> opt(a.teamSize), (a, p) -> a.teamSize = p.teamSize)
            .add()
            .appendInherited(new KeyedCodec<>("FriendlyFire", Codec.BOOLEAN, false), (a, v) -> a.friendlyFire = v, a -> a.friendlyFire, (a, p) -> a.friendlyFire = p.friendlyFire)
            .add()
            .appendInherited(new KeyedCodec<>("ModelSwapId", Codec.STRING, false), (a, v) -> a.modelSwapId = v, a -> a.modelSwapId, (a, p) -> a.modelSwapId = p.modelSwapId)
            .add()
            .appendInherited(new KeyedCodec<>("ModelSwapScale", Codec.DOUBLE, false), (a, v) -> a.modelSwapScale = v, a -> opt(a.modelSwapScale), (a, p) -> a.modelSwapScale = p.modelSwapScale)
            .add()
            .appendInherited(new KeyedCodec<>("ArenaId", Codec.STRING, false), (a, v) -> a.arenaId = v, a -> a.arenaId, (a, p) -> a.arenaId = p.arenaId)
            .add()
            .appendInherited(new KeyedCodec<>("ArenaTag", Codec.STRING, false), (a, v) -> a.arenaTag = v, a -> a.arenaTag, (a, p) -> a.arenaTag = p.arenaTag)
            .add()
            // --- Clash ---
            .appendInherited(new KeyedCodec<>("WinCondition", Codec.STRING, false), (a, v) -> a.winCondition = v, a -> a.winCondition, (a, p) -> a.winCondition = p.winCondition)
            .add()
            .appendInherited(new KeyedCodec<>("RespawnPolicy", Codec.STRING, false), (a, v) -> a.respawnPolicy = v, a -> a.respawnPolicy, (a, p) -> a.respawnPolicy = p.respawnPolicy)
            .add()
            .appendInherited(new KeyedCodec<>("RespawnDelaySeconds", Codec.INTEGER, false), (a, v) -> a.respawnDelaySeconds = v, a -> opt(a.respawnDelaySeconds), (a, p) -> a.respawnDelaySeconds = p.respawnDelaySeconds)
            .add()
            .appendInherited(new KeyedCodec<>("MaxLives", Codec.INTEGER, false), (a, v) -> a.maxLives = v, a -> opt(a.maxLives), (a, p) -> a.maxLives = p.maxLives)
            .add()
            .appendInherited(new KeyedCodec<>("ScoreToWin", Codec.INTEGER, false), (a, v) -> a.scoreToWin = v, a -> opt(a.scoreToWin), (a, p) -> a.scoreToWin = p.scoreToWin)
            .add()
            .appendInherited(new KeyedCodec<>("SuddenDeathSeconds", Codec.INTEGER, false), (a, v) -> a.suddenDeathSeconds = v, a -> opt(a.suddenDeathSeconds), (a, p) -> a.suddenDeathSeconds = p.suddenDeathSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("MushroomCadenceSeconds", Codec.INTEGER, false), (a, v) -> a.mushroomCadenceSeconds = v, a -> opt(a.mushroomCadenceSeconds), (a, p) -> a.mushroomCadenceSeconds = p.mushroomCadenceSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("MushroomWaveCount", Codec.INTEGER, false), (a, v) -> a.mushroomWaveCount = v, a -> opt(a.mushroomWaveCount), (a, p) -> a.mushroomWaveCount = p.mushroomWaveCount)
            .add()
            .appendInherited(new KeyedCodec<>("MushroomMaxAlive", Codec.INTEGER, false), (a, v) -> a.mushroomMaxAlive = v, a -> opt(a.mushroomMaxAlive), (a, p) -> a.mushroomMaxAlive = p.mushroomMaxAlive)
            .add()
            .appendInherited(new KeyedCodec<>("MushroomCycle", Codec.STRING_ARRAY, false), (a, v) -> a.mushroomCycle = v, a -> a.mushroomCycle, (a, p) -> a.mushroomCycle = p.mushroomCycle)
            .add()
            // --- Domination ---
            .appendInherited(new KeyedCodec<>("DominationScoreToWin", Codec.INTEGER, false), (a, v) -> a.dominationScoreToWin = v, a -> opt(a.dominationScoreToWin), (a, p) -> a.dominationScoreToWin = p.dominationScoreToWin)
            .add()
            .appendInherited(new KeyedCodec<>("DominationPointHoldSeconds", Codec.DOUBLE, false), (a, v) -> a.dominationPointHoldSeconds = v, a -> opt(a.dominationPointHoldSeconds), (a, p) -> a.dominationPointHoldSeconds = p.dominationPointHoldSeconds)
            .add()
            .appendInherited(new KeyedCodec<>("DominationAccrualPerSecond", Codec.INTEGER, false), (a, v) -> a.dominationAccrualPerSecond = v, a -> opt(a.dominationAccrualPerSecond), (a, p) -> a.dominationAccrualPerSecond = p.dominationAccrualPerSecond)
            .add()
            .appendInherited(new KeyedCodec<>("DominationPointRadius", Codec.DOUBLE, false), (a, v) -> a.dominationPointRadius = v, a -> opt(a.dominationPointRadius), (a, p) -> a.dominationPointRadius = p.dominationPointRadius)
            .add()
            .appendInherited(new KeyedCodec<>("DominationContestRule", Codec.STRING, false), (a, v) -> a.dominationContestRule = v, a -> a.dominationContestRule, (a, p) -> a.dominationContestRule = p.dominationContestRule)
            .add()
            .appendInherited(new KeyedCodec<>("DominationCaptureNeutralizes", Codec.BOOLEAN, false), (a, v) -> a.dominationCaptureNeutralizes = v, a -> a.dominationCaptureNeutralizes, (a, p) -> a.dominationCaptureNeutralizes = p.dominationCaptureNeutralizes)
            .add()
            .appendInherited(new KeyedCodec<>("DominationRespawnDelaySeconds", Codec.INTEGER, false), (a, v) -> a.dominationRespawnDelaySeconds = v, a -> opt(a.dominationRespawnDelaySeconds), (a, p) -> a.dominationRespawnDelaySeconds = p.dominationRespawnDelaySeconds)
            .add()
            .build();

    public RoundPresetAsset() {
    }

    /** The encode view of an int leaf: null while it is unset, so a read-back never shows the sentinel. */
    @Nullable
    private static Integer opt(int v) {
        return v == UNSET_INT ? null : v;
    }

    /** The encode view of a long leaf: null while it is unset. */
    @Nullable
    private static Long opt(long v) {
        return v == UNSET_LONG ? null : v;
    }

    /** The encode view of a double leaf: null while it is unset. */
    @Nullable
    private static Double opt(double v) {
        return Double.isNaN(v) ? null : v;
    }

    @Override
    public String getId() {
        return id;
    }

    /**
     * Ids of the {@link MutatorAsset}s this preset applies on top of its base
     * {@link RuleSet} (resolved + stacked in {@link PresetConfig#resolve(String)}).
     * An empty array (the default) means a plain preset with no mutators; an unknown
     * id is skipped during the fold. The deltas are additive + commutative, so list
     * order does not matter.
     */
    @Nonnull
    public String[] mutators() {
        return mutators != null ? mutators : new String[0];
    }

    /**
     * Build the unchanged runtime {@link RuleSet} from this asset's fields. Any knob
     * left UNSET (absent in the JSON) keeps the {@link RuleSet.Builder} default (the
     * Nightmare baseline), so a partial preset only overrides what it authors.
     *
     * @param presetId the preset id (asset key on the pack layer, map key on the owner layer)
     */
    @Nonnull
    public RuleSet toRuleSet(@Nonnull String presetId) {
        RuleSet.Builder b = RuleSet.builder(presetId.toLowerCase(Locale.ROOT));
        if (worldStructure != null && !worldStructure.isBlank()) {
            b.worldStructure(worldStructure);
        }
        if (reviveStyle != null) {
            b.reviveStyle(ReviveStyle.fromString(reviveStyle));
        }
        if (maxDowns != UNSET_INT) {
            b.maxDowns(maxDowns);
        }
        if (bleedOutSeconds != UNSET_INT) {
            b.bleedOutSeconds(bleedOutSeconds);
        }
        if (hunterCount != UNSET_INT) {
            b.hunterCount(hunterCount);
        }
        if (maxHunters != UNSET_INT) {
            b.maxHunters(maxHunters);
        }
        // hunterSpeed is a paired setter; only override when at least one band is authored.
        if (!Double.isNaN(hunterSpeedBase) || !Double.isNaN(hunterSpeedMax)) {
            double base = Double.isNaN(hunterSpeedBase) ? 1.0 : hunterSpeedBase;
            double max = Double.isNaN(hunterSpeedMax) ? base : hunterSpeedMax;
            b.hunterSpeed(base, max);
        }
        // shrines is a paired setter; only override when at least one is authored.
        if (shrineBase != UNSET_INT || shrinePerPlayer != UNSET_INT) {
            int base = shrineBase != UNSET_INT ? shrineBase : 2;
            int per = shrinePerPlayer != UNSET_INT ? shrinePerPlayer : 1;
            b.shrines(base, per);
        }
        if (caveShrineCount != UNSET_INT) {
            b.caveShrineCount(caveShrineCount);
        }
        if (roundCapSeconds != UNSET_INT) {
            b.roundCapSeconds(roundCapSeconds);
        }
        if (prepSeconds != UNSET_INT) {
            b.prepSeconds(prepSeconds);
        }
        if (!Double.isNaN(corruptionPerSecond)) {
            b.corruptionPerSecond(corruptionPerSecond);
        }
        if (!Double.isNaN(corruptionPerShrine)) {
            b.corruptionPerShrine(corruptionPerShrine);
        }
        if (!Double.isNaN(shrineRelightSeconds)) {
            b.shrineRelightSeconds(shrineRelightSeconds);
        }
        b.inventoryMode(InventoryMode.fromString(inventoryMode));
        if (hunterArchetype != null && !hunterArchetype.isBlank()) {
            b.hunterArchetype(hunterArchetype.toLowerCase(Locale.ROOT));
        }
        // Moonbloom loop knobs (each absent = the RuleSet builder default).
        if (cleanseCost != UNSET_INT) {
            b.cleanseCost(cleanseCost);
        }
        if (stunDurationMs != UNSET_LONG) {
            b.stunDurationMs(stunDurationMs);
        }
        if (throwableDamage != null && !throwableDamage.isEmpty()) {
            b.throwableDamage(throwableDamage);
        }
        if (gatherHealthRestore != null && !gatherHealthRestore.isEmpty()) {
            b.gatherHealthRestore(gatherHealthRestore);
        }
        if (throwMode != null && !throwMode.isBlank()) {
            b.throwMode(ThrowMode.fromString(throwMode));
        }
        if (moonbloomPerShrine != UNSET_INT) {
            b.moonbloomPerShrine(moonbloomPerShrine);
        }
        if (moonbloomScatter != UNSET_INT) {
            b.moonbloomScatter(moonbloomScatter);
        }
        if (moonbloomRespawnCount != UNSET_INT) {
            b.moonbloomRespawnCount(moonbloomRespawnCount);
        }
        if (moonbloomRespawnAtSeconds != null) {
            b.moonbloomRespawnAtSeconds(moonbloomRespawnAtSeconds);
        }
        if (minParty != UNSET_INT) {
            b.minParty(minParty);
        }
        if (maxParty != UNSET_INT) {
            b.maxParty(maxParty);
        }
        if (exitMarker != null) {
            b.exitMarker(exitMarker);
        }
        if (shrineDiscovery != null && !shrineDiscovery.isBlank()) {
            try {
                b.shrineDiscovery(DiscoveryMode.valueOf(shrineDiscovery.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException ignored) {
                // Unknown trigger -> keep the builder default (ON_INTERACT).
            }
        }
        MapDiscovery.Visibility vis = parseVisibility(shrineDiscoveryVisibility);
        if (vis != null) {
            b.shrineDiscoveryVisibility(vis);
        }
        if (!Double.isNaN(shrineDiscoveryRadius)) {
            b.shrineDiscoveryRadius(shrineDiscoveryRadius);
        }
        if (extractionMode != null && !extractionMode.isBlank()) {
            b.extractionMode(ExtractionMode.fromString(extractionMode));
        }
        if (!Double.isNaN(extractionHoldSeconds)) {
            b.extractionHoldSeconds(extractionHoldSeconds);
        }
        if (bossEnabled != null) {
            b.bossEnabled(bossEnabled);
        }
        if (bossId != null && !bossId.isBlank()) {
            // An encounter script id is case-sensitive (it is the file name the engine indexed), so it is
            // carried verbatim: folding it would make every preset's boss unresolvable.
            b.bossId(bossId);
        }
        if (bossBarsGate != null) {
            b.bossBarsGate(bossBarsGate);
        }
        if (bossMarker != null) {
            b.bossMarker(bossMarker);
        }
        if (!Double.isNaN(bossHealthMultiplier)) {
            b.bossHealthMultiplier(bossHealthMultiplier);
        }
        if (jumpscareEnabled != null) {
            b.jumpscareEnabled(jumpscareEnabled);
        }
        if (jumpscareBeatId != null && !jumpscareBeatId.isBlank()) {
            b.jumpscareBeatId(jumpscareBeatId);
        }
        if (!Double.isNaN(jumpscareShakeIntensity)) {
            b.jumpscareShakeIntensity(jumpscareShakeIntensity);
        }
        if (jumpscareCooldownSeconds != UNSET_INT) {
            b.jumpscareCooldownSeconds(jumpscareCooldownSeconds);
        }
        if (winSoundId != null && !winSoundId.isBlank()) {
            b.winSoundId(winSoundId);
        }
        if (loseSoundId != null && !loseSoundId.isBlank()) {
            b.loseSoundId(loseSoundId);
        }
        // --- PvP shared (Clash + Domination) ---
        if (teamSize != UNSET_INT) {
            b.teamSize(teamSize);
        }
        if (friendlyFire != null) {
            b.friendlyFire(friendlyFire);
        }
        if (modelSwapId != null) {
            b.modelSwapId(modelSwapId);
        }
        if (!Double.isNaN(modelSwapScale)) {
            b.modelSwapScale(modelSwapScale);
        }
        if (arenaId != null && !arenaId.isBlank()) {
            b.arenaId(arenaId);
        }
        if (arenaTag != null && !arenaTag.isBlank()) {
            b.arenaTag(arenaTag);
        }
        // --- Clash ---
        if (winCondition != null && !winCondition.isBlank()) {
            b.winCondition(WinCondition.fromString(winCondition));
        }
        if (respawnPolicy != null && !respawnPolicy.isBlank()) {
            b.respawnPolicy(RespawnPolicy.fromString(respawnPolicy));
        }
        if (respawnDelaySeconds != UNSET_INT) {
            b.respawnDelaySeconds(respawnDelaySeconds);
        }
        if (maxLives != UNSET_INT) {
            b.maxLives(maxLives);
        }
        if (scoreToWin != UNSET_INT) {
            b.scoreToWin(scoreToWin);
        }
        if (suddenDeathSeconds != UNSET_INT) {
            b.suddenDeathSeconds(suddenDeathSeconds);
        }
        if (mushroomCadenceSeconds != UNSET_INT) {
            b.mushroomCadenceSeconds(mushroomCadenceSeconds);
        }
        if (mushroomWaveCount != UNSET_INT) {
            b.mushroomWaveCount(mushroomWaveCount);
        }
        if (mushroomMaxAlive != UNSET_INT) {
            b.mushroomMaxAlive(mushroomMaxAlive);
        }
        if (mushroomCycle != null) {
            b.mushroomCycle(mushroomCycle);
        }
        // --- Domination ---
        if (dominationScoreToWin != UNSET_INT) {
            b.dominationScoreToWin(dominationScoreToWin);
        }
        if (!Double.isNaN(dominationPointHoldSeconds)) {
            b.dominationPointHoldSeconds(dominationPointHoldSeconds);
        }
        if (dominationAccrualPerSecond != UNSET_INT) {
            b.dominationAccrualPerSecond(dominationAccrualPerSecond);
        }
        if (!Double.isNaN(dominationPointRadius)) {
            b.dominationPointRadius(dominationPointRadius);
        }
        if (dominationContestRule != null && !dominationContestRule.isBlank()) {
            b.dominationContestRule(ContestRule.valueOf(dominationContestRule.trim().toUpperCase(Locale.ROOT)));
        }
        if (dominationCaptureNeutralizes != null) {
            b.dominationCaptureNeutralizes(dominationCaptureNeutralizes);
        }
        if (dominationRespawnDelaySeconds != UNSET_INT) {
            b.dominationRespawnDelaySeconds(dominationRespawnDelaySeconds);
        }
        b.scoring(buildScoring());
        return b.build();
    }

    /**
     * Parse the {@code ShrineDiscoveryVisibility} knob: the author's {@code SELF}/{@code ALL} vocabulary
     * (plus the {@code PER_PLAYER}/{@code SHARED} enum names), case-insensitive. Returns {@code null} for
     * absent / blank / unknown so the caller keeps the {@link RuleSet} builder default.
     */
    @Nullable
    private static MapDiscovery.Visibility parseVisibility(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "SELF":
            case "PER_PLAYER":
                return MapDiscovery.Visibility.PER_PLAYER;
            case "ALL":
            case "SHARED":
                return MapDiscovery.Visibility.SHARED;
            default:
                return null;
        }
    }

    /**
     * Build this preset's {@link ScoringConfig} from its authored scoring knobs, each absent field
     * keeping the {@link ScoringConfig} default. Returns {@link ScoringConfig#DEFAULT} unchanged when
     * the preset authors no scoring (the common case).
     */
    @Nonnull
    private ScoringConfig buildScoring() {
        ScoringConfig.Builder s = ScoringConfig.DEFAULT.toBuilder();
        if (scoreBaseline != UNSET_INT) {
            s.baseline(scoreBaseline);
        }
        if (parTimeSeconds != UNSET_INT) {
            s.parTimeSeconds(parTimeSeconds);
        }
        if (!Double.isNaN(timePointsPerSecond)) {
            s.timePointsPerSecond(timePointsPerSecond);
        }
        if (!Double.isNaN(damagePointsPerHp)) {
            s.damagePointsPerHp(damagePointsPerHp);
        }
        if (!Double.isNaN(damageBudget)) {
            s.damageBudget(damageBudget);
        }
        if (stunBonusPer != UNSET_INT) {
            s.stunBonusPer(stunBonusPer);
        }
        if (shrineBonusPer != UNSET_INT) {
            s.shrineBonusPer(shrineBonusPer);
        }
        if (allShrinesBonus != UNSET_INT) {
            s.allShrinesBonus(allShrinesBonus);
        }
        return s.build();
    }
}
