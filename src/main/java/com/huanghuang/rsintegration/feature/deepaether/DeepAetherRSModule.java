package com.huanghuang.rsintegration.feature.deepaether;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.lychee.LycheeVirtualCatalysts;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.registerHandler;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;

public final class DeepAetherRSModule implements IModIntegration {
    public static final DeepAetherRSModule INSTANCE = new DeepAetherRSModule();

    private DeepAetherRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_DEEP_AETHER;
    }

    @Override
    public String modId() {
        return ModIds.DEEP_AETHER;
    }

    @Override
    public void registerModType() {
        String typeId = DeepAetherPoisonRecipeHandler.TYPE_ID;
        BatchDelegateRegistry.registerVirtual(typeId, s(DeepAetherPoisonRecipeHandler.RECIPE_CLASS),
                HandlerVirtualExchangeBatchDelegate::new);
        ModType.configureJei(typeId,
                pairs("deep_aether:poison_recipe", typeId),
                pairs(DeepAetherPoisonRecipeHandler.RECIPE_CLASS, typeId),
                "gui.rs_integration.jei.deep_aether_poison_craft");
    }

    @Override
    public void registerBindingTargets() {}

    @Override
    public void registerRecipeHandler() {
        registerHandler(new DeepAetherPoisonRecipeHandler());
    }

    @Override
    public void initCommon() {
        LycheeVirtualCatalysts.register();
    }
}
