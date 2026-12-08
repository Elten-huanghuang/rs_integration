package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.batch.CraftPlanDecisionRules.FrozenPlanAssessment;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator.StalePlanningResultException;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

/** 将无预览缓存的执行请求提交给不可变纯配方规划器。 */
final class CraftPureExecutionPlanner {
    private CraftPureExecutionPlanner() {}

    @Nullable
    static Function<ResourceLocation, List<RecipeNode>> stockDependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> available,
            DynamicTargetRecipeProvider.CaptureBudget budget) {
        return stockDependencyLookup(player, available, budget, false);
    }

    @Nullable
    static Function<ResourceLocation, List<RecipeNode>> stockDependencyLookup(
            ServerPlayer player, Map<StackKey, ? extends Number> available,
            DynamicTargetRecipeProvider.CaptureBudget budget, boolean preview) {
        return !preview && (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()
                || !CraftExecutionPolicy.allowsMachineDependencies()) ? null
                : DynamicTargetRecipeProvider.dependencyLookup(player, available, budget);
    }

    /**
     * 没有预览缓存时，先用不可变图规划工作台执行。
     */
    static boolean queue(
            ServerPlayer player, CraftingRecipe recipe, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
            OutputDestination outputDestination, MachineSelectionMode machineSelectionMode,
            @Nullable CraftStorageEndpoint storageEndpoint,
            @Nullable StorageReference storageReference, Map<String, ItemStack> materialLocks,
            PlanningPreferences preferences) {
        if (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) return false;

        ItemStack recipeOutput = ModRecipeHandlers.tryGetResultItem(
                recipe, player.serverLevel().registryAccess());
        if (recipeOutput.isEmpty()) return false;

        final CraftPlanningApplicationService.BindingAwareGraph bindingGraph;
        try {
            var graph = CraftPlanningApplicationService.captureStockDependencies(player,
                    ImmutableRecipeGraphProjector.capture(player.serverLevel()), recipeId,
                    MaterialSources.listAllAvailable(player, storageEndpoint), false);
            bindingGraph = CraftPlanningApplicationService.scopedBindingAwareGraph(player, graph, recipeId, inferMode);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            if (!materialLocks.isEmpty()) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return true;
            }
            RSIntegrationMod.debug("[RSI-exec] immutable graph unavailable for {}: {}",
                    recipeId, unavailable.toString());
            return false;
        }
        ImmutableRecipeGraph recipeGraph;
        try {
            recipeGraph = LockedRecipeProjection.freeze(player, bindingGraph.graph(), recipeId, false, materialLocks);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (IllegalArgumentException invalid) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }
        if (CraftPlanDecisionRules.unfrozenRequest(bindingGraph.hasUnfrozenInputs(),
                true, recipeGraph.recipesById().containsKey(recipeId)) != null) return false;

        submit(
                player, recipeId, forcedRecipes, dimension, position, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode,
                storageEndpoint, storageReference, materialLocks, recipeGraph,
                bindingGraph.blockedOutputIds(), "pure", null, preferences, true);
        return true;
    }

    /**
     * 机器终端在服务端线程解析超时时转入后台规划。
     * 合成根只用于规划，执行仍追加 typed 机器终端，不能绕过对应 delegate。
     */
    static boolean queuePhysical(
            ServerPlayer player, Recipe<?> recipe, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
            OutputDestination outputDestination, MachineSelectionMode machineSelectionMode,
            @Nullable CraftStorageEndpoint storageEndpoint,
            @Nullable StorageReference storageReference,
            List<ScaledIngredientSpec> scaledSpecs,
            ItemStack recipeOutput,
            Map<String, ItemStack> materialLocks, PlanningPreferences preferences) {
        if (materialLocks.isEmpty() && storageEndpoint == null
                && !RegisteredMaterialSources.hasEnabled(preferences.materialSources())
                || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()
                || recipeOutput == null || recipeOutput.isEmpty()) return false;

        final CraftPlanningApplicationService.BindingAwareGraph bindingGraph;
        try {
            var graph = CraftPlanningApplicationService.captureStockDependencies(player,
                    ImmutableRecipeGraphProjector.capture(player.serverLevel()), recipeId,
                    MaterialSources.listAllAvailable(player, storageEndpoint), false);
            bindingGraph = CraftPlanningApplicationService.scopedBindingAwareGraph(player, graph, recipeId, inferMode);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            if (!materialLocks.isEmpty()) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return true;
            }
            RSIntegrationMod.debug(
                    "[RSI-exec] immutable graph unavailable for physical recipe {}: {}",
                    recipeId, unavailable.toString());
            return false;
        }
        if (CraftPlanDecisionRules.unfrozenRequest(bindingGraph.hasUnfrozenInputs(),
                true, true) != null) return false;
        ImmutableRecipeGraph baseGraph = bindingGraph.graph();
        RecipeNode indexed = baseGraph.recipesById().get(recipeId);
        if (indexed != null && SelfAmplifyingRecipePolicy.isSelfAmplifying(indexed)) return false;
        List<ImmutableRecipeGraph.IngredientRef> inputs;
        try {
            scaledSpecs = MaterialLocks.narrowScaledSpecs(recipeId, scaledSpecs, materialLocks);
            inputs = physicalRootInputs(baseGraph, recipeId, scaledSpecs, repeatCount, materialLocks.isEmpty());
        } catch (IllegalArgumentException invalid) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }
        if (inputs == null || inputs.isEmpty()) return false;

        MaterialRef outputRef = ImmutableRecipeGraphProjector.material(
                recipeOutput, recipeOutput.hasTag());
        RecipeNode syntheticRoot = new RecipeNode(
                recipeId, outputRef,
                Math.multiplyExact((long) Math.max(1, recipeOutput.getCount()), Math.max(1, repeatCount)),
                inputs);
        ImmutableRecipeGraph planningGraph;
        try {
            planningGraph = LockedRecipeProjection.freeze(player, withPlanningRoot(baseGraph, syntheticRoot),
                    recipeId, true, materialLocks);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (IllegalArgumentException invalid) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }

        submit(
                player, recipeId, forcedRecipes, dimension, position, repeatCount, inferMode,
                baseItem, targetOutput, outputDestination, machineSelectionMode,
                storageEndpoint, storageReference, materialLocks, planningGraph,
                bindingGraph.blockedOutputIds(),
                "physical", List.copyOf(scaledSpecs), preferences, true);
        return true;
    }

    static CraftPlanningApplicationService.BindingAwareGraph captureSlotTarget(
            ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs, int repeatCount,
            boolean inferMode, boolean allowDependencies, Map<String, ItemStack> locks,
            @Nullable ItemStack selectedOutput, Map<StackKey, Long> available) {
        return captureSlotTarget(player, recipe, specs, repeatCount, inferMode, allowDependencies,
                locks, selectedOutput, available, false);
    }

    static CraftPlanningApplicationService.BindingAwareGraph captureSlotTarget(
            ServerPlayer player, Recipe<?> recipe, List<ScaledIngredientSpec> specs, int repeatCount,
            boolean inferMode, boolean allowDependencies, Map<String, ItemStack> locks,
            @Nullable ItemStack selectedOutput, Map<StackKey, Long> available, boolean preview) {
        var graph = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        var indexed = graph.recipesById().get(recipe.getId());
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (indexed == null || handler == null) return new CraftPlanningApplicationService.BindingAwareGraph(
                new ImmutableRecipeGraph(Map.of()), Set.of(), false);
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        var lookup = allowDependencies ? stockDependencyLookup(player, available, budget, preview) : null;
        if (handler.requiresFrozenPlanningRoot(recipe, selectedOutput)) {
            if (selectedOutput != null && !selectedOutput.isEmpty()) {
                var output = ImmutableRecipeGraphProjector.material(selectedOutput, true);
                indexed = graph.recipesByOutput().getOrDefault(output, List.of()).stream()
                        .filter(node -> node.recipeId().equals(recipe.getId())).findFirst()
                        .orElseThrow(UnsupportedSlotInput::new);
            }
            if (!allowDependencies) graph = new ImmutableRecipeGraph(Map.of());
            var selected = ImmutableRecipeGraphProjector.captureDynamicTarget(
                    graph, indexed, List.of(), budget, lookup);
            var scoped = CraftPlanningApplicationService.scopedBindingAwareGraph(
                    player, selected, recipe.getId(), inferMode, preview);
            return new CraftPlanningApplicationService.BindingAwareGraph(
                    LockedRecipeProjection.freeze(player, scoped.graph(), recipe.getId(), false, locks),
                    scoped.blockedOutputIds(), scoped.hasUnfrozenInputs());
        }
        var inputs = new ArrayList<ImmutableRecipeGraph.IngredientRef>();
        for (var spec : specs) {
            budget.checkpoint();
            if (spec.isEmpty()) continue;
            int divisor = spec.role() == DemandRole.CATALYST ? 1 : Math.max(1, repeatCount);
            if (spec.count() % divisor != 0L) {
                return new CraftPlanningApplicationService.BindingAwareGraph(
                        new ImmutableRecipeGraph(Map.of()), Set.of(), false);
            }
            var input = ImmutableRecipeGraphProjector.projectIngredient(
                    new ScaledIngredientSpec(spec.ingredient(), spec.count() / divisor, spec.consumption()));
            if (input == null) return new CraftPlanningApplicationService.BindingAwareGraph(
                    new ImmutableRecipeGraph(Map.of()), Set.of(), false);
            inputs.add(input);
        }
        if (inputs.size() != indexed.inputs().size()) return new CraftPlanningApplicationService.BindingAwareGraph(
                new ImmutableRecipeGraph(Map.of()), Set.of(), false);
        RecipeNode root = indexed.withOutputAndInputs(indexed.output(), inputs)
                .withSlotBindings(handler.machineSlotBindings(recipe));
        if (!allowDependencies) graph = new ImmutableRecipeGraph(Map.of());
        graph = ImmutableRecipeGraphProjector.captureDynamicTarget(graph, root, List.of(), budget, lookup);
        var scoped = CraftPlanningApplicationService.scopedBindingAwareGraph(
                player, graph, recipe.getId(), inferMode, preview);
        budget.checkpointTraversal();
        return withLockedDependencies(player, scoped, recipe.getId(), locks);
    }

    private static CraftPlanningApplicationService.BindingAwareGraph withLockedDependencies(
            ServerPlayer player, CraftPlanningApplicationService.BindingAwareGraph scoped,
            ResourceLocation id, Map<String, ItemStack> locks) {
        var frozen = LockedRecipeProjection.freeze(player, scoped.graph(), id, true, locks);
        if (!frozen.requestLocal()) {
            frozen = new ImmutableRecipeGraph(frozen.recipesByOutput(), frozen.recipesById(),
                    frozen.coProductsByItem(), true, frozen.frozenVariants());
        }
        return new CraftPlanningApplicationService.BindingAwareGraph(
                frozen, scoped.blockedOutputIds(), scoped.hasUnfrozenInputs());
    }

    static final class UnsupportedSlotInput extends IllegalArgumentException {}

    static void queueFrozenRoot(ServerPlayer player, Recipe<?> recipe, List<IngredientSpec> specs, int executions,
            boolean inferMode, @Nullable ResourceLocation dim, @Nullable BlockPos position,
            @Nullable CraftStorageEndpoint endpoint, @Nullable StorageReference reference,
            @Nullable ItemStack target, OutputDestination destination, MachineSelectionMode machineMode,
            Map<String, String> forced, Map<ResourceLocation, ResourceLocation> overrides,
            Map<String, ItemStack> locks, PlanningPreferences preferences) {
        ItemStack output = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
        output = CraftTerminalSteps.selectFrozenItemTarget(recipe, output, target);
        if (output.isEmpty()) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        queueSlotTarget(player, recipe, executions, inferMode,
                CraftIngredientPlanMath.scaleTerminalIngredientSpecs(recipe, specs, output, executions),
                dim, position, endpoint, reference, output, destination, machineMode, forced, overrides, locks, preferences);
    }

    /** 已签收的槽位使用冻结图，连同本次请求涉及的外部报价一起求解。 */
    static boolean queueSlotTarget(
            ServerPlayer player, Recipe<?> recipe, int repeatCount, boolean inferMode,
            List<ScaledIngredientSpec> specs, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, @Nullable CraftStorageEndpoint endpoint,
            @Nullable StorageReference reference, @Nullable ItemStack targetOutput,
            OutputDestination destination, MachineSelectionMode machineMode, Map<String, String> forced,
            Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        ResourceLocation recipeId = recipe.getId();
        boolean allowDependencies = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        var locked = MaterialLocks.narrowScaledSpecs(recipeId, specs, locks);
        var physical = MaterialSources.readAllAvailable(player, endpoint, true);
        if (!physical.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return true;
        }
        final CraftPlanningApplicationService.BindingAwareGraph binding;
        try {
            binding = captureSlotTarget(player, recipe, locked, repeatCount, inferMode, allowDependencies, locks,
                    targetOutput, physical.counts());
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
            return true;
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (IllegalArgumentException unsupported) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }
        if (binding.hasUnfrozenInputs()) {
            if (!CraftTerminalSteps.requiresFrozenRoot(recipe, targetOutput)) return false;
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }
        if (!binding.graph().recipesById().containsKey(recipeId)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return true;
        }
        ResourceKey<Level> dim = dimension == null ? player.serverLevel().dimension()
                : ResourceKey.create(Registries.DIMENSION, dimension);
        BlockPos lookup = position == null ? player.blockPosition() : position;
        Map<StackKey, Long> available = physical.counts();
        PlanningSnapshot snapshot = PlanningSnapshotFactory.capture(player.getUUID(), 0L, recipeId,
                available, overrides, binding.graph(), PlanningStateValidator.networkFingerprint(reference, available),
                PlanningStateValidator.bindingFingerprint(player, dim, position), binding.blockedOutputIds(),
                false, preferences).withBindingAnchor(dim, position);
        var quoted = allowDependencies
                ? RevalidationStock.captureRevalidationStock(player, endpoint, preferences, recipeId)
                : StockSnapshot.EMPTY;
        var frozen = snapshot.withExtensionStock(quoted);
        var planning = frozen.withExtensionStock(quoted, frozen.mayUseExtensionStock(locked,
                RecipeIndex.pureIncompatibleOutputIds(player.serverLevel())));
        CraftPlanningRuntime.planRequests().submit(planning, repeatCount, player.getServer()::execute,
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed -> {
                    if (player.hasDisconnected() || player.isRemoved()) return;
                    if (!CraftPlanningRevision.isCurrent(completed.snapshot().recipeRevision())) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                        return;
                    }
                    var result = completed.result();
                    if (!result.feasible()) {
                        CraftPlanningApplicationService.sendPurePlanningFailure(
                                player, result, available, snapshot.bindingBlockedOutputIds());
                        return;
                    }
                    try (var sources = preferences.materialSources().enter()) {
                        CraftPlanGraph graph = PurePlanGraphAdapter.toOutputGraph(result, available);
                        if (!revalidateExecution(player, planning, graph, dim, lookup, reference)) return;
                        CraftExecutionService.launchGraph(player, endpoint, graph, recipeId, null, targetOutput,
                                destination, machineMode, dimension, position, forced, locks, 0L,
                                chain -> chain.useInitialSourceQuote(planning.extensionStock()));
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RSIntegrationMod.LOGGER.warn("冻结根配方的发料图无法重放：{}", recipeId, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                }, failure -> {
                    if (failure instanceof StalePlanningResultException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    } else if (failure instanceof RejectedExecutionException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                    } else if (!(failure instanceof CancellationException)) {
                        RSIntegrationMod.LOGGER.warn("机器槽位规划未完成：{}", recipeId, failure);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.internal_error");
                    }
                });
        return true;
    }

    static CraftPlanningApplicationService.BindingAwareGraph captureDynamicTarget(
            ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target,
            String modType, List<ScaledIngredientSpec> lockedInputs, Map<StackKey, Long> available) {
        return captureDynamicTarget(player, recipe, target, modType, lockedInputs, null, available, true);
    }

    private static CraftPlanningApplicationService.BindingAwareGraph captureDynamicTarget(
            ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target,
            String modType, List<ScaledIngredientSpec> lockedInputs,
            @Nullable List<ImmutableRecipeGraph.IngredientRef> frozenInputs, Map<StackKey, Long> available,
            boolean preview) {
        ImmutableRecipeGraph graph = ImmutableRecipeGraphProjector.capture(player.serverLevel());
        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        List<ImmutableRecipeGraph.IngredientRef> inputs;
        if (frozenInputs != null) {
            inputs = frozenInputs;
        } else {
            inputs = new ArrayList<>();
            for (ScaledIngredientSpec spec : lockedInputs) {
                budget.checkpoint();
                if (spec.isEmpty()) continue;
                var input = spec.ingredient() instanceof IngredientMatcher.AuthoritativePredicate ? null
                        : ImmutableRecipeGraphProjector.projectIngredient(spec);
                if (input == null && !IngredientMatcher.hasCompleteItemList(spec.ingredient())) {
                    input = ImmutableRecipeGraphProjector.freezeRequestIngredient(spec, available.keySet(),
                            List.of(), graph, budget::checkpoint);
                    if (input == null && (spec.role() == DemandRole.CONSUMED || spec.role() == DemandRole.CATALYST)) {
                        throw new UnresolvedPredicate(inputs.size() + 1, spec.ingredient().getClass().getSimpleName());
                    }
                }
                if (input == null) return new CraftPlanningApplicationService.BindingAwareGraph(
                        new ImmutableRecipeGraph(Map.of()), Set.of(), true);
                inputs.add(input);
            }
        }
        ItemStack output = target.output();
        RecipeNode root = new RecipeNode(recipe.getId(), ImmutableRecipeGraphProjector.material(output, true),
                output.getCount(), inputs, modType, recipe.getId()).withBoundExecutionOutput();
        boolean automatic = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        if (!automatic) graph = new ImmutableRecipeGraph(Map.of());
        var variants = automatic && (preview || CraftExecutionPolicy.allowsMachineDependencies())
                ? target.candidates() : List.<RecipeNode>of();
        var scoped = ImmutableRecipeGraphProjector.captureDynamicTarget(
                graph, root, variants, budget, stockDependencyLookup(player, available, budget, preview));
        var capture = CraftPlanningApplicationService.bindingCapture(player, scoped, false, recipe.getId(), preview);
        capture.advance(() -> {
            budget.checkpointTraversal();
            return true;
        });
        var filtered = capture.result();
        budget.checkpointTraversal();
        return filtered;
    }

    static final class UnresolvedPredicate extends IllegalArgumentException {
        final int slot;
        final String materialType;

        UnresolvedPredicate(int slot, String materialType) {
            super("材料槽 " + slot + " 的谓词无已验证候选：" + materialType);
            this.slot = slot;
            this.materialType = materialType;
        }
    }

    static CraftPlanningApplicationService.BindingAwareGraph captureTerminalPrefix(
            ServerPlayer player, Recipe<?> recipe, ModType type, List<ScaledIngredientSpec> specs, int operations,
            @Nullable FrozenTerminalPlan terminal, Map<StackKey, Long> available, boolean preview) {
        var marker = new ItemStack(Items.BARRIER);
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        var ports = terminal != null ? terminal.roots() : handler == null ? null
                : handler.freezeTerminalInputs(recipe, specs, operations);
        // 设备终端负责磨损。规划时预留已按容量计算的工具实物，不能再缩放成耐久点。
        var frozenSpecs = specs.stream().map(spec -> spec.role() == DemandRole.DURABILITY
                ? new ScaledIngredientSpec(spec.ingredient(), spec.count(), InputConsumption.consumed())
                : spec).toList();
        var frozen = captureDynamicTarget(player, recipe,
                new DynamicTargetRecipeProvider.Target(marker, List.of(), List.of()), type.id(), frozenSpecs, ports, available,
                preview);
        var graph = frozen.graph();
        var root = graph.recipesById().get(recipe.getId());
        if (root == null) return frozen;
        // 保留请求根的输入，但不让终端标记进入生产者索引。
        var candidates = new HashMap<MaterialRef, List<RecipeNode>>();
        graph.recipesByOutput().forEach((material, bucket) -> {
            var keep = bucket.stream().filter(node -> !node.recipeId().equals(recipe.getId())).toList();
            if (!keep.isEmpty()) candidates.put(material, keep);
        });
        boolean stockOnly = !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        var prefix = new ImmutableRecipeGraph(stockOnly ? Map.of() : candidates, graph.recipesById(), true);
        return new CraftPlanningApplicationService.BindingAwareGraph(
                prefix, frozen.blockedOutputIds(), frozen.hasUnfrozenInputs());
    }

    static void queueTerminalPrefix(ServerPlayer player, Recipe<?> recipe, @Nullable ModType type, @Nullable TerminalMode mode,
            int count, boolean inferMode, List<ScaledIngredientSpec> specs, ItemStack output, boolean preparation,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable CraftStorageEndpoint endpoint, @Nullable StorageReference reference, OutputDestination destination,
            MachineSelectionMode machineMode, Map<String, String> forced,
            @Nullable Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        var id = recipe.getId();
        if (type == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        if (!preparation && !CraftTerminalSteps.fitsTerminalNodeLimit(recipe, count, 0)) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return;
        }
        MaterialSources.invalidateFor(player, endpoint);
        var physical = MaterialSources.readAllAvailable(player, endpoint, false);
        if (!physical.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return;
        }
        var prefixSpecs = CraftTerminalSteps.prefixInputs(specs, count, physical.counts());
        final CraftPlanningApplicationService.BindingAwareGraph binding;
        final FrozenTerminalPlan machine;
        try {
            machine = CraftTerminalSteps.freezeMachine(player, recipe, dimension, position, count, prefixSpecs, physical.counts());
            binding = withLockedDependencies(player, captureTerminalPrefix(player, recipe, type, prefixSpecs, count, machine, physical.counts(), false),
                    id, locks);
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
            return;
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return;
        } catch (FrozenTerminalPlan.CaptureFailure failure) {
            CraftChatNotifier.sendError(player, CraftTerminalSteps.diagnostic(failure).translationKey());
            return;
        } catch (UnresolvedPredicate failure) {
            RSIntegrationMod.LOGGER.warn("终端配方 {}：{}", id, failure.getMessage());
            CraftChatNotifier.sendError(player, "rsi.plan.failure.no_verified_ingredient",
                    id.toString(), failure.slot, failure.materialType);
            return;
        } catch (IllegalArgumentException invalid) {
            RSIntegrationMod.LOGGER.warn("无法冻结终端配方 {}：{}", id, invalid.getMessage());
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        if (binding.hasUnfrozenInputs() || !binding.graph().recipesById().containsKey(id)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        ResourceKey<Level> dim = dimension == null ? player.serverLevel().dimension()
                : ResourceKey.create(Registries.DIMENSION, dimension);
        BlockPos lookup = position == null ? player.blockPosition() : position;
        var available = physical.counts();
        var selected = overrides == null ? Map.<ResourceLocation, ResourceLocation>of() : overrides;
        var quote = preparation || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() ? StockSnapshot.EMPTY
                : RevalidationStock.captureRevalidationStock(player, endpoint, preferences, id);
        var snapshot = PlanningSnapshotFactory.capture(player.getUUID(), 0L, id, available,
                selected, binding.graph(), PlanningStateValidator.networkFingerprint(reference, available),
                PlanningStateValidator.bindingFingerprint(player, dim, lookup), binding.blockedOutputIds(),
                binding.hasUnfrozenInputs(), preferences).withBindingAnchor(dim, lookup)
                .withExtensionStock(quote, !quote.isEmpty()).withFrozenTerminal(machine);
        CraftPlanningRuntime.planRequests().submit(snapshot, 1, player.getServer()::execute,
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed -> {
                    var result = completed.result();
                    if (player.hasDisconnected() || player.isRemoved()) return;
                    if (!result.feasible()) {
                        CraftPlanningApplicationService.sendPurePlanningFailure(player, result, available, binding.blockedOutputIds());
                        return;
                    }
                    try (var sources = preferences.materialSources().enter()) {
                        CraftPlanGraph graph = PurePlanGraphAdapter.toInputGraph(result, snapshot.searchAvailability(), prefixSpecs);
                        if (!preparation) {
                            if (!CraftTerminalSteps.fitsTerminalNodeLimit(recipe, count, graph.nodes().size())) {
                                CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
                                return;
                            }
                            var terminal = type == ModType.GENERIC && recipe instanceof CraftingRecipe && mode == null
                                    ? CraftTerminalSteps.genericTerminalStep(id, count)
                                    : CraftTerminalSteps.selectedTerminalStep(id, type, inferMode, count, mode, output);
                            graph = machine == null
                                    ? CraftTerminalSteps.composeEquivalentTerminalGraph(graph, terminal, output, player.serverLevel())
                                    : CraftTerminalSteps.composeFrozenMachine(machine, graph, terminal, output, player.serverLevel(), recipe);
                        }
                        if (!revalidateExecution(player, snapshot, graph, dim, lookup, reference)) return;
                        if (preparation) {
                            if (!CraftPreparationPlans.isExecutable(graph)) {
                                CraftChatNotifier.sendError(player, "rsi.generic.preparation.none", id, "-");
                                return;
                            }
                            var products = CraftPreparationPlans.summarizePreparedOutputs(graph);
                            CraftExecutionService.launchPreparation(player, graph, id, endpoint, dimension,
                                    position, machineMode, products == null ? Component.translatable("rsi.plan.unknown_item") : products,
                                    Component.literal("-"), locks, selected);
                        } else {
                            CraftExecutionService.launchGraph(player, endpoint, graph, id, null, output,
                                    destination, machineMode, dimension, position, forced, locks, 0L,
                                    chain -> chain.useInitialSourceQuote(quote));
                        }
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RSIntegrationMod.LOGGER.warn("终端材料图无法重放：{}", id, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                }, failure -> {
                    if (failure instanceof StalePlanningResultException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    } else if (!(failure instanceof CancellationException)) {
                        CraftChatNotifier.sendError(player, failure instanceof RejectedExecutionException
                                ? "rsi.plan.failure.planner_busy" : "rsi.plan.failure.internal_error");
                    }
                });
    }

    static void queueDynamicTarget(
            ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target, String modTypeId,
            int repeatCount, boolean inferMode, List<ScaledIngredientSpec> specs, boolean preparation,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable CraftStorageEndpoint endpoint, @Nullable StorageReference reference, OutputDestination destination,
            MachineSelectionMode machineSelectionMode, Map<String, String> forcedRecipes,
            Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        final CraftPlanningApplicationService.BindingAwareGraph binding;
        ResourceLocation recipeId = recipe.getId();
        MaterialSources.invalidateFor(player, endpoint);
        var physical = MaterialSources.readAllAvailable(player, endpoint, false);
        if (!physical.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return;
        }
        try {
            binding = withLockedDependencies(player, captureDynamicTarget(player, recipe, target, modTypeId, specs, null, physical.counts(), false),
                    recipeId, locks);
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
            return;
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return;
        } catch (IllegalArgumentException invalid) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        if (binding.hasUnfrozenInputs() || !binding.graph().recipesById().containsKey(recipeId)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        ResourceKey<Level> dim = dimension == null ? player.serverLevel().dimension()
                : ResourceKey.create(Registries.DIMENSION, dimension);
        BlockPos lookup = position == null ? player.blockPosition() : position;
        Map<StackKey, Long> available = physical.counts();
        var captured = PlanningSnapshotFactory.capture(player.getUUID(), 0L, recipeId,
                available, overrides, binding.graph(), PlanningStateValidator.networkFingerprint(reference, available),
                PlanningStateValidator.bindingFingerprint(player, dim, lookup), binding.blockedOutputIds(),
                binding.hasUnfrozenInputs(), preferences).withBindingAnchor(dim, lookup);
        var quote = preparation || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() ? StockSnapshot.EMPTY
                : RevalidationStock.captureRevalidationStock(player, endpoint, preferences, recipeId);
        var offered = captured.withExtensionStock(quote);
        var snapshot = offered.withExtensionStock(quote,
                offered.mayUseExtensionStock(specs, RecipeIndex.pureIncompatibleOutputIds(player.serverLevel())));
        CraftPlanningRuntime.planRequests().submit(snapshot, 1, player.getServer()::execute,
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed -> {
                    PureRecipePlanner.Result result = completed.result();
                    if (!result.feasible()) {
                        CraftPlanningApplicationService.sendPurePlanningFailure(
                                player, result, available, snapshot.bindingBlockedOutputIds());
                        return;
                    }
                    try (var sources = preferences.materialSources().enter()) {
                        CraftPlanGraph graph = PurePlanGraphAdapter.toInputGraph(result, available, specs);
                        if (!preparation) {
                            ResolutionStep terminal = CraftTerminalSteps.backgroundPhysicalTerminalStep(
                                    recipeId, CraftPlanningApplicationService.modTypeForCachedExecution(recipe),
                                    inferMode, repeatCount);
                            graph = CraftTerminalSteps.composeBoundTerminal(graph, terminal, target.output(), recipe);
                        }
                        if (snapshot.extensionPlanning()) {
                            if (!revalidateExecution(player, snapshot, graph, dim, lookup, reference)) return;
                        } else if (PlanningStateValidator.executionGraphState(player, snapshot, graph, dim, lookup, reference)
                                != PlanningStateValidator.ExecutionState.CURRENT) {
                            CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                            return;
                        }
                        if (preparation) {
                            if (!CraftPreparationPlans.isExecutable(graph)) {
                                CraftChatNotifier.sendError(player, "rsi.generic.preparation.none", recipeId, "-");
                                return;
                            }
                            var products = CraftPreparationPlans.summarizePreparedOutputs(graph);
                            CraftExecutionService.launchPreparation(player, graph, recipeId, endpoint, dimension,
                                    position, machineSelectionMode, products == null
                                            ? Component.translatable("rsi.plan.unknown_item") : products,
                                    Component.literal("-"), locks, overrides);
                        } else {
                            CraftExecutionService.launchGraph(player, endpoint, graph, recipeId, null, target.output(),
                                    destination, machineSelectionMode, dimension, position, forcedRecipes,
                                    locks, 0L, chain -> chain.useInitialSourceQuote(snapshot.extensionStock()));
                        }
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RSIntegrationMod.LOGGER.warn("动态目标执行图无法按记录分配材料: {}", recipeId, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                }, failure -> {
                    if (failure instanceof StalePlanningResultException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    } else if (!(failure instanceof CancellationException)) {
                        RSIntegrationMod.LOGGER.warn("动态目标规划未完成: {}", recipeId, failure);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.internal_error");
                    }
                });
    }

    /**
     * 优先使用带运行时上下文的输入；TACZ 等配方可能含不可投影的自定义槽，
     * 此时回退到已冻结配方节点的标准输入，避免整条机器链退回 typed 解析。
     */
    @Nullable
    static List<ImmutableRecipeGraph.IngredientRef> physicalRootInputs(
            ImmutableRecipeGraph baseGraph, ResourceLocation recipeId,
            List<ScaledIngredientSpec> scaledSpecs, int repeatCount) {
        return physicalRootInputs(baseGraph, recipeId, scaledSpecs, repeatCount, true);
    }

    private static List<ImmutableRecipeGraph.IngredientRef> physicalRootInputs(
            ImmutableRecipeGraph baseGraph, ResourceLocation recipeId,
            List<ScaledIngredientSpec> scaledSpecs, int repeatCount, boolean allowIndexedFallback) {
        List<ImmutableRecipeGraph.IngredientRef> inputs = new ArrayList<>();
        boolean projectable = true;
        for (ScaledIngredientSpec spec : scaledSpecs) {
            if (spec.isEmpty()) continue;
            ImmutableRecipeGraph.IngredientRef projected =
                    ImmutableRecipeGraphProjector.projectIngredient(spec);
            if (projected == null) {
                projectable = false;
                break;
            }
            inputs.add(projected);
        }
        if (projectable && !inputs.isEmpty()) return List.copyOf(inputs);
        if (!allowIndexedFallback) return null;

        RecipeNode indexed = baseGraph.recipesById().get(recipeId);
        if (indexed == null) return null;
        List<ImmutableRecipeGraph.IngredientRef> canonical =
                SelfAmplifyingRecipePolicy.scaleTargetInputs(indexed, repeatCount);
        return canonical.isEmpty() ? null : canonical;
    }

    static ImmutableRecipeGraph withPlanningRoot(ImmutableRecipeGraph baseGraph, RecipeNode root) {
        // 替换同 ID 的旧终端，避免 recipesById 继续指向没有上下文的旧输入。
        Map<MaterialRef, List<RecipeNode>> projected = new HashMap<>();
        baseGraph.recipesByOutput().forEach((output, recipes) -> {
            List<RecipeNode> remaining = recipes.stream()
                    .filter(recipe -> !recipe.recipeId().equals(root.recipeId())).toList();
            if (!remaining.isEmpty()) {
                projected.put(output, remaining.size() == recipes.size() ? recipes : remaining);
            }
        });
        List<RecipeNode> candidates = new ArrayList<>(
                projected.getOrDefault(root.output(), List.of()));
        candidates.add(root);
        projected.put(root.output(), candidates);
        Map<ResourceLocation, RecipeNode> indexed = new HashMap<>(baseGraph.recipesById());
        indexed.put(root.recipeId(), root);
        return new ImmutableRecipeGraph(projected, indexed);
    }

    static ImmutableRecipeGraph selectMachineRoot(
            ImmutableRecipeGraph graph, ResourceLocation recipeId, String machineType) {
        RecipeNode indexed = graph.recipesById().get(recipeId);
        if (indexed != null && machineType.equals(indexed.modTypeId())) return graph;
        for (List<RecipeNode> candidates : graph.recipesByOutput().values()) {
            for (RecipeNode candidate : candidates) {
                if (recipeId.equals(candidate.recipeId()) && machineType.equals(candidate.modTypeId())) {
                    var roots = new HashMap<>(graph.recipesById());
                    roots.put(recipeId, candidate);
                    return new ImmutableRecipeGraph(graph.recipesByOutput(), roots, graph.coProductsByItem(),
                            true, graph.frozenVariants());
                }
            }
        }
        return graph;
    }

    private static void submit(
            ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, int repeatCount, boolean inferMode,
            @Nullable ItemStack baseItem, @Nullable ItemStack targetOutput,
            OutputDestination outputDestination, MachineSelectionMode machineSelectionMode,
            @Nullable CraftStorageEndpoint storageEndpoint,
            @Nullable StorageReference storageReference,
            Map<String, ItemStack> materialLocks, ImmutableRecipeGraph planningGraph,
            Set<ResourceLocation> blockedOutputIds,
            String planKind, @Nullable List<ScaledIngredientSpec> terminalInputs,
            PlanningPreferences preferences, boolean retryOnStale) {
        // 机器合成根已包含整批输入，后台搜索不能再次乘以执行次数。
        int plannedExecutions = terminalInputs == null ? Math.max(1, repeatCount) : 1;
        MaterialSources.invalidateFor(player, storageEndpoint);
        var physical = MaterialSources.readAllAvailable(player, storageEndpoint, false);
        Map<StackKey, Long> available = physical.counts();
        var routeInputs = AsyncPurePlanningService.RouteInputs.fromItems(
                available,
                RSIntegrationConfig.CRAFTING_PURE_DEMAND_MAX_NODES.get(),
                RSIntegrationConfig.ENABLE_CATALYST_RECIPE_PREFERENCE.get()
                        ? RecipeIndex.reusableCatalystOutputIds(player.serverLevel()) : Set.of(),
                RecipeIndex.reusableCatalystRecipeIds(player.serverLevel()),
                RecipeIndex.pureIncompatibleOutputIds(player.serverLevel()));
        ResourceLocation effectiveDimension = dimension != null
                ? dimension : player.serverLevel().dimension().location();
        BlockPos effectivePosition = position != null ? position : player.blockPosition();
        StorageReference selectedReference = storageEndpoint == null ? null : storageEndpoint.session().reference();
        var capturedStock = physical.snapshotSuccessful()
                ? RevalidationStock.captureRevalidationStock(player, storageEndpoint, preferences, recipeId)
                : null;
        PlanningSnapshot captured = PlanningSnapshotFactory.capture(
                player.getUUID(), 0L, recipeId, available,
                forcedRecipeOverrides(player, forcedRecipes), planningGraph,
                PlanningStateValidator.networkFingerprint(selectedReference, available),
                PlanningStateValidator.bindingFingerprint(player,
                        ResourceKey.create(Registries.DIMENSION, effectiveDimension),
                        effectivePosition),
                blockedOutputIds, false, preferences).withNetworkStockReadable(physical.snapshotSuccessful())
                .withExtensionStock(capturedStock);

        PlanningSnapshot snapshot = captured.withExtensionStock(capturedStock,
                hasRelevantExtensionStock(player, captured, repeatCount, terminalInputs, routeInputs.incompatibleOutputs()));

        CraftPlanningRuntime.planRequests().submitRouted(
                snapshot, routeInputs, plannedExecutions,
                player.getServer()::execute, RSIntegrationConfig.CRAFTING_MAX_STEPS.get(),
                completed -> {
                    if (player.hasDisconnected() || player.isRemoved()) return;
                    if (!CraftPlanningRevision.isCurrent(completed.snapshot().recipeRevision())) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                        return;
                    }
                    var assessment = CraftPlanDecisionRules.assessFrozenPlan(completed.snapshot(),
                            completed.forcedRecipesProjected(), completed.inspection(), completed.plan());
                    PureRecipePlanner.Result result = completed.plan();
                    if (result == null || !assessment.usable()
                            && assessment != FrozenPlanAssessment.BUDGET_EXHAUSTED) {
                        CraftChatNotifier.sendError(player, CraftFailureMessages.frozenPlanDiagnostic(
                                assessment, completed.inspection(), result).translationKey());
                        return;
                    }
                    if (!result.feasible()) {
                        RSIntegrationMod.LOGGER.warn(
                                "[RSI-exec] {} planner rejected recipe={} status={} feasibility={} missing={} states={} backtracks={} memoHits={} directReservationAttempted=true",
                                planKind, recipeId, result.status(), result.feasibility(),
                                result.missing(), result.expandedStates(), result.backtracks(),
                                result.memoHits());
                        CraftPlanningApplicationService.sendPurePlanningFailure(
                                player, result, snapshot.availableItems(),
                                snapshot.bindingBlockedOutputIds());
                        return;
                    }
                    Recipe<?> executionRecipe = CraftRecipeResolver.resolve(player.serverLevel(), recipeId);
                    if (executionRecipe == null) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                        return;
                    }
                    try {
                        CraftPlanGraph graph = executionGraph(result, snapshot.availableItems(),
                                planningGraph.recipesById().get(recipeId), terminalInputs,
                                executionRecipe, player, repeatCount, inferMode, targetOutput, materialLocks);
                        if (!revalidateExecution(player, snapshot, graph,
                                ResourceKey.create(Registries.DIMENSION, effectiveDimension),
                                effectivePosition, selectedReference)) return;
                        RSIntegrationMod.LOGGER.info(
                                "[RSI-exec] async {} plan validated recipe={} states={} graphNodes={}",
                                planKind, recipeId, result.expandedStates(), graph.nodes().size());
                        try (var ignored = preferences.materialSources().enter()) {
                            CraftExecutionService.launchGraph(
                                    player, storageEndpoint, graph, recipeId, null, targetOutput,
                                    outputDestination, machineSelectionMode, dimension, position,
                                    forcedRecipes, materialLocks, 0L,
                                    chain -> chain.useInitialSourceQuote(snapshot.extensionStock()));
                        }
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RSIntegrationMod.LOGGER.warn(
                                "[RSI-exec] Cannot execute recorded {} material flow recipe={}",
                                planKind, recipeId, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                },
                failure -> {
                    if (failure instanceof StalePlanningResultException
                            && (!retryOnStale || !CraftPlanningRevision.isCurrent(snapshot.recipeRevision()))) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                        return;
                    }
                    if (failure instanceof StalePlanningResultException) {
                        MaterialSources.invalidateFor(player, storageEndpoint);
                        RSIntegrationMod.LOGGER.info(
                                "[RSI-exec] inventory changed during async {} planning; "
                                        + "retrying once with a fresh snapshot recipe={}",
                                planKind, recipeId);
                        try (var ignored = preferences.materialSources().enter()) {
                            submit(
                                    player, recipeId, forcedRecipes, dimension, position,
                                    repeatCount, inferMode, baseItem, targetOutput,
                                    outputDestination, machineSelectionMode, storageEndpoint,
                                    storageReference, materialLocks, planningGraph,
                                    blockedOutputIds, planKind, terminalInputs, preferences, false);
                        }
                        return;
                    }
                    if (!(failure instanceof CancellationException)) {
                        RSIntegrationMod.LOGGER.warn(
                                "[RSI-exec] async {} planning failed recipe={} directReservationAttempted=true failure={}",
                                planKind, recipeId, failure.toString(), failure);
                        String key = failure instanceof CraftingPlanningTimeoutException
                                ? "rsi.plan.failure.complexity_limit"
                                : "rsi.plan.failure.missing_materials";
                        CraftChatNotifier.sendError(player, key);
                    }
                });
        RSIntegrationMod.debug("[RSI-exec] queued async {} planning recipe={} repeat={}",
                planKind, recipeId, repeatCount);
    }

    private static boolean revalidateExecution(ServerPlayer player, PlanningSnapshot snapshot, CraftPlanGraph graph,
            ResourceKey<Level> dimension, BlockPos position, @Nullable StorageReference reference) {
        var state = PlanningStateValidator.executionState(player, snapshot, PlanGraphProjection.from(graph),
                dimension, position, reference);
        if (state == PlanningStateValidator.ExecutionState.CURRENT) return true;
        CraftChatNotifier.sendError(player, state == PlanningStateValidator.ExecutionState.QUOTE_CHANGED
                ? RegisteredMaterialSources.QUOTE_CHANGED : "rsi.plan.failure.planning_cancelled");
        return false;
    }

    private static boolean hasRelevantExtensionStock(
            ServerPlayer player, PlanningSnapshot snapshot, int repeatCount,
            @Nullable List<ScaledIngredientSpec> terminalInputs, Set<ResourceLocation> incompatibleOutputs) {
        if (snapshot.extensionStock().isEmpty()) return false;
        List<ScaledIngredientSpec> roots = terminalInputs;
        if (roots == null) {
            Recipe<?> recipe = CraftRecipeResolver.resolve(player.serverLevel(), snapshot.recipeId());
            if (!(recipe instanceof CraftingRecipe crafting)) return true;
            ItemStack output = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
            roots = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(recipe,
                    CraftIngredientPlanMath.extractPlanIngredientSpecs(crafting), output, repeatCount);
            ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
            if (handler != null) roots = handler.getRecursiveScaledIngredients(recipe, roots);
        }
        return snapshot.mayUseExtensionStock(roots, incompatibleOutputs);
    }

    private static CraftPlanGraph executionGraph(
            PureRecipePlanner.Result result, Map<StackKey, Long> available,
            RecipeNode target, @Nullable List<ScaledIngredientSpec> terminalInputs,
            Recipe<?> recipe, ServerPlayer player, int repeatCount, boolean inferMode,
            @Nullable ItemStack targetOutput, Map<String, ItemStack> materialLocks) {
        if (PurePlanGraphAdapter.targetsOutput(result, target)) {
            return PurePlanGraphAdapter.toOutputGraph(result, available);
        }
        ItemStack output = ModRecipeHandlers.tryGetResultItem(
                recipe, player.serverLevel().registryAccess());
        List<ScaledIngredientSpec> specs = terminalInputs;
        if (specs == null) {
            if (!(recipe instanceof CraftingRecipe crafting)) {
                throw new IllegalArgumentException("Missing physical terminal inputs");
            }
            specs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(recipe,
                    CraftIngredientPlanMath.extractPlanIngredientSpecs(crafting), output, repeatCount);
            ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
            if (handler != null) specs = handler.getRecursiveScaledIngredients(recipe, specs);
        }
        CraftPlanGraph input = PurePlanGraphAdapter.toInputGraph(result, available,
                MaterialLocks.narrowScaledSpecs(recipe.getId(), specs, materialLocks));
        ResolutionStep terminal = terminalInputs == null
                ? CraftTerminalSteps.genericTerminalStep(recipe.getId(), repeatCount)
                : CraftTerminalSteps.backgroundPhysicalTerminalStep(recipe.getId(),
                        CraftPlanningApplicationService.modTypeForCachedExecution(recipe),
                        inferMode, repeatCount);
        return CraftTerminalSteps.composeEquivalentTerminalGraph(input, terminal,
                CraftTerminalSteps.selectTerminalGraphOutput(recipe, output, targetOutput),
                player.serverLevel());
    }

    private static Map<ResourceLocation, ResourceLocation> forcedRecipeOverrides(
            ServerPlayer player, Map<String, String> forcedRecipes) {
        if (forcedRecipes.isEmpty()) return Map.of();
        CraftForcedRecipeOverrides.Resolution resolved =
                CraftForcedRecipeOverrides.resolve(player, forcedRecipes);
        if (!resolved.valid() || resolved.overrides() == null) return Map.of();
        return resolved.overrides();
    }
}
