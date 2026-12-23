package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;

/** 详情栏使用逻辑像素，页签和目标不随列表滚动。 */
record PlanInspectorLayout(Rect status, Rect target, Rect tabs, Rect columns, Rect rows, int rowHeight) {
    static PlanInspectorLayout of(int x, int y, int w, int h) {
        return of(x, y, w, h, w < 215);
    }

    static PlanInspectorLayout of(int x, int y, int w, int h, boolean compact) {
        int pad = compact ? 5 : 9;
        if (PlanUiConfig.renderingMoonlight()) return moonlight(x, y, w, h, pad);
        int left = x + pad, width = Math.max(1, w - pad * 2);
        int top = y + (h < 150 ? 3 : 6);
        Rect status = new Rect(left, top, width, h < 145 ? 0 : 15);
        Rect target = new Rect(left, status.bottom() + (status.height() > 0 ? 3 : 0),
                width, h < 90 ? 20 : h < 145 ? 27 : h < 240 ? 34 : 43);
        Rect tabs = new Rect(left, target.bottom() + 3, width, h < 145 ? 16 : 20);
        Rect columns = new Rect(left, tabs.bottom() + 1, width, h < 90 ? 0 : 14);
        Rect rows = new Rect(left, columns.bottom(), width, Math.max(1, y + h - 3 - columns.bottom()));
        return new PlanInspectorLayout(status, target, tabs, columns, rows, h < 145 ? 19 : h < 240 ? 21 : 24);
    }

    private static PlanInspectorLayout moonlight(int x, int y, int w, int h, int pad) {
        // 页签上方只够一行时，同时显示物品和状态。
        boolean shortView = h < 145;
        int left = x + pad, width = Math.max(1, w - pad * 2);
        int top = y + (shortView ? 4 : h < 220 ? 6 : 9);
        Rect status = new Rect(left, top, width, shortView ? 0 : 14);
        int targetH = h < 90 ? 20 : shortView ? 27 : Math.min(Math.max(34, width / 4), h < 220 ? 36 : 48);
        Rect target = new Rect(left, status.bottom() + (shortView ? 0 : 5), width, targetH);
        int gap = shortView ? 2 : h < 220 ? 4 : 6;
        Rect tabs = new Rect(left, target.bottom() + gap, width, shortView ? 16 : h < 220 ? 20 : 23);
        Rect columns = new Rect(left, tabs.bottom() + (shortView ? 1 : 3), width, h < 90 ? 0 : shortView ? 13 : 17);
        Rect rows = new Rect(left, columns.bottom(), width, Math.max(1, y + h - 3 - columns.bottom()));
        return new PlanInspectorLayout(status, target, tabs, columns, rows, shortView ? 19 : h < 220 ? 20 : h < 300 ? 22 : 24);
    }

    // Keep all three faces equally wide. The hit areas below include leftover pixels.
    Rect tabFace(int index) {
        int width = tabs.width() / 3;
        int offset = index * (tabs.width() - width) / 2;
        return new Rect(tabs.x() + offset, tabs.y(), width, tabs.height());
    }

    Rect tab(int index) {
        int start = tabs.width() * index / 3;
        int end = tabs.width() * (index + 1) / 3;
        return new Rect(tabs.x() + start, tabs.y(), end - start, tabs.height());
    }
}
