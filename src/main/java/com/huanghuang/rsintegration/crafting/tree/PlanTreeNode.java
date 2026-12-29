package com.huanghuang.rsintegration.crafting.tree;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.ParallelPlan;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A single node in the recipe plan tree.
 * <p>
 * {@code depth} is always recomputed from root during tree construction
 * ({@code parent.depth + 1}) — never read from {@code PlanStep.depth()}.
 * <p>
 * Identity: two nodes are "the same" across tree rebuilds when their
 * {@link IngredientKey} equals. This is used by state reconciliation.
 */
public final class PlanTreeNode {
    public final IngredientKey key;
    public final ItemStack displayStack;
    /** 当前分支的材料总需求，包含已有库存可满足的部分。 */
    public long amount;
    /** 配方节点计划实际产出的数量，用于和材料总需求区分。 */
    public long productionAmount;
    public int depth;
    @Nullable
    public PlanStep step;    // null = leaf (raw material)
    /** 计划阶段估算的并行分派；旧计划/无机器节点为 null。 */
    @Nullable
    public ParallelPlan parallelPlan;
    /** Stable logical DAG identity. Repeated tree references share this id. */
    @Nullable
    public final Integer graphNodeId;
    /** 合并展示所包含的真实生产节点，用于批次数去重和引用标记。 */
    public final Set<Integer> producerNodeIds = new LinkedHashSet<>();
    /** How this material is used by its parent recipe. */
    public final DemandRole demandRole;
    public final List<PlanTreeNode> children = new ArrayList<>();
    /** 父节点指针（由 {@link #indexTree(PlanTreeNode)} 建立，用于 O(depth) 寻祖与高亮）。 */
    @Nullable
    public PlanTreeNode parent;

    /** Quantity carried by the producer edge that created this view reference. */
    public long edgeQuantity;
    /** True when this raw-material edge is sourced from the initial pool. */
    public boolean initialSource;
    /** Number of unresolved units attached to this input port. */
    public long unresolved;
    public boolean pendingRoot;
    /** Output kind for producer nodes (PRIMARY/SECONDARY/REMAINDER/SYNTHETIC ordinal). */
    public int outputKindOrdinal;

    // ---- interaction state (preserved across tree rebuilds) ----
    public boolean expanded = true;

    // ---- availability (from PlanResponse.materials) ----
    public long available;
    public long needed;
    /** 服务端账单的净缺口；差额可能已安排补做，不能用需求减库存代替。 */
    public long missingCount;

    // ---- step prerequisites (server-authoritative) ----
    public List<Component> warnings = List.of();
    public boolean prerequisiteBlocked;
    // ---- 使用条件提示（客户端翻译，不影响服务端阻断状态） ----
    public List<Component> hints = List.of();

    // ---- structural flags ----
    public boolean cycle;
    /** 预计算的整棵子树环标记，配合 {@link #indexedChildCount} 使建树后的 {@link #containsCycle()} 达到 O(1)。 */
    private boolean subtreeHasCycle;
    private int indexedChildCount = -1;
    /** True when the node has more alternative recipes than the configured candidate cap (extras hidden). */
    public boolean limited;
    /** True when child nodes are hidden by the client tree depth/node display limits. */
    public boolean viewTruncated;
    /**
     * 引用节点：同一批产出在树里只在首个位置展开成本，其余出现位置仅表示消耗关系。
     * 这些节点带 step 但没有子节点，界面上与展开节点完全一样的图标/数量会让人误以为要生产两批，
     * 因此单独标记出来画引用角标。
     */
    public boolean referenceOnly;

    /** Non-null for tag-input nodes — renders an Ingredient carousel. */
    @Nullable
    public Ingredient ingredient;

    /** Recipe-scoped key and concrete options for a player-selectable tag input. */
    @Nullable
    public String materialLockKey;
    public List<ItemStack> materialOptions = List.of();
    /** 独立的候选元数据，不代表该库存材料需要额外生产。 */
    public List<PlanGraphView.RecipeOption> recipeOptions = List.of();
    @Nullable
    public ItemStack lockedMaterial;

    public PlanTreeNode(IngredientKey key, ItemStack displayStack, long amount,
                        int depth, @Nullable PlanStep step) {
        this(key, displayStack, amount, depth, step, null, DemandRole.CONSUMED);
    }

    public PlanTreeNode(IngredientKey key, ItemStack displayStack, long amount,
                        int depth, @Nullable PlanStep step, DemandRole demandRole) {
        this(key, displayStack, amount, depth, step, null, demandRole);
    }

    public PlanTreeNode(IngredientKey key, ItemStack displayStack, long amount,
                        int depth, @Nullable PlanStep step, @Nullable Integer graphNodeId) {
        this(key, displayStack, amount, depth, step, graphNodeId, DemandRole.CONSUMED);
    }

    public PlanTreeNode(IngredientKey key, ItemStack displayStack, long amount,
                        int depth, @Nullable PlanStep step, @Nullable Integer graphNodeId,
                        DemandRole demandRole) {
        this.key = key;
        this.displayStack = displayStack;
        this.amount = amount;
        this.depth = depth;
        this.step = step;
        this.parallelPlan = step == null ? null : step.parallelPlan();
        this.graphNodeId = graphNodeId;
        if (graphNodeId != null) producerNodeIds.add(graphNodeId);
        this.demandRole = demandRole == null ? DemandRole.CONSUMED : demandRole;
    }

    public boolean isLeaf() {
        return step == null && children.isEmpty();
    }

    /** 配方节点显示补做产量，原料叶节点仍显示材料需求。 */
    public long displayAmount() {
        return step != null && productionAmount > 0L ? productionAmount : amount;
    }

    /** 同时展示图计划和旧版平面计划的候选项，保留 SelectedPath 的默认选择。 */
    boolean listsRecipeChoices() {
        if (step != null && PatternLeaf.NODE_KIND.equals(step.recipeId())) return false;
        return !referenceOnly && (recipeOptions.size() > 1
                || step != null && (step.hasOrSiblings() || !step.alternatives().isEmpty()));
    }

    public boolean hasRecipeChoices() {
        return listsRecipeChoices() && !containsCycle();
    }

    /** True when this node is produced by a step that has selectable alternative recipes. */
    public boolean hasAlternatives() {
        // 循环引用只用于揭示计划中的回边，不允许继续从这里改写分支，
        // 否则 9x -> 8x -> 9x 一类路径会被再次提交给服务端。
        return step != null && !PatternLeaf.NODE_KIND.equals(step.recipeId()) && step.hasOrSiblings() && !containsCycle();
    }

    /** 当前节点或其子树是否包含循环回边（建树后 O(1)，未索引或结构动态变动时显式栈迭代，避免深树栈溢出与 O(N²)。） */
    public boolean containsCycle() {
        if (cycle) return true;
        if (indexedChildCount == children.size()) return subtreeHasCycle;
        Deque<PlanTreeNode> stack = new ArrayDeque<>();
        for (int i = children.size() - 1; i >= 0; i--) stack.push(children.get(i));
        while (!stack.isEmpty()) {
            PlanTreeNode cur = stack.pop();
            if (cur.cycle) return true;
            if (cur.indexedChildCount == cur.children.size()) {
                if (cur.subtreeHasCycle) return true;
                continue;
            }
            for (int i = cur.children.size() - 1; i >= 0; i--) stack.push(cur.children.get(i));
        }
        return false;
    }

    public PlanTreeNode markCycle() {
        this.cycle = true;
        this.subtreeHasCycle = true;
        for (PlanTreeNode p = this.parent; p != null && !p.subtreeHasCycle; p = p.parent) {
            p.subtreeHasCycle = true;
        }
        return this;
    }

    /** 单趟迭代后序建索引：一次性绑定全部 {@link #parent} 指针并预计算 {@link #subtreeHasCycle}。 */
    public static void indexTree(@Nullable PlanTreeNode root) {
        if (root == null) return;
        List<PlanTreeNode> order = new ArrayList<>();
        root.parent = null;
        order.add(root);
        for (int i = 0; i < order.size(); i++) {
            PlanTreeNode cur = order.get(i);
            for (int j = 0, n = cur.children.size(); j < n; j++) {
                PlanTreeNode child = cur.children.get(j);
                child.parent = cur;
                order.add(child);
            }
        }
        for (int i = order.size() - 1; i >= 0; i--) {
            PlanTreeNode cur = order.get(i);
            boolean hasCycle = cur.cycle;
            if (!hasCycle) {
                for (int j = 0, n = cur.children.size(); j < n; j++) {
                    if (cur.children.get(j).subtreeHasCycle) {
                        hasCycle = true;
                        break;
                    }
                }
            }
            cur.subtreeHasCycle = hasCycle;
            cur.indexedChildCount = cur.children.size();
        }
    }
}
