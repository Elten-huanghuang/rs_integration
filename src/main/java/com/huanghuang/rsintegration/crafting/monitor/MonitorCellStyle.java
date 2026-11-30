package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.MaterialCellStyle;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;

public enum MonitorCellStyle {
    STORED(MaterialCellStyle.STORED), RUNNING(MaterialCellStyle.RUNNING), SCHEDULED(MaterialCellStyle.SCHEDULED),
    BLOCKED(MaterialCellStyle.BLOCKED), STOPPING(MaterialCellStyle.STOPPING), COMPLETED(MaterialCellStyle.COMPLETED);

    private final MaterialCellStyle style;
    MonitorCellStyle(MaterialCellStyle style) { this.style = style; }
    public int color() { return style.color(); }

    public static MonitorCellStyle node(CraftProgressSnapshot.NodeProgress node) {
        if (node.draining()) return STOPPING;
        if (node.state() == CraftProgressSnapshot.NodeState.FAILED || MonitorDiagnostics.priority(node) == 0) return BLOCKED;
        if (node.runningOperations() > 0 || node.state() == CraftProgressSnapshot.NodeState.RUNNING) return RUNNING;
        if (node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED) return COMPLETED;
        if (node.state() == CraftProgressSnapshot.NodeState.CANCELLED) return STORED;
        return SCHEDULED;
    }
}
