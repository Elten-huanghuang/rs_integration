package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules.FrozenPlanAssessment;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternLegacyGate;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.CraftingPlanningTimeoutException;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator.StalePlanningResultException;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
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

/** 将无预览缓存的执行请求提交给不可变纯配方规划器。 */
public final class CraftPureExecutionPlanner {
    private CraftPureExecutionPlanner() {}

    /**
     * 没有预览缓存时，先用不可变图规划工作台执行。
     */
    public static boolean queue(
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

        final BindingAwareGraph bindingGraph;
        try {
            var graph = CraftPlanningGraphSupport.captureStockDependencies(player,
                    ImmutableRecipeGraphProjector.capture(player.serverLevel()), recipeId,
                    MaterialSources.listAllAvailable(player, storageEndpoint), false);
            bindingGraph = CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, recipeId, inferMode);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            if (!materialLocks.isEmpty()) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return true;
            }
            RsiCore.debug("[RSI-exec] immutable graph unavailable for {}: {}",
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
    public static boolean queuePhysical(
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

        final BindingAwareGraph bindingGraph;
        try {
            var graph = CraftPlanningGraphSupport.captureStockDependencies(player,
                    ImmutableRecipeGraphProjector.capture(player.serverLevel()), recipeId,
                    MaterialSources.listAllAvailable(player, storageEndpoint), false);
            bindingGraph = CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, recipeId, inferMode);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.complexity_limit");
            return true;
        } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
            if (!materialLocks.isEmpty()) {
                CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                return true;
            }
            RsiCore.debug(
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

    public static void queueFrozenRoot(ServerPlayer player, Recipe<?> recipe, List<IngredientSpec> specs, int executions,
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
    public static boolean queueSlotTarget(
            ServerPlayer player, Recipe<?> recipe, int repeatCount, boolean inferMode,
            List<ScaledIngredientSpec> specs, @Nullable ResourceLocation dimension,
            @Nullable BlockPos position, @Nullable CraftStorageEndpoint endpoint,
            @Nullable StorageReference reference, @Nullable ItemStack targetOutput,
            OutputDestination destination, MachineSelectionMode machineMode, Map<String, String> forced,
            Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        ResourceLocation recipeId = recipe.getId();
        boolean allowDependencies = RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get();
        var stamp = PatternLegacyGate.capture(player, endpoint);
        if (stamp == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return true;
        }
        var locked = MaterialLocks.narrowScaledSpecs(recipeId, specs, locks);
        var physical = MaterialSources.readAllAvailable(player, endpoint, true);
        if (!physical.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return true;
        }
        final BindingAwareGraph binding;
        try {
            binding = RequestRootCapture.captureSlotTarget(player, recipe, locked, repeatCount, inferMode, allowDependencies, locks,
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
                false, preferences).withPatternStamp(stamp).withBindingAnchor(dim, position);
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
                        CraftPlanningGraphSupport.sendPurePlanningFailure(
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
                        RsiCore.LOGGER.warn("冻结根配方的发料图无法重放：{}", recipeId, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                }, failure -> {
                    if (failure instanceof StalePlanningResultException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    } else if (failure instanceof RejectedExecutionException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planner_busy");
                    } else if (!(failure instanceof CancellationException)) {
                        RsiCore.LOGGER.warn("机器槽位规划未完成：{}", recipeId, failure);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.internal_error");
                    }
                });
        return true;
    }

    public static BindingAwareGraph captureTerminalPrefix(
            ServerPlayer player, Recipe<?> recipe, ModType type, List<ScaledIngredientSpec> specs, int operations,
            @Nullable FrozenTerminalPlan terminal, Map<StackKey, Long> available, boolean preview) {
        return RequestRootCapture.terminal(player, recipe, type, specs, operations, terminal, available, preview)
                .completeSynchronously();
    }

    public static void queueTerminalPrefix(ServerPlayer player, Recipe<?> recipe, @Nullable ModType type, @Nullable TerminalMode mode,
            int count, boolean inferMode, List<ScaledIngredientSpec> specs, ItemStack output, @Nullable CraftPreparationPlans.Request preparation,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable CraftStorageEndpoint endpoint, @Nullable StorageReference reference, OutputDestination destination,
            MachineSelectionMode machineMode, Map<String, String> forced,
            @Nullable Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        var stamp = PatternLegacyGate.capture(player, endpoint);
        if (stamp == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
        var id = recipe.getId();
        if (type == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.unsupported_recipe");
            return;
        }
        if (preparation == null && !CraftTerminalSteps.fitsTerminalNodeLimit(recipe, count, 0)) {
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
        final BindingAwareGraph binding;
        final FrozenTerminalPlan machine;
        try {
            machine = CraftTerminalSteps.freezeMachine(player, recipe, dimension, position, count, prefixSpecs, physical.counts());
            binding = CraftPlanningGraphSupport.withLockedDependencies(player, captureTerminalPrefix(player, recipe, type, prefixSpecs, count, machine, physical.counts(), false),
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
        } catch (RequestRootCapture.UnresolvedPredicate failure) {
            RsiCore.LOGGER.warn("终端配方 {}：{}", id, failure.getMessage());
            CraftChatNotifier.sendError(player, "rsi.plan.failure.no_verified_ingredient",
                    id.toString(), failure.slot, failure.materialType);
            return;
        } catch (IllegalArgumentException invalid) {
            RsiCore.LOGGER.warn("无法冻结终端配方 {}：{}", id, invalid.getMessage());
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
        var quote = preparation != null || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() ? StockSnapshot.EMPTY
                : RevalidationStock.captureRevalidationStock(player, endpoint, preferences, id);
        var snapshot = PlanningSnapshotFactory.capture(player.getUUID(), 0L, id, available,
                selected, binding.graph(), PlanningStateValidator.networkFingerprint(reference, available),
                PlanningStateValidator.bindingFingerprint(player, dim, lookup), binding.blockedOutputIds(),
                binding.hasUnfrozenInputs(), preferences).withPatternStamp(stamp).withBindingAnchor(dim, lookup)
                .withExtensionStock(quote, !quote.isEmpty()).withFrozenTerminal(machine);
        CraftPlanningRuntime.planRequests().submit(snapshot, 1, player.getServer()::execute,
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed -> {
                    var result = completed.result();
                    if (player.hasDisconnected() || player.isRemoved()) return;
                    if (preparation != null && result.status() == PureRecipePlanner.Status.UNRESOLVABLE) {
                        CraftPreparationPlans.retryMissing(player, recipe, prefixSpecs, endpoint, machineMode,
                                dimension, position, locks, preparation, snapshot);
                        return;
                    }
                    if (!result.feasible()) {
                        CraftPlanningGraphSupport.sendPurePlanningFailure(player, result, available, binding.blockedOutputIds());
                        return;
                    }
                    try (var sources = preferences.materialSources().enter()) {
                        CraftPlanGraph graph = PurePlanGraphAdapter.toInputGraph(result, snapshot.searchAvailability(), prefixSpecs);
                        if (preparation == null) {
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
                        if (preparation != null) {
                            if (!CraftPreparationPlans.isExecutable(graph)) {
                                CraftChatNotifier.sendError(player, "rsi.generic.preparation.none", id, "-");
                                return;
                            }
                            var products = CraftPreparationPlans.summarizePreparedOutputs(graph);
                            CraftExecutionService.launchPreparation(player, graph, id, endpoint, dimension,
                                    position, machineMode, products == null ? Component.translatable("rsi.plan.unknown_item") : products,
                                    Component.literal("-"), locks, selected, quote, preparation.previewRequestId());
                        } else {
                            CraftExecutionService.launchGraph(player, endpoint, graph, id, null, output,
                                    destination, machineMode, dimension, position, forced, locks, 0L,
                                    chain -> chain.useInitialSourceQuote(quote));
                        }
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RsiCore.LOGGER.warn("终端材料图无法重放：{}", id, mismatch);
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

    public static void queueDynamicTarget(
            ServerPlayer player, Recipe<?> recipe, DynamicTargetRecipeProvider.Target target, String modTypeId,
            int repeatCount, boolean inferMode, List<ScaledIngredientSpec> specs, @Nullable CraftPreparationPlans.Request preparation,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable CraftStorageEndpoint endpoint, @Nullable StorageReference reference, OutputDestination destination,
            MachineSelectionMode machineSelectionMode, Map<String, String> forcedRecipes,
            Map<ResourceLocation, ResourceLocation> overrides, Map<String, ItemStack> locks,
            PlanningPreferences preferences) {
        var stamp = PatternLegacyGate.capture(player, endpoint);
        if (stamp == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
        final BindingAwareGraph binding;
        ResourceLocation recipeId = recipe.getId();
        MaterialSources.invalidateFor(player, endpoint);
        var physical = MaterialSources.readAllAvailable(player, endpoint, false);
        if (!physical.snapshotSuccessful()) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.material_stock_unavailable");
            return;
        }
        try {
            binding = CraftPlanningGraphSupport.withLockedDependencies(player, RequestRootCapture.dynamic(player, recipe, target, modTypeId, specs, physical.counts(), false).completeSynchronously(),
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
                binding.hasUnfrozenInputs(), preferences).withPatternStamp(stamp).withBindingAnchor(dim, lookup);
        var quote = preparation != null || !RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get() ? StockSnapshot.EMPTY
                : RevalidationStock.captureRevalidationStock(player, endpoint, preferences, recipeId);
        var offered = captured.withExtensionStock(quote);
        var snapshot = offered.withExtensionStock(quote,
                offered.mayUseExtensionStock(specs, RecipeIndex.pureIncompatibleOutputIds(player.serverLevel())));
        CraftPlanningRuntime.planRequests().submit(snapshot, 1, player.getServer()::execute,
                RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed -> {
                    PureRecipePlanner.Result result = completed.result();
                    if (preparation != null && result.status() == PureRecipePlanner.Status.UNRESOLVABLE) {
                        CraftPreparationPlans.retryMissing(player, recipe, specs, endpoint, machineSelectionMode,
                                dimension, position, locks, preparation, snapshot);
                        return;
                    }
                    if (!result.feasible()) {
                        CraftPlanningGraphSupport.sendPurePlanningFailure(
                                player, result, available, snapshot.bindingBlockedOutputIds());
                        return;
                    }
                    try (var sources = preferences.materialSources().enter()) {
                        CraftPlanGraph graph = PurePlanGraphAdapter.toInputGraph(result, available, specs);
                        if (preparation == null) {
                            ResolutionStep terminal = CraftTerminalSteps.backgroundPhysicalTerminalStep(
                                    recipeId, CraftPlanningGraphSupport.modTypeForCachedExecution(recipe),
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
                        if (preparation != null) {
                            if (!CraftPreparationPlans.isExecutable(graph)) {
                                CraftChatNotifier.sendError(player, "rsi.generic.preparation.none", recipeId, "-");
                                return;
                            }
                            var products = CraftPreparationPlans.summarizePreparedOutputs(graph);
                            CraftExecutionService.launchPreparation(player, graph, recipeId, endpoint, dimension,
                                    position, machineSelectionMode, products == null
                                            ? Component.translatable("rsi.plan.unknown_item") : products,
                                    Component.literal("-"), locks, overrides, quote, preparation.previewRequestId());
                        } else {
                            CraftExecutionService.launchGraph(player, endpoint, graph, recipeId, null, target.output(),
                                    destination, machineSelectionMode, dimension, position, forcedRecipes,
                                    locks, 0L, chain -> chain.useInitialSourceQuote(snapshot.extensionStock()));
                        }
                    } catch (IllegalArgumentException | ArithmeticException mismatch) {
                        RsiCore.LOGGER.warn("动态目标执行图无法按记录分配材料: {}", recipeId, mismatch);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    }
                }, failure -> {
                    if (failure instanceof StalePlanningResultException) {
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.planning_cancelled");
                    } else if (!(failure instanceof CancellationException)) {
                        RsiCore.LOGGER.warn("动态目标规划未完成: {}", recipeId, failure);
                        CraftChatNotifier.sendError(player, "rsi.plan.failure.internal_error");
                    }
                });
    }

    /**
     * 优先使用带运行时上下文的输入；TACZ 等配方可能含不可投影的自定义槽，
     * 此时回退到已冻结配方节点的标准输入，避免整条机器链退回 typed 解析。
     */
    @Nullable
    public static List<ImmutableRecipeGraph.IngredientRef> physicalRootInputs(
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

    public static ImmutableRecipeGraph withPlanningRoot(ImmutableRecipeGraph baseGraph, RecipeNode root) {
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
        var stamp = PatternLegacyGate.capture(player, storageEndpoint);
        if (stamp == null) {
            CraftChatNotifier.sendError(player, "rsi.plan.failure.native_pattern_unsupported");
            return;
        }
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
                blockedOutputIds, false, preferences).withPatternStamp(stamp).withNetworkStockReadable(physical.snapshotSuccessful())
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
                        RsiCore.LOGGER.warn(
                                "[RSI-exec] {} planner rejected recipe={} status={} feasibility={} missing={} states={} backtracks={} memoHits={} directReservationAttempted=true",
                                planKind, recipeId, result.status(), result.feasibility(),
                                result.missing(), result.expandedStates(), result.backtracks(),
                                result.memoHits());
                        CraftPlanningGraphSupport.sendPurePlanningFailure(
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
                        RsiCore.LOGGER.info(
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
                        RsiCore.LOGGER.warn(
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
                        RsiCore.LOGGER.info(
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
                        RsiCore.LOGGER.warn(
                                "[RSI-exec] async {} planning failed recipe={} directReservationAttempted=true failure={}",
                                planKind, recipeId, failure.toString(), failure);
                        String key = failure instanceof CraftingPlanningTimeoutException
                                ? "rsi.plan.failure.complexity_limit"
                                : "rsi.plan.failure.missing_materials";
                        CraftChatNotifier.sendError(player, key);
                    }
                });
        RsiCore.debug("[RSI-exec] queued async {} planning recipe={} repeat={}",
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
                        CraftPlanningGraphSupport.modTypeForCachedExecution(recipe),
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
