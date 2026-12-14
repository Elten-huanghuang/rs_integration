package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import net.minecraft.locale.Language;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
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
    enum Kind { MISSING, CRAFT, STOCK }

    record Cell(Kind kind, IngredientKey key, ItemStack stack, @Nullable PlanTreeNode node,
                long needed, long available, long missing, long production, String machineLabel,
                boolean blocked, boolean missingChild, boolean hasAlt, boolean hasUpstreamAlt,
                int parallelWorkers, DemandRole role, boolean pendingRoot, boolean isRoot,
                String name) {}

    private static final Comparator<Cell> BY_NAME = Comparator.comparing(Cell::name);
    private static final Comparator<Cell> CRAFT_ORDER = Comparator
            .comparing((Cell c) -> !c.isRoot())
            .thenComparing(c -> !c.blocked())
            .thenComparing(c -> !c.missingChild())
            .thenComparing(BY_NAME);

    private record MaterialReplacement(IngredientKey key, Cell next) {}
    private record CraftReplacement(PlanTreeNode node, Cell next) {}

    private final Function<PlanTreeNode, String> workstationLabelResolver;
    private final Supplier<Object> localeTokenSupplier;
    private final Map<IngredientKey, String> nameCache = new HashMap<>();
    private final Map<IngredientKey, Cell> missingCells = new HashMap<>();
    private final Map<IngredientKey, Cell> stockCells = new HashMap<>();
    private final Map<PlanTreeNode, Cell> craftCells = new IdentityHashMap<>();
    private final Map<IngredientKey, Integer> missingIndex = new HashMap<>();
    private final Map<IngredientKey, Integer> stockIndex = new HashMap<>();
    private final Map<PlanTreeNode, Integer> craftIndex = new IdentityHashMap<>();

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

    /** 完整重建树索引、名称缓存与三区有序列表。 */
    void update(PlanResponse plan, @Nullable PlanTreeNode root) {
        cachedPlan = plan;
        cachedRoot = root;
        cachedLocaleToken = localeTokenSupplier.get();
        workstationDirty = false;
        nameCache.clear();
        TreeIndex index = new TreeIndex(root);
        cachedIndex = index;
        incomplete = plan.outcome().incomplete();
        index.refreshReadiness();

        List<Cell> missing = new ArrayList<>();
        List<Cell> craft = new ArrayList<>(index.craftSteps.size());
        List<Cell> stock = new ArrayList<>();
        var gaps = PlanMaterialBill.draftGaps(plan);

        plan.materials().forEach((key, val) -> {
            long miss = incomplete ? gaps.getOrDefault(key, 0L) : val.missingCount();
            boolean isMiss = miss > 0;
            long stockUse = stockToConsume(val);
            if (!isMiss && stockUse == 0L) return;
            ItemStack stack = key.stack(1);
            Cell cell = new Cell(isMiss ? Kind.MISSING : Kind.STOCK, key, stack, index.firstNode.get(key),
                    isMiss ? val.needed() : stockUse, val.available(), miss, 0L, "", false, false, false,
                    isMiss && index.upstreamAlt.contains(key), 0,
                    index.roles.getOrDefault(key, DemandRole.CONSUMED), false, false, nameOf(key, stack));
            (isMiss ? missing : stock).add(cell);
        });
        gaps.forEach((key, qty) -> {
            if (!plan.materials().containsKey(key) && qty > 0) {
                ItemStack stack = key.stack(1);
                missing.add(new Cell(Kind.MISSING, key, stack, index.firstNode.get(key), 0L, -1L, qty, 0L, "",
                        false, false, false, index.upstreamAlt.contains(key), 0, DemandRole.CONSUMED, false, false,
                        nameOf(key, stack)));
            }
        });
        PlanMaterialBill.pendingRoots(plan).forEach((key, qty) -> {
            if (qty > 0) {
                ItemStack stack = key.stack(1);
                stock.add(new Cell(Kind.STOCK, key, stack, index.firstNode.get(key), qty, -1L, 0L, 0L, "",
                        false, false, false, false, 0, DemandRole.CONSUMED, true, false, nameOf(key, stack)));
            }
        });
        for (PlanTreeNode sn : index.craftSteps.values()) {
            var avail = plan.materials().get(sn.key);
            craft.add(new Cell(Kind.CRAFT, sn.key, sn.displayStack, sn, sn.amount,
                    avail != null ? avail.available() : sn.available, 0L,
                    sn.productionAmount > 0 ? sn.productionAmount : sn.amount, workstationLabelResolver.apply(sn),
                    sn.prerequisiteBlocked, index.missingChild.contains(sn), sn.hasAlternatives(), false,
                    sn.parallelPlan == null ? 0 : sn.parallelPlan.workerCount(), sn.demandRole, false, sn.depth == 0,
                    nameOf(sn.key, sn.displayStack)));
        }
        missing.sort(BY_NAME);
        craft.sort(CRAFT_ORDER);
        stock.sort(BY_NAME);
        missingAll = missing;
        craftAll = craft;
        stockAll = stock;

        missingCells.clear();
        stockCells.clear();
        craftCells.clear();
        missingIndex.clear();
        stockIndex.clear();
        craftIndex.clear();
        if (incomplete) {
            materialCacheComplete = false;
            cachedMaterialKeys = Set.of();
        } else {
            for (Cell cell : missing) missingCells.put(cell.key(), cell);
            for (Cell cell : stock) stockCells.put(cell.key(), cell);
            for (Cell cell : craft) {
                if (cell.node() != null) craftCells.put(cell.node(), cell);
            }
            reindex(missingAll, missingIndex);
            reindex(stockAll, stockIndex);
            reindexCraft();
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
        List<MaterialReplacement> materialReplacements = new ArrayList<>();
        boolean missingOrderDirty = false;
        boolean stockOrderDirty = false;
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
            if (old == null || next == null || old.kind() != next.kind()) {
                if (old != null) {
                    if (old.kind() == Kind.MISSING) missingOrderDirty = true;
                    else stockOrderDirty = true;
                }
                if (next != null) {
                    if (next.kind() == Kind.MISSING) missingOrderDirty = true;
                    else stockOrderDirty = true;
                }
            } else {
                materialReplacements.add(new MaterialReplacement(key, next));
            }
        }

        Set<PlanTreeNode> dirtyCraft = Collections.newSetFromMap(new IdentityHashMap<>());
        for (PlanTreeNode node : changedNodes) {
            if (craftCells.containsKey(node)) dirtyCraft.add(node);
        }
        for (PlanTreeNode changed : changedNodes) {
            PlanTreeNode node = changed;
            while (node != null) {
                if (!refreshNodeState(index, node, dirtyCraft)) break;
                node = index.parentByNode.get(node);
            }
        }

        List<CraftReplacement> craftReplacements = new ArrayList<>();
        boolean craftOrderDirty = false;
        for (PlanTreeNode node : dirtyCraft) {
            Cell old = craftCells.get(node);
            if (old == null) continue;
            Cell next = craftCell(plan, node, index, old);
            craftCells.put(node, next);
            if (craftOrderChanged(old, next)) craftOrderDirty = true;
            else craftReplacements.add(new CraftReplacement(node, next));
        }

        for (MaterialReplacement replacement : materialReplacements) {
            boolean missing = replacement.next().kind() == Kind.MISSING;
            if (missing ? missingOrderDirty : stockOrderDirty) continue;
            Integer position = (missing ? missingIndex : stockIndex).get(replacement.key());
            if (position == null) {
                if (missing) missingOrderDirty = true;
                else stockOrderDirty = true;
                continue;
            }
            (missing ? missingAll : stockAll).set(position, replacement.next());
        }
        if (missingOrderDirty) rebuildMaterialPartition(plan, true);
        if (stockOrderDirty) rebuildMaterialPartition(plan, false);

        if (!craftOrderDirty) {
            for (CraftReplacement replacement : craftReplacements) {
                Integer position = craftIndex.get(replacement.node());
                if (position == null) {
                    craftOrderDirty = true;
                    break;
                }
                craftAll.set(position, replacement.next());
            }
        }
        if (craftOrderDirty) rebuildCraftList(index);
        return true;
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
        return new Cell(isMiss ? Kind.MISSING : Kind.STOCK, key, stack, index.firstNode.get(key),
                isMiss ? value.needed() : stockUse, value.available(), miss, 0L, "", false, false, false,
                isMiss && index.upstreamAlt.contains(key), 0,
                index.roles.getOrDefault(key, DemandRole.CONSUMED), false, false, name);
    }

    private static boolean craftOrderChanged(Cell old, Cell next) {
        return old.isRoot() != next.isRoot() || old.blocked() != next.blocked()
                || old.missingChild() != next.missingChild() || !old.name().equals(next.name());
    }

    /** 更新节点自身及其祖先的缺失子树状态；只有子树状态变化才继续向父节点传播。 */
    private static boolean refreshNodeState(TreeIndex index, PlanTreeNode node,
                                            Set<PlanTreeNode> dirtyCraft) {
        boolean childMissing = false;
        for (PlanTreeNode child : node.children) {
            if (Boolean.TRUE.equals(index.subtreeBad.get(child))) {
                childMissing = true;
                break;
            }
        }
        boolean oldBad = Boolean.TRUE.equals(index.subtreeBad.get(node));
        boolean oldChildMissing = index.missingChild.contains(node);
        boolean bad = childMissing || node.missingCount > 0 || node.prerequisiteBlocked;
        index.subtreeBad.put(node, bad);
        if (childMissing) index.missingChild.add(node);
        else index.missingChild.remove(node);
        if (oldChildMissing != childMissing) dirtyCraft.add(node);
        return oldBad != bad;
    }

    private static Cell craftCell(PlanResponse plan, PlanTreeNode node, TreeIndex index, Cell old) {
        PlanResponse.Availability value = plan.materials().get(node.key);
        return new Cell(Kind.CRAFT, node.key, node.displayStack, node, node.amount,
                value != null ? value.available() : node.available, 0L,
                node.productionAmount > 0 ? node.productionAmount : node.amount, old.machineLabel(),
                node.prerequisiteBlocked, index.missingChild.contains(node), old.hasAlt(),
                old.hasUpstreamAlt(), old.parallelWorkers(), old.role(), old.pendingRoot(),
                old.isRoot(), old.name());
    }

    private void rebuildMaterialPartition(PlanResponse plan, boolean missing) {
        Map<IngredientKey, Cell> source = missing ? missingCells : stockCells;
        List<Cell> list = new ArrayList<>(source.size());
        if (!source.isEmpty()) {
            for (IngredientKey key : plan.materials().keySet()) {
                Cell cell = source.get(key);
                if (cell != null) list.add(cell);
            }
            list.sort(BY_NAME);
        }
        if (missing) {
            missingAll = list;
            reindex(missingAll, missingIndex);
        } else {
            stockAll = list;
            reindex(stockAll, stockIndex);
        }
    }

    private void rebuildCraftList(TreeIndex index) {
        List<Cell> craft = new ArrayList<>(index.craftSteps.size());
        for (PlanTreeNode node : index.craftSteps.values()) {
            Cell cell = craftCells.get(node);
            if (cell != null) craft.add(cell);
        }
        craft.sort(CRAFT_ORDER);
        craftAll = craft;
        reindexCraft();
    }

    private static void reindex(List<Cell> list, Map<IngredientKey, Integer> index) {
        index.clear();
        for (int i = 0; i < list.size(); i++) index.put(list.get(i).key(), i);
    }

    private void reindexCraft() {
        craftIndex.clear();
        for (int i = 0; i < craftAll.size(); i++) {
            PlanTreeNode node = craftAll.get(i).node();
            if (node != null) craftIndex.put(node, i);
        }
    }

    private String nameOf(IngredientKey key, ItemStack stack) {
        String name = nameCache.get(key);
        if (name == null) {
            name = stack.getHoverName().getString();
            nameCache.put(key, name);
        }
        return name;
    }

    /** 与库存数量无关的树索引，只在完整重建时构建。 */
    private static final class TreeIndex {
        final Map<IngredientKey, PlanTreeNode> firstNode = new HashMap<>();
        final Map<IngredientKey, DemandRole> roles = new HashMap<>();
        final Set<IngredientKey> upstreamAlt = new HashSet<>();
        final Map<Object, PlanTreeNode> craftSteps = new LinkedHashMap<>();
        final Map<IngredientKey, List<PlanTreeNode>> nodesByKey = new HashMap<>();
        final Map<PlanTreeNode, PlanTreeNode> parentByNode = new IdentityHashMap<>();
        final Map<PlanTreeNode, Boolean> subtreeBad = new IdentityHashMap<>();
        final Set<PlanTreeNode> missingChild = new HashSet<>();
        @Nullable private final PlanTreeNode root;

        TreeIndex(@Nullable PlanTreeNode root) {
            this.root = root;
            if (root != null) index(root, null);
        }

        private void index(PlanTreeNode node, @Nullable PlanTreeNode parent) {
            firstNode.putIfAbsent(node.key, node);
            nodesByKey.computeIfAbsent(node.key, ignored -> new ArrayList<>()).add(node);
            if (parent != null) parentByNode.put(node, parent);
            if (node.demandRole != DemandRole.CONSUMED) roles.putIfAbsent(node.key, node.demandRole);
            if (parent != null && parent.hasAlternatives() && node.step == null) upstreamAlt.add(node.key);
            if (node.step != null && !node.referenceOnly) {
                craftSteps.putIfAbsent(node.graphNodeId != null ? node.graphNodeId : node, node);
            }
            for (PlanTreeNode child : node.children) index(child, node);
        }

        void refreshReadiness() {
            subtreeBad.clear();
            missingChild.clear();
            if (root != null) refreshSubtree(root);
        }

        private boolean refreshSubtree(PlanTreeNode node) {
            boolean anyMiss = false;
            for (PlanTreeNode child : node.children) {
                if (refreshSubtree(child)) anyMiss = true;
            }
            if (anyMiss) missingChild.add(node);
            boolean bad = anyMiss || node.missingCount > 0 || node.prerequisiteBlocked;
            subtreeBad.put(node, bad);
            return bad;
        }
    }
}
