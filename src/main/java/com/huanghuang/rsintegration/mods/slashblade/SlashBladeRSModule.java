package com.huanghuang.rsintegration.mods.slashblade;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;

public final class SlashBladeRSModule implements IModIntegration {

    public static final SlashBladeRSModule INSTANCE = new SlashBladeRSModule();

    private SlashBladeRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_SLASHBLADE;
    }

    @Override
    public String modId() {
        return "slashblade";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.registerVirtual("slashblade",
                new String[]{"mods.flammpfeil.slashblade.recipe.SlashBladeShapedRecipe"},
                GenericBatchDelegate::new);
    }

    @Override
    public void registerBindingTargets() {
    }

    @Override
    public void registerRecipeHandler() {
        ModRecipeHandlers.register(new SlashBladeRecipeHandler());
        SlashBladePlanning.register();
    }

    @Override
    public void registerNetworkPackets() {
    }

    @Override
    public void initCommon() {
        SlashBladeRecipeHandler.registerHooks();
    }
}
