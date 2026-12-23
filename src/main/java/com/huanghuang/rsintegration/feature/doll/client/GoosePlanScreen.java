package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

/** Shared PlanSurface viewport, themed controls, and 3D gallery drag base for Goose UI screens. */
abstract class GoosePlanScreen extends Screen {
    static final int W = 556, H = 356, PAD = 11;
    static final int LIST_W = 327;
    static final int GALLERY_X = 347, GALLERY_W = W - PAD - GALLERY_X;

    protected ListScrollBar bar;
    protected PlanGraphics canvas;
    protected int left, top, vw, vh;
    protected float scale, yaw;
    protected boolean dragging;

    protected GoosePlanScreen(Component title, float initialYaw) {
        super(title);
        this.yaw = initialYaw;
    }

    protected static Component common(String key, Object... args) {
        return Component.translatable(DollTitle.KEY + key, args);
    }

    protected final void initViewport() {
        var window = minecraft.getWindow();
        scale = Math.min(PlanGraphics.scaleFor(width, height, window.getGuiScale()),
                Math.min(width / (W + 10f), height / (H + 10f)));
        vw = (int) (width / scale);
        vh = (int) (height / scale);
        left = (vw - W) / 2;
        top = (vh - H) / 2;
        dragging = false;
    }

    protected abstract int galleryY();

    protected abstract int galleryH();

    protected void beforeRender() {}

    protected abstract void drawPanel(GuiGraphics g, int mx, int my, float partial);

    protected final void drawFrameShell(GuiGraphics g) {
        int rim = PlanSurface.frameInset();
        g.fill(0, 0, vw + 1, vh + 1, Color.SHADOW.value());
        PlanSurface.frame(g, left, top, W, H, Color.FRAME.value(), Color.NODE_BORDER.value());
        PlanSurface.strong(g, font, title.getString(), left + PAD, top + 11, Color.TEXT.value());
        PlanSurface.line(g, left + rim, top + 30, left + W - rim, top + 30, Color.BORDER.value());
        PlanSurface.line(g, left + rim, top + H - 27, left + W - rim, top + H - 27, Color.BORDER.value());
    }

    protected final void renderWidgets(GuiGraphics g, int mx, int my, float partial) {
        super.render(g, mx, my, partial);
    }

    protected final void right(GuiGraphics g, Component message, int end, int y, int color) {
        g.drawString(font, message, end - font.width(message), y, color, false);
    }

    protected final Button button(int x, int y, int w, int h, Component label, Runnable press, BooleanSupplier selected) {
        return addRenderableWidget(new Button(left + x, top + y, w, h, label, b -> press.run(), n -> n.get()) {
            @Override
            protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
                boolean hot = WidgetHighlight.visible(this);
                boolean chosen = selected != null && selected.getAsBoolean();
                boolean primary = label == CommonComponents.GUI_DONE && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC;
                int fill = primary ? Color.PRIMARY.value() : chosen ? Color.SELECTED.value()
                        : hot ? Color.HOVER.value() : Color.BUTTON.value();
                int edge = hot ? Color.TEXT.value() : chosen || primary ? Color.ACCENT.value() : Color.BORDER.value();
                PlanSurface.button(g, getX(), getY(), w, h, fill, edge);
                int ink = primary ? PlanUiConfig.primaryText() : chosen ? Color.ACCENT.value() : Color.TEXT.value();
                g.drawString(font, label, getX() + (w - font.width(label)) / 2,
                        getY() + (h - font.lineHeight) / 2, ink, false);
            }
        });
    }

    protected final double map(double pos, boolean horizontal) {
        var w = minecraft.getWindow();
        return PlanGraphics.mapMouse(pos, horizontal ? w.getWidth() : w.getHeight(),
                horizontal ? width : height, w.getGuiScale(), scale);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        beforeRender();
        if (canvas == null || !canvas.matches(g, scale, vw, vh)) canvas = new PlanGraphics(g, scale, vw, vh);
        int mx = canvas.hover(mouseX, true), my = canvas.hover(mouseY, false);
        CraftingUiTheme.withScope(null, () -> canvas.draw(g, ui -> drawPanel(ui, mx, my, partial)));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        double mx = map(x, true), my = map(y, false);
        if (super.mouseClicked(mx, my, button)) return true;
        dragging = button == 0 && mx >= left + GALLERY_X && mx < left + GALLERY_X + GALLERY_W
                && my >= top + galleryY() && my < top + galleryY() + galleryH();
        return dragging;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging && button == 0) {
            yaw = (float) ((yaw + map(dx, true) * 1.4) % 360);
            return true;
        }
        return super.mouseDragged(map(x, true), map(y, false), button, map(dx, true), map(dy, false));
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        boolean drag = dragging;
        dragging = false;
        boolean released = super.mouseReleased(map(x, true), map(y, false), button);
        if (button == 0 && bar != null) bar.mouseReleased(map(x, true), map(y, false), button);
        return released || drag;
    }
}
