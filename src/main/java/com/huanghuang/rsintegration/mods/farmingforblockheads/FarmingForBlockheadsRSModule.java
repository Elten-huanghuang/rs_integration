package com.huanghuang.rsintegration.mods.farmingforblockheads;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** Registers the FarmingForBlockheads Market as a bindable machine with virtual batch-crafting support. */
public final class FarmingForBlockheadsRSModule {
    public static void initCommon() {
        ModType.setRecipePrefixes("farmingforblockheads", MarketRecipeWrapper.class.getName());
        ModType.configureJei("farmingforblockheads",
                pairs("farmingforblockheads:market", "market"),
                pairs("net.blay09.mods.farmingforblockheads.", "farmingforblockheads"));
        registerMachine(ModIds.FARMINGFORBLOCKHEADS, ModType.FARMINGFORBLOCKHEADS_MARKET,
                delegateSupplier("com.huanghuang.rsintegration.mods.farmingforblockheads.MarketBatchDelegate"),
                RSIntegrationConfig.ENABLE_FARMINGFORBLOCKHEADS,
                List.of("net.blay09.mods.farmingforblockheads.block.MarketBlock"), "market", true);
        VirtualRecipeCatalogs.server().register("market", 10, MarketBatchDelegate::openCatalog);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(MarketBatchDelegate::getPlanWarnings, ModIds.FARMINGFORBLOCKHEADS);
        registerHandler(new MarketRecipeHandler());
    }
}
