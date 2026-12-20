package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;

/** Keep the container slot grid and all mouse gestures in the same coordinate space. */
public final class ResonanceCanvas {
    private float scale = 1;
    private int width, height;
    private PlanGraphics canvas;

    public void resize(int w, int h, int panelWidth, int panelHeight) {
        double gui = Minecraft.getInstance().getWindow().getGuiScale();
        double desired = gui <= 1 ? 1.8 : 2.1 + (gui - 2) * .4;
        scale = (float) Math.min(desired / gui, Math.min(w / (panelWidth + 16d), h / (panelHeight + 16d)));
        width = Math.round(w / scale);
        height = Math.round(h / scale);
        canvas = null;
    }

    public int width() { return width; }
    public int height() { return height; }
    public float scale() { return scale; }
    public double x(double x) { return canvas == null ? x / scale : canvas.pointer(x, true); }
    public double y(double y) { return canvas == null ? y / scale : canvas.pointer(y, false); }

    public PlanGraphics graphics(GuiGraphics source) {
        if (canvas == null || !canvas.matches(source, scale, width, height)) {
            canvas = new PlanGraphics(source, scale, width, height);
        }
        return canvas;
    }
}
