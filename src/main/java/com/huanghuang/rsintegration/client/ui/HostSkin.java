package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.gui.GuiGraphics;

/** Additions outside a container use its pixel grid without drawing over the host. */
public final class HostSkin {
    private HostSkin() {}

    public static void frame(GuiGraphics g, int x, int y, int w, int h) {
        if (!CraftingUiTheme.current().usesVanillaEdges()) {
            PlanSurface.frame(g, x, y, w, h, Color.PANEL.value(), Color.BORDER.value());
            return;
        }
        PlanSurface.pixelFrame(g, x, y, w, h, Color.PANEL.value());
    }

    public static void slot(GuiGraphics g, int x, int y) {
        if (CraftingUiTheme.current().usesVanillaEdges()) {
            g.fill(x, y, x + 18, y + 18, 0xFFFFFFFF);
            g.fill(x, y, x + 17, y + 17, 0xFF373737);
            g.fill(x + 1, y + 1, x + 17, y + 17, 0xFF8B8B8B);
        } else {
            PlanSurface.button(g, x, y, 18, 18, Color.BACKGROUND.value(), Color.BORDER.value());
        }
    }

    public static void button(GuiGraphics g, int x, int y, int w, int h, boolean hover, boolean enabled) {
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            PlanSurface.nativeButton(g, x, y, w, h, hover, enabled);
            return;
        }
        boolean hot = hover && enabled;
        if (!CraftingUiTheme.current().usesVanillaEdges()) {
            PlanSurface.button(g, x, y, w, h, (hot ? Color.HOVER : Color.SURFACE).value(),
                    (hot ? Color.ACCENT : Color.BORDER).value());
            return;
        }
        int r = x + w, b = y + h;
        g.fill(x, y, r, b, hot ? 0xFFFFFFFF : 0xFF151515);
        g.fill(x + 1, y + 1, r - 1, b - 1, enabled ? 0xFF363636 : 0xFF555555);
        g.fill(x + 1, y + 1, r - 2, b - 2, enabled ? 0xFFB6B6B6 : 0xFF787878);
        g.fill(x + 2, y + 2, r - 2, b - 2, !enabled ? 0xFF515151 : hot ? 0xFF727890 : 0xFF626262);
    }

    public static int buttonText(boolean enabled) {
        if (CraftingUiTheme.current().usesVanillaEdges()) return enabled ? 0xFFFFFFFF : 0xFFAFAFAF;
        return (enabled ? Color.TEXT : Color.DISABLED).value();
    }
}
