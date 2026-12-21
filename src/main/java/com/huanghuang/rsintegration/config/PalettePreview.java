package com.huanghuang.rsintegration.config;

/** 仅在渲染线程执行预览回调时生效。 */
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
