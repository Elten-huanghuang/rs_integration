package com.huanghuang.rsintegration.mods.slashblade;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class SlashBladeRSModule implements IModIntegration {
    public static final SlashBladeRSModule INSTANCE = new SlashBladeRSModule();
    private SlashBladeRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_SLASHBLADE; }
    @Override public String modId() { return "slashblade"; }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.registerVirtual("slashblade",
                s("mods.flammpfeil.slashblade.recipe.SlashBladeShapedRecipe"), GenericBatchDelegate::new);
    }

    @Override public void registerBindingTargets() {}

    @Override
    public void registerRecipeHandler() {
        registerHandler(new SlashBladeRecipeHandler());
        SlashBladePlanning.register();
    }

    @Override public void initCommon() { SlashBladeRecipeHandler.registerHooks(); }
}
