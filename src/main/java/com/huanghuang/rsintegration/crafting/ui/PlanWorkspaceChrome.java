package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.client.gui.style.CraftingThemeDecoration;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.language.I18n;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 固定双栏工业终端外框与按钮，全部使用原版批次绘制并保留明确的命中区域。 */
public final class PlanWorkspaceChrome {
    private record Action(Rect bounds, Runnable callback, Runnable rightClick) {}
    private final Font font;
    private final List<Action> actions = new ArrayList<>();
    private final Map<Rect, Float> fade = new HashMap<>();
    private long lastFrame;
    private float change;

    private float hoverAmount(Rect b, boolean active) {
        if (PlanUiConfig.reduceEffects()) return active ? 1 : 0;
        float was = fade.getOrDefault(b, 0f);
        if (!active && was == 0) return 0;
        float next = active ? Math.min(1, was + change) : Math.max(0, was - change);
        if (next == 0) fade.remove(b); else if (next != was) fade.put(b, next);
        return next;
    }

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

        if (g instanceof PlanGraphics) {
            long now = System.nanoTime();
            change = Math.min(1, (now - lastFrame) / 115_000_000f);
            lastFrame = now;
            if (fade.size() > 64) fade.clear();
        }
        // 全屏背景不叠加主题压暗底色，避免全屏图被双重压暗显得图层偏暗偏低
        if (!fullscreenImage) {
            int scrim = theme.isGlass() ? 0x16060A10
                    : PlanUiDraw.isLight(Color.FRAME.value()) ? 0x42080E16 : 0x5C060A10;
            g.fill(0, 0, screenW, screenH, scrim);
        }
        UiBackgroundRenderer.renderFullscreen(g, UiBackgroundTarget.PLAN, screenW, screenH);

        if (g instanceof PlanGraphics && !windowImage) {
            PlanSurface.frame(g, frame.x(), frame.y(), frame.width(), frame.height(), Color.PANEL.value(), Color.BORDER.value());
            // 保持箱子边框连续，标题和控件共用底板。
            if (theme == CraftingUiTheme.CLASSIC) return;
            Rect bar = layout.sourcesBar();
            int end = bar.height() == 0 ? bar.y() - 4 : bar.y();
            if (!PlanUiConfig.renderingMoonlight() || PlanUiConfig.reduceEffects()) g.fill(bar.x(),
                    inspector.y(), bar.right(), end, Color.BACKGROUND.value());
            else PlanMoonArt.canvas(g, bar.x(), inspector.y(), bar.width(), end - inspector.y());
            // Match the canvas backing under small counts, without obscuring the glass frame.
            if (theme.isGlass()) {
                g.fill(inspector.x(), inspector.y(), inspector.right(), footer.bottom() - 2,
                        PlanUiDraw.withAlpha(Color.PANEL.value(), 0x90));
            }
            int divider = Color.BORDER.value();
            PlanSurface.line(g, header.x(), header.bottom(), header.right(), header.bottom(), divider);
            PlanSurface.line(g, inspector.x(), inspector.y(), inspector.x(), footer.y(), divider);
            PlanSurface.line(g, inspector.x(), footer.y(), footer.right(), footer.y(), divider);
            if (bar.height() > 0) {
                PlanSurface.line(g, bar.x(), bar.y(), bar.right(), bar.y(), divider);
                PlanSurface.line(g, inspector.x(), footer.y(), inspector.x(), bar.bottom(), divider);
            }
            return;
        }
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
        Rect sources = layout.sourcesBar();
        if (sources.height() > 0) {
            g.fill(sources.x(), sources.y(), sources.right(), sources.bottom(), footerFill);
            g.fill(sources.x(), sources.y(), sources.right(), sources.y() + 1, Color.BORDER.value());
        }
        g.fill(footer.x(), footer.y(), footer.right(), footer.bottom(), footerFill);
        g.fill(footer.x(), footer.y(), footer.right(), footer.y() + 1, Color.BORDER.value());

        if (theme.isGlass()) {
            PlanUiDraw.glassSpecular(g, frame.x(), frame.y(), frame.width(), frame.height(), theme.isLightGlass(), false);
        }
        CraftingThemeDecoration.frame(g, frame.x(), frame.y(), frame.width(), frame.height(), theme);
    }

    public static void panel(GuiGraphics g, Rect bounds, Color fill, Color border) {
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
        if (!selected && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            PlanSurface.nativeButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), hover, enabled);
            String labelText = fit(label, bounds.width() - 6);
            g.drawString(font, labelText, bounds.x() + (bounds.width() - font.width(labelText)) / 2,
                    PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), enabled ? 0xFFFFFFFF : 0xFFA0A0A0, true);
            if (enabled) actions.add(new Action(bounds, callback, rightClick));
            return;
        }
        int fill = selected ? Color.SELECTED.value() : hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = selected || hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        if (g instanceof PlanGraphics) {
            float t = hoverAmount(bounds, hover);
            fill = PlanUiDraw.blend((selected ? Color.SELECTED : Color.BUTTON).value(), Color.HOVER.value(), t);
            border = PlanUiDraw.blend((selected ? Color.ACTIVE_BORDER : Color.BORDER).value(), Color.ACCENT.value(), t);
        }
        PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill, border, selected);
        String visible = fit(label, bounds.width() - 6);
        int textColor = (!enabled ? Color.DISABLED : selected ? Color.ACCENT : Color.TEXT).value();
        g.drawString(font, visible, bounds.x() + (bounds.width() - font.width(visible)) / 2,
                PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), textColor, false);
        if (enabled) actions.add(new Action(bounds, callback, rightClick));
    }

    public void iconChip(GuiGraphics g, Rect b, PlanControlIcon icon, String label, boolean selected,
                         boolean enabled, int mx, int my, Runnable left, Runnable right) {
        if (!(g instanceof PlanGraphics)) {
            button(g, b, label, selected, enabled, mx, my, left, right);
            return;
        }
        float t = hoverAmount(b, enabled && b.contains(mx, my));
        int fill = PlanUiDraw.blend((selected ? Color.SELECTED : Color.BUTTON).value(), Color.HOVER.value(), t);
        int edge = PlanUiDraw.blend(selected ? Color.ACTIVE_BORDER.value() : Color.BORDER.value(), Color.ACCENT.value(), t);
        boolean nativeAction = !selected && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (nativeAction) PlanSurface.nativeButton(g, b.x(), b.y(), b.width(), b.height(), enabled && b.contains(mx, my), enabled);
        else PlanSurface.button(g, b.x(), b.y(), b.width(), b.height(), fill, edge);
        int ink = nativeAction ? (enabled ? 0xFFFFFFFF : 0xFFA0A0A0) : (enabled ? Color.TEXT : Color.DISABLED).value();
        String visible = fit(label, b.width() - 7);
        int x = b.x() + (b.width() - font.width(visible)) / 2;
        if (font.width(label) + 21 <= b.width()) {
            icon.paint(g, x - 6, b.y() + b.height() / 2, 9, selected ? Color.ACCENT.value() : ink);
            x += 7;
        }
        g.drawString(font, visible, x, PlanUiDraw.textCenterY(font, b.y(), b.height()), ink, nativeAction);
        if (enabled) registerHit(b, left, right);
    }

    public void pillButton(GuiGraphics g, Rect bounds, String label, Color dotColor, boolean emphasized,
                           int mouseX, int mouseY, Runnable callback) {
        boolean hover = bounds.contains(mouseX, mouseY);
        int fill = hover ? Color.HOVER.value() : Color.BUTTON.value();
        int border = emphasized ? dotColor.value() : hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
        boolean nativeAction = CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (nativeAction) PlanSurface.nativeButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), hover, true);
        else PlanUiDraw.bevelButton(g, bounds.x(), bounds.y(), bounds.width(), bounds.height(), fill, border, false);
        String visible = fit(label, Math.max(8, bounds.width() - 16));
        int contentW = 4 + 4 + font.width(visible);
        int startX = bounds.x() + Math.max(4, (bounds.width() - contentW) / 2);
        int dotY = bounds.y() + (bounds.height() - 4) / 2;
        g.fill(startX, dotY, startX + 4, dotY + 4, dotColor.value());
        if (nativeAction) g.drawString(font, visible, startX + 8,
                PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), 0xFFFFFFFF, true);
        else label(g, visible, startX + 8, PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()),
                Math.max(8, bounds.right() - (startX + 8) - 3), emphasized ? dotColor : Color.TEXT);
        actions.add(new Action(bounds, callback, null));
    }

    /** 预览和控制中心共用物品栏样式的页签，返回内容中心位置。 */
    public static int classicTabFace(GuiGraphics g, int x, int y, int width, int height,
                                     boolean active, boolean hover) {
        int left = x, top = y + (active ? 0 : 2), right = x + width - 1, bottom = y + height;
        int face = active ? 0xFFC6C6C6 : hover ? 0xFFBBBBBB : 0xFF999999;
        g.fill(left + 1, top, right - 1, bottom, 0xFF000000);
        g.fill(left, top + 1, right, bottom, 0xFF000000);
        g.fill(left + 1, top + 1, right - 1, bottom, 0xFFFFFFFF);
        g.fill(left + 2, top + 2, right - 1, bottom, 0xFF555555);
        g.fill(left + 2, top + 2, right - 2, bottom, face);
        if (!active) g.fill(left, bottom - 1, right, bottom, 0xFF373737);
        return top + (bottom - top) / 2;
    }

    public void classicTab(GuiGraphics g, Rect r, String label, boolean active, boolean hover) {
        int mid = classicTabFace(g, r.x(), r.y(), r.width(), r.height(), active, hover);
        String display = fit(label, r.width() - 7);
        g.drawString(font, display, r.x() + (r.width() - 1 - font.width(display)) / 2,
                mid - font.lineHeight / 2 + 1, active || hover ? 0xFF202020 : 0xFF303030, false);
    }

    public void segmentedTab(GuiGraphics g, Rect bounds, String label, boolean selected,
                             int mouseX, int mouseY, Runnable callback) {
        boolean hover = bounds.contains(mouseX, mouseY);
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            classicTab(g, bounds, label, selected, hover);
            actions.add(new Action(bounds, callback, null));
            return;
        }
        if (g instanceof PlanGraphics) {
            if (selected || hover) PlanSurface.button(g, bounds.x() + 2, bounds.y() + 2, bounds.width() - 4, bounds.height() - 4,
                    selected ? Color.SELECTED.value() : Color.HOVER.value(), selected ? Color.ACTIVE_BORDER.value() : 0);
            String visible = fit(label, bounds.width() - 9);
            int ink = (selected ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
            int left = bounds.x() + (bounds.width() - font.width(visible)) / 2;
            if (bounds.width() >= 61 && bounds.width() >= font.width(visible) + 25) {
                PlanControlIcon icon = label.equals(I18n.get("rsi.plan.workspace.tree"))
                        ? PlanControlIcon.TREE : label.equals(I18n.get("rsi.plan.workspace.embers"))
                        ? PlanControlIcon.FIRE : PlanControlIcon.LIST;
                left -= 7;
                icon.paint(g, left + 5, bounds.y() + bounds.height() / 2, 10, ink);
                left += 14;
            }
            PlanSurface.strong(g, font, visible, left, PlanUiDraw.textCenterY(font, bounds.y(), bounds.height()), ink);
            actions.add(new Action(bounds, callback, null));
            return;
        }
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
