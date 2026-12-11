package com.huanghuang.rsintegration.mods.wishingfountain;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class WishingFountainRSModule implements IModIntegration {
    public static final WishingFountainRSModule INSTANCE = new WishingFountainRSModule();
    public static final String TYPE_ID = WishingFountainRecipeHandler.TYPE_ID;

    private WishingFountainRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_WISHING_FOUNTAIN; }
    @Override public String modId() { return ModIds.WISHING_FOUNTAIN; }

    @Override
    public void registerModType() {
        typeJei(TYPE_ID, s(WishingFountainRecipeHandler.RECIPE_CLASS), s(TYPE_ID),
                delegateSupplier("com.huanghuang.rsintegration.mods.wishingfountain.WishingFountainBatchDelegate"),
                pairs("wishing_fountain:wishing_fountain", TYPE_ID),
                pairs(WishingFountainRecipeHandler.RECIPE_CLASS, TYPE_ID,
                        "io.github.poisonsheep.wishingfountain.compat.jei.WFRecipeWrapper", TYPE_ID))
                .confirmPureProjection("formed fountain inputs and synchronous output capture are transactionally owned");
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerCustomRootPosResolver((level, pos, block, className) ->
                "io.github.poisonsheep.wishingfountain.block.WFBlock".equals(className)
                        ? WishingFountainStructure.resolveCorePosition(level, pos) : null);
        bindIds(TYPE_ID, TYPE_ID, RSIntegrationConfig.ENABLE_WISHING_FOUNTAIN,
                List.of("io.github.poisonsheep.wishingfountain.block.WFBlock"),
                List.of("wishing_fountain:wishing_fountain"), TYPE_ID, false);
    }

    @Override public void registerRecipeHandler() { registerHandler(new WishingFountainRecipeHandler()); }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Wishing Fountain RS module common init done.");
    }
}
