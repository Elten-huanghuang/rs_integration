package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.client.ui.UiRect;

/** 仅在标题拖动期间吸附。坐标全部为 GUI 像素，范围包含左侧按钮。 */
final class SidePanelDock {
    private static final int NONE = Integer.MIN_VALUE;
    private static final int CAPTURE = 5, RELEASE = 10, GAP = 2;
    private int snapX = NONE, snapY = NONE;

    void reset() { snapX = snapY = NONE; }

    UiRect place(int rawX, int rawY, int w, int h, int sw, int sh, UiRect host) {
        int maxX = Math.max(0, sw - w), maxY = Math.max(0, sh - h);
        int x = Math.max(0, Math.min(maxX, rawX)), y = Math.max(0, Math.min(maxY, rawY));
        boolean acrossY = !host.isEmpty() && y < host.bottom() && y + h > host.y();
        boolean acrossX = !host.isEmpty() && x < host.right() && x + w > host.x();
        snapX = anchor(x, maxX, snapX, acrossY ? host.x() - GAP - w : NONE, acrossY ? host.right() + GAP : NONE);
        snapY = anchor(y, maxY, snapY, acrossX ? host.y() - GAP - h : NONE, acrossX ? host.bottom() + GAP : NONE);
        int dx = snapX == NONE ? x : snapX, dy = snapY == NONE ? y : snapY;
        // 不能把原本避开容器的窗口吸进槽位；空间不够就保持自由拖动。
        if (!host.isEmpty() && !overlaps(x, y, w, h, host) && overlaps(dx, dy, w, h, host)) {
            reset();
            return new UiRect(x, y, w, h);
        }
        return new UiRect(dx, dy, w, h);
    }

    private static int anchor(int raw, int max, int held, int near, int far) {
        if (held >= 0 && held <= max && (held == 0 || held == max || held == near || held == far)
                && Math.abs(raw - held) <= RELEASE) return held;
        int chosen = raw <= CAPTURE ? 0 : max - raw <= CAPTURE ? max : NONE;
        chosen = closer(raw, max, chosen, near);
        return closer(raw, max, chosen, far);
    }

    private static int closer(int raw, int max, int current, int candidate) {
        if (candidate < 0 || candidate > max) return current;
        int distance = Math.abs(candidate - raw);
        return distance <= CAPTURE && (current == NONE || distance < Math.abs(current - raw)) ? candidate : current;
    }

    private static boolean overlaps(int x, int y, int w, int h, UiRect r) {
        return x < r.right() && x + w > r.x() && y < r.bottom() && y + h > r.y();
    }
}
