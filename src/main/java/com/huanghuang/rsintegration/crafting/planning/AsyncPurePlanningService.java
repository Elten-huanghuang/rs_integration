package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.google.common.collect.ForwardingMap;
import com.huanghuang.rsintegration.config.CraftingPlanningConfig;
import com.mojang.logging.LogUtils;
import com.huanghuang.rsintegration.crafting.SelfAmplifyingRecipePolicy;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import net.minecraft.core.registries.BuiltInRegistries;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;
import org.slf4j.Logger;
import com.huanghuang.rsintegration.util.PerformanceMonitor;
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
    private static final long COVERAGE_GAP_PROBE_NANOS = 3_000_000_000L;
    private static final int COVERAGE_GAP_PROBE_STATES = 4_096;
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
                snapshot.bindingBlockedOutputIds(), snapshot.mainThreadOnly(), snapshot.planningSourceStock(), repeatCount,
                maxSteps, maxSearchStates, maxMemoizedFailures, timeoutMs);
        PlanningProgressServer.queued(snapshot.playerId(), snapshot.requestGeneration(),
                PlanningProgressSnapshot.Phase.SEARCH);
        coordinator.submitShared(key, snapshot, ignored -> compute(snapshot, repeatCount, maxSteps,
                        maxSearchStates, maxMemoizedFailures, timeoutMs), serverExecutor,
                current -> current.recipeRevision() == snapshot.recipeRevision(),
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
                snapshot.bindingBlockedOutputIds(), snapshot.mainThreadOnly(), snapshot.planningSourceStock(), repeatCount,
                maxSteps, maxSearchStates, maxMemoizedFailures, timeoutMs);
        PlanningProgressServer.queued(snapshot.playerId(), snapshot.requestGeneration(),
                PlanningProgressSnapshot.Phase.DEPENDENCIES);
        coordinator.submitShared(new RoutedKey(planning, routing,
                        List.copyOf(routing.available().entrySet())), snapshot,
                ignored -> computeRouted(snapshot, routing, repeatCount, maxSteps,
                        maxSearchStates, maxMemoizedFailures, timeoutMs), serverExecutor,
                current -> PlanningStateValidator.sameState(snapshot, current),
                (current, result) -> commit.accept(new RoutedPlan(current, routing,
                        result.inspection(), result.plan(), result.forcedRecipesProjected(), result.coverage())),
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
                    routing.projectedAvailabilityFor(snapshot), true);
            logSlowRoute(measured.result(), started, replayNanos, projectionNanos, measured.inspectionNanos(),
                    measured.searchNanos(), routing.previousRoute() == null ? "none" : "fallback");
            return measured.result();
        });
    }

    record MeasuredRoute(RoutedPlan result, long inspectionNanos, long proofNanos, long searchNanos) {}

    /** 生产与离线对照共用相同的覆盖检查、供给证明和搜索预算。 */
    static MeasuredRoute inspectAndSearch(PlanningSnapshot snapshot, RouteInputs routing, int repeatCount,
            int maxSteps, int maxSearchStates, int maxMemoizedFailures, PlanningSession session,
            ImmutableRecipeGraph routingGraph, boolean forcedRecipesProjected,
            @Nullable Map<MaterialRef, Long> projectedStock, boolean proofEnabled) {
        long inspectionStarted = System.nanoTime();
        PureDemandTreeInspector.Result inspection;
        try {
            setPhase(session, snapshot, PlanningSession.Phase.DEMAND_TREE);
            inspection = PureDemandTreeInspector.inspectWithDeadline(routingGraph,
                    routing.available(), snapshot.recipeId(), repeatCount, routing.maxNodes(),
                    routing.catalystOutputs(), routing.catalystRecipes(), routing.incompatibleOutputs(),
                    session.deadlineNanos(), !routing.incompatibleOutputs().isEmpty());
        } finally {
            PerformanceMonitor.recordDemandTreeInspection(System.nanoTime() - inspectionStarted);
        }
        long inspectionNanos = System.nanoTime() - inspectionStarted;
        PlanningThreadContext.throwIfCancelled();
        // 贪心检查可能先访问副产物，或先选到不产该副产物的配方。保留有保证产量时的完整根试探。
        boolean probeCoProduct = inspection.status() == PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY
                && inspection.coProductRouteAvailable();
        boolean quoted = !snapshot.planningSourceStock().isEmpty();
        var target = routingGraph.recipesById().get(snapshot.recipeId());
        boolean transitions = target != null && target.hasInputTransitions();
        boolean canSearch = forcedRecipesProjected && !snapshot.mainThreadOnly()
                && (routing.frozenMaterialLocks() || transitions || inspection.backgroundCompatible() || probeCoProduct
                    || quoted && inspection.status() != PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED);
        var coverage = canSearch ? PurePlanningCoverage.unprojectedDependency(routingGraph,
                snapshot.recipeId(), routing.incompatibleOutputs(), snapshot.forcedRecipes(),
                snapshot.preferences(), Math.min(session.deadlineNanos(), System.nanoTime() + 100_000_000L))
                : PurePlanningCoverage.Probe.notChecked();
        boolean boundedProbe = !quoted && (probeCoProduct || coverage.status() == PurePlanningCoverage.Status.GAP);
        long proofNanos = 0L;
        if (!transitions && !quoted && proofEnabled && projectedStock != null
                && coverage.status() == PurePlanningCoverage.Status.GAP) {
            long start = System.nanoTime();
            coverage = PureSupplyProof.check(coverage, routingGraph, snapshot.recipeId(), projectedStock,
                    snapshot.forcedRecipes(), snapshot.preferences(), routing.catalystOutputs(), routing.catalystRecipes(),
                    SUPPLY_PROOF_WORK, Math.min(session.deadlineNanos(), start + SUPPLY_PROOF_NANOS));
            proofNanos = System.nanoTime() - start;
        }
        // 截止时间包含协作式等待。保留原有时间和状态上限。
        long searchDeadline = boundedProbe
                ? Math.min(session.deadlineNanos(), System.nanoTime() + COVERAGE_GAP_PROBE_NANOS)
                : session.deadlineNanos();
        long searchStarted = System.nanoTime();
        boolean runSearch = canSearch && coverage.noSupply() == null;
        PureRecipePlanner.Result plan = runSearch
                ? computeInScope(snapshot, repeatCount, maxSteps,
                        boundedProbe ? Math.min(maxSearchStates, COVERAGE_GAP_PROBE_STATES) : maxSearchStates,
                        maxMemoizedFailures, session, routingGraph, projectedStock, searchDeadline) : null;
        long searchNanos = runSearch ? System.nanoTime() - searchStarted : 0L;
        if (!routing.frozenMaterialLocks() && !transitions && !quoted && probeCoProduct && runSearch) {
            if (plan.feasible() && plan.materialFlow() != null) {
                inspection = new PureDemandTreeInspector.Result(PureDemandTreeInspector.Status.COMPLETE,
                        inspection.visitedNodes(), null, inspection.catalystRouteAvailable());
            } else {
                // 类型配方仍可能供料，保留原检查结果并交回类型规划。
                plan = null;
            }
        }
        var result = new RoutedPlan(snapshot, routing, inspection, plan, forcedRecipesProjected, coverage);
        return new MeasuredRoute(result, inspectionNanos, proofNanos, searchNanos);
    }

    @Nullable
    private static RoutedPlan tryPreviousRoute(PlanningSnapshot snapshot, RouteInputs routing,
                                               int repeatCount, int maxSteps, int maxSearchStates,
                                               int maxMemoizedFailures, PlanningSession session) {
        if (routing.previousRoute() == null || !snapshot.planningSourceStock().isEmpty()) return null;
        setPhase(session, snapshot, PlanningSession.Phase.PREPARATION);
        ImmutableRecipeGraph graph = routing.previousRoute().graphFor(snapshot);
        if (graph == null) return null;
        graph = ForcedRecipeGraphProjector.apply(graph, snapshot.forcedRecipes());
        if (graph == null) return null;
        // 旧路线必须通过当前的特殊配方/催化剂覆盖检查，失败就回到完整依赖图。
        setPhase(session, snapshot, PlanningSession.Phase.DEMAND_TREE);
        var inspection = PureDemandTreeInspector.inspectWithDeadline(graph, routing.available(),
                snapshot.recipeId(), repeatCount, routing.maxNodes(), routing.catalystOutputs(),
                routing.catalystRecipes(), routing.incompatibleOutputs(), session.deadlineNanos(), false);
        if (!inspection.backgroundCompatible()) return null;
        // 复验只做有界尝试，不能把一次完整搜索预算额外花在旧路线的回溯上。
        int replayStates = (int) Math.min(maxSearchStates,
                Math.min(4096L, Math.max(64L, graph.recipesById().size() * 8L)));
        var plan = computeInScope(snapshot, repeatCount, maxSteps, replayStates,
                Math.min(maxMemoizedFailures, replayStates), session, graph,
                routing.projectedAvailabilityFor(snapshot), session.deadlineNanos());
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
                maxMemoizedFailures, session, null, null, session.deadlineNanos());
    }

    private static PureRecipePlanner.Result computeInScope(PlanningSnapshot snapshot, int repeatCount,
                                                            int maxSteps, int maxSearchStates,
                                                            int maxMemoizedFailures,
                                                            PlanningSession session,
                                                            ImmutableRecipeGraph projectedGraph,
                                                            @Nullable Map<ImmutableRecipeGraph.MaterialRef, Long> projectedStock,
                                                            long searchDeadlineNanos) {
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
        long deadlineNanos = Math.min(session.deadlineNanos(), searchDeadlineNanos);
        PureRecipePlanner.Result result = resolveInScope(
                planningGraph, stock, target, repeatCount, maxSteps,
                maxSearchStates, maxMemoizedFailures, deadlineNanos,
                snapshot.forcedRecipes(), snapshot.preferences(), searchDeadlineNanos == session.deadlineNanos(),
                snapshot.planningSourceStock());
        long elapsedNanos = System.nanoTime() - searchStarted;
        PerformanceMonitor.recordPurePlanningSearch(
                result, elapsedNanos);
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
            var inputStock = new LinkedHashMap<>(stock);
            inputStock.remove(target.output());
            var selected = new LinkedHashMap<>(forcedRecipes);
            selected.put(PlanningPreferences.preferenceKey(target.output()), target.recipeId());
            var roots = SelfAmplifyingRecipePolicy.directProductionRoots(target, repeatCount);
            roots = List.of(new IngredientRef(roots.get(0).alternatives(), roots.get(0).count(),
                    ImmutableRecipeGraph.NbtMatchMode.STACK_IDENTITY));
            var result = PureRecipePlanner.resolveWithSourceStock(graph, inputStock, roots, maxSteps, maxSearchStates,
                    maxMemoizedFailures, deadlineNanos, Set.of(), selected, preferences,
                    target.hasInputTransitions() && buildPartialPreview,
                    withoutOutputQuote(sources, target.output()));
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
        if (result.feasible()
                || !SelfAmplifyingRecipePolicy.isUnseededReverseTarget(target, graph, stock)) {
            return result;
        }
        PureRecipePlanner.Result direct = PureRecipePlanner.resolveWithSourceStock(
                graph, stock,
                SelfAmplifyingRecipePolicy.directProductionRoots(target, repeatCount),
                maxSteps, maxSearchStates, maxMemoizedFailures, deadlineNanos,
                Set.of(), forcedRecipes, preferences, buildPartialPreview,
                withoutOutputQuote(sources, target.output())).withOutputTarget();
        return direct.feasible() || !direct.missing().isEmpty() ? direct : result;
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
                              @Nullable PlanningRouteHint previousRoute, boolean frozenMaterialLocks) {
        public RouteInputs(Map<ImmutableRecipeGraph.MaterialRef, Long> available,
                           int maxNodes, Set<ResourceLocation> catalystOutputs,
                           Set<ResourceLocation> catalystRecipes, Set<ResourceLocation> incompatibleOutputs) {
            this(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs, null, false);
        }

        public RouteInputs withPreviousRoute(@Nullable PlanningRouteHint hint) {
            return new RouteInputs(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs,
                    hint, frozenMaterialLocks);
        }

        public RouteInputs withFrozenMaterialLocks() {
            return new RouteInputs(available, maxNodes, catalystOutputs, catalystRecipes, incompatibleOutputs,
                    null, true);
        }

        public RouteInputs {
            available = available instanceof ProjectedAvailability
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

    /** 保留不可变投影的来源；Map 的值比较仍由实际投影内容决定。 */
    private static final class ProjectedAvailability
            extends ForwardingMap<ImmutableRecipeGraph.MaterialRef, Long> {
        private final Map<StackKey, Long> sourceItems;
        private final Map<ImmutableRecipeGraph.MaterialRef, Long> available;

        private ProjectedAvailability(Map<StackKey, Long> sourceItems) {
            this.sourceItems = sourceItems;
            this.available = Collections.unmodifiableMap(new LinkedHashMap<>(
                    ImmutableRecipeGraphProjector.projectAvailability(sourceItems)));
        }

        @Override
        protected Map<ImmutableRecipeGraph.MaterialRef, Long> delegate() {
            return available;
        }
    }

    public record RoutedPlan(PlanningSnapshot snapshot, RouteInputs routing,
                             PureDemandTreeInspector.Result inspection,
                             @Nullable PureRecipePlanner.Result plan,
                             boolean forcedRecipesProjected,
                             PurePlanningCoverage.Probe coverage) {}

    private record RoutedKey(PlanningKey planning, RouteInputs routing,
                              List<Map.Entry<ImmutableRecipeGraph.MaterialRef, Long>> availabilityOrder) {}

    private record PlanningKey(UUID playerId, long recipeRevision,
                               ResourceLocation recipeId,
                               Map<StackKey, Long> availableItems,
                               Map<ResourceLocation, ResourceLocation> forcedRecipes,
                               PlanningPreferences preferences,
                               ImmutableRecipeGraph recipeGraph, String networkFingerprint,
                               String bindingFingerprint,
                               Set<ResourceLocation> bindingBlockedOutputIds,
                               boolean mainThreadOnly, StockSnapshot sourceStock, int repeatCount, int maxSteps,
                               int maxSearchStates, int maxMemoizedFailures, int timeoutMs) {}
}
