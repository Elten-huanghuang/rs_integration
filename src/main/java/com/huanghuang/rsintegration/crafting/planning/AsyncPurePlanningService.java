package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.crafting.planning.model.CooperativePlanningExecutor;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.mojang.logging.LogUtils;
import com.google.common.collect.Iterables;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import net.minecraft.core.registries.BuiltInRegistries;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.slf4j.Logger;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import java.util.AbstractMap;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import javax.annotation.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

public final class AsyncPurePlanningService {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int SUPPLY_PROOF_WORK = 16_384;
    private static final long SUPPLY_PROOF_NANOS = 100_000_000L;
    private final AsyncPlanningCoordinator coordinator;

    public AsyncPurePlanningService(AsyncPlanningCoordinator coordinator) {
        this.coordinator = coordinator;
    }

    public void submit(PlanningSnapshot snapshot, Executor serverExecutor, int maxSteps,
                       Consumer<CompletedPlan> commit,
                       Consumer<Throwable> rollback) {
        submit(snapshot, 1, serverExecutor, maxSteps,
                CraftingPlanningConfig.DEFAULT_SEARCH_STATES,
                CraftingPlanningConfig.DEFAULT_MEMOIZED_FAILURES,
                CraftingPlanningConfig.DEFAULT_PURE_TIMEOUT_MS, commit, rollback);
    }

    public void submit(PlanningSnapshot snapshot, Executor serverExecutor, int maxSteps,
                       int maxSearchStates, int maxMemoizedFailures,
                       Consumer<CompletedPlan> commit, Consumer<Throwable> rollback) {
        submit(snapshot, 1, serverExecutor, maxSteps, maxSearchStates,
                maxMemoizedFailures, CraftingPlanningConfig.DEFAULT_PURE_TIMEOUT_MS,
                commit, rollback);
    }

    public void submit(PlanningSnapshot snapshot, int repeatCount, Executor serverExecutor,
                       int maxSteps, int maxSearchStates, int maxMemoizedFailures,
                       int timeoutMs,
                       Consumer<CompletedPlan> commit, Consumer<Throwable> rollback) {
        if (snapshot.mainThreadOnly()) {
            PlanningProgressServer.running(snapshot.playerId(), snapshot.requestGeneration(),
                    PlanningProgressSnapshot.Phase.SPECIAL_RECIPE);
            serverExecutor.execute(() -> rollback.accept(
                    new PlanningThreadContext.MainThreadPlanningRequiredException("special recipe planning")));
            return;
        }
        PlanningKey key = new PlanningKey(snapshot.playerId(), snapshot.recipeRevision(),
                snapshot.recipeId(), snapshot.searchAvailability(),
                snapshot.forcedRecipes(), snapshot.preferences(), snapshot.recipeGraph(),
                snapshot.networkFingerprint(), snapshot.bindingFingerprint(),
                snapshot.bindingBlockedOutputIds(), snapshot.mainThreadOnly(), snapshot.planningSourceStock(),
                snapshot.extensionPlanning(), snapshot.frozenTerminal(), snapshot.networkStockReadable(),
                snapshot.patternStamp(), repeatCount,
                maxSteps, maxSearchStates, maxMemoizedFailures, timeoutMs);
        PlanningProgressServer.queued(snapshot.playerId(), snapshot.requestGeneration(),
                PlanningProgressSnapshot.Phase.SEARCH);
        coordinator.submitShared(key, snapshot, ignored -> compute(snapshot, repeatCount, maxSteps,
                        maxSearchStates, maxMemoizedFailures, timeoutMs), serverExecutor,
                current -> current.recipeRevision() == snapshot.recipeRevision()
                        && current.patternStamp().equals(snapshot.patternStamp()),
                (callbackSnapshot, result) -> commit.accept(new CompletedPlan(callbackSnapshot, result)), rollback);
    }

    /** 为持有独立检查会话的调用方求解，不占用玩家 GUI 的请求代际。 */
    public static PureRecipePlanner.Result solveFrozenRequest(PlanningSnapshot snapshot, int repeatCount,
            int maxSteps, int maxStates, int maxMemo, int timeoutMs) {
        long deadline = deadlineAfterMillis(System.nanoTime(), timeoutMs);
        return PlanningLookupCache.run(() -> resolveRequestLocal(snapshot,
                ImmutableRecipeGraphProjector.projectAvailability(snapshot.searchAvailability()),
                repeatCount, maxSteps, maxStates, maxMemo, deadline));
    }

    private static PureRecipePlanner.Result resolveRequestLocal(PlanningSnapshot snapshot, Map<MaterialRef, Long> stock,
            int repeatCount, int maxSteps, int maxStates, int maxMemo, long deadline) {
        var graph = snapshot.recipeGraph();
        var root = graph.recipesById().get(snapshot.recipeId());
        if (root == null) return new PureRecipePlanner.Result(false, List.of(), List.of(), stock);
        if (!graph.recipesByOutput().getOrDefault(root.output(), List.of()).contains(root)) {
            // 材料前缀的入口根已按整单缩放，不纳入可产出索引。
            return PureRecipePlanner.resolveWithSourceStock(graph, stock, root.inputs(), maxSteps,
                    maxStates, maxMemo, deadline, Set.of(), snapshot.forcedRecipes(),
                    snapshot.preferences(), true, snapshot.planningSourceStock());
        }
        return resolveInScope(graph, stock, root, repeatCount, maxSteps, maxStates, maxMemo, deadline,
                snapshot.forcedRecipes(), snapshot.preferences(), true, snapshot.planningSourceStock());
    }

    private static PureRecipePlanner.Result compute(PlanningSnapshot snapshot, int repeatCount,
                                                     int maxSteps,
                                                     int maxSearchStates, int maxMemoizedFailures,
                                                     int timeoutMs) {
        PlanningSession session = new PlanningSession(snapshot.requestGeneration(), timeoutMs);
        return PlanningLookupCache.run(() -> computeInScope(snapshot, repeatCount, maxSteps,
                maxSearchStates, maxMemoizedFailures, session));
    }

    public void submitRouted(PlanningSnapshot snapshot, RouteInputs routing, int repeatCount,
                             Executor serverExecutor, int maxSteps, int maxSearchStates,
                             int maxMemoizedFailures, int timeoutMs,
                             Consumer<RoutedPlan> commit, Consumer<Throwable> rollback) {
        PlanningKey planning = new PlanningKey(snapshot.playerId(), snapshot.recipeRevision(),
                snapshot.recipeId(), snapshot.searchAvailability(),
                snapshot.forcedRecipes(), snapshot.preferences(), snapshot.recipeGraph(),
                snapshot.networkFingerprint(), snapshot.bindingFingerprint(),
                snapshot.bindingBlockedOutputIds(), snapshot.mainThreadOnly(), snapshot.planningSourceStock(),
                snapshot.extensionPlanning(), snapshot.frozenTerminal(), snapshot.networkStockReadable(),
                snapshot.patternStamp(), repeatCount,
                maxSteps, maxSearchStates, maxMemoizedFailures, timeoutMs);
        PlanningProgressServer.queued(snapshot.playerId(), snapshot.requestGeneration(),
                PlanningProgressSnapshot.Phase.DEPENDENCIES);
        coordinator.submitShared(RoutedKey.capture(planning, routing), snapshot,
                ignored -> computeRouted(snapshot, routing, repeatCount, maxSteps,
                        maxSearchStates, maxMemoizedFailures, timeoutMs), serverExecutor,
                current -> PlanningStateValidator.sameState(snapshot, current),
                (current, result) -> commit.accept(new RoutedPlan(current, routing,
                        result.inspection(), result.plan(), result.forcedRecipesProjected(), result.coverage(),
                        result.boundedPreview())),
                rollback);
    }

    static RoutedPlan computeRouted(PlanningSnapshot snapshot, RouteInputs routing, int repeatCount,
                                    int maxSteps, int maxSearchStates, int maxMemoizedFailures,
                                    int timeoutMs) {
        return PlanningLookupCache.run(() -> {
            PlanningThreadContext.throwIfCancelled();
            PlanningSession session = new PlanningSession(snapshot.requestGeneration(), timeoutMs);
            long started = session.startedNanos();
            long replayStarted = System.nanoTime();
            RoutedPlan replay = tryPreviousRoute(snapshot, routing, repeatCount, maxSteps,
                    maxSearchStates, maxMemoizedFailures, session);
            long replayNanos = System.nanoTime() - replayStarted;
            if (replay != null) {
                logSlowRoute(replay, started, replayNanos, 0L, 0L, 0L, "reused");
                return replay;
            }
            long projectionStarted = System.nanoTime();
            setPhase(session, snapshot, PlanningSession.Phase.DEPENDENCY_PROJECTION);
            ImmutableRecipeGraph scopedGraph = ImmutableRecipeGraphProjector.restrictToDependencies(
                    snapshot.recipeGraph(), snapshot.recipeId());
            ImmutableRecipeGraph forcedGraph = ForcedRecipeGraphProjector.apply(
                    scopedGraph, snapshot.forcedRecipes());
            boolean forcedRecipesProjected =
                    snapshot.forcedRecipes().isEmpty() || forcedGraph != null;
            ImmutableRecipeGraph routingGraph = forcedGraph != null ? forcedGraph : scopedGraph;
            long projectionNanos = System.nanoTime() - projectionStarted;
            var measured = inspectAndSearch(snapshot, routing, repeatCount, maxSteps, maxSearchStates,
                    maxMemoizedFailures, session, routingGraph, forcedRecipesProjected,
                    routing.projectedAvailabilityFor(snapshot));
            logSlowRoute(measured.result(), started, replayNanos, projectionNanos, measured.inspectionNanos(),
                    measured.searchNanos(), routing.previousRoute() == null ? "none" : "fallback");
            return measured.result();
        });
    }

    private record MeasuredRoute(RoutedPlan result, long inspectionNanos, long searchNanos) {}

    /** 覆盖诊断只用求解剩下的时间，开启调试也不能抢占正式搜索。 */
    private static MeasuredRoute inspectAndSearch(PlanningSnapshot snapshot, RouteInputs routing, int repeatCount,
            int maxSteps, int maxSearchStates, int maxMemoizedFailures, PlanningSession session,
            ImmutableRecipeGraph routingGraph, boolean forcedRecipesProjected,
            @Nullable Map<MaterialRef, Long> projectedStock) {
        long inspectionStarted = System.nanoTime();
        PureDemandTreeInspector.Result inspection;
        try {
            setPhase(session, snapshot, PlanningSession.Phase.DEMAND_TREE);
            inspection = PureDemandTreeInspector.inspectWithDeadline(routingGraph,
                    routing.available(), snapshot.recipeId(), repeatCount, routing.maxNodes(),
                    routing.catalystOutputs(), routing.catalystRecipes(), routing.incompatibleOutputs(),
                    session.deadlineNanos());
        } finally {
            PerformanceMonitor.recordDemandTreeInspection(System.nanoTime() - inspectionStarted);
        }
        long inspectionNanos = System.nanoTime() - inspectionStarted;
        PlanningThreadContext.throwIfCancelled();
        boolean quoted = !snapshot.planningSourceStock().isEmpty();
        var target = routingGraph.recipesById().get(snapshot.recipeId());
        boolean transitions = target != null && target.hasInputTransitions();
        boolean canSearch = forcedRecipesProjected && target != null && !snapshot.mainThreadOnly();
        long searchStarted = System.nanoTime();
        PureRecipePlanner.Result plan = canSearch
                ? computeInScope(snapshot, repeatCount, maxSteps, maxSearchStates,
                        maxMemoizedFailures, session, routingGraph, projectedStock, true) : null;
        long searchNanos = canSearch ? System.nanoTime() - searchStarted : 0L;
        PlanningThreadContext.throwIfCancelled();
        long coverageStarted = System.nanoTime();
        var coverage = routing.incompatibleOutputs().isEmpty() && canSearch
                ? new PurePlanningCoverage.Probe(null, PurePlanningCoverage.Status.COMPLETE)
                : canSearch && coverageStarted - session.deadlineNanos() < 0
                        && (routing.collectCoverage() || RsiCore.isDebugLoggingEnabled())
                ? PurePlanningCoverage.unprojectedDependency(routingGraph,
                snapshot.recipeId(), routing.incompatibleOutputs(), snapshot.forcedRecipes(),
                snapshot.preferences(), Math.min(session.deadlineNanos(), coverageStarted + 100_000_000L))
                : PurePlanningCoverage.Probe.notChecked();
        if (!transitions && !quoted && projectedStock != null
                && coverage.status() == PurePlanningCoverage.Status.GAP) {
            long start = System.nanoTime();
            coverage = PurePlanningCoverage.checkGap(coverage, routingGraph, snapshot.recipeId(), projectedStock,
                    snapshot.forcedRecipes(), snapshot.preferences(), routing.catalystOutputs(), routing.catalystRecipes(),
                    SUPPLY_PROOF_WORK, Math.min(session.deadlineNanos(), start + SUPPLY_PROOF_NANOS));
        }
        CraftPlanGraph boundedPreview = null;
        if (!snapshot.extensionPlanning() && plan != null && plan.draftFlow() != null) {
            try {
                boundedPreview = PurePlanGraphAdapter.toDraftInputGraph(plan, snapshot.searchAvailability());
            } catch (IllegalArgumentException | IllegalStateException invalidDraft) {
                LOGGER.debug("[RSI-plan] Cannot project bounded search draft for {}", snapshot.recipeId(), invalidDraft);
            }
        }
        var result = new RoutedPlan(snapshot, routing, inspection, plan, forcedRecipesProjected, coverage, boundedPreview);
        return new MeasuredRoute(result, inspectionNanos + (System.nanoTime() - coverageStarted), searchNanos);
    }

    @Nullable
    private static RoutedPlan tryPreviousRoute(PlanningSnapshot snapshot, RouteInputs routing,
                                               int repeatCount, int maxSteps, int maxSearchStates,
                                               int maxMemoizedFailures, PlanningSession session) {
        if (routing.previousRoute() == null || !snapshot.planningSourceStock().isEmpty()
                || snapshot.recipeGraph().hasPatternBoundaries()) return null;
        setPhase(session, snapshot, PlanningSession.Phase.PREPARATION);
        ImmutableRecipeGraph graph = routing.previousRoute().graphFor(snapshot);
        if (graph == null) return null;
        graph = ForcedRecipeGraphProjector.apply(graph, snapshot.forcedRecipes());
        if (graph == null) return null;
        // 旧路线必须通过当前的特殊配方/催化剂覆盖检查，失败就回到完整依赖图。
        setPhase(session, snapshot, PlanningSession.Phase.DEMAND_TREE);
        var inspection = PureDemandTreeInspector.inspectWithDeadline(graph, routing.available(),
                snapshot.recipeId(), repeatCount, routing.maxNodes(), routing.catalystOutputs(),
                routing.catalystRecipes(), routing.incompatibleOutputs(), session.deadlineNanos());
        if (!inspection.supportsSearchWithoutExtraEvidence()) return null;
        // 复验只做有界尝试，不能把一次完整搜索预算额外花在旧路线的回溯上。
        int replayStates = (int) Math.min(maxSearchStates,
                Math.min(4096L, Math.max(64L, graph.recipesById().size() * 8L)));
        // 失败会回到完整依赖图，旧路线无需构建缺料预览。
        var plan = computeInScope(snapshot, repeatCount, maxSteps, replayStates,
                Math.min(maxMemoizedFailures, replayStates), session, graph,
                routing.projectedAvailabilityFor(snapshot), false);
        PlanningThreadContext.throwIfCancelled();
        // 缺料结果不可从缩小后的候选图发布；只接受已重新生成权威材料流的成功解。
        return plan.feasible() && plan.materialFlow() != null
                ? new RoutedPlan(snapshot, routing, inspection, plan, true,
                        PurePlanningCoverage.Probe.notChecked()) : null;
    }

    private static void logSlowRoute(RoutedPlan result, long started, long replayNanos,
                                     long projectionNanos, long inspectionNanos, long searchNanos,
                                     String reuse) {
        long elapsed = System.nanoTime() - started;
        if (elapsed < 1_000_000_000L && !reuse.equals("reused")) return;
        PureRecipePlanner.Result plan = result.plan();
        LOGGER.info(
                "[RSI-plan] Planning summary request={} recipe={} wallMs={} route={} replayMs={} projectionMs={} inspectionMs={} searchMs={} recipes={} routeRecipes={} coverage={} uncovered={} status={} states={} backtracks={} memoHits={} (wall includes cooperative waits)",
                result.snapshot().requestGeneration(), result.snapshot().recipeId(), elapsed / 1_000_000L,
                reuse, replayNanos / 1_000_000L, projectionNanos / 1_000_000L,
                inspectionNanos / 1_000_000L, searchNanos / 1_000_000L,
                result.snapshot().recipeGraph().recipesById().size(),
                result.routing().previousRoute() == null ? 0 : result.routing().previousRoute().recipes().size(),
                result.coverage().status(), result.coverage().uncovered() == null ? null : result.coverage().uncovered().itemId(),
                plan == null ? "not_run" : plan.status(),
                plan == null ? 0 : plan.expandedStates(), plan == null ? 0 : plan.backtracks(),
                plan == null ? 0 : plan.memoHits());
    }

    private static PureRecipePlanner.Result computeInScope(PlanningSnapshot snapshot, int repeatCount,
                                                            int maxSteps, int maxSearchStates,
                                                            int maxMemoizedFailures,
                                                            PlanningSession session) {
        return computeInScope(snapshot, repeatCount, maxSteps, maxSearchStates,
                maxMemoizedFailures, session, null, null, true);
    }

    private static PureRecipePlanner.Result computeInScope(PlanningSnapshot snapshot, int repeatCount,
                                                            int maxSteps, int maxSearchStates,
                                                            int maxMemoizedFailures,
                                                            PlanningSession session,
                                                            ImmutableRecipeGraph projectedGraph,
                                                            @Nullable Map<ImmutableRecipeGraph.MaterialRef, Long> projectedStock,
                                                            boolean buildPartialPreview) {
        PlanningThreadContext.throwIfCancelled();
        setPhase(session, snapshot, PlanningSession.Phase.PREPARATION);
        Map<ImmutableRecipeGraph.MaterialRef, Long> stock =
                projectedStock != null ? projectedStock : ImmutableRecipeGraphProjector.projectAvailability(
                        snapshot.searchAvailability());
        // 动态快照已在服务端裁剪。让求解器按冻结根递归展开，并在每个材料需求上应用强制配方。
        if (projectedGraph == null && snapshot.recipeGraph().requestLocal()) {
            setPhase(session, snapshot, PlanningSession.Phase.RECURSIVE_SEARCH);
            return resolveRequestLocal(snapshot, stock, repeatCount, maxSteps, maxSearchStates,
                    maxMemoizedFailures, session.deadlineNanos());
        }
        ImmutableRecipeGraph planningGraph;
        if (projectedGraph != null) {
            // 路由阶段已经完成依赖裁剪和强制选择投影，直接复用该图。
            planningGraph = projectedGraph;
        } else {
            setPhase(session, snapshot, PlanningSession.Phase.DEPENDENCY_PROJECTION);
            ImmutableRecipeGraph scopedGraph =
                    ImmutableRecipeGraphProjector.restrictToDependencies(
                            snapshot.recipeGraph(), snapshot.recipeId());
            // 库存按请求惰性匹配，配方状态由求解器按需特化。
            planningGraph = ForcedRecipeGraphProjector.apply(
                    scopedGraph, snapshot.forcedRecipes());
        }
        if (planningGraph == null) {
            return new PureRecipePlanner.Result(false, List.of(), List.of(), Map.of());
        }
        RecipeNode target = planningGraph.recipesById().get(snapshot.recipeId());
        if (target == null) {
            return new PureRecipePlanner.Result(false, List.of(), List.of(), Map.of());
        }
        setPhase(session, snapshot, PlanningSession.Phase.RECURSIVE_SEARCH);
        long searchStarted = System.nanoTime();
        PureRecipePlanner.Result result = resolveInScope(
                planningGraph, stock, target, repeatCount, maxSteps,
                maxSearchStates, maxMemoizedFailures, session.deadlineNanos(),
                snapshot.forcedRecipes(), snapshot.preferences(), buildPartialPreview,
                snapshot.planningSourceStock());
        long elapsedNanos = System.nanoTime() - searchStarted;
        PerformanceMonitor.recordPurePlanningSearch(
                result.expandedStates(), result.backtracks(), result.memoHits(), elapsedNanos,
                result.status() == PureRecipePlanner.Status.STEP_LIMIT,
                result.status() == PureRecipePlanner.Status.SEARCH_LIMIT,
                result.status() == PureRecipePlanner.Status.TIME_LIMIT);
        if (result.status() == PureRecipePlanner.Status.TIME_LIMIT) {
            PlanningLookupCache.Stats lookupStats = PlanningLookupCache.currentStats();
            LOGGER.warn(
                    "[RSI-plan] Pure planning timed out: recipe={} phase={} elapsedMs={} states={} backtracks={} memoHits={} stockTypes={} recipes={} nbtParses={} outputIndexBuilds={} outputScans={} reachabilityBuilds={} reachabilityMs={} reachabilityMaxMs={} seedCandidates={} seeds={} indexedEdges={} matchedEdges={} reachedRecipes={} stateAllocations={} staticIndexBuilds={} localProbeWork={} localProbeExhaustions={}",
                    snapshot.recipeId(), session.phase(), elapsedNanos / 1_000_000L, result.expandedStates(),
                    result.backtracks(), result.memoHits(), stock.size(),
                    planningGraph.recipesById().size(), lookupStats.nbtParses(),
                    lookupStats.outputIndexBuilds(), lookupStats.outputScans(),
                    lookupStats.reachabilityBuilds(), lookupStats.reachabilityNanos() / 1_000_000L,
                    lookupStats.reachabilityMaxNanos() / 1_000_000L,
                    lookupStats.reachabilitySeedCandidates(),
                    lookupStats.reachabilitySeeds(), lookupStats.reachabilityIndexedEdges(),
                    lookupStats.reachabilityMatchedEdges(), lookupStats.reachabilityReachedRecipes(),
                    lookupStats.reachabilityStateAllocations(), lookupStats.producerIndexBuilds(),
                    lookupStats.localProbeWork(), lookupStats.localProbeExhaustions());
        }
        return result;
    }

    /**
     * 按目标配方输入规划；若目标配方是“没有库存支撑的反向换算”（例如 Prefab 的
     * 分解压缩萤石），按输入规划必然绕回自身产物，形成“9 个萤石压成 1 个压缩、
     * 再分解回 9 个萤石”的闭环，此时改为按目标产物需求量规划，让正向配方
     * （如 4 萤石粉 → 1 萤石）接手。
     */
    static PureRecipePlanner.Result resolveInScope(ImmutableRecipeGraph graph,
                                                   Map<ImmutableRecipeGraph.MaterialRef, Long> stock,
                                                   RecipeNode target, int repeatCount,
                                                   int maxSteps, int maxSearchStates,
                                                   int maxMemoizedFailures, long deadlineNanos,
                                                   Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                                   PlanningPreferences preferences) {
        return resolveInScope(graph, stock, target, repeatCount, maxSteps, maxSearchStates,
                maxMemoizedFailures, deadlineNanos, forcedRecipes, preferences, true, StockSnapshot.EMPTY);
    }

    private static PureRecipePlanner.Result resolveInScope(ImmutableRecipeGraph graph,
                                                   Map<ImmutableRecipeGraph.MaterialRef, Long> stock,
                                                   RecipeNode target, int repeatCount,
                                                   int maxSteps, int maxSearchStates,
                                                   int maxMemoizedFailures, long deadlineNanos,
                                                   Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                                   PlanningPreferences preferences, boolean buildPartialPreview, StockSnapshot sources) {
        boolean amplification = SelfAmplifyingRecipePolicy.isSelfAmplifying(target);
        if ((target.hasSlotBindings() || target.hasInputTransitions()) && !amplification) {
            // 必须完成本次点选的加工次数，库存里的成品不能抵扣终端操作。
            var inputStock = withoutTerminalOutput(stock, target.output());
            var selected = new LinkedHashMap<>(forcedRecipes);
            selected.put(PlanningPreferences.preferenceKey(target.output()), target.recipeId());
            var roots = SelfAmplifyingRecipePolicy.directProductionRoots(target, repeatCount);
            roots = List.of(new IngredientRef(roots.get(0).alternatives(), roots.get(0).count(),
                    ImmutableRecipeGraph.NbtMatchMode.STACK_IDENTITY));
            var result = PureRecipePlanner.resolveWithSourceStock(graph, inputStock, roots, maxSteps, maxSearchStates,
                    maxMemoizedFailures, deadlineNanos, Set.of(), selected, preferences,
                    buildPartialPreview && (target.hasInputTransitions()
                            || MachineSlotVariants.singleUnitSlot(target, repeatCount)),
                    withoutOutputQuote(sources, target.output()));
            if (result.hasPendingPatterns()) return result.withFreshOutputTarget(target.output());
            if (result.feasibility() == PureRecipePlanner.Feasibility.UNKNOWN) {
                return new PureRecipePlanner.Result(result.feasibility(), List.of(), List.of(), stock,
                        result.status(), result.expandedStates(), result.backtracks(), result.memoHits());
            }
            return result.withFreshOutputTarget(target.output());
        }
        long existingOutputCount = 0L;
        Map<ResourceLocation, ResourceLocation> selectedRecipes = forcedRecipes;
        if (amplification) {
            IngredientRef output = SelfAmplifyingRecipePolicy.planningRoots(target, repeatCount, 0L).get(0);
            for (var entry : stock.entrySet()) {
                if (ImmutableRecipeGraphProjector.matchesIngredient(entry.getKey(), output)) {
                    existingOutputCount = Math.addExact(existingOutputCount, Math.max(0L, entry.getValue()));
                }
            }
            // 终端指定的是实际执行的复制配方，不能被同产物的其他生产者替换。
            selectedRecipes = new LinkedHashMap<>(forcedRecipes);
            selectedRecipes.put(PlanningPreferences.preferenceKey(target.output()), target.recipeId());
        }
        PureRecipePlanner.Result result = PureRecipePlanner.resolveWithSourceStock(
                graph, stock, SelfAmplifyingRecipePolicy.planningRoots(target, repeatCount, existingOutputCount),
                maxSteps, maxSearchStates, maxMemoizedFailures, deadlineNanos,
                planningRootGuard(target), selectedRecipes, preferences, buildPartialPreview,
                amplification ? withoutOutputQuote(sources, target.output()) : sources);
        if (amplification) result = result.withAdditionalOutputTarget();
        if (result.feasible() || result.hasPendingPatterns()
                || !SelfAmplifyingRecipePolicy.isUnseededReverseTarget(target, graph, stock)) {
            return result;
        }
        PureRecipePlanner.Result direct = PureRecipePlanner.resolveWithSourceStock(
                graph, stock,
                SelfAmplifyingRecipePolicy.directProductionRoots(target, repeatCount),
                maxSteps, maxSearchStates, maxMemoizedFailures, deadlineNanos,
                Set.of(), forcedRecipes, preferences, buildPartialPreview,
                withoutOutputQuote(sources, target.output())).withOutputTarget();
        return direct.feasible() || direct.hasPendingPatterns() || !direct.missing().isEmpty() ? direct : result;
    }

    private static Map<MaterialRef, Long> withoutTerminalOutput(Map<MaterialRef, Long> stock, MaterialRef output) {
        // 保留原路径的完整投影与顺序（含别名合并），只消除删除不存在成品时的整表复制。
        if (output.isItem() && !output.runtimeNbt() && output.nbt().isEmpty()) {
            var entries = stock instanceof ProjectedAvailability projected ? projected.materialize() : stock;
            if (entries instanceof StockViews.IndexedStockMap indexed
                    && indexed.size() > 512 && !indexed.containsKey(output)) {
                // 规划器仍按普通 Map 处理，不保留索引，也不改变变体选择和诊断路径。
                return indexed.readOnlyEntries();
            }
        }
        var inputs = new LinkedHashMap<>(stock);
        inputs.remove(output);
        return inputs;
    }

    private static StockSnapshot withoutOutputQuote(StockSnapshot sources, MaterialRef output) {
        if (sources.isEmpty() || !output.isItem()) return sources;
        return sources.withoutVariant(new StackKey(BuiltInRegistries.ITEM.get(output.itemId()), output.nbt()));
    }

    static Set<ImmutableRecipeGraph.MaterialRef> planningRootGuard(
            RecipeNode target) {
        return SelfAmplifyingRecipePolicy.isSelfAmplifying(target)
                ? Set.of() : Set.of(target.output());
    }

    private static void setPhase(PlanningSession session, PlanningSnapshot snapshot,
                                 PlanningSession.Phase phase) {
        session.phase(phase);
        PlanningProgressSnapshot.Phase visible = switch (phase) {
            case PREPARATION -> PlanningProgressSnapshot.Phase.PREPARING;
            case DEPENDENCY_PROJECTION -> PlanningProgressSnapshot.Phase.DEPENDENCIES;
            case DEMAND_TREE -> PlanningProgressSnapshot.Phase.DEMAND_TREE;
            case INVENTORY_BINDING, SMITHING_STATE_BINDING -> PlanningProgressSnapshot.Phase.INVENTORY;
            case RECURSIVE_SEARCH -> PlanningProgressSnapshot.Phase.SEARCH;
            case RESULT_HANDOFF -> PlanningProgressSnapshot.Phase.FINALIZING;
            case QUEUED, UNKNOWN -> PlanningProgressSnapshot.Phase.PREPARING;
        };
        PlanningProgressServer.running(snapshot.playerId(), snapshot.requestGeneration(), visible);
    }

    static long deadlineAfterMillis(long startedNanos, int timeoutMs) {
        long budgetNanos = Math.max(1L, timeoutMs) * 1_000_000L;
        long deadline = startedNanos + budgetNanos;
        return CooperativePlanningExecutor.deadline(deadline < startedNanos ? Long.MAX_VALUE : deadline);
    }

    /** 结果始终携带生成它的冻结状态，供主线程校验。 */
    public record CompletedPlan(PlanningSnapshot snapshot, PureRecipePlanner.Result result) {}

    public record RouteInputs(Map<ImmutableRecipeGraph.MaterialRef, Long> available,
                              int maxNodes, Set<ResourceLocation> catalystOutputs,
                              Set<ResourceLocation> catalystRecipes,
                              Set<ResourceLocation> incompatibleOutputs,
                              @Nullable PlanningRouteHint previousRoute, boolean collectCoverage) {
        public RouteInputs(Map<ImmutableRecipeGraph.MaterialRef, Long> available,
                           int maxNodes, Set<ResourceLocation> catalystOutputs,
                           Set<ResourceLocation> catalystRecipes, Set<ResourceLocation> incompatibleOutputs) {
            this(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs, null, false);
        }

        public RouteInputs withPreviousRoute(@Nullable PlanningRouteHint hint) {
            return new RouteInputs(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs,
                    hint, collectCoverage);
        }

        RouteInputs withCoverageDiagnostics() {
            return new RouteInputs(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs,
                    previousRoute, true);
        }

        public RouteInputs {
            available = (available instanceof ProjectedAvailability || available instanceof StockViews.FrozenStockMap)
                    ? available : Collections.unmodifiableMap(new LinkedHashMap<>(available));
            catalystOutputs = Set.copyOf(catalystOutputs);
            catalystRecipes = Set.copyOf(catalystRecipes);
            incompatibleOutputs = Set.copyOf(incompatibleOutputs);
        }

        public static RouteInputs fromItems(Map<StackKey, Long> sourceItems,
                                            int maxNodes, Set<ResourceLocation> catalystOutputs,
                                            Set<ResourceLocation> catalystRecipes,
                                            Set<ResourceLocation> incompatibleOutputs) {
            return new RouteInputs(new ProjectedAvailability(sourceItems),
                    maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs);
        }

        @Nullable
        Map<ImmutableRecipeGraph.MaterialRef, Long> projectedAvailabilityFor(PlanningSnapshot snapshot) {
            // 快照已将库存冻结；只有同一来源对象才保证数量和遍历顺序均未变化。
            return available instanceof ProjectedAvailability projected
                    && projected.sourceItems == snapshot.availableItems() ? available : null;
        }

        public boolean matchesPolicy(int nodes, Set<ResourceLocation> outputs,
                                      Set<ResourceLocation> recipes,
                                      Set<ResourceLocation> incompatible) {
            return maxNodes == nodes && catalystOutputs.equals(outputs)
                    && catalystRecipes.equals(recipes) && incompatibleOutputs.equals(incompatible);
        }
    }

    /**
     * 保留不可变投影的来源：若来源已是冻结 Map（如 PlanningSnapshot.availableItems），
     * 精确物品查询直接 O(1) 映射到 StackKey，避免全量投影 10 万条无关库存；
     * 迭代、流体查询或物品族查询时再按需一次性投影并复用。
     */
    private static final class ProjectedAvailability
            extends AbstractMap<ImmutableRecipeGraph.MaterialRef, Long>
            implements StockViews.FrozenStockMap {
        private static final ResourceLocation AIR_ID = BuiltInRegistries.ITEM.getKey(Items.AIR);
        private final Map<StackKey, Long> sourceItems;
        private volatile StockViews.IndexedStockMap materialized;

        private ProjectedAvailability(Map<StackKey, Long> sourceItems) {
            this.sourceItems = sourceItems;
            // 非已知不可变来源仍立即投影，防止外部后续修改 sourceItems 污染路由快照。
            if (!StockViews.isJavaImmutableMap(sourceItems)) {
                this.materialized = projectEager(sourceItems);
            }
        }

        private StockViews.IndexedStockMap materialize() {
            StockViews.IndexedStockMap ready = materialized;
            if (ready == null) {
                ready = projectEager(sourceItems);
                materialized = ready;
            }
            return ready;
        }

        private static StockViews.IndexedStockMap projectEager(Map<StackKey, Long> sourceItems) {
            Map<MaterialRef, Long> projected = ImmutableRecipeGraphProjector.projectAvailability(sourceItems);
            return projected instanceof StockViews.IndexedStockMap indexed
                    ? indexed : StockViews.copyPositive(projected);
        }

        @Override
        public int estimatedSize() {
            return sourceItems.size();
        }

        @Override
        public Long get(Object key) {
            StockViews.IndexedStockMap ready = materialized;
            if (ready != null) return ready.get(key);
            if (!(key instanceof MaterialRef ref)) return null;
            if (ref.runtimeNbt() || ref.constrainedNbt()) return null;
            if (ref.isItem()) {
                Item item = BuiltInRegistries.ITEM.get(ref.itemId());
                if (item == Items.AIR && !AIR_ID.equals(ref.itemId())) return null;
                if (!(item instanceof FluidTokenItem)) {
                    Long count = sourceItems.get(StackKey.fromCanonical(
                            item, ref.nbt().isEmpty() ? null : ref.nbt()));
                    return count != null && count > 0L ? count : null;
                }
            }
            return materialize().get(ref);
        }

        @Override
        public Long getOrDefault(Object key, Long defaultValue) {
            Long value = get(key);
            return value != null ? value : defaultValue;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public int size() {
            return materialize().size();
        }

        @Override
        public boolean isEmpty() {
            return sourceItems.isEmpty() || materialize().isEmpty();
        }

        @Override
        public Set<Entry<MaterialRef, Long>> entrySet() {
            return materialize().entrySet();
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId) {
            return materialize().variantsByItem(itemId);
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId, Runnable budgetCheck) {
            StockViews.IndexedStockMap ready = materialized;
            if (ready == null) {
                // 投影完整完成后再发布，局部预算耗尽不会留下部分库存。
                Map<MaterialRef, Long> projected =
                        ImmutableRecipeGraphProjector.projectAvailability(sourceItems, budgetCheck);
                ready = projected instanceof StockViews.IndexedStockMap indexed
                        ? indexed : StockViews.copyPositive(projected);
                materialized = ready;
            }
            return ready.variantsByItem(itemId, budgetCheck);
        }
    }

    public record RoutedPlan(PlanningSnapshot snapshot, RouteInputs routing,
                             PureDemandTreeInspector.Result inspection,
                             @Nullable PureRecipePlanner.Result plan,
                             boolean forcedRecipesProjected,
                             PurePlanningCoverage.Probe coverage,
                             @Nullable CraftPlanGraph boundedPreview) {
        public RoutedPlan(PlanningSnapshot snapshot, RouteInputs routing, PureDemandTreeInspector.Result inspection,
                          @Nullable PureRecipePlanner.Result plan, boolean forcedRecipesProjected,
                          PurePlanningCoverage.Probe coverage) {
            this(snapshot, routing, inspection, plan, forcedRecipesProjected, coverage, null);
        }
    }

    private record RoutedKey(PlanningKey planning, RouteInputs routing,
                              @Nullable List<Map.Entry<MaterialRef, Long>> capturedOrder) {
        private static RoutedKey capture(PlanningKey planning, RouteInputs routing) {
            // 大库已有不可变有序底表，不另外保留每项的只读 Entry 和顺序列表；投影时机不变。
            if (routing.available() instanceof ProjectedAvailability projected
                    && StockViews.isJavaImmutableMap(projected.sourceItems)
                    && projected.estimatedSize() > StockViews.SMALL_STOCK_LIMIT) {
                projected.materialize();
                return new RoutedKey(planning, routing, null);
            }
            return new RoutedKey(planning, routing, List.copyOf(routing.available().entrySet()));
        }

        private Iterable<Map.Entry<MaterialRef, Long>> entriesInOrder() {
            return capturedOrder != null ? capturedOrder : routing.available().entrySet();
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof RoutedKey key)) return false;
            boolean ordered;
            if (capturedOrder == null && key.capturedOrder == null) {
                var left = (ProjectedAvailability) routing.available();
                var right = (ProjectedAvailability) key.routing.available();
                ordered = left.sourceItems == right.sourceItems
                        || left.materialize().hasSameOrderedEntries(right.materialize());
            } else if (capturedOrder != null && key.capturedOrder != null) {
                ordered = capturedOrder.equals(key.capturedOrder);
            } else {
                ordered = Iterables.elementsEqual(entriesInOrder(), key.entriesInOrder());
            }
            return ordered && routing.equals(key.routing) && planning.equals(key.planning);
        }

        @Override public int hashCode() {
            // 顺序只用于精确判等；两种库存表示的等价请求具有相同的哈希。
            return 31 * planning.hashCode() + routing.hashCode();
        }
    }

    private record PlanningKey(UUID playerId, long recipeRevision,
                               ResourceLocation recipeId,
                               Map<StackKey, Long> availableItems,
                               Map<ResourceLocation, ResourceLocation> forcedRecipes,
                               PlanningPreferences preferences,
                               ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                               String bindingFingerprint,
                               Set<ResourceLocation> bindingBlockedOutputIds,
                               boolean mainThreadOnly, StockSnapshot sourceStock, boolean extensionPlanning,
                               FrozenTerminalPlan frozenTerminal, boolean networkStockReadable, PatternStamp patternStamp,
                               int repeatCount, int maxSteps,
                               int maxSearchStates, int maxMemoizedFailures, int timeoutMs) {}
}
