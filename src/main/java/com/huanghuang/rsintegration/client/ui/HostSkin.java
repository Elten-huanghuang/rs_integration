package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.gui.GuiGraphics;

/** 容器附加控件固定使用原版贴图，跟随资源包，不跟随规划页主题。 */
public final class HostSkin {
    public static final int ICON_SHADOW = 0xFF3F3F3F;
    public static final int ACTIVE_ICON = 0xFF55FF55;

    private HostSkin() {}

    public static void frame(GuiGraphics g, int x, int y, int w, int h) {
        PlanSurface.nativeFrame(g, x, y, w, h);
    }

    public static void slot(GuiGraphics g, int x, int y) {
        PlanSurface.nativeSlot(g, x, y);
    }

    public static void highlightSlot(GuiGraphics g, int x, int y) {
        g.fill(x + 1, y + 1, x + 17, y + 17, UiDepth.ABOVE_ITEMS, 0x80FFFFFF);
    }

    public static void button(GuiGraphics g, int x, int y, int w, int h, boolean hover, boolean enabled) {
        PlanSurface.nativeButton(g, x, y, w, h, hover, enabled);
    }

    public static int buttonText(boolean enabled) {
        return enabled ? 0xFFFFFFFF : 0xFFA0A0A0;
    }
}
