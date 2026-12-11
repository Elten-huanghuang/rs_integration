package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.config.CraftingUiColors;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;

public enum MonitorCellStyle {
    STORED(CraftingUiColors.MATERIAL_STORED), RUNNING(CraftingUiColors.MATERIAL_RUNNING),
    SCHEDULED(CraftingUiColors.MATERIAL_SCHEDULED), BLOCKED(CraftingUiColors.MATERIAL_BLOCKED),
    STOPPING(CraftingUiColors.MATERIAL_STOPPING), COMPLETED(CraftingUiColors.MATERIAL_COMPLETED);

    private final CraftingUiColors color;
    MonitorCellStyle(CraftingUiColors color) { this.color = color; }
    public int color() { return color.argb(); }
    CraftingUiColors colorKey() { return color; }

    public static MonitorCellStyle node(CraftProgressSnapshot.NodeProgress node) {
        if (node.draining()) return STOPPING;
        if (node.state() == CraftProgressSnapshot.NodeState.FAILED || MonitorDiagnostics.priority(node) == 0) return BLOCKED;
        if (node.runningOperations() > 0 || node.state() == CraftProgressSnapshot.NodeState.RUNNING) return RUNNING;
        if (node.state() == CraftProgressSnapshot.NodeState.SUCCEEDED) return COMPLETED;
        if (node.state() == CraftProgressSnapshot.NodeState.CANCELLED) return STORED;
        return SCHEDULED;
    }
}
