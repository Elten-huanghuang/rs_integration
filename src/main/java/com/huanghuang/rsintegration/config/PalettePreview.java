package com.huanghuang.rsintegration.config;

/** Visible only on the rendering thread during an explicit preview callback. */
final class PalettePreview {
    private static final ThreadLocal<PalettePreview> CURRENT = new ThreadLocal<>();
    private final int[] colors;
    private final int offset;

    PalettePreview(int[] colors, int offset) {
        this.colors = colors;
        this.offset = offset;
    }

    static boolean active() { return CURRENT.get() != null; }
    static int shared(int i) { return CURRENT.get().colors[i]; }
    static int plan(int i) {
        PalettePreview p = CURRENT.get();
        return p.colors[p.offset + i];
    }

    void render(Runnable draw) {
        PalettePreview before = CURRENT.get();
        CURRENT.set(this);
        try {
            draw.run();
        } finally {
            if (before == null) CURRENT.remove();
            else CURRENT.set(before);
        }
    }
}
