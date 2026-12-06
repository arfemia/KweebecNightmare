package com.ziggfreed.kweebec.asset;

import java.nio.file.Path;

import javax.annotation.Nonnull;

import com.ziggfreed.common.owner.OwnerAssetFile;
import com.ziggfreed.common.owner.OwnerFileBindings;
import com.ziggfreed.common.ui.owner.OwnerMenu;
import com.ziggfreed.kweebec.i18n.Lang;

/**
 * This mod's section of the owner menu ({@code /zigadmin}) and the owner files its forms write: round presets,
 * hunters, mutators and grove throwables, each a file in the mod's data folder ({@link #FOLDER}, CommonLib's
 * {@link OwnerAssetFile}), read leaf by leaf over the pack's entry and rebuilt into each kind's view. The forms
 * themselves are data ({@code Server/ZiggfreedCommon/OwnerForms/KweebecNightmare/*.json}) and name the section by id.
 */
public final class KweebecOwnerMenu {

    /** This mod's section of the owner menu, by its id: what its owner forms' {@code Section} names. */
    public static final String SECTION = "kweebecnightmare";

    /** The section's place on the owner menu, after the MMO's, the library's and Mob Scaling's. */
    public static final int SECTION_ORDER = 310;

    /** The lang key of the section's heading. */
    public static final String SECTION_KEY = "kweebecnightmare.owner.section";

    /**
     * Where this mod's owner files live: its data folder once setup hands it over, else {@code mods/KweebecNightmare};
     * their binding ids start {@code KweebecNightmare/}.
     */
    public static final OwnerAssetFile.Folder FOLDER = new OwnerAssetFile.Folder("KweebecNightmare", "kweebec");

    private KweebecOwnerMenu() {
    }

    /**
     * Point the owner files at the mod's data folder, bind each for CommonLib's owner forms and open the section. Call
     * once from setup, before the assets load (the load events read the files).
     */
    public static void register(@Nonnull Path dataFolder) {
        FOLDER.use(dataFolder);
        OwnerFileBindings.register(PresetConfig.getInstance().owner().binding());
        OwnerFileBindings.register(HunterArchetypeConfig.getInstance().owner().binding());
        OwnerFileBindings.register(MutatorConfig.getInstance().owner().binding());
        OwnerFileBindings.register(GroveThrowableConfig.getInstance().owner().binding());
        OwnerMenu.section(SECTION, Lang.msg(SECTION_KEY), SECTION_ORDER);
    }
}
