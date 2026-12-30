package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks.Preview;
import com.huanghuang.rsintegration.mods.common.ModBootstrapSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMachineHints;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.pairs;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.s;

/**
 * Unified Phase 2 wiring entry point for Create 6.0.8 Deployer, Manual Item Application,
 * Sandpaper Polishing, and Special Crafting ({@code toolbox_dyeing}, {@code item_copying}).
 *
 * <p>Strictly depends only on {@code mods.create.common}, RSI core registries, and Create 6.0.8
 * public server-safe classes (zero client references, zero sibling sub-package imports).</p>
 */
public final class CreateDeployRegistration {
    private static final String DEPLOYER_RECIPE_CLASS =
            "com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe";
    private static final String MANUAL_APPLICATION_RECIPE_CLASS =
            "com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe";
    private static final String SANDPAPER_RECIPE_CLASS =
            "com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe";
    private static final String DEPLOYER_BLOCK_CLASS =
            "com.simibubi.create.content.kinetics.deployer.DeployerBlock";

    private static final AtomicBoolean BINDINGS_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean STATE_RULES_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean PREREQUISITE_CHECKS_REGISTERED = new AtomicBoolean(false);

    private CreateDeployRegistration() {}

    public static void registerModTypes() {
        ModBootstrapSupport.typeJei(
                        CreateModIds.ID_DEPLOYER,
                        s(DEPLOYER_RECIPE_CLASS),
                        s("deployer"),
                        s(CreateModIds.ID_DEPLOYER),
                        delegateSupplier(DeployerBatchDelegate.class.getName()),
                        pairs(CreateModIds.JEI_DEPLOYING, CreateModIds.ID_DEPLOYER),
                        pairs(DEPLOYER_RECIPE_CLASS, CreateModIds.ID_DEPLOYER))
                .allowDeterministicProjection("机械手装配仅投影必出主产物，催化剂与耐久工具按实际语义结算");

        // Manual Item Application: virtual (no fictional machine!). Intentionally passes null for
        // jeiRecipePrefixes so LogStrippingFakeRecipes (*_via_vanilla_stripping) never get a JEI/EMI button.
        BatchDelegateRegistry.registerVirtual(
                        CreateModIds.ID_ITEM_APPLICATION,
                        s(MANUAL_APPLICATION_RECIPE_CLASS),
                        delegateSupplier(ItemApplicationBatchDelegate.class.getName()))
                .allowDeterministicProjection("手动应用仅投影必出主产物，已绑定机械手时优先自动执行");
        ModType.configureJei(
                CreateModIds.ID_ITEM_APPLICATION,
                pairs(CreateModIds.JEI_ITEM_APPLICATION, CreateModIds.ID_ITEM_APPLICATION),
                null,
                "gui.rs_integration.jei.create_item_application_craft");
        ModType.registerRecipeExclusion(
                "create_deploy_log_stripping_fake",
                CreateExclusionRules::isLogStrippingFakeRecipe);

        // Sandpaper Polishing: virtual player-hand polishing (no fictional machine!), while
        // Deployer + sandpaper automation is also available under create:deploying.
        BatchDelegateRegistry.registerVirtual(
                        CreateModIds.ID_SANDPAPER,
                        s(SANDPAPER_RECIPE_CLASS),
                        delegateSupplier(SandPaperPolishingBatchDelegate.class.getName()))
                .allowDeterministicProjection("砂纸打磨仅投影必出主产物，按每次 1 点耐久磨损结算");
        ModType.configureJei(
                CreateModIds.ID_SANDPAPER,
                pairs(CreateModIds.JEI_SANDPAPER_POLISHING, CreateModIds.ID_SANDPAPER),
                pairs(SANDPAPER_RECIPE_CLASS, CreateModIds.ID_SANDPAPER),
                "gui.rs_integration.jei.create_sandpaper_craft");
    }

    public static void registerBindings() {
        if (!BINDINGS_REGISTERED.compareAndSet(false, true)) return;
        ModBootstrapSupport.bindIds(
                CreateModIds.MOD_ID,
                CreateModIds.ID_DEPLOYER,
                RSIntegrationConfig.ENABLE_CREATE,
                List.of(DEPLOYER_BLOCK_CLASS),
                List.of(CreateModIds.BLOCK_DEPLOYER.toString()),
                CreateModIds.ID_DEPLOYER,
                false);
        BindingEventHandler.registerBindingValidator(
                CreateModIds.ID_DEPLOYER,
                CreateDeployerSupport::validateForBinding);
    }

    public static void registerHandlers() {
        ModRecipeHandlers.registerIfAbsent(new DeployerRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new ManualApplicationRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new SandPaperPolishingRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new CreateToolboxDyeingRecipeHandler());
        ModRecipeHandlers.registerIfAbsent(new CreateItemCopyingRecipeHandler());
        CreateSpecialCraftingSupport.registerDynamicTargets();
        CreateDeployRecipeLookup.registerLookups();
    }

    public static void registerStateRules() {
        if (!STATE_RULES_REGISTERED.compareAndSet(false, true)) return;
        AltarBindingRegistry.registerRecipeMachineStateRule(CreateDeployerSupport.deployerStateRule());
    }

    public static void registerPrerequisiteChecks() {
        if (!PREREQUISITE_CHECKS_REGISTERED.compareAndSet(false, true)) return;

        CraftPrerequisiteChecks.SERVER.registerPreview(
                CreateDeployRegistration::inspectDeployerPreview,
                false,
                CreateModIds.ID_DEPLOYER);

        CraftPrerequisiteChecks.SERVER.registerPreview(
                CreateDeployRegistration::inspectItemApplicationPreview,
                false,
                CreateModIds.ID_ITEM_APPLICATION);

        CraftPrerequisiteChecks.SERVER.registerPreview(
                CreateDeployRegistration::inspectSandPaperPreview,
                false,
                CreateModIds.ID_SANDPAPER);
    }

    public static void registerHints() {
        CreateMachineHints.registerHints(
                CreateModIds.ID_DEPLOYER,
                "rsi.create.deploy.hint.deployer_depot",
                "rsi.create.deploy.hint.deployer_mode_filter",
                "rsi.create.deploy.hint.deployer_keep_held");

        CreateMachineHints.registerHints(
                CreateModIds.ID_ITEM_APPLICATION,
                "rsi.create.deploy.hint.item_application_paths",
                "rsi.create.deploy.hint.item_application_manual_only");

        CreateMachineHints.registerHints(
                CreateModIds.ID_SANDPAPER,
                "rsi.create.deploy.hint.sandpaper_durability",
                "rsi.create.deploy.hint.sandpaper_deployer_alt");
    }

    // -------------------------------------------------------------------------
    // Preview prerequisite checks
    // -------------------------------------------------------------------------

    static Preview inspectDeployerPreview(CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        Recipe<?> recipe = binding.recipe();
        ServerPlayer player = binding.player();

        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(recipe);
        if (inputs == null) {
            return Preview.of(List.of(Component.translatable("rsi.create.error.recipe")), true);
        }

        if (binding.position() != null && player != null && player.server != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, binding.dimension(), player);
            BlockPos pos = binding.position();
            if (CreateKineticSupport.isPosLoaded(level, pos)) {
                CreateDeployerSupport.StructureCheck structure = CreateDeployerSupport.validateStructure(level, pos);
                if (!structure.valid()) {
                    if (structure.errorMessage() != null) warnings.add(structure.errorMessage());
                    blocked = true;
                } else if (structure.deployer() != null) {
                    DeployerBlockEntity deployer = structure.deployer();
                    CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
                    String blockKey = CreateDeployerSupport.checkPreFeedBlockReason(
                            deployer, state, CreateDeployerSupport.itemHandler(deployer), null, inputs.held());
                    if (blockKey != null) {
                        warnings.add(Component.translatable(blockKey));
                        if ("rsi.create.deploy.error.deployer_punch_mode".equals(blockKey)
                                || "rsi.create.deploy.error.deployer_filter_mismatch".equals(blockKey)) {
                            blocked = true;
                        }
                    }
                }
            }
        }

        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.role() == DemandRole.DURABILITY) {
            var toolCheck = CreateDeployToolSemantics.evaluateToolPlan(
                    player, inputs.held(), binding.endpoint(), steps,
                    "rsi.create.deploy.error.tool_missing");
            warnings.addAll(toolCheck.warnings());
            blocked |= toolCheck.blocksExecution();
        }
        return Preview.of(warnings, blocked);
    }

    static Preview inspectItemApplicationPreview(CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        Recipe<?> recipe = binding.recipe();
        if (CreateExclusionRules.isLogStrippingFakeRecipe(recipe)) {
            return Preview.of(List.of(
                    Component.translatable("rsi.create.deploy.error.log_stripping_fake_recipe")), true);
        }
        if (!(recipe instanceof ManualApplicationRecipe manual)
                || !ManualApplicationRecipeHandler.isRealManualApplicationRecipe(manual)) {
            return Preview.of(List.of(Component.translatable("rsi.create.error.recipe")), true);
        }

        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        ServerPlayer player = binding.player();

        boolean manualOnly = !ManualApplicationRecipeHandler.allowsDeployerAutomation(manual);
        boolean hasBoundDeployer = false;
        if (!manualOnly && player != null) {
            ModType deployerType = ModType.byId(CreateModIds.ID_DEPLOYER);
            hasBoundDeployer = !AltarBindingRegistry.getBoundMachinesForRecipe(
                    player, deployerType, manual.getId()).isEmpty();
        }

        if (manualOnly) {
            warnings.add(Component.translatable("rsi.create.deploy.info.item_application_manual_only"));
        } else if (hasBoundDeployer) {
            warnings.add(Component.translatable("rsi.create.deploy.info.item_application_via_deployer"));
        } else {
            warnings.add(Component.translatable("rsi.create.deploy.info.item_application_manual"));
        }

        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(manual);
        if (inputs != null) {
            IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
            if (heldSpec.role() == DemandRole.DURABILITY) {
                var toolCheck = CreateDeployToolSemantics.evaluateToolPlan(
                        player, inputs.held(), binding.endpoint(), steps,
                        "rsi.create.deploy.error.tool_missing");
                warnings.addAll(toolCheck.warnings());
                blocked |= toolCheck.blocksExecution();
            }
        }
        return Preview.of(warnings, blocked);
    }

    static Preview inspectSandPaperPreview(CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        var check = CreateDeployToolSemantics.evaluateToolPlan(
                binding.player(),
                CreateDeployToolSemantics.sandPaperIngredient(),
                binding.endpoint(),
                steps,
                "rsi.create.deploy.error.sandpaper_missing");
        return Preview.of(check.warnings(), check.blocksExecution());
    }
}
