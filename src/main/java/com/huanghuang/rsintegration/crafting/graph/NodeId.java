package com.huanghuang.rsintegration.crafting.graph;

public record NodeId(int value) implements Comparable<NodeId> {
    public NodeId {
        if (value < 0) throw new IllegalArgumentException("node id must be non-negative");
    }

    @Override
    public int compareTo(NodeId other) {
        return Integer.compare(value, other.value);
    }

    /** 保持 record 的原诊断格式，避免 Java 17 通用 Formatter 转换整数。 */
    @Override
    public String toString() {
        return "NodeId[value=" + value + "]";
    }
}
