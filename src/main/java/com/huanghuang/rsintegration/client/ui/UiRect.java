package com.huanghuang.rsintegration.client.ui;

/** Lightweight immutable layout rectangle with flex-style split/inset operations. */
public record UiRect(int x, int y, int w, int h) {
    public static final UiRect EMPTY = new UiRect(0, 0, 0, 0);

    public int right() { return x + w; }
    public int bottom() { return y + h; }
    public boolean isEmpty() { return w <= 0 || h <= 0; }

    public boolean contains(double mx, double my) {
        return contains(mx, my, x, y, w, h);
    }

    public static boolean contains(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    public UiRect inset(int pad) { return inset(pad, pad, pad, pad); }
    public UiRect inset(int horizontal, int vertical) { return inset(horizontal, vertical, horizontal, vertical); }
    public UiRect inset(int left, int top, int right, int bottom) {
        return new UiRect(x + left, y + top, Math.max(0, w - left - right), Math.max(0, h - top - bottom));
    }

    public UiRect top(int height) { return new UiRect(x, y, w, Math.max(0, Math.min(h, height))); }
    public UiRect bottom(int height) {
        int clamped = Math.max(0, Math.min(h, height));
        return new UiRect(x, y + h - clamped, w, clamped);
    }
    public UiRect left(int width) { return new UiRect(x, y, Math.max(0, Math.min(w, width)), h); }
    public UiRect right(int width) {
        int clamped = Math.max(0, Math.min(w, width));
        return new UiRect(x + w - clamped, y, clamped, h);
    }

    public UiRect trimTop(int height) {
        int d = Math.max(0, Math.min(h, height));
        return new UiRect(x, y + d, w, h - d);
    }
    public UiRect trimBottom(int height) {
        int d = Math.max(0, Math.min(h, height));
        return new UiRect(x, y, w, h - d);
    }
    public UiRect trimLeft(int width) {
        int d = Math.max(0, Math.min(w, width));
        return new UiRect(x + d, y, w - d, h);
    }
    public UiRect trimRight(int width) {
        int d = Math.max(0, Math.min(w, width));
        return new UiRect(x, y, w - d, h);
    }

    public static UiRect centered(int containerW, int containerH, int width, int height) {
        int rw = Math.max(0, Math.min(width, containerW));
        int rh = Math.max(0, Math.min(height, containerH));
        return new UiRect((containerW - rw) / 2, (containerH - rh) / 2, rw, rh);
    }
}
