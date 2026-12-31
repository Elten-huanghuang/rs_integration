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
import com.simibubi.create.content.kinetics.deployer.ItemApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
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

    private static final Preview HAND_OCCUPIED = Preview.of(
            List.of(Component.translatable(CreateDeployerSupport.HAND_OCCUPIED)), true);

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
                .withContextualInputs()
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
                true,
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

        if (player != null && player.server != null) {
            Preview machines = inspectBoundDeployers(binding, inputs);
            warnings.addAll(machines.warnings());
            blocked = machines.blocked();
        }

        // 中间步骤不携带前置合成列表，工具供应由整单规划核算，避免误报待合成的工具缺失。
        if (binding.position() == null && binding.dimension() == null && steps.isEmpty()) {
            return Preview.of(warnings, blocked);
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

    private static Preview inspectBoundDeployers(
            CraftPrerequisiteChecks.Binding binding, CreateDeployerSupport.RecipeInputs inputs) {
        ServerPlayer player = binding.player();
        Recipe<?> recipe = binding.recipe();
        // 已装催化剂会从需求中扣除，此时只能按持有该催化剂的机器判断。
        if (inputs.keepHeldItem() && recipe instanceof ItemApplicationRecipe app) {
            var installed = DeployerRecipeHandler.findInstalledCatalyst(player, app, true);
            if (installed != null) return inspectMachine(installed, inputs, true);
        }

        // JEI 给出的坐标可能属于另一种材料，中间步骤也可能完全没有坐标。
        var machines = AltarBindingRegistry.getBoundMachinesForRecipe(
                player, ModType.byId(CreateModIds.ID_DEPLOYER), recipe.getId());
        Preview waiting = null;
        Preview blocked = null;
        for (var machine : machines) {
            ServerLevel level = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, machine.dim()));
            var pos = machine.pos();
            if (!CreateKineticSupport.arePositionsLoaded(level, pos, pos.below(), pos.below(2))) continue;
            var check = CreateDeployerSupport.validateStructure(level, pos);
            Preview candidate = inspectMachine(check, inputs, false);
            if (!candidate.blocked()) {
                if (candidate.warnings().isEmpty()) return candidate;
                if (waiting == null) waiting = candidate;
            } else if (blocked == null || HAND_OCCUPIED.equals(candidate)) {
                blocked = candidate;
            }
        }
        if (waiting != null) return waiting;
        if (blocked != null) return blocked;
        if (machines.isEmpty() && binding.position() != null) {
            ServerLevel level = ServerLevelLookup.resolveLevel(player.server, binding.dimension(), player);
            if (CreateKineticSupport.isPosLoaded(level, binding.position())) {
                return inspectMachine(CreateDeployerSupport.validateStructure(level, binding.position()), inputs, false);
            }
        }
        return Preview.info(List.of());
    }

    private static Preview inspectMachine(CreateDeployerSupport.StructureCheck structure,
                                          CreateDeployerSupport.RecipeInputs inputs, boolean reuse) {
        DeployerBlockEntity deployer = structure.deployer();
        if (!structure.valid() || deployer == null) {
            var error = structure.errorMessage();
            return Preview.of(error == null ? List.of() : List.of(error), true);
        }
        var state = CreateDeployerSupport.readDeployerState(deployer);
        var handler = CreateDeployerSupport.itemHandler(deployer);
        // 派生的 _using_deployer 配方可能未经过绑定注册表的过滤槽检查。
        if (!reuse && !CreateDeployerSupport.filterAllowsAnyCandidate(deployer, inputs.held())) {
            return Preview.of(List.of(Component.translatable("rsi.create.deploy.error.deployer_filter_mismatch")), true);
        }
        if (!inputs.keepHeldItem() && state.isUseMode()) {
            if (handler == null || deployer.getPlayer() == null) {
                return Preview.of(List.of(Component.translatable("rsi.create.deploy.error.deployer_not_ready")), true);
            }
            if (!handler.getHeld().isEmpty()) return HAND_OCCUPIED;
        }
        String key = CreateDeployerSupport.checkPreFeedBlockReason(deployer, state, handler,
                reuse ? DeployerHeldItemSession.readFakePlayerMainHand(deployer) : null, null);
        if (key == null) return Preview.info(List.of());
        return Preview.of(List.of(Component.translatable(key)),
                "rsi.create.deploy.error.deployer_punch_mode".equals(key)
                        || "rsi.create.deploy.error.deployer_filter_mismatch".equals(key));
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
