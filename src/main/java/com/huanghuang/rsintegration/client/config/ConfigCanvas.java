package com.huanghuang.rsintegration.client.config;

import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Keep widget bounds, scroll clipping and input in the same coordinate space. */
abstract class ConfigCanvas extends Screen {
    private float ratio;
    private PlanGraphics layer;
    int logicalWidth, logicalHeight;

    ConfigCanvas(Component title) { super(title); }

    @Override protected final void init() {
        ratio = PlanGraphics.scaleFor(width, height, minecraft.getWindow().getGuiScale());
        logicalWidth = Math.round(width / ratio);
        logicalHeight = Math.round(height / ratio);
        layout();
    }

    abstract void layout();
    abstract void paint(GuiGraphics g, int x, int y, float tick);

    @Override public final void render(GuiGraphics source, int x, int y, float tick) {
        renderBackground(source);
        if (layer == null || !layer.matches(source, ratio, logicalWidth, logicalHeight))
            layer = new PlanGraphics(source, ratio, logicalWidth, logicalHeight);
        layer.draw(source, g -> paint(g, layer.hover(x, true), layer.hover(y, false), tick));
    }

    final void widgets(GuiGraphics g, int x, int y, float tick) {
        super.render(g, x, y, tick);
    }

    private double map(double p, boolean horizontal) {
        var w = minecraft.getWindow();
        return PlanGraphics.mapMouse(p, horizontal ? w.getWidth() : w.getHeight(),
                horizontal ? width : height, w.getGuiScale(), ratio);
    }

    @Override public boolean mouseClicked(double x, double y, int b) {
        return super.mouseClicked(map(x, true), map(y, false), b);
    }
    @Override public boolean mouseDragged(double x, double y, int b, double dx, double dy) {
        return super.mouseDragged(map(x, true), map(y, false), b, map(dx, true), map(dy, false));
    }
    @Override public boolean mouseReleased(double x, double y, int b) {
        return super.mouseReleased(map(x, true), map(y, false), b);
    }
    @Override public boolean mouseScrolled(double x, double y, double amount) {
        return super.mouseScrolled(map(x, true), map(y, false), amount);
    }
    @Override public void mouseMoved(double x, double y) {
        super.mouseMoved(map(x, true), map(y, false));
    }
    @Override public boolean isPauseScreen() { return false; }
}
