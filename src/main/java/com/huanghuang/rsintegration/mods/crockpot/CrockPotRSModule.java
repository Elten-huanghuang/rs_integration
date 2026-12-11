package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;
import java.util.Map;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class CrockPotRSModule implements IModIntegration {
    public static final CrockPotRSModule INSTANCE = new CrockPotRSModule();
    private CrockPotRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_CROCKPOT; }
    @Override public String modId() { return "crockpot"; }

    @Override
    public void registerModType() {
        typeJei("crockpot", s("com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe"),
                s("crock_pot", "portable_crock_pot"), s(), CrockPotBatchDelegate::new,
                singles("crockpot:crock_pot_cooking"), pairs("com.sihenzhang.crockpot.", "crockpot"));
        typeJei("crockpot_birdcage",
                s("com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe",
                        "com.huanghuang.rsintegration.mods.crockpot.BirdcageEggRecipe"),
                s("birdcage"), s("birdcage"), BirdcageBatchDelegate::new,
                pairs("crockpot:parrot_feeding", "birdcage", "crockpot:parrot_laying_eggs", "birdcage"),
                pairs("com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe", "birdcage",
                        "com.sihenzhang.crockpot.integration.jei.ParrotLayingEggsRecipeCategory", "birdcage"));
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_CROCKPOT;
        bind("crockpot", "crockpot", flag, "com.sihenzhang.crockpot.block.CrockPotBlock", true);
        bind("crockpot", "crockpot_birdcage", flag,
                List.of("com.sihenzhang.crockpot.block.BirdcageBlock"), "birdcage", false);
    }

    @Override
    public void registerRecipeHandler() {
        VirtualRecipeCatalogs.server().registerLookup("birdcage eggs", (level, id) ->
                level instanceof ServerLevel server ? BirdcageEggCatalog.resolve(server, id) : null);
        CraftPrerequisiteChecks.SERVER.registerAdvisory(CrockPotBatchDelegate::getPlanWarnings, ModIds.CROCKPOT);
        registerHandler(new CrockPotRecipeHandler());
        DynamicTargetRecipeProvider.registerDependency(
                CrockPotRecipeHandler::hasCategoryConstraints, CrockPotCategoryPlanning::freezeDependency);
        registerHandler(new ParrotFeedingRecipeHandler());
    }

    @Override
    public void initCommon() {
        CrockPotCategoryPlanning.registerCategoryHook();
        ModPlanningHooks.registerFuelHook(new ModPlanningHooks.PreviewFuelHook() {
            @Override
            public void addPreviewFuel(String modTypeId, Recipe<?> recipe, boolean draftWithoutGraph,
                                       Map<Item, Long> itemAvailable, Map<Item, Ingredient> itemSource,
                                       Map<StackKey, Long> available, Map<Item, Long> neededCounts, int repeatCount) {
                if (draftWithoutGraph && ModIds.CROCKPOT.equals(modTypeId)) {
                    CrockPotFuelPolicy.addPreviewMaterials(available, itemSource, neededCounts,
                            RecipeConsumption.estimatedFuelBurnUnits(recipe, repeatCount));
                }
            }
        });
    }
}
