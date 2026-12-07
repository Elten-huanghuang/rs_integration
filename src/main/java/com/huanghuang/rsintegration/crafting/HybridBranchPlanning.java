package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.CraftingGridOperations;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.InputDemand;
import com.huanghuang.rsintegration.crafting.graph.InputPortId;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.crafting.graph.OutputKind;
import com.huanghuang.rsintegration.crafting.graph.OutputPortId;
import com.huanghuang.rsintegration.crafting.planning.CheckedRecipeBranches;
import com.huanghuang.rsintegration.crafting.planning.FrozenRecipeBranch;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;
import com.huanghuang.rsintegration.mods.vanilla.VanillaMachineRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.PerformanceMonitor;
import com.huanghuang.rsintegration.util.PerformanceMonitor.PlanningLatencyPhase;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.BlastingRecipe;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.item.crafting.SmokingRecipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 兼容求解器已选定一条路线后，在原候选的事务内尝试冻结其确定性分支。 */
final class HybridBranchPlanning {
    private static final int MAX_LOCAL_SLOTS = 9;

    private final FrozenRecipeBranch.Dispatcher dispatcher;
    private final CraftingResolver.BranchStockValidator checkStock;
    private final CheckedRecipeBranches checkedBranches;
    private Capture pending;
    int accepted;
    int submitted;
    int reused;
    private long workerHandoffNanos;
    private long workerResumeWaitNanos;
    private String lastBoundary = "";

    String summary() {
        return "submitted=" + submitted + " accepted=" + accepted + " reused=" + reused + " boundary=" + lastBoundary;
    }

    long workerHandoffNanos() { return workerHandoffNanos; }
    long workerResumeWaitNanos() { return workerResumeWaitNanos; }
    private final Map<FrozenRecipeBranch, FrozenRecipeBranch.Candidate> singleSteps = new HashMap<>();
    private final Map<StackKey, MaterialRef> identities = new HashMap<>();
    private final Map<Recipe<?>, Boolean> fixedGrids = new IdentityHashMap<>();

    HybridBranchPlanning(FrozenRecipeBranch.Dispatcher dispatcher, CraftingResolver.BranchStockValidator checkStock,
                         CheckedRecipeBranches checkedBranches) {
        this.dispatcher = dispatcher;
        this.checkStock = checkStock;
        this.checkedBranches = checkedBranches;
    }

    boolean waiting() { return pending != null; }

    void markPausedForBranch() {
        pending.pausedForWorker = true;
    }

    void cancel() { pending = null; }

    static boolean nativeMachine(Class<?> type) {
        return type == BlastingRecipe.class || type == SmeltingRecipe.class
                || type == SmokingRecipe.class || type == StonecutterRecipe.class;
    }

    boolean start(RecipeIndex.Entry entry, ResolutionContext context, int depth, int batches,
                  List<ResourceLocation> alternatives, List<String> alternativeTypes, ItemStack output,
                  PlanningStack stack, Runnable fallback, Consumer<Boolean> done) {
        if (output == null || output.isEmpty() || !context.activeConversionFamilies.isEmpty()) return false;
        if (!nativeMachine(entry.recipe().getClass()) && !fixedGrid(entry)) return false;
        var capture = new Capture(context, entry, output, batches, alternatives, alternativeTypes, stack, fallback, done);
        capture.queue.add(new Visit(entry, StackKey.of(output, true), depth));
        stack.resume(capture::advance);
        return true;
    }

    private boolean fixedGrid(RecipeIndex.Entry entry) {
        return entry.modType() == ModType.GENERIC
                && (entry.recipe() instanceof ShapedRecipe || entry.recipe() instanceof ShapelessRecipe)
                && fixedGrids.computeIfAbsent(entry.recipe(), recipe ->
                        CraftingGridOperations.isFixedCraftingGrid((CraftingRecipe) recipe));
    }

    private record Visit(RecipeIndex.Entry entry, StackKey output, int depth) {}
    private record Slot(Ingredient predicate, StackKey key, int count) {}
    private record Operation(RecipeIndex.Entry entry, StackKey output, int yield, List<Slot> slots) {}

    private final class Capture {
        final ResolutionContext ctx;
        final RecipeIndex.Entry root;
        final StackKey target;
        final int batches;
        final List<ResourceLocation> alternatives;
        final List<String> alternativeTypes;
        final PlanningStack stack;
        final Runnable fallback;
        final Consumer<Boolean> done;
        final ArrayDeque<Visit> queue = new ArrayDeque<>();
        final Map<StackKey, Long> initial = new LinkedHashMap<>();
        final Map<ResourceLocation, Operation> operations = new HashMap<>();
        final Map<MaterialRef, List<RecipeNode>> producers = new HashMap<>();
        final Set<StackKey> discovered = new HashSet<>();
        FrozenRecipeBranch.Candidate candidate;
        FrozenRecipeBranch frozen;
        int cursor;
        boolean transaction;
        boolean replayed;
        boolean pausedForWorker;
        long deliveredAtNanos;
        String checking;

        Capture(ResolutionContext ctx, RecipeIndex.Entry root, ItemStack output, int batches,
                List<ResourceLocation> alternatives, List<String> alternativeTypes, PlanningStack stack,
                Runnable fallback, Consumer<Boolean> done) {
            this.ctx = ctx;
            this.root = root;
            this.target = StackKey.of(output, true);
            this.batches = batches;
            this.alternatives = alternatives;
            this.alternativeTypes = alternativeTypes;
            this.stack = stack;
            this.fallback = fallback;
            this.done = done;
            discovered.add(target);
        }

        // 字典按精确物品和规范 NBT 双向隔离变体，后台只比较值，无需持有注册表或 Ingredient。
        MaterialRef name(StackKey key) {
            return identities.computeIfAbsent(key, ignored ->
                    new MaterialRef(ResourceLocation.fromNamespaceAndPath("rsi_branch", Integer.toString(identities.size())), ""));
        }

        void advance() {
            ctx.materialStage(PreviewMaterialProfile.Stage.CAPTURE);
            long start = System.nanoTime();
            try {
                if (!queue.isEmpty()) {
                    Visit visit = queue.removeFirst();
                    if (freeze(visit)) stack.resume(this::advance);
                    else {
                        lastBoundary = visit.entry().recipe().getId() + "/" + checking;
                        stack.resume(fallback);
                    }
                    return;
                }
                Map<MaterialRef, Long> stock = new HashMap<>();
                initial.forEach((key, amount) -> {
                    if (!key.equals(target) && amount > 0) stock.put(name(key), amount);
                });
                Operation terminal = operations.get(root.recipe().getId());
                long quantity = (long) batches * terminal.yield();
                if (operations.size() == 1) {
                    Map<MaterialRef, Long> required = new HashMap<>();
                    for (Slot slot : terminal.slots()) {
                        required.merge(name(slot.key()), (long) batches * slot.count(), Math::addExact);
                    }
                    stock.replaceAll((key, amount) -> Math.min(amount, required.getOrDefault(key, 0L)));
                }
                frozen = new FrozenRecipeBranch(producers, stock, new IngredientRef(List.of(name(target)), quantity),
                        operations.size(), RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_STATES.get());
                candidate = operations.size() == 1 ? singleSteps.get(frozen) : null;
                if (candidate == null) {
                    candidate = replayCheckedSteps(checkedBranches.stepsFor(root.recipe().getId(), batches), quantity);
                    replayed = candidate != null;
                }
                if (candidate != null) {
                    stack.resume(this::validate);
                    return;
                }
                if (operations.size() == 1 && terminal.slots().size() <= MAX_LOCAL_SLOTS) {
                    stack.resume(() -> solveLocalStep(terminal, stock));
                    return;
                }
                stack.resume(this::validate);
                pending = this;
                submitted++;
                long submittedAt = System.nanoTime();
                dispatcher.submit(frozen, result -> {
                    if (pending == this) {
                        long deliveredAt = System.nanoTime();
                        workerHandoffNanos += deliveredAt - submittedAt;
                        candidate = result;
                        if (result != null && operations.size() == 1 && singleSteps.size() < StepExecutor.maxSteps()) {
                            singleSteps.put(frozen, result);
                        }
                        if (pausedForWorker) deliveredAtNanos = System.nanoTime();
                        pending = null;
                    }
                });
            } finally {
                PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.HYBRID_CAPTURE, System.nanoTime() - start);
            }
        }

        private void solveLocalStep(Operation terminal, Map<MaterialRef, Long> remaining) {
            // 单个固定配方没有其他生产者；最多对账九个槽，缺料仍交回兼容求解。
            for (Slot slot : terminal.slots()) {
                MaterialRef material = name(slot.key());
                long left = remaining.getOrDefault(material, 0L) - (long) batches * slot.count();
                if (left < 0L) {
                    stack.resume(fallback);
                    return;
                }
                if (left == 0L) remaining.remove(material);
                else remaining.put(material, left);
            }
            candidate = new FrozenRecipeBranch.Candidate(
                    List.of(new PlannedStep(terminal.entry().recipe().getId(), batches)), remaining);
            if (singleSteps.size() < StepExecutor.maxSteps()) singleSteps.put(frozen, candidate);
            stack.resume(this::validate);
        }

        private FrozenRecipeBranch.Candidate replayCheckedSteps(List<CheckedRecipeBranches.Step> steps, long quantity) {
            if (steps.isEmpty() || steps.size() != operations.size()
                    || !steps.get(steps.size() - 1).recipeId().equals(root.recipe().getId())) return null;
            // 沿已选路线反算每步批数。库存已被前面的兼容支路占用、或已补出产物时，旧批数不能直接沿用。
            var demand = new HashMap<MaterialRef, Long>();
            demand.put(name(target), quantity);
            var remaining = new HashMap<>(frozen.stock());
            var seen = new HashSet<ResourceLocation>();
            try {
                for (int i = steps.size() - 1; i >= 0; i--) {
                    var step = steps.get(i);
                    var operation = operations.get(step.recipeId());
                    if (operation == null || !seen.add(step.recipeId()) || !ImmutableRecipeGraphProjector.material(
                            operation.output().toStack(), true).equals(step.output())) return null;
                    var output = name(operation.output());
                    long wanted = demand.getOrDefault(output, 0L);
                    long stocked = remaining.getOrDefault(output, 0L);
                    if (wanted <= stocked || step.batches() != 1L + (wanted - stocked - 1L) / operation.yield()) return null;
                    demand.remove(output);
                    remaining.put(output, Math.multiplyExact(step.batches(), operation.yield()) - (wanted - stocked));
                    for (Slot slot : operation.slots()) {
                        demand.merge(name(slot.key()), Math.multiplyExact(step.batches(), slot.count()), Math::addExact);
                    }
                }
                for (var need : demand.entrySet()) {
                    long have = remaining.getOrDefault(need.getKey(), 0L);
                    if (have < need.getValue()) return null;
                    remaining.put(need.getKey(), have - need.getValue());
                }
                return new FrozenRecipeBranch.Candidate(steps.stream().map(CheckedRecipeBranches.Step::planned).toList(), remaining);
            } catch (ArithmeticException overflow) {
                return null;
            }
        }

        boolean freeze(Visit visit) {
            checking = "budget";
            if (visit.depth() > StepExecutor.maxDepth() || operations.size() + ctx.steps.size() >= StepExecutor.maxSteps()) return false;
            var entry = visit.entry();
            var recipe = entry.recipe();
            var claim = ModRecipeHandlers.claimFor(recipe);
            var handler = claim.winner();
            Class<?> type = recipe.getClass();
            boolean machine = nativeMachine(type);
            checking = "handler";
            if (claim.ambiguous() || handler != null && !handler.supportsFixedBranchPlanning(recipe)) return false;
            if (machine ? !(handler instanceof VanillaMachineRecipeHandler) : !fixedGrid(entry)) return false;
            var output = recipe.getResultItem(ctx.level.registryAccess());
            checking = "output";
            if (output.isEmpty() || !StackKey.of(output, true).equals(visit.output())) return false;
            if (recipe instanceof CraftingRecipe grid && (!CraftingGridOperations.isCraftingRecipeAvailable(grid, ctx.player)
                    || !CraftingGridOperations.getRecipeRemainders(grid).isEmpty()
                    || !ModRecipeHandlers.tryGetSecondaryOutputs(grid, ctx.level.registryAccess()).isEmpty())) return false;
            List<Slot> slots = new ArrayList<>();
            List<IngredientRef> inputs = new ArrayList<>();
            var specs = machine ? handler.getIngredients(recipe)
                    : RecipeIngredients.extractCraftingIngredientSpecs((CraftingRecipe) recipe);
            if (specs == null) return false;
            for (IngredientSpec spec : ctx.lockedSpecs(recipe.getId(), specs)) {
                if (spec.isEmpty()) continue;
                checking = "role";
                if (!spec.consumption().equals(InputConsumption.consumed())) return false;
                Ingredient predicate = spec.ingredient();
                checking = "predicate";
                if (predicate.getClass() != Ingredient.class && !(predicate instanceof StrictNBTIngredient)) return false;
                ItemStack[] options = predicate.getItems();
                if (options.length != 1 || options[0].isEmpty() || !options[0].getCraftingRemainingItem().isEmpty()
                        || ctx.forcedRecipeFor(predicate) != null || RSIntegrationConfig.getProtectedReserve(predicate) > 0) return false;
                StackKey key = StackKey.of(options[0], true);
                long available = ctx.counts.getOrDefault(key, 0L);
                checking = "stock-or-cycle";
                if (ctx.countMatching(predicate) != available || !IngredientMatcher.test(predicate, key)
                        || ctx.recipeCycles.containsOutput(options[0])) return false;
                initial.put(key, available);
                inputs.add(new IngredientRef(List.of(name(key)), spec.count()));
                slots.add(new Slot(predicate, key, spec.count()));
                if (available == 0 && discovered.add(key)) {
                    // 只展开唯一且语义固定的生产者；机器绑定仍在服务端读。
                    var indexed = ctx.index.getOrDefault(key.item(), List.of());
                    checking = "producer";
                    if (indexed.size() != 1 || ctx.isNoRecipe(predicate)) return false;
                    var child = indexed.get(0);
                    if (ctx.excludedRecipes.contains(child.recipe().getId())) return false;
                    if (fixedGrid(child)) {
                        if (!CandidateEngine.safeFrozenGrid(child, options[0], ctx)) return false;
                    } else if (!nativeMachine(child.recipe().getClass())
                            || !CandidateEngine.safeFrozenMachine(child, ctx)) return false;
                    queue.add(new Visit(child, key, visit.depth() + 1));
                }
            }
            if (slots.isEmpty()) return false;
            initial.putIfAbsent(visit.output(), ctx.counts.getOrDefault(visit.output(), 0L));
            var node = new RecipeNode(recipe.getId(), name(visit.output()), output.getCount(), inputs,
                    entry.modType().id(), entry.recipeTypeId());
            producers.put(node.output(), List.of(node));
            operations.put(node.recipeId(), new Operation(entry, visit.output(), output.getCount(), slots));
            return true;
        }

        void validate() {
            if (pausedForWorker) workerResumeWaitNanos += System.nanoTime() - deliveredAtNanos;
            ctx.materialStage(PreviewMaterialProfile.Stage.VALIDATE);
            long start = System.nanoTime();
            try {
                if (candidate == null || candidate.steps().isEmpty()
                        || candidate.steps().size() + ctx.steps.size() > StepExecutor.maxSteps()
                        || initial.entrySet().stream().anyMatch(e -> ctx.counts.getOrDefault(e.getKey(), 0L).longValue() != e.getValue())) {
                    stack.resume(fallback);
                    return;
                }
                if (!CandidateEngine.frozenRouteStillAvailable(root, ctx)) {
                    if (ctx.materialProfile != null) ctx.materialProfile.failure("frozen-route-unavailable");
                    stack.complete(done, false);
                    return;
                }
                ctx.beginUndo();
                transaction = true;
                stack.enter(() -> { if (transaction) ctx.rollback(); });
                stack.resume(this::merge);
            } finally {
                PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.HYBRID_VALIDATE, System.nanoTime() - start);
            }
        }

        void merge() {
            ctx.materialStage(PreviewMaterialProfile.Stage.MERGE);
            long start = System.nanoTime();
            try {
                if (cursor < candidate.steps().size()) {
                    var step = candidate.steps().get(cursor++);
                    var op = operations.get(step.recipeId());
                    if (op != null && step.batches() > 0 && step.batches() <= Integer.MAX_VALUE
                            && apply(op, (int) step.batches())) {
                        stack.resume(this::merge);
                        return;
                    }
                } else if (matchesDelta()) {
                    long validationStart = System.nanoTime();
                    boolean current;
                    try {
                        ctx.materialStage(PreviewMaterialProfile.Stage.LIVE_STOCK);
                        current = checkStock.check(initial.keySet(), (key, previous, live) -> {
                            if (transaction) {
                                stack.leave();
                                transaction = false;
                            }
                            return ctx.reduceUnusedInitial(key, previous, live);
                        });
                    } finally {
                        ctx.materialStage(PreviewMaterialProfile.Stage.MERGE);
                        PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.HYBRID_VALIDATE,
                                System.nanoTime() - validationStart);
                    }
                    if (!current) {
                        if (transaction) stack.leave();
                        stack.resume(fallback);
                        return;
                    }
                    ctx.commitUndo();
                    transaction = false;
                    stack.leave();
                    accepted++;
                    if (replayed) reused++;
                    stack.complete(done, true);
                    return;
                }
                stack.leave();
                stack.resume(fallback);
            } finally {
                PerformanceMonitor.recordPlanningLatency(PlanningLatencyPhase.HYBRID_MERGE, System.nanoTime() - start);
            }
        }

        boolean matchesDelta() {
            for (var entry : initial.entrySet()) {
                StackKey key = entry.getKey();
                long expected = candidate.remaining().getOrDefault(name(key), 0L);
                if (key.equals(target)) expected = Math.addExact(expected, Math.addExact(entry.getValue(),
                        (long) batches * operations.get(root.recipe().getId()).yield()));
                else expected = Math.addExact(expected, entry.getValue() - frozen.stock().getOrDefault(name(key), 0L));
                if (ctx.counts.getOrDefault(key, 0L) != expected) return false;
            }
            return true;
        }

        boolean apply(Operation op, int count) {
            var entry = op.entry();
            boolean terminal = entry == root;
            if (!terminal && nativeMachine(entry.recipe().getClass())
                    ? !CandidateEngine.safeFrozenMachine(entry, ctx)
                    : !CandidateEngine.frozenRouteStillAvailable(entry, ctx)) return false;
            var id = ctx.allocateNodeId();
            List<InputDemand> inputs = new ArrayList<>();
            for (Slot slot : op.slots()) {
                var port = new InputPortId(id, inputs.size());
                var supply = ctx.consumeMatchingDetailed(slot.predicate(), (long) count * slot.count());
                if (!supply.complete() || supply.slices().stream().anyMatch(slice ->
                        !slice.material().equals(new MaterialKey(slot.key().item(), slot.key().tag())))) return false;
                supply.slices().forEach(slice -> ctx.addAllocation(port, slice));
                inputs.add(new InputDemand(port, slot.predicate(), supply.supplied(), DemandRole.CONSUMED, slot.key().toStack()));
            }
            var step = new ResolutionStep(entry.recipe().getId(), entry.modType(), entry.recipeTypeId(),
                    terminal ? alternatives : List.of(), terminal ? alternativeTypes : List.of(), false, count);
            var output = new OutputPortId(id, 0);
            long quantity = (long) count * op.yield();
            var material = new MaterialKey(op.output().item(), op.output().tag());
            ctx.addProduced(material.toStack(1), quantity, new MaterialSource.ProducerOutput(output));
            ctx.steps.add(step);
            ctx.addGraphNode(StepExecutor.toGraphNode(id, step, inputs,
                    List.of(OutputDeclaration.item(output, material, quantity, OutputKind.PRIMARY))));
            return true;
        }
    }
}
