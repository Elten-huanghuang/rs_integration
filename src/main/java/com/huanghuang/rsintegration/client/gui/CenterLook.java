package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.crafting.ui.ClassicCheckbox;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanMoonArt;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

/** 独立页和嵌入页共用的主题外框。 */
final class CenterLook {
    private CenterLook() {}

    static void backdrop(GuiGraphics g, int sw, int sh, UiBackgroundTarget target) {
        g.fill(0, 0, sw, sh, 0x6c000000);
        UiBackgroundRenderer.renderFullscreen(g, target, sw, sh);
    }

    static void frame(GuiGraphics g, int x, int y, int w, int h,
                      int header, int footer, UiBackgroundTarget target) {
        boolean custom = UiBackgroundRenderer.hasWindowBackground(target);
        PlanSurface.frame(g, x, y, w, h, custom ? PlanUiDraw.withAlpha(Color.HEADER.value(), 0x9a) : Color.HEADER.value(), 0);
        int inset = !custom && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC
                && !(g instanceof PlanGraphics pg && pg.squareCorners()) ? 3 : 1;
        int top = y + header, bottom = y + h - footer;
        if (!custom && PlanUiConfig.renderingMoonlight() && !PlanUiConfig.reduceEffects()) {
            PlanMoonArt.canvas(g, x + 1, top, w - 2, bottom - top);
        } else if (custom) {
            UiBackgroundRenderer.renderFrame(g, target, x + 1, y + 1, w - 2, h - 2);
        } else {
            g.fill(x + inset, top, x + w - inset, bottom, Color.BACKGROUND.value());
        }
        PlanSurface.line(g, x + inset, top, x + w - inset, top, Color.BORDER.value());
        PlanSurface.line(g, x + inset, bottom, x + w - inset, bottom, Color.BORDER.value());
        if (inset == 1) PlanSurface.frame(g, x, y, w, h, 0, Color.BORDER.value());
    }

    static void title(GuiGraphics g, Font f, int x, int y, int right) {
        int room = right - x - 5;
        String name = Component.translatable("rsi.center.title").getString();
        float size = Math.max(1f, Math.min(1.15f, room / (float) Math.max(1, f.width(name))));
        g.pose().pushPose();
        g.pose().translate(x - 2, y + 18 - Math.round(f.lineHeight * size * .5f), 0);
        g.pose().scale(size, size, 1);
        PlanSurface.strong(g, f, PlanWorkspaceChrome.fitText(f, name, (int) (room / size)), 0, 0, Color.TEXT.value());
        g.pose().popPose();
    }

    static PlanControlIcon tabIcon(Component label) {
        if (label.getContents() instanceof TranslatableContents key) {
            return switch (key.getKey()) {
                case "rsi.planning.tasks.executions" -> PlanControlIcon.MONITOR;
                case "rsi.control_center.machines" -> PlanControlIcon.MACHINE;
                default -> PlanControlIcon.PLANS;
            };
        }
        return PlanControlIcon.PLANS;
    }

    private static void classicControl(GuiGraphics g, Font f, AbstractWidget tab, PlanControlIcon icon,
                                       boolean selected, boolean hover, int count, int countColor, int marker,
                                       boolean navigation) {
        int x = tab.getX(), y = tab.getY(), w = tab.getWidth(), h = tab.getHeight();
        int mid = y + h / 2;
        // 独立控件没有可衔接的页面边缘，两排控件使用固定基线。
        boolean dark = navigation && selected;
        if (dark) {
            PlanSurface.nativeButton(g, x, y, w, h, hover, tab.active);
        } else if (selected) {
            PlanSurface.button(g, x, y, w, h, 0xFFDADADA, 0xFF494949);
        } else if (hover) {
            g.fill(x, y, x + w, y + h, 0x55FFFFFF);
        }
        int ink = dark ? 0xFFFFFFFF : !tab.active ? 0xFF535353 : selected || hover ? 0xFF151515 : 0xFF303030;
        String full = tab.getMessage().getString();
        String number = count < 0 ? "" : Integer.toString(count);
        int room = Math.max(0, w - 6);
        int reserve = number.isEmpty() ? 0 : f.width(number) + 5;
        if (reserve + 10 > room) reserve = 0;
        int mark = marker != 0 && reserve + 17 <= room ? 7 : 0;
        int glyph = icon != null && f.width(full) + reserve + mark + 14 <= room ? 14 : 0;
        String label = PlanWorkspaceChrome.fitText(f, full, Math.max(0, room - reserve - glyph - mark));
        int labelWidth = f.width(label);
        int start = x + Math.max(0, (w - labelWidth - reserve - glyph - mark) / 2);
        if (glyph > 0) icon.paint(g, start + 5, mid, 10, ink);
        int ty = mid - f.lineHeight / 2;
        g.drawString(f, label, start + glyph, ty, ink, dark);
        int end = start + glyph + labelWidth + reserve;
        if (reserve > 0) g.drawString(f, number, end - f.width(number), ty,
                countColor == 0 ? ink : countColor, dark);
        if (mark > 0) {
            int signal = !dark ? marker : marker == Color.ERROR.value() ? 0xFFFF9999 : 0xFFFFE580;
            g.fill(end + 4, mid - 4, end + 6, mid + 1, signal);
            g.fill(end + 4, mid + 2, end + 6, mid + 4, signal);
        }
    }

    static void tab(GuiGraphics g, Font f, AbstractWidget tab, PlanControlIcon glyph,
                    boolean selected, boolean hover, int count, boolean attention) {
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            int marker = attention ? (glyph == PlanControlIcon.MONITOR ? Color.ERROR : Color.WARNING).value() : 0;
            classicControl(g, f, tab, glyph, selected, hover, count, 0, marker, true);
            return;
        }
        int x = tab.getX(), y = tab.getY(), w = tab.getWidth(), h = tab.getHeight();
        int c = (!tab.active ? Color.DISABLED : selected ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
        if (selected || hover) {
            g.fill(x, y - 8 + PlanSurface.frameInset(), x + w, y + h + 8, PlanUiDraw.withAlpha(Color.ACCENT.value(), selected ? 0x1e : 0x10));
            if (selected) g.fill(x + 4, y + h + 6, x + w - 4, y + h + 8, c);
        }
        int mid = y + h / 2;
        String badge = count < 0 ? "" : Integer.toString(count);
        int bw = badge.isEmpty() ? 0 : Math.max(12, f.width(badge) + 5);
        String full = tab.getMessage().getString();
        int icon = f.width(full) + bw + 23 <= w ? 15 : 0;
        String label = PlanWorkspaceChrome.fitText(f, full, Math.max(0, w - icon - bw - 8));
        int lx = x + Math.max(2, (w - icon - f.width(label) - bw - 4) / 2);
        if (icon > 0) glyph.paint(g, lx + 5, mid, 10, c);
        if (selected) PlanSurface.strong(g, f, label, lx + icon, mid - 4, c);
        else g.drawString(f, label, lx + icon, mid - 4, c, false);
        int bx = lx + icon + f.width(label) + 4;
        if (bw > 0) badge(g, f, badge, bx, mid, bw, selected ? Color.ACCENT.value() : Color.MUTED.value());
        if (attention) {
            int dot = (glyph == PlanControlIcon.MONITOR ? Color.ERROR : Color.WARNING).value();
            int dx = Math.min(x + w - 3, bx + bw);
            PlanControlIcon.DISC.paint(g, dx, mid - 6, 6, Color.HEADER.value());
            PlanControlIcon.DISC.paint(g, dx, mid - 6, 4, dot);
        }
    }

    private static void badge(GuiGraphics g, Font f, String text, int x, int mid, int w, int ink) {
        // 固定文字底板，避免状态色半透明叠在选中底色上后失去对比。
        PlanSurface.button(g, x, mid - 6, w, 12, Color.BACKGROUND.value() | 0xFF000000, Color.BORDER.value());
        g.drawString(f, text, x + (w - f.width(text)) / 2, mid - 4, ink, false);
    }

    static void button(GuiGraphics g, Font f, AbstractWidget button, PlanControlIcon glyph,
                       boolean tool, Boolean toggleValue, int count, int countColor, int dot,
                       int fill, int border, int ink, boolean hover, boolean selected) {
        int x = button.getX(), y = button.getY(), width = button.getWidth(), h = button.getHeight(), mid = y + h / 2;
        String text = button.getMessage().getString();
        boolean close = "×".equals(text);
        boolean back = "←".equals(text);
        PlanControlIcon icon = close ? PlanControlIcon.CLOSE : back ? PlanControlIcon.BACK : glyph;
        if (tool || close || back) {
            if (hover) PlanSurface.button(g, x, y, width, h, close ? PlanUiDraw.withAlpha(Color.ERROR.value(), 0x24) : Color.HOVER.value(), 0);
            int color = (!button.active ? Color.DISABLED : !hover ? Color.MUTED : close ? Color.ERROR : Color.ACCENT).value();
            if (icon != null) icon.paint(g, x + width / 2, mid, close ? 10 : 11, color);
            return;
        }
        boolean chip = count >= 0;
        boolean toggle = toggleValue != null;
        if (chip && !toggle && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            classicControl(g, f, button, icon, selected, hover, count, countColor, dot, false);
            return;
        }
        boolean vanilla = !toggle && !chip && !selected && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
        if (vanilla) {
            PlanSurface.nativeButton(g, x, y, width, h, hover, button.active);
            ink = button.active ? 0xFFFFFFFF : 0xFFA0A0A0;
        } else if (!toggle && (!chip || selected || hover)) {
            PlanSurface.button(g, x, y, width, h, fill, selected ? Color.ACTIVE_BORDER.value() : border);
        }
        if (chip && button.active && !hover && !selected) ink = Color.MUTED.value();
        int reserve = toggle ? 23 : icon != null ? 13 : dot != 0 ? 8 : 0;
        String number = chip ? Integer.toString(count) : "";
        int bw = chip ? Math.max(11, f.width(number) + 5) + 4 : 0;
        if (bw > 0 && bw + 12 > width) bw = 0;
        if (reserve + bw + 12 > width && !toggle) reserve = 0;
        String label = toggle && width <= 32 ? ""
                : PlanWorkspaceChrome.fitText(f, text, Math.max(0, width - 5 - reserve - bw));
        int start = x + Math.max(1, (width - f.width(label) - reserve - bw) / 2);
        if (toggle && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            ClassicCheckbox.draw(g, start + 9, mid, toggleValue, button.active, hover);
        } else if (toggle && g instanceof PlanGraphics pg && pg.squareCorners()) {
            PlanSurface.button(g, start + 3, mid - 6, 12, 12, Color.BACKGROUND.value(), ink);
            if (toggleValue) PlanControlIcon.CHECK.paint(g, start + 9, mid, 10, ink);
        } else if (toggle) {
            PlanControlIcon.SWITCH_TRACK.paint(g, start + 9, mid, 18,
                    toggleValue ? Color.PRIMARY.value() : Color.DISABLED.value());
            PlanControlIcon.DISC.paint(g, start + (toggleValue ? 13 : 5), mid, 6,
                    toggleValue ? PlanUiConfig.primaryText() : Color.PANEL.value());
        } else if (reserve > 0 && icon != null) {
            icon.paint(g, start + 5, mid, 10, ink);
        } else if (reserve > 0) {
            PlanControlIcon.DISC.paint(g, start + 2, mid, 5, dot);
        }
        int lx = start + reserve;
        if (selected && !toggle) PlanSurface.strong(g, f, label, lx, mid - 4, ink);
        else g.drawString(f, label, lx, mid - 4, ink, vanilla);
        if (bw > 0) badge(g, f, number, lx + f.width(label) + 4, mid, bw - 4,
                countColor == 0 ? ink : countColor);
    }
}
