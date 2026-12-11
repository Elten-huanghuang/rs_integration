package com.huanghuang.rsintegration.mods.farmingforblockheads;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;

import java.util.List;

/**
 * Registers the FarmingForBlockheads Market as a bindable machine
 * with virtual batch-crafting support.
 */
public final class FarmingForBlockheadsRSModule {

    public static void initCommon() {
        ModType.setRecipePrefixes("farmingforblockheads", MarketRecipeWrapper.class.getName());
        ModType.configureJei("farmingforblockheads",
                new String[][]{{"farmingforblockheads:market", "market"}},
                new String[][]{{"net.blay09.mods.farmingforblockheads.", "farmingforblockheads"}});
        BatchDelegateRegistry.registerDelegate(ModType.FARMINGFORBLOCKHEADS_MARKET,
                BatchDelegateRegistry.delegateSupplier(
                        "com.huanghuang.rsintegration.mods.farmingforblockheads.MarketBatchDelegate"));
        VirtualRecipeCatalogs.server().register("market", 10, MarketBatchDelegate::openCatalog);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(MarketBatchDelegate::getPlanWarnings, ModIds.FARMINGFORBLOCKHEADS);
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.FARMINGFORBLOCKHEADS, ModType.FARMINGFORBLOCKHEADS_MARKET,
                RSIntegrationConfig.ENABLE_FARMINGFORBLOCKHEADS,
                List.of("net.blay09.mods.farmingforblockheads.block.MarketBlock"),
                "market"));
        ModRecipeHandlers.register(new MarketRecipeHandler());
    }
}
