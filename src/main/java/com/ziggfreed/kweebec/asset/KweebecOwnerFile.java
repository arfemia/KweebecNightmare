package com.ziggfreed.kweebec.asset;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;

import com.hypixel.hytale.assetstore.JsonAsset;
import com.hypixel.hytale.assetstore.codec.AssetBuilderCodec;
import com.ziggfreed.common.asset.OwnerLayerReader;
import com.ziggfreed.common.owner.OwnerFileBinding;
import com.ziggfreed.common.owner.OwnerLift;

/**
 * One id-keyed owner file of this mod, in the mod's data folder ({@code presets.json}, {@code hunters.json},
 * {@code mutators.json}, {@code throwables.json}): a map from an id to the leaves that id should read differently,
 * each decoded leaf by leaf against the pack's own asset through the asset's own codec (CommonLib's one owner reader,
 * {@link OwnerLayerReader}), so a file holding only what it changes keeps the rest:
 *
 * <pre>{@code
 * { "Nightmare": { "HunterCount": 2, "RoundCapSeconds": 1200 } }
 * }</pre>
 *
 * <p>The one definition of where a file lives, how an owner form's binding writes it and how it is read back; what each
 * kind rebuilds from the folded assets is its caller's {@code refold}. The file is read when the packs' assets land
 * (the kind's load event, so at start and on every asset reload) and again after an owner form saves it. A round
 * already running keeps the numbers it started with: each kind is read once, when a round builds its rule set.
 */
public final class KweebecOwnerFile<A extends JsonAsset<String>> {

    private static final String LOG_TAG = "kweebec";

    /** The mod's data folder, set once at setup; before that the files read from {@code mods/KweebecNightmare}. */
    @Nullable
    private static volatile Path folder;

    private final String fileName;
    private final String noun;
    private final Class<A> assetClass;
    private final AssetBuilderCodec<String, A> codec;
    private final KweebecAssetStore<A> assets;
    private final Runnable refold;
    private final List<OwnerLift> lifts;

    /**
     * @param fileName the file's name in the mod's data folder
     * @param noun     what one entry is called in a log line ({@code preset})
     * @param refold   rebuilds the runtime view from the folded assets, run after every read
     */
    public KweebecOwnerFile(@Nonnull String fileName, @Nonnull String noun, @Nonnull Class<A> assetClass,
            @Nonnull AssetBuilderCodec<String, A> codec, @Nonnull KweebecAssetStore<A> assets,
            @Nonnull Runnable refold) {
        this(fileName, noun, assetClass, codec, assets, refold, List.of());
    }

    /**
     * @param lifts the form paths a form reads in place of a leaf it cannot address as the file spells it (a map of
     *              numbers, a list of numbers), each read and written back in the file's own shape ({@link OwnerLift})
     */
    public KweebecOwnerFile(@Nonnull String fileName, @Nonnull String noun, @Nonnull Class<A> assetClass,
            @Nonnull AssetBuilderCodec<String, A> codec, @Nonnull KweebecAssetStore<A> assets,
            @Nonnull Runnable refold, @Nonnull List<OwnerLift> lifts) {
        this.lifts = List.copyOf(lifts);
        this.fileName = fileName;
        this.noun = noun;
        this.assetClass = assetClass;
        this.codec = codec;
        this.assets = assets;
        this.refold = refold;
    }

    /** Where this mod's owner files live: its data folder. Call once from setup. */
    public static void useFolder(@Nonnull Path dataFolder) {
        folder = dataFolder;
    }

    /** The owner file's id as an owner form names it ({@code KweebecNightmare/presets.json}). */
    @Nonnull
    public String bindingId() {
        return bindingId(fileName);
    }

    /** The binding id of the owner file called {@code fileName}. */
    @Nonnull
    public static String bindingId(@Nonnull String fileName) {
        return "KweebecNightmare/" + fileName;
    }

    /** Where the owner file lives. */
    @Nonnull
    public Path file() {
        Path dir = folder;
        return (dir != null ? dir : Paths.get("mods", "KweebecNightmare")).resolve(fileName);
    }

    /** The binding an owner form writes through (registered once at setup). */
    @Nonnull
    public OwnerFileBinding binding() {
        return OwnerFileBinding.keyedStore(bindingId(), this::file, assets, codec, this::reload, lifts);
    }

    /** (Re)read the owner file into the owner layer, then rebuild the runtime view. */
    public void reload() {
        OwnerLayerReader.apply(LOG_TAG, file(), assetClass, codec, assets, noun);
        refold.run();
    }

    /** The packs' assets landed: fold them as the pack layer, then read the owner file over them. */
    public void mergePackLayer(@Nonnull Map<String, A> layer) {
        assets.mergePackLayer(layer);
        reload();
    }

    /**
     * The id an entry keeps whoever last wrote it: the pack file's own spelling, never the lower-cased key an owner
     * entry is filed under; the entry's own id, then the key, for an entry only the owner's file holds.
     */
    @Nonnull
    public String spelling(@Nonnull String key, @Nonnull A asset) {
        A shipped = assets.resolveBelowOwner(key);
        if (shipped != null && shipped.getId() != null && !shipped.getId().isBlank()) {
            return shipped.getId();
        }
        return asset.getId() != null && !asset.getId().isBlank() ? asset.getId() : key;
    }
}
