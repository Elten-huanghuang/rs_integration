package com.huanghuang.rsintegration.mods.crockpot;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;

import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import net.minecraft.server.level.ServerLevel;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;

import java.util.List;
import java.util.function.Supplier;

public final class CrockPotRSModule implements IModIntegration {

    public static final CrockPotRSModule INSTANCE = new CrockPotRSModule();

    private CrockPotRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_CROCKPOT;
    }

    @Override
    public String modId() {
        return "crockpot";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register("crockpot",
                new String[]{"com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe"},
                new String[]{"crock_pot", "portable_crock_pot"},
                new String[0],
                CrockPotBatchDelegate::new);
        BatchDelegateRegistry.register("crockpot_birdcage",
                new String[]{"com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe",
                        "com.huanghuang.rsintegration.mods.crockpot.BirdcageEggRecipe"},
                new String[]{"birdcage"},
                new String[]{"birdcage"},
                BirdcageBatchDelegate::new);
        ModType.configureJei("crockpot",
                new String[][]{{"crockpot:crock_pot_cooking"}},
                new String[][]{{"com.sihenzhang.crockpot.", "crockpot"}});
        ModType.configureJei("crockpot_birdcage",
                new String[][]{{"crockpot:parrot_feeding", "birdcage"},
                        {"crockpot:parrot_laying_eggs", "birdcage"}},
                new String[][]{{"com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe", "birdcage"},
                        {"com.sihenzhang.crockpot.integration.jei.ParrotLayingEggsRecipeCategory", "birdcage"}});
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "crockpot", ModType.byId("crockpot"),
                RSIntegrationConfig.ENABLE_CROCKPOT,
                List.of("com.sihenzhang.crockpot.block.CrockPotBlock"),
                "crockpot"
        ));
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "crockpot", ModType.byId("crockpot_birdcage"),
                RSIntegrationConfig.ENABLE_CROCKPOT,
                List.of("com.sihenzhang.crockpot.block.BirdcageBlock"),
                "birdcage", false
        ));
    }

    @Override
    public void registerRecipeHandler() {
        VirtualRecipeCatalogs.server().registerLookup("birdcage eggs", (level, id) ->
                level instanceof ServerLevel server ? BirdcageEggCatalog.resolve(server, id) : null);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(CrockPotBatchDelegate::getPlanWarnings, ModIds.CROCKPOT);
        ModRecipeHandlers.register(new CrockPotRecipeHandler());
        DynamicTargetRecipeProvider.registerDependency(
                CrockPotRecipeHandler::hasCategoryConstraints, CrockPotCategoryPlanning::freezeDependency);
        ModRecipeHandlers.register(new ParrotFeedingRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {}

    @Override
    public void initCommon() {
        CrockPotCategoryPlanning.registerCategoryHook();
        com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.registerFuelHook(
                new com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.PreviewFuelHook() {
                    @Override
                    public void addPreviewFuel(String modTypeId,
                                               net.minecraft.world.item.crafting.Recipe<?> recipe,
                                               boolean draftWithoutGraph,
                                               java.util.Map<net.minecraft.world.item.Item, Long> itemAvailable,
                                               java.util.Map<net.minecraft.world.item.Item, net.minecraft.world.item.crafting.Ingredient> itemSource,
                                               java.util.Map<com.huanghuang.rsintegration.crafting.model.StackKey, Long> available,
                                               java.util.Map<net.minecraft.world.item.Item, Long> neededCounts,
                                               int repeatCount) {
                        if (draftWithoutGraph && ModIds.CROCKPOT.equals(modTypeId)) {
                            CrockPotFuelPolicy.addPreviewMaterials(available, itemSource, neededCounts,
                                    com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption
                                            .estimatedFuelBurnUnits(recipe, repeatCount));
                        }
                    }
                });
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> {};
    }
}
