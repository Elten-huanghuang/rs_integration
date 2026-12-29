package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** 在本次纯图及其完整初始库存中证明必经依赖无供给或总量不足。 */
public final class PureSupplyProof {
    private PureSupplyProof() {}

    public record Port(ResourceLocation recipe, int slot, MaterialRef material, NbtMatchMode match) {}
    public record Witness(List<Port> path) {
        public Witness { path = List.copyOf(path); }
    }

    private record Visit(RecipeNode recipe, @Nullable Path parent) {}
    private record Path(Port port, boolean reliesOnSelection, @Nullable Path parent) {}
    private record Source(@Nullable RecipeNode recipe, boolean reliesOnSelection, boolean uncertain) {
        private static final Source UNKNOWN = new Source(null, false, true);
    }

    /** 先检查整单是否有无法满足的端口，避免每次回溯都重新走到同一个缺口。 */
    @Nullable
    static IngredientRef findMissingRoot(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, int work, Runnable check) {
        if (roots.isEmpty()) return null;
        var proof = new RootProof(graph, stock, work, check);
        try {
            // 先对所有根做零索引浅检，避免前面复杂根在构建全图生产者索引或深递归时耗光预算，漏掉后面明显无产出的根。
            for (IngredientRef root : roots) {
                if (proof.directUnproducible(root)) return root;
            }
            for (IngredientRef root : roots) {
                var missing = proof.shortage(root, 0);
                if (missing != null) return missing;
            }
            return proof.findUnseeded(roots);
        } catch (Limit ignored) {
            // 超出局部探测额度时，保留原来的搜索与状态判定。
        }
        return null;
    }

    /**
     * 聚合之前只查直接、单材料的可疑缺口。扩展源可能直接提供该物品时不作证明；
     * 未确认的转换或其他根的返还也不能被当作没有供给。
     */
    @Nullable
    static IngredientRef findEarlyMissingRoot(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, int work, Runnable check, Predicate<IngredientRef> mayHaveExtension) {
        if (roots.size() == 1) {
            var root = roots.get(0);
            if (root.transition() != null || root.slotBinding() != null || root.patternBoundary() != null
                    || !likelyDirectGap(graph, stock, root, mayHaveExtension)) return null;
        }
        int first = -1;
        int remaining = work;
        // 正常足料/有直接生产者的请求不分配 RootProof 的任何集合，也不触碰库存变体索引。
        for (int i = 0; i < roots.size(); i++) {
            check.run();
            if (--remaining < 0) return null;
            var root = roots.get(i);
            if (root.transition() != null || root.slotBinding() != null || root.patternBoundary() != null) return null;
            if (first < 0 && likelyDirectGap(graph, stock, root, mayHaveExtension)) first = i;
        }
        if (first < 0) return null;
        var proof = new RootProof(graph, stock, remaining, check);
        try {
            for (int i = first; i < roots.size(); i++) {
                proof.tick();
                var root = roots.get(i);
                if (i != first && !likelyDirectGap(graph, stock, root, mayHaveExtension)) continue;
                // 这里只是常量时间提示；仍需完整核对变体、库存、联产与输入转换。
                if (proof.directUnproducible(root, true)) return root;
            }
        } catch (Limit ignored) {
            // 浅检耗尽不是缺料证明。
        }
        return null;
    }

    private static boolean likelyDirectGap(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            IngredientRef root, Predicate<IngredientRef> mayHaveExtension) {
        if (root.role() != DemandRole.CONSUMED || root.alternatives().size() != 1) return false;
        MaterialRef wanted = root.alternatives().get(0);
        return !wanted.runtimeNbt() && !wanted.constrainedNbt() && stock.getOrDefault(wanted, 0L) < root.count()
                && graph.recipesByOutput().getOrDefault(wanted, List.of()).isEmpty()
                && graph.coProductsByItem().getOrDefault(wanted.resourceId(), Set.of()).isEmpty()
                && !mayHaveExtension.test(root);
    }

    /** 单位数守恒证书：不足则无需建立反向生产者索引或逐个展开宽族生产路线。 */
    @Nullable
    static IngredientRef findUnitCountShortage(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            IngredientRef root, int work, Runnable check) {
        var proof = new RootProof(graph, stock, work, check);
        try {
            return PureQuantitySupplyProof.findUnitCountShortage(graph, stock, root, proof::tick);
        } catch (Limit ignored) {
            return null;
        }
    }

    /** 首次分支失败后，用初始库存尝试证明整单数量不足，成功请求无需承担证明成本。 */
    @Nullable
    static IngredientRef findQuantityShortage(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, int work, Runnable check) {
        var proof = new RootProof(graph, stock, work, check);
        try {
            return PureQuantitySupplyProof.findMissingRoot(proof::producerIndex, stock, roots, proof::tick, false, null);
        } catch (Limit ignored) {
            // 超出局部探测额度时，保留原来的搜索与状态判定。
        }
        return null;
    }

    /** 整批失败后、尝试枚举拆批前，允许证明无种子或终端拆回以外的总供给不足。 */
    @Nullable
    static IngredientRef findSplitShortage(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
            List<IngredientRef> roots, int work, Runnable check, @Nullable TerminalReverseRecipePolicy terminalReverse) {
        var proof = new RootProof(graph, stock, work, check);
        try {
            return PureQuantitySupplyProof.findMissingRoot(
                    proof::producerIndex, stock, roots, proof::tick, true, terminalReverse);
        } catch (Limit ignored) {
            // 超出局部探测额度时，保留原来的搜索与状态判定。
        }
        return null;
    }

    /** 耐久与未知转换保守放行，固定替换余物沿用库存和配方产物的匹配规则。 */
    static boolean mayProduceTransitionOutput(RecipeProducerIndex index, MaterialRef wanted,
                                              NbtMatchMode mode, Runnable budgetCheck) {
        if (index.hasUncertainTransitionOutput(wanted.resourceId())) return true;
        for (MaterialRef output : index.replacementOutputs(wanted.resourceId())) {
            budgetCheck.run();
            if (possibleSupply(output, wanted, mode)) return true;
        }
        return false;
    }

    private static boolean possibleSupply(MaterialRef supply, MaterialRef wanted, NbtMatchMode mode) {
        return supply.kind() == wanted.kind() && (wanted.runtimeNbt() || wanted.constrainedNbt()
                || possible(supply, wanted, mode));
    }

    private static final class RootProof {
        private static final int MAX_DEPTH = 64;
        private final ImmutableRecipeGraph graph;
        private final Runnable check;
        private int remaining;
        private final Map<ResourceLocation, List<MaterialRef>> inventory = new HashMap<>();
        private final Map<MaterialRef, Long> stock;
        private boolean stockIndexed;
        private final Map<IngredientRef, IngredientRef> proven = new HashMap<>();
        private final Set<IngredientRef> examined = new HashSet<>();
        private final Set<RecipeNode> visiting = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<RecipeNode> possible = Collections.newSetFromMap(new IdentityHashMap<>());
        private RecipeProducerIndex producers;
        private boolean transitionsIndexed;
        private boolean earlyOutputScanUsed;
        private Map<ResourceLocation, Set<MaterialRef>> replaceTransitions;
        private Set<ResourceLocation> wearTransitions;
        private boolean hasUnknownTransition;

        private RootProof(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock, int work, Runnable check) {
            this.graph = graph;
            this.stock = stock;
            this.check = check;
            remaining = work;
        }

        private void ensureInventoryIndexed() {
            if (stockIndexed) return;
            stockIndexed = true;
            for (var entry : stock.entrySet()) {
                tick();
                if (entry.getValue() <= 0L) continue;
                var material = entry.getKey();
                inventory.computeIfAbsent(material.resourceId(), ignored -> new ArrayList<>()).add(material);
            }
        }

        private List<MaterialRef> stockVariants(ResourceLocation resourceId) {
            if (stock instanceof StockViews.FrozenStockMap frozen) {
                return inventory.computeIfAbsent(resourceId, id -> frozen.variantsByItem(id, this::tick));
            }
            ensureInventoryIndexed();
            return inventory.getOrDefault(resourceId, List.of());
        }

        @Nullable
        private IngredientRef findUnseeded(List<IngredientRef> roots) {
            if (producers == null) return null;
            // 按物品族放宽 NBT、数量和槽位；只有完整传播仍够不到的端口才能证明无种子。
            if (stock instanceof StockViews.FrozenStockMap) {
                return findUnseededScoped(roots);
            }
            ensureInventoryIndexed();
            var reachable = new HashSet<ResourceLocation>();
            var pending = new ArrayDeque<ResourceLocation>();
            for (var resource : inventory.keySet()) {
                tick();
                if (reachable.add(resource)) pending.addLast(resource);
            }
            for (var resource : producers.transitionOutputs()) {
                tick();
                if (reachable.add(resource)) pending.addLast(resource);
            }
            var unresolved = new ArrayList<IngredientRef>();
            var rootFamilies = new HashMap<ResourceLocation, List<IngredientRef>>();
            for (var root : roots) {
                tick();
                if (hasReachableFamily(root, reachable)) continue;
                unresolved.add(root);
                for (var material : root.alternatives()) {
                    tick();
                    rootFamilies.computeIfAbsent(material.resourceId(), ignored -> new ArrayList<>()).add(root);
                }
            }
            if (unresolved.isEmpty()) return null;

            for (var recipe : producers.inputFree()) unlock(recipe, reachable, pending);
            var ports = new IdentityHashMap<RecipeNode, int[]>();
            var reachedRoots = new HashSet<IngredientRef>();
            while (!pending.isEmpty()) {
                tick();
                var resource = pending.removeFirst();
                for (var root : rootFamilies.getOrDefault(resource, List.of())) {
                    tick();
                    reachedRoots.add(root);
                }
                if (reachedRoots.size() == unresolved.size()) return null;
                for (var ref : producers.dependents(resource)) {
                    tick();
                    int[] state = ports.computeIfAbsent(ref.recipe(),
                            recipe -> new int[recipe.inputs().size() + 1]);
                    if (state[ref.port() + 1] == 0) {
                        state[ref.port() + 1] = 1;
                        if (++state[0] == state.length - 1) unlock(ref.recipe(), reachable, pending);
                    }
                }
            }
            for (var root : unresolved) {
                if (!reachedRoots.contains(root)) return root;
            }
            return null;
        }

        /** 大库存或大扩展报价表下，仅反向收集目标上游配方闭包并按需查种子，避免全表扫描耗尽局部预算。 */
        @Nullable
        private IngredientRef findUnseededScoped(List<IngredientRef> roots) {
            var relevant = new HashSet<ResourceLocation>();
            var reverseQueue = new ArrayDeque<ResourceLocation>();
            var relevantRecipes = Collections.newSetFromMap(new IdentityHashMap<RecipeNode, Boolean>());
            for (var root : roots) {
                for (var alt : root.alternatives()) {
                    tick();
                    if (relevant.add(alt.resourceId())) reverseQueue.addLast(alt.resourceId());
                }
            }
            while (!reverseQueue.isEmpty()) {
                tick();
                var target = reverseQueue.removeFirst();
                for (var bucket : List.of(producers.producers(target), producers.coProductProducers(target))) {
                    for (var recipe : bucket) {
                        tick();
                        if (!relevantRecipes.add(recipe)) continue;
                        for (var input : recipe.inputs()) {
                            for (var alt : input.alternatives()) {
                                tick();
                                if (relevant.add(alt.resourceId())) reverseQueue.addLast(alt.resourceId());
                            }
                        }
                    }
                }
            }

            var reachable = new HashSet<ResourceLocation>();
            var pending = new ArrayDeque<ResourceLocation>();
            for (var resource : relevant) {
                tick();
                if ((!stockVariants(resource).isEmpty() || producers.hasTransitionOutput(resource))
                        && reachable.add(resource)) {
                    pending.addLast(resource);
                }
            }
            for (var recipe : relevantRecipes) {
                tick();
                if (recipe.inputs().isEmpty()) unlock(recipe, reachable, pending);
            }
            var unresolved = new ArrayList<IngredientRef>();
            var rootFamilies = new HashMap<ResourceLocation, List<IngredientRef>>();
            for (var root : roots) {
                tick();
                if (hasReachableFamily(root, reachable)) continue;
                unresolved.add(root);
                for (var material : root.alternatives()) {
                    tick();
                    rootFamilies.computeIfAbsent(material.resourceId(), ignored -> new ArrayList<>()).add(root);
                }
            }
            if (unresolved.isEmpty()) return null;

            var ports = new IdentityHashMap<RecipeNode, int[]>();
            var reachedRoots = new HashSet<IngredientRef>();
            while (!pending.isEmpty()) {
                tick();
                var resource = pending.removeFirst();
                for (var root : rootFamilies.getOrDefault(resource, List.of())) {
                    tick();
                    reachedRoots.add(root);
                }
                if (reachedRoots.size() == unresolved.size()) return null;
                for (var ref : producers.dependents(resource)) {
                    if (!relevantRecipes.contains(ref.recipe())) continue;
                    tick();
                    int[] state = ports.computeIfAbsent(ref.recipe(),
                            recipe -> new int[recipe.inputs().size() + 1]);
                    if (state[ref.port() + 1] == 0) {
                        state[ref.port() + 1] = 1;
                        if (++state[0] == state.length - 1) unlock(ref.recipe(), reachable, pending);
                    }
                }
            }
            for (var root : unresolved) {
                if (!reachedRoots.contains(root)) return root;
            }
            return null;
        }

        private boolean hasReachableFamily(IngredientRef root, Set<ResourceLocation> reachable) {
            for (var material : root.alternatives()) {
                tick();
                if (reachable.contains(material.resourceId())) return true;
            }
            return false;
        }

        private void unlock(RecipeNode recipe, Set<ResourceLocation> reachable, ArrayDeque<ResourceLocation> pending) {
            tick();
            for (var material : recipe.guaranteedOutputs().keySet()) {
                tick();
                if (reachable.add(material.resourceId())) pending.addLast(material.resourceId());
            }
        }

        private void tick() {
            check.run();
            if (--remaining < 0) throw Limit.INSTANCE;
        }

        private RecipeProducerIndex producerIndex() {
            if (producers == null) producers = PlanningLookupCache.producerIndex(graph, this::tick);
            return producers;
        }

        private boolean mayProduceTransition(MaterialRef wanted, NbtMatchMode mode) {
            if (producers != null) return mayProduceTransitionOutput(producers, wanted, mode, this::tick);
            if (!transitionsIndexed) {
                transitionsIndexed = true;
                var transitionRecipes = graph.transitionRecipes();
                if (!transitionRecipes.isEmpty()) {
                    replaceTransitions = new HashMap<>();
                    wearTransitions = new HashSet<>();
                    for (RecipeNode recipe : transitionRecipes) {
                        tick();
                        for (IngredientRef input : recipe.inputs()) {
                            tick();
                            var transition = input.transition();
                            if (transition == null) continue;
                            if (transition instanceof FrozenInputTransition.Replace replace) {
                                if (replace.replacement() != null) {
                                    MaterialRef replacement = replace.replacement().material();
                                    replaceTransitions.computeIfAbsent(replacement.resourceId(),
                                            ignored -> new HashSet<>()).add(replacement);
                                }
                            } else if (transition instanceof FrozenInputTransition.Wear) {
                                for (MaterialRef alt : input.alternatives()) {
                                    tick();
                                    wearTransitions.add(alt.resourceId());
                                }
                            } else {
                                hasUnknownTransition = true;
                            }
                        }
                    }
                }
            }
            if (hasUnknownTransition) return true;
            if (wearTransitions != null && wearTransitions.contains(wanted.resourceId())) return true;
            if (replaceTransitions == null) return false;
            Set<MaterialRef> replacements = replaceTransitions.get(wanted.resourceId());
            if (replacements == null) return false;
            for (MaterialRef output : replacements) {
                tick();
                if (possibleSupply(output, wanted, mode)) return true;
            }
            return false;
        }

        private boolean hasStock(IngredientRef demand) {
            long left = demand.count();
            var counted = new HashSet<MaterialRef>();
            for (int i = 0; i < demand.alternatives().size(); i++) {
                tick();
                var wanted = demand.alternatives().get(i);
                for (var variant : stockVariants(wanted.resourceId())) {
                    tick();
                    if (possibleSupply(variant, wanted, demand.modeAt(i)) && counted.add(variant)) {
                        long count = stock.get(variant);
                        if (count >= left) return true;
                        left -= count;
                    }
                }
            }
            return false;
        }

        /** 不构建全图生产者索引，快速判定单根是否既缺库存又无任何主产物/副产物/转换余物可产出。 */
        private boolean directUnproducible(IngredientRef demand) {
            return directUnproducible(demand, false);
        }

        private boolean directUnproducible(IngredientRef demand, boolean avoidIndexBuild) {
            tick();
            if (hasStock(demand)) return false;
            for (int i = 0; i < demand.alternatives().size(); i++) {
                tick();
                var wanted = demand.alternatives().get(i);
                var mode = demand.modeAt(i);
                if (mayProduceTransition(wanted, mode)) return false;
                for (var coProduct : graph.coProductsByItem().getOrDefault(wanted.resourceId(), Set.of())) {
                    tick();
                    if (coProduct.kind() == wanted.kind()) return false;
                }
                if (!graph.hasTaggedOutputs()) {
                    // 全部产物键均为稳定的无标签身份，同种资源只有一个匹配桶；不为一个缺料物品构建全图索引。
                    var plain = wanted.nbt().isEmpty() && !wanted.runtimeNbt() && !wanted.constrainedNbt()
                            ? wanted : new MaterialRef(wanted.kind(), wanted.resourceId(), "", false, false);
                    if (mayProducePrimary(plain, wanted, mode)) return false;
                } else {
                    var published = PublishedProjectionStore.publishedOutputVariants(graph.outputKeySource(), wanted.resourceId());
                    if (published != null) {
                        for (var output : published) {
                            tick();
                            if (mayProducePrimary(output, wanted, mode)) return false;
                        }
                    } else if (avoidIndexBuild) {
                        // 未发布的带标签图只允许一次有界顺扫；绝不按多个可疑根反复扫全图。
                        if (earlyOutputScanUsed) return false;
                        earlyOutputScanUsed = true;
                        for (var output : graph.recipesByOutput().keySet()) {
                            tick();
                            if (output.resourceId().equals(wanted.resourceId())
                                    && mayProducePrimary(output, wanted, mode)) return false;
                        }
                    } else {
                        for (var output : PlanningLookupCache.outputVariants(graph, wanted.resourceId(), this::tick)) {
                            tick();
                            if (mayProducePrimary(output, wanted, mode)) return false;
                        }
                    }
                }
            }
            return true;
        }

        private boolean mayProducePrimary(MaterialRef output, MaterialRef wanted, NbtMatchMode mode) {
            if (output.kind() != wanted.kind()) return false;
            for (var recipe : graph.recipesByOutput().getOrDefault(output, List.of())) {
                tick();
                boolean dynamic = recipe.dynamicIdentityTargetable() || recipe.outputNbtCopy() != null
                        || recipe.output().runtimeNbt() || recipe.output().constrainedNbt()
                        || "smithing".equals(recipe.modTypeId());
                if (dynamic || possibleSupply(output, wanted, mode)) return true;
            }
            return false;
        }

        @Nullable
        private IngredientRef shortage(IngredientRef demand, int depth) {
            tick();
            if (depth >= MAX_DEPTH) return null;
            if (!examined.add(demand)) return proven.get(demand);
            if (hasStock(demand)) return null;

            producerIndex();
            IngredientRef common = null;
            int blocked = 0;
            for (int i = 0; i < demand.alternatives().size(); i++) {
                tick();
                var wanted = demand.alternatives().get(i);
                var mode = demand.modeAt(i);
                if (mayProduceTransition(wanted, mode)) return null;
                // 允许所有图内配方和副产物参与供给上界；忽略配方锁、槽位及库存竞争。
                for (var bucket : List.of(producers.producers(wanted.resourceId()),
                        producers.coProductProducers(wanted.resourceId()))) {
                    for (var recipe : bucket) {
                        tick();
                        boolean matches = false;
                        boolean dynamic = recipe.dynamicIdentityTargetable() || recipe.outputNbtCopy() != null
                                || recipe.output().runtimeNbt() || recipe.output().constrainedNbt()
                                || "smithing".equals(recipe.modTypeId());
                        for (var output : recipe.guaranteedOutputs().keySet()) {
                            tick();
                            if (output.kind() == wanted.kind() && output.resourceId().equals(wanted.resourceId())
                                    && (dynamic || possibleSupply(output, wanted, mode))) {
                                matches = true;
                                break;
                            }
                        }
                        if (!matches) continue;
                        if (dynamic) return null;
                        if (possible.contains(recipe) || !visiting.add(recipe)) return null;
                        IngredientRef witness = null;
                        try {
                            for (var input : recipe.inputs()) {
                                witness = shortage(input, depth + 1);
                                if (witness != null) break;
                            }
                        } finally {
                            visiting.remove(recipe);
                        }
                        if (witness == null) {
                            possible.add(recipe);
                            return null;
                        }
                        if (blocked++ == 0) common = witness;
                        else if (!witness.equals(common)) common = demand;
                    }
                }
            }
            // 没有统一的下游缺口时，仅报告必经端口本身。
            IngredientRef missing = common == null || demand.alternatives().size() != 1 ? demand : common;
            proven.put(demand, missing);
            return missing;
        }
    }

    @Nullable
    static Witness proveGap(MaterialRef uncovered, ImmutableRecipeGraph graph,
            ResourceLocation targetId, Map<MaterialRef, Long> stock, Map<ResourceLocation, ResourceLocation> forced,
            PlanningPreferences preferences, Set<ResourceLocation> catalystOutputs, Set<ResourceLocation> catalystRecipes,
            int work, long deadline) {
        if (uncovered == null || !preferences.ingredientChoices().isEmpty()) return null;
        RecipeNode target = graph.recipesById().get(targetId);
        // 有其他终端生产者时，反向换算策略可能改为直接规划终端产物。
        if (target == null || graph.recipesByOutput().getOrDefault(target.output(), List.of()).size() != 1
                || !fixed(target) || catalystRecipes.contains(targetId)) return null;
        var budget = new Budget(work, deadline);
        try {
            // 根复制配方按净增量规划，不能把其输入当作必经根槽。
            for (var input : target.inputs()) {
                budget.tick();
                for (var alt : input.alternatives()) {
                    budget.tick();
                    if (alt.resourceId().equals(target.output().resourceId())) return null;
                }
            }
            var outputs = index(graph.recipesByOutput().keySet(), budget);
            var inventory = index(stock.keySet(), budget);
            var pending = new ArrayDeque<Visit>();
            var visited = new HashSet<ResourceLocation>();
            pending.add(new Visit(target, null));
            visited.add(targetId);
            while (!pending.isEmpty()) {
                Visit visit = pending.removeFirst();
                var ports = visit.recipe.inputs();
                for (int i = 0; i < ports.size(); i++) {
                    budget.tick();
                    IngredientRef input = ports.get(i);
                    if (input.role() != DemandRole.CONSUMED || !input.recursive() || input.alternatives().size() != 1) continue;
                    MaterialRef wanted = input.alternatives().get(0);
                    if (wanted.runtimeNbt() || wanted.constrainedNbt() || catalystOutputs.contains(wanted.resourceId())
                            || supplied(input, wanted, stock, inventory, graph, budget)) continue;
                    var source = source(graph, input, wanted, outputs.getOrDefault(wanted.resourceId(), List.of()),
                            ForcedRecipeGraphProjector.forcedRecipeFor(wanted, forced), preferences, budget);
                    if (source.uncertain()) continue;
                    var only = source.recipe();
                    var path = new Path(new Port(visit.recipe.recipeId(), i, wanted, input.nbtMatchMode()),
                            source.reliesOnSelection(), visit.parent);
                    if (only == null && wanted.kind() == uncovered.kind()
                            && wanted.resourceId().equals(uncovered.resourceId())) {
                        var witness = verifyPath(graph, path, budget);
                        if (witness != null) return witness;
                    }
                    if (only != null && !preferences.isNoRecipe(wanted) && !catalystRecipes.contains(only.recipeId())
                            && visited.add(only.recipeId())) pending.addLast(new Visit(only, path));
                }
            }
        } catch (Limit ignored) {
            // 证据不完整时继续既有有界搜索。
        }
        return null;
    }

    private static Source source(ImmutableRecipeGraph graph, IngredientRef input, MaterialRef wanted,
            List<MaterialRef> variants, @Nullable ResourceLocation forced, PlanningPreferences preferences, Budget budget) {
        RecipeNode only = null;
        boolean usedSelection = false;
        for (var output : variants) {
            budget.tick();
            if (output.kind() != wanted.kind()) continue;
            boolean matches = ImmutableRecipeGraphProjector.matchesAlternative(output, wanted, input.nbtMatchMode());
            for (var recipe : graph.recipesByOutput().get(output)) {
                budget.tick();
                if (preferences.excludes(recipe.recipeId())) continue;
                // 动态专化可以改变输出 NBT 及输入。
                if (!fixed(recipe) || !recipe.output().equals(output)) return Source.UNKNOWN;
                if (!matches) continue;
                if (forced != null && output.equals(wanted) && !recipe.recipeId().equals(forced)) {
                    usedSelection = true;
                    continue;
                }
                if (only != null) return Source.UNKNOWN;
                only = recipe;
            }
        }
        return new Source(only, usedSelection, false);
    }

    @Nullable
    private static Witness verifyPath(ImmutableRecipeGraph graph, Path path, Budget budget) {
        var ports = new ArrayDeque<Port>();
        var restricted = new HashMap<ResourceLocation, MaterialRef>();
        for (Path step = path; step != null; step = step.parent) {
            budget.tick();
            ports.addFirst(step.port);
            if (step.reliesOnSelection) {
                var material = step.port.material();
                var previous = restricted.put(material.resourceId(), material);
                if (previous != null && !previous.equals(material)) return null;
            }
        }
        // 其他变体的槽位可能按另一强制键执行同物品配方，留下可共享的主产物余量。
        if (!restricted.isEmpty()) {
            for (var candidates : graph.recipesByOutput().values()) {
                budget.tick();
                for (var recipe : candidates) {
                    budget.tick();
                    for (var input : recipe.inputs()) {
                        budget.tick();
                        for (var alternative : input.alternatives()) {
                            budget.tick();
                            var wanted = restricted.get(alternative.resourceId());
                            if (wanted != null && (!alternative.equals(wanted) || !fixed(recipe))) return null;
                        }
                    }
                }
            }
        }
        return new Witness(List.copyOf(ports));
    }

    private static boolean fixed(RecipeNode recipe) {
        return !recipe.dynamicIdentityTargetable() && !recipe.output().runtimeNbt()
                && !recipe.output().constrainedNbt() && !"smithing".equals(recipe.modTypeId());
    }

    private static Map<ResourceLocation, List<MaterialRef>> index(Set<MaterialRef> materials, Budget budget) {
        var result = new HashMap<ResourceLocation, List<MaterialRef>>();
        for (var material : materials) {
            budget.tick();
            result.computeIfAbsent(material.resourceId(), ignored -> new ArrayList<>()).add(material);
        }
        return result;
    }

    private static boolean supplied(IngredientRef input, MaterialRef wanted, Map<MaterialRef, Long> stock,
            Map<ResourceLocation, List<MaterialRef>> inventory, ImmutableRecipeGraph graph, Budget budget) {
        for (var material : inventory.getOrDefault(wanted.resourceId(), List.of())) {
            budget.tick();
            if (stock.get(material) > 0 && possible(material, wanted, input.nbtMatchMode())) return true;
        }
        // 高估可用副产物，即使产生它的主路线未必被使用。
        for (var output : graph.coProductsByItem().getOrDefault(wanted.resourceId(), Set.of())) {
            budget.tick();
            if (possible(output, wanted, input.nbtMatchMode())) return true;
        }
        return false;
    }

    private static boolean possible(MaterialRef supply, MaterialRef wanted, NbtMatchMode mode) {
        return supply.kind() == wanted.kind() && (supply.runtimeNbt() || supply.constrainedNbt()
                || ImmutableRecipeGraphProjector.matchesAlternative(supply, wanted, mode));
    }

    private static final class Budget {
        private int work;
        private final long deadline;
        Budget(int work, long deadline) { this.work = work; this.deadline = deadline; }
        void tick() {
            PlanningThreadContext.throwIfCancelled();
            if (--work < 0 || System.nanoTime() >= deadline) throw Limit.INSTANCE;
        }
    }

    private static final class Limit extends RuntimeException {
        static final Limit INSTANCE = new Limit();
        private Limit() { super(null, null, false, false); }
    }
}
