package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.CraftingThemeDecoration;
import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.client.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundRenderer;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTarget;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.ArrayList;
import java.util.List;

/** 固定双栏工业终端外框与按钮，全部使用原版批次绘制并保留明确的命中区域。 */
public final class PlanWorkspaceChrome {
    private record Action(Rect bounds, Runnable callback, Runnable rightClick) {}
    private final Font font;
    private final List<Action> actions = new ArrayList<>();

    public PlanWorkspaceChrome(Font font) { this.font = font; }
    public void resetActions() { actions.clear(); }

    public void begin(GuiGraphics g, PlanWorkspaceLayout layout) {
        actions.clear();
        CraftingUiTheme theme = CraftingUiTheme.current(CraftingUiTheme.Scope.TREE);
        Rect frame = layout.frame();
        Rect header = layout.header();
        Rect inspector = layout.inspector();
        Rect footer = layout.footer();

        int screenW = frame.right() + frame.x();
        int screenH = frame.bottom() + frame.y();
        boolean fullscreenImage = UiBackgroundRenderer.hasFullscreenBackground(UiBackgroundTarget.PLAN);
        boolean windowImage = UiBackgroundRenderer.hasWindowBackground(UiBackgroundTarget.PLAN);

        // 全屏背景不叠加主题压暗底色，避免全屏图被双重压暗显得图层偏暗偏低
        if (!fullscreenImage) {
            int scrim = theme.isGlass() ? 0x16060A10
                    : PlanUiDraw.isLight(Color.FRAME.value()) ? 0x42080E16 : 0x5C060A10;
            g.fill(0, 0, screenW, screenH, scrim);
        }
        UiBackgroundRenderer.renderFullscreen(g, UiBackgroundTarget.PLAN, screenW, screenH);

        int frameFill = windowImage && !theme.isGlass()
                ? PlanUiDraw.withAlpha(Color.FRAME.value(), 0x58)
                : Color.FRAME.value();
        if (!theme.isGlass()) {
            PlanUiDraw.dropShadow(g, frame.x(), frame.y(), frame.width(), frame.height(), 3);
            g.drawManaged(() -> PlanUiDraw.framed(g, frame.x(), frame.y(), frame.width(), frame.height(),
                    2, frameFill, Color.NODE_BORDER.value()));
            int hi = PlanUiDraw.isLight(Color.FRAME.value()) ? 0x70FFFFFF : 0x16FFFFFF;
            int lo = PlanUiDraw.isLight(Color.FRAME.value()) ? 0x26000000 : 0x50000000;
            g.fill(frame.x() + 1, frame.y() + 1, frame.right() - 1, frame.y() + 2, hi);
            g.fill(frame.x() + 1, frame.bottom() - 2, frame.right() - 1, frame.bottom() - 1, lo);
        } else {
            PlanUiDraw.dropShadow(g, frame.x(), frame.y(), frame.width(), frame.height(), 2);
            panel(g, frame, Color.FRAME, Color.NODE_BORDER);
        }

        UiBackgroundRenderer.renderFrame(g, UiBackgroundTarget.PLAN, frame.x() + 1, frame.y() + 1,
                Math.max(0, frame.width() - 2), Math.max(0, frame.height() - 2));

        // 单行顶栏底板 + 底分割线
        int headerFill = windowImage && !theme.isGlass()
                ? PlanUiDraw.withAlpha(Color.HEADER.value(), 0x8C)
                : Color.HEADER.value();
        g.fill(header.x(), header.y(), header.right(), header.bottom(), headerFill);
        g.fill(header.x(), header.bottom(), header.right(), header.bottom() + 1, Color.BORDER.value());

        // 右侧固定宽操作/详情栏底板 + 左分割线
        int inspectorFill = windowImage && !theme.isGlass()
                ? PlanUiDraw.withAlpha(Color.PANEL.value(), 0x82)
                : Color.PANEL.value();
        g.fill(inspector.x(), inspector.y(), inspector.right(), inspector.bottom(), inspectorFill);
        g.fill(inspector.x() - 1, inspector.y(), inspector.x(), inspector.bottom(), Color.BORDER.value());

        // 右下锚定执行区底板 + 顶分割线
        int baseFooter = theme.isGlass() ? Color.HEADER.value()
                : PlanUiDraw.darken(Color.PANEL.value(), PlanUiDraw.isLight(Color.PANEL.value()) ? 0.04f : 0.14f);
        int footerFill = windowImage && !theme.isGlass() ? PlanUiDraw.withAlpha(baseFooter, 0x94) : baseFooter;
        g.fill(footer.x(), footer.y(), footer.right(), footer.bottom(), footerFill);
        g.fill(footer.x(), footer.y(), footer.right(), footer.y() + 1, Color.BORDER.value());

        if (theme.isGlass()) {
            PlanUiDraw.glassSpecular(g, frame.x(), frame.y(), frame.width(), frame.height(), theme.isLightGlass(), false);
        }
        CraftingThemeDecoration.frame(g, frame.x(), frame.y(), frame.width(), frame.height(), theme);
    }

    public static void panel(GuiGraphics g, Rect bounds, Color fill, Color border) {
        if (CraftingUiTheme.current(CraftingUiTheme.Scope.TREE).usesVanillaEdges()) {
            CraftingUiStyle.raised(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill.value(), border.value(),
                    0xFFFFFFFF, Color.BACKGROUND.value());
            return;
        }
        g.drawManaged(() -> PlanUiDraw.framed(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(),
                2, fill.value(), border.value()));
    }

    public void button(GuiGraphics g, Rect bounds, String label, boolean selected, boolean enabled,
                       int mouseX, int mouseY, Runnable callback) {
        button(g, bounds, label, selected, enabled, mouseX, mouseY, callback, null);
    }

    public void button(GuiGraphics g, Rect bounds, String label, boolean selected, boolean enabled,
                       int mouseX, int mouseY, Runnable callback, Runnable rightClick) {
        boolean hover = enabled && bounds.contains(mouseX, mouseY);
        int fill = selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = selected || hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill, border, selected);
        String visible = fit(label, bounds.width() - 6);
        int textColor = (!enabled ? Color.DISABLED : selected ? Color.ACCENT : Color.TEXT).value();
        g.drawString(font, visible, bounds.x() + (bounds.width() - font.width(visible)) / 2,
                PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), textColor, false);
        if (enabled) actions.add(new Action(bounds, callback, rightClick));
    }

    public void pillButton(GuiGraphics g, Rect bounds, String label, Color dotColor, boolean emphasized,
                           int mouseX, int mouseY, Runnable callback) {
        boolean hover = bounds.contains(mouseX, mouseY);
        int fill = hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = emphasized ? dotColor.value() : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill, border, false);
        String visible = fit(label, Math.max(8, bounds.width() - 16));
        int contentW = 4 + 4 + font.width(visible);
        int startX = bounds.x() + Math.max(4, (bounds.width() - contentW) / 2);
        int dotY = bounds.y() + (bounds.height() - 4) / 2;
        g.fill(startX, dotY, startX + 4, dotY + 4, dotColor.value());
        label(g, visible, startX + 8, PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()),
                Math.max(8, bounds.right() - (startX + 8) - 3), emphasized ? dotColor : Color.TEXT);
        actions.add(new Action(bounds, callback, null));
    }

    public void segmentedTab(GuiGraphics g, Rect bounds, String label, boolean selected,
                             int mouseX, int mouseY, Runnable callback) {
        boolean hover = bounds.contains(mouseX, mouseY);
        if (selected) {
            // 选中态微凸页签 + 底部强调线，与外侧凹槽清晰区分不重影
            PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(),
                    Color.SELECTED.value(), Color.ACTIVE_BORDER.value(), false);
            g.fill(bounds.x() + 2, bounds.bottom() - 2, bounds.right() - 2, bounds.bottom() - 1, Color.ACCENT.value());
        } else if (hover) {
            g.fill(bounds.x(), bounds.y(), bounds.right(), bounds.bottom(),
                    PlanUiDraw.withAlpha(Color.HOVER.value(), 0xB8));
        }
        String visible = fit(label, bounds.width() - 6);
        int textColor = (selected ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
        g.drawString(font, visible, bounds.x() + (bounds.width() - font.width(visible)) / 2,
                PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), textColor, false);
        actions.add(new Action(bounds, callback, null));
    }

    public void registerHit(Rect bounds, Runnable leftClick, Runnable rightClick) {
        actions.add(new Action(bounds, leftClick, rightClick));
    }

    public void label(GuiGraphics g, String value, int x, int y, int width, Color color) {
        label(g, value, x, y, width, color.value());
    }

    public void label(GuiGraphics g, String value, int x, int y, int width, int argb) {
        String visible = fit(value, width);
        CraftingUiTheme theme = CraftingUiTheme.current(CraftingUiTheme.Scope.TREE);
        g.drawString(font, visible, x, y, argb, theme.isDarkGlass());
    }

    public boolean click(double x, double y, int button) {
        if (button != 0 && button != 1) return false;
        List<Action> snapshot = List.copyOf(actions);
        for (int index = snapshot.size() - 1; index >= 0; index--) {
            Action action = snapshot.get(index);
            if (action.bounds().contains(x, y)) {
                if (button == 0 && action.callback() != null) {
                    action.callback().run();
                    return true;
                }
                if (button == 1 && action.rightClick() != null) {
                    action.rightClick().run();
                    return true;
                }
            }
        }
        return false;
    }

    public String fit(String text, int width) {
        return fitText(font, text, width);
    }

    public static String fitText(Font font, String text, int width) {
        if (width <= 0 || text == null) return "";
        return font.width(text) <= width ? text
                : font.plainSubstrByWidth(text, Math.max(0, width - font.width("…"))) + "…";
    }
}
