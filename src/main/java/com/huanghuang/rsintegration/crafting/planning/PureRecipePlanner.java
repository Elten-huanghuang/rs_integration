package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import java.math.BigInteger;

import com.huanghuang.rsintegration.config.PurePlannerLimits;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;

import com.huanghuang.rsintegration.crafting.MaterialVariantPreferences;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PlanningLookupCache.MatchKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.stream.Stream;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.LongSupplier;
import java.util.function.ToLongFunction;

/** 只依赖冻结配方及库存值的有界回溯。 */
public final class PureRecipePlanner {
    private static final int MAX_REPORTED_MISSING = 64;
    // 小诊断直接复制：额外的延迟快照对象可能比省下的短数组更大。
    private static final int EAGER_FAILURE_STEP_LIMIT = 32;
    private static final int REACHABILITY_PRECHECK_MIN_CANDIDATES = 5;
    private static final int MAX_MATCHING_ITEM_INDEX_UNITS = 8_192;
    private static final int PARTIAL_CAPACITY_PROBE_WORK = 64;
    private static final int LARGE_ORDER_STEPS = 32;
    private static final DeterministicPlanReplay<Result> LAST_ORDER = new DeterministicPlanReplay<>(Result::rebase);

    private PureRecipePlanner() {}

    public static Result resolve(ImmutableRecipeGraph graph,
                                 Map<MaterialRef, ? extends Number> available,
                                 List<IngredientRef> roots, int maxSteps) {
        return resolve(graph, available, roots, maxSteps,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_STATES),
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_MEMOIZED_FAILURES));
    }

    /** 使用调用方固定的搜索预算、截止时间、强制与排除配方。 */
    public static Result resolveConfigured(
            ImmutableRecipeGraph graph,
            Map<MaterialRef, ? extends Number> available,
            List<IngredientRef> roots,
            int maxSteps,
            int maxSearchStates,
            int maxMemoizedFailures,
            long deadlineNanos,
            Map<ResourceLocation, ResourceLocation> forcedRecipes,
            PlanningPreferences preferences
    ) {
        return resolve(
                graph,
                available,
                roots,
                maxSteps,
                maxSearchStates,
                maxMemoizedFailures,
                deadlineNanos,
                System::nanoTime,
                Set.of(),
                forcedRecipes,
                preferences
        );
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                RSIntegrationConfig.serverInt(RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_MEMOIZED_FAILURES));
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                           List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                           int maxMemoizedFailures) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                maxMemoizedFailures, Long.MAX_VALUE);
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                maxMemoizedFailures, deadlineNanos, System::nanoTime);
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos,
                          LongSupplier nanoTime) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                maxMemoizedFailures, deadlineNanos, nanoTime, Set.of());
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos,
                          LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                maxMemoizedFailures, deadlineNanos, nanoTime, activeRootOutputs, Map.of());
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos,
                          LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                          Map<ResourceLocation, ResourceLocation> forcedRecipes) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates,
                maxMemoizedFailures, deadlineNanos, nanoTime, activeRootOutputs,
                forcedRecipes, PlanningPreferences.empty());
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos,
                          LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                          Map<ResourceLocation, ResourceLocation> forcedRecipes,
                          PlanningPreferences preferences) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates, maxMemoizedFailures,
                deadlineNanos, nanoTime, activeRootOutputs, forcedRecipes, preferences, true);
    }

    static Result resolve(ImmutableRecipeGraph graph,
                          Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                          int maxMemoizedFailures, long deadlineNanos,
                          LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                          Map<ResourceLocation, ResourceLocation> forcedRecipes,
                          PlanningPreferences preferences, boolean buildPartialPreview) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates, maxMemoizedFailures,
                deadlineNanos, nanoTime, activeRootOutputs, forcedRecipes, preferences, buildPartialPreview,
                Boolean.getBoolean("rsi.planning.wholeOrderStockRanking"));
    }

    static Result resolve(ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates, int maxMemoizedFailures,
                          long deadlineNanos, LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                          Map<ResourceLocation, ResourceLocation> forcedRecipes, PlanningPreferences preferences,
                          boolean buildPartialPreview, boolean wholeOrderStockRanking) {
        return resolve(graph, available, roots, maxSteps, maxSearchStates, maxMemoizedFailures, deadlineNanos,
                nanoTime, activeRootOutputs, forcedRecipes, preferences, buildPartialPreview, wholeOrderStockRanking,
                !Boolean.getBoolean("rsi.planning.disableDirectStockFirst"));
    }

    static Result resolve(ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available,
                          List<IngredientRef> roots, int maxSteps, int maxSearchStates, int maxMemoizedFailures,
                          long deadlineNanos, LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                          Map<ResourceLocation, ResourceLocation> forcedRecipes, PlanningPreferences preferences,
                          boolean buildPartialPreview, boolean wholeOrderStockRanking, boolean directStockFirst) {
        return resolveWithSourceStock(graph, available, roots, maxSteps, maxSearchStates, maxMemoizedFailures,
                deadlineNanos, nanoTime, activeRootOutputs, forcedRecipes, preferences, buildPartialPreview,
                wholeOrderStockRanking, directStockFirst, StockSnapshot.EMPTY);
    }

    public static Result resolveWithSourceStock(ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available,
            List<IngredientRef> roots, int maxSteps, int maxSearchStates, int maxMemoizedFailures, long deadlineNanos,
            Set<MaterialRef> activeRootOutputs, Map<ResourceLocation, ResourceLocation> forcedRecipes,
            PlanningPreferences preferences, boolean buildPartialPreview, StockSnapshot sources) {
        return resolveWithSourceStock(graph, available, roots, maxSteps, maxSearchStates, maxMemoizedFailures,
                deadlineNanos, System::nanoTime, activeRootOutputs, forcedRecipes, preferences, buildPartialPreview,
                Boolean.getBoolean("rsi.planning.wholeOrderStockRanking"),
                !Boolean.getBoolean("rsi.planning.disableDirectStockFirst"), sources);
    }

    private static Result resolveWithSourceStock(ImmutableRecipeGraph graph, Map<MaterialRef, ? extends Number> available,
            List<IngredientRef> roots, int maxSteps, int maxSearchStates, int maxMemoizedFailures, long deadlineNanos,
            LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs, Map<ResourceLocation, ResourceLocation> forcedRecipes,
            PlanningPreferences preferences, boolean buildPartialPreview, boolean wholeOrderStockRanking,
            boolean directStockFirst, StockSnapshot sources) {
        if (!hasPatternBoundaries(graph, roots) && sources.isEmpty() && forcedRecipes.isEmpty()
                && preferences != null && preferences.isEmpty()) {
            var replay = LAST_ORDER.tryReplay(graph, roots, activeRootOutputs, maxSteps,
                    maxSearchStates, available, deadlineNanos, nanoTime);
            if (replay != null) return replay;
        }
        return PlanningLookupCache.run(() -> resolveInScope(graph, available, roots,
                maxSteps, maxSearchStates, maxMemoizedFailures, deadlineNanos, nanoTime,
                activeRootOutputs, forcedRecipes, preferences, buildPartialPreview, wholeOrderStockRanking, directStockFirst,
                sources));
    }

    private static boolean hasPatternBoundaries(ImmutableRecipeGraph graph, List<IngredientRef> roots) {
        if (graph.hasPatternBoundaries()) return true;
        for (IngredientRef root : roots) if (root.patternBoundary() != null) return true;
        return false;
    }

    /** 明确要求新做的根，不从现货或扩展资源扣除数量。仅建立不可执行的委托请求。 */
    public static Result pendingFreshOutput(IngredientRef demand, Map<MaterialRef, Long> stock) {
        PatternBoundary boundary = Objects.requireNonNull(demand.patternBoundary(), "pattern boundary");
        var event = new PatternDemand(-1, 0, demand, boundary, demand.count());
        return new Result(Feasibility.UNKNOWN, List.of(), List.of(), stock, List.of(),
                Status.PATTERN_PENDING, 0, 0, 0, FailureReason.NONE,
                new MaterialFlow(List.of(demand), List.of(event), true, false, null));
    }

    private static Result resolveInScope(ImmutableRecipeGraph graph,
                                        Map<MaterialRef, ? extends Number> available,
                                        List<IngredientRef> roots, int maxSteps, int maxSearchStates,
                                        int maxMemoizedFailures, long deadlineNanos,
                                        LongSupplier nanoTime, Set<MaterialRef> activeRootOutputs,
                                        Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                        PlanningPreferences preferences, boolean buildPartialPreview,
                                        boolean wholeOrderStockRanking, boolean directStockFirst, StockSnapshot sources) {
        boolean patternAware = hasPatternBoundaries(graph, roots);
        List<IngredientRef> normalizedRoots = PureDemandNormalizer.mergeEquivalent(roots);
        Map<MaterialRef, Long> preciseAvailable = longAvailability(available);
        try {
            graph = DynamicRecipeStateClosure.bind(graph, preciseAvailable, normalizedRoots);
        } catch (DynamicRecipeStateClosure.LimitReached limit) {
            return new Result(Feasibility.UNKNOWN, List.of(), List.of(), preciseAvailable,
                    limit.timedOut ? Status.TIME_LIMIT : Status.SEARCH_LIMIT, 0, 0, 0);
        }
        Search search = new Search(graph, preciseAvailable, maxSteps, maxSearchStates,
                sources.isEmpty() && !patternAware ? maxMemoizedFailures : 0, deadlineNanos, nanoTime, activeRootOutputs,
                forcedRecipes, preferences, PurePlannerLimits.load(), wholeOrderStockRanking, directStockFirst,
                buildPartialPreview && !patternAware && normalizedRoots.size() > 1
                        && normalizedRoots.stream().noneMatch(root -> root.slotBinding() != null));
        search.patternAware = patternAware;
        List<Task> rootTasks = new ArrayList<>(normalizedRoots.size());
        for (int index = 0; index < normalizedRoots.size(); index++) {
            rootTasks.add(new DemandTask(normalizedRoots.get(index), -1, index));
        }
        rootTasks.sort(Comparator.comparing(task -> ((DemandTask) task).ingredient().role() == DemandRole.CATALYST));
        PersistentTaskQueue<Task> pending = PersistentTaskQueue.from(rootTasks);
        Search solution = null;
        Status status;
        IngredientRef provenMissing = null;
        try {
            if (!sources.isEmpty()) {
                search.sourceBudget = new FrozenMaterialBudget(sources, search::checkBudget);
            }
            if (!patternAware) {
                provenMissing = PureSupplyProof.findEarlyMissingRoot(graph, search.initialStock, normalizedRoots,
                        Math.min(maxSearchStates, search.limits.diagnosticMaxOperations()), search::checkBudget,
                        search.sourceBudget == null ? root -> false : search.sourceBudget::hasCandidate);
            }
            if (provenMissing == null && sources.isEmpty() && !patternAware) {
                search.terminalReverse = TerminalReverseRecipePolicy.forOrder(graph, normalizedRoots, activeRootOutputs);
                if (search.terminalReverse != null) {
                    search.compilationCache.restrictProducers(search.terminalReverse::rejects);
                }
                search.initialPreparation = search.compilationCache.prepare(search.stock,
                        normalizedRoots, activeRootOutputs, maxSteps, maxSearchStates, search::checkAggregationBudget,
                        true);
            }
            search.initialTasks = pending;
            DeterministicRecipePlanner.Plan aggregated = search.initialPreparation == null
                    ? null : search.initialPreparation.plan();
            if (aggregated != null) {
                List<PlannedStep> convertedSteps = convertSteps(aggregated.steps());
                List<FlowEvent> convertedFlow = convertFlow(aggregated, search::checkBudget);
                var result = new Result(Feasibility.FEASIBLE, convertedSteps, List.of(),
                        aggregated.remaining(), aggregateMagicCosts(graph, convertedSteps),
                        Status.SUCCESS, aggregated.expandedStates(), 0, 0, FailureReason.NONE,
                        new MaterialFlow(normalizedRoots, convertedFlow));
                if (convertedSteps.size() >= LARGE_ORDER_STEPS && forcedRecipes.isEmpty() && search.preferences.isEmpty()) {
                    LAST_ORDER.remember(graph, normalizedRoots, search.activeRootOutputs, maxSteps, maxSearchStates,
                            search.initialStock, result, search.compilationCache);
                }
                return result;
            }
            if (buildPartialPreview && search.initialPreparation != null
                    && search.initialPreparation.schedule().size() >= LARGE_ORDER_STEPS) {
                var shortage = DeterministicShortagePreview.tryBuild(graph, search.initialPreparation,
                        normalizedRoots, search.initialStock, search::checkBudget, PreviewDemand::new);
                if (shortage != null) {
                    var steps = convertSteps(shortage.steps());
                    var missing = shortage.missing();
                    return new Result(Feasibility.INFEASIBLE, steps,
                            missing.subList(0, Math.min(MAX_REPORTED_MISSING, missing.size())),
                            search.initialStock, aggregateMagicCosts(graph, steps), Status.UNRESOLVABLE,
                            search.initialPreparation.expandedStates(), 0, 0, FailureReason.MISSING_INPUTS,
                            null, new PreviewTrace(shortage.inputs(), shortage.roots(), normalizedRoots));
                }
            }
            if (provenMissing == null && !patternAware && sources.isEmpty() && normalizedRoots.size() > 1) {
                provenMissing = PureSupplyProof.findMissingRoot(graph, search.initialStock, normalizedRoots,
                        Math.min(maxSearchStates, search.limits.diagnosticMaxOperations()), search::checkBudget);
            }
            if (provenMissing != null) {
                search.deepestFailure = provenMissing;
                search.sawMissingInputFailure = true;
                status = Status.UNRESOLVABLE;
            } else {
                solution = search.solve(pending, normalizedRoots);
                if (solution == null && search.sourceBudget != null && search.provenShortage == null
                        && search.preferredCuts > 0 && !search.stepLimitReached) {
                    // 首选分支被截断且备选均失败。栈已完全回退，显式归零报价预算并沿用剩余总额度补搜。
                    search.sourceBudget.rollback(0);
                    search.retryPreferred = true;
                    search.preferredCuts = 0;
                    solution = search.solve(pending, normalizedRoots);
                }
                status = solution != null ? patternAware && solution.flow.stream().anyMatch(PatternDemand.class::isInstance)
                        ? Status.PATTERN_PENDING : Status.SUCCESS
                        : search.provenShortage != null ? Status.UNRESOLVABLE
                        : search.preferredCuts > 0 ? Status.SEARCH_LIMIT
                        : search.stepLimitReached ? Status.STEP_LIMIT : Status.UNRESOLVABLE;
            }
        } catch (SearchLimitException ignored) {
            status = Status.SEARCH_LIMIT;
        } catch (TimeLimitException ignored) {
            status = Status.TIME_LIMIT;
        }
        IngredientRef unresolved = search.deepestFailure != null
                ? search.deepestFailure : (roots.isEmpty() ? null : roots.get(0));
        List<IngredientRef> missing = unresolved == null
                || status != Status.UNRESOLVABLE && (status != Status.TIME_LIMIT || search.preferredCuts > 0
                        || !sources.isEmpty() || roots.stream().anyMatch(root -> root.slotBinding() != null))
                ? List.of() : List.of(unresolved);
        List<PlannedStep> resultSteps = switch (status) {
            case SUCCESS, PATTERN_PENDING -> solution.steps;
            case UNRESOLVABLE -> search.bestFailureSteps;
            case STEP_LIMIT, SEARCH_LIMIT, TIME_LIMIT -> List.of();
        };
        PreviewTrace previewTrace = null;
        boolean quotedDraft = search.sourceBudget != null && Feasibility.from(status) == Feasibility.UNKNOWN;
        boolean canPreview = sources.isEmpty()
                ? status == Status.UNRESOLVABLE || status == Status.TIME_LIMIT && search.preferredCuts == 0
                : quotedDraft || status == Status.UNRESOLVABLE && search.sawMissingInputFailure;
        if (!patternAware && buildPartialPreview && canPreview
                && !roots.isEmpty() && roots.stream().noneMatch(root -> root.slotBinding() != null)) {
            var diagnosticBudget = new DiagnosticBudget(search.limits.diagnosticMaxOperations());
            // 搜索已结束。复用报价索引，从原始余额重新分配整棵缺料树，不继承失败分支的占用。
            if (search.sourceBudget != null) search.sourceBudget.rollback(0);
            PartialPlanBuilder partialBuilder = new PartialPlanBuilder(
                    graph, preciseAvailable, maxSteps, activeRootOutputs,
                    status == Status.UNRESOLVABLE
                            ? () -> { search.checkBudget(); diagnosticBudget.run(); }
                            : diagnosticBudget,
                    forcedRecipes, preferences, search.limits, search.sourceBudget, quotedDraft);
            try {
                PartialTrace partial = partialBuilder.buildPreview(normalizedRoots);
                if (quotedDraft) {
                    // 仅用于只读展示。搜索未完成，不能把这条路线的缺口当成整单缺料。
                    resultSteps = partial.steps();
                    previewTrace = partial.trace();
                } else if (!partial.missing().isEmpty()
                        && (!sources.isEmpty() || partialBuilder.usedRestockBoundary || partialBuilder.mergedSteps
                        || partial.steps().size() >= resultSteps.size())) {
                    missing = previewMissing(partial.missing(), provenMissing);
                    resultSteps = partial.steps();
                    previewTrace = partial.trace();
                }
            } catch (TimeLimitException | DiagnosticLimitException limit) {
                // 仅在已证明缺料时保留中断前的报价；未展开的根不能充当缺料证明。
                if (!quotedDraft && (limit instanceof DiagnosticLimitException || search.sourceBudget != null)) {
                    PartialTrace partial = partialBuilder.snapshot();
                    if (partial.trace().hasExtensionAllocations()
                            || limit instanceof DiagnosticLimitException && !partial.missing().isEmpty()) {
                        if (!partial.missing().isEmpty() || provenMissing != null) {
                            missing = previewMissing(partial.missing(), provenMissing);
                        }
                        resultSteps = partial.steps();
                        previewTrace = partial.trace();
                    }
                }
            }
        }
        Map<MaterialRef, Long> resultStock = status == Status.SUCCESS
                ? solution.remainingAfterRootReturns() : search.initialStock;
        FailureReason failureReason = status == Status.UNRESOLVABLE
                ? search.sawMissingInputFailure
                        ? FailureReason.MISSING_INPUTS
                        : search.deepestFailureReason
                : FailureReason.NONE;
        CycleTrace cycleTrace = failureReason == FailureReason.CYCLE ? search.deepestCycleTrace : null;
        MaterialFlow draft = status == Status.SEARCH_LIMIT && search.captureDraft && previewTrace == null
                ? search.draftFlow(normalizedRoots) : null;
        // 部分预览若已覆盖失败诊断，不必再物化；否则直接发布已经冻结的不可变步骤。
        if (resultSteps instanceof FailureStepSnapshot<PlannedStep> snapshot) resultSteps = snapshot.freeze();
        return new Result(Feasibility.from(status), resultSteps, missing, resultStock,
                aggregateMagicCosts(graph, resultSteps), status,
                search.expandedStates, search.backtracks, search.memoHits,
                failureReason, solution != null
                        ? new MaterialFlow(normalizedRoots, solution.flow) : null, previewTrace, cycleTrace, draft);
    }

    public enum Status { SUCCESS, UNRESOLVABLE, STEP_LIMIT, SEARCH_LIMIT, TIME_LIMIT, PATTERN_PENDING }

    private static List<IngredientRef> previewMissing(List<IngredientRef> shortages, @Nullable IngredientRef proven) {
        if (proven == null || shortages.stream()
                .anyMatch(shortage -> shortage.alternatives().equals(proven.alternatives())
                        && shortage.role() == proven.role())) return shortages;
        var missing = new ArrayList<>(shortages);
        missing.add(proven);
        return List.copyOf(missing);
    }

    public enum Feasibility {
        FEASIBLE,
        INFEASIBLE,
        UNKNOWN;

        static Feasibility from(Status status) {
            return switch (status) {
                case SUCCESS -> FEASIBLE;
                case UNRESOLVABLE -> INFEASIBLE;
                case STEP_LIMIT, SEARCH_LIMIT, TIME_LIMIT, PATTERN_PENDING -> UNKNOWN;
            };
        }
    }

    /** 无法形成计划时区分普通缺料与不可增长的材料环。 */
    public enum FailureReason {
        NONE,
        MISSING_INPUTS,
        CYCLE
    }

    public record PlannedStep(ResourceLocation recipeId, long batches, MaterialRef demandedOutput) {
        public PlannedStep(ResourceLocation recipeId, long batches) {
            this(recipeId, batches, null);
        }
    }

    /** 仅保留成功分支的实际供料与生产顺序，不能从展示步骤重新猜测材料分配。 */
    public record MaterialFlow(List<IngredientRef> roots, List<FlowEvent> events,
                               boolean outputTarget, boolean additionalOutput,
                               @Nullable MaterialRef excludedInitialOutput) {
        public MaterialFlow(List<IngredientRef> roots, List<FlowEvent> events) {
            this(roots, events, false, false, null);
        }

        public MaterialFlow {
            roots = List.copyOf(roots);
            events = List.copyOf(events);
        }
    }

    public sealed interface FlowEvent permits MaterialUse, Production, PatternDemand {}

    /** 尚未交付的样板净需求，按原消费节点和端口保存；不是生产事件或初始库存。 */
    public record PatternDemand(int consumer, int port, IngredientRef demand, PatternBoundary boundary,
                                long amount) implements FlowEvent {
        public PatternDemand {
            Objects.requireNonNull(demand);
            Objects.requireNonNull(boundary);
            if (amount <= 0L || amount > demand.count()) throw new IllegalArgumentException("invalid pattern amount");
        }
    }

    public record MaterialUse(int consumer, int port, IngredientRef demand,
                              Map<MaterialRef, Long> materials, List<Share> sourceShares) implements FlowEvent {
        public MaterialUse(int consumer, int port, IngredientRef demand, Map<MaterialRef, Long> materials) {
            this(consumer, port, demand, materials, List.of());
        }

        public MaterialUse {
            materials = Map.copyOf(materials);
            sourceShares = List.copyOf(sourceShares);
        }
    }

    public record Production(int node, RecipeNode recipe, long batches,
                             MaterialRef output, @Nullable MaterialRef demandedOutput,
                             Map<Integer, FrozenInputTransition.Remainder> inputReturns)
            implements FlowEvent {
        public Production(int node, RecipeNode recipe, long batches,
                          MaterialRef output, @Nullable MaterialRef demandedOutput) {
            this(node, recipe, batches, output, demandedOutput, Map.of());
        }

        public Production {
            recipe = canonicalRecipe(recipe);
            inputReturns = Map.copyOf(inputReturns);
        }

        private static RecipeNode canonicalRecipe(RecipeNode recipe) {
            List<IngredientRef> inputs = PureDemandNormalizer.mergeEquivalent(recipe.inputs());
            if (inputs.equals(recipe.inputs())) return recipe;
            return recipe.withOutputAndInputs(recipe.output(), inputs);
        }
    }

    /** 触发材料循环的具体定位：受阻材料、涉及的步骤配方（从内层到外层）、以及按顺序排列的材料循环链（如 A → B → A）。 */
    public record CycleTrace(
            @Nullable MaterialRef blockedMaterial,
            List<ResourceLocation> involvedRecipes,
            List<MaterialRef> materialChain) {
        public CycleTrace {
            involvedRecipes = involvedRecipes == null ? List.of() : List.copyOf(involvedRecipes);
            materialChain = materialChain == null ? List.of() : List.copyOf(materialChain);
        }
    }

    public record Result(Feasibility feasibility, List<PlannedStep> steps,
                         List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                         List<MagicResourceCost> magicCosts,
                         Status status, int expandedStates, int backtracks, int memoHits,
                         FailureReason failureReason, @Nullable MaterialFlow materialFlow,
                         @Nullable PreviewTrace previewTrace, @Nullable CycleTrace cycleTrace,
                         @Nullable MaterialFlow draftFlow) {
        public Result(Feasibility feasibility, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                      List<MagicResourceCost> magicCosts, Status status, int expandedStates, int backtracks,
                      int memoHits, FailureReason failureReason, @Nullable MaterialFlow materialFlow,
                      @Nullable PreviewTrace previewTrace, @Nullable CycleTrace cycleTrace) {
            this(feasibility, steps, missing, remaining, magicCosts, status, expandedStates, backtracks,
                    memoHits, failureReason, materialFlow, previewTrace, cycleTrace, null);
        }
        public Result(Feasibility feasibility, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                      List<MagicResourceCost> magicCosts, Status status, int expandedStates, int backtracks,
                      int memoHits, FailureReason failureReason, @Nullable MaterialFlow materialFlow,
                      @Nullable PreviewTrace previewTrace) {
            this(feasibility, steps, missing, remaining, magicCosts, status, expandedStates, backtracks,
                    memoHits, failureReason, materialFlow, previewTrace, null);
        }
        public Result(Feasibility feasibility, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                      List<MagicResourceCost> magicCosts, Status status, int expandedStates, int backtracks,
                      int memoHits, FailureReason failureReason, @Nullable MaterialFlow materialFlow) {
            this(feasibility, steps, missing, remaining, magicCosts, status, expandedStates, backtracks,
                    memoHits, failureReason, materialFlow, null, null);
        }
        public Result(Feasibility feasibility, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                      List<MagicResourceCost> magicCosts,
                      Status status, int expandedStates, int backtracks, int memoHits,
                      FailureReason failureReason) {
            this(feasibility, steps, missing, remaining, magicCosts, status,
                    expandedStates, backtracks, memoHits, failureReason, null);
        }

        public Result(boolean feasible, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining) {
            this(feasible ? Feasibility.FEASIBLE : Feasibility.INFEASIBLE,
                    steps, missing, remaining, List.of(),
                    feasible ? Status.SUCCESS : Status.UNRESOLVABLE, 0, 0, 0,
                    feasible ? FailureReason.NONE : FailureReason.MISSING_INPUTS);
        }

        public Result(Feasibility feasibility, List<PlannedStep> steps,
                      List<IngredientRef> missing, Map<MaterialRef, Long> remaining,
                      Status status, int expandedStates, int backtracks, int memoHits) {
            this(feasibility, steps, missing, remaining, List.of(), status,
                    expandedStates, backtracks, memoHits,
                    feasibility == Feasibility.INFEASIBLE
                            ? FailureReason.MISSING_INPUTS : FailureReason.NONE);
        }

        public boolean feasible() {
            return feasibility == Feasibility.FEASIBLE;
        }

        public boolean hasPendingPatterns() {
            return status == Status.PATTERN_PENDING;
        }

        public List<PatternDemand> pendingPatterns() {
            if (!hasPendingPatterns() || materialFlow == null) return List.of();
            return materialFlow.events().stream().filter(PatternDemand.class::isInstance)
                    .map(PatternDemand.class::cast).toList();
        }

        @Nullable
        private Result rebase(Map<MaterialRef, Long> stock) {
            if (!(remaining instanceof StockViews.DeltaStockMap delta)) return null;
            return new Result(feasibility, steps, missing, delta.withVerifiedBase(stock), magicCosts,
                    status, expandedStates, backtracks, memoHits, failureReason, materialFlow);
        }

        Result withOutputTarget() {
            return withOutputTarget(false);
        }

        Result withAdditionalOutputTarget() {
            return withOutputTarget(true);
        }

        Result withFreshOutputTarget(MaterialRef material) {
            if (materialFlow == null) return withOutputTarget();
            return new Result(feasibility, steps, missing, remaining, magicCosts, status,
                    expandedStates, backtracks, memoHits, failureReason,
                    new MaterialFlow(materialFlow.roots(), materialFlow.events(), true, false, material),
                    previewTrace, cycleTrace);
        }

        private Result withOutputTarget(boolean additionalOutput) {
            if (draftFlow != null) {
                // 产物导向的草稿没有可与终端输入对齐的槽位。
                return new Result(feasibility, steps, missing, remaining, magicCosts, status,
                        expandedStates, backtracks, memoHits, failureReason, materialFlow, previewTrace, cycleTrace);
            }
            if (previewTrace != null && previewTrace.roots() != null) {
                // 这里的根是最终产物，不是终端配方的输入。保留各步骤自己的证据。
                return new Result(feasibility, steps, missing, remaining, magicCosts, status,
                        expandedStates, backtracks, memoHits, failureReason, materialFlow,
                        new PreviewTrace(previewTrace.inputs(), null, List.of()), cycleTrace);
            }
            if (materialFlow == null || materialFlow.outputTarget()
                    && materialFlow.additionalOutput() == additionalOutput) return this;
            return new Result(feasibility, steps, missing, remaining, magicCosts, status,
                    expandedStates, backtracks, memoHits, failureReason,
                    new MaterialFlow(materialFlow.roots(), materialFlow.events(), true, additionalOutput, null),
                    previewTrace, cycleTrace);
        }

        public Result {
            steps = List.copyOf(steps);
            missing = List.copyOf(missing);
            remaining = remaining instanceof StockViews.FrozenStockMap ? remaining : Map.copyOf(remaining);
            magicCosts = MagicResourceCost.merge(magicCosts);
            if (status == null || feasibility == null || feasibility != Feasibility.from(status)) {
                throw new IllegalArgumentException("inconsistent pure-plan status");
            }
            if (failureReason == null) failureReason = FailureReason.NONE;
        }
    }

    private static List<MagicResourceCost> aggregateMagicCosts(
            ImmutableRecipeGraph graph, List<PlannedStep> steps) {
        if (steps.isEmpty()) return List.of();
        List<MagicResourceCost> costs = new ArrayList<>();
        for (PlannedStep step : steps) {
            RecipeNode node = graph.recipesById().get(step.recipeId());
            if (node == null) continue;
            for (MagicResourceCost cost : node.magicCosts()) {
                long total = cost.totalFor(Math.max(1L, step.batches()));
                if (total <= 0L) continue;
                costs.add(new MagicResourceCost(cost.kind(), total));
            }
        }
        return MagicResourceCost.merge(costs);
    }

    private static long scaledInputCount(IngredientRef input, long batches) {
        if (input.role() == DemandRole.CATALYST) return input.count();
        if (batches <= 0L || input.count() <= 0L) return 0L;
        return input.count() > Long.MAX_VALUE / batches
                ? Long.MAX_VALUE : input.count() * batches;
    }

    private static long saturatedAdd(long left, long right) {
        if (right <= 0L) return left;
        return left > Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
    }

    /** 正式搜索和缺料展开使用相同的报价排序。仅调整尝试顺序，不据此认定路线可执行。 */
    private static double quotedCoverage(ImmutableRecipeGraph graph, RecipeNode recipe,
                                         List<IngredientRef> inputs, long batches,
                                         ToLongFunction<IngredientRef> physical,
                                         FrozenMaterialBudget quotes, Runnable checkpoint) {
        double required = 0, covered = 0;
        for (var input : inputs) {
            checkpoint.run();
            if (input.role() == DemandRole.CATALYST) continue;
            long quantity = scaledInputCount(input, batches);
            long available = Math.min(quantity, physical.applyAsLong(input));
            available += quotes.coverage(input, quantity - available, checkpoint);
            // 缺少压缩块且它只能由当前产物合成时，先尝试正向路线。保留拆解候选供回溯。
            if (available == 0 && input.alternatives().size() == 1 && input.transition() == null) {
                var material = input.alternatives().get(0);
                var producers = graph.recipesByOutput().getOrDefault(material, List.of());
                if (!producers.isEmpty() && !SelfAmplifyingRecipePolicy.hasForwardProducer(producers, recipe.output())
                        && graph.coProductsByItem().getOrDefault(material.itemId(), Set.of()).isEmpty()) return -1;
            }
            required += quantity;
            covered += available;
        }
        return required == 0 ? 1 : covered / required;
    }

    private static Map<MaterialRef, Long> longAvailability(
            Map<MaterialRef, ? extends Number> available) {
        if (available instanceof StockViews.FrozenStockMap frozen) return frozen;
        if (available.size() <= 512) {
            Map<MaterialRef, Long> precise = new LinkedHashMap<>(Math.max(4, available.size() * 4 / 3 + 1));
            available.forEach((material, count) -> {
                long value = count == null ? 0L : Math.max(0L, count.longValue());
                precise.put(material, value);
            });
            return precise;
        }
        return new StockViews.LazyLongStockView(available);
    }

    private static boolean isSingleExactPlain(IngredientRef ingredient) {
        if (ingredient.alternatives().size() != 1 || ingredient.mixedModes()
                || ingredient.nbtMatchMode() != NbtMatchMode.EXACT
                || ingredient.transition() != null) return false;
        MaterialRef m = ingredient.alternatives().get(0);
        return m.nbt().isEmpty() && !m.runtimeNbt() && !m.constrainedNbt()
                && !ImmutableRecipeGraphProjector.isVanillaPotionId(m.itemId());
    }

    /** 同一标签族的联产物共同计入增益，避免把真正增产的配方误判成转换环。 */
    private static long familyOutputCount(RecipeNode recipe, List<MaterialRef> family, long batches) {
        long count = 0L;
        for (var output : recipe.guaranteedOutputs().entrySet()) {
            if (family.contains(output.getKey())) count = saturatedAdd(count, output.getValue());
        }
        return count > Long.MAX_VALUE / batches ? Long.MAX_VALUE : count * batches;
    }

    private static CandidateCycleRelation cycleRelation(
            RecipeNode candidate, Set<MaterialRef> ancestors) {
        if (ancestors.isEmpty()) return CandidateCycleRelation.NONE;
        boolean consumesOnlyAncestor = false;
        List<AncestorInput> touched = null;
        for (int i = 0; i < candidate.inputs().size(); i++) {
            IngredientRef input = candidate.inputs().get(i);
            if (input.role() == DemandRole.CATALYST || input.alternatives().isEmpty()) continue;
            MaterialRef first = input.alternatives().get(0);
            if (!ancestors.contains(first)) continue;
            boolean hasOutsideAlternative = false;
            for (int j = 1; j < input.alternatives().size(); j++) {
                if (!ancestors.contains(input.alternatives().get(j))) {
                    hasOutsideAlternative = true;
                    break;
                }
            }
            if (!hasOutsideAlternative) consumesOnlyAncestor = true;
            // 标签候选是 OR；只有整个槽位必然消耗同一祖先时，才能用该数量证明零增益环。
            // 即使多个候选都在祖先集合里，也不能把槽位总量分别算给每一种候选。
            if (SelfAmplifyingRecipePolicy.isSelfInput(input, first)) {
                if (touched == null) touched = new ArrayList<>();
                touched.add(new AncestorInput(first, input.count()));
            }
        }
        if (touched == null && !consumesOnlyAncestor) return CandidateCycleRelation.NONE;
        return new CandidateCycleRelation(consumesOnlyAncestor, touched == null ? List.of() : touched);
    }

    private sealed interface Task permits DemandTask, CompleteRecipeTask {}
    private record DemandTask(IngredientRef ingredient, int consumer, int port,
                              boolean supplyOnly, boolean allowAggregation, int deferredAtFlow) implements Task {
        private DemandTask(IngredientRef ingredient, int consumer, int port,
                           boolean supplyOnly, boolean allowAggregation) {
            this(ingredient, consumer, port, supplyOnly, allowAggregation, -1);
        }

        private DemandTask(IngredientRef ingredient, int consumer, int port) {
            this(ingredient, consumer, port, false, true);
        }

        // 端口、聚合权限与延后标记均属于待办状态，不能在失败键中省略。
        @Override public boolean equals(Object other) {
            return other instanceof DemandTask task && supplyOnly == task.supplyOnly
                    && consumer == task.consumer && port == task.port && allowAggregation == task.allowAggregation
                    && deferredAtFlow == task.deferredAtFlow
                    && ingredient.equals(task.ingredient);
        }

        @Override public int hashCode() { return Objects.hash(ingredient, consumer, port, supplyOnly, allowAggregation, deferredAtFlow); }
    }
    private record CompleteRecipeTask(MaterialRef output, long outputCount, long consumeCount,
                                      ResourceLocation recipeId, long batches,
                                      MaterialRef resolvingMaterial, int node, RecipeNode recipe,
                                      DemandTask demand) implements Task {
        @Override public boolean equals(Object other) {
            return other instanceof CompleteRecipeTask task
                    && outputCount == task.outputCount && consumeCount == task.consumeCount
                    && batches == task.batches && output.equals(task.output)
                    && recipeId.equals(task.recipeId)
                    && node == task.node && recipe.equals(task.recipe)
                    && resolvingMaterial.equals(task.resolvingMaterial)
                    && Objects.equals(demand, task.demand);
        }

        @Override public int hashCode() {
            return Objects.hash(output, outputCount, consumeCount, recipeId, batches, resolvingMaterial, node, recipe, demand);
        }
    }
    /** 按元素引用身份判等的输入列表键：RecipeNode 构造时 List.copyOf 会产生新列表外壳，但元素对象共享。 */
    private static final class InputListIdentity {
        private final List<IngredientRef> list;
        private final int hash;

        private InputListIdentity(List<IngredientRef> list) {
            this.list = list;
            int h = 1;
            for (int i = 0, n = list.size(); i < n; i++) {
                h = 31 * h + System.identityHashCode(list.get(i));
            }
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof InputListIdentity that) || hash != that.hash) return false;
            List<IngredientRef> a = this.list;
            List<IngredientRef> b = that.list;
            int n = a.size();
            if (n != b.size()) return false;
            for (int i = 0; i < n; i++) {
                if (a.get(i) != b.get(i)) return false;
            }
            return true;
        }
    }

    private record CandidateLookup(MaterialRef material, NbtMatchMode mode) {}
    /** 被提前处理的是队列中的这一次需求，不是所有值相同的需求。 */
    private record QueueRef(PersistentTaskQueue<Task> queue) {
        @Override public boolean equals(Object other) {
            return other instanceof QueueRef ref && queue == ref.queue;
        }
        @Override public int hashCode() { return System.identityHashCode(queue); }
    }
    private record AncestorInput(MaterialRef material, long count) {}
    private record CandidateCycleRelation(boolean consumesOnlyAncestor,
                                          List<AncestorInput> ancestorInputs) {
        private static final CandidateCycleRelation NONE = new CandidateCycleRelation(false, List.of());

        private CandidateCycleRelation {
            ancestorInputs = List.copyOf(ancestorInputs);
        }
    }
    private record FailureKey(PersistentTaskQueue<Task> pending, StateMap<MaterialRef, Long> stockChanges,
                              StateMap<MaterialRef, Boolean> resolving, StateMap<QueueRef, Boolean> advanced,
                              StateMap<Integer, Map<Integer, FrozenInputTransition.Remainder>> transitionReturns,
                              int stepCount, int flowCount) {}

    /** 压缩哈希前缀树：快照仅保留根，更新只复制路径；碰撞仍逐键比较，绝不靠指纹判等。 */
    static final class StateMap<K, V> {
        private final StateNode<K, V> root;
        private StateMap(StateNode<K, V> root) { this.root = root; }
        static <K, V> StateMap<K, V> empty() { return new StateMap<>(null); }
        int size() { return root == null ? 0 : root.size; }
        boolean containsKey(K key) { return get(key) != null; }
        V get(Object key) {
            int hash = key.hashCode();
            StateNode<K, V> node = root;
            while (node != null && node.bit >= 0) node = (hash & (1 << node.bit)) == 0 ? node.left : node.right;
            if (node != null && node.keyHash == hash) {
                for (var entry : node.entries) if (entry.getKey().equals(key)) return entry.getValue();
            }
            return null;
        }
        StateMap<K, V> with(K key, V value) {
            StateNode<K, V> changed = update(root, key, value, key.hashCode());
            return changed == root ? this : new StateMap<>(changed);
        }
        private static <K, V> StateNode<K, V> update(StateNode<K, V> node, K key, V value, int hash) {
            if (node == null) return value == null ? null : new StateNode<>(hash, List.of(Map.entry(key, value)));
            int divergence = 31 - Integer.numberOfLeadingZeros(hash ^ node.keyHash);
            if (divergence > node.bit) {
                if (value == null) return node;
                StateNode<K, V> leaf = new StateNode<>(hash, List.of(Map.entry(key, value)));
                return (hash & (1 << divergence)) == 0
                        ? new StateNode<>(divergence, leaf, node) : new StateNode<>(divergence, node, leaf);
            }
            if (node.bit < 0) {
                int found = -1;
                for (int i = 0; i < node.entries.size(); i++) if (node.entries.get(i).getKey().equals(key)) { found = i; break; }
                if (found < 0 && value == null || found >= 0 && Objects.equals(node.entries.get(found).getValue(), value)) return node;
                List<Map.Entry<K, V>> entries = new ArrayList<>(node.entries);
                if (found >= 0) entries.remove(found);
                if (value != null) entries.add(Map.entry(key, value));
                return entries.isEmpty() ? null : new StateNode<>(hash, List.copyOf(entries));
            }
            boolean left = (hash & (1 << node.bit)) == 0;
            StateNode<K, V> old = left ? node.left : node.right;
            StateNode<K, V> changed = update(old, key, value, hash);
            if (changed == old) return node;
            if (changed == null) return left ? node.right : node.left;
            return left ? new StateNode<>(node.bit, changed, node.right) : new StateNode<>(node.bit, node.left, changed);
        }
        @Override public int hashCode() { return root == null ? 0 : root.entryHash; }
        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof StateMap<?, ?> map) || size() != map.size() || hashCode() != map.hashCode()) return false;
            if (root == map.root) return true;
            if (root == null) return true;
            ArrayDeque<StateNode<K, V>> pending = new ArrayDeque<>();
            pending.push(root);
            while (!pending.isEmpty()) {
                StateNode<K, V> node = pending.pop();
                if (node.bit >= 0) { pending.push(node.left); pending.push(node.right); }
                else for (var entry : node.entries) if (!entry.getValue().equals(map.get(entry.getKey()))) return false;
            }
            return true;
        }
    }

    private static final class StateNode<K, V> {
        private final int bit, keyHash, size, entryHash;
        private final StateNode<K, V> left, right;
        private final List<Map.Entry<K, V>> entries;
        private StateNode(int keyHash, List<Map.Entry<K, V>> entries) {
            this.bit = -1;
            this.keyHash = keyHash;
            this.entries = entries;
            this.left = this.right = null;
            this.size = entries.size();
            int hash = 0;
            for (var entry : entries) hash += entry.hashCode();
            this.entryHash = hash;
        }
        private StateNode(int bit, StateNode<K, V> left, StateNode<K, V> right) {
            this.bit = bit;
            this.keyHash = left.keyHash;
            this.entries = null;
            this.left = left;
            this.right = right;
            this.size = left.size + right.size;
            this.entryHash = left.entryHash + right.entryHash;
        }
    }

    private enum DemandPhase { MATCHING_STOCK, SINGLE_STOCK, COMBINED_STOCK, QUOTED_STOCK, PRODUCTION }

    private static final class Search {
        private static final int PREFERRED_BRANCH_BUDGET_DIVISOR = 8;
        private static final int ROUTE_PROBE_BACKTRACKS = 64;
        private boolean triedQuotedRoute;
        private boolean fixedSchedule;
        private final ImmutableRecipeGraph graph;
        private final Map<MaterialRef, Long> initialStock;
        private final Map<MaterialRef, Long> stock;
        private final boolean lazyStockIndex;
        private boolean stockByItemReady;
        @Nullable
        private Map<ResourceLocation, List<MaterialRef>> dynamicAddedByItem;
        // 初始库存对一次搜索固定；失败键只需记录变化，零表示已耗尽的初始材料。
        private StateMap<MaterialRef, Long> stockChanges = StateMap.empty();
        private StateMap<MaterialRef, Boolean> resolvingState = StateMap.empty();
        private final DeterministicRecipePlanner.CompilationCache compilationCache;
        @Nullable private FrozenMaterialBudget sourceBudget;
        @Nullable private Map<MaterialRef, Long> proofStock;
        private DeterministicRecipePlanner.Prepared initialPreparation;
        private PersistentTaskQueue<Task> initialTasks;
        private int aggregationWork;
        private int routeProbeWork;
        private final int maxSteps;
        private final int maxSearchStates;
        private final int maxMemoizedFailures;
        private final long deadlineNanos;
        private final LongSupplier nanoTime;
        private final Map<ResourceLocation, ResourceLocation> forcedRecipes;
        private final PlanningPreferences preferences;
        private final PurePlannerLimits limits;
        private final boolean wholeOrderStockRanking;
        private final boolean directStockFirst;
        private final MaterialVariantPreferences.Snapshot variantPreferences;
        private final Map<ResourceLocation, List<MaterialRef>> stockByItem = new HashMap<>();
        private final Map<MaterialRef, Integer> stockVariantOrder = new HashMap<>();
        private final Map<MatchKey, StockMatch> stockMatches = new HashMap<>();
        private final Map<MaterialRef, Set<StockMatch>> stockMatchFamilies = new HashMap<>();
        private int stockMatchUnits;
        // 只缓存静态物品分类；库存数量和新产生的 NBT 变体仍实时读取。
        private final Map<List<MaterialRef>, List<ResourceLocation>> matchingItemIndexes =
                new IdentityHashMap<>();
        private int matchingItemIndexUnits;
        private final List<PlannedStep> steps = new ArrayList<>();
        private final List<FlowEvent> flow = new ArrayList<>();
        private final boolean captureDraft;
        private boolean patternAware;
        private List<FlowEvent> bestDraft = List.of();
        private int nextFlowNode;
        private final Set<MaterialRef> resolving = new HashSet<>();
        private final Set<MaterialRef> activeRootOutputs;
        private final Set<FailureKey> failedStates = new HashSet<>();
        private SeededReachability reachability;
        private final Map<List<MaterialRef>, BroadFamilyAnalysis> broadFamilyAnalyses =
                new HashMap<>();
        /** 依赖深度下界只用于稳定排序，让直接拆解优先；可行性仍由主搜索决定。 */
        private final Map<MaterialRef, Integer> producerDepthCache = new HashMap<>();
        private final Set<MaterialRef> producerDepthVisiting = new HashSet<>();
        private final Map<CandidateLookup, List<RecipeNode>> candidateCache = new HashMap<>();
        private StateMap<Integer, Map<Integer, FrozenInputTransition.Remainder>> transitionReturns = StateMap.empty();
        private final Map<Integer, Map<Integer, Map<MaterialRef, Long>>> catalystLoans = new HashMap<>();

        private boolean hasPendingRecipeCatalystLoans() {
            // 根催化剂（consumer == -1）只在整单求解成功后统一归还，搜索期内不会回流库存，状态已完整体现在 stockChanges 中。
            return catalystLoans.size() > (catalystLoans.containsKey(-1) ? 1 : 0);
        }

        private Map<MaterialRef, Long> remainingAfterRootReturns() {
            var loans = catalystLoans.get(-1);
            if (stock instanceof StockViews.MutableOverlayStock overlay) {
                if (loans == null) return overlay.freeze();
                Map<MaterialRef, Long> merged = new HashMap<>(overlay.edits());
                loans.values().forEach(port -> port.forEach((material, amount) -> {
                    long current = stock.getOrDefault(material, 0L);
                    merged.put(material, Math.addExact(current, amount));
                }));
                return StockViews.DeltaStockMap.of(overlay.base(), merged);
            }
            if (loans == null) return stock;
            Map<MaterialRef, Long> remaining = new HashMap<>(stock);
            loans.values().forEach(port -> port.forEach(
                    (material, amount) -> remaining.merge(material, amount, Math::addExact)));
            return remaining;
        }
        private final Map<List<IngredientRef>, List<IngredientRef>> normalizedInputByList =
                new IdentityHashMap<>();
        private final Map<InputListIdentity, List<IngredientRef>> normalizedInputCache =
                new HashMap<>();
        private static final long FAMILY_COST_UNKNOWN = Long.MAX_VALUE / 4L;
        private int expandedStates;
        private int backtracks;
        private int memoHits;
        private SearchFrame preferredBranch;
        private int preferredCuts;
        private boolean retryPreferred;
        private IngredientRef deepestFailure;
        private IngredientRef provenShortage;
        private TerminalReverseRecipePolicy terminalReverse;
        private boolean splitProofChecked;
        private int bestFailureDepth = -1;
        private int bestFailureStepCount = -1;
        private List<PlannedStep> bestFailureSteps = List.of();
        private FailureReason deepestFailureReason = FailureReason.MISSING_INPUTS;
        @Nullable
        private CycleTrace deepestCycleTrace;
        private long cycleFailures;
        private boolean sawMissingInputFailure;
        private boolean stepLimitReached;
        private PersistentTaskQueue<Task> indexedPending = PersistentTaskQueue.empty();
        private final Map<MaterialRef, BigInteger> pendingDemands = new HashMap<>();
        private int pendingRecipeCount;
        private final Map<Integer, PersistentTaskQueue<Task>> pendingPositions = new HashMap<>();
        private StateMap<QueueRef, Boolean> advancedDemands = StateMap.empty();
        private final Map<IngredientRef, Set<MaterialRef>> coProductSummaries = new HashMap<>();
        private final Map<MaterialRef, NavigableMap<Integer, PersistentTaskQueue<Task>>> coProductDemands = new HashMap<>();
        private final Map<QueueRef, Set<MaterialRef>> coProductRegistrations = new HashMap<>();
        private final NavigableMap<Integer, PersistentTaskQueue<Task>> unindexedCoProductDemands = new TreeMap<>();
        private boolean coProductIndexReady;
        private int coProductUnits;
        private int coProductRegistrationUnits;

        private Search(ImmutableRecipeGraph graph, Map<MaterialRef, Long> available,
                       int maxSteps, int maxSearchStates, int maxMemoizedFailures,
                       long deadlineNanos, LongSupplier nanoTime,
                       Set<MaterialRef> activeRootOutputs,
                       Map<ResourceLocation, ResourceLocation> forcedRecipes,
                       PlanningPreferences preferences, PurePlannerLimits limits, boolean wholeOrderStockRanking,
                       boolean directStockFirst, boolean captureDraft) {
            this.graph = graph;
            this.limits = limits;
            this.wholeOrderStockRanking = wholeOrderStockRanking;
            this.directStockFirst = directStockFirst;
            this.captureDraft = captureDraft;
            // 大规模库存使用零拷贝覆盖层，仅按需建立或查询目标相关物品的变体索引。
            boolean useLazyOverlay = StockViews.estimatedSize(available) > 512;
            if (useLazyOverlay) {
                this.lazyStockIndex = true;
                this.stockByItemReady = false;
                this.initialStock = available instanceof StockViews.FrozenStockMap
                        ? available : StockViews.DeltaStockMap.of(available, Map.of());
                this.stock = new StockViews.MutableOverlayStock(this.initialStock);
            } else {
                this.lazyStockIndex = false;
                this.stockByItemReady = true;
                this.stock = new HashMap<>(Math.max(4, available.size() * 4 / 3 + 1));
                available.forEach((material, count) -> {
                    if (count != null && count > 0) {
                        this.stock.put(material, count);
                        List<MaterialRef> variants = stockByItem.computeIfAbsent(material.itemId(), ignored -> new ArrayList<>(1));
                        stockVariantOrder.put(material, variants.size());
                        variants.add(material);
                    }
                });
                this.initialStock = Map.copyOf(this.stock);
            }
            this.activeRootOutputs = Set.copyOf(activeRootOutputs);
            resolving.addAll(activeRootOutputs);
            if (maxMemoizedFailures > 0) {
                for (MaterialRef material : activeRootOutputs) resolvingState = resolvingState.with(material, true);
            }
            this.maxSteps = Math.max(1, maxSteps);
            this.maxSearchStates = Math.max(1, maxSearchStates);
            this.maxMemoizedFailures = Math.max(0, maxMemoizedFailures);
            this.deadlineNanos = deadlineNanos;
            this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
            this.forcedRecipes = Map.copyOf(forcedRecipes);
            this.preferences = preferences == null
                    ? PlanningPreferences.empty() : preferences;
            this.compilationCache = new DeterministicRecipePlanner.CompilationCache(
                    graph, this.forcedRecipes, this.preferences, this.maxSearchStates);
            this.compilationCache.trackStock(stock);
            this.variantPreferences = MaterialVariantPreferences.snapshot();

        }

        /** 每一帧只保存游标和本分支的撤销点，任务数量不再消耗 Java 调用栈。 */
        @Nullable
        private Search solve(PersistentTaskQueue<Task> pending, List<IngredientRef> roots) {
            ArrayDeque<SearchFrame> frames = new ArrayDeque<>();
            boolean quantityProofChecked = retryPreferred || fixedSchedule;
            while (true) {
                checkBudget();
                if (!patternAware && sourceBudget != null && !fixedSchedule && !triedQuotedRoute
                        && backtracks >= ROUTE_PROBE_BACKTRACKS) {
                    triedQuotedRoute = true;
                    Search solved = tryQuotedRoute(roots);
                    if (solved != null) return solved;
                }
                try {
                    if (pending != null) {
                        while (!pending.isEmpty() && advancedDemands.containsKey(new QueueRef(pending))) {
                            checkBudget();
                            pending = pending.tail();
                        }
                        chargeSearchState();
                        if (pending.isEmpty()) return this;
                        SearchFrame frame = new SearchFrame(pending);
                        if (frame.key != null && failedStates.contains(frame.key)) {
                            memoHits++;
                        } else {
                            frames.push(frame);
                        }
                    }
                    if (frames.isEmpty()) return null;
                    SearchFrame frame = frames.peek();
                    checkPreferredBudget();
                    frame.rollback();
                    indexPending(frame.rest);
                    checkPreferredBudget();
                    pending = frame.next(roots);
                    if (provenShortage != null) return null;
                    checkPreferredBudget();
                    if (pending == null) {
                        if (frame.key != null && frame.preferredCutMark == preferredCuts
                                && failedStates.size() < maxMemoizedFailures) {
                            failedStates.add(frame.key);
                        }
                        frames.pop();
                        if (!patternAware && !quantityProofChecked && !frames.isEmpty()) {
                            quantityProofChecked = true;
                            // 首次失败后才展开报价上界，直接供齐的请求无需额外扫描整份知识库。
                            int work = Math.min(maxSearchStates, limits.diagnosticMaxOperations());
                            var supply = proofStock();
                            var missing = sourceBudget != null && roots.size() > 1
                                    ? PureSupplyProof.findMissingRoot(graph, supply, roots, work, this::checkBudget)
                                    : null;
                            if (missing == null) {
                                missing = PureSupplyProof.findQuantityShortage(graph, supply, roots, work, this::checkBudget);
                            }
                            if (missing != null) {
                                recordProvenShortage(missing);
                                return null;
                            }
                        }
                    }
                } catch (PreferredBranchLimit ignored) {
                    SearchFrame abandoned = preferredBranch;
                    preferredBranch = abandoned.enclosingPreferredBranch;
                    preferredCuts++;
                    while (frames.peek() != abandoned) {
                        frames.pop().rollback();
                    }
                    abandoned.skipPreferredBranch();
                    pending = null;
                }
            }
        }

        /**
         * 大量回溯时，先按候选的生产顺序试一次固定路线。只借用配方 ID 和批数；
         * 每个端口都由独立的正式搜索重新取料、记账和归还催化剂，不接受展示图中的分配。
         */
        @Nullable
        private Search tryQuotedRoute(List<IngredientRef> roots) {
            int allowance = Math.min(limits.diagnosticMaxOperations(), (maxSearchStates - expandedStates) / 4);
            if (allowance <= roots.size() || roots.stream().anyMatch(root -> !simpleRouteInput(root))) return null;
            Search trial = new Search(graph, initialStock, maxSteps, allowance, 0, deadlineNanos, nanoTime,
                    activeRootOutputs, forcedRecipes, preferences, limits, false, false, false);
            trial.fixedSchedule = true;
            trial.sourceBudget = new FrozenMaterialBudget(sourceBudget);
            try {
                var builder = new PartialPlanBuilder(graph, initialStock, maxSteps, activeRootOutputs,
                        trial::chargeSlotWork, forcedRecipes, preferences, limits, trial.sourceBudget, false);
                var candidate = builder.build(roots);
                if (!candidate.missing().isEmpty() || candidate.steps().isEmpty()
                        || candidate.steps().size() > maxSteps) return null;
                trial.sourceBudget.rollback(0);
                var schedule = trial.fixedTasks(candidate.steps(), roots);
                return schedule == null ? null : trial.solve(schedule, roots);
            } catch (SearchLimitException exhausted) {
                return null;
            } finally {
                int spent = Math.min(allowance, trial.expandedStates);
                expandedStates += spent;
                // 全局探测计入总状态上限，但需平移当前嵌套首选分支的局部预算终点，避免恢复后立即误截断。
                for (SearchFrame frame = preferredBranch; frame != null; frame = frame.enclosingPreferredBranch) {
                    frame.preferredWorkEnd += spent;
                }
                backtracks += trial.backtracks;
            }
        }

        private static boolean simpleRouteInput(IngredientRef input) {
            return input.slotBinding() == null && input.transition() == null && input.patternBoundary() == null
                    && (input.role() == DemandRole.CONSUMED || input.role() == DemandRole.CATALYST);
        }

        @Nullable
        private PersistentTaskQueue<Task> fixedTasks(List<PlannedStep> order, List<IngredientRef> roots) {
            List<Task> tasks = new ArrayList<>();
            for (var step : order) {
                chargeSlotWork();
                var recipe = graph.recipesById().get(step.recipeId());
                if (recipe == null || recipe.dynamicIdentityTargetable() || recipe.outputNbtCopy() != null
                        || recipe.guaranteedOutputs().size() != 1 || recipe.hasFluidOutputs()
                        || recipe.output().runtimeNbt() || recipe.output().constrainedNbt()
                        || activeRootOutputs.contains(recipe.output()) || preferences.excludes(step.recipeId())
                        || preferences.isNoRecipe(recipe.output()) || step.batches() <= 0
                        || step.demandedOutput() != null && !step.demandedOutput().equals(recipe.output())) return null;
                var forced = ForcedRecipeGraphProjector.forcedRecipeFor(recipe.output(), forcedRecipes);
                if (forced != null && !forced.equals(step.recipeId())) return null;
                int node = nextFlowNode++;
                var inputs = normalizedInputs(recipe);
                for (int port = 0; port < inputs.size(); port++) {
                    chargeSlotWork();
                    var input = inputs.get(port);
                    if (!simpleRouteInput(input) || input.role() != DemandRole.CATALYST
                            && input.count() > Long.MAX_VALUE / step.batches()) return null;
                    tasks.add(new DemandTask(input.withCount(scaledInputCount(input, step.batches())),
                            node, port, false, false));
                }
                tasks.add(new CompleteRecipeTask(recipe.output(), recipe.outputCount(), 0L,
                        recipe.recipeId(), step.batches(), recipe.output(), node, recipe, null));
            }
            for (int port = 0; port < roots.size(); port++) {
                tasks.add(new DemandTask(roots.get(port), -1, port, false, false));
            }
            return PersistentTaskQueue.from(tasks);
        }

        private void recordProvenShortage(IngredientRef missing) {
            provenShortage = missing;
            deepestFailure = missing;
            sawMissingInputFailure = true;
        }

        private Map<MaterialRef, Long> proofStock() {
            if (sourceBudget == null) return initialStock;
            if (proofStock == null) proofStock = sourceBudget.supplyUpperBound(initialStock, this::checkBudget);
            return proofStock;
        }

        private boolean proveSplitShortage(List<IngredientRef> roots) {
            if (patternAware || splitProofChecked) return false;
            splitProofChecked = true;
            var missing = PureSupplyProof.findSplitShortage(graph, proofStock(), roots,
                    Math.min(maxSearchStates, limits.diagnosticMaxOperations()), this::checkBudget, terminalReverse);
            if (missing == null) return false;
            recordProvenShortage(missing);
            return true;
        }

        @Nullable
        private MaterialFlow draftFlow(List<IngredientRef> roots) {
            List<FlowEvent> events = flow.size() >= bestDraft.size() ? flow : bestDraft;
            return events.isEmpty() ? null : new MaterialFlow(roots, events);
        }

        private final class SearchFrame {
            private final PersistentTaskQueue<Task> pending;
            private final PersistentTaskQueue<Task> rest;
            private final Task task;
            private final FailureKey key;
            private final int flowMark = flow.size();
            private final int stepMark = steps.size();
            private final int nodeMark = nextFlowNode;
            private final long cycleFailureMark = cycleFailures;
            private final int preferredCutMark = preferredCuts;
            private Runnable undo;
            private RecipeNode activePreferredRecipe;
            private SearchFrame enclosingPreferredBranch;
            private long preferredWorkEnd;
            private Set<RecipeNode> skippedPreferredRecipes;
            private DemandPhase phase = DemandPhase.MATCHING_STOCK;
            private boolean completionStarted;
            private boolean aggregationAttempted;
            private List<DemandTask> aggregateDemands;
            private PersistentTaskQueue<Task> aggregateContinuation;
            private DeterministicRecipePlanner.Prepared fallbackPreparation;
            private DeterministicRecipePlanner.RouteSearch routeSearch;
            private int stockCursor;
            private List<MaterialRef> slotVariants;
            private int slotCursor;
            private int wantedCursor;
            private int candidateCursor;
            private boolean partialProduction;
            private final Set<RecipeNode> splittable = new HashSet<>();
            private List<Long> batchHints;
            private int batchHintCursor;
            private long batchCursor;
            private boolean cycleBlocked;
            private boolean noRecipeBlocked;
            private List<MaterialRef> stockAlternatives;
            private Map<MaterialRef, Long> matchedStock;
            private boolean assignedFromStock;
            private List<MaterialRef> wantedAlternatives;
            private List<Integer> wantedBranches;
            private List<MaterialRef> quotedAlternatives;
            private int quoteCursor;
            private int patternCursor;
            private Set<PatternDemandAllocation.Selection> patternChoices;
            private NbtMatchMode wantedMode;
            private List<RecipeNode> producers = List.of();
            private RecipeNode directProducer;
            private MaterialRef wanted;
            private long have;
            private long needed;
            private int deferralPosition = Integer.MAX_VALUE;
            @Nullable
            private MaterialRef cycleTarget;
            @Nullable
            private RecipeNode cycleRejectedRecipe;
            @Nullable
            private RecipeNode cycleForwardRecipe;

            private SearchFrame(PersistentTaskQueue<Task> pending) {
                this.pending = pending;
                this.rest = pending.tail();
                this.task = pending.head();
                // 报价预算未纳入状态键；有报价或存在待归还的子配方催化剂时不缓存失败。
                boolean branching = maxMemoizedFailures > 0 && !hasPendingRecipeCatalystLoans() && task instanceof DemandTask demand
                        && (demand.ingredient().slotBinding() != null
                        || demand.ingredient().alternatives().size() > 1
                        || candidates(demand.ingredient().alternatives().get(0),
                                demand.ingredient().nbtMatchMode()).size() > 1);
                key = maxMemoizedFailures == 0 || !branching ? null
                        // 待归还余物决定配方完成后的库存；材料事件数决定延后进展，两者均参与失败判等。
                        : new FailureKey(pending, stockChanges, resolvingState, advancedDemands,
                                transitionReturns, steps.size(), flow.size());
            }

            private void rollback() {
                if (preferredBranch == this) {
                    preferredBranch = enclosingPreferredBranch;
                    activePreferredRecipe = null;
                }
                if (undo == null) return;
                undo.run();
                undo = null;
                flow.subList(flowMark, flow.size()).clear();
                if (bestFailureSteps instanceof FailureStepSnapshot<?> snapshot) snapshot.beforeRollback(stepMark);
                steps.subList(stepMark, steps.size()).clear();
                nextFlowNode = nodeMark;
                backtracks++;
            }

            private void skipPreferredBranch() {
                if (skippedPreferredRecipes == null) skippedPreferredRecipes = new HashSet<>();
                skippedPreferredRecipes.add(activePreferredRecipe);
                activePreferredRecipe = null;
                rollback();
            }

            private void startPreferredBranch(RecipeNode candidate) {
                if (retryPreferred || producers.size() < 2
                        || !candidate.recipeId().equals(preferences.preferredRecipe(wanted))) return;
                checkPreferredBudget();
                activePreferredRecipe = candidate;
                enclosingPreferredBranch = preferredBranch;
                long work = (long) expandedStates + aggregationWork;
                long remaining = maxSearchStates - expandedStates;
                if (enclosingPreferredBranch != null) {
                    remaining = Math.min(remaining, enclosingPreferredBranch.preferredWorkEnd - work);
                }
                // 内层首选只能花掉外层剩余的一小部分，耗尽时先给内层替代配方机会。
                preferredWorkEnd = work + Math.max(1, remaining / PREFERRED_BRANCH_BUDGET_DIVISOR);
                preferredBranch = this;
            }

            private PersistentTaskQueue<Task> use(DemandTask demand,
                                                  Map<MaterialRef, Long> materials,
                                                  Runnable restore) {
                return use(demand, materials, List.of(), restore);
            }

            private PersistentTaskQueue<Task> use(DemandTask demand, Map<MaterialRef, Long> materials,
                                                  List<Share> shares, Runnable restore) {
                assignedFromStock = true;
                if (!demand.supplyOnly()) {
                    flow.add(new MaterialUse(demand.consumer(), demand.port(),
                            demand.ingredient(), materials, shares));
                }
                if (!demand.supplyOnly() && demand.ingredient().role() == DemandRole.CATALYST) {
                    catalystLoans.computeIfAbsent(demand.consumer(), ignored -> new HashMap<>())
                            .put(demand.port(), materials);
                    undo = () -> {
                        var loans = catalystLoans.get(demand.consumer());
                        loans.remove(demand.port());
                        if (loans.isEmpty()) catalystLoans.remove(demand.consumer());
                        restore.run();
                    };
                    return rest;
                }
                if (demand.ingredient().transition() != null && !demand.supplyOnly()) {
                    if (demand.consumer() < 0 || materials.size() + shares.size() != 1) {
                        throw new IllegalArgumentException("变换输入须绑定单个操作和单个供料");
                    }
                    MaterialRef input = shares.isEmpty() ? materials.keySet().iterator().next()
                            : new MaterialRef(BuiltInRegistries.ITEM.getKey(shares.get(0).key().item()),
                                    shares.get(0).key().tag());
                    var remainder = ((FrozenInputTransition) demand.ingredient().transition()).remainder(input);
                    if (remainder != null) {
                        var previousReturns = transitionReturns;
                        var returns = transitionReturns.get(demand.consumer());
                        Map<Integer, FrozenInputTransition.Remainder> updated =
                                returns == null ? new HashMap<>() : new HashMap<>(returns);
                        updated.put(demand.port(), remainder);
                        transitionReturns = transitionReturns.with(demand.consumer(), Map.copyOf(updated));
                        undo = () -> {
                            transitionReturns = previousReturns;
                            restore.run();
                        };
                        return rest;
                    }
                }
                undo = restore;
                return rest;
            }

            private PersistentTaskQueue<Task> next(List<IngredientRef> roots) {
                if (task instanceof CompleteRecipeTask completed) return complete(completed);
                DemandTask demand = (DemandTask) task;
                IngredientRef ingredient = demand.ingredient();
                if (ingredient.patternBoundary() != null) {
                    if (PatternDemandAllocation.supports(ingredient) && !demand.supplyOnly()) {
                        return usePatternDemand(demand);
                    }
                    if (!PatternDemandAllocation.canTryFullStock(ingredient) || demand.supplyOnly()) {
                        return unresolvedPatternDemand(demand);
                    }
                }
                if (ingredient.slotBinding() != null && ingredient.nbtMatchMode() != NbtMatchMode.STACK_IDENTITY) {
                    return bindSlot(demand);
                }
                if (!aggregationAttempted) {
                    PersistentTaskQueue<Task> aggregated = aggregateSegment();
                    if (aggregated != null) return aggregated;
                    aggregationAttempted = true;
                }
                boolean catalyst = ingredient.role() == DemandRole.CATALYST || demand.supplyOnly();
                if (phase == DemandPhase.MATCHING_STOCK) {
                    phase = DemandPhase.SINGLE_STOCK;
                    if (demand.supplyOnly()) {
                        stockAlternatives = List.of();
                        if (stockAcross(ingredient) >= ingredient.count()) return use(demand, Map.of(), () -> {});
                    } else {
                        stockAlternatives = catalyst || ingredient.mixedModes() || ingredient.transition() != null
                                ? inventoryFirst(matchingStock(ingredient).toList())
                                : inventoryFirst(ingredient.alternatives());
                        if (catalyst) {
                            Map<MaterialRef, Long> previous = consumeMatchingVariants(ingredient, rest);
                            if (previous != null) {
                                matchedStock = consumedAmounts(previous);
                                return use(demand, matchedStock, () -> previous.forEach(Search.this::setStock));
                            }
                        } else if (ingredient.transition() == null && (ingredient.mixedModes()
                                || ingredient.nbtMatchMode() != NbtMatchMode.EXACT
                                || ingredient.alternatives().stream().anyMatch(material -> !material.nbt().isEmpty()))) {
                            Map<MaterialRef, Long> previous = consumeMatchingVariants(ingredient, rest);
                            if (previous != null) {
                                matchedStock = consumedAmounts(previous);
                                return use(demand, matchedStock, () -> previous.forEach(Search.this::setStock));
                            }
                        }
                    }
                }
                if (phase == DemandPhase.SINGLE_STOCK) {
                    while (!demand.supplyOnly() && stockCursor < stockAlternatives.size()) {
                        MaterialRef alternative = stockAlternatives.get(stockCursor++);
                        long before = stock.getOrDefault(alternative, 0L);
                        if (before < ingredient.count()) continue;
                        // 同一帧回退后库存和待办均相同，不再搜索相同的材料分配。
                        if (matchedStock != null && matchedStock.size() == 1
                                && matchedStock.containsKey(alternative)) continue;
                        setStock(alternative, before - ingredient.count());
                        return use(demand, Map.of(alternative, ingredient.count()),
                                () -> setStock(alternative, before));
                    }
                    phase = DemandPhase.COMBINED_STOCK;
                }
                if (phase == DemandPhase.COMBINED_STOCK) {
                    phase = DemandPhase.QUOTED_STOCK;
                    Map<MaterialRef, Long> previous = catalyst || ingredient.mixedModes()
                            || ingredient.transition() != null ? null : consumeAcrossAlternatives(ingredient, rest);
                    if (previous != null) {
                        Map<MaterialRef, Long> used = consumedAmounts(previous);
                        if (!used.equals(matchedStock)) {
                            return use(demand, used, () -> previous.forEach(Search.this::setStock));
                        }
                        previous.forEach(Search.this::setStock);
                    }
                }
                if (phase == DemandPhase.QUOTED_STOCK) {
                    if (sourceBudget != null && !catalyst) {
                        PersistentTaskQueue<Task> quoted = useQuotedStock(demand);
                        if (quoted != null) return quoted;
                    }
                    phase = DemandPhase.PRODUCTION;
                }
                if (fixedSchedule) return null;
                // 无法完整消耗现货的非精确边界不能猜测样板目标，也不得回落普通生产者。
                if (ingredient.patternBoundary() != null) return unresolvedPatternDemand(demand);
                if (!ingredient.recursive()) return deferForCoProduct(demand);
                if (wantedAlternatives == null) {
                    // 宽根的现货分配均不成功，且整份初始库存很小时，先核对廉价的守恒证书。
                    // 此时已计费本搜索状态；不同根、扩展报价或真实样板仍由原搜索处理。
                    if (!patternAware && sourceBudget == null && roots.size() == 1 && demand.consumer() < 0
                            && pending == initialTasks && ingredient.alternatives().size() >= REACHABILITY_PRECHECK_MIN_CANDIDATES
                            && StockViews.estimatedSize(initialStock) <= StockViews.SMALL_STOCK_LIMIT) {
                        var missing = PureSupplyProof.findUnitCountShortage(graph, initialStock, ingredient,
                                Math.min(maxSearchStates, limits.diagnosticMaxOperations()), Search.this::checkBudget);
                        if (missing != null) {
                            recordProvenShortage(missing);
                            return null;
                        }
                    }
                    if (ingredient.mixedModes()) {
                        wantedBranches = new ArrayList<>(ingredient.alternatives().size());
                        for (int i = 0; i < ingredient.alternatives().size(); i++) wantedBranches.add(i);
                        wantedBranches.sort(Comparator
                                .comparingInt((Integer i) -> variantPreferences.rank(ingredient.alternatives().get(i).itemId()))
                                .thenComparingInt(i -> stockAlternativeRank(ingredient.alternatives().get(i))));
                        wantedAlternatives = ingredient.alternatives();
                    } else {
                        wantedAlternatives = productionFirst(ingredient.alternatives());
                    }
                }
                while (true) {
                    while (candidateCursor < producers.size()) {
                        checkBudget();
                        RecipeNode candidate = producers.get(candidateCursor);
                        if (skippedPreferredRecipes != null && skippedPreferredRecipes.contains(candidate)) {
                            candidateCursor++;
                            batchHints = null;
                            continue;
                        }
                        long selfConsumed = selfConsumedPerBatch(candidate, candidate.output());
                        long netGain = candidate.outputCount() - selfConsumed;
                        long batches = batchesFor(needed, selfConsumed > 0 ? netGain : candidate.outputCount());
                        boolean serialTransition = candidate.hasInputTransitions();
                        long scheduledBatches = serialTransition ? 1L : batches;
                        if (partialProduction) {
                            if (serialTransition || !splittable.contains(candidate) || selfConsumed > 0 || batches <= 1L
                                    || sourceBudget == null && candidates(wanted, wantedMode).size() == 1
                                    && ingredient.alternatives().size() == 1
                                    && candidate.guaranteedOutputs().size() == 1
                                    && !canSplitMachineOperations(candidate)) {
                                candidateCursor++;
                                continue;
                            }
                            if (proveSplitShortage(roots)) return null;
                            scheduledBatches = nextPartialBatch(candidate, batches);
                            if (scheduledBatches <= 0L) {
                                candidateCursor++;
                                batchHints = null;
                                continue;
                            }
                            // 数量分支也占用搜索预算，不能在无可行输入时无限枚举大订单。
                            chargeSearchState();
                        } else {
                            candidateCursor++;
                        }
                        if (steps.size() + pendingRecipeCount >= maxSteps) {
                            stepLimitReached = true;
                            continue;
                        }
                        if (batches <= 0L) continue;
                        if (isNonProductiveBroadFamilyConversion(candidate, ingredient.alternatives(), scheduledBatches)) continue;
                        boolean broadFamily = ingredient.alternatives().size() > 1;
                        if (!patternAware && broadFamily && sourceBudget == null && !reachability().canReach(candidate)) continue;
                        RecipeNode reverse = !patternAware && selfConsumed == 0 && sourceBudget == null
                                ? unseededReverseProducer(candidate, wanted, scheduledBatches) : null;
                        // 整批需要补料时保留已有库存能支持的拆批，连一批都无法启动时跳过数量枚举。
                        if (!serialTransition && !partialProduction && selfConsumed == 0 && batches > 1L
                                && !hasWholeBatchSlot(candidate)
                                && (reverse == null || unseededReverseProducer(candidate, wanted, 1L) == null)) {
                            splittable.add(candidate);
                        }
                        if (reverse != null) {
                            cycleBlocked = true;
                            if (cycleTarget == null) {
                                cycleTarget = wanted;
                                cycleForwardRecipe = candidate;
                                cycleRejectedRecipe = reverse;
                            }
                            continue;
                        }
                        long consumeCount = catalyst ? 0L : ingredient.count();
                        PersistentTaskQueue<Task> continuation = rest;
                        if (selfConsumed > 0) {
                            if (netGain <= 0) continue;
                            scheduledBatches = Math.min(batches, have / selfConsumed);
                            if (scheduledBatches <= 0) continue;
                            consumeCount = 0;
                            continuation = rest.prepend(demand);
                        }
                        if (selfConsumed == 0 && !catalyst
                                && (partialProduction || broadFamily || !candidate.output().equals(wanted)
                                || ingredient.transition() != null || serialTransition && batches > 1L)) {
                            consumeCount = 0;
                            continuation = rest.prepend(demand);
                        }
                        PersistentTaskQueue<Task> branch = recipeBranch(candidate, scheduledBatches,
                                consumeCount, continuation, wanted, demand);
                        MaterialRef resolvingMaterial = wanted;
                        setResolving(resolvingMaterial, true);
                        undo = () -> setResolving(resolvingMaterial, false);
                        startPreferredBranch(candidate);
                        return branch;
                    }
                    if (directProducer != null) {
                        // 首选的整批分支已退出（包括下游失败）；此时账本已回滚，拆批阶段仍保留该配方。
                        loadProducers(ingredient, directProducer);
                        directProducer = null;
                        continue;
                    }
                    if (wantedCursor >= wantedAlternatives.size()) {
                        if (partialProduction || splittable.isEmpty()) break;
                        partialProduction = true;
                        wantedCursor = 0;
                    }
                    checkBudget();
                    int branch = wantedBranches == null ? wantedCursor : wantedBranches.get(wantedCursor);
                    wantedCursor++;
                    wanted = wantedAlternatives.get(branch);
                    wantedMode = ingredient.modeAt(branch);
                    if (preferences.isNoRecipe(wanted)) {
                        noRecipeBlocked = true;
                        continue;
                    }
                    if (resolving.contains(wanted)) {
                        cycleBlocked = true;
                        if (cycleTarget == null) cycleTarget = wanted;
                        continue;
                    }
                    have = stock.getOrDefault(wanted, 0L);
                    boolean broadFamily = ingredient.alternatives().size() > 1;
                    long present = ingredient.transition() != null ? 0L : catalyst ? stockAcross(ingredient)
                            : broadFamily || ingredient.nbtMatchMode() != NbtMatchMode.EXACT
                            ? unreservedStockAcross(ingredient, rest) : unreservedStock(rest, wanted);
                    needed = Math.max(0L, ingredient.count() - present);
                    if (needed <= 0L) continue;
                    directProducer = !patternAware && ingredient.transition() == null && directStockFirst && !partialProduction && !broadFamily
                            ? uniqueStockedProducer(wanted, wantedMode, needed, rest) : null;
                    if (directProducer == null) {
                        loadProducers(ingredient, null);
                        continue;
                    }
                    producers = List.of(directProducer);
                    candidateCursor = 0;
                    batchHints = null;
                }
                PersistentTaskQueue<Task> deferred = deferForCoProduct(demand);
                if (deferred != null) return deferred;
                // 已从库存满足的需求只因后续任务失败而回溯，缺料应记录在实际失败的需求上。
                if (!assignedFromStock) {
                    // 外层配方因依赖成环而回溯时，不把已经定位的循环改报为缺料。
                    if (!cycleBlocked && !noRecipeBlocked && cycleFailures != cycleFailureMark) return null;
                    FailureReason reason = cycleBlocked && !noRecipeBlocked && !sawMissingInputFailure
                            ? FailureReason.CYCLE : FailureReason.MISSING_INPUTS;
                    recordFailure(demand, pending, reason, cycleTarget, cycleRejectedRecipe, cycleForwardRecipe);
                }
                return null;
            }

            private void noteRejectedCyclicRecipe(RecipeNode candidate) {
                if (cycleTarget != null) return;
                CandidateCycleRelation relation = cycleRelation(candidate, resolving);
                if (!relation.ancestorInputs().isEmpty()) {
                    cycleTarget = relation.ancestorInputs().get(0).material();
                    cycleRejectedRecipe = candidate;
                } else {
                    for (IngredientRef input : candidate.inputs()) {
                        for (MaterialRef alt : input.alternatives()) {
                            if (resolving.contains(alt)) {
                                cycleTarget = alt;
                                cycleRejectedRecipe = candidate;
                                return;
                            }
                        }
                    }
                }
            }

            private PersistentTaskQueue<Task> bindSlot(DemandTask demand) {
                IngredientRef ingredient = demand.ingredient();
                if (slotVariants == null) {
                    Stream<MaterialRef> variants = matchingStock(ingredient);
                    if (sourceBudget != null) {
                        variants = Stream.concat(variants, sourceBudget.matching(
                                ingredient, matchingItemIds(ingredient), Search.this::checkBudget).stream());
                    }
                    slotVariants = MachineSlotVariants.collect(graph, ingredient, variants,
                            material -> saturatedAdd(stock.getOrDefault(material, 0L),
                                    sourceBudget == null ? 0L : sourceBudget.count(material, ingredient.count())),
                            Search.this::chargeSlotWork);
                }
                if (slotCursor == slotVariants.size()) {
                    if (slotCursor == 0) recordFailure(demand, pending, FailureReason.MISSING_INPUTS, null, null, null);
                    return null;
                }
                MaterialRef chosen = slotVariants.get(slotCursor++);
                return rest.prepend(new DemandTask(ingredient.bindSlot(chosen), demand.consumer(),
                        demand.port(), demand.supplyOnly(), false, demand.deferredAtFlow()));
            }

            @Nullable
            private PersistentTaskQueue<Task> useQuotedStock(DemandTask demand) {
                IngredientRef ingredient = demand.ingredient();
                if (quotedAlternatives == null) {
                    quotedAlternatives = sourceBudget.matching(ingredient, matchingItemIds(ingredient),
                            Search.this::checkBudget);
                }
                if (quotedAlternatives.isEmpty()) return null;
                List<MaterialRef> physical = matchingStock(ingredient).toList();
                int quoteCount = quotedAlternatives.size();
                // 没有匹配实物时，动用留料与不动用留料会重复搜索完全相同的子树。
                while (quoteCursor / quoteCount < (physical.isEmpty() ? 1 : 2)) {
                    chargeSearchState();
                    boolean useReservedStock = quoteCursor / quoteCount != 0;
                    int first = quoteCursor++ % quoteCount;
                    int mark = sourceBudget.mark();
                    Map<MaterialRef, Long> quantities = new LinkedHashMap<>();
                    List<Share> shares = new ArrayList<>();
                    long remaining = ingredient.count();
                    // 优先用实物，同时给后续单选需求留料。报价不足时，再尝试动用留料。
                    for (MaterialRef candidate : physical) {
                        checkBudget();
                        long available = useReservedStock ? stock.getOrDefault(candidate, 0L)
                                : unreservedStock(rest, candidate);
                        long take = Math.min(remaining, available);
                        if (take > 0L) quantities.put(candidate, take);
                        if ((remaining -= take) == 0L) break;
                    }
                    for (int i = 0; i < quotedAlternatives.size() && remaining > 0L; i++) {
                        checkBudget();
                        MaterialRef candidate = quotedAlternatives.get((first + i) % quotedAlternatives.size());
                        for (Share share : sourceBudget.take(candidate, remaining)) {
                            shares.add(share);
                            remaining -= share.count();
                        }
                    }
                    if (remaining != 0L || shares.isEmpty()) {
                        sourceBudget.rollback(mark);
                        continue;
                    }
                    Map<MaterialRef, Long> previous = new LinkedHashMap<>();
                    quantities.forEach((key, amount) -> {
                        long before = stock.get(key);
                        previous.put(key, before);
                        setStock(key, before - amount);
                    });
                    return use(demand, quantities, shares, () -> {
                        sourceBudget.rollback(mark);
                        previous.forEach(Search.this::setStock);
                    });
                }
                return null;
            }

            private PersistentTaskQueue<Task> usePatternDemand(DemandTask demand) {
                IngredientRef ingredient = demand.ingredient();
                List<MaterialRef> physical = inventoryFirst(matchingStock(ingredient).toList());
                if (quotedAlternatives == null) {
                    quotedAlternatives = sourceBudget == null ? List.of() : sourceBudget.matching(
                            ingredient, matchingItemIds(ingredient), Search.this::checkBudget);
                }
                // 优先现货和可用报价；后续分支失败时，允许保留部分库存或报价给其它硬约束端口。
                if (patternChoices == null) patternChoices = new HashSet<>();
                while (patternCursor < 5) {
                    int option = patternCursor++;
                    checkBudget();
                    int quoteMark = sourceBudget == null ? 0 : sourceBudget.mark();
                    var selection = option == 4
                            ? new PatternDemandAllocation.Selection(Map.of(), List.of(), ingredient.count())
                            : PatternDemandAllocation.take(ingredient, physical,
                            (option & 1) == 0 ? material -> stock.getOrDefault(material, 0L)
                                    : material -> unreservedStock(rest, material),
                            sourceBudget, (option & 2) == 0 ? quotedAlternatives : List.of(),
                            Search.this::checkBudget);
                    if (!patternChoices.add(selection)) {
                        if (sourceBudget != null) sourceBudget.rollback(quoteMark);
                        continue;
                    }
                    long used = ingredient.count() - selection.pending();
                    Map<MaterialRef, Long> previous = new LinkedHashMap<>();
                    selection.physical().forEach((material, amount) -> {
                        long before = stock.getOrDefault(material, 0L);
                        previous.put(material, before);
                        setStock(material, before - amount);
                    });
                    Runnable restore = () -> {
                        if (sourceBudget != null) sourceBudget.rollback(quoteMark);
                        previous.forEach(Search.this::setStock);
                    };
                    if (used > 0L) {
                        use(new DemandTask(ingredient.withCount(used), demand.consumer(), demand.port()),
                                selection.physical(), selection.shares(), restore);
                    } else {
                        assignedFromStock = true;
                        undo = restore;
                    }
                    if (selection.pending() > 0L) {
                        flow.add(new PatternDemand(demand.consumer(), demand.port(), ingredient,
                                ingredient.patternBoundary(), selection.pending()));
                    }
                    return rest;
                }
                return null;
            }

            private PersistentTaskQueue<Task> unresolvedPatternDemand(DemandTask demand) {
                if (patternCursor++ != 0) return null;
                IngredientRef ingredient = demand.ingredient();
                // 槽位身份、催化剂、动态变换及不确定目标不允许假定物料可拆分。
                flow.add(new PatternDemand(demand.consumer(), demand.port(), ingredient,
                        new PatternBoundary(null, true), ingredient.count()));
                assignedFromStock = true;
                undo = () -> {};
                return rest;
            }

            private void loadProducers(IngredientRef ingredient, @Nullable RecipeNode alreadyTried) {
                var raw = inventoryFirstCandidates(wanted, sourceBudget == null && ingredient.alternatives().size() == 1,
                        wantedMode, needed, rest);
                if (ingredient.transition() instanceof FrozenInputTransition ft) {
                    raw = new ArrayList<>(raw);
                    raw.removeIf(recipe -> !ft.accepts(recipe.output()));
                }
                RecipeNode consumer = !rest.isEmpty() && rest.head() instanceof CompleteRecipeTask parent
                        && task instanceof DemandTask demand && parent.node() == demand.consumer() ? parent.recipe() : null;
                producers = preferNonCyclicCandidates(raw, consumer);
                if (producers.size() < raw.size()) {
                    cycleBlocked = true;
                    if (cycleTarget == null) {
                        for (RecipeNode cand : raw) {
                            if (!producers.contains(cand)) {
                                noteRejectedCyclicRecipe(cand);
                                if (cycleTarget != null) break;
                            }
                        }
                    }
                }
                if (alreadyTried != null && !producers.isEmpty()) producers.remove(alreadyTried);
                candidateCursor = 0;
                batchHints = null;
            }

            /**
             * 只提前处理已有的、可能带来所缺副产物的需求，不为副产物建立生产索引。
             * 完成任务的位置保持不变，消费者仍须等到所有输入齐备才能登记产物。
             * 延后标记随队列回退；没有新的材料事件时不能再次延后或被提到前面。
             */
            private PersistentTaskQueue<Task> deferForCoProduct(DemandTask demand) {
                if (demand.deferredAtFlow() == flow.size() || rest.isEmpty()) return null;
                if (!canReceiveCoProduct(demand.ingredient())) return null;
                ensureCoProductIndex();
                while (true) {
                    PersistentTaskQueue<Task> selected = nextCoProductDemand(demand.ingredient(), deferralPosition);
                    if (selected == null) return null;
                    deferralPosition = selected.size();
                    DemandTask later = (DemandTask) selected.head();
                    if (later.deferredAtFlow() == flow.size()
                            || !canProduceCoProduct(later.ingredient(), demand.ingredient())) continue;
                    // 共享原队尾，只标记原位置已移走；不反复复制中间所有需求。
                    markAdvanced(selected, true);
                    undo = () -> markAdvanced(selected, false);
                    return rest.prepend(new DemandTask(demand.ingredient(), demand.consumer(),
                            demand.port(), demand.supplyOnly(), false, flow.size())).prepend(later);
                }
            }

            /**
             * 先尝试库存允许的整块数量，再按几何级数缩小；最后按预算补查其余组合。
             * 部分生产留在库存，原需求重新取料，因此每个输入端口仍只记录一次实际分配。
             */
            private long nextPartialBatch(RecipeNode recipe, long fullBatches) {
                if (batchHints == null) {
                    long limit = fullBatches - 1L;
                    long stockedBatches = limit;
                    int[] capacityWork = {PARTIAL_CAPACITY_PROBE_WORK};
                    for (IngredientRef input : normalizedInputs(recipe)) {
                        checkBudget();
                        long available = stockAcross(input);
                        if (input.role() == DemandRole.CATALYST) {
                            if (available < input.count()) stockedBatches = 0L;
                        } else {
                            stockedBatches = Math.min(stockedBatches, available / input.count());
                        }
                        long capacity = supplyUpperBound(input, available, new HashSet<>(), capacityWork);
                        if (input.role() == DemandRole.CATALYST) {
                            if (capacity < input.count()) limit = 0L;
                        } else if (capacity != Long.MAX_VALUE) {
                            limit = Math.min(limit, capacity / input.count());
                        }
                        if (limit == 0L) break;
                    }
                    batchHints = new ArrayList<>();
                    // 即使输入还可递归生产，也优先尝试当前库存能直接支持的整块数量。
                    stockedBatches = Math.min(stockedBatches, limit);
                    if (stockedBatches > 0L) batchHints.add(stockedBatches);
                    for (long count = limit; count > 0L; count /= 2L) {
                        if (!batchHints.contains(count)) batchHints.add(count);
                    }
                    batchHintCursor = 0;
                    batchCursor = limit - 1L;
                }
                if (batchHintCursor < batchHints.size()) return batchHints.get(batchHintCursor++);
                while (batchCursor > 0L && batchHints.contains(batchCursor)) batchCursor--;
                return Math.max(0L, batchCursor--);
            }

            /**
             * 上界忽略各端口之间的库存竞争。只有固定的单产物链才传播数量；
             * 可能由其他待办步骤提供的副产物、动态身份和环一律不给上界。
             */
            private long supplyUpperBound(IngredientRef input, long available,
                                          Set<MaterialRef> visiting, int[] work) {
                checkBudget();
                if (input.patternBoundary() != null || input.transition() != null || work[0]-- <= 0) return Long.MAX_VALUE;
                if (sourceBudget != null && input.role() != DemandRole.CATALYST) {
                    // 各报价分别计算，合计仅作乐观上界；实际取料仍使用同一个可回滚预算。
                    for (MaterialRef offer : sourceBudget.matching(input, matchingItemIds(input), Search.this::checkBudget)) {
                        if (work[0]-- <= 0) return Long.MAX_VALUE;
                        available = saturatedAdd(available, sourceBudget.count(offer, Long.MAX_VALUE));
                    }
                }
                for (MaterialRef alternative : input.alternatives()) {
                    checkBudget();
                    if (work[0]-- <= 0
                            || !graph.coProductsByItem().getOrDefault(alternative.itemId(), Set.of()).isEmpty()) {
                        return Long.MAX_VALUE;
                    }
                }
                if (!input.recursive()) return available;
                if (!DeterministicRecipePlanner.supported(input)) {
                    for (int i = 0; i < input.alternatives().size(); i++) {
                        MaterialRef alternative = input.alternatives().get(i);
                        checkBudget();
                        if (!preferences.isNoRecipe(alternative)
                                && !candidates(alternative, input.modeAt(i)).isEmpty()) return Long.MAX_VALUE;
                    }
                    return available;
                }
                MaterialRef material = input.alternatives().get(0);
                if (preferences.isNoRecipe(material)) return available;
                List<RecipeNode> sources = candidates(material, input.nbtMatchMode());
                if (sources.isEmpty()) return available;
                if (sources.size() != 1 || !visiting.add(material)) return Long.MAX_VALUE;
                try {
                    RecipeNode source = sources.get(0);
                    if (!source.output().equals(material) || source.hasFluidOutputs()
                            || source.dynamicIdentityTargetable() || source.guaranteedOutputs().size() != 1
                            || "smithing".equals(source.modTypeId())) return Long.MAX_VALUE;
                    long batches = Long.MAX_VALUE;
                    for (IngredientRef dependency : normalizedInputs(source)) {
                        checkBudget();
                        if (dependency.role() != DemandRole.CONSUMED) continue;
                        long cap = supplyUpperBound(dependency, stockAcross(dependency), visiting, work);
                        if (cap != Long.MAX_VALUE) batches = Math.min(batches, cap / dependency.count());
                        if (batches == 0L || work[0] <= 0) break;
                    }
                    return batches > (Long.MAX_VALUE - available) / source.outputCount()
                            ? Long.MAX_VALUE : available + batches * source.outputCount();
                } finally {
                    visiting.remove(material);
                }
            }

            /** 复杂边界由原搜索选择；边界内的连续确定性需求仍共享一次聚合。 */
            private PersistentTaskQueue<Task> aggregateSegment() {
                if (patternAware || sourceBudget != null || !(task instanceof DemandTask first)
                        || !first.allowAggregation() || first.supplyOnly()
                        || aggregationWork >= maxSearchStates
                        || !DeterministicRecipePlanner.supported(first.ingredient())
                        || stockAcross(first.ingredient()) >= first.ingredient().count()) return null;
                int remainingSteps = maxSteps - steps.size() - pendingRecipeCount;
                int remainingStates = maxSearchStates - expandedStates;
                if (remainingSteps <= 0 || remainingStates <= 0) return null;
                if (aggregateDemands == null) {
                    aggregateDemands = new ArrayList<>();
                    aggregateContinuation = pending;
                    while (!aggregateContinuation.isEmpty() && aggregateContinuation.head() instanceof DemandTask demand
                            && demand.allowAggregation() && !demand.supplyOnly()
                            && DeterministicRecipePlanner.supported(demand.ingredient())) {
                        checkBudget();
                        if (!advancedDemands.containsKey(new QueueRef(aggregateContinuation))) aggregateDemands.add(demand);
                        aggregateContinuation = aggregateContinuation.tail();
                    }
                    fallbackPreparation = pending == initialTasks ? initialPreparation : null;
                    initialPreparation = null;
                    if (fallbackPreparation == null) fallbackPreparation = compilationCache.prepare(stock,
                            aggregateDemands.stream().map(DemandTask::ingredient).toList(), resolving,
                            remainingSteps, remainingStates, Search.this::checkAggregationBudget);
                    if ((fallbackPreparation == null || fallbackPreparation.plan() == null)
                            && compilationCache.hasRouteChoices() && !compilationCache.prefersCommonSupply()) {
                        boolean needsTransitiveProbe;
                        try {
                            needsTransitiveProbe = compilationCache.needsTransitiveRouteProbe(
                                    stock, Search.this::checkRouteProbeBudget);
                        } catch (DeterministicRecipePlanner.ProbeLimitReached exhausted) {
                            needsTransitiveProbe = false;
                        }
                        if (needsTransitiveProbe) {
                            routeSearch = compilationCache.routes(material ->
                                    inventoryFirstCandidates(material, true, NbtMatchMode.EXACT, 0L, null),
                                    Search.this::routeReachability);
                        }
                    }
                }
                List<DemandTask> demands = aggregateDemands;
                PersistentTaskQueue<Task> continuation = aggregateContinuation;
                DeterministicRecipePlanner.Prepared prepared = null;
                boolean routeWorkCharged = false;
                if (routeSearch != null) {
                    // 游标只存在本帧；下游失败先撤销库存、事件和步骤，再按同一库存尝试下一组合。
                    // 新增的选路、失败编译和重编译均即时计费，不能只统计成功尝试。
                    prepared = routeSearch.prepare(stock, demands.stream().map(DemandTask::ingredient).toList(),
                            resolving, remainingSteps, remainingStates, Search.this::checkRouteProbeBudget);
                    routeWorkCharged = prepared != null;
                    if (prepared == null) routeSearch = null;
                }
                if (prepared == null) {
                    prepared = fallbackPreparation;
                    fallbackPreparation = null;
                    aggregationAttempted = true;
                }
                if (prepared == null) return null;
                checkPreferredBudget();
                DeterministicRecipePlanner.Plan segment = prepared.plan();
                if (segment == null) return scheduleSegment(prepared, demands, continuation, !routeWorkCharged);
                if (!routeWorkCharged) expandedStates += segment.expandedStates();
                Map<MaterialRef, Long> previous = new HashMap<>();
                if (segment.remaining() instanceof StockViews.DeltaStockMap delta) {
                    // 仅回写被聚合片段修改过的键，避免扫描 10 万条无关库存。
                    Set<MaterialRef> touched = delta.changedKeys();
                    Map<MaterialRef, Long> nextValues = new HashMap<>(Math.max(4, touched.size() * 4 / 3 + 1));
                    for (MaterialRef material : touched) {
                        nextValues.put(material, delta.getOrDefault(material, 0L));
                    }
                    for (Map.Entry<MaterialRef, Long> entry : nextValues.entrySet()) {
                        MaterialRef material = entry.getKey();
                        long before = stock.getOrDefault(material, 0L);
                        long after = entry.getValue();
                        if (before == after) continue;
                        previous.put(material, before);
                        setStock(material, after);
                    }
                } else {
                    Set<MaterialRef> changed = new HashSet<>(stock.keySet());
                    changed.addAll(segment.remaining().keySet());
                    for (MaterialRef material : changed) {
                        long before = stock.getOrDefault(material, 0L);
                        long after = segment.remaining().getOrDefault(material, 0L);
                        if (before == after) continue;
                        previous.put(material, before);
                        setStock(material, after);
                    }
                }
                Map<Integer, Integer> nodes = new HashMap<>();
                for (DeterministicRecipePlanner.EventEntry event : segment.flow()) {
                    if (event instanceof DeterministicRecipePlanner.ProductionEntry production) {
                        int node = nodes.computeIfAbsent(production.node(), ignored -> nextFlowNode++);
                        appendProduction(flow, node, production);
                    } else if (event instanceof DeterministicRecipePlanner.UseEntry use) {
                        if (use.consumer() < 0) {
                            DemandTask destination = demands.get(use.port());
                            flow.add(new MaterialUse(destination.consumer(), destination.port(),
                                    destination.ingredient(), use.materials()));
                        } else {
                            int node = nodes.computeIfAbsent(use.consumer(), ignored -> nextFlowNode++);
                            flow.add(new MaterialUse(node, use.port(), use.demand(), use.materials()));
                        }
                    }
                }
                for (DeterministicRecipePlanner.StepEntry step : segment.steps()) {
                    steps.add(new PlannedStep(step.recipeId(), step.batches(), step.output()));
                }
                undo = () -> previous.forEach(Search.this::setStock);
                return continuation;
            }

            /**
             * 普通节点按汇总批数展开一次；边界先补足总需求，再由实际端口扣料。
             * 整段失败仍回到本帧的原搜索，各边界候选共享现有库存撤销与材料流回溯。
             */
            private PersistentTaskQueue<Task> scheduleSegment(DeterministicRecipePlanner.Prepared prepared,
                    List<DemandTask> demands, PersistentTaskQueue<Task> continuation, boolean chargeWork) {
                // 调度本身还要逐项进入搜索帧。连最少的帧都放不下时，保留原搜索的判定额度。
                long remaining = (long) maxSearchStates - expandedStates
                        - (chargeWork ? prepared.expandedStates() : 0);
                if (prepared.scheduledFrames() + demands.size() + 1 > remaining) return null;
                List<Task> scheduled = new ArrayList<>();
                Set<MaterialRef> produced = new HashSet<>();
                for (DeterministicRecipePlanner.SegmentStep entry : prepared.schedule()) {
                    checkBudget();
                    if (entry instanceof DeterministicRecipePlanner.Boundary boundary) {
                        scheduled.add(new DemandTask(boundary.ingredient(), -1, -1, true, false));
                    } else if (entry instanceof DeterministicRecipePlanner.RecipeBatch batch) {
                        RecipeNode recipe = batch.recipe();
                        int node = nextFlowNode++;
                        for (int port = 0; port < batch.inputs().size(); port++) {
                            IngredientRef input = batch.inputs().get(port);
                            scheduled.add(new DemandTask(input.withCount(
                                    Math.multiplyExact(input.count(), batch.batches())), node, port, false, false));
                        }
                        scheduled.add(new CompleteRecipeTask(recipe.output(), recipe.outputCount(), 0L,
                                recipe.recipeId(), batch.batches(), recipe.output(), node, recipe, null));
                        produced.add(recipe.output());
                    }
                }
                for (DemandTask demand : demands) {
                    scheduled.add(new DemandTask(demand.ingredient(), demand.consumer(), demand.port(), false, false));
                }
                if (chargeWork) expandedStates += prepared.expandedStates();
                produced.forEach(material -> setResolving(material, true));
                undo = () -> produced.forEach(material -> setResolving(material, false));
                for (int index = scheduled.size() - 1; index >= 0; index--) {
                    continuation = continuation.prepend(scheduled.get(index));
                }
                return continuation;
            }

            private PersistentTaskQueue<Task> complete(CompleteRecipeTask completed) {
                if (completionStarted) return null;
                completionStarted = true;
                Map<MaterialRef, Long> previous = new LinkedHashMap<>();
                Map<MaterialRef, Long> produced = new LinkedHashMap<>();
                try {
                    for (var entry : completed.recipe().guaranteedOutputs().entrySet()) {
                        long before = stock.getOrDefault(entry.getKey(), 0L);
                        previous.put(entry.getKey(), before);
                        produced.put(entry.getKey(), Math.addExact(before,
                                Math.multiplyExact(entry.getValue(), completed.batches())));
                    }
                } catch (ArithmeticException overflow) {
                    return null;
                }
                long afterProduction = produced.get(completed.output());
                if (afterProduction < completed.consumeCount()) return null;
                produced.put(completed.output(), afterProduction - completed.consumeCount());
                Map<Integer, FrozenInputTransition.Remainder> remainders = transitionReturns.get(completed.node());
                if (remainders == null) remainders = Map.of();
                var loans = catalystLoans.get(completed.node());
                try {
                    for (var remainder : remainders.values()) {
                        long before = stock.getOrDefault(remainder.material(), 0L);
                        previous.putIfAbsent(remainder.material(), before);
                        produced.compute(remainder.material(), (material, current) ->
                                Math.addExact(current == null ? before : current, remainder.count()));
                    }
                    if (loans != null) {
                        loans.values().forEach(port -> port.forEach((material, amount) -> {
                            long before = stock.getOrDefault(material, 0L);
                            previous.putIfAbsent(material, before);
                            produced.compute(material, (key, current) ->
                                    Math.addExact(current == null ? before : current, amount));
                        }));
                    }
                } catch (ArithmeticException overflow) {
                    return null;
                }
                catalystLoans.remove(completed.node());
                var previousReturns = transitionReturns;
                transitionReturns = transitionReturns.with(completed.node(), null);
                setResolving(completed.resolvingMaterial(), false);
                produced.forEach(Search.this::setStock);
                RecipeNode source = graph.recipesById().get(completed.recipeId());
                MaterialRef demanded = completed.recipe().executionOutput();
                if (demanded == null && source != null && ("smithing".equals(source.modTypeId())
                        || completed.output().constrainedNbt()) && !completed.output().nbt().isEmpty()) {
                    demanded = completed.output();
                }
                steps.add(new PlannedStep(completed.recipeId(), completed.batches(), demanded));
                flow.add(new Production(completed.node(), completed.recipe(), completed.batches(),
                        completed.output(), demanded, remainders));
                undo = () -> {
                    if (loans != null) catalystLoans.put(completed.node(), loans);
                    transitionReturns = previousReturns;
                    previous.forEach(Search.this::setStock);
                    setResolving(completed.resolvingMaterial(), true);
                };
                if (completed.consumeCount() > 0L) {
                    flow.add(new MaterialUse(completed.demand().consumer(), completed.demand().port(),
                            completed.demand().ingredient(), Map.of(completed.output(), completed.consumeCount())));
                } else if (completed.demand() != null && (completed.demand().supplyOnly()
                        || completed.demand().ingredient().role() == DemandRole.CATALYST)) {
                    return rest.prepend(completed.demand());
                }
                return rest;
            }
        }

        private boolean canReceiveCoProduct(IngredientRef demand) {
            for (MaterialRef alternative : demand.alternatives()) {
                for (MaterialRef output : graph.coProductsByItem().getOrDefault(alternative.itemId(), Set.of())) {
                    checkBudget();
                    if (matchesIngredient(output, demand)) return true;
                }
            }
            return false;
        }

        private static MaterialRef resourceFamily(MaterialRef material) {
            return new MaterialRef(material.kind(), material.resourceId(), "", false, false);
        }

        private void chargeCoProductWork() {
            checkBudget();
            chargeSearchState();
        }

        private boolean tryChargeCoProductIndexWork() {
            checkBudget();
            // 摘要计算可能处在队列索引更新中，先保留未知条目，等索引更新结束再中止分支。
            if (preferredBudgetExhausted()) return false;
            chargeSearchState();
            return true;
        }

        /** 只缓存本请求固定图和路线约束下的结构关联；未知闭包仍走原探测。 */
        private Set<MaterialRef> coProductSummary(IngredientRef ingredient) {
            IngredientRef key = ingredient.withCount(1);
            if (coProductSummaries.containsKey(key)) return coProductSummaries.get(key);
            if (coProductUnits >= maxSearchStates) return null;
            Set<MaterialRef> outputs = new LinkedHashSet<>();
            Set<CandidateLookup> visited = new HashSet<>();
            ArrayDeque<IngredientRef> pending = new ArrayDeque<>();
            pending.add(key);
            int work = 0;
            boolean complete = true;
            outer: while (!pending.isEmpty()) {
                IngredientRef input = pending.removeFirst();
                if (!input.recursive() || input.patternBoundary() != null) continue;
                for (int i = 0; i < input.alternatives().size(); i++) {
                    MaterialRef material = input.alternatives().get(i);
                    NbtMatchMode mode = input.modeAt(i);
                    if (!tryChargeCoProductIndexWork()) return null;
                    if (++work > 1024) { complete = false; break outer; }
                    if (!visited.add(new CandidateLookup(material, mode))
                            || preferences.isNoRecipe(material)) continue;
                    for (RecipeNode recipe : preferForcedCandidate(material, candidates(material, mode))) {
                        if (!tryChargeCoProductIndexWork()) return null;
                        if (++work > 1024) { complete = false; break outer; }
                        if (preferences.excludes(recipe.recipeId())) continue;
                        for (MaterialRef output : recipe.guaranteedOutputs().keySet()) {
                            if (!tryChargeCoProductIndexWork()) return null;
                            if (++work > 1024) { complete = false; break outer; }
                            if (!output.equals(recipe.output())) outputs.add(output);
                        }
                        for (IngredientRef dependency : normalizedInputs(recipe)) {
                            if (!tryChargeCoProductIndexWork()) return null;
                            if (++work > 1024) { complete = false; break outer; }
                            pending.add(dependency);
                        }
                    }
                }
            }
            int units = 1 + key.alternatives().size() + outputs.size();
            Set<MaterialRef> result = complete ? Set.copyOf(outputs) : null;
            if (units <= maxSearchStates - coProductUnits) {
                coProductSummaries.put(key, result);
                coProductUnits += units;
            }
            return result;
        }

        private void ensureCoProductIndex() {
            if (coProductIndexReady) return;
            coProductIndexReady = true;
            for (PersistentTaskQueue<Task> position : pendingPositions.values()) {
                boolean budgetAvailable = tryChargeCoProductIndexWork();
                if (!(position.head() instanceof DemandTask) || advancedDemands.containsKey(new QueueRef(position))) {
                    continue;
                }
                if (budgetAvailable) indexCoProductDemand(position, 1);
                else unindexedCoProductDemands.put(position.size(), position);
            }
        }

        private void indexCoProductDemand(PersistentTaskQueue<Task> position, int sign) {
            if (!(position.head() instanceof DemandTask demand)) return;
            QueueRef ref = new QueueRef(position);
            if (sign < 0) {
                unindexedCoProductDemands.remove(position.size());
                Set<MaterialRef> families = coProductRegistrations.remove(ref);
                if (families == null) return;
                coProductRegistrationUnits -= families.size();
                for (MaterialRef family : families) {
                    checkBudget();
                    NavigableMap<Integer, PersistentTaskQueue<Task>> entries = coProductDemands.get(family);
                    entries.remove(position.size());
                    if (entries.isEmpty()) coProductDemands.remove(family);
                }
                return;
            }
            Set<MaterialRef> outputs = coProductSummary(demand.ingredient());
            if (outputs == null || outputs.size() > maxSearchStates - coProductRegistrationUnits) {
                unindexedCoProductDemands.put(position.size(), position);
                return;
            }
            if (outputs.isEmpty()) return;
            Set<MaterialRef> families = new HashSet<>();
            for (MaterialRef output : outputs) {
                checkBudget();
                families.add(resourceFamily(output));
            }
            coProductRegistrations.put(ref, families);
            coProductRegistrationUnits += families.size();
            for (MaterialRef family : families) {
                coProductDemands.computeIfAbsent(family, ignored -> new TreeMap<>()).put(position.size(), position);
            }
        }

        private PersistentTaskQueue<Task> nextCoProductDemand(IngredientRef blocked, int before) {
            Map.Entry<Integer, PersistentTaskQueue<Task>> best = unindexedCoProductDemands.lowerEntry(before);
            for (MaterialRef alternative : blocked.alternatives()) {
                chargeCoProductWork();
                NavigableMap<Integer, PersistentTaskQueue<Task>> entries = coProductDemands.get(resourceFamily(alternative));
                if (entries == null) continue;
                var entry = entries.lowerEntry(before);
                if (entry != null && (best == null || entry.getKey() > best.getKey())) best = entry;
            }
            return best == null ? null : best.getValue();
        }

        private void markAdvanced(PersistentTaskQueue<Task> position, boolean advanced) {
            QueueRef ref = new QueueRef(position);
            if (advanced) {
                if (pendingPositions.get(position.size()) == position) indexVisibleTask(position, -1);
                advancedDemands = advancedDemands.with(ref, true);
            } else {
                advancedDemands = advancedDemands.with(ref, null);
                if (pendingPositions.get(position.size()) == position) indexVisibleTask(position, 1);
            }
        }

        /** 仅探测后续合法需求的生产依赖；实际数量、偏好和可行性仍由原搜索决定。 */
        private boolean canProduceCoProduct(IngredientRef later, IngredientRef blocked) {
            Set<MaterialRef> summary = coProductSummary(later);
            if (summary != null) {
                for (MaterialRef output : summary) {
                    chargeCoProductWork();
                    if (matchesIngredient(output, blocked)) return true;
                }
                return false;
            }
            ArrayDeque<IngredientRef> pending = new ArrayDeque<>();
            Set<CandidateLookup> visited = new HashSet<>();
            pending.add(later);
            while (!pending.isEmpty()) {
                checkBudget();
                IngredientRef input = pending.removeFirst();
                if (!input.recursive() || input.patternBoundary() != null) continue;
                for (int i = 0; i < input.alternatives().size(); i++) {
                    MaterialRef material = input.alternatives().get(i);
                    NbtMatchMode mode = input.modeAt(i);
                    if (!visited.add(new CandidateLookup(material, mode))
                            || preferences.isNoRecipe(material)) continue;
                    chargeSearchState();
                    for (RecipeNode recipe : preferForcedCandidate(material, candidates(material, mode))) {
                        checkBudget();
                        chargeSearchState();
                        if (preferences.excludes(recipe.recipeId())) continue;
                        for (MaterialRef output : recipe.guaranteedOutputs().keySet()) {
                            if (!output.equals(recipe.output()) && matchesIngredient(output, blocked)) return true;
                        }
                        pending.addAll(normalizedInputs(recipe));
                    }
                }
            }
            return false;
        }

        private Map<MaterialRef, Long> consumedAmounts(Map<MaterialRef, Long> previous) {
            Map<MaterialRef, Long> consumed = new LinkedHashMap<>();
            previous.forEach((material, before) -> {
                long amount = before - stock.getOrDefault(material, 0L);
                if (amount > 0L) consumed.put(material, amount);
            });
            return consumed;
        }

        private void recordFailure(DemandTask demand,
                                   PersistentTaskQueue<Task> pending,
                                   FailureReason reason,
                                   @Nullable MaterialRef cycleTarget,
                                   @Nullable RecipeNode rejectedRecipe,
                                   @Nullable RecipeNode forwardRecipe) {
            if (reason == FailureReason.MISSING_INPUTS) {
                sawMissingInputFailure = true;
            } else if (reason == FailureReason.CYCLE) {
                cycleFailures++;
            }
            int depth = resolving.size();
            if (depth < bestFailureDepth) return;
            // 调用方可能索引的是去掉当前需求的队尾，先对齐再读取精确的完成任务数。
            indexPending(pending);
            int partialSize = steps.size() + pendingRecipeCount;
            if (depth == bestFailureDepth && partialSize <= bestFailureStepCount) return;
            if (captureDraft && flow.size() > bestDraft.size()) bestDraft = List.copyOf(flow);
            boolean deferPrefix = partialSize > EAGER_FAILURE_STEP_LIMIT;
            List<PlannedStep> partial = deferPrefix ? new ArrayList<>(pendingRecipeCount) : new ArrayList<>(steps);
            for (Task task : pending) {
                if (task instanceof CompleteRecipeTask completion) {
                    partial.add(new PlannedStep(completion.recipeId(), completion.batches(),
                            completion.output().constrainedNbt() ? completion.output()
                                    : completion.recipe().executionOutput()));
                }
            }
            bestFailureDepth = depth;
            if (deferPrefix) {
                var snapshot = bestFailureSteps instanceof FailureStepSnapshot<PlannedStep> previous
                        ? previous : new FailureStepSnapshot<>(steps);
                snapshot.capture(partial);
                bestFailureSteps = snapshot;
            } else {
                bestFailureSteps = List.copyOf(partial);
            }
            bestFailureStepCount = bestFailureSteps.size();
            deepestFailure = demand.ingredient();
            deepestFailureReason = reason;
            deepestCycleTrace = reason == FailureReason.CYCLE
                    ? buildCycleTrace(demand, pending, cycleTarget, rejectedRecipe, forwardRecipe) : null;
        }

        private CycleTrace buildCycleTrace(DemandTask demand,
                                           PersistentTaskQueue<Task> pending,
                                           @Nullable MaterialRef ancestor,
                                           @Nullable RecipeNode rejectedRecipe,
                                           @Nullable RecipeNode forwardRecipe) {
            if (forwardRecipe != null && rejectedRecipe != null && ancestor != null) {
                return new CycleTrace(rejectedRecipe.output(),
                        List.of(rejectedRecipe.recipeId(), forwardRecipe.recipeId()),
                        List.of(ancestor, rejectedRecipe.output(), ancestor));
            }
            MaterialRef blocked = rejectedRecipe != null ? rejectedRecipe.output()
                    : ancestor != null ? ancestor : demand.ingredient().alternatives().get(0);
            Map<Integer, CompleteRecipeTask> pendingRecipes = new HashMap<>();
            for (Task task : pending) {
                if (task instanceof CompleteRecipeTask completion) {
                    pendingRecipes.put(completion.node(), completion);
                }
            }
            Set<ResourceLocation> involved = new LinkedHashSet<>();
            List<MaterialRef> chain = new ArrayList<>();
            if (ancestor != null) chain.add(ancestor);
            if (rejectedRecipe != null) {
                involved.add(rejectedRecipe.recipeId());
                chain.add(rejectedRecipe.output());
            }
            // 队列还包含兄弟分支；只沿需求的消费节点回溯，找到环入口就停止。
            int consumer = demand.consumer();
            CompleteRecipeTask completion;
            while ((completion = pendingRecipes.get(consumer)) != null) {
                involved.add(completion.recipeId());
                chain.add(completion.resolvingMaterial());
                if (completion.resolvingMaterial().equals(ancestor)) {
                    Collections.reverse(chain);
                    return new CycleTrace(blocked, List.copyOf(involved), chain);
                }
                if (completion.demand() == null) break;
                consumer = completion.demand().consumer();
            }
            if (ancestor != null && activeRootOutputs.contains(ancestor)) {
                chain.add(ancestor);
                Collections.reverse(chain);
                return new CycleTrace(blocked, List.copyOf(involved), chain);
            }
            return new CycleTrace(blocked,
                    rejectedRecipe == null ? List.of() : List.of(rejectedRecipe.recipeId()), List.of());
        }

        /** 标签可合并多种库存；尽量留出后续精确需求，避免被宽泛标签先消耗。 */
        private Map<MaterialRef, Long> consumeAcrossAlternatives(
                IngredientRef ingredient, PersistentTaskQueue<Task> rest) {
            List<MaterialRef> stocked = ingredient.alternatives().stream()
                    .filter(material -> stock.getOrDefault(material, 0L) > 0L)
                    .sorted(Comparator
                            .comparingInt((MaterialRef material) ->
                                    variantPreferences.rank(material.itemId()))
                            .thenComparing(Comparator.comparingLong(
                                    (MaterialRef material) -> unreservedStock(rest, material))
                                    .reversed())
                            .thenComparing(Comparator.comparingLong(
                                    (MaterialRef material) ->
                                            stock.getOrDefault(material, 0L)).reversed()))
                    .toList();
            if (stocked.size() < 2) return null;

            long total = 0L;
            for (MaterialRef material : stocked) {
                total = saturatedAdd(total, stock.getOrDefault(material, 0L));
                if (total >= ingredient.count()) break;
            }
            if (total < ingredient.count()) return null;

            Map<MaterialRef, Long> previous = consumeStocked(
                    stocked, ingredient.count(), rest);
            int contributors = previous.size();
            if (contributors > 1) return previous;
            previous.forEach(this::setStock);
            return null;
        }

        private Map<MaterialRef, Long> consumeMatchingVariants(
                IngredientRef ingredient, PersistentTaskQueue<Task> rest) {
            indexPending(rest);
            StockMatch match = stockMatch(ingredient);
            if (match != null) {
                if (!match.hasAtLeast(ingredient.count())) return null;
                Map<MaterialRef, Long> taken = new LinkedHashMap<>();
                long remaining = ingredient.count();
                List<StockedVariant> ordered = match.orderedVariants();
                // 顺序与旧排序一致；先形成分配，再写库存，避免迭代动态有序集合时修改它。
                for (int pass = 0; pass < 2 && remaining > 0; pass++) {
                    for (int i = 0, n = ordered.size(); i < n; i++) {
                        StockedVariant variant = ordered.get(i);
                        checkBudget();
                        long capacity = pass == 0 ? variant.unreserved()
                                : variant.count() - taken.getOrDefault(variant.material(), 0L);
                        long take = Math.min(capacity, remaining);
                        if (take <= 0) continue;
                        taken.merge(variant.material(), take, Long::sum);
                        remaining -= take;
                        if (remaining == 0) break;
                    }
                }
                Map<MaterialRef, Long> previous = new LinkedHashMap<>();
                taken.forEach((material, amount) -> {
                    long before = stock.getOrDefault(material, 0L);
                    previous.put(material, before);
                    setStock(material, before - amount);
                });
                return previous;
            }
            List<MaterialRef> stocked = matchingStock(ingredient)
                    .sorted(Comparator
                            .comparingInt((MaterialRef material) ->
                                    variantPreferences.rank(material.itemId()))
                            .thenComparing(Comparator.comparingLong(
                                    (MaterialRef material) -> unreservedStock(rest, material))
                                    .reversed())
                            .thenComparing(Comparator.comparingLong(
                                    (MaterialRef material) ->
                                            stock.getOrDefault(material, 0L)).reversed()))
                    .toList();
            long total = 0L;
            for (MaterialRef material : stocked) {
                total = saturatedAdd(total, stock.getOrDefault(material, 0L));
                if (total >= ingredient.count()) break;
            }
            if (total < ingredient.count()) return null;

            return consumeStocked(stocked, ingredient.count(), rest);
        }

        private Map<MaterialRef, Long> consumeStocked(
                List<MaterialRef> stocked, long count,
                PersistentTaskQueue<Task> rest) {
            long remaining = count;
            Map<MaterialRef, Long> previous = new HashMap<>();
            // 偏好只作用于后续精确需求之外的余量，不能牺牲计划可行性。
            for (int pass = 0; pass < 2 && remaining > 0; pass++) {
                for (MaterialRef material : stocked) {
                    long have = stock.getOrDefault(material, 0L);
                    long capacity = pass == 0
                            ? unreservedStock(rest, material)
                            : have;
                    long take = Math.min(capacity, remaining);
                    if (take <= 0) continue;
                    previous.putIfAbsent(material, have);
                    setStock(material, have - take);
                    remaining -= take;
                    if (remaining == 0) break;
                }
            }
            return previous;
        }

        private long unreservedStock(
                PersistentTaskQueue<Task> rest, MaterialRef material) {
            return Math.max(0L, stock.getOrDefault(material, 0L)
                    - singletonDemand(rest, material));
        }

        private long unreservedStockAcross(
                IngredientRef ingredient, PersistentTaskQueue<Task> rest) {
            if (isSingleExactPlain(ingredient)) {
                return unreservedStock(rest, ingredient.alternatives().get(0));
            }
            indexPending(rest);
            StockMatch match = stockMatch(ingredient);
            if (match != null) return match.unreservedClamped();
            long total = 0L;
            var matching = matchingStock(ingredient).iterator();
            while (matching.hasNext()) {
                MaterialRef material = matching.next();
                total = saturatedAdd(total, unreservedStock(rest, material));
            }
            return total;
        }

        private long singletonDemand(PersistentTaskQueue<Task> tasks, MaterialRef material) {
            indexPending(tasks);
            BigInteger count = pendingDemands.get(material);
            return count == null ? 0L : count.min(BigInteger.valueOf(Long.MAX_VALUE)).longValue();
        }

        /** 共享队尾不变，只增删分支前缀；回退时同样更新，不能复用过期的预留量。 */
        private void indexPending(PersistentTaskQueue<Task> target) {
            PersistentTaskQueue<Task> previous = indexedPending;
            PersistentTaskQueue<Task> next = target;
            ArrayDeque<PersistentTaskQueue<Task>> added = new ArrayDeque<>();
            while (previous != next && !(previous.isEmpty() && next.isEmpty())) {
                if (previous.size() >= next.size() && !previous.isEmpty()) {
                    indexTask(previous, -1);
                    previous = previous.tail();
                } else {
                    added.push(next);
                    next = next.tail();
                }
            }
            while (!added.isEmpty()) indexTask(added.pop(), 1);
            indexedPending = target;
        }

        private void indexTask(PersistentTaskQueue<Task> position, int sign) {
            if (sign > 0) pendingPositions.put(position.size(), position);
            else pendingPositions.remove(position.size());
            if (!advancedDemands.containsKey(new QueueRef(position))) indexVisibleTask(position, sign);
        }

        private void indexVisibleTask(PersistentTaskQueue<Task> position, int sign) {
            Task task = position.head();
            if (coProductIndexReady) indexCoProductDemand(position, sign);
            if (task instanceof CompleteRecipeTask) {
                pendingRecipeCount += sign;
            } else if (task instanceof DemandTask demand && !demand.supplyOnly()
                    && demand.ingredient().transition() == null
                    && demand.ingredient().alternatives().size() == 1) {
                MaterialRef material = demand.ingredient().alternatives().get(0);
                // 极大需求相加后再回退仍须精确，饱和加法在这里不可逆。
                BigInteger delta = BigInteger.valueOf(demand.ingredient().count());
                BigInteger value = pendingDemands.getOrDefault(material, BigInteger.ZERO)
                        .add(sign > 0 ? delta : delta.negate());
                if (value.signum() == 0) pendingDemands.remove(material);
                else pendingDemands.put(material, value);
                refreshStockMatches(material);
            }
        }

        private PersistentTaskQueue<Task> recipeBranch(
                RecipeNode candidate, long batches, long consumeCount,
                PersistentTaskQueue<Task> rest, MaterialRef resolvingMaterial,
                DemandTask demand) {
            List<IngredientRef> inputs = normalizedInputs(candidate);
            int node = nextFlowNode++;
            PersistentTaskQueue<Task> branch = rest;
            branch = branch.prepend(new CompleteRecipeTask(candidate.output(),
                    candidate.outputCount(), consumeCount, candidate.recipeId(),
                    batches, resolvingMaterial, node, candidate, demand));
            DemandTask unavailable = null;
            // 先补齐其他输入，避免外层提前借走仍需被上游使用的催化剂。
            for (int index = inputs.size() - 1; index >= 0; index--) {
                IngredientRef input = inputs.get(index);
                if (input.role() == DemandRole.CATALYST) {
                    branch = branch.prepend(new DemandTask(input, node, index));
                }
            }
            for (int index = inputs.size() - 1; index >= 0; index--) {
                IngredientRef input = inputs.get(index);
                if (input.role() == DemandRole.CATALYST) continue;
                long scaled = scaledInputCount(input, batches);
                DemandTask port = new DemandTask(input.withCount(scaled), node, index);
                // 提前检查确定无法补充的缺料，避免枚举前面各个材料槽的库存组合。
                if (unavailable == null && index > 0 && isUnavailableLeaf(port.ingredient())) {
                    unavailable = port;
                } else {
                    branch = branch.prepend(port);
                }
            }
            return unavailable == null ? branch : branch.prepend(unavailable);
        }

        private boolean isUnavailableLeaf(IngredientRef input) {
            if (input.patternBoundary() != null || input.alternatives().size() != 1) return false;
            MaterialRef material = input.alternatives().get(0);
            return !graph.coProductsByItem().containsKey(material.itemId())
                    && candidates(material, NbtMatchMode.ANY).isEmpty()
                    && stockAcross(input) < input.count();
        }

        /** 标签先尝试有库存的变体，避免先扩展还需生产的候选。 */
        private List<MaterialRef> inventoryFirst(List<MaterialRef> alternatives) {
            if (alternatives.size() < 2) return alternatives;
            List<MaterialRef> ordered = new ArrayList<>(alternatives);
            // 大标签可能有数百个候选；到访分支时再检查可达性。
            ordered.sort(Comparator.comparingInt(this::stockAlternativeRank)
                    .thenComparingInt(material -> variantPreferences.rank(material.itemId())));
            return ordered;
        }

        /**
         * 玩家显式选择的是硬约束，不是排序提示。失败后回退到其他配方会让
         * UI 显示 B、执行却偷偷变成 A，并掩盖真正不可执行的循环。
         */
        private List<RecipeNode> preferForcedCandidate(MaterialRef wanted,
                                                       List<RecipeNode> candidates) {
            if (forcedRecipes.isEmpty()) return preferSavedCandidate(wanted, candidates);
            ResourceLocation forced = ForcedRecipeGraphProjector
                    .forcedRecipeFor(wanted, forcedRecipes);
            if (forced == null) return preferSavedCandidate(wanted, candidates);
            return candidates.stream().filter(candidate -> candidate.recipeId().equals(forced)).toList();
        }

        private List<RecipeNode> preferSavedCandidate(MaterialRef wanted,
                                                      List<RecipeNode> candidates) {
            ResourceLocation preferred = preferences.preferredRecipe(wanted);
            if (preferred == null || candidates.size() < 2) return candidates;
            for (int i = 0; i < candidates.size(); i++) {
                if (!candidates.get(i).recipeId().equals(preferred)) continue;
                if (i == 0) return candidates;
                List<RecipeNode> reordered = new ArrayList<>(candidates);
                RecipeNode selected = reordered.remove(i);
                reordered.add(0, selected);
                return reordered;
            }
            return candidates;
        }

        private boolean isForcedCandidate(MaterialRef wanted, RecipeNode candidate) {
            if (forcedRecipes.isEmpty()) return false;
            ResourceLocation forced = ForcedRecipeGraphProjector
                    .forcedRecipeFor(wanted, forcedRecipes);
            return forced != null && forced.equals(candidate.recipeId());
        }

        private int stockAlternativeRank(MaterialRef material) {
            if (stock.getOrDefault(material, 0L) > 0L) return 0;
            return 1;
        }

        private List<MaterialRef> productionFirst(List<MaterialRef> alternatives) {
            if (alternatives.size() < 2) return alternatives;
            List<MaterialRef> ordered = new ArrayList<>(alternatives);
            ordered.sort(Comparator
                    .comparingInt((MaterialRef material) ->
                            variantPreferences.rank(material.itemId()))
                    .thenComparingInt(this::stockAlternativeRank));
            return ordered;
        }

        /** 宽产物桶只有一条直接足料路线、其余路线单输入且毫无现货时，原覆盖率排序的首选已确定。 */
        @Nullable
        private RecipeNode uniqueStockedProducer(MaterialRef wanted, NbtMatchMode mode, long needed,
                                                 PersistentTaskQueue<Task> rest) {
            var bucket = candidates(wanted, mode);
            if (bucket.size() < REACHABILITY_PRECHECK_MIN_CANDIDATES
                    || preferences.preferredRecipe(wanted) != null
                    || !forcedRecipes.isEmpty() && ForcedRecipeGraphProjector.forcedRecipeFor(wanted, forcedRecipes) != null) return null;
            RecipeNode direct = null;
            for (RecipeNode candidate : bucket) {
                checkBudget();
                if (preferences.excludes(candidate.recipeId())
                        || terminalReverse != null && terminalReverse.rejects(candidate, this::checkBudget)) continue;
                var inputs = candidate.inputs();
                // 只用物品族索引证明零覆盖；有其他 NBT 变体也视为未知，交回完整排序。
                if (inputs.size() != 1 || inputs.get(0).alternatives().size() != 1) return null;
                if (variantsForItem(inputs.get(0).alternatives().get(0).itemId()).isEmpty()) continue;
                if (direct != null || RecoveryRoutePolicy.classify(candidate) != RecoveryRoutePolicy.NORMAL
                        || !coversWholeOrder(candidate, needed, rest)
                        || cycleRelation(candidate, resolving).consumesOnlyAncestor()) return null;
                direct = candidate;
            }
            return direct;
        }

        private List<RecipeNode> inventoryFirstCandidates(MaterialRef wanted,
                                                           boolean pruneUnseeded,
                                                           NbtMatchMode mode, long needed,
                                                           @Nullable PersistentTaskQueue<Task> rest) {
            List<RecipeNode> rawCandidates = candidates(wanted, mode);
            List<RecipeNode> candidates;
            if (preferences.excludedRecipes().isEmpty()) {
                candidates = rawCandidates;
            } else {
                candidates = new ArrayList<>(rawCandidates.size());
                for (int i = 0, n = rawCandidates.size(); i < n; i++) {
                    RecipeNode candidate = rawCandidates.get(i);
                    if (!preferences.excludes(candidate.recipeId())) candidates.add(candidate);
                }
            }
            // 样板边界不属于普通供给证明；不能据此剪掉尚未核准的下游候选。
            if (patternAware) pruneUnseeded = false;
            // 大候选集共享有界局部探测，避免首个分支先支付整图分析成本。
            boolean useReachability = pruneUnseeded
                    && candidates.size() >= REACHABILITY_PRECHECK_MIN_CANDIDATES;
            // 优先按对象身份缓存共享 IngredientRef，避免宽候选集反复对 32 替代项列表做 hashCode/equals。
            Map<IngredientRef, Long> counts = useReachability ? new IdentityHashMap<>() : null;
            List<RecipeNode> ordered = new ArrayList<>(candidates.size());
            Set<RecipeNode> partial = null;
            Set<MaterialRef> localProbeVisited = null;
            int[] localProbeNodes = null;
            List<IngredientRef> lastInputs = null;
            boolean lastSeeded = false;
            for (int i = 0, n = candidates.size(); i < n; i++) {
                RecipeNode candidate = candidates.get(i);
                if (counts != null) checkBudget();
                if (!pruneUnseeded || isForcedCandidate(wanted, candidate)
                        || hasAllInputsInStock(candidate, counts)) {
                    ordered.add(candidate);
                    continue;
                }
                // 同一轮候选之间库存不变；只共享输入完全相同的局部探测，不跨分支保留库存结论。
                boolean seeded;
                if (useReachability) {
                    seeded = reachability().canReach(candidate);
                } else {
                    if (!candidate.inputs().equals(lastInputs)) {
                        if (localProbeVisited == null) {
                            localProbeVisited = new HashSet<>();
                            localProbeNodes = new int[1];
                        }
                        lastInputs = candidate.inputs();
                        lastSeeded = hasLocalSeedPathReusable(candidate, localProbeVisited, localProbeNodes);
                    }
                    seeded = lastSeeded;
                }
                if (seeded) {
                    ordered.add(candidate);
                } else if (hasAnyInputInStock(candidate)) {
                    // 保留旧排序的次级候选及登记顺序，不再逐条扫描已选中的配方。
                    if (partial == null) partial = new LinkedHashSet<>();
                    partial.add(candidate);
                }
            }
            if (partial != null) ordered.addAll(partial);
            if (ordered.size() < 2) return preferForcedCandidate(wanted, ordered);
            int size = ordered.size();
            boolean rankWholeOrder = wholeOrderStockRanking && needed > 0L && rest != null;
            if (size >= 8 && !rankWholeOrder && (!useReachability || reachability == null)
                    && sameRankingInputs(ordered)) {
                // 各评分项相同，只剩配方 ID 的文本顺序。仍保留所有候选供后续回退和强制选择。
                ordered.sort((a, b) -> {
                    var left = a.recipeId();
                    var right = b.recipeId();
                    return left.getNamespace().equals(right.getNamespace())
                            ? left.getPath().compareTo(right.getPath()) : left.toString().compareTo(right.toString());
                });
                return preferForcedCandidate(wanted, ordered);
            }
            CandidateScore[] scores = new CandidateScore[size];
            // 同批候选往往共用相同输入组；先按对象身份再按值缓存依赖深度，避免宽候选反复计算。
            Map<IngredientRef, Integer> sortInputDepthCache = size >= 8 ? new IdentityHashMap<>() : null;
            // 仅当本轮已实际构建 reachability 时才比较其深度；否则所有候选深度恒为 UNREACHABLE_DEPTH，避免无谓扫描库存。
            SeededReachability activeReachability = useReachability ? reachability : null;
            Set<MaterialRef> scratchVisiting = new HashSet<>();
            for (int i = 0; i < size; i++) {
                RecipeNode candidate = ordered.get(i);
                boolean stocked = rankWholeOrder && coversWholeOrder(candidate, needed, rest);
                int rDepth = activeReachability != null ? activeReachability.depth(candidate) : 0;
                scores[i] = new CandidateScore(candidate, counts, stocked, rDepth, sortInputDepthCache, scratchVisiting);
            }
            Arrays.sort(scores, (a, b) -> {
                if (rankWholeOrder && a.wholeOrderStocked != b.wholeOrderStocked) {
                    return a.wholeOrderStocked ? -1 : 1;
                }
                int cmp = Double.compare(b.coverage, a.coverage);
                if (cmp != 0) return cmp;
                if (activeReachability != null) {
                    cmp = Integer.compare(a.reachabilityDepth, b.reachabilityDepth);
                    if (cmp != 0) return cmp;
                }
                cmp = Integer.compare(a.dependencyCost(), b.dependencyCost());
                if (cmp != 0) return cmp;
                cmp = Long.compare(b.candidate.outputCount(), a.candidate.outputCount());
                if (cmp != 0) return cmp;
                cmp = Integer.compare(a.distinctInputGroups(), b.distinctInputGroups());
                if (cmp != 0) return cmp;
                cmp = Integer.compare(a.alternativeCount(), b.alternativeCount());
                if (cmp != 0) return cmp;
                var left = a.candidate.recipeId();
                var right = b.candidate.recipeId();
                return left.getNamespace().equals(right.getNamespace())
                        ? left.getPath().compareTo(right.getPath()) : a.recipeId().compareTo(b.recipeId());
            });
            for (int i = 0; i < size; i++) ordered.set(i, scores[i].candidate);
            var preferred = preferForcedCandidate(wanted, ordered);
            if (preferred.size() > 1) {
                boolean hasSpecial = false;
                for (int i = 0, n = preferred.size(); i < n; i++) {
                    if (RecoveryRoutePolicy.classify(preferred.get(i)) != RecoveryRoutePolicy.NORMAL) {
                        hasSpecial = true;
                        break;
                    }
                }
                if (hasSpecial) {
                    preferred.sort(Comparator.comparing(RecoveryRoutePolicy::classify));
                }
            }
            return preferred;
        }

        private boolean sameRankingInputs(List<RecipeNode> ordered) {
            var first = ordered.get(0);
            for (var candidate : ordered) {
                checkBudget();
                if (candidate.outputCount() != first.outputCount()
                        || RecoveryRoutePolicy.classify(candidate) != RecoveryRoutePolicy.NORMAL
                        || !first.inputs().equals(candidate.inputs())) return false;
            }
            return true;
        }

        private boolean hasLocalSeedPathReusable(RecipeNode candidate, Set<MaterialRef> visiting, int[] nodes) {
            visiting.clear();
            nodes[0] = limits.seedProbeMaxNodes();
            return hasLocalSeedPath(candidate, visiting, nodes);
        }

        /** 只给独立、精确的现货槽提档；没有提档不是缺料证明。 */
        private boolean coversWholeOrder(RecipeNode candidate, long needed, PersistentTaskQueue<Task> rest) {
            checkBudget();
            MaterialRef output = candidate.output();
            if (output.runtimeNbt() || output.constrainedNbt() || candidate.dynamicIdentityTargetable()
                    || !candidate.magicCosts().isEmpty()) return false;
            long batches = batchesFor(needed, candidate.outputCount());
            if (batches > Long.MAX_VALUE / candidate.outputCount()) return false;
            List<IngredientRef> inputs = normalizedInputs(candidate);
            Set<MaterialRef> seen = inputs.size() > 1 ? new HashSet<>() : null;
            for (IngredientRef input : inputs) {
                if (input.nbtMatchMode() != NbtMatchMode.EXACT || input.alternatives().size() != 1
                        || input.role() != DemandRole.CONSUMED && input.role() != DemandRole.CATALYST) return false;
                MaterialRef material = input.alternatives().get(0);
                if (material.runtimeNbt() || material.constrainedNbt()
                        || SelfAmplifyingRecipePolicy.isSelfInput(input, output)
                        || seen != null && !seen.add(material)) return false;
                long available = unreservedStock(rest, material);
                // 用除法避免极大订单溢出；可复用催化剂只借一批的数量。
                if (available / input.count() < (input.role() == DemandRole.CATALYST ? 1L : batches)) return false;
            }
            return true;
        }

        private final class CandidateScore {
            private final RecipeNode candidate;
            private final double coverage;
            private final boolean wholeOrderStocked;
            private final int reachabilityDepth;
            @Nullable
            private final Map<IngredientRef, Integer> inputDepthCache;
            private final Set<MaterialRef> scratchVisiting;
            private int dependencyCost = -1;
            private int distinctGroups = -1;
            private int alternativeCount = -1;
            private String recipeId;

            private CandidateScore(RecipeNode candidate, @Nullable Map<IngredientRef, Long> counts,
                                   boolean wholeOrderStocked, int reachabilityDepth,
                                   @Nullable Map<IngredientRef, Integer> inputDepthCache,
                                   Set<MaterialRef> scratchVisiting) {
                this.candidate = candidate;
                this.coverage = inputStockCoverage(candidate, counts);
                this.wholeOrderStocked = wholeOrderStocked;
                this.reachabilityDepth = reachabilityDepth;
                this.inputDepthCache = inputDepthCache;
                this.scratchVisiting = scratchVisiting;
            }

            private int dependencyCost() {
                if (dependencyCost < 0) {
                    scratchVisiting.clear();
                    dependencyCost = dependencyDepth(candidate, scratchVisiting, inputDepthCache);
                }
                return dependencyCost;
            }

            private int distinctInputGroups() {
                if (distinctGroups < 0) distinctGroups = PureRecipePlanner.Search.this.distinctInputGroups(candidate);
                return distinctGroups;
            }

            private int alternativeCount() {
                if (alternativeCount < 0) alternativeCount = inputAlternativeCount(candidate);
                return alternativeCount;
            }

            private String recipeId() {
                if (recipeId == null) recipeId = candidate.recipeId().toString();
                return recipeId;
            }
        }

        /** 用现货计算候选依赖层数的下界。循环或未知产物只增加排序代价，不得据此拒绝候选。 */
        private int dependencyDepth(RecipeNode candidate, Set<MaterialRef> visiting,
                                    @Nullable Map<IngredientRef, Integer> inputDepthCache) {
            checkBudget();
            int best = Integer.MAX_VALUE / 4;
            for (IngredientRef input : normalizedInputs(candidate)) {
                if (input.role() == DemandRole.CATALYST || input.patternBoundary() != null) continue;
                Integer cachedInput = inputDepthCache != null && visiting.isEmpty()
                        ? inputDepthCache.get(input) : null;
                int inputDepth;
                if (cachedInput != null) {
                    inputDepth = cachedInput;
                } else {
                    inputDepth = Integer.MAX_VALUE / 4;
                    for (MaterialRef alternative : input.alternatives()) {
                        inputDepth = Math.min(inputDepth, materialProducerDepth(alternative, visiting));
                        if (inputDepth == 0) break;
                    }
                    if (inputDepthCache != null && visiting.isEmpty()) {
                        inputDepthCache.put(input, inputDepth);
                    }
                }
                if (inputDepth >= Integer.MAX_VALUE / 4) return inputDepth;
                best = Math.max(best == Integer.MAX_VALUE / 4 ? 0 : best, inputDepth);
            }
            return best == Integer.MAX_VALUE / 4 ? 0 : best + 1;
        }

        private int materialProducerDepth(MaterialRef material, Set<MaterialRef> visiting) {
            if (sourceBudget != null && sourceBudget.count(material, 1L) > 0L) return 0;
            Integer cached = producerDepthCache.get(material);
            if (cached != null) return cached;
            if (stock.getOrDefault(material, 0L) > 0L) return 0;
            // 排序只需知道是否有同类现货，无须构造配料或建立完整的选材排序索引。
            for (MaterialRef stocked : variantsForItem(material.itemId())) {
                checkBudget();
                if (stock.getOrDefault(stocked, 0L) > 0L
                        && ImmutableRecipeGraphProjector.matchesAlternative(stocked, material, NbtMatchMode.ANY)) {
                    return 0;
                }
            }
            if (material.runtimeNbt() || visiting.size() >= limits.auxiliaryMaxDepth()
                    || !visiting.add(material)
                    || !producerDepthVisiting.add(material)) {
                return Integer.MAX_VALUE / 4;
            }
            int best = Integer.MAX_VALUE / 4;
            try {
                for (RecipeNode producer : candidates(material, NbtMatchMode.ANY)) {
                    best = Math.min(best, dependencyDepth(producer, visiting, null));
                }
            } finally {
                visiting.remove(material);
                producerDepthVisiting.remove(material);
            }
            if (best < Integer.MAX_VALUE / 4) best++;
            producerDepthCache.put(material, best);
            return best;
        }

        private int distinctInputGroups(RecipeNode candidate) {
            return normalizedInputs(candidate).size();
        }

        private int inputAlternativeCount(RecipeNode candidate) {
            int sum = 0;
            List<IngredientRef> inputs = normalizedInputs(candidate);
            for (int i = 0, n = inputs.size(); i < n; i++) {
                sum += inputs.get(i).alternatives().size();
            }
            return sum;
        }

        private long rankingStock(IngredientRef input, @Nullable Map<IngredientRef, Long> counts) {
            if (counts == null) return stockAcross(input);
            Long cached = counts.get(input);
            if (cached != null) return cached;
            long value = stockAcross(input);
            counts.put(input, value);
            return value;
        }

        private boolean hasAllInputsInStock(RecipeNode candidate, @Nullable Map<IngredientRef, Long> counts) {
            List<IngredientRef> inputs = candidate.inputs();
            for (int i = 0, n = inputs.size(); i < n; i++) {
                IngredientRef input = inputs.get(i);
                if (rankingStock(input, counts) < input.count()) return false;
            }
            return true;
        }

        /**
         * 先尝试不依赖当前祖先产物的正向配方，再尝试反向转换。
         * 不直接禁用反向转换，因为它也可能是有净增益的合法放大链，
         * 例如 1 shard -> 1 cluster -> 2 shard。
         */
        private List<RecipeNode> preferNonCyclicCandidates(List<RecipeNode> candidates, @Nullable RecipeNode consumer) {
            if (candidates.isEmpty()) return candidates;
            List<RecipeNode> forward = new ArrayList<>(candidates.size());
            List<RecipeNode> reverse = new ArrayList<>(0);
            for (RecipeNode candidate : candidates) {
                if (terminalReverse != null && terminalReverse.rejects(candidate, this::checkBudget)) continue;
                CandidateCycleRelation relation = cycleRelation(candidate, resolving);
                if (consumer != null && relation.consumesOnlyAncestor()
                        && TerminalReverseRecipePolicy.reverses(candidate, consumer, this::checkBudget)) continue;
                if (isZeroGainResolvingCycle(candidate, relation.ancestorInputs())) continue;
                (relation.consumesOnlyAncestor() ? reverse : forward).add(candidate);
            }
            forward.addAll(reverse);
            return forward;
        }

        /**
         * 拒绝一步闭合且没有净增益的反向环，例如
         * 1 个 9x -> 9 个 8x -> 1 个 9x。
         * 若反向转换会产生额外材料，则仍允许，以支持合法种子放大。
         */
        private boolean isZeroGainResolvingCycle(RecipeNode candidate,
                                                 List<AncestorInput> ancestorInputs) {
            if (ancestorInputs.isEmpty()) return false;
            for (AncestorInput ancestorInput : ancestorInputs) {
                for (RecipeNode back : candidates(ancestorInput.material(), NbtMatchMode.ANY)) {
                    for (IngredientRef backInput : back.inputs()) {
                        if (backInput.role() == DemandRole.CATALYST
                                || backInput.count() <= 0
                                || !SelfAmplifyingRecipePolicy.isSelfInput(backInput, candidate.output())) continue;
                        if (candidate.outputCount() < backInput.count()
                                || candidate.outputCount() % backInput.count() != 0L) {
                            continue;
                        }
                        long returnedBatches = candidate.outputCount() / backInput.count();
                        long returnedAncestor = returnedBatches * back.outputCount();
                        if (returnedAncestor <= ancestorInput.count()) return true;
                    }
                }
            }
            return false;
        }

        private List<RecipeNode> candidates(MaterialRef wanted, NbtMatchMode mode) {
            return candidateCache.computeIfAbsent(new CandidateLookup(wanted, mode),
                    lookup -> ImmutableRecipeGraphProjector.candidates(
                            graph, lookup.material(), lookup.mode()));
        }

        private static boolean hasWholeBatchSlot(RecipeNode recipe) {
            for (IngredientRef input : recipe.inputs()) {
                if (input.slotBinding() == MachineSlotBinding.WHOLE_BATCH) return true;
            }
            return false;
        }

        private static boolean canSplitMachineOperations(RecipeNode recipe) {
            for (IngredientRef input : recipe.inputs()) {
                if (input.slotBinding() != null) return true;
            }
            return false;
        }

        private List<IngredientRef> normalizedInputs(RecipeNode recipe) {
            List<IngredientRef> raw = recipe.inputs();
            if (raw.size() < 2) return raw;
            List<IngredientRef> fast = normalizedInputByList.get(raw);
            if (fast != null) return fast;
            InputListIdentity key = new InputListIdentity(raw);
            List<IngredientRef> cached = normalizedInputCache.get(key);
            if (cached != null) {
                normalizedInputByList.put(raw, cached);
                return cached;
            }
            List<IngredientRef> merged = PureDemandNormalizer.mergeEquivalent(raw);
            normalizedInputCache.put(key, merged);
            normalizedInputByList.put(raw, merged);
            return merged;
        }

        private boolean hasAnyInputInStock(RecipeNode candidate) {
            List<IngredientRef> inputs = candidate.inputs();
            for (int i = 0, n = inputs.size(); i < n; i++) {
                List<MaterialRef> alts = inputs.get(i).alternatives();
                for (int j = 0, m = alts.size(); j < m; j++) {
                    if (stock.getOrDefault(alts.get(j), 0L) > 0L) return true;
                }
            }
            return false;
        }

        /** 只检查少数候选的局部依赖，不读取整张请求图。 */
        private boolean hasLocalSeedPath(RecipeNode candidate, Set<MaterialRef> visiting,
                                         int[] remainingNodes) {
            for (IngredientRef input : normalizedInputs(candidate)) {
                boolean satisfied = false;
                for (int i = 0; i < input.alternatives().size() && !satisfied; i++) {
                    satisfied = hasLocalSeed(input, i, visiting, remainingNodes);
                }
                if (!satisfied) return false;
            }
            return true;
        }

        private boolean hasLocalSeed(IngredientRef input, int index,
                                     Set<MaterialRef> visiting, int[] remainingNodes) {
            var material = input.alternatives().get(index);
            var mode = input.modeAt(index);
            var seed = input.alternatives().size() == 1 && input.transition() == null
                    ? input : new IngredientRef(List.of(material), 1, mode, DemandRole.CONSUMED);
            // 后续需求可能产出保证副产物，留给主搜索验证供料和执行顺序。
            if (stockAcross(seed) > 0 || canReceiveCoProduct(seed)) return true;
            // 循环和动态产物交给主求解器；这里不能把不确定路径判成缺料。
            if (material.runtimeNbt() || remainingNodes[0]-- <= 0
                    || !visiting.add(material)) return true;
            try {
                // 与随后实际展开共享冻结图的精确候选，避免同一个 NBT 桶在相邻探测中反复匹配。
                List<RecipeNode> producers = candidates(material, mode);
                for (int i = 0; i < producers.size(); i++) {
                    if (hasLocalSeedPath(producers.get(i), visiting, remainingNodes)) return true;
                }
                return false;
            } finally {
                visiting.remove(material);
            }
        }

        private SeededReachability reachability() {
            if (reachability == null) {
                reachability = new SeededReachability(graph, initialStock, this::checkBudget);
            }
            return reachability;
        }

        /** 排序提示只复用在当前 Search；路线的操作预算由每次 canReach 调用传入。 */
        private SeededReachability routeReachability(Runnable budgetCheck) {
            budgetCheck.run();
            return reachability();
        }

        private double inputStockCoverage(RecipeNode candidate, @Nullable Map<IngredientRef, Long> counts) {
            if (sourceBudget != null) {
                return quotedCoverage(graph, candidate, normalizedInputs(candidate), 1L,
                        this::stockAcross, sourceBudget, this::checkBudget);
            }
            long required = 0L;
            long covered = 0L;
            for (IngredientRef input : normalizedInputs(candidate)) {
                required += input.count();
                covered += Math.min(input.count(), rankingStock(input, counts));
            }
            return required <= 0L ? 1.0D : (double) covered / (double) required;
        }

        /**
         * 某个未满足的输入只能反向取得时，返回该输入的反向配方，供剪枝和诊断使用。
         */
        @Nullable
        private RecipeNode unseededReverseProducer(RecipeNode candidate, MaterialRef wanted, long batches) {
            if (stock.getOrDefault(wanted, 0L) > 0L) return null;
            for (IngredientRef input : normalizedInputs(candidate)) {
                if (input.role() == DemandRole.CATALYST) continue;
                long required = scaledInputCount(input, batches);
                if (required <= stockAcross(input)) continue;
                // 其他待办配方可能提供保证副产物，不能仅凭主产物索引判定它只能反向取得。
                if (canReceiveCoProduct(input)) continue;
                RecipeNode reverse = null;
                for (MaterialRef alternative : input.alternatives()) {
                    List<RecipeNode> producers = graph.recipesByOutput()
                            .getOrDefault(alternative, List.of());
                    if (producers.isEmpty() || producers.stream().anyMatch(producer ->
                            producer.inputs().stream().noneMatch(ingredient ->
                                    SelfAmplifyingRecipePolicy.isSelfInput(ingredient, wanted)))) {
                        reverse = null;
                        break;
                    }
                    if (reverse == null) reverse = producers.get(0);
                }
                if (reverse != null) return reverse;
            }
            return null;
        }

        private List<MaterialRef> variantsForItem(ResourceLocation itemId) {
            if (stockByItemReady) {
                return stockByItem.getOrDefault(itemId, List.of());
            }
            if (initialStock instanceof StockViews.FrozenStockMap frozen) {
                List<MaterialRef> baseVars = frozen.variantsByItem(itemId);
                List<MaterialRef> dyn = dynamicAddedByItem == null ? null : dynamicAddedByItem.get(itemId);
                if (dyn == null || dyn.isEmpty()) return baseVars;
                if (baseVars.isEmpty()) return dyn;
                List<MaterialRef> combined = new ArrayList<>(baseVars.size() + dyn.size());
                combined.addAll(baseVars);
                for (int i = 0, n = dyn.size(); i < n; i++) {
                    MaterialRef m = dyn.get(i);
                    if (!baseVars.contains(m)) combined.add(m);
                }
                return combined;
            }
            ensureStockByItemReady();
            return stockByItem.getOrDefault(itemId, List.of());
        }

        private int variantOrderOf(MaterialRef material) {
            Integer order = stockVariantOrder.get(material);
            if (order != null) return order;
            if (stockByItemReady) return Integer.MAX_VALUE;
            if (initialStock instanceof StockViews.FrozenStockMap) {
                List<MaterialRef> vars = variantsForItem(material.itemId());
                for (int i = 0, n = vars.size(); i < n; i++) {
                    MaterialRef v = vars.get(i);
                    stockVariantOrder.putIfAbsent(v, i);
                }
                return stockVariantOrder.getOrDefault(material, Integer.MAX_VALUE);
            }
            ensureStockByItemReady();
            return stockVariantOrder.getOrDefault(material, Integer.MAX_VALUE);
        }

        private void ensureStockByItemReady() {
            if (stockByItemReady) return;
            stockByItemReady = true;
            initialStock.forEach((material, count) -> {
                if (count != null && count > 0L) {
                    List<MaterialRef> variants = stockByItem.computeIfAbsent(material.itemId(), ignored -> new ArrayList<>(1));
                    if (!stockVariantOrder.containsKey(material)) {
                        stockVariantOrder.put(material, variants.size());
                        variants.add(material);
                    }
                }
            });
            if (dynamicAddedByItem != null) {
                dynamicAddedByItem.forEach((itemId, added) -> {
                    List<MaterialRef> variants = stockByItem.computeIfAbsent(itemId, ignored -> new ArrayList<>(added.size()));
                    for (MaterialRef m : added) {
                        if (!stockVariantOrder.containsKey(m)) {
                            stockVariantOrder.put(m, variants.size());
                            variants.add(m);
                        }
                    }
                });
                dynamicAddedByItem = null;
            }
        }

        private long stockAcross(IngredientRef ingredient) {
            if (isSingleExactPlain(ingredient)) {
                return stock.getOrDefault(ingredient.alternatives().get(0), 0L);
            }
            StockMatch match = stockMatch(ingredient);
            if (match != null) return match.totalClamped();
            if (ingredient.alternatives().size() == 1) {
                return stockAcrossItem(ingredient, ingredient.alternatives().get(0).itemId());
            }
            long total = 0L;
            for (ResourceLocation itemId : matchingItemIds(ingredient)) {
                total = saturatedAdd(total, stockAcrossItem(ingredient, itemId));
            }
            return total;
        }

        private long stockAcrossItem(IngredientRef ingredient, ResourceLocation itemId) {
            long total = 0L;
            for (MaterialRef material : variantsForItem(itemId)) {
                long count = stock.getOrDefault(material, 0L);
                if (count <= 0L) continue;
                checkBudget();
                if (matchesIngredient(material, ingredient)) total = saturatedAdd(total, count);
            }
            return total;
        }

        private List<ResourceLocation> matchingItemIds(IngredientRef ingredient) {
            List<MaterialRef> alternatives = ingredient.alternatives();
            if (alternatives.size() == 1) return List.of(alternatives.get(0).itemId());
            List<ResourceLocation> cached = matchingItemIndexes.get(alternatives);
            if (cached != null) return cached;
            Set<ResourceLocation> unique = new LinkedHashSet<>();
            for (MaterialRef alternative : alternatives) {
                checkBudget();
                unique.add(alternative.itemId());
            }
            List<ResourceLocation> itemIds = List.copyOf(unique);
            long units = 1L + alternatives.size() + itemIds.size();
            if (units <= MAX_MATCHING_ITEM_INDEX_UNITS - matchingItemIndexUnits) {
                matchingItemIndexes.put(alternatives, itemIds);
                matchingItemIndexUnits += (int) units;
            }
            return itemIds;
        }

        private Stream<MaterialRef> matchingStock(IngredientRef ingredient) {
            if (isSingleExactPlain(ingredient)) {
                MaterialRef exact = ingredient.alternatives().get(0);
                return stock.getOrDefault(exact, 0L) > 0L ? Stream.of(exact) : Stream.empty();
            }
            StockMatch match = stockMatch(ingredient);
            if (match != null) return match.members.keySet().stream()
                    .filter(material -> stock.getOrDefault(material, 0L) > 0L);
            return matchingItemIds(ingredient).stream()
                    .flatMap(itemId -> variantsForItem(itemId).stream())
                    .filter(material -> stock.getOrDefault(material, 0L) > 0L)
                    .filter(material -> {
                        checkBudget();
                        return matchesIngredient(material, ingredient);
                    });
        }

        private static boolean matchesIngredient(MaterialRef stocked, IngredientRef ingredient) {
            return ImmutableRecipeGraphProjector.matchesIngredient(stocked, ingredient);
        }

        private record StockedVariant(MaterialRef material, long count, long unreserved,
                                      int rank, int familyOrder, int variantOrder) {}

        private static final Comparator<StockedVariant> STOCKED_VARIANT_ORDER = Comparator
                .comparingInt(StockedVariant::rank)
                .thenComparing(Comparator.comparingLong(StockedVariant::unreserved).reversed())
                .thenComparing(Comparator.comparingLong(StockedVariant::count).reversed())
                .thenComparingInt(StockedVariant::familyOrder)
                .thenComparingInt(StockedVariant::variantOrder);

        /**
         * 匹配成员按语义复用：使用长整型快速路径累计（仅极端溢出时升级 BigInteger），
         * 且惰性排序（仅 consumeMatchingVariants 消费时才排序），避免热路径上的 TreeSet/BigInteger 分配。
         */
        private final class StockMatch {
            private final MatchKey key;
            private final IngredientRef ingredient;
            private final Map<MaterialRef, Integer> families = new LinkedHashMap<>();
            private final Map<MaterialRef, StockedVariant> members = new LinkedHashMap<>();
            private List<StockedVariant> orderedCache;
            private boolean orderedDirty = true;
            private long totalFast;
            @Nullable
            private BigInteger totalBig;
            private long unreservedFast;
            @Nullable
            private BigInteger unreservedBig;
            private int units;

            private StockMatch(IngredientRef ingredient) {
                this.ingredient = ingredient;
                this.key = MatchKey.of(ingredient);
                for (MaterialRef alternative : ingredient.alternatives()) {
                    checkBudget();
                    families.putIfAbsent(resourceFamily(alternative), families.size());
                }
                units = 1 + key.alternatives().size() + families.size();
            }

            private void addTotal(long delta) {
                if (delta == 0L) return;
                if (totalBig != null) {
                    totalBig = totalBig.add(BigInteger.valueOf(delta));
                    return;
                }
                if (delta > 0L && totalFast > Long.MAX_VALUE - delta) {
                    totalBig = BigInteger.valueOf(totalFast).add(BigInteger.valueOf(delta));
                } else {
                    totalFast += delta;
                }
            }

            private void addUnreserved(long delta) {
                if (delta == 0L) return;
                if (unreservedBig != null) {
                    unreservedBig = unreservedBig.add(BigInteger.valueOf(delta));
                    return;
                }
                if (delta > 0L && unreservedFast > Long.MAX_VALUE - delta) {
                    unreservedBig = BigInteger.valueOf(unreservedFast).add(BigInteger.valueOf(delta));
                } else {
                    unreservedFast += delta;
                }
            }

            private long totalClamped() {
                if (totalBig == null) return totalFast;
                return totalBig.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) >= 0
                        ? Long.MAX_VALUE : totalBig.longValue();
            }

            private long unreservedClamped() {
                if (unreservedBig == null) return unreservedFast;
                return unreservedBig.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) >= 0
                        ? Long.MAX_VALUE : unreservedBig.longValue();
            }

            private boolean hasAtLeast(long needed) {
                return totalBig == null ? totalFast >= needed
                        : totalBig.compareTo(BigInteger.valueOf(needed)) >= 0;
            }

            private List<StockedVariant> orderedVariants() {
                if (!orderedDirty && orderedCache != null) return orderedCache;
                List<StockedVariant> list = new ArrayList<>(members.size());
                for (StockedVariant v : members.values()) {
                    if (v.count() > 0L) list.add(v);
                }
                if (list.size() > 1) list.sort(STOCKED_VARIANT_ORDER);
                orderedCache = list;
                orderedDirty = false;
                return list;
            }

            private boolean update(MaterialRef material) {
                StockedVariant old = members.get(material);
                if (old == null) {
                    checkBudget();
                    if (!matchesIngredient(material, ingredient)) return false;
                    units++;
                } else {
                    addTotal(-old.count());
                    addUnreserved(-old.unreserved());
                }
                long count = stock.getOrDefault(material, 0L);
                BigInteger pendingBig = pendingDemands.get(material);
                long reserved = pendingBig == null ? 0L
                        : pendingBig.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) >= 0
                        ? Long.MAX_VALUE : pendingBig.longValue();
                long free = Math.max(0L, count - reserved);
                StockedVariant current = new StockedVariant(material, count, free,
                        variantPreferences.rank(material.itemId()), families.get(resourceFamily(material)),
                        variantOrderOf(material));
                members.put(material, current);
                orderedDirty = true;
                addTotal(count);
                addUnreserved(free);
                return old == null;
            }
        }

        private StockMatch stockMatch(IngredientRef ingredient) {
            if (ingredient.transition() != null) return null;
            MatchKey key = MatchKey.of(ingredient);
            StockMatch cached = stockMatches.get(key);
            if (cached != null) return cached;
            int limit = Math.min(maxSearchStates, PlanningLookupCache.DEFAULT_LIMITS.maxOutputVariants());
            if (stockMatchUnits >= limit) return null;
            StockMatch building = new StockMatch(ingredient);
            for (MaterialRef family : building.families.keySet()) {
                for (MaterialRef material : variantsForItem(family.itemId())) {
                    checkBudget();
                    if (material.kind() == family.kind()) building.update(material);
                    if (building.units > limit - stockMatchUnits) return null;
                }
            }
            if (building.units > limit - stockMatchUnits) return null;
            stockMatches.put(key, building);
            stockMatchUnits += building.units;
            for (MaterialRef family : building.families.keySet()) {
                stockMatchFamilies.computeIfAbsent(family, ignored -> new HashSet<>()).add(building);
            }
            return building;
        }

        private void refreshStockMatches(MaterialRef material) {
            if (stockMatchFamilies.isEmpty()) return;
            Set<StockMatch> affected = stockMatchFamilies.get(resourceFamily(material));
            if (affected == null) return;
            if (variantOrderOf(material) == Integer.MAX_VALUE && !stockVariantOrder.containsKey(material)) return;
            for (StockMatch match : List.copyOf(affected)) {
                checkBudget();
                if (match.update(material)) stockMatchUnits++;
                if (stockMatchUnits <= Math.min(maxSearchStates, PlanningLookupCache.DEFAULT_LIMITS.maxOutputVariants())) continue;
                stockMatches.remove(match.key);
                stockMatchUnits -= match.units;
                for (MaterialRef family : match.families.keySet()) {
                    Set<StockMatch> matches = stockMatchFamilies.get(family);
                    matches.remove(match);
                    if (matches.isEmpty()) stockMatchFamilies.remove(family);
                }
            }
        }

        /** 拒绝标签族内无净增益的循环，保留确实增产的路线。族外缺料交主求解器报告。 */
        private boolean isNonProductiveBroadFamilyConversion(
                RecipeNode candidate, List<MaterialRef> familyAlternatives, long batches) {
            if (familyAlternatives.size() < 2
                    || !familyAlternatives.contains(candidate.output())) return false;
            long produced = familyOutputCount(candidate, familyAlternatives, batches);
            if (produced <= 0L) return false;

            List<MaterialRef> familyKey = List.copyOf(familyAlternatives);
            BroadFamilyAnalysis analysis = broadFamilyAnalyses.computeIfAbsent(
                    familyKey, BroadFamilyAnalysis::new);
            long consumed = 0L;
            for (IngredientRef input : normalizedInputs(candidate)) {
                if (input.role() == DemandRole.CATALYST) continue;
                long required = scaledInputCount(input, batches);
                if (required <= 0L) continue;
                long cost = analysis.costForIngredient(input, required, new HashSet<>());
                if (cost >= FAMILY_COST_UNKNOWN) return false;
                consumed = Math.min(FAMILY_COST_UNKNOWN, consumed + cost);
                if (consumed >= produced) return true;
            }
            return consumed >= produced;
        }

        private record FamilyCostKey(MaterialRef material, long quantity) {}

        /** 同一标签的候选共用不依赖现货的族内成本。 */
        private final class BroadFamilyAnalysis {
            private final Set<MaterialRef> family;
            private final Map<FamilyCostKey, Long> memo = new HashMap<>();

            private BroadFamilyAnalysis(List<MaterialRef> family) {
                this.family = Set.copyOf(family);
            }

            private long costForIngredient(IngredientRef input, long quantity,
                                           Set<MaterialRef> visiting) {
                checkBudget();
                if (input.patternBoundary() != null) return FAMILY_COST_UNKNOWN;
                long best = FAMILY_COST_UNKNOWN;
                for (MaterialRef alternative : input.alternatives()) {
                    best = Math.min(best, costForMaterial(alternative, quantity, visiting));
                    if (best == 0L) break;
                }
                return best;
            }

            private long costForMaterial(MaterialRef material, long quantity,
                                         Set<MaterialRef> visiting) {
                checkBudget();
                if (quantity <= 0L) return 0L;
                if (family.contains(material)) return quantity;

                FamilyCostKey key = new FamilyCostKey(material, quantity);
                Long cached = memo.get(key);
                if (cached != null) return cached;
                if (!visiting.add(material)) return FAMILY_COST_UNKNOWN;

                long best = FAMILY_COST_UNKNOWN;
                try {
                    List<RecipeNode> producers = graph.recipesByOutput()
                            .getOrDefault(material, List.of());
                    // 族外叶子只算外部成本，不消耗标签族库存。
                    if (producers.isEmpty()) {
                        memo.put(key, 0L);
                        return 0L;
                    }
                    for (RecipeNode producer : producers) {
                        long producerBatches = (quantity + producer.outputCount() - 1L)
                                / producer.outputCount();
                        if (producerBatches <= 0L || producerBatches > Integer.MAX_VALUE) continue;
                        long cost = 0L;
                        for (IngredientRef input : normalizedInputs(producer)) {
                            if (input.role() == DemandRole.CATALYST) continue;
                            long scaled = scaledInputCount(input, producerBatches);
                            if (scaled <= 0L || scaled >= FAMILY_COST_UNKNOWN) {
                                cost = FAMILY_COST_UNKNOWN;
                                break;
                            }
                            long inputCost = costForIngredient(input, scaled, visiting);
                            cost = Math.min(FAMILY_COST_UNKNOWN, cost + inputCost);
                            if (cost >= FAMILY_COST_UNKNOWN) break;
                        }
                        best = Math.min(best, cost);
                        if (best == 0L) break;
                    }
                } finally {
                    visiting.remove(material);
                }
                if (best < FAMILY_COST_UNKNOWN) memo.put(key, best);
                return best;
            }
        }

        /** 所有聚合探测共用现有状态上限；用完交回搜索，保留原搜索的判定额度。 */
        private void checkAggregationBudget() {
            checkBudget();
            if (aggregationWork >= maxSearchStates || preferredBudgetExhausted()) {
                throw new DeterministicRecipePlanner.ProbeLimitReached();
            }
            aggregationWork++;
        }

        /** 请求级探测最多使用总额度的一半，且不挤占普通搜索剩余的一半；失败工作照常计费。 */
        private void checkRouteProbeBudget() {
            checkBudget();
            if (routeProbeWork >= maxSearchStates / 2 || expandedStates >= maxSearchStates / 2
                    || preferredBudgetExhausted()) {
                throw new DeterministicRecipePlanner.ProbeLimitReached();
            }
            routeProbeWork++;
            expandedStates++;
        }

        private void chargeSlotWork() {
            checkBudget();
            chargeSearchState();
        }

        private void chargeSearchState() {
            checkPreferredBudget();
            if (++expandedStates > maxSearchStates) throw new SearchLimitException();
        }

        private boolean preferredBudgetExhausted() {
            return preferredBranch != null && (long) expandedStates + aggregationWork >= preferredBranch.preferredWorkEnd;
        }

        private void checkPreferredBudget() {
            if (preferredBudgetExhausted()) throw new PreferredBranchLimit();
        }

        private void checkBudget() {
            PlanningThreadContext.throwIfCancelled();
            if (deadlineNanos != Long.MAX_VALUE
                    && nanoTime.getAsLong() - deadlineNanos >= 0L) {
                throw new TimeLimitException();
            }
        }

        private static long batchesFor(long needed, long outputCount) {
            if (outputCount <= 0 || needed <= 0L) return -1L;
            return needed / outputCount + (needed % outputCount == 0L ? 0L : 1L);
        }

        private static long selfConsumedPerBatch(RecipeNode candidate, MaterialRef output) {
            long consumed = 0;
            for (IngredientRef input : candidate.inputs()) {
                if (SelfAmplifyingRecipePolicy.isSelfInput(input, output)) {
                    consumed += input.count();
                }
            }
            return consumed;
        }

        private void setStock(MaterialRef material, long count) {
            long normalized = Math.max(0L, count);
            compilationCache.stockChanged(material, stock.getOrDefault(material, 0L), normalized);
            if (maxMemoizedFailures > 0) {
                if (normalized == initialStock.getOrDefault(material, 0L)) {
                    stockChanges = stockChanges.with(material, null);
                } else {
                    stockChanges = stockChanges.with(material, normalized);
                }
            }
            if (count <= 0L) {
                stock.remove(material);
            } else {
                stock.put(material, count);
                if (stockByItemReady) {
                    List<MaterialRef> variants = stockByItem.computeIfAbsent(
                            material.itemId(), ignored -> new ArrayList<>(1));
                    if (!stockVariantOrder.containsKey(material)) {
                        stockVariantOrder.put(material, variants.size());
                        variants.add(material);
                    }
                } else if (initialStock.getOrDefault(material, 0L) <= 0L) {
                    if (dynamicAddedByItem == null) dynamicAddedByItem = new HashMap<>(4);
                    List<MaterialRef> added = dynamicAddedByItem.computeIfAbsent(
                            material.itemId(), ignored -> new ArrayList<>(1));
                    if (!added.contains(material)) added.add(material);
                }
            }
            refreshStockMatches(material);
        }

        private void setResolving(MaterialRef material, boolean active) {
            if (active) resolving.add(material);
            else resolving.remove(material);
            if (maxMemoizedFailures > 0) resolvingState = resolvingState.with(material, active ? true : null);
        }
    }

    /** 主搜索确认缺料后，生成稳定的部分配方轨迹。 */
    private static final class PartialPlanBuilder {
        private static final long COST_UNKNOWN = Long.MAX_VALUE / 4L;

        private final ImmutableRecipeGraph graph;
        private final Map<MaterialRef, Long> baseStock;
        private final Map<MaterialRef, Long> stock = new HashMap<>();
        private final Map<ResourceLocation, Set<MaterialRef>> stockByItem = new HashMap<>();
        private Map<ResourceLocation, List<MaterialRef>> lazyBaseByItem;
        private final Set<MaterialRef> materializedMaterials = new HashSet<>();
        private final int maxSteps;
        private final List<PlannedStep> steps = new ArrayList<>();
        private final List<List<PreviewDemand>> inputs = new ArrayList<>();
        private final List<List<PreviewDemand>> rootDemands = new ArrayList<>();
        private List<IngredientRef> roots = List.of();
        private int openSteps;
        private boolean usedRestockBoundary;
        private final List<? extends String> restockMaterials = List.copyOf(RSIntegrationConfig.SERVER_SPEC.isLoaded()
                ? RSIntegrationConfig.RESTOCK_BOUNDARIES.get() : RSIntegrationConfig.RESTOCK_BOUNDARIES.getDefault());
        private final Map<MaterialRef, ArrayDeque<PreviewLot>> lots = new HashMap<>();
        private final Set<MaterialRef> visiting = new HashSet<>();
        private final Map<List<MaterialRef>, PartialFamilyCost> familyCosts = new HashMap<>();
        private final Map<CandidateLookup, List<RecipeNode>> candidateCache = new HashMap<>();
        private final Map<List<IngredientRef>, List<IngredientRef>> normalizedInputByList =
                new IdentityHashMap<>();
        private final Map<InputListIdentity, List<IngredientRef>> normalizedInputCache =
                new HashMap<>();
        private final Runnable budgetCheck;
        private final Map<ResourceLocation, ResourceLocation> forcedRecipes;
        private final PlanningPreferences preferences;
        private final PurePlannerLimits limits;
        private final Map<MissingKey, IngredientRef> missing = new LinkedHashMap<>();
        @Nullable private final FrozenMaterialBudget sourceBudget;
        private final boolean quotedDraft;
        // 只在缺料诊断中共享生产者。正式搜索的候选调度仍按原来的逐步顺序生成。
        @Nullable private PreviewBatches shared;
        private boolean mergedSteps;

        private PartialPlanBuilder(ImmutableRecipeGraph graph,
                                   Map<MaterialRef, Long> available,
                                   int maxSteps, Set<MaterialRef> activeRootOutputs,
                                   Runnable budgetCheck,
                                   Map<ResourceLocation, ResourceLocation> forcedRecipes,
                                   PlanningPreferences preferences, PurePlannerLimits limits,
                                   @Nullable FrozenMaterialBudget sourceBudget, boolean quotedDraft) {
            this.graph = graph;
            this.baseStock = available;
            this.sourceBudget = sourceBudget;
            this.quotedDraft = quotedDraft;
            this.limits = limits;
            this.maxSteps = Math.max(1, maxSteps);
            visiting.addAll(activeRootOutputs);
            this.budgetCheck = Objects.requireNonNull(budgetCheck, "budgetCheck");
            this.forcedRecipes = Map.copyOf(forcedRecipes);
            this.preferences = preferences == null
                    ? PlanningPreferences.empty() : preferences;
        }

        private long currentCount(MaterialRef material) {
            if (materializedMaterials.contains(material)) {
                return stock.getOrDefault(material, 0L);
            }
            Long base = baseStock.get(material);
            return base == null || base <= 0L ? 0L : base;
        }

        private void ensureMaterialized(MaterialRef material) {
            if (!materializedMaterials.add(material)) return;
            Long base = baseStock.get(material);
            if (base != null && base > 0L) {
                long previous = stock.getOrDefault(material, 0L);
                long added = Math.min(base, Long.MAX_VALUE - previous);
                if (added > 0L) {
                    stock.put(material, previous + added);
                    lots.computeIfAbsent(material, ignored -> new ArrayDeque<>())
                            .addFirst(new PreviewLot(-1, added));
                    stockByItem.computeIfAbsent(material.itemId(), ignored -> new LinkedHashSet<>())
                            .add(material);
                }
            }
        }

        private Collection<MaterialRef> variantsForItem(ResourceLocation itemId) {
            List<MaterialRef> baseVars;
            if (baseStock instanceof StockViews.FrozenStockMap frozen) {
                baseVars = frozen.variantsByItem(itemId);
            } else {
                if (lazyBaseByItem == null) {
                    Map<ResourceLocation, List<MaterialRef>> built = new HashMap<>();
                    baseStock.forEach((m, c) -> {
                        if (m != null && c != null && c > 0L) {
                            built.computeIfAbsent(m.itemId(), ignored -> new ArrayList<>(1)).add(m);
                        }
                    });
                    lazyBaseByItem = built;
                }
                baseVars = lazyBaseByItem.getOrDefault(itemId, List.of());
            }
            Set<MaterialRef> dyn = stockByItem.get(itemId);
            if (dyn == null || dyn.isEmpty()) return baseVars;
            if (baseVars.isEmpty()) return dyn;
            Set<MaterialRef> combined = new LinkedHashSet<>(baseVars.size() + dyn.size());
            combined.addAll(baseVars);
            combined.addAll(dyn);
            return combined;
        }

        private PartialTrace buildPreview(List<IngredientRef> roots) {
            if (!quotedDraft) shared = new PreviewBatches();
            return build(roots);
        }

        private PartialTrace build(List<IngredientRef> roots) {
            this.roots = roots;
            // 缺料树只读。先用同一份实物和报价额度匹配各根，避免先展开的深分支耗尽
            // 诊断预算后，后续本可直接供给的根也退化为未知来源。
            for (IngredientRef root : roots) {
                List<PreviewDemand> branch = new ArrayList<>();
                rootDemands.add(branch);
                if (sourceBudget != null && roots.size() > 1 && root.role() != DemandRole.CATALYST
                        && sourceBudget.hasCandidate(root)) {
                    budgetCheck.run();
                    long remaining = consumeAvailable(root, branch);
                    consumeQuoted(root, remaining, branch);
                }
            }
            for (int i = 0; i < roots.size(); i++) {
                budgetCheck.run();
                var root = roots.get(i);
                var branch = rootDemands.get(i);
                long remaining = root.count();
                for (var part : branch) remaining -= part.quantity();
                if (remaining > 0L) expand(root.withCount(remaining), branch, null);
            }
            return new PartialTrace(List.copyOf(steps), List.copyOf(missing.values()),
                    new PreviewTrace(inputs, rootDemands.stream().flatMap(List::stream).toList(), roots));
        }

        private PartialTrace snapshot() {
            List<PreviewDemand> boundaries = new ArrayList<>();
            for (int i = 0; i < roots.size(); i++) {
                var root = roots.get(i);
                long remaining = root.count();
                if (i < rootDemands.size()) {
                    for (var part : rootDemands.get(i)) {
                        boundaries.add(part);
                        remaining -= part.quantity();
                    }
                }
                if (remaining > 0L) recordPending(root, remaining, boundaries);
            }
            return new PartialTrace(List.copyOf(steps), List.copyOf(missing.values()),
                    new PreviewTrace(inputs, boundaries, List.of()));
        }

        private long consumeQuoted(IngredientRef ingredient, long remaining, List<PreviewDemand> demands) {
            if (remaining == 0L || sourceBudget == null || ingredient.role() == DemandRole.CATALYST) return remaining;
            var items = ingredient.alternatives().stream().map(MaterialRef::itemId).distinct().toList();
            for (var material : sourceBudget.matching(ingredient, items, budgetCheck)) {
                budgetCheck.run();
                for (Share share : sourceBudget.take(material, remaining)) {
                    if (shared != null) shared.revision++;
                    demands.add(new PreviewDemand(material, share.count(), ingredient.role(), -1, false, share.source()));
                    remaining -= share.count();
                }
                if (remaining == 0L) break;
            }
            return remaining;
        }

        private boolean expand(IngredientRef ingredient, List<PreviewDemand> demands, @Nullable RecipeNode consumer) {
            budgetCheck.run();
            long remaining = consumeAvailable(ingredient, demands);
            if (shared != null && remaining < ingredient.count() && ingredient.role() != DemandRole.CATALYST) {
                shared.revision++;
            }
            remaining = consumeQuoted(ingredient, remaining, demands);
            if (remaining == 0L) return true;
            // 只读草稿保留可询价的精确缺口，避免把余额耗尽的原料继续拆成反向转换链。
            if (quotedDraft && ingredient.role() == DemandRole.CONSUMED && ingredient.transition() == null
                    && ingredient.alternatives().size() == 1 && sourceBudget != null) {
                var material = ingredient.alternatives().get(0);
                if (ForcedRecipeGraphProjector.forcedRecipeFor(material, forcedRecipes) == null
                        && preferences.preferredRecipe(material) == null && sourceBudget.lacksBalance(material, remaining)) {
                    recordBoundary(ingredient, remaining, demands);
                    return false;
                }
            }
            if (steps.size() + openSteps >= maxSteps || visiting.size() >= limits.auxiliaryMaxDepth()) {
                if (shared != null) shared.revision++;
                noteMissing(ingredient, remaining);
                recordBoundary(ingredient, remaining, demands);
                return false;
            }
            if (!ingredient.recursive()) {
                noteMissing(ingredient, remaining);
                recordBoundary(ingredient, remaining, demands);
                return false;
            }

            List<PartialChoice> choices = choicesFor(ingredient, remaining, consumer);
            if (isRestockDemand(ingredient)) return expandStockedBatches(ingredient, remaining, choices, demands);
            for (PartialChoice choice : choices) {
                if (visiting.contains(choice.output())) continue;
                RecipeNode recipe = choice.recipe();
                long batches = Search.batchesFor(remaining, recipe.outputCount());
                if (batches <= 0L) continue;
                if (recipe.hasSlotBindings() && !MachineSlotVariants.singleUnitSlot(recipe, batches)) continue;
                if (ingredient.alternatives().size() > 1
                        && isNonProductiveFamilyRecipe(
                        recipe, ingredient.alternatives(), batches)) continue;

                int revision = shared == null ? -1 : shared.revision;
                boolean shareable = shared != null && shared.supports(ingredient, choice, remaining);
                if (shareable) {
                    var existing = shared.byRecipe.get(recipe.recipeId());
                    if (existing != null && existing.recipe() == recipe && existing.revision() == revision
                            && shared.increase(existing, batches)) {
                        demands.add(new PreviewDemand(choice.output(), remaining, ingredient.role(), existing.index()));
                        mergedSteps = true;
                        return existing.covered();
                    }
                }

                List<IngredientRef> scaledInputs = new ArrayList<>();
                boolean valid = true;
                for (IngredientRef input : normalizedInputs(recipe)) {
                    long scaled = scaledInputCount(input, batches);
                    if (scaled <= 0L) {
                        valid = false;
                        break;
                    }
                    scaledInputs.add(input.withCount(scaled));
                }
                if (!valid) continue;

                visiting.add(choice.output());
                openSteps++;
                boolean covered = true;
                List<PreviewDemand> children = new ArrayList<>();
                int port = 0;
                int start = 0;
                try {
                    for (; port < scaledInputs.size(); port++) {
                        start = children.size();
                        if (!expand(scaledInputs.get(port), children, recipe)) covered = false;
                    }
                } catch (TimeLimitException | DiagnosticLimitException limit) {
                    // 沿调用栈补齐父子引用。当前端口可能已有实物、报价或下层生产份额，
                    // 只给剩余数量和未访问的端口打上待展开标记，不再搜索或生成余料。
                    var interrupted = scaledInputs.get(port);
                    long pending = interrupted.count();
                    for (int i = start; i < children.size(); i++) pending -= children.get(i).quantity();
                    if (pending > 0L) recordPending(interrupted, pending, children);
                    for (int i = port + 1; i < scaledInputs.size(); i++) {
                        var next = scaledInputs.get(i);
                        recordPending(next, next.count(), children);
                    }
                    appendStep(choice, batches, remaining, ingredient.role(), children, demands);
                    throw limit;
                } finally {
                    openSteps--;
                    visiting.remove(choice.output());
                    if (shared != null) shared.blockedAncestors.remove(choice.output());
                }
                int producer = appendStep(choice, batches, remaining, ingredient.role(), children, demands);
                if (shareable && revision == shared.revision) {
                    shared.remember(producer, recipe, children, covered);
                }
                for (var output : recipe.guaranteedOutputs().entrySet()) {
                    long surplus = output.getValue() > Long.MAX_VALUE / batches
                            ? Long.MAX_VALUE : output.getValue() * batches;
                    if (output.getKey().equals(recipe.output()) && ingredient.role() != DemandRole.CATALYST) {
                        surplus -= remaining;
                    }
                    if (surplus > 0L) addStock(output.getKey(), surplus, producer);
                }
                return covered;
            }

            if (shared != null) {
                for (var material : ingredient.alternatives()) {
                    if (visiting.contains(material)) shared.blockedAncestors.add(material);
                }
            }
            noteMissing(ingredient, remaining);
            recordBoundary(ingredient, remaining, demands);
            return false;
        }

        private record SharedStep(int index, RecipeNode recipe, int revision, int depth, boolean covered) {}

        /**
         * 只合并可按批次线性增加的缺料分支。库存、余料或报价变化后，旧分支不再参与合并。
         * 每条消耗边必须直接指向另一个可合并的生产者或缺口；催化剂沿用原有份额。
         */
        private final class PreviewBatches {
            private int revision;
            private final Map<ResourceLocation, SharedStep> byRecipe = new HashMap<>();
            private final Map<Integer, SharedStep> byIndex = new HashMap<>();
            // 若当前缺口是由祖先防环产生的，只能连同该祖先一起复用。
            private final Set<MaterialRef> blockedAncestors = new HashSet<>();

            private boolean supports(IngredientRef demand, PartialChoice choice, long quantity) {
                var recipe = choice.recipe();
                return DeterministicRecipePlanner.supported(demand) && choice.output().isItem()
                        && recipe.output().equals(choice.output()) && quantity % recipe.outputCount() == 0
                        && !recipe.dynamicIdentityTargetable() && recipe.outputNbtCopy() == null
                        && recipe.guaranteedOutputs().size() == 1 && !recipe.hasFluidOutputs()
                        && recipe.magicCosts().isEmpty();
            }

            private void remember(int index, RecipeNode recipe, List<PreviewDemand> children, boolean covered) {
                var ports = normalizedInputs(recipe);
                if (ports.size() != children.size()) return;
                int depth = 1;
                for (int i = 0; i < ports.size(); i++) {
                    var port = ports.get(i);
                    var child = children.get(i);
                    if (!Search.simpleRouteInput(port) || port.alternatives().size() != 1
                            || child.role() != port.role() || child.extensionId() != null || child.pending()) return;
                    if (port.role() == DemandRole.CATALYST) continue;
                    if (port.count() > Long.MAX_VALUE / steps.get(index).batches()) return;
                    if (child.shortage()) continue;
                    var producer = byIndex.get(child.producer());
                    if (producer == null || producer.revision() != revision) return;
                    depth = Math.max(depth, producer.depth() + 1);
                }
                var step = new SharedStep(index, recipe, revision, depth, covered);
                if (blockedAncestors.isEmpty()) byRecipe.put(recipe.recipeId(), step);
                byIndex.put(index, step);
            }

            private boolean increase(SharedStep target, long extra) {
                if (target.depth() >= limits.auxiliaryMaxDepth() - visiting.size()) return false;
                // 生产者编号严格小于消费者。逆序归集后，菱形分支下的公共生产者只计算一次。
                // 所有预算检查和溢出检查先于写入，保证中断快照不会只增加一半用料。
                var pending = new TreeMap<Integer, Long>();
                var increments = new LinkedHashMap<Integer, Long>();
                pending.put(target.index(), extra);
                while (!pending.isEmpty()) {
                    budgetCheck.run();
                    var entry = pending.pollLastEntry();
                    int index = entry.getKey();
                    long added = entry.getValue();
                    var recipe = byIndex.get(index).recipe();
                    var step = steps.get(index);
                    if (visiting.contains(recipe.output())
                            || added > Long.MAX_VALUE / recipe.outputCount() - step.batches()) return false;
                    increments.put(index, added);
                    var ports = normalizedInputs(recipe);
                    var children = inputs.get(index);
                    for (int i = 0; i < ports.size(); i++) {
                        budgetCheck.run();
                        var port = ports.get(i);
                        if (port.role() == DemandRole.CATALYST) continue;
                        var child = children.get(i);
                        if (visiting.contains(child.material())
                                || port.count() > Long.MAX_VALUE / (step.batches() + added)) return false;
                        if (child.shortage()) continue;
                        int producer = child.producer();
                        long output = byIndex.get(producer).recipe().outputCount();
                        long quantity = port.count() * added;
                        if (quantity % output != 0) return false;
                        long previous = pending.getOrDefault(producer, 0L);
                        if (quantity / output > Long.MAX_VALUE - previous) return false;
                        pending.put(producer, previous + quantity / output);
                    }
                }
                increments.forEach((index, added) -> {
                    var step = steps.get(index);
                    var ports = normalizedInputs(byIndex.get(index).recipe());
                    var children = new ArrayList<>(inputs.get(index));
                    for (int i = 0; i < ports.size(); i++) {
                        var port = ports.get(i);
                        if (port.role() == DemandRole.CATALYST) continue;
                        var child = children.get(i);
                        long quantity = port.count() * added;
                        if (child.shortage()) noteMissing(port, quantity);
                        children.set(i, new PreviewDemand(child.material(), child.quantity() + quantity,
                                child.role(), child.producer(), child.shortage()));
                    }
                    inputs.set(index, List.copyOf(children));
                    steps.set(index, new PlannedStep(step.recipeId(), step.batches() + added, step.demandedOutput()));
                });
                return true;
            }
        }

        private int appendStep(PartialChoice choice, long batches, long quantity, DemandRole role,
                               List<PreviewDemand> children, List<PreviewDemand> demands) {
            int producer = steps.size();
            var recipe = choice.recipe();
            demands.add(new PreviewDemand(choice.output(), quantity, role, producer));
            inputs.add(List.copyOf(children));
            steps.add(new PlannedStep(recipe.recipeId(), batches,
                    ("smithing".equals(recipe.modTypeId()) || recipe.output().constrainedNbt())
                            && !recipe.output().nbt().isEmpty()
                            ? recipe.output() : recipe.executionOutput()));
            return producer;
        }

        private boolean isRestockDemand(IngredientRef demand) {
            if (demand.alternatives().size() != 1 || demand.role() != DemandRole.CONSUMED
                    || demand.nbtMatchMode() != NbtMatchMode.EXACT && demand.nbtMatchMode() != NbtMatchMode.ANY) return false;
            var material = demand.alternatives().get(0);
            return material.isItem() && material.nbt().isEmpty() && !material.constrainedNbt() && !material.runtimeNbt()
                    && restockMaterials.contains(material.itemId().toString())
                    && ForcedRecipeGraphProjector.forcedRecipeFor(material, forcedRecipes) == null;
        }

        /** 严格搜索结束后，只用现有账本抵扣可直接启动的简单批次，不为补货建议制造回收原料。 */
        private boolean expandStockedBatches(IngredientRef demand, long remaining, List<PartialChoice> choices,
                                             List<PreviewDemand> demands) {
            usedRestockBoundary = true;
            for (PartialChoice choice : choices) {
                budgetCheck.run();
                if (steps.size() + openSteps >= maxSteps) break;
                var recipe = choice.recipe();
                if (visiting.contains(choice.output()) || !recipe.output().equals(choice.output())
                        || RecoveryRoutePolicy.classify(recipe) == RecoveryRoutePolicy.EQUIPMENT_RECOVERY
                        || recipe.dynamicIdentityTargetable() || recipe.hasFluidOutputs() || !recipe.magicCosts().isEmpty()
                        || recipe.guaranteedOutputs().size() != 1) continue;
                var ports = normalizedInputs(recipe);
                if (ports.size() != 1) continue;
                var input = ports.get(0);
                if (input.role() != DemandRole.CONSUMED || input.alternatives().size() != 1
                        || input.alternatives().get(0).itemId().equals(choice.output().itemId())
                        || ForcedRecipeGraphProjector.forcedRecipeFor(input.alternatives().get(0), forcedRecipes) != null) continue;
                long available = 0L;
                for (var variant : variantsForItem(input.alternatives().get(0).itemId())) {
                    budgetCheck.run();
                    if (ImmutableRecipeGraphProjector.matchesIngredient(variant, input))
                        available = saturatedAdd(available, currentCount(variant));
                }
                long batches = Math.min(Search.batchesFor(remaining, recipe.outputCount()), available / input.count());
                if (batches == 0L || batches > Long.MAX_VALUE / recipe.outputCount()) continue;
                var children = new ArrayList<PreviewDemand>();
                if (shared != null) shared.revision++;
                consumeAvailable(input.withCount(batches * input.count()), children);
                int producer = steps.size();
                steps.add(new PlannedStep(recipe.recipeId(), batches, recipe.executionOutput()));
                inputs.add(List.copyOf(children));
                long produced = batches * recipe.outputCount();
                long used = Math.min(remaining, produced);
                demands.add(new PreviewDemand(recipe.output(), used, demand.role(), producer));
                if (produced > used) addStock(recipe.output(), produced - used, producer);
                remaining -= used;
                if (remaining == 0L) return true;
            }
            noteMissing(demand, remaining);
            recordBoundary(demand, remaining, demands);
            return false;
        }

        private static void recordBoundary(IngredientRef ingredient, long remaining, List<PreviewDemand> demands) {
            demands.add(new PreviewDemand(ingredient.alternatives().get(0), remaining, ingredient.role(), -1, true));
        }

        private static void recordPending(IngredientRef ingredient, long remaining, List<PreviewDemand> demands) {
            demands.add(new PreviewDemand(ingredient.alternatives().get(0), remaining, ingredient.role(),
                    -1, false, null, true));
        }

        private long consumeAvailable(IngredientRef ingredient, List<PreviewDemand> demands) {
            long remaining = ingredient.count();
            if (isSingleExactPlain(ingredient)) {
                MaterialRef exact = ingredient.alternatives().get(0);
                long have = currentCount(exact);
                if (have <= 0L) return remaining;
                ensureMaterialized(exact);
                long take = Math.min(have, remaining);
                long outstanding = take;
                var iter = lots.get(exact).iterator();
                while (outstanding > 0) {
                    budgetCheck.run();
                    var lot = iter.next();
                    long used = Math.min(outstanding, lot.remaining);
                    demands.add(new PreviewDemand(exact, used, ingredient.role(), lot.producer));
                    if (ingredient.role() != DemandRole.CATALYST) {
                        lot.remaining -= used;
                        if (lot.remaining == 0) iter.remove();
                    }
                    outstanding -= used;
                }
                if (ingredient.role() != DemandRole.CATALYST) {
                    if (take == have) stock.remove(exact);
                    else stock.put(exact, have - take);
                }
                return remaining - take;
            }
            Set<ResourceLocation> itemIds = new LinkedHashSet<>();
            for (MaterialRef alternative : ingredient.alternatives()) {
                itemIds.add(alternative.itemId());
            }
            Set<MaterialRef> candidates = new LinkedHashSet<>();
            for (ResourceLocation itemId : itemIds) {
                for (MaterialRef material : variantsForItem(itemId)) {
                    if (currentCount(material) <= 0L) continue;
                    budgetCheck.run();
                    if (ImmutableRecipeGraphProjector.matchesIngredient(material, ingredient)) {
                        candidates.add(material);
                    }
                }
            }
            if (candidates.isEmpty()) return remaining;
            List<MaterialRef> ordered = new ArrayList<>(candidates);
            if (ordered.size() > 1) {
                ordered.sort(Comparator
                        .comparingLong(this::currentCount)
                        .reversed());
            }
            for (MaterialRef material : ordered) {
                long have = currentCount(material);
                if (have <= 0L) continue;
                ensureMaterialized(material);
                long take = Math.min(have, remaining);
                long outstanding = take;
                var iter = lots.get(material).iterator();
                while (outstanding > 0) {
                    budgetCheck.run();
                    var lot = iter.next();
                    long used = Math.min(outstanding, lot.remaining);
                    demands.add(new PreviewDemand(material, used, ingredient.role(), lot.producer));
                    if (ingredient.role() != DemandRole.CATALYST) {
                        lot.remaining -= used;
                        if (lot.remaining == 0) iter.remove();
                    }
                    outstanding -= used;
                }
                if (ingredient.role() != DemandRole.CATALYST) {
                    if (take == have) stock.remove(material);
                    else stock.put(material, have - take);
                }
                remaining -= take;
                if (remaining == 0L) break;
            }
            return remaining;
        }

        private static final class PreviewLot {
            private final int producer;
            private long remaining;

            private PreviewLot(int producer, long remaining) {
                this.producer = producer;
                this.remaining = remaining;
            }
        }

        private void addStock(MaterialRef material, long count, int producer) {
            ensureMaterialized(material);
            long previous = stock.getOrDefault(material, 0L);
            long added = Math.min(count, Long.MAX_VALUE - previous);
            if (added <= 0L) return;
            if (shared != null) shared.revision++;
            stock.put(material, previous + added);
            lots.computeIfAbsent(material, ignored -> new ArrayDeque<>()).addLast(new PreviewLot(producer, added));
            stockByItem.computeIfAbsent(material.itemId(), ignored -> new LinkedHashSet<>())
                    .add(material);
        }

        private List<PartialChoice> choicesFor(IngredientRef ingredient, long remaining, @Nullable RecipeNode consumer) {
            List<PartialChoice> choices = new ArrayList<>();
            Map<RecipeNode, Boolean> zeroGainCycles = new HashMap<>();
            for (int i = 0; i < ingredient.alternatives().size(); i++) {
                MaterialRef alternative = ingredient.alternatives().get(i);
                budgetCheck.run();
                List<RecipeNode> candidates = partialCandidates(alternative, ingredient.modeAt(i)).stream()
                        .filter(recipe -> !preferences.excludes(recipe.recipeId()))
                        .toList();
                ResourceLocation forced = ForcedRecipeGraphProjector
                        .forcedRecipeFor(alternative, forcedRecipes);
                if (forced != null) {
                    candidates = candidates.stream()
                            .filter(recipe -> recipe.recipeId().equals(forced))
                            .toList();
                } else if (preferences.isNoRecipe(alternative)) {
                    candidates = List.of();
                }
                for (RecipeNode recipe : candidates) {
                    budgetCheck.run();
                    if (consumer != null && TerminalReverseRecipePolicy.reverses(recipe, consumer, budgetCheck)) continue;
                    if (zeroGainCycles.computeIfAbsent(recipe,
                            this::isZeroGainVisitingCycle)) continue;
                    choices.add(new PartialChoice(alternative, recipe));
                }
            }
            if (shared != null && choices.isEmpty()) {
                for (var entry : zeroGainCycles.entrySet()) {
                    if (!entry.getValue()) continue;
                    for (var input : cycleRelation(entry.getKey(), visiting).ancestorInputs()) {
                        shared.blockedAncestors.add(input.material());
                    }
                }
            }
            if (choices.size() < 2) return choices;
            Map<RecipeNode, Double> coverage = new HashMap<>();
            choices.sort(Comparator
                    .comparingInt((PartialChoice choice) -> isForced(choice) ? 0 : 1)
                    .thenComparing(choice -> RecoveryRoutePolicy.classify(choice.recipe()))
                    .thenComparingInt(choice -> isSavedPreference(choice) ? 0 : 1)
                    .thenComparing(Comparator.comparingDouble(
                            (PartialChoice choice) -> coverage.computeIfAbsent(choice.recipe(),
                                    recipe -> inputStockCoverage(recipe, remaining)))
                    .reversed()
                    // 同样缺料时优先提示可直接补货的原料，避免按配方名选中装备回收。
                    .thenComparingInt(choice -> choice.recipe().inputs().size() == 1
                            && isRestockDemand(choice.recipe().inputs().get(0)) ? 0 : 1)
                    .thenComparing(choice -> choice.recipe().recipeId().toString())));
            return choices;
        }

        private boolean isForced(PartialChoice choice) {
            ResourceLocation forced = ForcedRecipeGraphProjector
                    .forcedRecipeFor(choice.output(), forcedRecipes);
            return forced != null && forced.equals(choice.recipe().recipeId());
        }

        private boolean isSavedPreference(PartialChoice choice) {
            ResourceLocation preferred = preferences.preferredRecipe(choice.output());
            return preferred != null && preferred.equals(choice.recipe().recipeId());
        }

        private boolean isZeroGainVisitingCycle(RecipeNode candidate) {
            CandidateCycleRelation relation = cycleRelation(candidate, visiting);
            if (relation.ancestorInputs().isEmpty()) return false;
            for (AncestorInput ancestorInput : relation.ancestorInputs()) {
                for (RecipeNode back : partialCandidates(
                        ancestorInput.material(), NbtMatchMode.ANY)) {
                    for (IngredientRef backInput : back.inputs()) {
                        if (backInput.role() == DemandRole.CATALYST
                                || backInput.count() <= 0
                                || !SelfAmplifyingRecipePolicy.isSelfInput(backInput, candidate.output())) continue;
                        if (candidate.outputCount() < backInput.count()
                                || candidate.outputCount() % backInput.count() != 0L) {
                            continue;
                        }
                        long returnedBatches = candidate.outputCount() / backInput.count();
                        long returnedAncestor = returnedBatches * back.outputCount();
                        if (returnedAncestor <= ancestorInput.count()) return true;
                    }
                }
            }
            return false;
        }

        private List<RecipeNode> partialCandidates(MaterialRef wanted, NbtMatchMode matchMode) {
            return candidateCache.computeIfAbsent(new CandidateLookup(wanted, matchMode),
                    lookup -> ImmutableRecipeGraphProjector.candidates(
                            graph, lookup.material(), lookup.mode()));
        }

        private List<IngredientRef> normalizedInputs(RecipeNode recipe) {
            List<IngredientRef> raw = recipe.inputs();
            if (raw.size() < 2) return raw;
            List<IngredientRef> fast = normalizedInputByList.get(raw);
            if (fast != null) return fast;
            InputListIdentity key = new InputListIdentity(raw);
            List<IngredientRef> cached = normalizedInputCache.get(key);
            if (cached != null) {
                normalizedInputByList.put(raw, cached);
                return cached;
            }
            List<IngredientRef> merged = PureDemandNormalizer.mergeEquivalent(raw);
            normalizedInputCache.put(key, merged);
            normalizedInputByList.put(raw, merged);
            return merged;
        }

        private double inputStockCoverage(RecipeNode recipe, long remaining) {
            budgetCheck.run();
            long batches = Search.batchesFor(remaining, recipe.outputCount());
            if (sourceBudget != null) {
                return quotedCoverage(graph, recipe, normalizedInputs(recipe), batches, input -> {
                    long count = 0L;
                    for (var alternative : input.alternatives()) count = saturatedAdd(count, currentCount(alternative));
                    return count;
                }, sourceBudget, budgetCheck);
            }
            double required = 0D;
            double available = 0D;
            for (IngredientRef input : normalizedInputs(recipe)) {
                long quantity = scaledInputCount(input, batches);
                required += quantity;
                long matching = 0L;
                for (MaterialRef alternative : input.alternatives()) {
                    matching = saturatedAdd(matching,
                            currentCount(alternative));
                }
                available += Math.min(quantity, matching);
            }
            return required == 0L ? 1.0D : (double) available / (double) required;
        }

        private boolean isNonProductiveFamilyRecipe(RecipeNode recipe,
                                                     List<MaterialRef> family,
                                                     long batches) {
            if (!family.contains(recipe.output())) return false;
            long produced = familyOutputCount(recipe, family, batches);
            PartialFamilyCost analysis = familyCosts.computeIfAbsent(
                    List.copyOf(family), PartialFamilyCost::new);
            long consumed = 0L;
            for (IngredientRef input : normalizedInputs(recipe)) {
                if (input.role() == DemandRole.CATALYST) continue;
                long scaled = scaledInputCount(input, batches);
                long cost = analysis.ingredientCost(input, scaled, new HashSet<>());
                if (cost >= COST_UNKNOWN) return false;
                consumed = Math.min(COST_UNKNOWN, consumed + cost);
                if (consumed >= produced) return true;
            }
            return consumed >= produced;
        }

        private void noteMissing(IngredientRef ingredient, long count) {
            MissingKey key = new MissingKey(ingredient.mixedModes() ? ingredient.alternatives()
                    : Set.copyOf(ingredient.alternatives()), ingredient.nbtMatchMode(),
                    ingredient.branchModes(), ingredient.role());
            IngredientRef previous = missing.get(key);
            if (previous != null) {
                long combined = ingredient.role() == DemandRole.CATALYST
                        ? Math.max(previous.count(), count)
                        : saturatedAdd(previous.count(), count);
                missing.put(key, previous.withCount(combined));
            } else if (missing.size() < MAX_REPORTED_MISSING) {
                missing.put(key, ingredient.withCount(count));
            }
        }

        private record MissingKey(Collection<MaterialRef> alternatives,
                                  NbtMatchMode nbtMatchMode, List<NbtMatchMode> branchModes,
                                  DemandRole role) {}

        private record PartialChoice(MaterialRef output, RecipeNode recipe) {}

        private final class PartialFamilyCost {
            private final Set<MaterialRef> family;
            private final Map<MaterialRef, Long> unitCosts = new HashMap<>();

            private PartialFamilyCost(List<MaterialRef> family) {
                this.family = Set.copyOf(family);
            }

            private long ingredientCost(IngredientRef ingredient, long count,
                                        Set<MaterialRef> path) {
                budgetCheck.run();
                long best = COST_UNKNOWN;
                for (MaterialRef alternative : ingredient.alternatives()) {
                    long unit = materialUnitCost(alternative, path);
                    if (unit >= COST_UNKNOWN || count > COST_UNKNOWN / Math.max(1L, unit)) continue;
                    best = Math.min(best, unit * count);
                }
                return best;
            }

            private long materialUnitCost(MaterialRef material, Set<MaterialRef> path) {
                budgetCheck.run();
                if (family.contains(material)) return 1L;
                Long cached = unitCosts.get(material);
                if (cached != null) return cached;
                if (!path.add(material)) return COST_UNKNOWN;
                long best = COST_UNKNOWN;
                try {
                    List<RecipeNode> producers = graph.recipesByOutput()
                            .getOrDefault(material, List.of());
                    if (producers.isEmpty()) return 0L;
                    for (RecipeNode producer : producers) {
                        budgetCheck.run();
                        long cost = 0L;
                        for (IngredientRef input : normalizedInputs(producer)) {
                            if (input.role() == DemandRole.CATALYST) continue;
                            long inputCost = ingredientCost(input, input.count(), path);
                            if (inputCost >= COST_UNKNOWN) {
                                cost = COST_UNKNOWN;
                                break;
                            }
                            cost = Math.min(COST_UNKNOWN, cost + inputCost);
                        }
                        if (cost < COST_UNKNOWN) {
                            long perOutput = (cost + producer.outputCount() - 1L)
                                    / producer.outputCount();
                            best = Math.min(best, perOutput);
                        }
                    }
                } finally {
                    path.remove(material);
                }
                if (best < COST_UNKNOWN) unitCosts.put(material, best);
                return best;
            }
        }
    }

    /** 只描述诊断展开，不证明执行分配；负序号表示未记录生产者。 */
    public record PreviewDemand(MaterialRef material, long quantity, DemandRole role, int producer, boolean shortage,
                                @Nullable ResourceLocation extensionId, boolean pending) {
        public PreviewDemand(MaterialRef material, long quantity, DemandRole role, int producer, boolean shortage,
                             @Nullable ResourceLocation extensionId) {
            this(material, quantity, role, producer, shortage, extensionId, false);
        }

        public PreviewDemand(MaterialRef material, long quantity, DemandRole role, int producer, boolean shortage) {
            this(material, quantity, role, producer, shortage, null);
        }

        public PreviewDemand(MaterialRef material, long quantity, DemandRole role, int producer) {
            this(material, quantity, role, producer, false);
        }
    }

    public record PreviewTrace(List<List<PreviewDemand>> inputs, @Nullable List<PreviewDemand> roots,
                               List<IngredientRef> rootSpecs) {
        public PreviewTrace {
            inputs = inputs.stream().map(List::copyOf).toList();
            roots = roots == null ? null : List.copyOf(roots);
            rootSpecs = List.copyOf(rootSpecs);
        }

        public boolean hasExtensionAllocations() {
            if (roots != null) {
                for (var root : roots) if (root.extensionId() != null) return true;
            }
            for (var step : inputs) {
                for (var input : step) if (input.extensionId() != null) return true;
            }
            return false;
        }
    }

    private record PartialTrace(List<PlannedStep> steps, List<IngredientRef> missing, PreviewTrace trace) {}

    private static final class DiagnosticBudget implements Runnable {
        private int remaining;

        private DiagnosticBudget(int maximumOperations) {
            remaining = Math.max(1, maximumOperations);
        }

        @Override
        public void run() {
            PlanningThreadContext.throwIfCancelled();
            if (--remaining < 0) throw new DiagnosticLimitException();
        }
    }

    /**
     * 按需检查输入依赖；仅缓存本次初始库存下的结论。数量和材料竞争始终由主搜索验证。
     * 循环、动态 NBT、深度或操作额度耗尽均为未知，不能据此删除候选。
     */
    public static boolean hasShortage(@Nullable Result result) {
        return result != null && result.feasibility() == Feasibility.INFEASIBLE
                && result.failureReason() == FailureReason.MISSING_INPUTS;
    }

    private static List<PlannedStep> convertSteps(List<DeterministicRecipePlanner.StepEntry> entries) {
        List<PlannedStep> out = new ArrayList<>(entries.size());
        for (DeterministicRecipePlanner.StepEntry entry : entries) {
            out.add(new PlannedStep(entry.recipeId(), entry.batches(), entry.output()));
        }
        return out;
    }

    private static void appendProduction(List<FlowEvent> out, int node,
                                         DeterministicRecipePlanner.ProductionEntry entry) {
        var production = new Production(node, entry.recipe(), entry.batches(), entry.output(), entry.demandedOutput());
        if (entry.directInputs()) {
            // 使用生产事件已规范化的端口，编号必须与执行图一致。批量乘法在需求传播时已做溢出检查。
            var inputs = production.recipe().inputs();
            for (int port = 0; port < inputs.size(); port++) {
                var input = inputs.get(port);
                var demand = entry.batches() == 1 ? input : input.withCount(Math.multiplyExact(input.count(), entry.batches()));
                out.add(new MaterialUse(node, port, demand, Map.of(input.alternatives().get(0), demand.count())));
            }
        }
        out.add(production);
    }

    private static List<FlowEvent> convertFlow(DeterministicRecipePlanner.Plan plan, Runnable check) {
        List<FlowEvent> out = new ArrayList<>(plan.eventCount());
        int processed = 0;
        for (DeterministicRecipePlanner.EventEntry entry : plan.flow()) {
            if ((processed++ & 63) == 0) check.run();
            if (entry instanceof DeterministicRecipePlanner.ProductionEntry p) {
                appendProduction(out, p.node(), p);
            } else if (entry instanceof DeterministicRecipePlanner.UseEntry u) {
                out.add(new MaterialUse(u.consumer(), u.port(), u.demand(), u.materials()));
            }
        }
        return out;
    }

    static final class SeededReachability implements DeterministicRecipePlanner.Reachability {
        private static final int UNKNOWN = -1;
        private static final int UNREACHABLE_DEPTH = Integer.MAX_VALUE;
        private static final int QUERY_WORK = 64;
        private final ImmutableRecipeGraph graph;
        private final Map<MaterialRef, Long> available;
        @Nullable
        private final StockViews.FrozenStockMap frozenAvailable;
        private final Runnable requestCheck;
        @Nullable
        private Map<ResourceLocation, List<MaterialRef>> seeds;
        private final Map<RecipeNode, Integer> recipeDepth = new IdentityHashMap<>();
        private final Set<RecipeNode> visiting = Collections.newSetFromMap(new IdentityHashMap<>());
        private Propagation propagation;

        SeededReachability(ImmutableRecipeGraph graph, Map<MaterialRef, Long> available,
                           Runnable budgetCheck) {
            this.graph = graph;
            this.available = available;
            this.frozenAvailable = available instanceof StockViews.FrozenStockMap frozen ? frozen : null;
            this.requestCheck = budgetCheck;
            if (this.frozenAvailable == null) {
                ensureSeeds();
            }
        }

        private Map<ResourceLocation, List<MaterialRef>> ensureSeeds() {
            if (seeds != null) return seeds;
            long started = System.nanoTime();
            long count = 0;
            Map<ResourceLocation, List<MaterialRef>> built = new HashMap<>();
            try {
                for (Map.Entry<MaterialRef, Long> entry : available.entrySet()) {
                    requestCheck.run();
                    if (entry.getValue() == null || entry.getValue() <= 0) continue;
                    built.computeIfAbsent(entry.getKey().itemId(), ignored -> new ArrayList<>(1)).add(entry.getKey());
                    count++;
                }
            } finally {
                PlanningLookupCache.recordReachability(available.size(), count, 0, 0, 0, 0,
                        System.nanoTime() - started);
            }
            seeds = built;
            return built;
        }

        private List<MaterialRef> seedsForItem(ResourceLocation itemId) {
            if (seeds != null) return seeds.getOrDefault(itemId, List.of());
            if (frozenAvailable != null) return frozenAvailable.variantsByItem(itemId);
            return List.of();
        }

        boolean canReach(RecipeNode recipe) {
            return canReach(recipe, requestCheck);
        }

        @Override
        public boolean canReach(RecipeNode recipe, Runnable budgetCheck) {
            budgetCheck.run();
            Integer known = recipeDepth.get(recipe);
            if (known != null) return known != UNREACHABLE_DEPTH;
            if (propagation != null && propagation.phase == 3 && !propagation.index.uncertainOutputs()) {
                return !propagation.index.contains(recipe) || propagation.reached.containsKey(recipe);
            }
            Probe probe = new Probe(budgetCheck);
            long started = System.nanoTime();
            boolean exhausted = false;
            try {
                int result = probe.recipe(recipe, 0);
                if (result != UNKNOWN) return result != UNREACHABLE_DEPTH;
            } catch (LocalProbeLimit ignored) {
                exhausted = true;
            } finally {
                PlanningLookupCache.recordLocalProbe(probe.work, exhausted, System.nanoTime() - started);
            }
            if (propagation == null) propagation = new Propagation(budgetCheck);
            return propagation.canReach(recipe, budgetCheck);
        }

        /** 静态端口已随图索引发布；库存、端口满足状态及传播游标仅属于本次请求。 */
        private final class Propagation {
            private final RecipeProducerIndex index;
            private final Iterator<List<MaterialRef>> seedGroups;
            private Iterator<MaterialRef> pendingSeeds = Collections.emptyIterator();
            private final Iterator<RecipeNode> free;
            private final ArrayDeque<MaterialRef> queue = new ArrayDeque<>();
            private final Map<MaterialRef, Integer> materialDepth = new HashMap<>();
            private final Map<RecipeNode, int[]> ports = new IdentityHashMap<>();
            private final Map<RecipeNode, Integer> reached = new IdentityHashMap<>();
            private Iterator<RecipeProducerIndex.InputRef> edges = Collections.emptyIterator();
            private Iterator<MaterialRef> outputs = Collections.emptyIterator();
            private MaterialRef material;
            private int outputDepth;
            private int phase;
            private RecipeProducerIndex.InputRef matching;
            private int alternative;

            private Propagation(Runnable budgetCheck) {
                this.seedGroups = ensureSeeds().values().iterator();
                index = PlanningLookupCache.producerIndex(graph, budgetCheck);
                free = index.inputFree().iterator();
            }

            private boolean canReach(RecipeNode recipe, Runnable budgetCheck) {
                long started = System.nanoTime();
                int work = 0;
                try {
                    while (phase != 3 && work < 512) {
                        budgetCheck.run();
                        work++;
                        advance();
                    }
                    Integer depth = reached.get(recipe);
                    if (depth != null) { recipeDepth.put(recipe, depth); return true; }
                    // 动态身份无法从静态闭包证明缺料；传播未完成同样只能返回未知。
                    if (phase != 3 || index.uncertainOutputs() || !index.contains(recipe)) return true;
                    recipeDepth.put(recipe, UNREACHABLE_DEPTH);
                    return false;
                } finally {
                    PlanningLookupCache.recordLocalProbe(work, phase != 3 && work == 512,
                            System.nanoTime() - started);
                }
            }

            private void advance() {
                if (outputs.hasNext()) {
                    MaterialRef output = outputs.next();
                    if (materialDepth.putIfAbsent(output, outputDepth) == null) queue.add(output);
                    return;
                }
                if (phase == 0) {
                    if (pendingSeeds.hasNext()) {
                        MaterialRef seed = pendingSeeds.next();
                        if (!index.dependents(seed.itemId()).isEmpty()) {
                            materialDepth.put(seed, 0);
                            queue.add(seed);
                        }
                    } else if (seedGroups.hasNext()) pendingSeeds = seedGroups.next().iterator();
                    else phase++;
                } else if (phase == 1) {
                    if (free.hasNext()) reach(free.next(), 1);
                    else phase++;
                } else if (matching != null) {
                    IngredientRef input = matching.recipe().inputs().get(matching.port());
                    if (alternative == input.alternatives().size()) { matching = null; return; }
                    int branch = alternative++;
                    if (ImmutableRecipeGraphProjector.matchesAlternative(material,
                            input.alternatives().get(branch), input.modeAt(branch))) {
                        satisfy(matching);
                        matching = null;
                    }
                } else if (edges.hasNext()) {
                    RecipeProducerIndex.InputRef ref = edges.next();
                    PlanningLookupCache.recordPropagation(1, 0, 0);
                    if (reached.containsKey(ref.recipe())) return;
                    int[] state = ports.get(ref.recipe());
                    if (state != null && state[ref.port()] != 0) return;
                    IngredientRef input = ref.recipe().inputs().get(ref.port());
                    if (input.alternatives().size() == 1) {
                        if (ImmutableRecipeGraphProjector.matchesAlternative(material,
                                input.alternatives().get(0), input.nbtMatchMode())) satisfy(ref);
                        return;
                    }
                    matching = ref;
                    alternative = 0;
                } else if (!queue.isEmpty()) {
                    material = queue.removeFirst();
                    edges = index.dependents(material.itemId()).iterator();
                } else phase++;
            }

            private void satisfy(RecipeProducerIndex.InputRef ref) {
                int[] state = ports.get(ref.recipe());
                if (state == null) {
                    state = new int[ref.recipe().inputs().size() + 2];
                    ports.put(ref.recipe(), state);
                    PlanningLookupCache.recordPropagation(0, 0, 1);
                }
                int size = state.length - 2;
                state[ref.port()] = 1;
                state[size]++;
                state[size + 1] = Math.max(state[size + 1], materialDepth.get(material));
                if (state[size] == size) reach(ref.recipe(), state[size + 1] + 1);
            }

            private void reach(RecipeNode recipe, int depth) {
                reached.put(recipe, depth);
                PlanningLookupCache.recordPropagation(0, 1, 0);
                recipeDepth.put(recipe, depth);
                outputDepth = depth;
                outputs = recipe.guaranteedOutputs().keySet().iterator();
            }
        }

        private int depth(RecipeNode recipe) {
            // 排序不触发额外分析；未知排在已证实可达的路线之后。
            return recipeDepth.getOrDefault(recipe, UNREACHABLE_DEPTH);
        }

        private final class Probe {
            private final Runnable budgetCheck;
            private int work;

            private Probe(Runnable budgetCheck) { this.budgetCheck = budgetCheck; }

            private void tick() {
                // 真正的请求截止时间和取消必须继续向外传播。
                budgetCheck.run();
                if (work >= QUERY_WORK) throw new LocalProbeLimit();
                work++;
            }

            private int recipe(RecipeNode recipe, int level) {
                tick();
                Integer known = recipeDepth.get(recipe);
                if (known != null) return known;
                if (level >= 64 || !visiting.add(recipe)) return UNKNOWN;
                try {
                    int deepest = 0;
                    boolean unknown = false;
                    // RecipeNode 已保存不可变输入端口，直接复用，不再建立整图反向依赖表。
                    for (IngredientRef input : recipe.inputs()) {
                        tick();
                        int result = ingredient(input, level);
                        if (result == UNREACHABLE_DEPTH) {
                            recipeDepth.put(recipe, result);
                            return result;
                        }
                        if (result == UNKNOWN) unknown = true;
                        else deepest = Math.max(deepest, result);
                    }
                    if (unknown) return UNKNOWN;
                    recipeDepth.put(recipe, deepest + 1);
                    return deepest + 1;
                } finally {
                    visiting.remove(recipe);
                }
            }

            private int ingredient(IngredientRef input, int level) {
                boolean unknown = false;
                List<MaterialRef> alts = input.alternatives();
                for (int i = 0, n = alts.size(); i < n; i++) {
                    MaterialRef alternative = alts.get(i);
                    tick();
                    List<MaterialRef> itemSeeds = seedsForItem(alternative.itemId());
                    for (int s = 0, sn = itemSeeds.size(); s < sn; s++) {
                        tick();
                        if (ImmutableRecipeGraphProjector.matchesAlternative(itemSeeds.get(s), alternative, input.modeAt(i))) return 0;
                    }
                    if (alternative.runtimeNbt() || alternative.constrainedNbt()) unknown = true;
                }
                RecipeProducerIndex index = PlanningLookupCache.producerIndex(graph, requestCheck);
                for (int i = 0, n = alts.size(); i < n; i++) {
                    MaterialRef alternative = alts.get(i);
                    tick();
                    NbtMatchMode mode = input.modeAt(i);
                    for (int pass = 0; pass < 2; pass++) {
                        List<RecipeNode> producers = pass == 0
                                ? index.producers(alternative.itemId())
                                : index.coProductProducers(alternative.itemId());
                        for (int p = 0, pn = producers.size(); p < pn; p++) {
                            RecipeNode producer = producers.get(p);
                            tick();
                            boolean matches = false;
                            for (MaterialRef output : producer.guaranteedOutputs().keySet()) {
                                tick();
                                if (output.kind() != alternative.kind()
                                        || !output.itemId().equals(alternative.itemId())) continue;
                                if (output.runtimeNbt() || output.constrainedNbt()
                                        || "smithing".equals(producer.modTypeId())) unknown = true;
                                if (ImmutableRecipeGraphProjector.matchesAlternative(output, alternative, mode)) matches = true;
                            }
                            if (!matches) continue;
                            int result = recipe(producer, level + 1);
                            if (result == UNKNOWN) unknown = true;
                            else if (result != UNREACHABLE_DEPTH) return result;
                        }
                    }
                }
                return unknown ? UNKNOWN : UNREACHABLE_DEPTH;
            }
        }

        private static final class LocalProbeLimit extends RuntimeException {
            private LocalProbeLimit() { super(null, null, false, false); }
        }
    }
    private static final class SearchLimitException extends RuntimeException {
        private SearchLimitException() {
            super(null, null, false, false);
        }
    }

    private static final class PreferredBranchLimit extends RuntimeException {
        private PreferredBranchLimit() { super(null, null, false, false); }
    }

    private static final class TimeLimitException extends RuntimeException {
        private TimeLimitException() {
            super(null, null, false, false);
        }
    }

    private static final class DiagnosticLimitException extends RuntimeException {
        private DiagnosticLimitException() {
            super(null, null, false, false);
        }
    }
}
