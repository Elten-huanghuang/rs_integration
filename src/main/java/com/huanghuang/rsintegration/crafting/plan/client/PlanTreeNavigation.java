package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Consumer;

/** 负责一棵预览树的定位、路径高亮和折叠。通过 parent 指针与折叠计数将热点操作降至 O(depth) 与 O(1)。 */
final class PlanTreeNavigation {
    private final PlanTreeNode root;
    private final PlanTreeLayout layout;
    @Nullable private PlanTreeNode lastFocus;
    private Set<PlanTreeNode> highlight = Set.of();
    private int collapsedCount;

    PlanTreeNavigation(PlanTreeNode root, PlanTreeLayout layout) {
        this.root = root;
        this.layout = layout;
        recountCollapsed();
    }

    /** 恢复外部折叠状态后同步折叠计数器，保证 {@link #allExpanded()} 恒为 O(1)。 */
    void syncFoldState() {
        recountCollapsed();
    }

    private void recountCollapsed() {
        int count = 0;
        Deque<PlanTreeNode> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            PlanTreeNode node = stack.pop();
            if (node != root && !node.isLeaf() && !node.expanded) count++;
            for (int i = node.children.size() - 1; i >= 0; i--) stack.push(node.children.get(i));
        }
        collapsedCount = count;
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

    private static void collectBranch(PlanTreeNode start, Set<PlanTreeNode> nodes) {
        Deque<PlanTreeNode> stack = new ArrayDeque<>();
        stack.push(start);
        while (!stack.isEmpty()) {
            PlanTreeNode node = stack.pop();
            if (!nodes.add(node)) continue;
            for (int i = node.children.size() - 1; i >= 0; i--) stack.push(node.children.get(i));
        }
    }

    void reveal(PlanTreeNode target) {
        visitAncestors(root, target, this::expand);
    }

    // 优先沿 parent 指针 O(depth) 上溯；若为未索引的手动构造树则迭代扫描。
    private static boolean visitAncestors(PlanTreeNode root, PlanTreeNode target, Consumer<PlanTreeNode> visit) {
        if (target == root) return true;
        if (target.parent != null) {
            Deque<PlanTreeNode> chain = new ArrayDeque<>();
            PlanTreeNode cur = target.parent;
            while (cur != null) {
                chain.addLast(cur);
                if (cur == root) {
                    for (PlanTreeNode ancestor : chain) visit.accept(ancestor);
                    return true;
                }
                cur = cur.parent;
            }
            return false;
        }
        IdentityHashMap<PlanTreeNode, PlanTreeNode> parents = new IdentityHashMap<>();
        Deque<PlanTreeNode> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            PlanTreeNode node = stack.pop();
            if (node == target) {
                for (PlanTreeNode p = parents.get(target); p != null; p = parents.get(p)) {
                    visit.accept(p);
                }
                return true;
            }
            for (int i = node.children.size() - 1; i >= 0; i--) {
                PlanTreeNode child = node.children.get(i);
                parents.put(child, node);
                stack.push(child);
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
            if (node != root && !node.isLeaf() && collapsedCount > 0) collapsedCount--;
            layout.markDirty();
        }
    }

    boolean allExpanded() { return collapsedCount == 0; }

    void toggleNode(PlanTreeNode node) {
        if (node == root || node.isLeaf()) return;
        node.expanded = !node.expanded;
        if (node.expanded) collapsedCount = Math.max(0, collapsedCount - 1);
        else collapsedCount++;
        layout.markDirty();
    }

    void setAllExpanded(boolean expanded) {
        int collapsed = 0;
        Deque<PlanTreeNode> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            PlanTreeNode node = stack.pop();
            if (!node.isLeaf() && (node != root || expanded)) {
                node.expanded = expanded;
            }
            if (node != root && !node.isLeaf() && !node.expanded) collapsed++;
            for (int i = node.children.size() - 1; i >= 0; i--) stack.push(node.children.get(i));
        }
        collapsedCount = collapsed;
        layout.markDirty();
    }
}
