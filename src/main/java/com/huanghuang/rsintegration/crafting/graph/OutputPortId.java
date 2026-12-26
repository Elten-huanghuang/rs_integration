package com.huanghuang.rsintegration.crafting.graph;

public record OutputPortId(NodeId nodeId, int index) {
    public OutputPortId {
        if (nodeId == null) throw new NullPointerException("nodeId");
        if (index < 0) throw new IllegalArgumentException("output index must be non-negative");
    }

    /** 保持 record 的原诊断格式，避免每次输出核对使用通用 Formatter。 */
    @Override
    public String toString() {
        return "OutputPortId[nodeId=" + nodeId + ", index=" + index + "]";
    }
}
