package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** 小规模可证委托图的独立边界，不扩大现有普通大图限制。 */
public final class PatternGraphBudget {
    public static final long MAX_BYTES = 2L * 1024 * 1024;
    public static final int MAX_PATTERN_GROUPS = 32;
    private static final int MAX_NODES = 128;
    private static final int MAX_EDGES = 4096;

    private PatternGraphBudget() {}

    public static boolean supports(@Nullable CraftPlanGraph graph) {
        return graph != null && estimatedBytes(graph) <= MAX_BYTES;
    }

    public static long estimatedBytes(@Nullable CraftPlanGraph graph) {
        if (graph == null) return 0;
        if (graph.nodes().size() > MAX_NODES || graph.allocations().size() > MAX_EDGES
                || graph.rootDemands().size() > MAX_EDGES || !graph.unresolvedDemands().isEmpty()) return Long.MAX_VALUE;
        long bytes = 1024;
        long edges = graph.allocations().size();
        for (var node : graph.nodes()) {
            bytes = add(bytes, 512 + 2L * node.recipeId().toString().length());
            bytes = add(bytes, itemBytes(node.syntheticInput()));
            bytes = add(bytes, itemBytes(node.syntheticOutput()));
            edges += node.inputs().size() + node.outputs().size();
            for (var input : node.inputs()) bytes = add(bytes, itemBytes(input.displayHint()));
            for (var output : node.outputs()) bytes = add(bytes, keyBytes(output.material()));
            if (node.patternLeaf() != null) {
                bytes = add(bytes, node.patternLeaf().target().estimatedBytes());
                for (var key : node.patternLeaf().external().keySet()) bytes = add(bytes, 128L + 3L * key.payloadBytes());
            }
            if (bytes > MAX_BYTES || edges > MAX_EDGES) return Long.MAX_VALUE;
        }
        for (var allocation : graph.allocations()) bytes = add(bytes, keyBytes(allocation.material()));
        for (var root : graph.rootDemands()) {
            bytes = add(bytes, itemBytes(root.displayHint()));
            edges += root.allocations().size();
            for (var allocation : root.allocations()) bytes = add(bytes, keyBytes(allocation.material()));
            if (bytes > MAX_BYTES || edges > MAX_EDGES) return Long.MAX_VALUE;
        }
        return bytes;
    }

    private static long add(long current, long next) {
        return next < 0 || current > MAX_BYTES || next > MAX_BYTES - current ? Long.MAX_VALUE : current + next;
    }

    private static long keyBytes(@Nullable MaterialKey key) {
        if (key == null) return Long.MAX_VALUE;
        return 128L + (key.tag() == null ? 0L : 2L * key.tag().length());
    }

    private static long itemBytes(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 128;
        int tag = stack.getTag() == null ? 0 : stack.getTag().sizeInBytes();
        return tag < 0 ? Long.MAX_VALUE : 128L + 2L * tag;
    }
}
