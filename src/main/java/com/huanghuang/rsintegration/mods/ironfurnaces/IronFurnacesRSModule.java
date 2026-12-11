package com.huanghuang.rsintegration.mods.ironfurnaces;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class IronFurnacesRSModule implements IModIntegration {
    public static final IronFurnacesRSModule INSTANCE = new IronFurnacesRSModule();
    public static final String TYPE_ID = "ironfurnaces_furnace";
    public static final String BLAST_TYPE_ID = "ironfurnaces_blast_furnace";
    public static final String SMOKER_TYPE_ID = "ironfurnaces_smoker";

    private IronFurnacesRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_IRON_FURNACES; }
    @Override public String modId() { return ModIds.IRON_FURNACES; }

    @Override
    public void registerModType() {
        // Binding-only types; cooking recipes keep vanilla types via AltarBindingRegistry compatibility.
        type(TYPE_ID, s(), s("ironfurnaces"), IronFurnacesBatchDelegate::new);
        type(BLAST_TYPE_ID, s(), s(), IronFurnacesBatchDelegate::new);
        type(SMOKER_TYPE_ID, s(), s(), IronFurnacesBatchDelegate::new);
    }

    @Override
    public void registerBindingTargets() {
        for (String id : s(TYPE_ID, BLAST_TYPE_ID, SMOKER_TYPE_ID)) {
            bind(ModIds.IRON_FURNACES, id, RSIntegrationConfig.ENABLE_IRON_FURNACES,
                    "ironfurnaces.blocks.furnaces.BlockIronFurnaceBase", true);
        }
    }

    @Override public void registerRecipeHandler() {}
    @Override public void initCommon() { IronFurnaceMachinePriority.register(); }
}
