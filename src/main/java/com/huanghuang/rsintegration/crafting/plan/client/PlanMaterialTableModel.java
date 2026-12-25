package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import net.minecraft.locale.Language;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 计划材料表的纯数据投影与增量库存更新模型。
 * <p>
 * 负责树结构索引、名称缓存、缺失子树传播及有序卡片维护；本身不反向改写外部 {@link PlanTreeNode} 字段，
 * 由调用方先更新计划材料视图与对应树节点可用量，保持全量与增量路径的读写边界一致。
 */
final class PlanMaterialTableModel {
    enum Kind { MISSING, CRAFT, STOCK, RETURN }

    /** 选择的是具体用料端口或消耗它的父配方，不是按同名材料随意取一个节点。 */
    record Alternative(PlanTreeNode node, @Nullable PlanTreeNode parent, boolean material) {}

    record Cell(Kind kind, IngredientKey key, ItemStack stack, @Nullable PlanTreeNode node,
                long needed, long available, long missing, long production, String machineLabel,
                boolean blocked, boolean missingChild, boolean hasAlt, boolean hasUpstreamAlt,
                int parallelWorkers, DemandRole role, boolean pendingRoot, boolean isRoot,
                String name, int ordinal) {
        Cell(Kind kind, IngredientKey key, ItemStack stack, @Nullable PlanTreeNode node,
             long needed, long available, long missing, long production, String machineLabel,
             boolean blocked, boolean missingChild, boolean hasAlt, boolean hasUpstreamAlt,
             int parallelWorkers, DemandRole role, boolean pendingRoot, boolean isRoot,
             String name) {
            this(kind, key, stack, node, needed, available, missing, production, machineLabel,
                    blocked, missingChild, hasAlt, hasUpstreamAlt, parallelWorkers, role,
                    pendingRoot, isRoot, name, Integer.MAX_VALUE);
        }
    }

    private static final Comparator<Cell> BY_NAME = Comparator.comparing(Cell::name);
    private static final Comparator<Cell> MATERIAL_STRICT_ORDER = BY_NAME.thenComparingInt(Cell::ordinal);
    private static final Comparator<Cell> CRAFT_ORDER = Comparator
            .comparing((Cell c) -> !c.isRoot())
            .thenComparing(c -> !c.blocked())
            .thenComparing(c -> !c.missingChild())
            .thenComparing(BY_NAME);
    private static final Comparator<Cell> CRAFT_STRICT_ORDER = CRAFT_ORDER.thenComparingInt(Cell::ordinal);
    /** 增量局部二分移位阈值：单次变更较少时做 O(log N) 有序插入/摘除，避免 O(N log N) 全表重排。 */
    private static final int INCREMENTAL_SHIFT_THRESHOLD = 64;

    private record MaterialReplacement(Cell oldCell, Cell nextCell) {}
    private record CraftReplacement(Cell oldCell, Cell nextCell) {}

    private final Function<PlanTreeNode, String> workstationLabelResolver;
    private final Supplier<Object> localeTokenSupplier;
    private final Map<IngredientKey, String> nameCache = new HashMap<>();
    private final Map<IngredientKey, Integer> materialOrdinals = new HashMap<>();
    private final Map<IngredientKey, Cell> missingCells = new HashMap<>();
    private final Map<IngredientKey, Cell> stockCells = new HashMap<>();
    private final Map<PlanTreeNode, Cell> craftCells = new IdentityHashMap<>();

    @Nullable private PlanResponse cachedPlan;
    @Nullable private PlanTreeNode cachedRoot;
    @Nullable private TreeIndex cachedIndex;
    @Nullable private Object cachedLocaleToken;
    private Set<IngredientKey> cachedMaterialKeys = Set.of();
    private boolean materialCacheComplete;
    private boolean workstationDirty;
    private boolean incomplete;

    private List<Cell> missingAll = List.of();
    private List<Cell> craftAll = List.of();
    private List<Cell> stockAll = List.of();
    private List<Cell> returns = List.of();

    PlanMaterialTableModel(Function<PlanTreeNode, String> workstationLabelResolver) {
        this(workstationLabelResolver, Language::getInstance);
    }

    PlanMaterialTableModel(Function<PlanTreeNode, String> workstationLabelResolver,
                           Supplier<Object> localeTokenSupplier) {
        this.workstationLabelResolver = Objects.requireNonNull(workstationLabelResolver);
        this.localeTokenSupplier = Objects.requireNonNull(localeTokenSupplier);
    }

    List<Cell> missing() { return missingAll; }
    List<Cell> craft() { return craftAll; }
    List<Cell> stock() { return stockAll; }
    List<Cell> returns() { return returns; }
    boolean ownsTree(@Nullable PlanTreeNode root) { return cachedRoot == root; }
    /** 复用已维护的增量缺料链集合，避免外层界面和小地图重复全树扫描。 */
    Set<PlanTreeNode> missingChain() {
        return cachedIndex == null ? Set.of() : cachedIndex.shortages.bad;
    }
    List<Alternative> alternatives(IngredientKey key) {
        return cachedIndex == null ? List.of() : cachedIndex.alternatives.getOrDefault(key, List.of());
    }
    boolean incomplete() { return incomplete; }

    void invalidateWorkstations() {
        workstationDirty = true;
    }

    /** 语言或资源包重载后主动失效名称与工作站标签缓存，避免界面停留在旧语言。 */
    boolean refreshIfLocaleChanged() {
        if (cachedPlan == null) return false;
        if (!workstationDirty && Objects.equals(localeTokenSupplier.get(), cachedLocaleToken)) return false;
        update(cachedPlan, cachedRoot);
        return true;
    }

    /** 完整重建树索引、名称缓存和各分组的有序列表。 */
    void update(PlanResponse plan, @Nullable PlanTreeNode root) {
        cachedPlan = plan;
        cachedRoot = root;
        cachedLocaleToken = localeTokenSupplier.get();
        workstationDirty = false;
        nameCache.clear();
        materialOrdinals.clear();
        TreeIndex index = new TreeIndex(root);
        cachedIndex = index;
        incomplete = plan.outcome().incomplete();

        List<Cell> missing = new ArrayList<>();
        List<Cell> craft = new ArrayList<>(index.craftSteps.size());
        List<Cell> stock = new ArrayList<>();
        var gaps = PlanMaterialBill.draftGaps(plan);

        int[] nextMatOrd = {0};
        plan.materials().forEach((key, val) -> {
            int ord = nextMatOrd[0]++;
            materialOrdinals.put(key, ord);
            long miss = incomplete ? gaps.getOrDefault(key, 0L) : val.missingCount();
            boolean isMiss = miss > 0;
            long stockUse = stockToConsume(val);
            if (!isMiss && stockUse == 0L) return;
            ItemStack stack = key.stack(1);
            Cell cell = new Cell(isMiss ? Kind.MISSING : Kind.STOCK, key, stack, index.firstNode.get(key),
                    isMiss ? val.needed() : stockUse, val.available(), miss, 0L, "", false, false, false,
                    isMiss && index.upstreamAlt.contains(key), 0,
                    index.roles.getOrDefault(key, DemandRole.CONSUMED), false, false, nameOf(key, stack), ord);
            (isMiss ? missing : stock).add(cell);
        });
        gaps.forEach((key, qty) -> {
            if (!plan.materials().containsKey(key) && qty > 0) {
                int ord = nextMatOrd[0]++;
                materialOrdinals.putIfAbsent(key, ord);
                ItemStack stack = key.stack(1);
                missing.add(new Cell(Kind.MISSING, key, stack, index.firstNode.get(key), 0L, -1L, qty, 0L, "",
                        false, false, false, index.upstreamAlt.contains(key), 0, DemandRole.CONSUMED, false, false,
                        nameOf(key, stack), ord));
            }
        });
        PlanMaterialBill.pendingRoots(plan).forEach((key, qty) -> {
            if (qty > 0) {
                int ord = nextMatOrd[0]++;
                materialOrdinals.putIfAbsent(key, ord);
                ItemStack stack = key.stack(1);
                stock.add(new Cell(Kind.STOCK, key, stack, index.firstNode.get(key), qty, -1L, 0L, 0L, "",
                        false, false, false, false, 0, DemandRole.CONSUMED, true, false, nameOf(key, stack), ord));
            }
        });
        int nextCraftOrd = 0;
        for (PlanTreeNode sn : index.craftSteps.values()) {
            int ord = nextCraftOrd++;
            var avail = plan.materials().get(sn.key);
            craft.add(new Cell(Kind.CRAFT, sn.key, sn.displayStack, sn, sn.amount,
                    avail != null ? avail.available() : sn.available, 0L,
                    sn.productionAmount > 0 ? sn.productionAmount : sn.amount, workstationLabelResolver.apply(sn),
                    sn.prerequisiteBlocked, index.shortages.missingChild.contains(sn), sn.hasRecipeChoices(), false,
                    sn.parallelPlan == null ? 0 : sn.parallelPlan.workerCount(), sn.demandRole, false, sn.depth == 0,
                    nameOf(sn.key, sn.displayStack), ord));
        }
        missing.sort(MATERIAL_STRICT_ORDER);
        craft.sort(CRAFT_STRICT_ORDER);
        stock.sort(MATERIAL_STRICT_ORDER);
        missingAll = missing;
        craftAll = craft;
        stockAll = stock;
        // 只列服务端提供的净余量，返还容器不一定有独立的制作步骤。
        List<Cell> surplus = new ArrayList<>();
        if (plan.leftovers() != null) plan.leftovers().forEach((key, quantity) -> {
            if (quantity <= 0L) return;
            ItemStack stack = key.stack(1);
            PlanTreeNode source = index.nodesByKey.getOrDefault(key, List.of()).stream()
                    .filter(n -> n.step != null && !n.referenceOnly).findFirst().orElse(null);
            surplus.add(new Cell(Kind.RETURN, key, stack, source, 0L, -1L, 0L, quantity, "",
                    false, false, false, false, 0, DemandRole.CONSUMED, false, false, nameOf(key, stack)));
        });
        surplus.sort(BY_NAME);
        returns = List.copyOf(surplus);

        missingCells.clear();
        stockCells.clear();
        craftCells.clear();
        if (incomplete) {
            materialCacheComplete = false;
            cachedMaterialKeys = Set.of();
        } else {
            for (Cell cell : missing) missingCells.put(cell.key(), cell);
            for (Cell cell : stock) stockCells.put(cell.key(), cell);
            for (Cell cell : craft) {
                if (cell.node() != null) craftCells.put(cell.node(), cell);
            }
            cachedMaterialKeys = Set.copyOf(plan.materials().keySet());
            materialCacheComplete = true;
        }
    }

    /**
     * 仅库存数量变化时增量更新材料表。调用方须先将新数量写入计划材料视图及对应树节点；
     * 若结构、语言、工作站解析器或键集不再兼容则回退到完整重建。返回是否发生可见变更。
     */
    boolean updateInventory(PlanResponse plan, @Nullable PlanTreeNode root,
                            @Nullable Collection<IngredientKey> changedKeys) {
        Object localeToken = localeTokenSupplier.get();
        if (cachedPlan == null || root != cachedRoot || cachedIndex == null
                || !materialCacheComplete || incomplete || plan.outcome().incomplete()
                || workstationDirty || !Objects.equals(localeToken, cachedLocaleToken)) {
            update(plan, root);
            return true;
        }
        if (plan != cachedPlan) {
            if (!samePlanStructure(cachedPlan, plan)
                    || plan.materials().size() != cachedMaterialKeys.size()
                    || !plan.materials().keySet().equals(cachedMaterialKeys)) {
                update(plan, root);
                return true;
            }
            cachedPlan = plan;
        } else if (plan.materials().size() != cachedMaterialKeys.size()) {
            update(plan, root);
            return true;
        }
        if (changedKeys == null || changedKeys.isEmpty()) return false;

        Set<IngredientKey> changes = new LinkedHashSet<>(changedKeys);
        for (IngredientKey key : changes) {
            if (key == null || !cachedMaterialKeys.contains(key) || !plan.materials().containsKey(key)) {
                update(plan, root);
                return true;
            }
        }

        TreeIndex index = Objects.requireNonNull(cachedIndex);
        Set<PlanTreeNode> changedNodes = Collections.newSetFromMap(new IdentityHashMap<>());
        List<MaterialReplacement> samePartitionMaterials = new ArrayList<>();
        List<Cell> missingRemoves = new ArrayList<>();
        List<Cell> missingAdds = new ArrayList<>();
        List<Cell> stockRemoves = new ArrayList<>();
        List<Cell> stockAdds = new ArrayList<>();
        for (IngredientKey key : changes) {
            List<PlanTreeNode> nodes = index.nodesByKey.get(key);
            if (nodes != null) changedNodes.addAll(nodes);
            Cell oldMissing = missingCells.remove(key);
            Cell oldStock = stockCells.remove(key);
            Cell old = oldMissing != null ? oldMissing : oldStock;
            Cell next = materialCell(plan, index, key, old);
            if (next != null) {
                if (next.kind() == Kind.MISSING) missingCells.put(key, next);
                else stockCells.put(key, next);
            }
            if (old != null && next != null && old.kind() == next.kind() && old.name().equals(next.name())) {
                samePartitionMaterials.add(new MaterialReplacement(old, next));
            } else {
                if (old != null) {
                    if (old.kind() == Kind.MISSING) missingRemoves.add(old);
                    else stockRemoves.add(old);
                }
                if (next != null) {
                    if (next.kind() == Kind.MISSING) missingAdds.add(next);
                    else stockAdds.add(next);
                }
            }
        }

        Set<PlanTreeNode> dirtyCraft = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PlanTreeNode node : changedNodes) {
            if (craftCells.containsKey(node)) dirtyCraft.add(node);
        }
        index.shortages.propagate(changedNodes, dirtyCraft);

        List<CraftReplacement> sameOrderCrafts = new ArrayList<>();
        List<CraftReplacement> movedCrafts = new ArrayList<>();
        for (PlanTreeNode node : dirtyCraft) {
            Cell old = craftCells.get(node);
            if (old == null) continue;
            Cell next = craftCell(plan, node, index, old);
            craftCells.put(node, next);
            if (craftOrderChanged(old, next)) movedCrafts.add(new CraftReplacement(old, next));
            else sameOrderCrafts.add(new CraftReplacement(old, next));
        }

        for (MaterialReplacement rep : samePartitionMaterials) {
            List<Cell> target = rep.nextCell().kind() == Kind.MISSING ? missingAll : stockAll;
            int pos = Collections.binarySearch(target, rep.oldCell(), MATERIAL_STRICT_ORDER);
            if (pos >= 0) target.set(pos, rep.nextCell());
            else {
                if (rep.nextCell().kind() == Kind.MISSING) missingAdds.add(rep.nextCell());
                else stockAdds.add(rep.nextCell());
            }
        }
        applyPartitionDelta(plan, true, missingRemoves, missingAdds);
        applyPartitionDelta(plan, false, stockRemoves, stockAdds);

        for (CraftReplacement rep : sameOrderCrafts) {
            int pos = Collections.binarySearch(craftAll, rep.oldCell(), CRAFT_STRICT_ORDER);
            if (pos >= 0) craftAll.set(pos, rep.nextCell());
            else movedCrafts.add(rep);
        }
        applyCraftDelta(index, movedCrafts);
        return true;
    }

    private void applyPartitionDelta(PlanResponse plan, boolean missing, List<Cell> removes, List<Cell> adds) {
        if (removes.isEmpty() && adds.isEmpty()) return;
        if (removes.size() + adds.size() > INCREMENTAL_SHIFT_THRESHOLD) {
            rebuildMaterialPartition(plan, missing);
            return;
        }
        List<Cell> list = missing ? missingAll : stockAll;
        for (int i = 0, n = removes.size(); i < n; i++) {
            int pos = Collections.binarySearch(list, removes.get(i), MATERIAL_STRICT_ORDER);
            if (pos >= 0) list.remove(pos);
        }
        for (int i = 0, n = adds.size(); i < n; i++) {
            Cell cell = adds.get(i);
            int pos = Collections.binarySearch(list, cell, MATERIAL_STRICT_ORDER);
            if (pos >= 0) list.set(pos, cell);
            else list.add(-(pos + 1), cell);
        }
    }

    private void applyCraftDelta(TreeIndex index, List<CraftReplacement> moved) {
        if (moved.isEmpty()) return;
        if (moved.size() > INCREMENTAL_SHIFT_THRESHOLD) {
            rebuildCraftList(index);
            return;
        }
        for (int i = 0, n = moved.size(); i < n; i++) {
            int pos = Collections.binarySearch(craftAll, moved.get(i).oldCell(), CRAFT_STRICT_ORDER);
            if (pos >= 0) craftAll.remove(pos);
        }
        for (int i = 0, n = moved.size(); i < n; i++) {
            Cell cell = moved.get(i).nextCell();
            int pos = Collections.binarySearch(craftAll, cell, CRAFT_STRICT_ORDER);
            if (pos >= 0) craftAll.set(pos, cell);
            else craftAll.add(-(pos + 1), cell);
        }
    }

    /** 仅用于测试核对缓存实例是否被复用，不对外暴露内部结构。 */
    @Nullable
    Object cachedIndexIdentity() {
        return cachedIndex;
    }

    static long stockToConsume(PlanResponse.Availability value) {
        return Math.max(0L, Math.min(value.needed(), value.available()));
    }

    private static boolean samePlanStructure(PlanResponse cached, PlanResponse next) {
        return cached.graph() == next.graph()
                && cached.steps() == next.steps()
                && cached.outcome() == next.outcome()
                && Objects.equals(cached.leftovers(), next.leftovers())
                && Objects.equals(cached.recipeId(), next.recipeId());
    }

    @Nullable
    private Cell materialCell(PlanResponse plan, TreeIndex index, IngredientKey key,
                              @Nullable Cell old) {
        PlanResponse.Availability value = Objects.requireNonNull(plan.materials().get(key));
        long miss = value.missingCount();
        boolean isMiss = miss > 0;
        long stockUse = stockToConsume(value);
        if (!isMiss && stockUse == 0L) return null;
        ItemStack stack = old != null ? old.stack() : key.stack(1);
        String name = old != null ? old.name() : nameOf(key, stack);
        int ord = old != null ? old.ordinal() : materialOrdinals.getOrDefault(key, Integer.MAX_VALUE);
        return new Cell(isMiss ? Kind.MISSING : Kind.STOCK, key, stack, index.firstNode.get(key),
                isMiss ? value.needed() : stockUse, value.available(), miss, 0L, "", false, false, false,
                isMiss && index.upstreamAlt.contains(key), 0,
                index.roles.getOrDefault(key, DemandRole.CONSUMED), false, false, name, ord);
    }

    private static boolean craftOrderChanged(Cell old, Cell next) {
        return old.isRoot() != next.isRoot() || old.blocked() != next.blocked()
                || old.missingChild() != next.missingChild() || !old.name().equals(next.name());
    }

    /** 合成树和清单共用同样的缺料判定，折叠不改变工序依赖。 */
    static Set<PlanTreeNode> collectMissingChain(PlanTreeNode root) {
        return new Shortages(root, false).bad;
    }

    private static Cell craftCell(PlanResponse plan, PlanTreeNode node, TreeIndex index, Cell old) {
        PlanResponse.Availability value = plan.materials().get(node.key);
        return new Cell(Kind.CRAFT, node.key, node.displayStack, node, node.amount,
                value != null ? value.available() : node.available, 0L,
                node.productionAmount > 0 ? node.productionAmount : node.amount, old.machineLabel(),
                node.prerequisiteBlocked, index.shortages.missingChild.contains(node), old.hasAlt(),
                old.hasUpstreamAlt(), old.parallelWorkers(), old.role(), old.pendingRoot(),
                old.isRoot(), old.name(), old.ordinal());
    }

    private void rebuildMaterialPartition(PlanResponse plan, boolean missing) {
        Map<IngredientKey, Cell> source = missing ? missingCells : stockCells;
        List<Cell> list = new ArrayList<>(source.size());
        if (!source.isEmpty()) {
            for (IngredientKey key : plan.materials().keySet()) {
                Cell cell = source.get(key);
                if (cell != null) list.add(cell);
            }
            list.sort(MATERIAL_STRICT_ORDER);
        }
        if (missing) missingAll = list;
        else stockAll = list;
    }

    private void rebuildCraftList(TreeIndex index) {
        List<Cell> craft = new ArrayList<>(index.craftSteps.size());
        for (PlanTreeNode node : index.craftSteps.values()) {
            Cell cell = craftCells.get(node);
            if (cell != null) craft.add(cell);
        }
        craft.sort(CRAFT_STRICT_ORDER);
        craftAll = craft;
    }

    private String nameOf(IngredientKey key, ItemStack stack) {
        String name = nameCache.get(key);
        if (name == null) {
            name = stack.getHoverName().getString();
            nameCache.put(key, name);
        }
        return name;
    }

    /** 展开节点只绘制一次成本，但它的每一个真实消费者都要感知缺料。 */
    private static final class Shortages {
        final Set<PlanTreeNode> bad = Collections.newSetFromMap(new IdentityHashMap<>());
        final Set<PlanTreeNode> missingChild = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<PlanTreeNode, PlanTreeNode> parents = new IdentityHashMap<>();
        private final Map<PlanTreeNode, List<PlanTreeNode>> producers = new IdentityHashMap<>();
        private final Map<PlanTreeNode, List<PlanTreeNode>> references = new IdentityHashMap<>();

        Shortages(@Nullable PlanTreeNode root, boolean incremental) {
            if (root == null) return;
            List<PlanTreeNode> refs = new ArrayList<>();
            scan(root, refs, incremental);
            if (refs.isEmpty() || (!incremental && bad.isEmpty())) return;
            Map<Integer, PlanTreeNode> graph = new HashMap<>();
            Map<PlanStep, PlanTreeNode> trace = new IdentityHashMap<>();
            indexProducers(root, graph, trace);
            for (PlanTreeNode ref : refs) {
                if (ref.producerNodeIds.isEmpty()) link(trace.get(ref.step), ref);
                else for (int id : ref.producerNodeIds) link(graph.get(id), ref);
            }
            propagate(refs, null);
        }

        private boolean scan(PlanTreeNode node, List<PlanTreeNode> refs, boolean incremental) {
            if (node.referenceOnly && node.step != null && !node.cycle) refs.add(node);
            boolean waiting = false;
            for (PlanTreeNode child : node.children) {
                int before = refs.size();
                waiting |= scan(child, refs, incremental);
                // 一次性查询只需保留引用通向根的路径，普通树不必构建父索引。
                if (incremental || before != refs.size()) parents.put(child, node);
            }
            if (waiting && incremental) missingChild.add(node);
            boolean unavailable = waiting || node.missingCount > 0 || node.prerequisiteBlocked;
            if (unavailable) bad.add(node);
            return unavailable;
        }

        private static void indexProducers(PlanTreeNode node, Map<Integer, PlanTreeNode> graph,
                                           Map<PlanStep, PlanTreeNode> trace) {
            if (node.step != null && !node.referenceOnly && !node.cycle) {
                if (node.producerNodeIds.isEmpty()) trace.putIfAbsent(node.step, node);
                else for (int id : node.producerNodeIds) graph.putIfAbsent(id, node);
            }
            for (PlanTreeNode child : node.children) indexProducers(child, graph, trace);
        }

        private void link(@Nullable PlanTreeNode producer, PlanTreeNode reference) {
            if (producer == null) return;
            producers.computeIfAbsent(reference, ignored -> new ArrayList<>()).add(producer);
            references.computeIfAbsent(producer, ignored -> new ArrayList<>()).add(reference);
        }

        private boolean anyMissing(List<PlanTreeNode> inputs) {
            for (PlanTreeNode input : inputs) if (bad.contains(input)) return true;
            return false;
        }

        /** 只在状态翻转时通知父节点和同批引用，增量更新也能解除已补足的缺料链。 */
        void propagate(Collection<PlanTreeNode> changed, @Nullable Set<PlanTreeNode> dirtyCraft) {
            if (changed.isEmpty()) return;
            var queue = new ArrayDeque<>(changed);
            // 合并同批通知，避免一个父节点的多个输入同时更新时反复扫描所有兄弟。
            Set<PlanTreeNode> queued = Collections.newSetFromMap(new IdentityHashMap<>());
            queued.addAll(changed);
            while (!queue.isEmpty()) {
                PlanTreeNode node = queue.removeFirst();
                queued.remove(node);
                boolean waiting = anyMissing(node.children) || anyMissing(producers.getOrDefault(node, List.of()));
                boolean changedChild = waiting ? missingChild.add(node) : missingChild.remove(node);
                if (changedChild && dirtyCraft != null) dirtyCraft.add(node);
                boolean unavailable = waiting || node.missingCount > 0 || node.prerequisiteBlocked;
                boolean changedState = unavailable ? bad.add(node) : bad.remove(node);
                if (!changedState) continue;
                PlanTreeNode parent = parents.get(node);
                if (parent != null && queued.add(parent)) queue.addLast(parent);
                for (PlanTreeNode ref : references.getOrDefault(node, List.of())) {
                    if (queued.add(ref)) queue.addLast(ref);
                }
            }
        }
    }

    /** 与库存数量无关的树索引，只在完整重建时构建。 */
    private static final class TreeIndex {
        private record ChoiceKey(IngredientKey input, @Nullable String lock, @Nullable IngredientKey recipeOutput) {}
        private final Set<ChoiceKey> indexedChoices = new HashSet<>();
        final Map<IngredientKey, PlanTreeNode> firstNode = new HashMap<>();
        final Map<IngredientKey, DemandRole> roles = new HashMap<>();
        final Set<IngredientKey> upstreamAlt = new HashSet<>();
        final Map<Object, PlanTreeNode> craftSteps = new LinkedHashMap<>();
        final Map<IngredientKey, List<PlanTreeNode>> nodesByKey = new HashMap<>();
        final Map<IngredientKey, List<Alternative>> alternatives = new HashMap<>();
        final Shortages shortages;

        TreeIndex(@Nullable PlanTreeNode root) {
            shortages = new Shortages(root, true);
            if (root != null) index(root, null);
            indexedChoices.clear();
        }

        // 同一材料锁或配方偏好的变更会影响所有引用。
        private void addChoice(IngredientKey input, Alternative option) {
            ChoiceKey key = option.material() ? new ChoiceKey(input, option.node().materialLockKey, null)
                    : new ChoiceKey(input, null, option.node().key);
            if (indexedChoices.add(key)) alternatives.computeIfAbsent(input, ignored -> new ArrayList<>()).add(option);
        }

        private void index(PlanTreeNode node, @Nullable PlanTreeNode parent) {
            firstNode.putIfAbsent(node.key, node);
            nodesByKey.computeIfAbsent(node.key, ignored -> new ArrayList<>()).add(node);
            if (node.demandRole != DemandRole.CONSUMED) roles.putIfAbsent(node.key, node.demandRole);
            if (node.materialLockKey != null && node.materialOptions.size() > 1) {
                addChoice(node.key, new Alternative(node, parent, true));
            }
            if (parent != null && node.step == null && !node.recipeOptions.isEmpty() && !node.containsCycle()) {
                // 纯库存叶节点也可能有可替换项，无需构造虚拟步骤。
                addChoice(node.key, new Alternative(node, null, false));
            }
            if (parent != null && node.step == null && parent.hasRecipeChoices()) {
                upstreamAlt.add(node.key);
                addChoice(node.key, new Alternative(parent, null, false));
            }
            if (node.step != null && !node.referenceOnly) {
                craftSteps.putIfAbsent(node.graphNodeId != null ? node.graphNodeId : node, node);
            }
            for (PlanTreeNode child : node.children) index(child, node);
        }
    }
}
