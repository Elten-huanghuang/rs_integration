package com.huanghuang.rsintegration.crafting.planning.model;

import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import net.minecraft.resources.ResourceLocation;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Iterator;

/** 只包含冻结值，后台线程可以安全遍历。 */
public final class ImmutableRecipeGraph {
    private final Map<MaterialRef, List<RecipeNode>> recipesByOutput;
    private final Map<ResourceLocation, RecipeNode> recipesById;
    private final Map<ResourceLocation, Set<MaterialRef>> coProductsByItem;
    private final boolean requestLocal;
    private final List<RecipeNode> frozenVariants;
    private final boolean hasStatefulRecipes;
    private final boolean hasTaggedOutputs;
    private final boolean hasPatternBoundaries;
    private final List<RecipeNode> transitionRecipes;
    @Nullable
    private final ImmutableRecipeGraph outputKeyParent;

    public ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput,
                                Map<ResourceLocation, RecipeNode> recipesById,
                                Map<ResourceLocation, Set<MaterialRef>> coProductsByItem) {
        this(recipesByOutput, recipesById, coProductsByItem, false, List.of());
    }

    public ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput,
                                Map<ResourceLocation, RecipeNode> recipesById, boolean requestLocal) {
        this(recipesByOutput, recipesById, indexCoProducts(recipesByOutput), requestLocal, List.of());
    }

    public ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput,
                                Map<ResourceLocation, RecipeNode> recipesById) {
        this(recipesByOutput, recipesById, indexCoProducts(recipesByOutput));
    }

    public ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput) {
        this(recipesByOutput, indexById(recipesByOutput));
    }

    public ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput,
                                Map<ResourceLocation, RecipeNode> recipesById,
                                Map<ResourceLocation, Set<MaterialRef>> coProductsByItem,
                                boolean requestLocal, List<RecipeNode> frozenVariants) {
        int outCap = Math.max(4, recipesByOutput.size() * 4 / 3 + 1);
        Map<MaterialRef, List<RecipeNode>> copiedOutputs = new HashMap<>(outCap);
        List<RecipeNode> transitions = new ArrayList<>();
        boolean stateful = false;
        boolean taggedOut = false;
        boolean boundaries = false;
        for (Map.Entry<MaterialRef, List<RecipeNode>> entry : recipesByOutput.entrySet()) {
            MaterialRef outKey = entry.getKey();
            if (!taggedOut && (!outKey.nbt().isEmpty() || outKey.runtimeNbt() || outKey.constrainedNbt())) {
                taggedOut = true;
            }
            List<RecipeNode> list = List.copyOf(entry.getValue());
            copiedOutputs.put(outKey, list);
            for (int i = 0, n = list.size(); i < n; i++) {
                RecipeNode candidate = list.get(i);
                if (requestLocal && !boundaries && hasBoundary(candidate)) boundaries = true;
                if (!stateful && candidate.outputNbtCopy() != null) {
                    stateful = true;
                }
                if (candidate.hasInputTransitions()) {
                    transitions.add(candidate);
                }
            }
        }
        this.recipesByOutput = Collections.unmodifiableMap(copiedOutputs);
        this.recipesById = Map.copyOf(recipesById);
        if (!stateful || requestLocal && !boundaries) {
            for (RecipeNode node : this.recipesById.values()) {
                if (requestLocal && !boundaries && hasBoundary(node)) boundaries = true;
                if (node.outputNbtCopy() != null) stateful = true;
                if (stateful && (!requestLocal || boundaries)) break;
            }
        }
        this.frozenVariants = List.copyOf(frozenVariants);
        int coCap = Math.max(4, coProductsByItem.size() * 4 / 3 + 1);
        Map<ResourceLocation, Set<MaterialRef>> copiedCo = new HashMap<>(coCap);
        for (Map.Entry<ResourceLocation, Set<MaterialRef>> entry : coProductsByItem.entrySet()) {
            copiedCo.put(entry.getKey(), Set.copyOf(entry.getValue()));
        }
        this.coProductsByItem = Collections.unmodifiableMap(copiedCo);
        this.requestLocal = requestLocal;
        this.hasStatefulRecipes = stateful;
        this.hasTaggedOutputs = taggedOut;
        this.transitionRecipes = List.copyOf(transitions);
        // 边界只出现在请求局部图；并入已有目录构造过程，不再额外遍历普通输出桶。
        if (requestLocal && !boundaries) {
            for (RecipeNode variant : this.frozenVariants) {
                if (hasBoundary(variant)) {
                    boundaries = true;
                    break;
                }
            }
        }
        this.hasPatternBoundaries = boundaries;
        this.outputKeyParent = null;
    }

    private ImmutableRecipeGraph(Map<MaterialRef, List<RecipeNode>> recipesByOutput,
                                 ImmutableRecipeGraph parent, List<RecipeNode> transitionRecipes) {
        this.recipesByOutput = recipesByOutput;
        this.recipesById = parent.recipesById;
        this.coProductsByItem = parent.coProductsByItem;
        this.requestLocal = parent.requestLocal;
        this.frozenVariants = parent.frozenVariants;
        this.hasStatefulRecipes = parent.hasStatefulRecipes;
        this.hasTaggedOutputs = parent.hasTaggedOutputs;
        this.hasPatternBoundaries = parent.hasPatternBoundaries;
        this.transitionRecipes = transitionRecipes;
        this.outputKeyParent = parent.outputKeySource();
    }

    /** Returns the ancestor graph that owns the identical set of output MaterialRef keys. */
    public ImmutableRecipeGraph outputKeySource() {
        return outputKeyParent != null ? outputKeyParent : this;
    }

    /** 覆盖已有输出桶的候选列表，纯重排复用转换索引，增删候选时同步更新。 */
    public ImmutableRecipeGraph withReorderedOutputs(Map<MaterialRef, List<RecipeNode>> overrides) {
        if (overrides.isEmpty()) return this;
        Map<MaterialRef, List<RecipeNode>> immutableOverrides = new HashMap<>(Math.max(4, overrides.size() * 4 / 3 + 1));
        for (Map.Entry<MaterialRef, List<RecipeNode>> entry : overrides.entrySet()) {
            if (!recipesByOutput.containsKey(entry.getKey())) {
                throw new IllegalArgumentException("不能重排图中不存在的产物：" + entry.getKey());
            }
            immutableOverrides.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        return new ImmutableRecipeGraph(new ReorderedOutputMap(this.recipesByOutput, immutableOverrides), this,
                updatedTransitionRecipes(immutableOverrides));
    }

    private List<RecipeNode> updatedTransitionRecipes(Map<MaterialRef, List<RecipeNode>> overrides) {
        // 同一节点可能出现在多个输出桶中，按出现次数扣除覆盖桶，避免误删其他桶仍可执行的转换。
        Map<RecipeNode, Integer> removed = new IdentityHashMap<>();
        for (MaterialRef output : overrides.keySet()) {
            for (RecipeNode recipe : recipesByOutput.get(output)) {
                if (recipe.hasInputTransitions()) removed.merge(recipe, 1, Integer::sum);
            }
        }
        List<RecipeNode> added = new ArrayList<>();
        for (List<RecipeNode> recipes : overrides.values()) {
            for (RecipeNode recipe : recipes) {
                if (!recipe.hasInputTransitions()) continue;
                Integer count = removed.get(recipe);
                if (count == null) added.add(recipe);
                else if (count == 1) removed.remove(recipe);
                else removed.put(recipe, count - 1);
            }
        }
        if (removed.isEmpty() && added.isEmpty()) return transitionRecipes;
        List<RecipeNode> updated = new ArrayList<>(transitionRecipes.size() + added.size());
        for (RecipeNode recipe : transitionRecipes) {
            Integer count = removed.get(recipe);
            if (count == null) updated.add(recipe);
            else if (count == 1) removed.remove(recipe);
            else removed.put(recipe, count - 1);
        }
        updated.addAll(added);
        return List.copyOf(updated);
    }

    private static final class ReorderedOutputMap extends AbstractMap<MaterialRef, List<RecipeNode>> {
        private final Map<MaterialRef, List<RecipeNode>> base;
        private final Map<MaterialRef, List<RecipeNode>> overrides;

        private ReorderedOutputMap(Map<MaterialRef, List<RecipeNode>> base,
                                   Map<MaterialRef, List<RecipeNode>> overrides) {
            this.base = base;
            this.overrides = overrides;
        }

        @Override public List<RecipeNode> get(Object key) {
            List<RecipeNode> over = overrides.get(key);
            return over != null ? over : base.get(key);
        }

        @Override public boolean containsKey(Object key) { return overrides.containsKey(key) || base.containsKey(key); }
        @Override public int size() { return base.size(); }
        @Override public Set<MaterialRef> keySet() { return base.keySet(); }

        @Override public Set<Entry<MaterialRef, List<RecipeNode>>> entrySet() {
            return new AbstractSet<>() {
                @Override public int size() { return base.size(); }
                @Override public Iterator<Entry<MaterialRef, List<RecipeNode>>> iterator() {
                    var it = base.entrySet().iterator();
                    return new Iterator<>() {
                        @Override public boolean hasNext() { return it.hasNext(); }
                        @Override public Entry<MaterialRef, List<RecipeNode>> next() {
                            Entry<MaterialRef, List<RecipeNode>> e = it.next();
                            List<RecipeNode> over = overrides.get(e.getKey());
                            return over != null ? Map.entry(e.getKey(), over) : e;
                        }
                    };
                }
            };
        }
    }

    public Map<MaterialRef, List<RecipeNode>> recipesByOutput() {
        return recipesByOutput;
    }

    public Map<ResourceLocation, RecipeNode> recipesById() {
        return recipesById;
    }

    public Map<ResourceLocation, Set<MaterialRef>> coProductsByItem() {
        return coProductsByItem;
    }

    public boolean requestLocal() {
        return requestLocal;
    }

    public List<RecipeNode> frozenVariants() {
        return frozenVariants;
    }

    /** 含输入转换规则（容器返还/耐久损耗）的配方列表，供缺料预检按需检查余物供给。 */
    public List<RecipeNode> transitionRecipes() {
        return transitionRecipes;
    }

    public boolean hasStatefulRecipes() {        return hasStatefulRecipes;
    }

    private static boolean hasBoundary(RecipeNode node) {
        for (var input : node.inputs()) if (input.patternBoundary() != null) return true;
        return false;
    }

    public boolean hasPatternBoundaries() {
        return hasPatternBoundaries;
    }

    public boolean hasTaggedOutputs() {        return hasTaggedOutputs;
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof ImmutableRecipeGraph graph
                && requestLocal == graph.requestLocal
                && recipesByOutput.equals(graph.recipesByOutput)
                && recipesById.equals(graph.recipesById)
                && coProductsByItem.equals(graph.coProductsByItem)
                && frozenVariants.equals(graph.frozenVariants);
    }

    @Override
    public int hashCode() {
        return Objects.hash(recipesByOutput, recipesById, coProductsByItem, requestLocal, frozenVariants);
    }

    @Override
    public String toString() {
        return "ImmutableRecipeGraph[recipesByOutput=" + recipesByOutput.size()
                + ", recipesById=" + recipesById.size()
                + ", coProductsByItem=" + coProductsByItem.size()
                + ", requestLocal=" + requestLocal
                + ", frozenVariants=" + frozenVariants.size() + "]";
    }

    public ImmutableRecipeGraph withFilteredOutputs(Map<MaterialRef, List<RecipeNode>> filtered) {
        Map<ResourceLocation, RecipeNode> indexed = indexById(filtered);
        recipesById.forEach((id, node) -> {
            if (filtered.getOrDefault(node.output(), List.of()).contains(node)) indexed.put(id, node);
        });
        return new ImmutableRecipeGraph(filtered, indexed, indexCoProducts(filtered), requestLocal,
                frozenVariants.stream().filter(node -> indexed.containsKey(node.recipeId())).toList());
    }

    /** 仅作延后需求的静态筛选，不能用于检索可生产目标。 */
    public static Map<ResourceLocation, Set<MaterialRef>> indexCoProducts(            Map<MaterialRef, List<RecipeNode>> recipesByOutput) {
        Map<ResourceLocation, Set<MaterialRef>> indexed = new LinkedHashMap<>();
        for (List<RecipeNode> candidates : recipesByOutput.values()) {
            for (RecipeNode recipe : candidates) {
                if (recipe.guaranteedOutputs().size() < 2) continue;
                for (MaterialRef output : recipe.guaranteedOutputs().keySet()) {
                    if (!output.equals(recipe.output())) {
                        indexed.computeIfAbsent(output.itemId(), ignored -> new LinkedHashSet<>()).add(output);
                    }
                }
            }
        }
        return indexed;
    }

    private static Map<ResourceLocation, RecipeNode> indexById(
            Map<MaterialRef, List<RecipeNode>> recipesByOutput) {
        // 同一配方 ID 可有不同机器、不同输出的变体。ID 查询只提供稳定的默认根，
        // 具体递归与机器选择仍保留每个输出桶内的独立节点。
        Comparator<RecipeNode> order = Comparator.comparing(RecipeNode::modTypeId)
                .thenComparing(node -> node.output().kind())
                .thenComparing(node -> node.output().resourceId())
                .thenComparing(node -> node.output().nbt())
                .thenComparing(node -> node.output().runtimeNbt())
                .thenComparing(node -> node.output().constrainedNbt());
        Map<ResourceLocation, RecipeNode> indexed = new LinkedHashMap<>();
        for (List<RecipeNode> candidates : recipesByOutput.values()) {
            for (RecipeNode candidate : candidates) {
                indexed.merge(candidate.recipeId(), candidate,
                        (left, right) -> order.compare(left, right) <= 0 ? left : right);
            }
        }
        return indexed;
    }

    public enum ResourceKind {
        ITEM,
        FLUID
    }

    /**
     * 与具体槽位实现无关的配方资源身份。
     *
     * <p>runtimeNbt 表示未知；constrainedNbt 仅保证已建模的状态下限，不能用作精确 NBT。</p>
     */
    public record MaterialRef(ResourceKind kind, ResourceLocation resourceId, String nbt,
                              boolean runtimeNbt, boolean constrainedNbt) {
        public MaterialRef(ResourceLocation itemId, String nbt) {
            this(ResourceKind.ITEM, itemId, nbt, false, false);
        }

        public MaterialRef(ResourceLocation itemId, String nbt, boolean runtimeNbt) {
            this(ResourceKind.ITEM, itemId, nbt, runtimeNbt, false);
        }

        public MaterialRef(ResourceLocation itemId, String nbt, boolean runtimeNbt,
                           boolean constrainedNbt) {
            this(ResourceKind.ITEM, itemId, nbt, runtimeNbt, constrainedNbt);
        }

        public static MaterialRef fluid(ResourceLocation fluidId, String nbt) {
            return new MaterialRef(ResourceKind.FLUID, fluidId, nbt, false, false);
        }

        public static MaterialRef fluid(ResourceLocation fluidId) {
            return fluid(fluidId, "");
        }

        public MaterialRef {
            if (kind == null || resourceId == null) {
                throw new IllegalArgumentException("resource kind and id are required");
            }
            if (nbt == null || nbt.isEmpty()) {
                nbt = "";
            } else {
                String normalized = CanonicalNbt.normalizeSnbt(nbt);
                nbt = normalized == null ? "" : normalized;
            }
            if (runtimeNbt && !nbt.isEmpty()) throw new IllegalArgumentException("unknown output NBT");
            if (constrainedNbt && (runtimeNbt || nbt.isEmpty())) {
                throw new IllegalArgumentException("missing constrained output NBT");
            }
        }

        /** 兼容旧的仅物品调用点；新代码应按 kind 分支后使用 resourceId。 */
        public ResourceLocation itemId() {
            return resourceId;
        }

        public boolean isItem() {
            return kind == ResourceKind.ITEM;
        }

        public boolean isFluid() {
            return kind == ResourceKind.FLUID;
        }
    }

    public enum NbtMatchMode {
        ANY,
        EXACT,
        PARTIAL,
        /** 发料槽绑定使用实体变体身份，不接受 NBT 等价桥。 */
        STACK_IDENTITY,
        /** 刀名相同且杀敌数、魂、精炼达到下限。 */
        SLASHBLADE;

        public boolean custom() {
            return this == SLASHBLADE;
        }
    }

    /** 精确原始身份的最小证明：非空标签沿用 MaterialRef 已冻结的规范字符串。 */
    public enum RawTagIdentity { ABSENT, EMPTY, PRESENT }

    public record IngredientRef(List<MaterialRef> alternatives, long count,
                                NbtMatchMode nbtMatchMode, DemandRole role,
                                boolean recursive, @Nullable MachineSlotBinding slotBinding,
                                List<NbtMatchMode> branchModes,
                                @Nullable InputTransition transition,
                                @Nullable RawTagIdentity rawTagIdentity,
                                @Nullable PatternBoundary patternBoundary) {
        public IngredientRef(List<MaterialRef> alternatives, long count, NbtMatchMode nbtMatchMode,
                             DemandRole role, boolean recursive, @Nullable MachineSlotBinding slotBinding,
                             List<NbtMatchMode> branchModes, @Nullable InputTransition transition) {
            this(alternatives, count, nbtMatchMode, role, recursive, slotBinding, branchModes, transition, null, null);
        }

        public IngredientRef withRawTagIdentity(@Nullable RawTagIdentity identity) {
            if (rawTagIdentity == identity) return this;
            return new IngredientRef(alternatives, count, nbtMatchMode, role, recursive, slotBinding,
                    branchModes, transition, identity, patternBoundary);
        }

        public IngredientRef withPatternBoundary(@Nullable PatternBoundary boundary) {
            if (Objects.equals(patternBoundary, boundary)) return this;
            return new IngredientRef(alternatives, count, nbtMatchMode, role, recursive, slotBinding,
                    branchModes, transition, rawTagIdentity, boundary);
        }

        // 原始身份仅供原生精确点查；不改变原规划器的配料等价、排序或哈希语义。
        @Override public boolean equals(Object other) {
            return this == other || other instanceof IngredientRef input
                    && count == input.count && recursive == input.recursive && role == input.role
                    && nbtMatchMode == input.nbtMatchMode && alternatives.equals(input.alternatives)
                    && Objects.equals(slotBinding, input.slotBinding) && branchModes.equals(input.branchModes)
                    && Objects.equals(transition, input.transition) && Objects.equals(patternBoundary, input.patternBoundary);
        }

        @Override public int hashCode() {
            int hash = alternatives.hashCode();
            hash = 31 * hash + Long.hashCode(count);
            hash = 31 * hash + nbtMatchMode.hashCode();
            hash = 31 * hash + role.hashCode();
            hash = 31 * hash + Boolean.hashCode(recursive);
            hash = 31 * hash + Objects.hashCode(slotBinding);
            hash = 31 * hash + branchModes.hashCode();
            hash = 31 * hash + Objects.hashCode(transition);
            return patternBoundary == null ? hash : 31 * hash + patternBoundary.hashCode();
        }
        public IngredientRef(List<MaterialRef> alternatives, long count, NbtMatchMode nbtMatchMode,
                             DemandRole role, boolean recursive, @Nullable MachineSlotBinding slotBinding,
                             List<NbtMatchMode> branchModes) {
            this(alternatives, count, nbtMatchMode, role, recursive, slotBinding, branchModes, null);
        }

        /** 改变消费契约时不可把旧边界误作已经核验的新目标。 */
        private PatternBoundary revalidateBoundary(boolean unchanged) {
            return patternBoundary == null || unchanged ? patternBoundary : new PatternBoundary(null, true);
        }

        public IngredientRef withTransition(InputTransition rule, DemandRole transitionRole) {            return new IngredientRef(alternatives, count, nbtMatchMode, transitionRole,
                    recursive, slotBinding, branchModes, rule, rawTagIdentity, revalidateBoundary(Objects.equals(transition, rule) && role == transitionRole));
        }
        public IngredientRef(List<MaterialRef> alternatives, long count, NbtMatchMode nbtMatchMode,
                             DemandRole role, boolean recursive, @Nullable MachineSlotBinding slotBinding) {
            this(alternatives, count, nbtMatchMode, role, recursive, slotBinding, List.of());
        }

        public boolean mixedModes() {
            return !branchModes.isEmpty();
        }

        public NbtMatchMode modeAt(int branch) {
            return mixedModes() ? branchModes.get(branch) : nbtMatchMode;
        }

        public IngredientRef withoutAlternative(MaterialRef removed) {
            if (!mixedModes()) return withAlternatives(alternatives.stream()
                    .filter(material -> !material.equals(removed)).toList());
            List<MaterialRef> kept = new ArrayList<>();
            List<NbtMatchMode> modes = new ArrayList<>();
            for (int i = 0; i < alternatives.size(); i++) {
                if (alternatives.get(i).equals(removed)) continue;
                kept.add(alternatives.get(i));
                modes.add(modeAt(i));
            }
            return new IngredientRef(kept, count, modes.get(0), role, recursive, slotBinding, modes, transition, null, revalidateBoundary(alternatives.equals(kept)));
        }

        public IngredientRef withPolicy(boolean allowRecursion, @Nullable MachineSlotBinding binding) {
            return new IngredientRef(alternatives, count, nbtMatchMode, role, allowRecursion, binding, branchModes, transition, rawTagIdentity, revalidateBoundary(recursive == allowRecursion && Objects.equals(slotBinding, binding)));
        }

        /** 只替换材料条件，保留该端口的消耗、变换与槽位规则。 */
        public IngredientRef withPredicate(IngredientRef predicate) {
            return new IngredientRef(predicate.alternatives(), count, predicate.nbtMatchMode(), role,
                    recursive, slotBinding, predicate.branchModes(), transition,
                    predicate.rawTagIdentity() != null ? predicate.rawTagIdentity()
                            : alternatives.equals(predicate.alternatives()) && nbtMatchMode == predicate.nbtMatchMode()
                            ? rawTagIdentity : null,
                    patternBoundary != null ? revalidateBoundary(alternatives.equals(predicate.alternatives())
                            && nbtMatchMode == predicate.nbtMatchMode() && branchModes.equals(predicate.branchModes())
                            && (predicate.rawTagIdentity() == null || predicate.rawTagIdentity() == rawTagIdentity))
                            : predicate.patternBoundary());
        }

        public IngredientRef(List<MaterialRef> alternatives, long count,
                             NbtMatchMode nbtMatchMode, DemandRole role, boolean recursive) {
            this(alternatives, count, nbtMatchMode, role, recursive, null);
        }

        public IngredientRef withSlotBinding(MachineSlotBinding binding) {
            return withPolicy(recursive, binding);
        }

        public IngredientRef bindSlot(MaterialRef variant) {            return new IngredientRef(List.of(variant), count, NbtMatchMode.STACK_IDENTITY, role, recursive, slotBinding, List.of(),
                    transition, alternatives.size() == 1 && alternatives.get(0).equals(variant) ? rawTagIdentity : null, revalidateBoundary(alternatives.size() == 1 && alternatives.get(0).equals(variant) && nbtMatchMode == NbtMatchMode.STACK_IDENTITY));
        }

        public IngredientRef withAlternatives(List<MaterialRef> variants) {            if (mixedModes()) throw new IllegalStateException("混合配料不能替换条件列表");
            return new IngredientRef(variants, count, nbtMatchMode, role, recursive, slotBinding, List.of(),
                    transition, alternatives.equals(variants) ? rawTagIdentity : null, revalidateBoundary(alternatives.equals(variants)));
        }
        public IngredientRef(List<MaterialRef> alternatives, long count) {
            this(alternatives, count, NbtMatchMode.EXACT, DemandRole.CONSUMED, true);
        }

        public IngredientRef(List<MaterialRef> alternatives, long count,
                             NbtMatchMode nbtMatchMode) {
            this(alternatives, count, nbtMatchMode, DemandRole.CONSUMED, true);
        }

        public IngredientRef(List<MaterialRef> alternatives, long count,
                             NbtMatchMode nbtMatchMode, DemandRole role) {
            this(alternatives, count, nbtMatchMode, role, true);
        }

        public IngredientRef {
            alternatives = List.copyOf(alternatives);
            nbtMatchMode = nbtMatchMode == null ? NbtMatchMode.EXACT : nbtMatchMode;
            branchModes = List.copyOf(branchModes);
            if (!branchModes.isEmpty()) {
                if (branchModes.size() != alternatives.size()) throw new IllegalArgumentException("配料分支模式数量不一致");
                nbtMatchMode = branchModes.get(0);
                if (branchModes.stream().distinct().limit(2).count() == 1L) branchModes = List.of();
            }
            role = role == null ? DemandRole.CONSUMED : role;
            if (alternatives.isEmpty() || count <= 0) throw new IllegalArgumentException("empty ingredient");
            ResourceKind kind = alternatives.get(0).kind();
            for (int i = 1; i < alternatives.size(); i++) {
                if (alternatives.get(i).kind() != kind) {
                    throw new IllegalArgumentException("ingredient alternatives must share a resource kind");
                }
            }
        }

        public IngredientRef withCount(long newCount) {
            if (newCount == count) return this;
            return new IngredientRef(alternatives, newCount, nbtMatchMode, role, recursive, slotBinding, branchModes, transition, rawTagIdentity, patternBoundary);
        }
    }

    /** 产物继承指定输入的完整 NBT；没有输入标签时使用配方原始标签。 */
    public record OutputNbtCopy(int port, String defaultNbt) {}

    /** output 是当前检索目标；guaranteedOutputs 是同次执行的全部安全产量，按材料合并。 */
    public record RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                             List<IngredientRef> inputs, String modTypeId,
                             ResourceLocation recipeTypeId,
                             List<MagicResourceCost> magicCosts,
                             boolean hasFluidOutputs,
                             boolean dynamicIdentityTargetable,
                             Map<MaterialRef, Long> guaranteedOutputs, boolean boundExecutionOutput,
                             @Nullable OutputNbtCopy outputNbtCopy) {
        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs, String modTypeId, ResourceLocation recipeTypeId,
                          List<MagicResourceCost> magicCosts, boolean hasFluidOutputs,
                          boolean dynamicIdentityTargetable, Map<MaterialRef, Long> guaranteedOutputs) {
            this(recipeId, output, outputCount, inputs, modTypeId, recipeTypeId, magicCosts,
                    hasFluidOutputs, dynamicIdentityTargetable, guaranteedOutputs, false, null);
        }

        public RecipeNode withSlotBindings(Map<Integer, MachineSlotBinding> bindings) {
            if (bindings.isEmpty()) return this;
            List<IngredientRef> bound = new ArrayList<>(inputs);
            bindings.forEach((port, scope) -> bound.set(port, inputs.get(port).withSlotBinding(scope)));
            return withOutputAndInputs(output, bound);
        }

        public RecipeNode withPrimaryNbtCopy(int port, String defaultNbt) {
            if (!output.runtimeNbt() || !output.isItem() || port < 0 || port >= inputs.size()) {
                throw new IllegalArgumentException("配方 NBT 继承槽位无效");
            }
            return new RecipeNode(recipeId, output, outputCount, inputs, modTypeId, recipeTypeId,
                    magicCosts, hasFluidOutputs, dynamicIdentityTargetable, guaranteedOutputs, false,
                    new OutputNbtCopy(port, defaultNbt));
        }

        public RecipeNode withAdditionalGuaranteedOutputs(Map<MaterialRef, Long> additional) {
            if (additional.isEmpty()) return this;
            Map<MaterialRef, Long> outputs = new LinkedHashMap<>(guaranteedOutputs);
            additional.forEach((material, count) -> outputs.merge(material, count, Math::addExact));
            return new RecipeNode(recipeId, output, outputs.get(output), inputs, modTypeId, recipeTypeId,
                    magicCosts, hasFluidOutputs || additional.keySet().stream().anyMatch(material -> !material.isItem()),
                    dynamicIdentityTargetable, outputs, boundExecutionOutput, outputNbtCopy);
        }

        public boolean hasInputTransitions() {
            return inputs.stream().anyMatch(input -> input.transition() != null);
        }

        public boolean hasSlotBindings() {
            return inputs.stream().anyMatch(input -> input.slotBinding() != null);
        }

        public RecipeNode withBoundExecutionOutput() {
            if (output.runtimeNbt() || output.constrainedNbt()) {
                throw new IllegalStateException("只有已知精确产物可绑定执行输出");
            }
            return new RecipeNode(recipeId, output, outputCount, inputs, modTypeId, recipeTypeId,
                    magicCosts, hasFluidOutputs, dynamicIdentityTargetable, guaranteedOutputs, true, outputNbtCopy);
        }

        @Nullable
        public MaterialRef executionOutput() {
            return boundExecutionOutput ? output : null;
        }

        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs, String modTypeId,
                          ResourceLocation recipeTypeId, List<MagicResourceCost> magicCosts,
                          boolean hasFluidOutputs, boolean dynamicIdentityTargetable) {
            this(recipeId, output, outputCount, inputs, modTypeId, recipeTypeId, magicCosts,
                    hasFluidOutputs, dynamicIdentityTargetable, Map.of(output, outputCount));
        }

        /** 绑定输入或动态目标时，保留同次执行的其他保证产物。 */
        public RecipeNode withOutputAndInputs(MaterialRef selected, List<IngredientRef> newInputs) {
            Map<MaterialRef, Long> outputs = new LinkedHashMap<>(guaranteedOutputs);
            outputs.remove(output);
            outputs.merge(selected, outputCount, Math::addExact);
            return new RecipeNode(recipeId, selected, outputs.get(selected), newInputs,
                    modTypeId, recipeTypeId, magicCosts, hasFluidOutputs,
                    dynamicIdentityTargetable, outputs, boundExecutionOutput, outputNbtCopy);
        }

        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs) {
            this(recipeId, output, outputCount, inputs, "generic",
                    new ResourceLocation("minecraft", "crafting"), List.of(),
                    false, false);
        }

        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs, String modTypeId,
                          ResourceLocation recipeTypeId) {
            this(recipeId, output, outputCount, inputs, modTypeId, recipeTypeId,
                    List.of(), false, false);
        }

        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs, String modTypeId,
                          ResourceLocation recipeTypeId,
                          List<MagicResourceCost> magicCosts) {
            this(recipeId, output, outputCount, inputs, modTypeId,
                    recipeTypeId, magicCosts, false, false);
        }

        public RecipeNode(ResourceLocation recipeId, MaterialRef output, long outputCount,
                          List<IngredientRef> inputs, String modTypeId,
                          ResourceLocation recipeTypeId,
                          List<MagicResourceCost> magicCosts,
                          boolean hasFluidOutputs) {
            this(recipeId, output, outputCount, inputs, modTypeId,
                    recipeTypeId, magicCosts, hasFluidOutputs, false);
        }

        public RecipeNode {
            inputs = List.copyOf(inputs);
            guaranteedOutputs = Collections.unmodifiableMap(new LinkedHashMap<>(guaranteedOutputs));
            magicCosts = MagicResourceCost.merge(magicCosts);
            modTypeId = modTypeId == null || modTypeId.isBlank() ? "generic" : modTypeId;
            recipeTypeId = recipeTypeId == null
                    ? new ResourceLocation("minecraft", "crafting") : recipeTypeId;
            if (recipeId == null || output == null || outputCount <= 0) {
                throw new IllegalArgumentException("invalid recipe node");
            }
            if (!Objects.equals(guaranteedOutputs.get(output), outputCount)
                    || guaranteedOutputs.values().stream().anyMatch(count -> count == null || count <= 0L)) {
                throw new IllegalArgumentException("invalid guaranteed outputs");
            }
        }
    }
}
