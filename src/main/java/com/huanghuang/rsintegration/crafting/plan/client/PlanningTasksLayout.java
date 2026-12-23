package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome;
import com.huanghuang.rsintegration.client.ui.UiRect;

/** 计划列表的绘制、点击和滚动范围共用逻辑坐标。 */
record PlanningTasksLayout(UiRect list, UiRect side, UiRect search, UiRect chips,
                           int chipWidth, int rowHeight, int pad) {
    static final int GAP = 4;
    static final int ACTION_W = 58;

    static PlanningTasksLayout of(UiRect panel) {
        UiRect body = panel.trimTop(ControlCenterChrome.headerHeight(panel.w()))
                .trimBottom(ControlCenterChrome.FOOTER_HEIGHT);
        int pad = panel.w() >= 700 ? 12 : 8;
        int width = panel.w() < 570 || panel.h() < 285 ? 0 : Math.min(222, Math.max(170, panel.w() * 27 / 100));
        UiRect main = body.trimRight(width).inset(pad, 0);
        int toolbarY = body.y() + (panel.h() < 350 ? 5 : 10);
        int chip = Math.max(36, Math.min(58, (main.w() - 112) / 4));
        int searchWidth = Math.min(165, main.w() - chip * 4 - 15);
        UiRect search = new UiRect(main.right() - searchWidth, toolbarY, searchWidth, 20);
        UiRect chips = new UiRect(main.x(), toolbarY, chip * 4 + 7, 20);
        int y = toolbarY + (panel.h() < 350 ? 40 : 46);
        UiRect list = new UiRect(main.x(), y, main.w(), main.bottom() - y - 6);
        int row = Math.min(47, Math.max(32, (list.h() - 6 * GAP) / 7));
        return new PlanningTasksLayout(list, body.right(width), search, chips, chip, row, pad);
    }

    UiRect chip(int index) {
        return new UiRect(chips.x() + 2 + index * (chipWidth + 1), chips.y() + 2, chipWidth, 16);
    }

    int stride() { return rowHeight + GAP; }

    int contentHeight(int size) { return Math.max(0, size * stride() - GAP); }

    UiRect card(int index, int scroll, boolean scrollbar) {
        return new UiRect(list.x(), list.y() + index * stride() - scroll,
                list.w() - (scrollbar ? 6 : 0), rowHeight);
    }

    int rowAt(double x, double y, int scroll, boolean scrollbar, int count) {
        if (!list.contains(x, y)) return -1;
        int i = ((int) y - list.y() + scroll) / stride();
        return i < count && card(i, scroll, scrollbar).contains(x, y) ? i : -1;
    }

    static UiRect openButton(UiRect card, boolean cancellable) {
        int width = 46;
        int cancelX = card.right() - 24;
        int x = cancellable ? cancelX - width - 4 : card.right() - width - 6;
        return new UiRect(x, card.y() + (card.h() - 18) / 2, width, 18);
    }

    static UiRect cancelButton(UiRect card) {
        return new UiRect(card.right() - 24, card.y() + (card.h() - 18) / 2, 18, 18);
    }

    record Columns(int name, int status, int steps, int scope, int action) {
        static Columns of(UiRect card) {
            int name = card.x() + 37, action = card.right() - ACTION_W;
            int free = action - name;
            int status = name + free * 31 / 100;
            int steps = status + Math.max(78, free * 25 / 100);
            int scope = action - Math.max(47, free * 21 / 100);
            return new Columns(name, status, steps, scope, action);
        }
    }

    static UiRect cancel(UiRect rect) {
        return new UiRect(rect.right() - 21, rect.y() + rect.h() / 2 - 9, 18, 18);
    }

    static UiRect open(UiRect rect) {
        return new UiRect(rect.right() - ACTION_W, rect.y() + rect.h() / 2 - 9, 36, 18);
    }
}
