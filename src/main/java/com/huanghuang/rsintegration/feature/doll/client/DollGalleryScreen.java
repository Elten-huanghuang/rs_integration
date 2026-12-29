package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.function.BooleanSupplier;

/** 玩偶称号和图鉴共用坐标、鼠标拖拽和列表交互，保持各自的皮肤、尺寸策略与内容。 */
abstract class DollGalleryScreen extends Screen {
    static final int W = 556, H = 356, PAD = 11;
    static final int LIST_W = 327;
    static final int GALLERY_X = 347, GALLERY_W = W - PAD - GALLERY_X;

    protected ListScrollBar bar;
    protected PlanGraphics canvas;
    protected int left, top, vw, vh;
    protected float scale, yaw;
    protected boolean dragging;
    private final boolean arrowScrollAtEdges;
    private ListScrollState listScroll;
    private AbstractWidget[] listRows;
    private UiRect listBounds;
    private Runnable bindList;

    protected DollGalleryScreen(Component title, float initialYaw, boolean arrowScrollAtEdges) {
        super(title);
        this.yaw = initialYaw;
        this.arrowScrollAtEdges = arrowScrollAtEdges;
    }

    protected static Component common(String key, Object... args) {
        return Component.translatable(DollTitle.KEY + key, args);
    }

    protected final void initViewport() {
        scale = Math.min(preferredScale(), Math.min(width / (W + 10f), height / (H + 10f)));
        vw = (int) (width / scale);
        vh = (int) (height / scale);
        left = (vw - W) / 2;
        top = (vh - H) / 2;
        dragging = false;
    }

    protected float preferredScale() {
        return PlanGraphics.scaleFor(width, height, minecraft.getWindow().getGuiScale());
    }

    protected final void initListScroll(ListScrollState scroll, AbstractWidget[] rows, int listY,
                                        int rowHeight, int stride, Runnable bind) {
        listScroll = scroll;
        listRows = rows;
        listBounds = new UiRect(PAD, listY, LIST_W, rows.length * stride);
        bindList = bind;
        int barWidth = ScrollBarStyle.COMPACT_WIDTH;
        bar = addRenderableWidget(new ListScrollBar(left + PAD + LIST_W - barWidth, top + listY, barWidth,
                (rows.length - 1) * stride + rowHeight, scroll, bind));
    }

    protected boolean listKeyboardActive() { return true; }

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
                boolean primary = label == CommonComponents.GUI_DONE && primaryDoneButton();
                int fill = primary ? Color.PRIMARY.value() : chosen ? Color.SELECTED.value()
                        : hot ? Color.HOVER.value() : Color.BUTTON.value();
                int edge = hot ? Color.TEXT.value() : chosen || primary ? Color.ACCENT.value() : Color.BORDER.value();
                drawControlSurface(g, getX(), getY(), w, h, fill, edge, chosen);
                int ink = primary ? primaryTextColor(fill) : chosen ? Color.ACCENT.value() : Color.TEXT.value();
                g.drawString(font, label, getX() + (w - font.width(label)) / 2,
                        getY() + (h - font.lineHeight) / 2, ink, false);
            }
        });
    }

    protected boolean primaryDoneButton() { return CraftingUiTheme.current() != CraftingUiTheme.CLASSIC; }

    protected int primaryTextColor(int fill) { return PlanUiConfig.primaryText(); }

    protected void drawControlSurface(GuiGraphics g, int x, int y, int w, int h, int fill, int edge, boolean chosen) {
        PlanSurface.button(g, x, y, w, h, fill, edge);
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
        dragging = button == 0 && UiRect.contains(mx - left, my - top, GALLERY_X, galleryY(), GALLERY_W, galleryH());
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

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        double mx = map(x, true) - left, my = map(y, false) - top;
        if (listBounds != null && listBounds.contains(mx, my)) {
            listScroll.scroll(-(int) Math.signum(delta));
            bindList.run();
            return true;
        }
        return super.mouseScrolled(mx + left, my + top, delta);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (listKeyboardActive() && listRows != null) {
            int step = listKeyStep(key, listRows.length,
                    getFocused() == listRows[0], getFocused() == listRows[listRows.length - 1], arrowScrollAtEdges);
            if (step != 0) {
                int previous = listScroll.offset();
                listScroll.scroll(step);
                if (previous != listScroll.offset()) {
                    bindList.run();
                    return true;
                }
            }
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    static int listKeyStep(int key, int rows, boolean firstFocused, boolean lastFocused, boolean arrowScrollAtEdges) {
        return switch (key) {
            case GLFW.GLFW_KEY_PAGE_UP -> -rows;
            case GLFW.GLFW_KEY_PAGE_DOWN -> rows;
            case GLFW.GLFW_KEY_UP -> arrowScrollAtEdges && firstFocused ? -1 : 0;
            case GLFW.GLFW_KEY_DOWN -> arrowScrollAtEdges && lastFocused ? 1 : 0;
            default -> 0;
        };
    }
}
