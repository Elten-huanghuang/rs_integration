package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;

/** 负责一棵预览树的定位、路径高亮和折叠。重建树时丢弃旧节点的高亮缓存。 */
final class PlanTreeNavigation {
    private final PlanTreeNode root;
    private final PlanTreeLayout layout;
    @Nullable private PlanTreeNode lastFocus;
    private Set<PlanTreeNode> highlight = Set.of();

    PlanTreeNavigation(PlanTreeNode root, PlanTreeLayout layout) {
        this.root = root;
        this.layout = layout;
    }

    Set<PlanTreeNode> highlight(@Nullable PlanTreeNode focus) {
        if (focus == lastFocus) return highlight;
        lastFocus = focus;
        if (focus == null || focus == root) {
            highlight = Set.of();
        } else {
            highlight = Collections.newSetFromMap(new IdentityHashMap<>());
            if (visitAncestors(root, focus, highlight::add)) collectBranch(focus, highlight);
        }
        return highlight;
    }

    private static void collectBranch(PlanTreeNode node, Set<PlanTreeNode> nodes) {
        nodes.add(node);
        for (var child : node.children) collectBranch(child, nodes);
    }

    void reveal(PlanTreeNode target) {
        visitAncestors(root, target, this::expand);
    }

    // 定位按节点实例区分同种材料的不同分支，只展开祖先，保留目标自身的折叠状态。
    private static boolean visitAncestors(PlanTreeNode node, PlanTreeNode target, Consumer<PlanTreeNode> visit) {
        if (node == target) return true;
        for (var child : node.children) {
            if (visitAncestors(child, target, visit)) {
                visit.accept(node);
                return true;
            }
        }
        return false;
    }

    void revealShortages(Set<PlanTreeNode> missing) {
        for (var node : missing) if (!node.children.isEmpty()) expand(node);
    }

    private void expand(PlanTreeNode node) {
        if (!node.expanded) {
            node.expanded = true;
            layout.markDirty();
        }
    }

    boolean allExpanded() { return allExpanded(root); }

    private boolean allExpanded(PlanTreeNode node) {
        if (node != root && !node.isLeaf() && !node.expanded) return false;
        for (var child : node.children) if (!allExpanded(child)) return false;
        return true;
    }

    void toggleSameKey(PlanTreeNode node) {
        setExpanded(root, node.key, !node.expanded);
        layout.markDirty();
    }

    void setAllExpanded(boolean expanded) {
        setExpanded(root, null, expanded);
        layout.markDirty();
    }

    private void setExpanded(PlanTreeNode node, @Nullable IngredientKey key, boolean expanded) {
        if (!node.isLeaf() && (node != root || expanded) && (key == null || node.key.equals(key))) {
            node.expanded = expanded;
        }
        for (var child : node.children) setExpanded(child, key, expanded);
    }
}
