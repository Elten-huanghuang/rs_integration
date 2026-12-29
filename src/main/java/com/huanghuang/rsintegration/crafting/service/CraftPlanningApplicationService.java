package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.batch.VanillaSmithingSupport;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.consumption.RecipeConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.recipe.ops.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources;

import static com.huanghuang.rsintegration.crafting.support.ProductionTargetDisplay.displayProductionTarget;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.availability.RevalidationStock;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.graph.ExecutionEquivalence;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator.StalePlanningResultException;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.ForcedRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.feature.pattern.PatternDependencyBoundaries;
import com.huanghuang.rsintegration.feature.pattern.PatternDemandGroups;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningRouteHint;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PurePlanningCoverage;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.graph.InferenceModeHooks;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.recipe.OutputRequirementHooks;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.crafting.recipe.VirtualExchangeRecipe;
import com.huanghuang.rsintegration.crafting.support.RecipeStageGate;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules.FrozenPlanAssessment;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.recipe.viewer.LongTravailCrownRecipes;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.LogSampler;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.google.gson.JsonElement;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.annotation.Nullable;


/**
 * 规划应用服务的入口。
 *
 * <p>组织预览快照、规划路由与结果组装，并提供确认预览所需的校验。</p>
 */
public final class CraftPlanningApplicationService {
    private static final int IMMEDIATE_BINDING_SCAN_RECIPES = 64;
    private static final LogSampler PREVIEW_FAILURE_LOGS = new LogSampler(2_000);

    private CraftPlanningApplicationService() {}
    public static CraftPlanGraph planMaterials(
            List<IngredientSpec> needed, Map<StackKey, ? extends Number> available,
            Level level, @Nullable ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            List<String> missing, int timeoutMs) {
        var sources = player == null ? RegisteredMaterialSources.StockSnapshot.EMPTY
                : RevalidationStock.captureRevalidationStock(player, endpoint, PlanningPreferences.empty(), null);
        return planMaterials(needed, available, level, player, missing, timeoutMs, sources);
    }

    /** 调用方可保留同一份报价，供执行时按来源和物品变体复验。 */
    public static CraftPlanGraph planMaterials(
            List<IngredientSpec> needed, Map<StackKey, ? extends Number> available,
            Level level, @Nullable ServerPlayer player, List<String> missing, int timeoutMs,
            RegisteredMaterialSources.StockSnapshot sources) {
        var scaled = needed.stream().map(spec -> ScaledIngredientSpec.of(spec, spec.count())).toList();
        return FrozenMaterialPlanning.collectMissing(FrozenMaterialPlanning.plan(scaled, available,
                level, player, timeoutMs, Map.of(), Map.of(), PlanningPreferences.empty(), sources), missing);
    }

    public static PlanGraphView planScaledMaterials(
            List<ScaledIngredientSpec> needed, Map<StackKey, ? extends Number> available,
            Level level, ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
            List<String> missing, Map<ResourceLocation, ResourceLocation> overrides, int timeoutMs,
            Map<String, ItemStack> materialLocks, PlanningPreferences preferences) {
        var plan = FrozenMaterialPlanning.plan(needed, available, level, player, timeoutMs,
                overrides, materialLocks, preferences, player == null ? RegisteredMaterialSources.StockSnapshot.EMPTY
                        : RevalidationStock.captureRevalidationStock(player, endpoint, preferences, null));
        FrozenMaterialPlanning.collectMissing(plan, missing);
        return plan.view();
    }

    public static CraftPlanGraph planImmediateMaterials(List<ItemStack> needed,
            Map<StackKey, Long> available, Level level, List<String> missing) {
        return ImmediateWorkbenchPlanning.planStacks(level, needed, available, missing);
    }

    public record CandidateTrace(ResourceLocation recipeId, ModType modType, boolean skipped, String reason) {}

    public static List<CandidateTrace> traceCandidates(Ingredient ingredient, Level level, ServerPlayer player) {
        return FrozenMaterialPlanning.traceCandidates(ingredient, level, player).stream()
                .map(entry -> new CandidateTrace(entry.recipeId(), entry.modType(), entry.skipped(), entry.reason()))
                .toList();
    }

    public static List<ResolutionStep> traceMaterialSteps(Ingredient ingredient,
            Map<StackKey, ? extends Number> available, ServerPlayer player,
            @Nullable CraftStorageEndpoint endpoint, List<String> missing) {
        return FrozenMaterialPlanning.traceSteps(ingredient, available, player, endpoint, missing);
    }

    public static ImmutableRecipeGraph captureStockDependencies(ServerPlayer player, ImmutableRecipeGraph graph,
            ResourceLocation recipeId, Map<StackKey, Long> available, boolean preview) {
        return CraftPlanningGraphSupport.captureStockDependencies(player, graph, recipeId, available, preview);
    }

    public static BindingAwareGraph scopedBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            boolean inferMode) {
        return CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, targetRecipeId, inferMode);
    }

    public static BindingAwareGraph scopedBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation targetRecipeId,
            boolean inferMode, boolean preview) {
        return CraftPlanningGraphSupport.scopedBindingAwareGraph(player, graph, targetRecipeId, inferMode, preview);
    }

    public static boolean isSnapshotActive(
            ServerPlayer player, PlanningSnapshot snapshot, long previewGeneration) {
        return isRequestIdentityActive(player, snapshot, previewGeneration)
                && isPatternSnapshotActive(player, snapshot);
    }

    private static boolean isRequestIdentityActive(
            ServerPlayer player, PlanningSnapshot snapshot, long previewGeneration) {
        return !player.hasDisconnected() && !player.isRemoved()
                && snapshot.playerId().equals(player.getUUID())
                && snapshot.requestGeneration() == previewGeneration
                && CraftPlanningRuntime.planRequests().isCurrent(
                        player.getUUID(), previewGeneration)
                && CraftPlanningRevision.isCurrent(snapshot.recipeRevision());
    }

    private static boolean isPatternSnapshotActive(ServerPlayer player, PlanningSnapshot snapshot) {
        var stamp = snapshot.patternStamp();
        if (!stamp.enabled()) return !PatternRequest.enabled();
        var endpoint = stamp.reference() == null ? null
                : CraftStorageEndpoints.resolve(stamp.reference(), player).orElse(null);
        return PlanningStateValidator.patternStateCurrent(player, snapshot, endpoint);
    }

    public static void sendPurePlanningFailure(
            ServerPlayer player,
            PureRecipePlanner.Result result,
            Map<StackKey, ? extends Number> availableItems,
            Set<ResourceLocation> blockedOutputIds) {
        CraftPlanningGraphSupport.sendPurePlanningFailure(player, result, availableItems, blockedOutputIds);
    }

    public static ModType modTypeForCachedExecution(Recipe<?> recipe) {
        return CraftPlanningGraphSupport.modTypeForCachedExecution(recipe);
    }

    public static ModType modTypeForCachedExecution(
            @Nullable ModType claimedType, @Nullable ModType type) {
        return CraftPlanningGraphSupport.modTypeForCachedExecution(claimedType, type);
    }

    public static ExecutionPlanLookup findValidatedExecutionPlan(
            ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, int repeatCount,
            @Nullable ItemStack targetOutput, @Nullable ModType modType,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable StorageReference storageReference,
            Map<String, ItemStack> materialLocks,
            long confirmedPreviewRequestId) {
        return findValidatedExecutionPlan(player, recipeId, forcedRecipes, repeatCount, targetOutput,
                modType, dimension, position, storageReference, materialLocks, confirmedPreviewRequestId, false);
    }

    public static ExecutionPlanLookup findValidatedExecutionPlan(
            ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, int repeatCount,
            @Nullable ItemStack targetOutput, @Nullable ModType modType,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position,
            @Nullable StorageReference storageReference, Map<String, ItemStack> materialLocks,
            long confirmedPreviewRequestId, boolean inferMode) {
        boolean alchemy = modType != null && ModIds.ID_EMBERS_ALCHEMY.equals(modType.id());
        PlanCache.Key exactKey = CraftPlanCacheKeys.key(
                player.getUUID(), recipeId, forcedRecipes, repeatCount,
                targetOutput, modType, materialLocks, PlanningPreferences.empty(),
                alchemy && !InferenceModeHooks.usesSeedCalculation(ModIds.ID_EMBERS_ALCHEMY, inferMode));
        PlanCache cache = CraftPlanningRuntime.planCache();
        boolean explicitPreview = confirmedPreviewRequestId > 0L;
        PlanCache.Entry entry = explicitPreview
                ? cache.peekForRequest(exactKey, confirmedPreviewRequestId)
                : cache.peekForExecution(exactKey);
        String mismatch = explicitPreview
                ? executionLeaseMismatch(entry, player, recipeId, forcedRecipes,
                repeatCount, targetOutput, modType)
                : null;
        if (mismatch != null) {
            RsiCore.LOGGER.warn(
                    "[RSI-Generic] Rejected confirmed preview: recipeId={} request={} reason={} "
                            + "repeat={} forced={} terminal={} targetNbt={}",
                    recipeId, confirmedPreviewRequestId, mismatch, repeatCount, forcedRecipes,
                    modType == null ? "generic" : modType.id(),
                    targetOutput == null ? null : targetOutput.getTag());
            return ExecutionPlanLookup.invalid();
        }
        boolean semanticLease = false;
        // 炼金模式会改变材料表，不能使用未核对模式的最近一次预览。
        if (!alchemy && !explicitPreview && entry == null && materialLocks.isEmpty()) {
            PlanCache.Entry latest = cache.peekLatestForExecution(player.getUUID());
            if (latest != null && matchesExecutionLease(
                    latest, player, recipeId, forcedRecipes, repeatCount,
                    targetOutput, modType)) {
                entry = latest;
                semanticLease = true;
            }
        }
        if (entry == null) {
            return new ExecutionPlanLookup(null, null);
        }
        ResourceKey<Level> levelKey = dimension != null
                ? ResourceKey.create(Registries.DIMENSION, dimension)
                : player.serverLevel().dimension();
        BlockPos lookupPos = position != null ? position : player.blockPosition();
        if (!entry.snapshot().preferences().materialSources().equals(MaterialSourceSelection.current())) {
            RsiCore.LOGGER.warn(
                    "[RSI-Generic] Rejected execution: recipeId={} reason=material-sources-changed", recipeId);
            return ExecutionPlanLookup.invalid();
        }
        if (entry.hasPendingPatterns()
                || !CraftPlanDecisionRules.canExecuteCachedPlan(entry.plan(), entry.resolvedGraph())) {
            RsiCore.LOGGER.warn(
                    "[RSI-Generic] Rejected execution: recipeId={} reason=preview-not-executable outcome={}",
                    recipeId, entry.plan().outcome());
            return entry.plan().requiresMaterialReplan()
                    ? new ExecutionPlanLookup(null, "rsi.plan.failure.confirmation_needs_replan")
                    : ExecutionPlanLookup.invalid();
        }
        CraftPlanGraph graph = entry.resolvedGraph();
        CraftPlanGraph refreshed = graph;
        if (graph != null && materialLocks.isEmpty() && !entry.snapshot().recipeGraph().requestLocal()
                && entry.snapshot().preferences().ingredientChoices().isEmpty()) {
            refreshed = ModPlanningHooks.refreshInitialMaterials(graph, modType == null ? null : modType.id(),
                    player, () -> storageReference == null
                            ? CraftEndpointSelection.resolveEndpointForCraft(player, levelKey, lookupPos).orElse(null)
                            : CraftStorageEndpoints.resolve(storageReference, player).orElse(null));
        }
        var state = PlanningStateValidator.executionState(player, entry.snapshot(),
                refreshed != graph ? PlanGraphProjection.from(refreshed) : entry.plan().graph(),
                levelKey, lookupPos, storageReference);
        if (state == PlanningStateValidator.ExecutionState.STOCK_UNAVAILABLE) {
            return new ExecutionPlanLookup(null, "rsi.plan.failure.material_stock_unavailable");
        }
        if (explicitPreview && state == PlanningStateValidator.ExecutionState.QUOTE_CHANGED
                && cache.consumeForRequest(player.getUUID(), confirmedPreviewRequestId, entry)) {
            return new ExecutionPlanLookup(null, RegisteredMaterialSources.QUOTE_CHANGED);
        }
        if (state != PlanningStateValidator.ExecutionState.CURRENT) return ExecutionPlanLookup.invalid();
        boolean consumed = explicitPreview
                ? cache.consumeForRequest(player.getUUID(), confirmedPreviewRequestId, entry)
                : semanticLease
                ? cache.consumeLatestForExecution(player.getUUID(), entry)
                : cache.consumeForExecution(exactKey, entry);
        if (!consumed) return ExecutionPlanLookup.invalid();
        if (refreshed != graph) {
            entry = new PlanCache.Entry(entry.plan(), entry.snapshot(), entry.purePlan(), refreshed,
                    entry.terminalEmbedded(), entry.createdNanos());
        }
        return new ExecutionPlanLookup(entry, null);
    }

    public static boolean matchesExecutionLease(
            PlanCache.Entry entry, ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, int repeatCount,
            @Nullable ItemStack targetOutput, @Nullable ModType modType) {
        return executionLeaseMismatch(entry, player, recipeId, forcedRecipes,
                repeatCount, targetOutput, modType) == null;
    }

    @Nullable
    private static String executionLeaseMismatch(
            PlanCache.Entry entry, ServerPlayer player, ResourceLocation recipeId,
            Map<String, String> forcedRecipes, int repeatCount,
            @Nullable ItemStack targetOutput, @Nullable ModType modType) {
        if (entry == null) return "preview-missing-or-key-mismatch";
        if (entry.plan() == null || entry.snapshot() == null) return "incomplete-preview";
        if (!entry.snapshot().playerId().equals(player.getUUID())) return "player-mismatch";
        if (!entry.snapshot().recipeId().equals(recipeId)) return "snapshot-recipe-mismatch";
        CraftForcedRecipeOverrides.Resolution forcedResolution =
                CraftForcedRecipeOverrides.resolve(player, forcedRecipes);
        if (!forcedResolution.valid()) return "invalid-forced-recipes";
        Map<ResourceLocation, ResourceLocation> forcedOverrides =
                forcedResolution.overrides() == null ? Map.of() : forcedResolution.overrides();
        if (!entry.snapshot().forcedRecipes().equals(forcedOverrides)) {
            return "forced-recipes-mismatch";
        }
        PlanResponse plan = entry.plan();
        if (!recipeId.toString().equals(plan.recipeId())) return "plan-recipe-mismatch";
        if (plan.repeatCount() != repeatCount) return "repeat-mismatch";
        String expectedType = modType == null ? "generic" : modType.id();
        if (plan.executionModTypeId() != null
                && !expectedType.equals(plan.executionModTypeId())) {
            return "terminal-type-mismatch";
        }
        ItemStack plannedOutput = plan.clickedOutput();
        if (plannedOutput == null || plannedOutput.isEmpty()) {
            if (targetOutput == null || targetOutput.isEmpty()) return null;
            plannedOutput = plan.targetResult();
        }
        return CraftConfirmationTarget.matches(plannedOutput, targetOutput)
                ? null : "target-item-or-shared-nbt-mismatch";
    }

    public static Map<IngredientKey, PlanResponse.Availability> directMaterialView(
            DirectMaterialAllocator.Result allocation,
            Map<StackKey, Long> available) {
        return CraftPlanningGraphSupport.directMaterialView(allocation, available);
    }

    public static BindingAwareGraph bindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph, ResourceLocation rootId, boolean preview) {
        return CraftPlanningGraphSupport.bindingAwareGraph(player, graph, rootId, preview);
    }

    public static PreviewBindingCapture bindingCapture(
            ServerPlayer player, ImmutableRecipeGraph graph, boolean requireIdleMachine,
            @Nullable ResourceLocation rootId, boolean preview) {
        return CraftPlanningGraphSupport.bindingCapture(player, graph, requireIdleMachine, rootId, preview);
    }

    public static BindingAwareGraph consumerBindingAwareGraph(
            ServerPlayer player, ImmutableRecipeGraph graph) {
        return CraftPlanningGraphSupport.consumerBindingAwareGraph(player, graph);
    }

    public static BindingAwareGraph filterRecipeGraph(
            ImmutableRecipeGraph graph, Predicate<ImmutableRecipeGraph.RecipeNode> allowed) {
        return CraftPlanningGraphSupport.filterRecipeGraph(graph, allowed);
    }

    public static BindingAwareGraph filterRecipeGraph(
            ImmutableRecipeGraph graph,
            Predicate<ImmutableRecipeGraph.RecipeNode> runtimeAvailable,
            Predicate<ImmutableRecipeGraph.RecipeNode> machineAvailable) {
        return CraftPlanningGraphSupport.filterRecipeGraph(graph, runtimeAvailable, machineAvailable);
    }

    public record ExecutionPlanLookup(@Nullable PlanCache.Entry entry, @Nullable String rejectionKey) {
        public boolean rejected() {
            return rejectionKey != null;
        }

        public static ExecutionPlanLookup invalid() {
            return new ExecutionPlanLookup(null, "rsi.plan.failure.confirmation_invalid");
        }
    }
    private static void recordMissingMaterial(
            List<String> missing,
            ImmutableRecipeGraph.IngredientRef unresolved) {
        if (unresolved.alternatives().isEmpty()) return;
        ImmutableRecipeGraph.MaterialRef material = unresolved.alternatives().get(0);
        missing.add(CraftingText.missingMaterialKey(material.itemId()));
    }

    public static boolean hasSelectedCraftingPlanner(boolean pure, boolean directTerminal,
                                               boolean typed) {
        return pure || directTerminal || typed;
    }

    private record CompletedPurePreview(CraftPlanGraph graph,
                                         ItemStack output, List<RootDemandKey> roots,
                                         Map<Integer, ParallelPlan> parallelPlans, @Nullable PlanGraphView view) {}

    private record PreparedRoot(PlanningSnapshot snapshot, @Nullable DynamicTargetRecipeProvider.Target target) {}

    private record RootDemandKey(Class<?> predicateType, Object predicate, long count,
                                InputConsumption consumption) {}

    private static void scheduleBindingCapture(
            ServerPlayer player, ResourceLocation recipeId, long generation,
            PreviewBindingCapture capture, PlanningSnapshot snapshot,
            BooleanSupplier sameContext, Consumer<PlanningSnapshot> completed,
            CraftPlanResultDispatcher.Sink sink) {
        schedulePreviewWork(player, recipeId, generation, snapshot, sameContext,
                budget -> {
                    long start = System.nanoTime();
                    try {
                        return capture.advance(() -> budget - (System.nanoTime() - start) > 0L);
                    } finally {
                        PerformanceMonitor.recordPlanningLatency(
                                PerformanceMonitor.PlanningLatencyPhase.BINDING_CAPTURE, System.nanoTime() - start);
                    }
                }, () -> {
                    var result = capture.result();
                    completed.accept(snapshot.withRecipeGraph(result.graph(), result.blockedOutputIds(),
                            snapshot.mainThreadOnly(), result.blockedMachines()));
                }, sink);
    }

    private static void schedulePreviewWork(
            ServerPlayer player, ResourceLocation recipeId, long generation, PlanningSnapshot snapshot,
            BooleanSupplier sameContext, LongPredicate advance, Runnable completed,
            CraftPlanResultDispatcher.Sink sink) {
        schedulePreviewWork(player, recipeId, generation, snapshot, sameContext, advance, completed, sink,
                failure -> false);
    }

    private static void schedulePreviewWork(
            ServerPlayer player, ResourceLocation recipeId, long generation, PlanningSnapshot snapshot,
            BooleanSupplier sameContext, LongPredicate advance, Runnable completed,
            CraftPlanResultDispatcher.Sink sink, Predicate<Throwable> handledFailure) {
        var queue = CraftPlanningRuntime.typedPreviewRequests();
        class CaptureTask implements Runnable {
            private boolean ready;

            void enqueue() {
                Runnable busy = () -> sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNER_BUSY));
                var offered = queue.offer(new TypedPreviewAdmissionQueue.Request(
                        player.getUUID(), generation, System.nanoTime(), this, busy, failure -> {
                    if (handledFailure.test(failure)) return;
                    RsiCore.LOGGER.error("[RSI-plan] 预览分片失败：recipe={}", recipeId, failure);
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR));
                }));
                if (offered == TypedPreviewAdmissionQueue.OfferResult.FULL) busy.run();
            }

            @Override
            public void run() {
                if (!isSnapshotActive(player, snapshot, generation) || !sameContext.getAsBoolean()) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                    return;
                }
                try (var ignored = snapshot.preferences().materialSources().enter()) {
                    if (!ready) {
                        long budget = queue.remainingTickNanos();
                        if (budget > 0L) ready = advance.test(budget);
                        enqueue();
                        return;
                    }
                    completed.run();
                }
            }
        }
        new CaptureTask().enqueue();
    }

    private static void scheduleRootCapture(ServerPlayer player, Recipe<?> recipe, RequestRootCapture capture,
            PlanningSnapshot snapshot, BooleanSupplier sameContext, Map<String, ItemStack> materialLocks,
            Consumer<PlanningSnapshot> completed, CraftPlanResultDispatcher.Sink sink) {
        capture.startSliced();
        schedulePreviewWork(player, recipe.getId(), snapshot.requestGeneration(), snapshot, sameContext,
                budget -> {
                    long started = System.nanoTime();
                    try {
                        return capture.advance(() -> System.nanoTime() - started < budget);
                    } finally {
                        PerformanceMonitor.recordPlanningSnapshot(System.nanoTime() - started);
                    }
                }, () -> {
                    var result = capture.lockedResult(materialLocks);
                    completed.accept(snapshot.withRecipeGraph(result.graph(), result.blockedOutputIds(),
                            snapshot.mainThreadOnly() || result.hasUnfrozenInputs(), result.blockedMachines()));
                }, sink, failure -> reportRootCaptureFailure(recipe, sink, failure));
    }

    static boolean reportRootCaptureFailure(Recipe<?> recipe, CraftPlanResultDispatcher.Sink sink,
                                            Throwable failure) {
        if (failure instanceof PatternRequest.StaleCaptureException) {
            sink.error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
            return true;
        }
        if (failure instanceof CancellationException) return true;
        if (failure instanceof DynamicTargetRecipeProvider.FreezeLimit limit) {
            RsiCore.LOGGER.warn("[RSI-plan] 请求依赖冻结超限 recipe={} detail={}", recipe.getId(), limit.getMessage());
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(limit.timedOut()
                    ? IntegrationDiagnosticCode.PLANNING_TIMEOUT : IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
        } else if (failure instanceof RequestRootCapture.UnresolvedPredicate unresolved) {
            RsiCore.LOGGER.warn("配方 {}：{}", recipe.getId(), unresolved.getMessage());
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.unverifiedIngredient(
                    recipe.getId(), unresolved.slot, unresolved.materialType));
        } else if (failure instanceof IllegalArgumentException || failure instanceof ArithmeticException) {
            RsiCore.LOGGER.warn("无法冻结配方 {}：{}", recipe.getId(), failure.getMessage());
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(
                    IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, recipe.getClass().getSimpleName()));
        } else {
            return false;
        }
        return true;
    }

    private static List<RootDemandKey> rootDemandKeys(List<ScaledIngredientSpec> roots) {
        return roots.stream().filter(root -> root != null && !root.isEmpty())
                .map(root -> {
                    Object predicate;
                    try {
                        JsonElement serialized = root.ingredient().toJson();
                        predicate = serialized.deepCopy();
                    } catch (RuntimeException | LinkageError unsupported) {
                        // 无法序列化的原生谓词只认同一实例，不能当作相同的材料集合。
                        predicate = root.ingredient();
                    }
                    return new RootDemandKey(root.ingredient().getClass(), predicate, root.count(), root.consumption());
                })
                .toList();
    }

    public static void tryBuildPlan(ServerPlayer player, ResourceLocation recipeId,
                                      Map<String, String> forcedRecipes,
                                      @Nullable ResourceLocation dim,
                                      @Nullable BlockPos pos,
                                      int repeatCount, @Nullable ItemStack baseItem,
                                      @Nullable ItemStack clickedOutput, long requestId,
                                      long previewGeneration,
                                      @Nullable StorageReference storageReference,
                                      Map<String, ItemStack> materialLocks,
                                      PlanningPreferences preferences, boolean inferMode) {
        tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount, baseItem,
                clickedOutput, requestId, previewGeneration, null, null, false,
                false, CraftPlanResultDispatcher.networkSink(player, requestId, previewGeneration), storageReference,
                materialLocks, null, preferences, inferMode);
    }

    private static void tryBuildPlan(ServerPlayer player, ResourceLocation recipeId,
                                      Map<String, String> forcedRecipes,
                                      @Nullable ResourceLocation dim,
                                      @Nullable BlockPos pos,
                                      int repeatCount,
                                      @Nullable ItemStack baseItem,
                                      @Nullable ItemStack clickedOutput, long requestId,
                                      long previewGeneration,
                                      @Nullable PureRecipePlanner.Result precomputedPlan,
                                      @Nullable PlanningSnapshot precomputedSnapshot,
                                      boolean asyncAttempted,
                                      boolean reuseValidatedSnapshot,
                                      CraftPlanResultDispatcher.Sink sink,
                                      @Nullable StorageReference storageReference,
                                      Map<String, ItemStack> materialLocks,
                                      PlanningPreferences preferences, boolean inferMode) {
        tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount, baseItem,
                clickedOutput, requestId, previewGeneration, precomputedPlan, precomputedSnapshot,
                asyncAttempted, reuseValidatedSnapshot, sink,
                storageReference, materialLocks, null, preferences, inferMode);
    }

    public static void tryBuildPlan(ServerPlayer player, ResourceLocation recipeId,
                             Map<String, String> forcedRecipes,
                             @Nullable ResourceLocation dim,
                             @Nullable BlockPos pos, int repeatCount,
                             @Nullable ItemStack baseItem, @Nullable ItemStack clickedOutput,
                             long requestId, long previewGeneration,
                             @Nullable PureRecipePlanner.Result precomputedPlan,
                             @Nullable PlanningSnapshot precomputedSnapshot,
                             boolean asyncAttempted,
                             boolean reuseValidatedSnapshot, CraftPlanResultDispatcher.Sink sink,
                             @Nullable StorageReference storageReference,
                             Map<String, ItemStack> materialLocks,
                             @Nullable AsyncPurePlanningService.RoutedPlan routedPlan,
                             PlanningPreferences preferences) {
        tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount, baseItem, clickedOutput,
                requestId, previewGeneration, precomputedPlan, precomputedSnapshot,
                asyncAttempted, reuseValidatedSnapshot, sink, storageReference, materialLocks,
                routedPlan, preferences, false);
    }

    public static void tryBuildPlan(ServerPlayer player, ResourceLocation recipeId,
                             Map<String, String> forcedRecipes,
                             @Nullable ResourceLocation dim,
                             @Nullable BlockPos pos, int repeatCount,
                             @Nullable ItemStack baseItem, @Nullable ItemStack clickedOutput,
                             long requestId, long previewGeneration,
                             @Nullable PureRecipePlanner.Result precomputedPlan,
                             @Nullable PlanningSnapshot precomputedSnapshot,
                             boolean asyncAttempted,
                             boolean reuseValidatedSnapshot, CraftPlanResultDispatcher.Sink sink,
                             @Nullable StorageReference storageReference,
                             Map<String, ItemStack> materialLocks,
                             @Nullable AsyncPurePlanningService.RoutedPlan routedPlan,
                             PlanningPreferences preferences, boolean inferMode) {
        PlanningPreferences selected = preferences == null ? PlanningPreferences.empty() : preferences;
        try (MaterialSourceSelection.Scope ignored = selected.materialSources().enter()) {
            tryBuildPlanWithSources(player, recipeId, forcedRecipes, dim, pos, repeatCount, baseItem,
                    clickedOutput, requestId, previewGeneration, precomputedPlan, precomputedSnapshot,
                    asyncAttempted, reuseValidatedSnapshot, sink, storageReference, materialLocks,
                    routedPlan, selected, null, null, inferMode);
        }
    }

    private static void tryBuildPlanWithSources(ServerPlayer player, ResourceLocation recipeId,
                             Map<String, String> forcedRecipes,
                             @Nullable ResourceLocation dim, @Nullable BlockPos pos, int repeatCount,
                             @Nullable ItemStack baseItem, @Nullable ItemStack clickedOutput,
                             long requestId, long previewGeneration,
                             @Nullable PureRecipePlanner.Result precomputedPlan,
                             @Nullable PlanningSnapshot precomputedSnapshot, boolean asyncAttempted,
                             boolean reuseValidatedSnapshot, CraftPlanResultDispatcher.Sink sink,
                             @Nullable StorageReference storageReference,
                             Map<String, ItemStack> materialLocks,
                             @Nullable AsyncPurePlanningService.RoutedPlan routedPlan,
                             PlanningPreferences preferences,
                             @Nullable CompletedPurePreview completedPure, @Nullable PreparedRoot preparedRoot,
                             boolean inferMode) {
        long planStartNanos = System.nanoTime();
        PlanningPreferences safePreferences = preferences == null
                ? PlanningPreferences.empty() : preferences;
        var suppliedSnapshot = preparedRoot == null ? precomputedSnapshot : preparedRoot.snapshot();
        // 取消、旧请求或旧配方版本的回调沿用原先静默丢弃契约，不访问缓存、网络或发送错误。
        if (suppliedSnapshot != null && !isRequestIdentityActive(player, suppliedSnapshot, previewGeneration)) return;
        if (QuestSubmissionTargetIds
                .isQuestSubmission(recipeId)) {
            // 任务目标是 JEI 虚拟条目，已有专门的计划；刷新数量时不能走普通配方解析。
            RsiCore.debug("[RSI-Generic] Skipping synthetic FTB quest plan refresh: {}",
                    recipeId);
            return;
        }
        if (!(sink instanceof CraftPreviewInventoryRefresh)) {
            var refreshing = CraftPreviewInventoryRefresh.forRequest(
                    player, dim, pos, previewGeneration, storageReference, sink, false,
                    (previousPlan, nextSink) -> tryBuildPlan(player, recipeId, forcedRecipes, dim, pos,
                            repeatCount, baseItem, clickedOutput, requestId, previewGeneration,
                            null, null, false, false, nextSink,
                            previousPlan.storageReference() == null ? storageReference : previousPlan.storageReference(),
                            materialLocks, null, safePreferences, inferMode));
            tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount, baseItem,
                    clickedOutput, requestId, previewGeneration, precomputedPlan, precomputedSnapshot,
                    asyncAttempted, reuseValidatedSnapshot, refreshing, storageReference, materialLocks,
                    routedPlan, safePreferences, inferMode);
            return;
        }
        Recipe<?> recipe = CraftRecipeResolver.resolve(player.serverLevel(), recipeId);
        if (recipe == null) {
            sink.error(PlanOutcome.NO_RECIPE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.RECIPE_NOT_FOUND,
                            recipeId.toString()));
            return;
        }
        if (RecipeStageGate.isRecipeLocked(recipe, player)) {
            sink.error(PlanOutcome.NO_RECIPE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.RECIPE_STAGE_MISSING));
            return;
        }
        if (recipe instanceof CraftingRecipe craftingRecipe
                && !CraftingGridOperations.isCraftingRecipeAvailable(craftingRecipe, player)) {
            sink.error(PlanOutcome.NO_RECIPE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.RECIPE_STAGE_MISSING));
            return;
        }
        boolean frozenRoot = CraftTerminalSteps.requiresFrozenRoot(recipe, clickedOutput);
        ModType previewModType = CraftMachineBindingSupport.resolveExecutionModType(player, recipe, dim, pos);
        var freezeDecision = CraftTerminalSteps.freezeDecision(recipe, previewModType, player.serverLevel(), clickedOutput);
        var terminalMode = freezeDecision.mode();
        boolean pureTerminal = freezeDecision.freezable();
        boolean missingBinding = CraftExecutionPolicy.requiresBoundMachine(recipe, previewModType)
                && !CraftExecutionPolicy.isSmithingRecipe(recipe)
                && !CraftMachineBindingSupport.hasBindingForExecutionType(player, recipe, previewModType);
        if (missingBinding && !PatternRequest.enabled()) {
            CraftMachineBindingSupport.logBindingRejection("preview-entry", player, recipe, previewModType, dim, pos);
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.NO_BOUND_MACHINE));
            return;
        }

        boolean faRecipe = CraftExecutionPolicy.isFaApplyModifier(recipe);
        var dynamicProvider = DynamicTargetRecipeProvider.find(recipe);
        if (dynamicProvider != null && DynamicTargetRecipeProvider.needsDisplayedVariant(recipe, clickedOutput, baseItem)) {
            sink.error(PlanOutcome.NO_RECIPE,
                    IntegrationDiagnostic.unfreezableTarget(recipeId, "DISPLAYED_VARIANT_REQUIRED"));
            return;
        }

        if (!RSIntegrationConfig.ENABLE_AUTO_CRAFTING.get()) {
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.AUTO_CRAFT_DISABLED));
            return;
        }
        if (previewModType != null && previewModType.isVirtual()
                && !CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, recipe)) {
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.PREREQUISITE_UNAVAILABLE));
            return;
        }
        if (freezeDecision.rejectsTargetContract()) {
            CraftTerminalSteps.logFreezeRejection(recipe, previewModType, clickedOutput, freezeDecision);
            sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS,
                    IntegrationDiagnostic.unfreezableTarget(recipeId, freezeDecision.reason().name()));
            return;
        }

        final DynamicTargetRecipeProvider.Target dynamicTarget;
        try {
            dynamicTarget = preparedRoot != null ? preparedRoot.target()
                    : dynamicProvider == null ? null : dynamicProvider.freeze(recipe, clickedOutput, player.serverLevel(), baseItem);
        } catch (DynamicTargetRecipeProvider.FreezeLimit limit) {
            RsiCore.LOGGER.warn("[RSI-plan] 目标变体冻结超限 recipe={} detail={}", recipeId, limit.getMessage());
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(limit.timedOut()
                    ? IntegrationDiagnosticCode.PLANNING_TIMEOUT : IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
            return;
        }
        if (dynamicProvider != null && dynamicTarget == null) {
            var invalid = CraftTerminalSteps.FreezeReason.DISPLAYED_VARIANT_INVALID;
            CraftTerminalSteps.logFreezeRejection(recipe, previewModType, clickedOutput,
                    new CraftTerminalSteps.FreezeDecision(false, null, invalid));
            sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS, IntegrationDiagnostic.unfreezableTarget(recipeId, invalid.name()));
            return;
        }

        List<ScaledIngredientSpec> recipeSpecs;
        ItemStack targetOutput;
        ModType recipeModType = previewModType;
        CraftPlanStorageService.Context storageContext = null;

        ItemStack selectedSmithingBase = ItemStack.EMPTY;

        // 配方卡每个槽只显示一个图标，不随批量展开。
        List<Ingredient> displayIngredients;
        List<DemandRole> displayInputRoles;

        if (dynamicTarget != null) {
            ItemStack validated = dynamicTarget.output();
            List<IngredientSpec> specs = dynamicTarget.terminalInputs();
            displayIngredients = specs.stream()
                    .filter(spec -> !spec.isEmpty())
                    .map(IngredientSpec::ingredient)
                    .toList();
            displayInputRoles = CraftIngredientPlanMath.nonEmptyInputRoles(specs);
            recipeSpecs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, specs, validated, repeatCount);
            targetOutput = validated;
            recipeModType = faRecipe ? ModType.byId("smithing") : previewModType;
        } else if (recipe instanceof CraftingRecipe cr) {
            List<Ingredient> raw = cr.getIngredients();
            List<IngredientSpec> extractedSpecs = CraftIngredientPlanMath.extractPlanIngredientSpecs(cr);
            if (extractedSpecs.stream().allMatch(IngredientSpec::isEmpty)) {
                // 特殊配方（CustomRecipe 或未声明静态原料的自定义 CraftingRecipe）不提供
                // getIngredients() 数据，绝不能按空材料放行（否则会变成免材料合成）。
                sink.error(PlanOutcome.NO_RECIPE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.NO_INGREDIENT_DATA,
                                recipeId.toString()));
                return;
            }
            if (cr instanceof ShapedRecipe) {
                // 保留有形配方的空槽，供界面还原网格。
                displayIngredients = raw;
                displayInputRoles = CraftIngredientPlanMath.alignInputRoles(raw, extractedSpecs);
            } else {
                // 有些模组仅为 JEI 实现 CraftingRecipe；激活物或试剂等实际用料由处理器补充。
                displayIngredients = extractedSpecs.stream()
                        .filter(spec -> !spec.isEmpty())
                        .map(IngredientSpec::ingredient)
                        .toList();
                displayInputRoles = CraftIngredientPlanMath.nonEmptyInputRoles(extractedSpecs);
            }
            targetOutput = ModRecipeHandlers.tryGetResultItem(
                    cr, player.serverLevel().registryAccess());
            recipeSpecs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, extractedSpecs, targetOutput, repeatCount);
        } else {
            List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
            specs = RecipeIngredients.applyPlanningIngredientContext(recipe, player, specs, inferMode);
            if (recipeModType != null && ModIds.ID_MD_COPPER_POT.equals(recipeModType.id())) {
                specs = RecipeAliasHooks.adaptIngredientSpecs(
                        specs, recipe, player.serverLevel().registryAccess());
            }
            var categoryProvider = ModPlanningHooks.categoryProviderFor(recipe);
            if (categoryProvider != null) {
                storageContext = CraftPlanStorageService.resolvePlanContext(player, dim, pos, recipeModType, storageReference);
                if (storageContext.failed()) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(storageContext.failure()));
                    return;
                }
                var level = ServerLevelLookup.resolveLevel(player.server, dim, player);
                specs = categoryProvider.captureFromEndpoint(
                        recipe, clickedOutput, storageContext.endpoint(), player, level, pos);
                if (specs == null || specs.isEmpty()) {
                    sink.error(PlanOutcome.NO_RECIPE,
                            IntegrationDiagnostic.error(
                                    IntegrationDiagnosticCode.FOOD_VALUES_UNAVAILABLE));
                    return;
                }
            } else if (specs == null || specs.isEmpty() && !pureTerminal && !frozenRoot) {
                sink.error(PlanOutcome.NO_RECIPE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.NO_INGREDIENTS));
                return;
            }
            List<Ingredient> perRecipe = new ArrayList<>();
            for (IngredientSpec spec : specs) {
                if (spec.isEmpty()) continue;
                perRecipe.add(spec.ingredient());
            }
            displayIngredients = perRecipe;
            displayInputRoles = CraftIngredientPlanMath.nonEmptyInputRoles(specs);
            targetOutput = ModRecipeHandlers.tryGetResultItem(recipe, player.serverLevel().registryAccess());
            targetOutput = CraftMachineBindingSupport.routeRecipeOutput(recipeModType, targetOutput);
            targetOutput = CraftTerminalSteps.selectedOutput(recipe, terminalMode, targetOutput, clickedOutput);
            recipeSpecs = CraftIngredientPlanMath.scaleTerminalIngredientSpecs(
                    recipe, specs, targetOutput, repeatCount);
            ModRecipeHandler previewHandler =
                    ModRecipeHandlers.claimFor(recipe).winner();
            boolean manualGoetyRitual = previewHandler != null
                    && previewHandler.isManualConfirmationRecipe(recipe);
            RsiCore.debug("[RSI-tryBuildPlan] targetOutput: recipeId={} class={} result={}x{} isEmpty={} modType={}",
                    recipeId,
                    recipe.getClass().getSimpleName(),
                    targetOutput.isEmpty() ? "EMPTY"
                            : BuiltInRegistries.ITEM.getKey(targetOutput.getItem()),
                    targetOutput.getCount(), targetOutput.isEmpty(),
                    recipeModType != null ? recipeModType.id() : "null");
            boolean structuredEmptyOutput =
                    previewHandler != null
                            && previewHandler.hasStructuredOutputContract(recipe);
            if (targetOutput.isEmpty() && recipeModType != null
                    && !pureTerminal
                    && !structuredEmptyOutput
                    && !ModIds.ID_EMBERS_ALCHEMY.equals(recipeModType.id())
                    && !ModIds.ID_AETHERWORKS_ANVIL.equals(recipeModType.id())
                    && !ModIds.TOUHOU_LITTLE_MAID.equals(recipeModType.id())
                    && !ModIds.FORBIDDEN_ARCANUS.equals(recipeModType.id())
                    && !ModIds.AETHER.equals(recipeModType.id())
                    && !recipeModType.id().startsWith(ModIds.AETHER + "_")
                    && !ModIds.ID_YHK_KETTLE.equals(recipeModType.id())
                    && !ModIds.ID_YHK_FERMENT.equals(recipeModType.id())
                    && !ModIds.ID_FR_KETTLE.equals(recipeModType.id())
                    && !ModIds.ID_SUMMONING_RITUALS.equals(recipeModType.id())
                    && !manualGoetyRitual) {
                sink.error(PlanOutcome.NO_RECIPE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE,
                                recipe.getClass().getSimpleName()));
                return;
            }
        }

        if (pureTerminal && terminalMode == null) {
            targetOutput = CraftTerminalSteps.selectTerminalGraphOutput(recipe, targetOutput, clickedOutput);
        }
        targetOutput = CraftMachineBindingSupport.routeRecipeOutput(recipeModType, targetOutput);
        recipeSpecs = MaterialLocks.narrowScaledSpecs(recipeId, recipeSpecs, materialLocks);
        if (recipeModType != null) {
            recipeSpecs = ModPlanningHooks.adjustScaledMaterials(
                    recipeModType.id(), player, recipe, dim, pos, recipeSpecs);
        }

        if (pureTerminal) {
            if (!CraftTerminalSteps.fitsTerminalNodeLimit(recipe, repeatCount, 0)) {
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
                return;
            }
            recipeSpecs = ModRecipeHandlers.claimFor(recipe).winner().getScaledTerminalIngredients(recipe, recipeSpecs);
        }

        CraftForcedRecipeOverrides.Resolution forcedResolution =
                CraftForcedRecipeOverrides.resolve(player, forcedRecipes);
        if (!forcedResolution.valid()) {
            CraftChatNotifier.sendError(player,
                    "rsi.generic.error.invalid_forced_recipe",
                    forcedResolution.invalidKey(), forcedResolution.invalidRecipe());
            return;
        }
        Map<ResourceLocation, ResourceLocation> forcedOverrides =
                forcedResolution.overrides();

        if (forcedOverrides != null && !forcedOverrides.isEmpty()) {
            RsiCore.LOGGER.info(
                    "[RSI-plan] explicit recipe choices recipe={} choices={}",
                    recipeId, forcedOverrides);
        }
        final PlanCache.Key cacheKey = CraftPlanCacheKeys.key(player.getUUID(), recipeId,
                forcedRecipes, repeatCount, clickedOutput, recipeModType, materialLocks,
                safePreferences, recipeModType != null
                        && ModIds.ID_EMBERS_ALCHEMY.equals(recipeModType.id())
                        && !InferenceModeHooks.usesSeedCalculation(ModIds.ID_EMBERS_ALCHEMY, inferMode));
        ResourceKey<Level> planDimKey = dim != null
                ? ResourceKey.create(
                        Registries.DIMENSION, dim)
                : player.serverLevel().dimension();
        BlockPos planLookupPos = pos != null ? pos : player.blockPosition();
        if (storageContext == null) {
            storageContext = CraftPlanStorageService.resolvePlanContext(player, dim, pos, recipeModType, storageReference);
        }
        if (storageContext.failed()) {
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                    IntegrationDiagnostic.error(storageContext.failure()));
            return;
        }
        CraftStorageEndpoint planningEndpoint = storageContext.endpoint();
        final StorageReference planStorageReference = storageContext.reference();
        List<StorageNetworkDescriptor> storageNetworks = storageContext.networks();

        if (suppliedSnapshot != null) {
            // 解析配方/网络期间仍可能发生重入失效；必须在缓存捷径前复核请求身份。
            if (!isRequestIdentityActive(player, suppliedSnapshot, previewGeneration)) return;
            if (!PlanningStateValidator.callbackStateCurrent(player, suppliedSnapshot, planningEndpoint)) {
                // 只有仍活动的同版本请求因原生样板/权限变化而失效才发送明确终态。
                if (isRequestIdentityActive(player, suppliedSnapshot, previewGeneration)) {
                    sink.error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                }
                return;
            }
        }
        PlanCache.Entry cached = CraftPlanningRuntime.planCache().get(cacheKey, System.nanoTime());
        // 样板凭据仅能按原预览代次确认，不能经普通缓存复制剥离证书。
        if (cached != null && cached.hasPendingPatterns()) cached = null;
        // 失败的预览只供展示或提供路线提示，重新请求时必须从新库存再求解。
        boolean freshPreview = requiresFreshPreview(previewModType, cached == null ? null : cached.plan());
        if (freshPreview) {
            cached = null;
        }
        boolean cachedRecursive = cached != null && cached.resolvedGraph() != null
                && cached.resolvedGraph().nodes().size() > (cached.terminalEmbedded() ? 1 : 0);
        boolean maxCraftableProbe = sink instanceof CraftPlanResultDispatcher.MaxCraftableProbe
                || sink instanceof CraftPreviewInventoryRefresh refresh && refresh.maxCraftableProbe();
        boolean checkCachedQuotes = cachedRecursive && RegisteredMaterialSources.hasEnabled(safePreferences.materialSources());
        if (!missingBinding && !maxCraftableProbe && !checkCachedQuotes
                && cached != null && cached.snapshot().frozenTerminal() == null
                && cached.snapshot().preferences().equals(safePreferences)
                && cached.plan().success() && cached.plan().graph() != null
                && PlanningStateValidator.revalidateForExecution(player, cached.snapshot(),
                cached.plan(), planDimKey, planLookupPos, planStorageReference)) {
            if (CraftPlanningRuntime.planCache().grantExecutionLease(cacheKey, System.nanoTime())) {
                RsiCore.debug(
                        "[RSI-tryBuildPlan] Relevant-state cache hit: recipeId={}", recipeId);
                sink.success(cached.plan(), cached.snapshot());
                return;
            }
        }

        Map<ResourceLocation, ResourceLocation> effectiveOverrides =
                forcedOverrides == null ? Map.of() : forcedOverrides;
        if (frozenRoot && (targetOutput = CraftTerminalSteps.selectFrozenItemTarget(recipe, targetOutput, clickedOutput)).isEmpty()) {
            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE));
            return;
        }
        boolean slotTarget = frozenRoot || !pureTerminal && CraftExecutionPolicy.hasBoundMachineSlots(recipe);
        Map<StackKey, Long> available;
        PlanningSnapshot planningSnapshot;
        if (suppliedSnapshot != null && (preparedRoot != null || !pureTerminal || precomputedPlan != null)) {
            if (!CraftPlanDecisionRules.matchesAsyncRequest(suppliedSnapshot, player.getUUID(), recipeId,
                    previewGeneration, effectiveOverrides, safePreferences)
                    || !isSnapshotActive(player, suppliedSnapshot, previewGeneration)
                    || !PlanningStateValidator.patternStateCurrent(player, suppliedSnapshot, planningEndpoint)) {
                RsiCore.debug("[RSI-plan] Discarding stale async result before assembly: recipeId={}",
                        recipeId);
                return;
            }
            planningSnapshot = suppliedSnapshot;
            available = suppliedSnapshot.availableItems();
        } else {
            long snapshotStarted = System.nanoTime();
            try {
                var patterns = PatternRequest.enabled()
                        ? PatternRequest.open(player, planningEndpoint == null ? null : planningEndpoint.session())
                        : null;
                var stamp = patterns == null ? PatternStamp.DISABLED : patterns.stamp();
                if (stamp.mode() == PatternStamp.Mode.INDETERMINATE) {
                    sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS, PatternPendingPreview.unverified());
                    return;
                }
                var boundaries = stamp.mode() == PatternStamp.Mode.AUTHORIZED && !patterns.isKnownEmpty()
                        ? new PatternDependencyBoundaries(patterns, effectiveOverrides, safePreferences, materialLocks,
                                LockedRecipeProjection.patternLockedPorts(player, materialLocks))
                        : null;
                // 先判断已由服务端验证的根产物；明确的新制作数量不由成品现货抵扣。
                if (boundaries != null && !safePreferences.excludes(recipeId)
                        && !safePreferences.isNoRecipe(targetOutput)) {
                    var boundary = boundaries.rootBoundary(targetOutput);
                    if (boundary != null) {
                        if (targetOutput.getItem() instanceof FluidTokenItem) {
                            // 不用标记物品数量冒充真实流体根需求（mB），只报告尚未支持。
                            sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS, PatternPendingPreview.unverified());
                            return;
                        }
                        if (!PatternRequest.isCurrent(player, planningEndpoint.session(), stamp)) {
                            sink.error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                            return;
                        }
                        var snapshot = PlanningSnapshotFactory.capture(player.getUUID(), previewGeneration, recipeId,
                                Map.of(), effectiveOverrides, new ImmutableRecipeGraph(Map.of()),
                                PlanningStateValidator.networkFingerprint(planStorageReference, Map.of()),
                                PlanningStateValidator.bindingFingerprint(player, planDimKey, pos),
                                Set.of(), false, safePreferences).withPatternStamp(stamp).withBindingAnchor(planDimKey, pos).withNetworkStockReadable(false);
                        var patternRoot = PatternPendingPreview.rootPlan(targetOutput, repeatCount, boundary);
                        var grouping = PatternDemandGroups.collect(stamp, patternRoot);
                        submitPatternPreview(player, cacheKey, snapshot,
                                PatternPendingPreview.root(recipeId, targetOutput, repeatCount, dim, pos,
                                        baseItem, clickedOutput, planStorageReference, boundary),
                                grouping, patternRoot,
                                PatternPreviewGraph.root(player, snapshot, grouping, patternRoot, maxCraftableProbe),
                                maxCraftableProbe, sink);
                        return;
                    }
                }
                if (missingBinding) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.NO_BOUND_MACHINE));
                    return;
                }
                var physical = MaterialSources.readAllAvailable(player, planningEndpoint, freshPreview);
                available = physical.counts();
                boolean backgroundProjectable = frozenRoot || pureTerminal || dynamicTarget != null || RecipeIndex.isBackgroundProjectable(recipe);
                boolean projectable = recipe instanceof CraftingRecipe || backgroundProjectable;
                var level = player.serverLevel();
                if ((pureTerminal || dynamicTarget != null || slotTarget) && !physical.snapshotSuccessful()) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.NETWORK_UNAVAILABLE));
                    return;
                }
                if ((pureTerminal || dynamicTarget != null) && recipeModType == null) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                            IntegrationDiagnostic.error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE,
                                    recipe.getClass().getSimpleName()));
                    return;
                }
                var machine = pureTerminal ? CraftTerminalSteps.freezeMachine(player, recipe, dim, pos, repeatCount, recipeSpecs, available) : null;
                String network = PlanningStateValidator.networkFingerprint(planStorageReference, available);
                String binding = PlanningStateValidator.bindingFingerprint(player, planDimKey, pos);
                var rootCapture = pureTerminal ? RequestRootCapture.terminal(player, recipe, recipeModType,
                        CraftTerminalSteps.prefixInputs(recipeSpecs, repeatCount, available), repeatCount, machine, available, true)
                        : slotTarget ? RequestRootCapture.slot(
                                player, recipe, recipeSpecs, repeatCount, inferMode,
                                !maxCraftableProbe && dynamicTarget == null && effectiveOverrides.isEmpty()
                                        && materialLocks.isEmpty() && safePreferences.equals(PlanningPreferences.empty())
                                        ? RequestRootCapture.SlotDependencies.IF_NEEDED
                                        : RequestRootCapture.SlotDependencies.ALL,
                                targetOutput, available, true)
                        : dynamicTarget != null ? RequestRootCapture.dynamic(
                                player, recipe, dynamicTarget, recipeModType.id(), recipeSpecs, available, true) : null;
                if (rootCapture != null && boundaries != null) rootCapture.withPatternBoundaryResolver(boundaries);
                if (rootCapture != null && previewGeneration > 0L) {
                    var pending = PlanningSnapshotFactory.capture(player.getUUID(), previewGeneration, recipeId,
                            available, effectiveOverrides, new ImmutableRecipeGraph(Map.of()), network, binding, Set.of(),
                            !projectable, safePreferences).withPatternStamp(stamp).withBindingAnchor(planDimKey, pos)
                            .withNetworkStockReadable(physical.snapshotSuccessful()).withFrozenTerminal(machine);
                    scheduleRootCapture(player, recipe, rootCapture, pending,
                            () -> player.serverLevel() == level && binding.equals(
                                    PlanningStateValidator.bindingFingerprint(player, planDimKey, pos)),
                            materialLocks,
                            current -> tryBuildPlanWithSources(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                                    baseItem, clickedOutput, requestId, previewGeneration, null, null,
                                    false, reuseValidatedSnapshot, sink, planStorageReference, materialLocks,
                                    null, safePreferences, null, new PreparedRoot(current, dynamicTarget), inferMode),
                            sink);
                    return;
                }
                if (rootCapture != null) rootCapture.completeSynchronously();
                var rootBinding = rootCapture == null ? null : rootCapture.lockedResult(materialLocks);
                ImmutableRecipeGraph graph = rootBinding != null ? rootBinding.graph() : projectable
                        ? ImmutableRecipeGraphProjector.capture(level) : new ImmutableRecipeGraph(Map.of());
                if (projectable && RecipeAliasHooks.hasCompatibleAlias(recipe)) {
                    graph = CraftPlanningGraphSupport.selectMachineRoot(graph, recipeId, recipeModType.id());
                }
                if (projectable && rootBinding == null) {
                    graph = boundaries == null ? captureStockDependencies(player, graph, recipeId, available, true)
                            : CraftPlanningGraphSupport.captureStockDependencies(
                                    player, graph, recipeId, available, true, boundaries);
                }
                ImmutableRecipeGraph scoped = projectable && rootBinding == null
                        ? ImmutableRecipeGraphProjector.restrictToDependencies(graph, recipeId) : graph;
                boolean contextual = rootBinding == null && scoped.recipesById().values().stream()
                        .anyMatch(CraftPlanningGraphSupport::hasContextualInputs);
                if (materialLocks.isEmpty() && rootBinding == null && previewGeneration > 0L && !contextual
                        && scoped.recipesById().size() > IMMEDIATE_BINDING_SCAN_RECIPES) {
                    var captured = PlanningSnapshotFactory.capture(player.getUUID(), previewGeneration, recipeId,
                            available, effectiveOverrides, scoped, network, binding, Set.of(), false,
                            safePreferences).withPatternStamp(stamp).withBindingAnchor(planDimKey, pos)
                            .withNetworkStockReadable(physical.snapshotSuccessful());
                    scheduleBindingCapture(player, recipeId, previewGeneration,
                            bindingCapture(player, scoped, false, recipeId, true), captured,
                            () -> player.serverLevel() == level && binding.equals(
                                    PlanningStateValidator.bindingFingerprint(player, planDimKey, pos)),
                            current -> tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                                    baseItem, clickedOutput, requestId, previewGeneration, null, current,
                                    false, reuseValidatedSnapshot, sink, planStorageReference, materialLocks,
                                    null, safePreferences, inferMode), sink);
                    return;
                }
                BindingAwareGraph bindingGraph = rootBinding != null ? rootBinding : contextual
                        ? CraftPlanningGraphSupport.scopedBindingAwareGraph(
                                player, graph, recipeId, inferMode, true, false, boundaries)
                        : bindingAwareGraph(player, scoped, recipeId, true);
                planningSnapshot = PlanningSnapshotFactory.capture(
                        player.getUUID(), previewGeneration, recipeId, available,
                        effectiveOverrides,
                        rootBinding != null ? bindingGraph.graph()
                                : LockedRecipeProjection.freeze(player, bindingGraph.graph(), recipeId, false, materialLocks),
                        network, binding,
                        bindingGraph.blockedOutputIds(),
                        bindingGraph.hasUnfrozenInputs()
                                || !(recipe instanceof CraftingRecipe) && !backgroundProjectable,
                        safePreferences).withPatternStamp(stamp).withBlockedMachines(bindingGraph.blockedMachines())
                        .withBindingAnchor(planDimKey, pos)
                        .withNetworkStockReadable(physical.snapshotSuccessful()).withFrozenTerminal(machine);
            } catch (PatternRequest.StaleCaptureException stale) {
                reportRootCaptureFailure(recipe, sink, stale);
                return;
            } catch (ImmutableRecipeGraphProjector.RecipeGraphUnavailableException unavailable) {
                if (!pureTerminal && dynamicTarget == null && !slotTarget && materialLocks.isEmpty()) throw unavailable;
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNER_BUSY));
                return;
            } catch (FrozenTerminalPlan.CaptureFailure failure) {
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(CraftTerminalSteps.diagnostic(failure)));
                return;
            } catch (DynamicTargetRecipeProvider.FreezeLimit | IllegalArgumentException | ArithmeticException failure) {
                reportRootCaptureFailure(recipe, sink, failure);
                return;
            } finally {
                long elapsed = System.nanoTime() - snapshotStarted;
                PerformanceMonitor.recordPlanningSnapshot(elapsed);
                if (elapsed >= 1_000_000_000L) {
                    RsiCore.LOGGER.info(
                            "[RSI-plan] Slow snapshot request={} recipe={} wallMs={}",
                            previewGeneration, recipeId, elapsed / 1_000_000L);
                }
            }
        }

        // 根配方的明确禁止选择优先于普通子树的待委托叶；禁止为无需制作的根计算或认证原生子单。
        ItemStack rootTarget = targetOutput;
        if (safePreferences.excludes(recipeId)) {
            PlanResponse excluded = CraftPlanPreferenceResponses.excluded(
                    recipeId, rootTarget, repeatCount, available);
            sink.success(excluded, planningSnapshot);
            return;
        }
        if (safePreferences.isNoRecipe(rootTarget)) {
            PlanResponse noRecipe = CraftPlanPreferenceResponses.noRecipe(
                    recipeId, rootTarget, repeatCount, available);
            sink.success(noRecipe, planningSnapshot);
            return;
        }

        if (precomputedPlan != null && precomputedPlan.hasPendingPatterns()) {
            var grouping = PatternDemandGroups.collect(planningSnapshot.patternStamp(), precomputedPlan);
            CraftPlanGraph candidate = dynamicTarget == null && !slotTarget && !frozenRoot
                    && (recipeModType == null || recipeModType == ModType.GENERIC)
                    && materialLocks.isEmpty() && !missingBinding
                    ? PatternPreviewGraph.terminal(player, planningSnapshot, grouping, precomputedPlan,
                            recipe, recipeSpecs, targetOutput, repeatCount, maxCraftableProbe)
                    : null;
            submitPatternPreview(player, cacheKey, planningSnapshot,
                    PatternPendingPreview.result(recipeId, targetOutput, repeatCount, dim, pos,
                            baseItem, clickedOutput, planStorageReference, grouping),
                    grouping, precomputedPlan, candidate, maxCraftableProbe, sink);
            return;
        }

        ItemStack smithingOutput = targetOutput;
        if (materialLocks.isEmpty() && recipe instanceof SmithingTransformRecipe smithingRecipe) {
            selectedSmithingBase = VanillaSmithingSupport.selectAvailableBase(
                    smithingRecipe, available, repeatCount);
            if (!selectedSmithingBase.isEmpty()) {
                recipeSpecs = VanillaSmithingSupport.requireExactScaledBase(
                        smithingRecipe, recipeSpecs, selectedSmithingBase);
                displayIngredients = recipeSpecs.stream()
                        .filter(spec -> !spec.isEmpty())
                        .map(ScaledIngredientSpec::ingredient)
                        .toList();
                displayInputRoles =
                        CraftIngredientPlanMath.nonEmptyScaledInputRoles(recipeSpecs);
                ItemStack assembled = VanillaSmithingSupport.assembleWithBase(
                        smithingRecipe, selectedSmithingBase,
                        player.serverLevel().registryAccess());
                if (!assembled.isEmpty()) smithingOutput = assembled;
            }
        }

        final ItemStack planTargetOutput = smithingOutput;

        // 贸易站按整批直接分配成本并生成执行图，避免逐次兑换或进入递归搜索。
        if (!planningSnapshot.recipeGraph().hasPatternBoundaries()
                && recipe instanceof VirtualExchangeRecipe market && market.isDirectMarketTrade()
                && effectiveOverrides.isEmpty()
                && CraftMarketPlanService.tryBuildDirectPlan(
                        player, recipe, recipeId, repeatCount, planTargetOutput,
                        clickedOutput, recipeSpecs, dim, pos, available, planningSnapshot,
                        cacheKey, planStorageReference, storageNetworks, planStartNanos, sink)) {
            return;
        }

        boolean hasFixedTerminalInputs = recipeSpecs.stream()
                .anyMatch(spec -> spec != null && !spec.isEmpty());
        boolean altarInputsPrepared = recipeModType != null
                && ModIds.ID_SUMMONING_RITUALS.equals(recipeModType.id())
                && recipeSpecs.isEmpty();
        boolean requiresExecutionBinding = CraftExecutionPolicy.requiresBoundMachine(recipe, recipeModType);
        boolean executionMachineAvailable = !requiresExecutionBinding
                || CraftMachineBindingSupport.hasBindingForExecutionType(player, recipe, recipeModType);
        ModRecipeHandler directShortcutHandler = ModRecipeHandlers.claimFor(recipe).winner();
        boolean cuttingBoard = (directShortcutHandler != null && directShortcutHandler.blocksDirectTerminalShortcut(recipe))
                || (recipeModType != null && ModIds.ID_FD_CUTTING_BOARD.equals(recipeModType.id()));
        DirectMaterialAllocator.Result directPreviewAllocation =
                (!pureTerminal || freezeDecision.reason() == CraftTerminalSteps.FreezeReason.UNINDEXED && terminalMode == null)
                        && dynamicTarget == null && !slotTarget && !cuttingBoard && executionMachineAvailable && effectiveOverrides.isEmpty()
                && (hasFixedTerminalInputs || altarInputsPrepared)
                        ? (requiresExecutionBinding
                                ? DirectMaterialAllocator.allocateScaledSingleVariant(
                                        recipeSpecs, available)
                                : DirectMaterialAllocator.allocateScaled(recipeSpecs, available))
                : new DirectMaterialAllocator.Result(false, List.of(), -1, 0);
        var indexedTarget = planningSnapshot.recipeGraph().recipesById().get(recipeId);
        boolean targetHasInputTransitions = indexedTarget != null && indexedTarget.hasInputTransitions();
        boolean directTerminalPlan = !planningSnapshot.recipeGraph().hasPatternBoundaries()
                && !frozenRoot && !targetHasInputTransitions && CraftIngredientPlanMath.useDirectTerminalPlan(
                directPreviewAllocation, recipeSpecs, planTargetOutput);
        if (directTerminalPlan) {
            RsiCore.LOGGER.info(
                    "[RSI-plan] direct terminal preview recipe={} specs={} fragments={} recursivePlannerBypassed=true",
                    recipeId, recipeSpecs.size(), directPreviewAllocation.allocations().size());
        }

        PerformanceMonitor.recordPlanningLatency(PerformanceMonitor.PlanningLatencyPhase.PREPARATION,
                System.nanoTime() - planStartNanos);
        PureDemandTreeInspector.Result demandTree;
        Set<ResourceLocation> reusableCatalystOutputIds =
                RSIntegrationConfig.ENABLE_CATALYST_RECIPE_PREFERENCE.get()
                        ? RecipeIndex.reusableCatalystOutputIds(player.serverLevel()) : Set.of();
        Set<ResourceLocation> reusableCatalystRecipeIds =
                RecipeIndex.reusableCatalystRecipeIds(player.serverLevel());
        Set<ResourceLocation> pureIncompatibleOutputIds = directTerminalPlan ? Set.of()
                : RecipeIndex.pureIncompatibleOutputIds(player.serverLevel());
        boolean typedStorageAllowed = planningEndpoint != null || (recipe instanceof CraftingRecipe
                && (recipeModType == null || recipeModType == ModType.GENERIC));
        ModRecipeHandler recursiveHandler = ModRecipeHandlers.claimFor(recipe).winner();
        List<ScaledIngredientSpec> recursiveRecipeSpecs = pureTerminal
                ? CraftTerminalSteps.prefixInputs(recipeSpecs, repeatCount, available)
                : frozenRoot || directTerminalPlan && !maxCraftableProbe
                || recursiveHandler == null
                ? recipeSpecs
                : recursiveHandler.getRecursiveScaledIngredients(recipe, recipeSpecs);
        if ((!directTerminalPlan || maxCraftableProbe)
                && (typedStorageAllowed || pureTerminal || dynamicTarget != null || slotTarget)
                && planningSnapshot.capturedExtensionStock() == null) {
            if (previewGeneration > 0L && !isSnapshotActive(player, planningSnapshot, previewGeneration)) return;
            planningSnapshot = capturePreviewExtensionStock(player, planningEndpoint, planningSnapshot);
            if (planningSnapshot.mayUseExtensionStock(recursiveRecipeSpecs, pureIncompatibleOutputIds)) {
                planningSnapshot = planningSnapshot.withExtensionStock(planningSnapshot.extensionStock(), true);
            }
        }
        // 准入队列和完成回调复用这份快照及其路线，避免重新报价或再跑一次实物搜索。
        boolean extensionPlanning = !directTerminalPlan && planningSnapshot.extensionPlanning();
        boolean matchesRoutedSnapshot = routedPlan != null && routedPlan.snapshot().equals(planningSnapshot);
        boolean newQuotesChangeRoute = checkCachedQuotes && extensionPlanning
                && planningSnapshot.withExtensionStock(planningSnapshot.extensionStock()
                        .improvedOffersComparedTo(cached.snapshot().extensionStock()))
                        .mayUseExtensionStock(recursiveRecipeSpecs, pureIncompatibleOutputIds);
        if (cached != null && !newQuotesChangeRoute && !(directTerminalPlan && cachedRecursive)
                && (PlanningStateValidator.sameState(
                cached.snapshot(), planningSnapshot)
                || cached.plan().graph() != null && PlanningStateValidator.sameRelevantState(
                cached.snapshot(), planningSnapshot, cached.plan()))) {
            RsiCore.debug("[RSI-tryBuildPlan] Validated cache hit: recipeId={}", recipeId);
            CraftPlanningRuntime.planCache().put(cacheKey, cached.plan(), planningSnapshot, cached.purePlan(),
                    cached.resolvedGraph(), cached.terminalEmbedded(), System.nanoTime());
            sink.success(cached.plan(), planningSnapshot);
            return;
        }
        if (cached != null) {
            RsiCore.debug(
                    "[RSI-tryBuildPlan] Rejected preview cache because the planning snapshot changed: recipeId={}",
                    recipeId);
        }

        int demandMaxNodes = RSIntegrationConfig.CRAFTING_PURE_DEMAND_MAX_NODES.get();
        boolean pureSlotTarget = frozenRoot || slotTarget && !planningSnapshot.mainThreadOnly();
        if ((pureTerminal || dynamicTarget != null || pureSlotTarget) && !directTerminalPlan && precomputedPlan == null) {
            if (planningSnapshot.mainThreadOnly()
                    || !planningSnapshot.recipeGraph().recipesById().containsKey(recipeId)) {
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(
                        IntegrationDiagnosticCode.UNSUPPORTED_RECIPE, recipe.getClass().getSimpleName()));
                return;
            }
            CraftPlanningRuntime.planRequests().submit(planningSnapshot, pureSlotTarget ? repeatCount : 1,
                    player.getServer()::execute,
                    RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed ->
                            tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                                    baseItem, clickedOutput, requestId, previewGeneration,
                                    completed.result(), completed.snapshot(), true, reuseValidatedSnapshot,
                                    sink, planStorageReference, materialLocks, null, safePreferences, inferMode),
                    failure -> {
                        if (failure instanceof CancellationException
                                || failure instanceof StalePlanningResultException) return;
                        sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(
                                failure instanceof RejectedExecutionException
                                        ? IntegrationDiagnosticCode.PLANNER_BUSY
                                        : IntegrationDiagnosticCode.INTERNAL_ERROR));
                    });
            return;
        }
        if (!pureTerminal && dynamicTarget == null && !slotTarget && !asyncAttempted && !directTerminalPlan && CraftPlanDecisionRules.unfrozenRequest(
                planningSnapshot.mainThreadOnly(),
                effectiveOverrides.isEmpty() || ForcedRecipeGraphProjector.apply(
                        planningSnapshot.recipeGraph(), effectiveOverrides) != null,
                planningSnapshot.recipeGraph().recipesById().containsKey(recipeId))
                == null) {
            var routing = AsyncPurePlanningService.RouteInputs.fromItems(
                    planningSnapshot.availableItems(), demandMaxNodes,
                    reusableCatalystOutputIds, reusableCatalystRecipeIds, pureIncompatibleOutputIds);
            PlanCache.Entry previous = materialLocks.isEmpty()
                    ? CraftPlanningRuntime.planCache().findForReplan(cacheKey) : null;
            if (previous != null && previous.snapshot().patternStamp().equals(planningSnapshot.patternStamp())
                    && !planningSnapshot.recipeGraph().hasPatternBoundaries()
                    && !requiresContextualPreview(previewModType, previous.plan())) {
                routing = routing.withPreviousRoute(PlanningRouteHint.from(previous));
            }
            CraftPlanningRuntime.planRequests().submitRouted(planningSnapshot, routing, repeatCount, player.getServer()::execute,
                    RSIntegrationConfig.CRAFTING_MAX_STEPS.get(), completed ->
                            tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                                    baseItem, clickedOutput, requestId, previewGeneration,
                                    completed.plan(), completed.snapshot(), true,
                                    reuseValidatedSnapshot, sink, planStorageReference, materialLocks,
                                    completed, safePreferences, inferMode),
                    failure -> {
                        if (failure instanceof RejectedExecutionException) {
                            sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                                    IntegrationDiagnostic.error(
                                            IntegrationDiagnosticCode.PLANNER_BUSY));
                            return;
                        }
                        if (failure instanceof CancellationException
                                || failure instanceof StalePlanningResultException) {
                            return;
                        }
                        RsiCore.LOGGER.warn(
                                "[RSI-plan] Background preview planning failed recipe={}",
                                recipeId, failure);
                        sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                                IntegrationDiagnostic.error(
                                        IntegrationDiagnosticCode.INTERNAL_ERROR));
                    });
            return;
        }
        if (directTerminalPlan || pureTerminal || dynamicTarget != null || pureSlotTarget) {
            demandTree = new PureDemandTreeInspector.Result(
                    PureDemandTreeInspector.Status.COMPLETE, 0, null, false);
        } else if (planningSnapshot.mainThreadOnly()) {
            // 无法冻结的上下文不能交给后台。
            demandTree = new PureDemandTreeInspector.Result(
                    PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED, 0,
                    null, false);
        } else if (matchesRoutedSnapshot
                && routedPlan.routing().matchesPolicy(demandMaxNodes, reusableCatalystOutputIds,
                        reusableCatalystRecipeIds, pureIncompatibleOutputIds)) {
            demandTree = routedPlan.inspection();
        } else {
            if (routedPlan != null) {
                tryBuildPlan(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                        baseItem, clickedOutput, requestId, previewGeneration,
                        null, null, false, false, sink, planStorageReference, materialLocks,
                        safePreferences, inferMode);
                return;
            }
            long demandTreeStarted = System.nanoTime();
            try {
                demandTree = PureDemandTreeInspector.inspect(
                        planningSnapshot.recipeGraph(), routingAvailability(planningSnapshot.availableItems()),
                        recipeId, repeatCount, demandMaxNodes,
                        reusableCatalystOutputIds, reusableCatalystRecipeIds,
                        pureIncompatibleOutputIds);
            } finally {
                PerformanceMonitor.recordDemandTreeInspection(System.nanoTime() - demandTreeStarted);
            }
        }
        if (planningSnapshot.recipeGraph().hasPatternBoundaries() && precomputedPlan == null) {
            sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS, PatternPendingPreview.unverified());
            return;
        }
        boolean projectedOverrides = effectiveOverrides.isEmpty()
                || matchesRoutedSnapshot && routedPlan.forcedRecipesProjected();
        FrozenPlanAssessment assessment = directTerminalPlan
                ? FrozenPlanAssessment.FEASIBLE
                : pureTerminal || dynamicTarget != null || pureSlotTarget
                ? CraftPlanDecisionRules.assessSearchResult(precomputedPlan, planningSnapshot.bindingBlockedOutputIds())
                : CraftPlanDecisionRules.assessFrozenPlan(planningSnapshot, projectedOverrides, demandTree,
                        precomputedPlan);
        if (recipe instanceof CraftingRecipe crafting && CraftTerminalSteps.hasUnfrozenTransform(crafting, indexedTarget)) {
            CraftTerminalSteps.logFreezeRejection(recipe, recipeModType, clickedOutput, freezeDecision);
            sink.error(PlanOutcome.UNSUPPORTED_SEMANTICS,
                    IntegrationDiagnostic.unfreezableTarget(recipeId, CraftTerminalSteps.FreezeReason.UNFROZEN_SCRIPT.name()));
            return;
        }
        boolean timedOutMissingRoute = !pureTerminal && dynamicTarget == null && !pureSlotTarget && !extensionPlanning
                && materialLocks.isEmpty() && assessment == FrozenPlanAssessment.BUDGET_EXHAUSTED
                && precomputedPlan.status() != PureRecipePlanner.Status.SEARCH_LIMIT
                && CraftPlanDecisionRules.canOpenBoundedMissingPlan(precomputedPlan, demandTree);
        if (assessment == FrozenPlanAssessment.BUDGET_EXHAUSTED
                && !timedOutMissingRoute) {
            RsiCore.LOGGER.warn(
                    "[RSI-plan] bounded planner result recipe={} status={} feasibility={} missing={} states={} backtracks={} memoHits={} directReservation=false",
                    recipeId, precomputedPlan.status(), precomputedPlan.feasibility(),
                    CraftPlanDecisionRules.summarizePureDemands(precomputedPlan.missing()),
                    precomputedPlan.expandedStates(),
                    precomputedPlan.backtracks(), precomputedPlan.memoHits());
            // 未证明可行性时，诊断轨迹不能当作缺料清单。
            PlanGraphView draft = null;
            if (extensionPlanning && !pureTerminal && dynamicTarget == null && !pureSlotTarget
                    && materialLocks.isEmpty()) {
                draft = PlanGraphProjection.fromPureDraft(precomputedPlan, planningSnapshot.recipeGraph());
            }
            if (draft == null && matchesRoutedSnapshot && materialLocks.isEmpty()
                    && routedPlan.boundedPreview() != null) {
                draft = PlanGraphProjection.fromBoundedSearch(routedPlan.boundedPreview());
            }
            sink.incomplete(PlanResponse.incomplete(recipeId, planTargetOutput, repeatCount, dim, pos,
                    baseItem, clickedOutput, planStorageReference,
                    draft == null ? PlanGraphProjection.pendingRoots(recipeSpecs) : draft, available,
                    CraftFailureMessages.purePreviewDiagnostic(precomputedPlan)));
            return;
        }
        if (!assessment.previewable() && !timedOutMissingRoute) {
            var code = CraftFailureMessages.frozenPlanDiagnostic(assessment, demandTree, precomputedPlan);
            var diagnostic = IntegrationDiagnostic.error(code);
            if (code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE) {
                CraftPlanResultDispatcher.logUnsupported(recipeId, assessment, demandTree, routedPlan, precomputedPlan);
                CraftTerminalSteps.logFreezeRejection(recipe, recipeModType, clickedOutput, freezeDecision);
                diagnostic = IntegrationDiagnostic.unfreezableTarget(recipeId, freezeDecision.reason().name());
            }
            if (code == IntegrationDiagnosticCode.UNSUPPORTED_RECIPE
                    || code == IntegrationDiagnosticCode.PLANNING_TIMEOUT || code == IntegrationDiagnosticCode.COMPLEXITY_LIMIT) {
                sink.incomplete(PlanResponse.incomplete(recipeId, planTargetOutput, repeatCount, dim, pos,
                        baseItem, clickedOutput, planStorageReference, PlanGraphProjection.pendingRoots(recipeSpecs),
                        available, diagnostic));
            } else {
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, diagnostic);
            }
            return;
        }

        List<String> missing = new ArrayList<>();

        DirectMaterialAllocator.Result directRecursiveAllocation = !planningSnapshot.recipeGraph().hasPatternBoundaries()
                && !pureTerminal && dynamicTarget == null && !slotTarget && !cuttingBoard && effectiveOverrides.isEmpty()
                ? DirectMaterialAllocator.allocateScaled(recursiveRecipeSpecs, available)
                : new DirectMaterialAllocator.Result(false, List.of(), -1, 0);
        boolean bindingBlocked = assessment == FrozenPlanAssessment.BINDING_BLOCKED_DEPENDENCY;
        boolean directRecursiveTerminalPlan = !bindingBlocked && !pureTerminal && dynamicTarget == null && !slotTarget && !targetHasInputTransitions
                && CraftIngredientPlanMath.useDirectTerminalPlan(
                directRecursiveAllocation, recursiveRecipeSpecs, planTargetOutput);

        List<ResolutionStep> resolutionSteps = null;
        CraftPlanGraph planGraph = null;
        CraftPlanGraph cacheInputGraph = null;
        boolean terminalEmbedded = false;
        List<ResourceLocation> stepIds;
        boolean usedPurePlan = false;

        if (directTerminalPlan) {
            resolutionSteps = List.of();
            cacheInputGraph = CraftIngredientPlanMath.directTerminalInputGraph(
                    recipeSpecs, directPreviewAllocation);
        } else if (directRecursiveTerminalPlan) {
            resolutionSteps = List.of();
            cacheInputGraph = CraftIngredientPlanMath.directTerminalInputGraph(
                    recursiveRecipeSpecs, directRecursiveAllocation);
        } else {
            usedPurePlan = true;
        }
        if (usedPurePlan && !precomputedPlan.feasible()) {
            if (timedOutMissingRoute) {
                if (precomputedPlan.missing().isEmpty()) {
                    missing.add(CraftingText.missingMaterialKey(
                            demandTree.unresolved().itemId()));
                } else {
                    for (var unresolved : precomputedPlan.missing()) {
                        recordMissingMaterial(missing, unresolved);
                    }
                }
            } else {
                for (var unresolved : precomputedPlan.missing()) {
                    recordMissingMaterial(missing, unresolved);
                }
            }
            resolutionSteps = MissingPlanPreviewSteps.project(precomputedPlan,
                    planningSnapshot.recipeGraph());
        }
        if (usedPurePlan && precomputedPlan.feasible()) {
            if (completedPure != null && (!ItemStack.matches(completedPure.output(), planTargetOutput)
                    || !completedPure.roots().equals(rootDemandKeys(recursiveRecipeSpecs)))) {
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                return;
            }
            try {
                terminalEmbedded = PurePlanGraphAdapter.targetsOutput(precomputedPlan,
                        planningSnapshot.recipeGraph().recipesById().get(recipeId));
                planGraph = completedPure != null ? completedPure.graph() : terminalEmbedded
                        ? PurePlanGraphAdapter.toOutputGraph(precomputedPlan, available)
                        : PurePlanGraphAdapter.toInputGraph(precomputedPlan, planningSnapshot.searchAvailability(), recursiveRecipeSpecs);
                cacheInputGraph = planGraph;
                if (pureTerminal && !CraftTerminalSteps.fitsTerminalNodeLimit(recipe, repeatCount, planGraph.nodes().size())) {
                    sink.error(PlanOutcome.RUNTIME_UNAVAILABLE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
                    return;
                }
                var machine = planningSnapshot.frozenTerminal();
                if (machine != null) {
                    terminalEmbedded = true;
                    if (completedPure == null) planGraph = CraftTerminalSteps.composeFrozenMachine(machine, planGraph,
                            CraftTerminalSteps.selectedTerminalStep(recipeId, recipeModType, inferMode, repeatCount, terminalMode, planTargetOutput),
                            planTargetOutput, player.serverLevel(), recipe);
                    cacheInputGraph = planGraph;
                }
            } catch (IllegalArgumentException | ArithmeticException mismatch) {
                RsiCore.LOGGER.warn(
                        "[RSI-plan] Pure material flow cannot represent terminal recipe={}",
                        recipeId, mismatch);
                sink.error(PlanOutcome.RUNTIME_UNAVAILABLE,
                        IntegrationDiagnostic.error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE,
                                recipe.getClass().getSimpleName()));
                return;
            }
            if (completedPure == null && previewGeneration > 0L
                    && planGraph.nodes().size() > IMMEDIATE_BINDING_SCAN_RECIPES) {
                var graph = planGraph;
                var level = player.serverLevel();
                var currentSnapshot = planningSnapshot;
                var work = new ParallelPlanEstimator.Request(player, aggregateAvailableItems(available)).start(graph);
                var roots = rootDemandKeys(recursiveRecipeSpecs);
                schedulePreviewWork(player, recipeId, previewGeneration, currentSnapshot,
                        () -> player.serverLevel() == level && currentSnapshot.bindingFingerprint().equals(
                                PlanningStateValidator.bindingFingerprint(player, planDimKey, pos)),
                        work::advance,
                        () -> tryBuildPlanWithSources(player, recipeId, forcedRecipes, dim, pos, repeatCount,
                                baseItem, clickedOutput, requestId, previewGeneration, precomputedPlan, currentSnapshot,
                                true, reuseValidatedSnapshot, sink, planStorageReference, materialLocks, routedPlan,
                                safePreferences, new CompletedPurePreview(graph, planTargetOutput,
                                        roots, work.result(), null), null, inferMode), sink);
                return;
            }
            resolutionSteps = ExecutionEquivalence.projectFlatSteps(planGraph);
        }
        stepIds = resolutionSteps == null ? List.of() : resolutionSteps.stream()
                .map(ResolutionStep::recipeId).toList();

        if (RsiCore.LOGGER.isDebugEnabled()) {
            Map<ResourceLocation, Integer> diagStepCounts = new LinkedHashMap<>();
            for (ResourceLocation id : stepIds) diagStepCounts.merge(id, 1, Integer::sum);
            RsiCore.debug("[RSI-plan] stepIds: total={} unique={} | {}",
                    stepIds.size(), diagStepCounts.size(), diagStepCounts);
        }

        Map<Item, List<RecipeCatalogEntry>> recipeIndex = RecipeIndex.get(player.serverLevel());
        if (resolutionSteps != null) {
            resolutionSteps = CraftDisplayMaterials.attachIndexedAlternatives(
                    resolutionSteps, recipeIndex, RecipeIndex.entriesById(player.serverLevel()),
                    player.serverLevel().registryAccess());
        }

        Map<Item, Long> itemAvailable = aggregateAvailableItems(available);
        // 来源检查允许可递归合成的材料。展示时逐项扣减库存副本，避免多个标签槽重复选中同一份现货。
        Map<Item, Long> displayAvailable = new HashMap<>(itemAvailable);

        if (RsiCore.LOGGER.isDebugEnabled()) {
            long totalItems = itemAvailable.values().stream()
                    .mapToLong(Long::longValue)
                    .reduce(0L, SaturatingLongMath::add);
            RsiCore.debug("[RSI-Generic] itemAvailable: {} types, {} total items",
                    itemAvailable.size(), totalItems);
        }

        // 有图时按投影的拓扑顺序逐节点构建展示属性；没有原生配方模板的节点仍由图直接展示。
        List<PlanStep> steps = new ArrayList<>();
        Map<Integer, Integer> templateIndices = new LinkedHashMap<>();
        var trace = usedPurePlan && planGraph == null ? precomputedPlan.previewTrace() : null;
        var missingGraphView = trace != null && !timedOutMissingRoute
                && precomputedPlan.failureReason() == PureRecipePlanner.FailureReason.MISSING_INPUTS
                ? PlanGraphProjection.fromPureDraft(precomputedPlan, planningSnapshot.recipeGraph()) : null;
        Map<Integer, Integer> traceCards = new LinkedHashMap<>();
        List<CraftPreviewSteps.PreviewStep> mergedSteps = trace != null
                ? CraftPreviewSteps.tracedSteps(precomputedPlan.steps(), resolutionSteps)
                : planGraph == null
                ? CraftPreviewSteps.merge(resolutionSteps, id -> CraftRecipeResolver.resolve(player.serverLevel(), id),
                        player.serverLevel().registryAccess())
                : resolutionSteps.stream().map(rs -> new CraftPreviewSteps.PreviewStep(rs, rs.executions())).toList();
        for (int ordinal = 0; ordinal < mergedSteps.size(); ordinal++) {
            CraftPreviewSteps.PreviewStep previewStep = mergedSteps.get(ordinal);
            ResolutionStep mergedRs = previewStep.step();
            ResourceLocation stepId = mergedRs.recipeId();
            long batches = previewStep.batches();
            if (mergedRs != null && mergedRs.syntheticInput() != null && mergedRs.syntheticOutput() != null) {
                if (planGraph != null) templateIndices.put(planGraph.topologicalOrder().get(ordinal).value(), steps.size());
                if (trace != null) traceCards.put(ordinal, steps.size());
                steps.add(new PlanStep(stepId, mergedRs.syntheticOutput().copy(), batches,
                        List.of(mergedRs.syntheticInput().copy()), Collections.emptyList(), mergedRs.modType(),
                        0, false, 0, 0, Collections.emptyList()));
                continue;
            }
            Recipe<?> stepRecipe = CraftRecipeResolver.resolve(player.serverLevel(), stepId);
            if (stepRecipe == null) {
                RsiCore.LOGGER.warn("[RSI-Generic] Plan step recipe not found: {}",
                        stepId);
                continue;
            }
            ItemStack output = ModRecipeHandlers.tryGetUncachedResultItem(
                    stepRecipe, player.serverLevel().registryAccess());
            output = OutputRequirementHooks.planningOutput(stepRecipe, output);
            var stepProvider = dynamicTarget == null ? null : DynamicTargetRecipeProvider.find(stepRecipe);
            if ((stepRecipe instanceof SmithingTransformRecipe || stepProvider != null
                    || OutputRequirementHooks.matchesRecipe(stepRecipe)) && mergedRs != null
                    && mergedRs.syntheticOutput() != null) {
                output = mergedRs.syntheticOutput().copy();
            }
            ModType stepModType = mergedRs.modType();
            output = CraftMachineBindingSupport.routeRecipeOutput(stepModType, output);
            if (output.isEmpty()) {
                RsiCore.debug("[RSI-Generic] Plan step output empty: {} ({})",
                        stepId, stepRecipe.getClass().getSimpleName());
                continue;
            }
            int recipeW = 0, recipeH = 0;

            List<ItemStack> inputs = new ArrayList<>();
            List<DemandRole> inputRoles = new ArrayList<>();
            if (stepRecipe instanceof CraftingRecipe scr) {
                List<Ingredient> craftingIngredients = scr.getIngredients();
                if (OutputRequirementHooks.matchesRecipe(scr) && mergedRs != null) {
                    craftingIngredients = OutputRequirementHooks.requireOutputIngredients(craftingIngredients,
                            scr.getResultItem(player.serverLevel().registryAccess()), mergedRs.syntheticOutput());
                }
                List<DemandRole> craftingRoles = CraftIngredientPlanMath.alignInputRoles(
                        craftingIngredients, CraftIngredientPlanMath.extractPlanIngredientSpecs(scr));
                if (scr instanceof ShapedRecipe shaped) {
                    recipeW = shaped.getWidth();
                    recipeH = shaped.getHeight();
                    // 保留空槽占位以还原配方网格。
                    for (int inputIndex = 0; inputIndex < craftingIngredients.size(); inputIndex++) {
                        Ingredient ing = craftingIngredients.get(inputIndex);
                        if (ing.isEmpty()) {
                            inputs.add(ItemStack.EMPTY);
                        } else {
                            ItemStack matched = CraftDisplayMaterials.matchAndConsume(ing, displayAvailable);
                            inputs.add(matched != null ? matched : CraftDisplayMaterials.firstValidDisplayItem(ing));
                        }
                        inputRoles.add(craftingRoles.get(inputIndex));
                    }
                } else {
                    if (!craftingIngredients.isEmpty()) {
                        int n = 0;
                        for (Ingredient ing : craftingIngredients) {
                            if (!ing.isEmpty()) n++;
                        }
                        if (n <= 3) { recipeW = n; recipeH = 1; }
                        else if (n <= 4) { recipeW = 2; recipeH = 2; }
                        else { recipeW = 3; recipeH = 3; }
                    }
                    for (int inputIndex = 0; inputIndex < craftingIngredients.size(); inputIndex++) {
                        Ingredient ing = craftingIngredients.get(inputIndex);
                        if (ing.isEmpty()) continue;
                        ItemStack matched = CraftDisplayMaterials.matchAndConsume(ing, displayAvailable);
                        inputs.add(matched != null ? matched : CraftDisplayMaterials.firstValidDisplayItem(ing));
                        inputRoles.add(craftingRoles.get(inputIndex));
                    }
                }
            } else {
                // 多方块配方须保留每种材料的数量，祭坛等包装配方也不能退回原版提取。
                var stepTarget = stepProvider == null ? null : stepProvider.freeze(stepRecipe, output);
                List<IngredientSpec> modSpecs = stepTarget == null
                        ? RecipeIngredients.extractIngredientSpecs(stepRecipe) : stepTarget.terminalInputs();
                if (stepTarget == null) {
                    modSpecs = RecipeIngredients.applyPlanningIngredientContext(stepRecipe, player, modSpecs);
                }
                if (stepRecipe instanceof SmithingTransformRecipe smithing && mergedRs != null) {
                    modSpecs = VanillaSmithingSupport.requireDemandedOutputTag(
                            smithing, modSpecs, mergedRs.syntheticOutput());
                }
                modSpecs = RecipeAliasHooks.adaptIngredientSpecs(
                        stepModType, modSpecs, stepRecipe,
                        player.serverLevel().registryAccess());
                modSpecs = MaterialLocks.narrowSpecs(stepId, modSpecs, materialLocks);
                if (modSpecs != null) {
                    ModRecipeHandler stepHandler = ModRecipeHandlers.claimFor(stepRecipe).winner();
                    int stepInputIndex = 0;
                    for (IngredientSpec spec : modSpecs) {
                        if (spec.isEmpty()) continue;
                        int cnt = spec.role() == DemandRole.CATALYST && stepHandler != null
                                ? SaturatingLongMath.clampToInt(stepHandler.requiredIngredientCountLong(
                                        stepRecipe, spec, stepInputIndex, batches))
                                : spec.count();
                        stepInputIndex++;
                        ItemStack matched = CraftDisplayMaterials.matchAndConsume(spec.ingredient(), displayAvailable);
                        ItemStack display = matched != null ? matched.copy() : CraftDisplayMaterials.firstValidDisplayItem(spec.ingredient());
                        display.setCount(cnt);
                        CraftIngredientPlanMath.consumeIngredientCountInPlace(
                                spec.ingredient(), Math.max(0, cnt - 1), displayAvailable);
                        inputs.add(display);
                        inputRoles.add(spec.role());
                    }
                }
            }

            // 缺现货不隐藏候选路线；用户选中后重新递归规划。
            List<ResourceLocation> alternatives = new ArrayList<>();
            List<String> alternativeModTypes = new ArrayList<>();
            ResolutionStep rs = mergedRs;
            if (rs != null && !rs.alternativeIds().isEmpty()) {
                ResourceLocation preference = PlanningPreferences.preferenceKey(output);
                for (int i = 0; i < rs.alternativeIds().size(); i++) {
                    ResourceLocation altId = rs.alternativeIds().get(i);
                    if (ForcedRecipeGraphProjector.selectableNode(planningSnapshot.recipeGraph(), altId, preference) == null) continue;
                    String altMod = i < rs.alternativeModTypes().size()
                            ? rs.alternativeModTypes().get(i)
                            : rs.modType().id();
                    Recipe<?> altRecipe = CraftRecipeResolver.resolve(player.serverLevel(), altId);
                    if (altRecipe == null) {
                        RsiCore.debug("[RSI-OR]   alt {} NOT FOUND in recipe manager", altId);
                        continue;
                    }
                    // 绑定匹配使用高炉、切石机等具体机器类型，不能使用处理器声明的通用熔炉类型。
                    boolean hasMachine = AltarBindingRegistry.hasBindingForRecipe(
                            player, altRecipe, ModType.byId(altMod));
                    boolean runtimeAvailable = CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, altRecipe);
                    RsiCore.debug("[RSI-OR]   alt {}: hasMachine={} runtimeAvailable={}",
                            altId, hasMachine, runtimeAvailable);
                    if (runtimeAvailable && (CraftExecutionPolicy.isSmithingRecipe(altRecipe) || hasMachine)) {
                        alternatives.add(altId);
                        alternativeModTypes.add(altMod);
                    }
                }
            }
            if (alternatives.isEmpty()) { alternatives = Collections.emptyList(); alternativeModTypes = Collections.emptyList(); }

            ModType mt = stepModType;
            if (planGraph != null) templateIndices.put(planGraph.topologicalOrder().get(ordinal).value(), steps.size());
            if (trace != null) traceCards.put(ordinal, steps.size());
            steps.add(new PlanStep(stepId, output, batches, inputs, alternatives, mt,
                    0, !alternatives.isEmpty(), recipeW, recipeH, alternativeModTypes,
                    inputRoles));
        }

        if (RsiCore.LOGGER.isDebugEnabled()) {
            RsiCore.debug("[RSI-Generic] Plan intermediate steps:");
            for (PlanStep s : steps) {
                StringBuilder sb = new StringBuilder("  ").append(s.recipeId())
                        .append(" -> ")
                        .append(BuiltInRegistries.ITEM.getKey(s.output().getItem()))
                        .append(" x").append(s.totalOutputCount())
                        .append(" [");
                for (ItemStack in : s.inputs()) {
                    if (in.isEmpty()) sb.append("EMPTY ");
                    else sb.append(BuiltInRegistries.ITEM.getKey(in.getItem())).append(" ");
                }
                sb.append("]");
                RsiCore.LOGGER.debug(sb.toString());
            }
        }

        // 从目标配方的输入广度遍历；原料叶子从第 0 层开始，供消费它们的步骤继续传播深度。
        Map<Item, Integer> depthByItem = new HashMap<>();
        for (ScaledIngredientSpec spec : recipeSpecs) {
            if (spec.isEmpty()) continue;
            for (ItemStack stack : spec.ingredient().getItems()) {
                if (!stack.isEmpty()) depthByItem.putIfAbsent(stack.getItem(), 0);
            }
        }
        Set<Item> outputs = new HashSet<>();
        for (PlanStep s : steps) outputs.add(s.output().getItem());
        for (PlanStep s : steps) {
            for (ItemStack in : s.inputs()) {
                Item it = in.getItem();
                if (!outputs.contains(it)) depthByItem.putIfAbsent(it, 0);
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = 0; i < steps.size(); i++) {
                PlanStep step = steps.get(i);
                if (step.depth() > 0) continue;
                int maxIngredientDepth = -1;
                for (ItemStack in : step.inputs()) {
                    Integer d = depthByItem.get(in.getItem());
                    if (d != null && d > maxIngredientDepth) maxIngredientDepth = d;
                }
                if (maxIngredientDepth >= 0) {
                    int newDepth = maxIngredientDepth + 1;
                    steps.set(i, new PlanStep(step.recipeId(), step.output(), step.batches(),
                            step.inputs(), step.alternatives(), step.modType(),
                            newDepth, step.hasOrSiblings(),
                            step.recipeWidth(), step.recipeHeight(),
                            step.alternativeModTypes(), step.inputRoles()));
                    depthByItem.put(step.output().getItem(), newDepth);
                    changed = true;
                }
            }
        }

        // 按产物求解的缺料草稿可能已带终端卡片，重复追加会把终端投入再算一次。
        boolean terminalShown = terminalEmbedded || usedPurePlan && !precomputedPlan.feasible()
                && (trace == null || trace.roots() == null) && !steps.isEmpty()
                && steps.get(steps.size() - 1).recipeId().equals(recipeId);
        int terminalIndex = steps.size();
        int firstStandalone = planGraph == null ? 0 : terminalIndex;
        // 图外的终端与额外阶段单列；已嵌入的终端从节点投影生成。
        // 翻译键随响应发给客户端；专服不能解析客户端语言。
        List<Component> modWarnings = new ArrayList<>();
        if (faRecipe) {
            modWarnings.add(Component.translatable("rsi.plan.notice.smithing_manual_result"));
        }
        if (timedOutMissingRoute) {
            modWarnings.add(Component.translatable("rsi.plan.failure.complexity_limit"));
        }
        boolean blockingPrerequisiteFailure = bindingBlocked;
        // 标签候选没有库存时，目标卡优先显示计划实际生产的材料。
        Set<Item> plannedOutputs = new HashSet<>();
        for (PlanStep s : steps) {
            if (!s.output().isEmpty()) plannedOutputs.add(s.output().getItem());
        }
        {
            List<ItemStack> targetInputs = new ArrayList<>();
            List<DemandRole> targetInputRoles = new ArrayList<>();
            int targetW = 0, targetH = 0;
            if (faRecipe || dynamicTarget != null) {
                // 目标卡显示已经校验过的具体 NBT，与扣料一致。
                for (int inputIndex = 0; inputIndex < displayIngredients.size(); inputIndex++) {
                    Ingredient ing = displayIngredients.get(inputIndex);
                    if (ing.isEmpty()) continue;
                    ItemStack matched = CraftDisplayMaterials.matchAndConsume(ing, displayAvailable, plannedOutputs);
                    ItemStack display = matched != null ? matched.copy() : CraftDisplayMaterials.firstValidDisplayItem(ing);
                    targetInputs.add(display);
                    targetInputRoles.add(displayInputRoles.get(inputIndex));
                }
            } else if (recipe instanceof ShapedRecipe shaped) {
                targetW = shaped.getWidth();
                targetH = shaped.getHeight();
                for (int inputIndex = 0; inputIndex < displayIngredients.size(); inputIndex++) {
                    Ingredient ing = displayIngredients.get(inputIndex);
                    if (ing.isEmpty()) {
                        targetInputs.add(ItemStack.EMPTY);
                    } else {
                        ItemStack matched = CraftDisplayMaterials.matchAndConsume(ing, displayAvailable, plannedOutputs);
                        targetInputs.add(matched != null ? matched
                                : CraftDisplayMaterials.firstValidDisplayItem(ing));
                    }
                    targetInputRoles.add(displayInputRoles.get(inputIndex));
                }
            } else if (recipe instanceof CraftingRecipe) {
                int n = 0;
                for (Ingredient ing : displayIngredients) { if (!ing.isEmpty()) n++; }
                if (n <= 3) { targetW = n; targetH = 1; }
                else if (n <= 4) { targetW = 2; targetH = 2; }
                else { targetW = 3; targetH = 3; }
                for (int inputIndex = 0; inputIndex < displayIngredients.size(); inputIndex++) {
                    Ingredient ing = displayIngredients.get(inputIndex);
                    if (ing.isEmpty()) continue;
                    ItemStack matched = CraftDisplayMaterials.matchAndConsume(ing, displayAvailable, plannedOutputs);
                    targetInputs.add(matched != null ? matched
                            : CraftDisplayMaterials.firstValidDisplayItem(ing));
                    targetInputRoles.add(displayInputRoles.get(inputIndex));
                }
            } else {
                // 模组配方的线性展示不再按单件展开，须从配方规格读取每项数量。
                List<IngredientSpec> targetSpecs = RecipeIngredients.extractIngredientSpecs(recipe);
                targetSpecs = RecipeIngredients.applyPlanningIngredientContext(recipe, player, targetSpecs, inferMode);
                targetSpecs = MaterialLocks.narrowSpecs(recipeId, targetSpecs, materialLocks);
                if (targetSpecs != null
                        && recipe instanceof SmithingTransformRecipe smithingRecipe
                        && !selectedSmithingBase.isEmpty()) {
                    targetSpecs = VanillaSmithingSupport.requireExactBase(
                            smithingRecipe, targetSpecs, selectedSmithingBase);
                }
                if (targetSpecs != null) {
                    ModRecipeHandler targetHandler = ModRecipeHandlers.claimFor(recipe).winner();
                    int targetInputIndex = 0;
                    for (IngredientSpec spec : targetSpecs) {
                        if (spec.isEmpty()) continue;
                        int cnt = spec.role() == DemandRole.CATALYST && targetHandler != null
                                ? targetHandler.requiredIngredientCount(
                                        recipe, spec, targetInputIndex, repeatCount)
                                : spec.count();
                        targetInputIndex++;
                        ItemStack matched = CraftDisplayMaterials.matchAndConsume(spec.ingredient(), displayAvailable, plannedOutputs);
                        ItemStack display = matched != null ? matched.copy() : CraftDisplayMaterials.firstValidDisplayItem(spec.ingredient());
                        display.setCount(cnt);
                        CraftIngredientPlanMath.consumeIngredientCountInPlace(spec.ingredient(), Math.max(0, cnt - 1),
                                displayAvailable, plannedOutputs);
                        targetInputs.add(display);
                        targetInputRoles.add(spec.role());
                    }
                }
            }
            int targetDepth = 0;
            for (PlanStep s : steps) targetDepth = Math.max(targetDepth, s.depth() + 1);

            // 查找目标配方的替代路线时必须匹配 NBT，同一物品类型的不同变体不能混用。
            List<ResourceLocation> targetAlts = new ArrayList<>();
            List<String> targetAltModTypes = new ArrayList<>();
            List<RecipeCatalogEntry> targetEntries = recipeIndex.get(planTargetOutput.getItem());
            boolean targetHasTag = planTargetOutput.hasTag();
            if (targetEntries != null) {
                for (RecipeCatalogEntry e : targetEntries) {
                    if (e.recipe().getId().equals(recipeId)) continue;
                    // 花冠根节点可切换花朵；中间步骤仍须保持产物 NBT 一致。
                    if (targetHasTag) {
                        ItemStack altOut;
                        altOut = ModRecipeHandlers.tryGetResultItem(
                                e.recipe(), player.serverLevel().registryAccess());
                        boolean crownVariant = recipe instanceof CraftingRecipe
                                && e.recipe() instanceof CraftingRecipe
                                && LongTravailCrownRecipes.isVariantAlternative(
                                        recipeId, e.recipe().getId(), planTargetOutput, altOut);
                        if (!CraftDisplayMaterials.sameRecipeOutput(altOut, planTargetOutput)
                                && !crownVariant) continue;
                    }
                    // 目标候选与中间步骤采用同一绑定规则。选中后会重新规划，当前库存不决定是否显示路线。
                    if (CraftExecutionPolicy.isSmithingRecipe(e.recipe())
                            || AltarBindingRegistry.hasBindingForRecipe(
                                    player, e.recipe(), e.modType())) {
                        if (!CraftMachineBindingSupport.isRecipeAvailableForPlanning(player, e.recipe())) continue;
                        targetAlts.add(e.recipe().getId());
                        targetAltModTypes.add(e.modType().id());
                    }
                }
            }
            if (targetAlts.isEmpty()) { targetAlts = Collections.emptyList(); targetAltModTypes = Collections.emptyList(); }
            if (recipeModType != null) {
                var warningResult = CraftPrerequisiteChecks.SERVER.preview(recipeModType.id(),
                        new CraftPrerequisiteChecks.Binding(player, recipe, dim, pos, planningEndpoint), steps);
                modWarnings.addAll(warningResult.warnings());
                blockingPrerequisiteFailure |= warningResult.blocked();
            }

            if (!terminalShown) {
                steps.add(new PlanStep(recipeId, planTargetOutput, repeatCount, targetInputs,
                        targetAlts, recipeModType, targetDepth, !targetAlts.isEmpty(),
                        targetW, targetH, targetAltModTypes, targetInputRoles,
                        cacheKey.embersInference(), null));
            }

        }

        steps = CraftPreviewSteps.linkSlashBladeInputs(steps,
                id -> CraftRecipeResolver.resolve(player.serverLevel(), id), player.serverLevel().registryAccess());
        if (trace != null) {
            PurePlanGraphAdapter.attachPreviewTrace(steps, trace, traceCards, !terminalShown ? terminalIndex : -1);
        }

        // 计算材料需求必须另取库存副本；展示过程已扣减原副本，复用会让标签材料退回任意候选。
        Map<Item, Long> matAvailable = new HashMap<>(itemAvailable);
        Map<Item, Long> neededCounts = new LinkedHashMap<>();
        Map<Item, Ingredient> itemSource = new HashMap<>();
        for (ScaledIngredientSpec spec : recipeSpecs) {
            if (spec.isEmpty()) continue;
            Map<Item, Long> consumed = CraftIngredientPlanMath.consumeIngredientCountInPlace(
                    spec.ingredient(), spec.count(), matAvailable);
            for (Map.Entry<Item, Long> entry : consumed.entrySet()) {
                neededCounts.merge(entry.getKey(), entry.getValue().longValue(),
                        SaturatingLongMath::signedAdd);
                itemSource.putIfAbsent(entry.getKey(), spec.ingredient());
            }
        }
        for (PlanStep step : steps) {
            // 目标输入已从配方规格计入，这里只抵扣产物，避免重复计入输入。
            if (step.recipeId().equals(recipeId)) {
                // 自增配方首次执行需要种料；后续产物可供下一次使用，最终产物不能抵销首轮需求。
                if (!CraftExecutionPolicy.isSelfAmplifyingRecipe(recipe, player.serverLevel().registryAccess())) {
                    neededCounts.merge(step.output().getItem(), -step.totalOutputCount(),
                            SaturatingLongMath::signedAdd);
                }
                continue;
            }
            Recipe<?> stepRecipe = CraftRecipeResolver.resolve(player.serverLevel(), step.recipeId());
            if (stepRecipe == null) continue;
            List<IngredientSpec> specs = stepRecipe instanceof CraftingRecipe craftingRecipe
                    ? RecipeIngredients.extractCraftingIngredientSpecs(craftingRecipe)
                    : RecipeIngredients.extractIngredientSpecs(stepRecipe);
            specs = RecipeIngredients.applyPlanningIngredientContext(stepRecipe, player, specs);
            if (specs != null) {
                ModRecipeHandler stepHandler = ModRecipeHandlers.claimFor(stepRecipe).winner();
                int stepInputIndex = 0;
                for (IngredientSpec spec : specs) {
                    if (spec.isEmpty()) continue;
                    ItemStack matched = CraftDisplayMaterials.matchAndConsume(spec.ingredient(), matAvailable);
                    if (matched != null) {
                        long required = stepHandler != null
                                ? stepHandler.requiredIngredientCountLong(
                                        stepRecipe, spec, stepInputIndex, step.batches())
                                : RecipeConsumption.requiredCount(spec, step.batches());
                        neededCounts.merge(matched.getItem(),
                                required, SaturatingLongMath::signedAdd);
                        itemSource.putIfAbsent(matched.getItem(), spec.ingredient());
                    }
                    stepInputIndex++;
                }
            }
        }
        // 目标产物已抵扣，此处仅处理此前步骤的产物。
        for (PlanStep step : steps) {
            if (step.recipeId().equals(recipeId)) continue;
            neededCounts.merge(step.output().getItem(), -step.totalOutputCount(),
                    SaturatingLongMath::signedAdd);
        }

        // 修饰锻造的产物与底材是同一物品类型，须补回被抵销的底材需求。
        if (faRecipe && baseItem != null && !baseItem.isEmpty()) {
            neededCounts.merge(baseItem.getItem(), (long) repeatCount,
                    SaturatingLongMath::signedAdd);
        }

        String recipeModTypeId = recipeModType != null ? recipeModType.id() : null;
        CraftPlanGraph displayGraph = planGraph != null ? planGraph : cacheInputGraph;
        ModPlanningHooks.addPreviewFuel(
                recipeModTypeId, recipe, displayGraph == null && !directTerminalPlan,
                itemAvailable, itemSource, available, neededCounts, repeatCount);
        boolean reuseTypedEstimates = completedPure != null && displayGraph == completedPure.graph();
        var parallelEstimates = new ParallelPlanEstimator.Request(player, itemAvailable);
        Map<Integer, PlanStep> nodeTemplates = new HashMap<>();
        for (var entry : templateIndices.entrySet()) nodeTemplates.put(entry.getKey(), steps.get(entry.getValue()));
        PlanGraphView planGraphView = displayGraph != null
                ? (reuseTypedEstimates && completedPure.view() != null ? completedPure.view()
                        : PlanGraphProjection.from(displayGraph, reuseTypedEstimates
                        ? completedPure.parallelPlans() : parallelEstimates.estimate(displayGraph)))
                        .withNodePresentations(nodeTemplates)
                : missingGraphView;
        if (missingGraphView != null) {
            for (var entry : traceCards.entrySet()) nodeTemplates.put(entry.getKey(), steps.get(entry.getValue()));
            planGraphView = planGraphView.withNodePresentations(nodeTemplates);
        }
        if (displayGraph != null) {
            planGraphView = CraftDisplayMaterials.attachMaterialRecipeOptions(
                    planGraphView, planningSnapshot.recipeGraph(), recipeIndex, player.serverLevel().registryAccess(),
                    (candidate, type) -> CraftMachineBindingSupport.isRecipeAvailableForPlanning(
                            player, candidate)
                            && (CraftExecutionPolicy.isSmithingRecipe(candidate)
                            || AltarBindingRegistry.hasBindingForRecipe(player, candidate, type)));
        }
        Map<ResourceLocation, PlanResponse.StepIssue> stepIssues = new LinkedHashMap<>();
        if (resolutionSteps != null) {
            for (ResolutionStep step : resolutionSteps) {
                if (step.productionTarget() == null) continue;
                Recipe<?> plannedRecipe = CraftRecipeResolver.resolve(player.serverLevel(), step.recipeId());
                ModRecipeHandler handler = plannedRecipe == null ? null
                        : ModRecipeHandlers.claimFor(plannedRecipe).winner();
                if (handler == null) continue;
                boolean targeted = step.productionTarget().resource() != null
                        ? handler.requiresTargetedProduction(
                                plannedRecipe,
                                step.productionTarget().resource())
                        : step.productionTarget().material() != null
                        && handler.requiresTargetedProduction(
                                plannedRecipe,
                                step.productionTarget().material().toStack(1));
                if (!targeted) continue;
                Component warning = Component.translatable("rsi.plan.probability.estimate",
                        displayProductionTarget(step.productionTarget()).getHoverName(),
                        step.productionTarget().quantity());
                stepIssues.put(step.recipeId(), new PlanResponse.StepIssue(List.of(warning), false));
                modWarnings.add(warning);
            }
        }
        Map<ResourceLocation, String> intermediateChecks = new LinkedHashMap<>();
        for (PlanStep step : steps) {
            String modTypeId = step.modType() != null ? step.modType().id() : "";
            if (!step.recipeId().equals(recipeId)
                    && CraftPrerequisiteChecks.SERVER.checksIntermediate(modTypeId)) {
                intermediateChecks.putIfAbsent(step.recipeId(), modTypeId);
            }
        }
        if (planGraphView != null) {
            for (PlanGraphView.NodeView node : planGraphView.nodes()) {
                if (!node.recipeId().equals(recipeId)
                        && CraftPrerequisiteChecks.SERVER.checksIntermediate(node.modTypeId())) {
                    intermediateChecks.putIfAbsent(node.recipeId(), node.modTypeId());
                }
            }
        }
        for (var entry : intermediateChecks.entrySet()) {
            ResourceLocation intermediateRecipeId = entry.getKey();
            Recipe<?> intermediateRecipe = CraftRecipeResolver.resolve(player.serverLevel(), intermediateRecipeId);
            if (intermediateRecipe == null) continue;
            var check = CraftPrerequisiteChecks.SERVER.preview(entry.getValue(),
                    new CraftPrerequisiteChecks.Binding(player, intermediateRecipe, null, null, planningEndpoint),
                    List.of());
            if (!check.warnings().isEmpty() || check.blocked()) {
                stepIssues.put(intermediateRecipeId,
                        new PlanResponse.StepIssue(check.warnings(), check.blocked()));
                for (Component warning : check.warnings()) {
                    if (!modWarnings.contains(warning)) modWarnings.add(warning);
                }
            }
            blockingPrerequisiteFailure |= check.blocked();
        }
        // 含报价的缺料树必须按分配边汇总，平面卡片无法区分扩展来源和实物。
        var materialGraph = missingGraphView == null || extensionPlanning && trace.hasExtensionAllocations()
                ? planGraphView : null;
        PlanMaterialSummary.Result materialBill = PlanMaterialSummary.summarize(
                neededCounts, itemSource, itemAvailable, available, planTargetOutput,
                steps, repeatCount, materialGraph, !missing.isEmpty(),
                usedPurePlan && materialGraph == null
                        ? PurePlanGraphAdapter.previewShortages(precomputedPlan, available) : Map.of());
        Map<IngredientKey, PlanResponse.Availability> materials = directTerminalPlan
                ? new LinkedHashMap<>(directMaterialView(directPreviewAllocation, available))
                : new LinkedHashMap<>(materialBill.materials());
        Map<IngredientKey, Long> leftovers = materialBill.leftovers();
        boolean feasible = directTerminalPlan || (!pureTerminal && dynamicTarget == null || precomputedPlan.feasible())
                && materialBill.feasible();
        boolean coolerFuelShortage = false;
        Component fuelShortageWarning = ModPlanningHooks.checkFuelShortage(
                recipeModTypeId, player, recipeId, dim, pos, available, repeatCount);
        if (fuelShortageWarning != null) {
            coolerFuelShortage = true;
            feasible = false;
            modWarnings.add(fuelShortageWarning);
        }
        CraftMachineBindingSupport.PlanAvailability machineAvailability =
                CraftMachineBindingSupport.inspectPlanAvailability(
                        player, recipeId, recipeModType, steps, dim, pos);
        boolean missingExecutionBinding =
                machineAvailability.missingExecutionBinding();
        Set<String> boundMachineTypes = machineAvailability.boundMachineTypes();
        boolean missingExecutionMachineType = requiresExecutionBinding && recipeModType != null
                && !boundMachineTypes.contains(recipeModType.id());
        // 缺少机器绑定时可以预览，但不能确认执行。
        if (missingExecutionBinding || bindingBlocked) feasible = false;

        if (RsiCore.LOGGER.isDebugEnabled()) {
            long shortageCount = materials.values().stream().filter(a -> a.missingCount() > 0).count();
            RsiCore.debug("[RSI-Generic] 纯图计划 recipe={} steps={} feasible={} missing={} shortages={}",
                    recipeId, steps.size(), feasible,
                    missing.size(), shortageCount);
        }
        List<String> dedupedMissing = missing.stream().distinct().toList();

        String targetName = ItemStackUtils.registryId(planTargetOutput);

        ModPlanningHooks.AlchemyPlanView embersInfo = ModPlanningHooks.buildAlchemyPlan(
                player, recipe, planningEndpoint, recipeId,
                recipeModType != null ? recipeModType.id() : null,
                !missingExecutionBinding);

        boolean executionMachineSupportsGui =
                machineAvailability.executionMachineSupportsGui();
        boolean allExecutionMachinesLeased =
                machineAvailability.allExecutionMachinesLeased();
        if (allExecutionMachinesLeased) feasible = false;

        // 已转入 typed 的纯图失败只作路由证据，不能覆盖最终诊断或进入成功计划缓存。
        PureRecipePlanner.Result responsePurePlan = usedPurePlan ? precomputedPlan : null;
        boolean nbtMismatch = false;
        if (!feasible) {
            nbtMismatch = CraftPlanDecisionRules.hasNbtMismatch(materials, itemAvailable);
            if (allExecutionMachinesLeased) {
                modWarnings.add(Component.translatable(
                        "rsi.plan.failure.machines_leased"));
            } else if (CraftPlanDecisionRules.hasCyclicPureFailure(responsePurePlan)) {
                PureRecipePlanner.CycleTrace cycleTrace = responsePurePlan.cycleTrace();
                Component cycleWarning = buildCycleWarning(cycleTrace);
                modWarnings.add(cycleWarning);
                ResourceLocation cycleStepId = resolveCycleIssueRecipe(
                        cycleTrace, steps, planGraphView, recipeId);
                if (cycleStepId != null) {
                    stepIssues.merge(cycleStepId,
                            new PlanResponse.StepIssue(List.of(cycleWarning), true),
                            (existing, added) -> {
                                List<Component> merged = new ArrayList<>(existing.warnings());
                                for (Component w : added.warnings()) {
                                    if (!merged.contains(w)) merged.add(w);
                                }
                                return new PlanResponse.StepIssue(merged, existing.blocked() || added.blocked());
                            });
                }
            } else if (nbtMismatch) {
                modWarnings.add(Component.translatable(
                        "rsi.plan.failure.nbt_mismatch"));
            } else if (!bindingBlocked && (!dedupedMissing.isEmpty() || materials.values().stream()
                    .anyMatch(a -> a.missingCount() > 0))) {
                modWarnings.add(Component.translatable(
                        "rsi.plan.failure.missing_materials"));
            } else if (missingExecutionBinding || missingExecutionMachineType) {
                modWarnings.add(Component.translatable(
                        "rsi.plan.failure.no_bound_machine"));
            }
        }

        CraftPlanPrerequisiteInspector.Result prerequisiteResult =
                CraftPlanPrerequisiteInspector.inspect(
                        player, recipe, recipeId, repeatCount, planningEndpoint,
                        planGraph, steps, available, recipeModType, feasible,
                        blockingPrerequisiteFailure);
        modWarnings.addAll(prerequisiteResult.warnings());
        feasible = prerequisiteResult.feasible();
        blockingPrerequisiteFailure =
                prerequisiteResult.blockingPrerequisiteFailure();
        if (displayGraph != null && !CraftExecutionPolicy.allowsMachineDependencies()
                && CraftExecutionPolicy.requiresMachineDependencies(displayGraph, terminalEmbedded ? recipeId : null)) {
            modWarnings.add(Component.translatable("rsi.generic.error.multiblock_auto_craft_disabled"));
            feasible = false;
            blockingPrerequisiteFailure = true;
        }
        List<MachineCandidateView> machineCandidates =
                prerequisiteResult.machineCandidates();
        if (machineCandidates.isEmpty() && requiresExecutionBinding && recipeModType != null) {
            machineCandidates = machineAvailability.previewCandidates(player, recipeModType);
        }
        boolean noReadyMachine = prerequisiteResult.noReadyMachine();

        // 纯规划器已严格证明缺料，但在带扩展源且缺料诊断中断时，缺料列表与材料表可能暂时没有缺口条目。
        boolean provenPureShortage = usedPurePlan && !timedOutMissingRoute && !precomputedPlan.feasible()
                && precomputedPlan.failureReason() == PureRecipePlanner.FailureReason.MISSING_INPUTS;
        boolean materialShortage = coolerFuelShortage || !dedupedMissing.isEmpty()
                || materials.values().stream().anyMatch(a -> a.missingCount() > 0)
                || provenPureShortage;
        List<IntegrationDiagnostic> diagnostics = new ArrayList<>();
        boolean cyclicPureFailure =
                CraftPlanDecisionRules.hasCyclicPureFailure(responsePurePlan);
        CraftPlanOutcomeResolver.Resolution outcomeResolution =
                CraftPlanOutcomeResolver.resolve(
                        feasible, timedOutMissingRoute, allExecutionMachinesLeased,
                        missingExecutionBinding,
                        missingExecutionMachineType,
                        noReadyMachine, cyclicPureFailure, nbtMismatch,
                        materialShortage, blockingPrerequisiteFailure);
        PlanOutcome outcome = outcomeResolution.outcome();
        if (outcomeResolution.diagnostic() != null
                && !(bindingBlocked && outcomeResolution.diagnostic() == IntegrationDiagnosticCode.MISSING_MATERIALS)) {
            diagnostics.add(IntegrationDiagnostic.error(
                    outcomeResolution.diagnostic()));
        }
        if (bindingBlocked) {
            diagnostics.addAll(CraftPlanDecisionRules.blockedDependencyDiagnostics(
                    precomputedPlan.missing(), planningSnapshot.blockedMachines()));
        }
        if (materialShortage && routedPlan != null && responsePurePlan != null) {
            var coverage = routedPlan.coverage();
            if (coverage.status() == PurePlanningCoverage.Status.GAP && coverage.uncovered() != null
                    && CraftPlanDecisionRules.missingTouchesOutputSet(responsePurePlan.missing(),
                            Set.of(coverage.uncovered().itemId()))) {
                diagnostics.add(IntegrationDiagnostic.unavailableDependency(coverage.uncovered().itemId()));
            }
        }
        if (outcome == PlanOutcome.CYCLE) {
            if (PREVIEW_FAILURE_LOGS.allow("cycle:" + recipeId)) {
                RsiCore.LOGGER.warn(
                        "[RSI-plan] cycle failure recipe={} target={} choice={} excluded={} forced={} steps={} missing={}",
                        recipeId, ItemStackUtils.registryId(rootTarget),
                        safePreferences.choiceFor(rootTarget),
                        safePreferences.excludedRecipes(), forcedOverrides,
                        steps.stream().map(step -> step.recipeId().toString()).toList(),
                        CraftPlanDecisionRules.summarizePureDemands(precomputedPlan == null
                                ? List.of() : precomputedPlan.missing()));
            }
        }

        // 单层配方没有 CraftPlanGraph，但仍要让递归树显示会并行到几台机器、
        // 每台分多少、需要多少燃料/催化剂/耐久工具。
        List<PlanStep> displaySteps = new ArrayList<>();
        for (int i = missingGraphView != null ? terminalIndex : firstStandalone; i < steps.size(); i++) {
            PlanStep step = steps.get(i);
            if (missingGraphView != null) step = step.withTraceInputs(null);
            displaySteps.add(step.withParallelPlan(parallelEstimates.estimateStep(step)));
        }

        PlanResponseDraft responseDraft = new PlanResponseDraft(
                feasible,
                targetName,
                planTargetOutput,
                displaySteps,
                materials,
                dedupedMissing,
                recipeId.toString(),
                recipeModType != null ? recipeModType.id() : null,
                dim != null ? dim.toString() : null,
                pos != null ? pos.getX() : 0,
                pos != null ? pos.getY() : 0,
                pos != null ? pos.getZ() : 0,
                modWarnings,
                repeatCount,
                embersInfo.code(),
                embersInfo.aspectNames(),
                embersInfo.inputNames(),
                0L,
                embersInfo.canInfer(),
                embersInfo.codeFromCache(),
                executionMachineSupportsGui,
                !selectedSmithingBase.isEmpty() ? selectedSmithingBase : baseItem,
                boundMachineTypes,
                leftovers,
                clickedOutput,
                planGraphView,
                blockingPrerequisiteFailure,
                machineCandidates,
                stepIssues,
                planStorageReference,
                storageNetworks,
                outcome,
                diagnostics
        );

        int responseStepCount = displaySteps.size() + (planGraphView == null ? 0 : planGraphView.nodes().size());
        int responseGraphNodes = planGraphView != null ? planGraphView.nodes().size() : 0;
        boolean responseFeasible = feasible;
        CraftPlanGraph resolvedGraphForCache =
                cacheInputGraph != null ? cacheInputGraph : planGraph;
        CraftPlanResponseFinalizer.submit(
                player, recipeId, previewGeneration, planningSnapshot, responseDraft,
                planDimKey, planLookupPos, planStorageReference, cacheKey,
                responsePurePlan, resolvedGraphForCache, terminalEmbedded, responseStepCount,
                responseGraphNodes, responseFeasible, planStartNanos, sink);
    }

    private static void submitPatternPreview(ServerPlayer player, PlanCache.Key key, PlanningSnapshot snapshot,
                                             PlanResponse base, PatternDemandGroups.Grouping grouping,
                                             @Nullable PureRecipePlanner.Result materialPlan, @Nullable CraftPlanGraph candidate,
                                             boolean maximumProbe,
                                             CraftPlanResultDispatcher.Sink sink) {
        var summary = patternSummary(snapshot);
        // 数量二分不得在每个探针计算原生计划；没有请求代次亦无法安全取消或发布异步结果。
        if (maximumProbe || snapshot.requestGeneration() <= 0 || grouping.overflowed() || grouping.groups().isEmpty()) {
            publishPatternPreview(key, summary, base, sink);
            return;
        }
        // 调度器同步提取本次普通实物账与精确目标，回调只持有瘦化快照和只读响应。
        PatternPreviewRuntime.submit(CraftPlanningRuntime::planRequests, CraftPlanningRuntime.planCache(),
                CraftPlanningRuntime.typedPreviewRequests(), player, snapshot, grouping, materialPlan, base, candidate, completed -> {
            if (!isSnapshotActive(player, summary, summary.requestGeneration())) {
                sink.error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
                return;
            }
            var blocked = PatternPreviewGraph.publish(player, key, summary, base, candidate, completed, sink);
            if (blocked != null) {
                var presentation = PatternPendingPreview.withNativeResults(base, completed);
                publishPatternPreview(key, summary, PatternPendingPreview.withFailure(presentation, blocked), sink);
            }
        }, failure -> {
            if (!isSnapshotActive(player, summary, summary.requestGeneration())
                    || failure.code() == IntegrationDiagnosticCode.STALE_PLAN) {
                sink.error(PlanOutcome.STALE, IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN));
            } else if (failure.code() == IntegrationDiagnosticCode.PLAN_CANCELLED) {
                sink.cancelled(failure.clientMessage());
            } else {
                // 在原有详情中呈现失败原因；只读状态不变，绝不将失败换成普通路线。
                publishPatternPreview(key, summary, PatternPendingPreview.withFailure(base, failure), sink);
            }
        });
    }

    private static PlanningSnapshot patternSummary(PlanningSnapshot snapshot) {
        // 预览详情已转成有界的只读诊断；不把完整求解流、裁剪图和库存留在异步闭包或历史租约中。
        return new PlanningSnapshot(snapshot.playerId(), snapshot.requestGeneration(),
                snapshot.recipeRevision(), snapshot.recipeId(), Map.of(), snapshot.forcedRecipes(),
                new ImmutableRecipeGraph(Map.of()), snapshot.networkFingerprint(), snapshot.bindingFingerprint(),
                Set.of(), false, snapshot.preferences(), snapshot.bindingAnchor())
                .withPatternStamp(snapshot.patternStamp());
    }

    private static void publishPatternPreview(PlanCache.Key key, PlanningSnapshot summary,
                                              PlanResponse response, CraftPlanResultDispatcher.Sink sink) {
        // 只读条目保留客户端请求身份，防止伪造普通确认与部分准备；绝不授予执行资格。
        CraftPlanningRuntime.planCache().put(key, response, summary, null, null, System.nanoTime());
        sink.success(response, summary);
    }

    private static Map<Item, Long> aggregateAvailableItems(Map<StackKey, Long> available) {
        Map<Item, Long> itemAvailable = new HashMap<>();
        for (var entry : available.entrySet()) {
            itemAvailable.merge(entry.getKey().item(), entry.getValue(), SaturatingLongMath::add);
        }
        return itemAvailable;
    }

    public static boolean requiresFreshPreview(@Nullable ModType terminalType, @Nullable PlanResponse plan) {
        return plan != null && !plan.canConfirmExecution() || requiresContextualPreview(terminalType, plan);
    }

    public static PlanningSnapshot capturePreviewExtensionStock(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint,
                                                          PlanningSnapshot snapshot) {
        if (!snapshot.networkStockReadable() || snapshot.capturedExtensionStock() != null
                || !RegisteredMaterialSources.hasEnabled(snapshot.preferences().materialSources())) return snapshot;
        return snapshot.withExtensionStock(RegisteredMaterialSources.capture(player, endpoint,
                snapshot.preferences().materialSources(), Set.of(), RSICraftingMaterialSources.Phase.PLAN,
                new RSICraftingMaterialSources.Plan(snapshot.recipeId(), snapshot.requestGeneration()), null));
    }

    private static boolean requiresContextualPreview(@Nullable ModType terminalType, @Nullable PlanResponse plan) {
        if (terminalType != null && (ModIds.ID_EMBERS_STAMPER.equals(terminalType.id())
                || ModIds.ID_EMBERS_ALCHEMY.equals(terminalType.id())
                || "crockpot".equals(terminalType.id())
                || ModIds.ID_SUMMONING_RITUALS.equals(terminalType.id()))) return true;
        return plan != null && plan.steps().stream().anyMatch(step ->
                step.modType() != null && (ModIds.ID_EMBERS_STAMPER.equals(step.modType().id())
                        || "crockpot".equals(step.modType().id())));
    }

    /** 每份实际库存只计一次，防止宽松需求与精确 NBT 需求重复占用。 */
    private static Map<ImmutableRecipeGraph.MaterialRef, Long> routingAvailability(
            Map<StackKey, Long> available) {
        return ImmutableRecipeGraphProjector.projectAvailability(available);
    }

    public static Component buildCycleWarning(@Nullable PureRecipePlanner.CycleTrace trace) {
        if (trace != null && trace.materialChain().size() >= 2) {
            var chain = Component.empty();
            for (int i = 0; i < trace.materialChain().size(); i++) {
                if (i > 0) chain.append(Component.literal(" → "));
                if (i == 3 && trace.materialChain().size() > 6) {
                    chain.append(Component.literal("… → "));
                    i = trace.materialChain().size() - 2;
                }
                chain.append(cycleMaterialName(trace.materialChain().get(i)));
            }
            return Component.translatable("rsi.plan.failure.cyclic_dependency_chain", chain);
        }
        if (trace != null && trace.blockedMaterial() != null) {
            return Component.translatable("rsi.plan.failure.cyclic_dependency_item",
                    cycleMaterialName(trace.blockedMaterial()));
        }
        return Component.translatable("rsi.plan.failure.cyclic_dependency");
    }

    private static Component cycleMaterialName(ImmutableRecipeGraph.MaterialRef ref) {
        Item item = BuiltInRegistries.ITEM.get(ref.itemId());
        if (item != null && item != Items.AIR) {
            return Component.translatable(item.getDescriptionId());
        }
        return Component.literal(ref.itemId().getPath());
    }

    @Nullable
    private static ResourceLocation resolveCycleIssueRecipe(
            @Nullable PureRecipePlanner.CycleTrace trace,
            List<PlanStep> steps,
            @Nullable PlanGraphView graphView,
            @Nullable ResourceLocation rootRecipeId) {
        Set<ResourceLocation> visibleRecipes = new LinkedHashSet<>();
        for (PlanStep step : steps) visibleRecipes.add(step.recipeId());
        if (graphView != null) {
            for (PlanGraphView.NodeView node : graphView.nodes()) visibleRecipes.add(node.recipeId());
        }
        if (trace != null) {
            for (ResourceLocation involved : trace.involvedRecipes()) {
                if (visibleRecipes.contains(involved)) return involved;
            }
            if (trace.blockedMaterial() != null) {
                ResourceLocation blockedItemId = trace.blockedMaterial().itemId();
                for (PlanStep step : steps) {
                    if (!step.output().isEmpty()
                            && blockedItemId.equals(BuiltInRegistries.ITEM.getKey(step.output().getItem()))) {
                        return step.recipeId();
                    }
                }
                if (graphView != null) {
                    for (PlanGraphView.NodeView node : graphView.nodes()) {
                        if (!node.primaryOutput().isEmpty()
                                && blockedItemId.equals(BuiltInRegistries.ITEM.getKey(node.primaryOutput().getItem()))) {
                            return node.recipeId();
                        }
                    }
                }
            }
        }
        return rootRecipeId;
    }

}
