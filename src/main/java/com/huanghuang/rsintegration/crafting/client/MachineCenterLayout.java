package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.ui.UiRect;

/** 卡片绘制、点击和框选共用同一套网格坐标。 */
record MachineCenterLayout(UiRect toolbar, UiRect search, UiRect grid, UiRect mode, UiRect enable, UiRect back,
                           int chipWidth, int columns, int tileWidth, int tileHeight, int gap) {

    static MachineCenterLayout create(UiRect frame, int header, int footer, int filters) {
        boolean compact = frame.h() < 360;
        int pad = frame.w() < 600 ? 8 : 12;
        int gap = frame.w() < 600 ? 5 : 8;
        int searchWidth = Math.min(162, Math.max(105, frame.w() / 4));
        int chipWidth = Math.min(70, (frame.w() - pad * 2 - searchWidth - 8) / filters - 2);
        boolean stacked = chipWidth < 44;
        if (stacked) chipWidth = Math.min(70, (frame.w() - 2 * pad - 2) / filters - 2);
        int toolY = frame.y() + header + (compact ? 6 : 10);
        UiRect toolbar = new UiRect(frame.x() + pad, toolY, (chipWidth + 2) * filters + 2, 20);
        UiRect search = stacked
                ? new UiRect(toolbar.x(), toolbar.bottom() + 4, frame.w() - 2 * pad, 20)
                : new UiRect(frame.right() - pad - searchWidth, toolY, searchWidth, 20);
        int gridY = search.bottom() + (compact ? 5 : 9);
        int gridW = frame.w() - pad * 2;
        int gridH = frame.bottom() - footer - gridY - (compact ? 5 : 9);
        int cols = Math.max(1, Math.min(4, (gridW + gap) / (137 + gap)));
        int tileW = (gridW - (cols - 1) * gap) / cols;
        int cardHeight = Math.min(68, Math.max(60, (gridH - 2 * gap) / 3));
        int fy = frame.bottom() - footer + (footer - 20) / 2;
        UiRect back = new UiRect(frame.right() - pad - 54, fy, 54, 20);
        UiRect mode = new UiRect(back.x() - 82, fy, 77, 20);
        UiRect enable = new UiRect(mode.x() - 94, fy, 89, 20);
        return new MachineCenterLayout(toolbar, search, new UiRect(toolbar.x(), gridY, gridW, gridH),
                mode, enable, back, chipWidth, cols, tileW, Math.min(gridH, cardHeight), gap);
    }

    int chipX(int index) { return toolbar.x() + 2 + index * (chipWidth + 2); }
    int pitch() { return tileHeight + gap; }
    int slotSize() { return tileHeight < 70 || tileWidth < 154 ? 27 : 32; }
    int separator(int y) { return y + tileHeight - (tileHeight >= 70 ? 23 : 20); }
    int textX(int x) { return x + slotSize() + 14; }
    // 绑定卡片的上半区依次显示名称、自动开关和优先级，底部坐标行保持原位。
    int statusY(int y) { return (y + separator(y)) / 2; }
    int nameY(int y) { return statusY(y) - 17; }
    int priorityY(int y) { return statusY(y) + 8; }
    UiRect toggle(int x, int y, int labelWidth) {
        return new UiRect(textX(x) - 2, statusY(y) - 7, 19 + labelWidth, 14);
    }
    // 勾号按整数中心绘制，方框使用偶数边长，避免向左上偏半格。
    UiRect checkbox(int x, int y) {
        return new UiRect(textX(x), statusY(y) - 6, 12, 12);
    }
    UiRect rename(int x, int y) {
        return new UiRect(x + tileWidth - 21, (separator(y) + y + tileHeight) / 2 - 8, 16, 16);
    }
    UiRect track() { return new UiRect(grid.right() + 1, grid.y(), 7, grid.h()); }
    int maxOffset(int count) {
        return Math.max(0, ((count + columns - 1) / columns) * pitch() - gap - grid.h());
    }
    int visibleStart(int offset) { return offset / pitch() * columns; }
    int visibleEnd(int offset, int count) {
        return Math.min(count, (offset + grid.h() + pitch() - 1) / pitch() * columns);
    }
    int tileX(int index) { return grid.x() + (index % columns) * (tileWidth + gap); }
    int tileY(int index, int offset) { return grid.y() + index / columns * pitch() - offset; }
}
