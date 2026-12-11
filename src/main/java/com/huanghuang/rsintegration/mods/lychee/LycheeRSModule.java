package com.huanghuang.rsintegration.mods.lychee;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class LycheeRSModule implements IModIntegration {
    public static final LycheeRSModule INSTANCE = new LycheeRSModule();
    public static final String TYPE_ID = LycheeVirtualRecipeHandler.TYPE_ID;
    public static final String BLOCK_INTERACTING_TYPE_ID = LycheeBlockInteractingRecipeHandler.BLOCK_INTERACTING_TYPE_ID;

    private LycheeRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_LYCHEE; }
    @Override public String modId() { return ModIds.LYCHEE; }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.registerVirtual(TYPE_ID, s("snownee.lychee.item_inside.ItemInsideRecipe"),
                HandlerVirtualExchangeBatchDelegate::new);
        ModType.configureJei(TYPE_ID, pairs("lychee:item_inside/minecraft/default", TYPE_ID),
                pairs("snownee.lychee.item_inside.ItemInsideRecipe", TYPE_ID),
                "gui.rs_integration.jei.lychee_virtual_craft");
        typeJei(BLOCK_INTERACTING_TYPE_ID, s("snownee.lychee.interaction.BlockInteractingRecipe"),
                s("hydraulic_press"), s(), LycheeBlockInteractingBatchDelegate::new,
                pairs("lychee:block_interacting/minecraft/default", "hydraulic_press"),
                pairs("snownee.lychee.interaction.BlockInteractingRecipe", "hydraulic_press"));
    }

    @Override
    public void registerBindingTargets() {
        bindIds("rustic_engineer", BLOCK_INTERACTING_TYPE_ID, RSIntegrationConfig.ENABLE_LYCHEE,
                List.of(), List.of("rustic_engineer:hydraulic_press"), "hydraulic_press", false);
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(new LycheeVirtualRecipeHandler());
        registerHandler(new LycheeBlockInteractingRecipeHandler());
    }

    @Override public void initCommon() { LycheeVirtualCatalysts.register(); }
}
