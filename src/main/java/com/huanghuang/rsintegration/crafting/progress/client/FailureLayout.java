package com.huanghuang.rsintegration.crafting.progress.client;

import com.huanghuang.rsintegration.client.ui.UiRect;

/** Shared logical bounds for painting, clipping, scrolling and hit tests. */
record FailureLayout(UiRect frame, int header, int footer, UiRect banner, UiRect rail,
                     UiRect list, UiRect detail, UiRect console, int stride) {
    static FailureLayout fit(int width, int height) {
        boolean small = height < 380;
        int margin = small ? 6 : 14;
        UiRect frame = UiRect.centered(width, height, Math.min(636, width - margin * 2),
                Math.min(390, height - margin * 2));
        int header = small ? 30 : 36, footer = small ? 32 : 37;
        UiRect body = frame.trimTop(header).trimBottom(footer);
        int gap = small ? 6 : 10;
        UiRect banner = body.inset(14, gap).top(small ? 44 : 54);
        UiRect main = body.trimTop(banner.h() + 2 * gap);
        UiRect rail = main.left(main.w() * 31 / 100);
        return new FailureLayout(frame, header, footer, banner, rail, rail.inset(8, 29, 8, 5),
                main.trimLeft(rail.w()).inset(13, 10),
                main.inset(14, 34, 14, 10), small ? 40 : 47);
    }

    UiRect card(int index, int offset) {
        return new UiRect(list.x() + 1, list.y() + index * stride - offset, list.w() - 5, stride - 5);
    }

    int indexAt(double mx, double my, int offset, int count) {
        if (!list.contains(mx, my)) return -1;
        int i = (int) (my - list.y() + offset) / stride;
        return i < count && card(i, offset).contains(mx, my) ? i : -1;
    }

    int railLimit(int count) {
        return Math.max(0, count * stride - list.h());
    }

    static int thumbHeight(int height, int limit) {
        return Math.min(height, Math.max(14, height * height / (height + limit)));
    }

    static int thumbOffset(int y, int height, int limit) {
        int range = Math.max(1, height - thumbHeight(height, limit));
        return Math.max(0, Math.min(limit, Math.round(y * (float) limit / range)));
    }
}
