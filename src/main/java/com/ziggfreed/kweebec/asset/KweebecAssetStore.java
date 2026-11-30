package com.ziggfreed.kweebec.asset;

import com.ziggfreed.common.asset.AbstractKeyedAssetConfig;

/**
 * The {@code defaults < pack < owner} fold of one of this mod's asset kinds (round presets, hunter archetypes,
 * mutators, grove throwables), keyed by lowercase id: the shipped and pack {@code Server/KweebecNightmare/**} files
 * as the pack layer, the server owner's file ({@link KweebecOwnerFile}) as the owner layer, each owner entry decoded
 * leaf by leaf against the pack's own entry. It is what the owner form edits; the runtime keeps reading the
 * kind's own config ({@link PresetConfig}, {@link HunterArchetypeConfig}, {@link MutatorConfig},
 * {@link GroveThrowableConfig}), which each rebuilds from this fold after every read.
 *
 * @param <A> the asset kind
 */
public final class KweebecAssetStore<A> extends AbstractKeyedAssetConfig<A> {

    public KweebecAssetStore() {
        super();
    }
}
