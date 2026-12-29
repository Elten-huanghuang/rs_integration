package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.common.ModBootstrapSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler.MachineBindingTarget;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;

/**
 * Unified Phase 1 registration entrypoint for Create 6.0.8 Assembly &amp; Exclusion integration
 * ({@code mods.create.assembly}), ready for Phase 2 wiring from {@code CreateRSModule}.
 *
 * <p>Covers:</p>
 * <ul>
 *     <li>{@code create_mechanical_crafter} ({@code create:mechanical_crafting} &amp; {@code create:automatic_shaped})</li>
 *     <li>{@code create_sequenced_assembly} ({@code create:sequenced_assembly})</li>
 *     <li>Explicit exclusion registration ({@code create:splashing}, {@code create:haunting},
 *     {@code create:conversion}, {@code create:mystery_conversion}, {@code LogStrippingFakeRecipes},
 *     {@code *_manual_only})</li>
 * </ul>
 */
public final class CreateAssemblyRegistration {
    public static final String MECHANICAL_CRAFTING_RECIPE_CLASS =
            "com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe";
    public static final String SEQUENCED_ASSEMBLY_RECIPE_CLASS =
            "com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe";

    public static final String MECHANICAL_CRAFTER_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock";
    public static final String DEPLOYER_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.deployer.DeployerBlock";
    public static final String MECHANICAL_PRESS_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.press.MechanicalPressBlock";
    public static final String SPOUT_BLOCK_CLASS =
            "com.simibubi.create.content.fluids.spout.SpoutBlock";
    public static final String SAW_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.saw.SawBlock";

    private static final int SEQUENCED_ASSEMBLY_FALLBACK_BINDING_PRIORITY = -10;
    private static final AtomicBoolean BINDINGS_REGISTERED = new AtomicBoolean();
    private static final AtomicBoolean PREREQUISITE_CHECKS_REGISTERED = new AtomicBoolean();

    private CreateAssemblyRegistration() {}

    /**
     * Registers {@link CreateModIds#ID_MECHANICAL_CRAFTER} and
     * {@link CreateModIds#ID_SEQUENCED_ASSEMBLY} {@link ModType}s, JEI mappings,
     * pure projection audit policies, and high-priority recipe classifiers.
     */
    public static void registerModTypes() {
        ModBootstrapSupport.typeJei(
                CreateModIds.ID_MECHANICAL_CRAFTER,
                s(MECHANICAL_CRAFTING_RECIPE_CLASS),
                s("mechanical_crafter", CreateModIds.ID_MECHANICAL_CRAFTER),
                s(CreateModIds.ID_MECHANICAL_CRAFTER),
                BatchDelegateRegistry.delegateSupplier(MechanicalCrafterBatchDelegate.class.getName()),
                pairs(
                        CreateModIds.JEI_MECHANICAL_CRAFTING, CreateModIds.ID_MECHANICAL_CRAFTER,
                        CreateModIds.JEI_AUTOMATIC_SHAPED, CreateModIds.ID_MECHANICAL_CRAFTER),
                pairs(MECHANICAL_CRAFTING_RECIPE_CLASS, CreateModIds.ID_MECHANICAL_CRAFTER))
                .allowDeterministicProjection(
                        "动力合成器阵列的确定性配方在验证网格布局后可参与递归规划");

        ModBootstrapSupport.typeJei(
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                s(SEQUENCED_ASSEMBLY_RECIPE_CLASS),
                s(CreateModIds.ID_SEQUENCED_ASSEMBLY),
                s(CreateModIds.ID_SEQUENCED_ASSEMBLY),
                BatchDelegateRegistry.delegateSupplier(SequencedAssemblyBatchDelegate.class.getName()),
                // Use "create_" JEI category filter narrowed by SequencedAssemblyRecipeHandler.isCompatibleBinding
                // so any bound participating Create machine (Deployer/Press/Spout/Saw) serves as a live anchor in JEI/EMI.
                pairs(CreateModIds.JEI_SEQUENCED_ASSEMBLY, "create_"),
                pairs(SEQUENCED_ASSEMBLY_RECIPE_CLASS, CreateModIds.ID_SEQUENCED_ASSEMBLY))
                .allowDeterministicProjection(
                        "序列装配按 resultPool 确定性判定：100% 确定产物可入纯递归图，加权随机池走 ACTUAL_OUTPUT 真实产量结算");

        // High-priority classifiers prevent MechanicalCraftingRecipe (which extends ShapedRecipe)
        // from ever degrading to vanilla ModType.GENERIC.
        ModType.registerRecipeClassifier(
                CreateModIds.ID_MECHANICAL_CRAFTER,
                recipe -> recipe instanceof MechanicalCraftingRecipe
                        && !CreateExclusionRules.isExcludedRecipe(recipe)
                        ? ModType.byId(CreateModIds.ID_MECHANICAL_CRAFTER)
                        : null);
        ModType.registerRecipeClassifier(
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                recipe -> recipe instanceof SequencedAssemblyRecipe
                        && !CreateExclusionRules.isExcludedRecipe(recipe)
                        ? ModType.byId(CreateModIds.ID_SEQUENCED_ASSEMBLY)
                        : null);
    }

    /**
     * Registers Mechanical Crafter binding target, terminal root-pos resolver, cycle/structure
     * validator, and the 4 real Create machine anchors (Deployer, Press, Spout, Saw) for
     * Sequenced Assembly. All targets set {@code supportsGui = false}.
     */
    public static void registerBindings() {
        if (!BINDINGS_REGISTERED.compareAndSet(false, true)) return;

        ModBootstrapSupport.bindIds(
                CreateModIds.MOD_ID,
                CreateModIds.ID_MECHANICAL_CRAFTER,
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(MECHANICAL_CRAFTER_BLOCK_CLASS),
                List.of(CreateModIds.BLOCK_MECHANICAL_CRAFTER.toString()),
                CreateModIds.ID_MECHANICAL_CRAFTER,
                false);

        BindingEventHandler.registerCustomRootPosResolver((level, pos, block, className) -> {
            if (!MECHANICAL_CRAFTER_BLOCK_CLASS.equals(className)) return null;
            return MechanicalCrafterTopology.resolveRootPos(level, pos);
        });

        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_MECHANICAL_CRAFTER,
                MechanicalCrafterTopology::validateBinding);

        // Register the 4 participating real machines (Deployer, Press, Spout, Saw) as recognized
        // create_sequenced_assembly anchors at lower priority (-10) so each machine's primary binding
        // type (create_deployer/create_press/create_spout/create_saw at priority 0) remains intact,
        // while hasBindableTarget(create_sequenced_assembly) is true and dynamic type matching links them.
        BindingEventHandler.registerTarget(new MachineBindingTarget(
                CreateModIds.MOD_ID,
                ModType.byId(CreateModIds.ID_SEQUENCED_ASSEMBLY),
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(
                        DEPLOYER_BLOCK_CLASS,
                        MECHANICAL_PRESS_BLOCK_CLASS,
                        SPOUT_BLOCK_CLASS,
                        SAW_BLOCK_CLASS),
                List.of(
                        CreateModIds.BLOCK_DEPLOYER.toString(),
                        CreateModIds.BLOCK_MECHANICAL_PRESS.toString(),
                        CreateModIds.BLOCK_SPOUT.toString(),
                        CreateModIds.BLOCK_MECHANICAL_SAW.toString()),
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                false,
                SEQUENCED_ASSEMBLY_FALLBACK_BINDING_PRIORITY));

        AltarBindingRegistry.registerDynamicTypeMatcher(
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                SequencedAssemblyMachineSupport::isAnchorBindingEntry);
    }

    /**
     * Registers specialized recipe handlers for Mechanical Crafting and Sequenced Assembly,
     * plus the {@code create:automatic_shaped} alias hook for regular crafting recipes executed
     * on a bound Mechanical Crafter.
     */
    public static void registerHandlers() {
        ModRecipeHandlers.registerIfAbsent(new MechanicalCrafterRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new SequencedAssemblyRecipeHandler());
        MechanicalCrafterRecipeHandler.registerAutomaticShapedAlias();
    }

    /**
     * Explicitly registers Create's global recipe-level exclusion predicate in {@link ModType}
     * for Create fan processing ({@code create:splashing}, {@code create:haunting}) and display-only
     * recipes ({@code create:conversion}, {@code create:mystery_conversion},
     * {@code LogStrippingFakeRecipes}).
     *
     * <p>Deliberately does NOT include {@code CreateExclusionRules#isIgnoredInAutomation}
     * ({@code #create:automation_ignore} / {@code *_manual_only}) globally, because Create 6.0.8
     * tags cross-mod recipes such as {@code occultism:spirit_trade} and {@code occultism:ritual}
     * in {@code #create:automation_ignore} and {@code ManualApplicationRecipe} uses
     * {@code *_manual_only}. Automation-ignore filtering stays scoped to automated Create handlers.</p>
     */
    public static void registerExclusions() {
        ModType.registerRecipeExclusion(
                "create_excluded_recipes",
                recipe -> recipe != null
                        && (CreateExclusionRules.isExcludedFanRecipe(recipe)
                        || CreateExclusionRules.isDisplayOnlyRecipe(recipe)));
    }

    /**
     * Registers live world-state rules verifying Mechanical Crafter array layout fit and
     * Sequenced Assembly anchor machine structural validity.
     */
    public static void registerStateRules() {
        AltarBindingRegistry.registerRecipeMachineStateRule(SequencedAssemblyMachineSupport.CRAFTER_STATE_RULE);
        AltarBindingRegistry.registerRecipeMachineStateRule(
                SequencedAssemblyMachineSupport.SEQUENCED_ASSEMBLY_STATE_RULE);
    }

    /**
     * Registers server-side preview and candidate readiness checks for Mechanical Crafter
     * and Sequenced Assembly (idempotent).
     */
    public static void registerPrerequisiteChecks() {
        if (!PREREQUISITE_CHECKS_REGISTERED.compareAndSet(false, true)) return;

        CraftPrerequisiteChecks.SERVER.registerPreview(
                SequencedAssemblyMachineSupport::inspectCrafterPreview,
                false,
                CreateModIds.ID_MECHANICAL_CRAFTER);

        CraftPrerequisiteChecks.SERVER.registerPreview(
                SequencedAssemblyMachineSupport::inspectSequencedAssemblyPreview,
                true,
                CreateModIds.ID_SEQUENCED_ASSEMBLY);

        CraftPrerequisiteChecks.SERVER.registerCandidates(
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                SequencedAssemblyMachineSupport::inspectSequencedAssemblyCandidates);
    }

    /** Registers plan-tree machine hint lang keys via {@link CreateMachineHints}. */
    public static void registerHints() {
        CreateMachineHints.registerHints(
                CreateModIds.ID_MECHANICAL_CRAFTER,
                "rsi.create.hint.crafter_topology",
                "rsi.create.hint.crafter_kinetic",
                "rsi.create.hint.crafter_output");

        CreateMachineHints.registerHints(
                CreateModIds.ID_SEQUENCED_ASSEMBLY,
                "rsi.create.hint.assembly_machines",
                "rsi.create.hint.assembly_filters",
                "rsi.create.hint.assembly_probabilistic");
    }
}
