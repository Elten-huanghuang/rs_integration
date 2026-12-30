package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.registry.ModType;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.bind;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.registerHandler;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.typeJei;

/**
 * Unified Phase 2 wiring entrypoint for the Create 6.0.8 Basin &amp; Heat family
 * ({@code create_mixer} and {@code create_compacting}).
 */
public final class CreateBasinRegistration {
    private static final String MIXING_RECIPE_CLASS =
            "com.simibubi.create.content.kinetics.mixer.MixingRecipe";
    private static final String COMPACTING_RECIPE_CLASS =
            "com.simibubi.create.content.kinetics.mixer.CompactingRecipe";
    private static final String MECHANICAL_MIXER_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlock";
    private static final String MECHANICAL_PRESS_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.press.MechanicalPressBlock";

    private CreateBasinRegistration() {}

    public static void registerModTypes() {
        typeJei(
                CreateModIds.ID_MIXER,
                s(MIXING_RECIPE_CLASS),
                s("mechanical_mixer", CreateModIds.ID_MIXER),
                BatchDelegateRegistry.delegateSupplier(CreateMixerBatchDelegate.class.getName()),
                pairs(
                        CreateModIds.JEI_MIXING, CreateModIds.ID_MIXER,
                        CreateModIds.JEI_AUTOMATIC_SHAPELESS, CreateModIds.ID_MIXER,
                        CreateModIds.JEI_AUTOMATIC_BREWING, CreateModIds.ID_MIXER),
                pairs(MIXING_RECIPE_CLASS, CreateModIds.ID_MIXER))
                .allowDeterministicProjection(
                        "动力搅拌器工作盆确定性配方（如黄铜锭混合与药水酿造）可安全参与递归树；概率副产物仅按目标补做");

        typeJei(
                CreateModIds.ID_COMPACTING,
                s(COMPACTING_RECIPE_CLASS),
                s(CreateModIds.ID_COMPACTING),
                BatchDelegateRegistry.delegateSupplier(CreateCompactingBatchDelegate.class.getName()),
                pairs(
                        CreateModIds.JEI_PACKING, CreateModIds.ID_COMPACTING,
                        CreateModIds.JEI_AUTOMATIC_PACKING, CreateModIds.ID_COMPACTING),
                pairs(COMPACTING_RECIPE_CLASS, CreateModIds.ID_COMPACTING))
                .allowDeterministicProjection(
                        "动力辊压机工作盆压实确定性配方可安全参与递归树；概率副产物仅按目标补做");

        // AllRecipeTypes.BASIN has 0 standalone JSON recipes (superclass + convertShapeless display wrapper).
        ModType.registerRecipeExclusion(
                "create_basin_base", CreateBasinRecipes::isStandaloneBasinBaseRecipe);
    }

    public static void registerBindings() {
        bind(
                CreateModIds.MOD_ID,
                CreateModIds.ID_MIXER,
                RSIntegrationConfig.ENABLE_CREATE,
                MECHANICAL_MIXER_BLOCK_CLASS,
                false);
        // MechanicalPressBlock is primarily bound as create_press (prio=0, accepting both Depot and Basin).
        // Register create_compacting at lower priority (-10) and bridge create_press bindings dynamically
        // while BASIN_STATE_RULE strictly separates Press-over-Basin from Press-over-Depot.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                CreateModIds.MOD_ID,
                ModType.byId(CreateModIds.ID_COMPACTING),
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(MECHANICAL_PRESS_BLOCK_CLASS),
                null,
                CreateModIds.ID_COMPACTING,
                false,
                -10));
        AltarBindingRegistry.registerDynamicTypeMatcher(
                CreateModIds.ID_COMPACTING, CreateBasinSupport::matchesCompactingBindingEntry);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_MIXER, CreateBasinSupport::validateMixerBinding);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_COMPACTING, CreateBasinSupport::validateCompactingBinding);
    }

    public static void registerHandlers() {
        registerHandler(new CreateMixingRecipeHandler());
        registerHandler(new CreateCompactingRecipeHandler());
        CreateBasinAliasSupport.register();
    }

    public static void registerVirtualRecipes() {
        CreatePotionMixingCatalog.registerCatalog(VirtualRecipeCatalogs.server());
    }

    public static void registerStateRules() {
        CreateBasinSupport.registerStateRules();
    }

    public static void registerPrerequisiteChecks() {
        CreateBasinSupport.registerPrerequisiteChecks();
    }

    public static void registerHints() {
        CreateMachineHints.registerHints(
                CreateModIds.ID_MIXER,
                "rsi.create.hint.mixer.speed",
                "rsi.create.hint.basin.heat",
                "rsi.create.hint.basin.no_spout",
                "rsi.create.hint.basin.filter");
        CreateMachineHints.registerHints(
                CreateModIds.ID_COMPACTING,
                "rsi.create.hint.compacting.basin",
                "rsi.create.hint.basin.heat",
                "rsi.create.hint.basin.no_spout",
                "rsi.create.hint.basin.filter");
    }
}
