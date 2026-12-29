package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.NavTabButton;
import com.huanghuang.rsintegration.client.gui.style.CraftingPanelBounds;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.patchouli.client.PatchouliClientBridge;
import com.huanghuang.rsintegration.util.ModIds;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraftforge.fml.ModList;
import org.lwjgl.glfw.GLFW;

import javax.annotation.Nullable;

/** 工作区和弹窗共用显示变换，Screen 的宽高仍按原版 GUI 单位计算。 */
public abstract class ControlCenterScreen extends Screen implements CraftingPanelBounds {
    protected final CenterConfirmation confirmation = new CenterConfirmation();
    private static boolean expanded;
    private boolean moon, help, lastExpanded;
    private float ratio = 1;
    private int viewportWidth, viewportHeight, panelWidth, panelHeight;
    @Nullable private PlanGraphics canvas;
    @Nullable private CraftingThemeButton theme;

    protected ControlCenterScreen(Component title) { super(title); }

    public final boolean centerMoon() { return moon; }
    public final int canvasWidth() { return moon ? viewportWidth : width; }
    public final int canvasHeight() { return moon ? viewportHeight : height; }
    protected final int centerWidth() { return moon ? panelWidth : ControlCenterChrome.panelWidth(width); }
    protected final int centerHeight() { return moon ? panelHeight : ControlCenterChrome.panelHeight(height); }

    protected abstract void initCenter();
    /** 在缩放弹窗控件之前，按游戏原始坐标绘制预览。 */
    protected void renderUnderlay(GuiGraphics graphics) {}

    protected abstract void renderCenter(GuiGraphics graphics, int mouseX, int mouseY, float partialTick);
    protected abstract Rect2i centerBounds();

    private boolean useCanvas() {
        if (!RenderSystem.isOnRenderThread() || minecraft == null || minecraft.getWindow() == null) return false;
        var w = minecraft.getWindow();
        return w.getWidth() >= 540 && w.getHeight() >= 340;
    }

    static int frameWidth(int width, float scale, boolean wide, boolean jei) {
        if (wide) return width;
        int inset = Math.min(36, Math.max(6, Math.round(width * .03f)));
        // 默认给两侧配方浏览器留出空间，展开时收回。
        if (jei) inset = Math.max(inset, Math.round(100 / scale));
        return Math.min(width, Math.max(510, width - 2 * inset));
    }

    @Override protected final void init() {
        if (theme != null) theme.closeOverlay();
        canvas = null;
        theme = null;
        help = false;
        lastExpanded = expanded;
        moon = useCanvas();
        if (moon) {
            ratio = PlanGraphics.scaleFor(width, height, minecraft.getWindow().getGuiScale());
            viewportWidth = Math.round(width / ratio);
            viewportHeight = Math.round(height / ratio);
            boolean jei = minecraft.player != null && ModList.get() != null && ModList.get().isLoaded(ModIds.JEI);
            panelWidth = frameWidth(viewportWidth, ratio, expanded, jei);
            panelHeight = expanded ? viewportHeight :
                    Math.max(316, viewportHeight - 2 * Math.min(28, Math.round(viewportHeight * .045f)));
            PlanUiConfig.withCenterColors(this::initCenter);
        } else {
            ratio = 1;
            initCenter();
        }
        for (var child : children()) {
            if (child instanceof CraftingThemeButton button) {
                theme = button;
                button.enableCenterPalette();
                break;
            }
        }
        if (moon && theme != null) {
            var nav = ControlCenterChrome.centerHeader((viewportWidth - panelWidth) / 2,
                    (viewportHeight - panelHeight) / 2, panelWidth);
            int y = (viewportHeight - panelHeight) / 2 + 9;
            if (PatchouliClientBridge.isAvailable()) {
                addRenderableWidget(new ControlCenterChrome.FlatButton(nav.returnX() - 28, y, 18, 18,
                        Component.translatable("rsi.center.journal"),
                        b -> PatchouliClientBridge.openJournal()).tool(PlanControlIcon.INFO));
            }
            addRenderableWidget(new ControlCenterChrome.FlatButton(nav.themeX() - 21, y, 18, 18,
                    Component.translatable("rsi.center.shortcuts"), b -> help = !help).tool(PlanControlIcon.HELP));
            addRenderableWidget(new ControlCenterChrome.FlatButton(nav.themeX() + 21, y, 18, 18,
                    Component.translatable(expanded ? "rsi.center.restore" : "rsi.center.expand"),
                    b -> expanded = !expanded)
                    .tool(expanded ? PlanControlIcon.MINIMIZE : PlanControlIcon.EXPAND));
        }
    }

    @Override public final Rect2i panelBounds() {
        Rect2i r = centerBounds();
        if (!moon) return r;
        int x = (int) Math.floor(r.getX() * ratio), y = (int) Math.floor(r.getY() * ratio);
        int right = (int) Math.ceil((r.getX() + r.getWidth()) * ratio);
        int bottom = (int) Math.ceil((r.getY() + r.getHeight()) * ratio);
        return new Rect2i(x, y, Math.min(width, right) - x, Math.min(height, bottom) - y);
    }

    @Override public final void render(GuiGraphics g, int mx, int my, float pt) {
        if (moon != useCanvas() || (moon && expanded != lastExpanded)) rebuildWidgets();
        renderUnderlay(g);
        if (!moon || g.bufferSource() == null) {
            renderCenter(g, confirmation.open() ? -10000 : mx, confirmation.open() ? -10000 : my, pt);
            confirmation.render(g, font, width, height, mx, my);
            return;
        }
        if (canvas == null || !canvas.matches(g, ratio, viewportWidth, viewportHeight)) {
            canvas = new PlanGraphics(g, ratio, viewportWidth, viewportHeight);
            canvas.useSquareCorners();
        }
        int x = canvas.hover(mx, true), y = canvas.hover(my, false);
        PlanUiConfig.withCenterColors(() -> canvas.draw(g, scaled -> {
            boolean blocked = help || confirmation.open();
            renderCenter(scaled, blocked ? -10000 : x, blocked ? -10000 : y, pt);
            if (confirmation.open()) {
                confirmation.render(scaled, font, viewportWidth, viewportHeight, x, y);
                return;
            }
            if (help) drawShortcuts(scaled, font, viewportWidth, viewportHeight, false);
            else if (theme != null && !theme.isWheelOpen()) {
                for (var child : children()) {
                    if (child instanceof ControlCenterChrome.FlatButton b && b.isTool() && b.isMouseOver(x, y)) {
                        scaled.renderTooltip(font, b.getMessage(), x, y);
                        break;
                    }
                }
            }
        }));
    }

    public static void drawShortcuts(GuiGraphics g, Font font,
                                     int viewportWidth, int viewportHeight, boolean monitorOnly) {
        int w = Math.min(232, viewportWidth - 24), h = monitorOnly ? 92 : 128;
        int x = (viewportWidth - w) / 2, y = (viewportHeight - h) / 2;
        g.pose().pushPose();
        g.pose().translate(0, 0, UiDepth.DIALOG);
        g.fill(0, 0, viewportWidth, viewportHeight, 0x84000000);
        PlanSurface.card(g, x, y, w, h, Color.PANEL.value(), Color.ACTIVE_BORDER.value(), false);
        PlanSurface.strong(g, font, Component.translatable("rsi.center.shortcuts").getString(),
                x + 12, y + 10, Color.TEXT.value());
        PlanControlIcon.CLOSE.paint(g, x + w - 14, y + 14, 10, Color.MUTED.value());
        String[] keys = {"1 / 2 / 3", "/", "↑ ↓ / Enter", "RMB", "Esc"};
        int row = 0;
        for (int i = 0; i < keys.length; i++) {
            if (monitorOnly && (i == 2 || i == 3)) continue;
            int ty = y + 32 + row++ * 18;
            String key = i == 3 ? Component.translatable("key.mouse.right").getString() : keys[i];
            String text = Component.translatable("rsi.center.keys." + i).getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, text, w - 32 - font.width(key)),
                    x + 12, ty, Color.TEXT.value(), false);
            g.drawString(font, key, x + w - 12 - font.width(key), ty, Color.ACCENT.value(), false);
        }
        g.pose().popPose();
    }

    public final double centerPointer(double pos, boolean horizontal) {
        return canvas == null ? pos / ratio : canvas.pointer(pos, horizontal);
    }

    @Override public final boolean mouseClicked(double x, double y, int button) {
        if (confirmation.click(centerPointer(x, true), centerPointer(y, false), button)) return true;
        if (help) { help = false; return true; }
        if (theme != null && theme.isWheelOpen()) return theme.mouseClicked(x, y, button);
        return centerMouseClicked(centerPointer(x, true), centerPointer(y, false), button);
    }

    @Override public final boolean mouseScrolled(double x, double y, double delta) {
        return confirmation.open() || help || centerMouseScrolled(centerPointer(x, true), centerPointer(y, false), delta);
    }

    @Override public final boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (theme != null && theme.isWheelOpen()) return theme.wheelMouseDragged(x, y, button);
        return confirmation.open() || help || centerMouseDragged(centerPointer(x, true), centerPointer(y, false), button, dx / ratio, dy / ratio);
    }

    @Override public final boolean mouseReleased(double x, double y, int button) {
        return confirmation.open() || help || centerMouseReleased(centerPointer(x, true), centerPointer(y, false), button);
    }

    @Override public final void mouseMoved(double x, double y) {
        if (!confirmation.open() && !help) centerMouseMoved(centerPointer(x, true), centerPointer(y, false));
    }

    protected final void renderWidgets(GuiGraphics g, int x, int y, float pt) {
        super.render(g, x, y, pt);
    }

    protected boolean centerMouseClicked(double x, double y, int b) { return super.mouseClicked(x, y, b); }
    protected boolean centerMouseDragged(double x, double y, int b, double dx, double dy) { return super.mouseDragged(x, y, b, dx, dy); }
    protected boolean centerMouseReleased(double x, double y, int b) { return super.mouseReleased(x, y, b); }
    protected boolean centerMouseScrolled(double x, double y, double delta) { return super.mouseScrolled(x, y, delta); }
    protected void centerMouseMoved(double x, double y) { super.mouseMoved(x, y); }

    @Override public final boolean keyPressed(int key, int scan, int mods) {
        if (help) { help = false; return true; }
        return confirmation.key(key) || centerKeyPressed(key, scan, mods);
    }

    protected boolean centerKeyPressed(int key, int scan, int mods) {
        if (moon && theme != null && !(getFocused() instanceof EditBox) && !theme.isWheelOpen()) {
            if (key == GLFW.GLFW_KEY_SLASH && (mods & GLFW.GLFW_MOD_SHIFT) != 0) {
                help = true;
                return true;
            }
            if (mods == 0 && key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_3) {
                int pos = key - GLFW.GLFW_KEY_1;
                for (var child : children()) {
                    if (child instanceof NavTabButton tab && pos-- == 0) {
                        if (tab.active && tab.visible) tab.onPress();
                        return true;
                    }
                }
            }
            if (key == GLFW.GLFW_KEY_SLASH && mods == 0) {
                for (var child : children()) {
                    if (child instanceof EditBox box && box.visible && box.active) {
                        setFocused(box);
                        box.setFocused(true);
                        return true;
                    }
                }
            }
        }
        return super.keyPressed(key, scan, mods);
    }
}
