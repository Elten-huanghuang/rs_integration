package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.CraftingPlanScreen;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.util.PinyinUtil;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Locale;
import java.util.function.IntSupplier;
import java.util.function.BooleanSupplier;

/**
 * 计划列表、运行监控、绑定机器三个控制中心页面的共享工业终端材质与控件库。
 * 与 {@link CraftingPlanScreen} 共享同一套
 * {@link CraftingUiTheme} 与 {@link Color} 色板，确保浅色、深色与玻璃主题下完全一致且高可读。
 */
@OnlyIn(Dist.CLIENT)
public final class ControlCenterChrome {
    public static final int HEADER_HEIGHT = 36;
    public static final int FOOTER_HEIGHT = 32;
    public static final int PANEL_MAX_WIDTH = 580;
    public static final int PANEL_MAX_HEIGHT = 390;

    public record NavLayout(int wellX, int wellY, int wellW, int tabW, int themeX, int closeX) {}
    public record FilterLayout(int searchWidth, int chipOffset, int chipWidth, int chipRowOffset) {
        public int chipX(int index) { return chipOffset + index * (chipWidth + 3); }
    }

    private ControlCenterChrome() {}

    public static int panelWidth(int viewportWidth) {
        return Math.min(PANEL_MAX_WIDTH, viewportWidth - (viewportWidth >= 344 ? 24 : 16));
    }

    public static int panelHeight(int viewportHeight) {
        return Math.max(210, Math.min(PANEL_MAX_HEIGHT, viewportHeight - 24));
    }

    public static FilterLayout layoutFilters(int width, int count, int preferredChip, int minimumSearch) {
        int gapWidth = (count - 1) * 3;
        int chipWidth = Math.min(preferredChip, (width - minimumSearch - 8 - gapWidth) / count);
        if (chipWidth < 36) {
            chipWidth = Math.min(preferredChip, (width - gapWidth) / count);
            return new FilterLayout(width, 0, chipWidth, 24);
        }
        int searchWidth = width - chipWidth * count - gapWidth - 8;
        return new FilterLayout(searchWidth, searchWidth + 8, chipWidth, 0);
    }

    /** 计算顶部三段导航凹槽与右侧按钮坐标，优先相对整块主面板严格水平居中且不与左右元素碰撞。 */
    public static NavLayout layoutHeaderNav(int panelX, int panelY, int panelWidth) {
        return layoutHeaderNav(panelX, panelY, panelWidth, 0);
    }

    /** 支持在主题按钮左侧预留额外快捷按钮（如「← 终端」）的顶部三段导航布局。 */
    public static NavLayout layoutHeaderNav(int panelX, int panelY, int panelWidth, int rightExtraWidth) {
        int closeX = panelX + panelWidth - 26;
        int themeX = closeX - CraftingThemeButton.SIZE - 4;
        int minLeft = panelX + (panelWidth >= 460 ? 116 : panelWidth >= 360 ? 86 : 64);
        int maxRight = (rightExtraWidth > 0 ? themeX - rightExtraWidth - 4 : themeX) - 8;
        int center = panelX + panelWidth / 2;
        int halfAvail = Math.min(center - minLeft, maxRight - center);
        int maxSymW = Math.max(0, halfAvail * 2);
        int maxTotalW = Math.max(124, maxRight - minLeft);
        int desiredWellW = Math.min(254, maxSymW >= 164 ? maxSymW : maxTotalW);
        int tabW = Math.max(38, (desiredWellW - 8) / 3);
        int wellW = tabW * 3 + 8;
        int wellX = Math.max(minLeft, Math.min(maxRight - wellW, panelX + (panelWidth - wellW) / 2));
        return new NavLayout(wellX, panelY + 6, wellW, tabW, themeX, closeX);
    }

    /** 绘制与合成计划界面一致的 5 层明度主窗体（背景压暗 + 投影 + 顶栏 + 底栏 + 主题装饰）。 */
    public static void renderFrame(GuiGraphics g, int screenW, int screenH,
                                   int x, int y, int w, int h,
                                   int headerH, int footerH, float partialTick) {
        CraftingUiTheme theme = CraftingUiTheme.current();
        CraftingGlassBackground.render(g, theme, partialTick);
        int scrim = theme.isGlass() ? 0x16060A10
                : PlanUiDraw.isLight(Color.FRAME.value()) ? 0x42080E16 : 0x5C060A10;
        g.fill(0, 0, screenW, screenH, scrim);

        int frameColor = Color.FRAME.value();
        int borderColor = Color.NODE_BORDER.value();
        PlanUiDraw.dropShadow(g, x, y, w, h, theme.isGlass() ? 2 : 3);
        PlanUiDraw.framed(g, x, y, w, h, 2, frameColor, borderColor);
        if (!theme.isGlass()) {
            int hi = PlanUiDraw.isLight(frameColor) ? 0x70FFFFFF : 0x16FFFFFF;
            int lo = PlanUiDraw.isLight(frameColor) ? 0x26000000 : 0x50000000;
            g.fill(x + 1, y + 1, x + w - 1, y + 2, hi);
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        }

        if (headerH > 0) {
            g.fill(x + 1, y + 1, x + w - 1, y + headerH, Color.HEADER.value());
            g.fill(x + 1, y + headerH, x + w - 1, y + headerH + 1, Color.BORDER.value());
        }
        if (footerH > 0) {
            int footerTop = y + h - footerH;
            int footerFill = theme.isGlass() ? Color.HEADER.value()
                    : PlanUiDraw.darken(Color.PANEL.value(), PlanUiDraw.isLight(Color.PANEL.value()) ? 0.04f : 0.14f);
            g.fill(x + 1, footerTop + 1, x + w - 1, y + h - 1, footerFill);
            g.fill(x + 1, footerTop, x + w - 1, footerTop + 1, Color.BORDER.value());
        }
        CraftingThemeDecoration.frame(g, x, y, w, h, theme);
    }

    /** 主题自适应卡片底色（杜绝暗色/玻璃主题下出现硬编码白底）。 */
    public static int cardFill(boolean selected, boolean hovered, boolean alert) {
        boolean light = PlanUiDraw.isLight(Color.PANEL.value());
        int base = light ? Color.PANEL.value() : Color.SURFACE.value();
        if (selected) return PlanUiDraw.blend(Color.SELECTED.value(), Color.ACCENT.value(), light ? 0.16f : 0.22f);
        if (alert) return hovered
                ? PlanUiDraw.blend(Color.HOVER.value(), Color.ERROR.value(), 0.18f)
                : PlanUiDraw.blend(base, Color.ERROR.value(), light ? 0.12f : 0.18f);
        return hovered ? Color.HOVER.value() : base;
    }

    public static int cardBorder(boolean selected, boolean hovered, boolean alert) {
        if (selected) return Color.ACCENT.value();
        if (alert) return hovered ? Color.ERROR.value() : PlanUiDraw.blend(Color.BORDER.value(), Color.ERROR.value(), 0.65f);
        return hovered ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
    }

    /** 绘制语义状态微标胶囊（返回绘制宽度）。 */
    public static int drawTag(GuiGraphics g, Font font, String label, int x, int y, int color) {
        if (label == null || label.isEmpty()) return 0;
        int w = font.width(label) + 8;
        int h = 12;
        PlanUiDraw.framed(g, x, y, w, h, 0,
                PlanUiDraw.withAlpha(color, 0x26),
                PlanUiDraw.withAlpha(color, 0x90));
        g.drawString(font, label, x + 4, PlanUiDraw.textCenterY(font, y, h), color, false);
        return w;
    }

    /** 绘制右侧对齐的状态微标胶囊，返回绘制后的左边界 X。 */
    public static int drawTagRight(GuiGraphics g, Font font, String label, int rightEdge, int y, int color) {
        if (label == null || label.isEmpty()) return rightEdge;
        int w = font.width(label) + 8;
        drawTag(g, font, label, rightEdge - w, y, color);
        return rightEdge - w;
    }

    public static void drawProgressBar(GuiGraphics g, int x, int y, int w, int h, float fraction, int color) {
        if (w <= 0 || h <= 0) return;
        int bg = PlanUiDraw.darken(Color.BACKGROUND.value(), PlanUiDraw.isLight(Color.BACKGROUND.value()) ? 0.12f : 0.28f);
        g.fill(x, y, x + w, y + h, bg);
        int fill = Math.round(w * Math.max(0f, Math.min(1f, fraction)));
        if (fill > 0) g.fill(x, y, x + fill, y + h, color);
    }

    public static void drawIndeterminateBar(GuiGraphics g, int x, int y, int w, int h, int color) {
        if (w <= 2 || h <= 0) return;
        int bg = PlanUiDraw.darken(Color.BACKGROUND.value(), PlanUiDraw.isLight(Color.BACKGROUND.value()) ? 0.12f : 0.28f);
        g.fill(x, y, x + w, y + h, bg);
        int seg = Math.max(12, w / 3);
        int travel = Math.max(1, w - seg);
        long phase = (System.currentTimeMillis() / 12L) % (travel * 2L);
        int offset = (int) (phase <= travel ? phase : (travel * 2L - phase));
        g.fill(x + offset, y, x + offset + seg, y + h, color);
    }

    public static void drawScrollbar(GuiGraphics g, int trackX, int top, int trackH, int scroll, int maxScroll) {
        if (maxScroll <= 0 || trackH <= 12) return;
        int thumbH = Math.min(trackH, Math.max(14, trackH * trackH / (trackH + maxScroll)));
        int thumbY = top + (trackH - thumbH) * scroll / Math.max(1, maxScroll);
        g.fill(trackX, top, trackX + 3, top + trackH, Color.SURFACE.value());
        g.fill(trackX, thumbY, trackX + 3, thumbY + thumbH, Color.ACCENT.value());
    }

    /** 顶栏左侧像素图标（计划网格 / 机器阵列 / 监控波形）。 */
    public static void drawHubIcon(GuiGraphics g, int x, int y, int size, int kind) {
        PlanUiDraw.slot(g, x, y, size, size);
        int ix = x + (size - 12) / 2;
        int iy = y + (size - 12) / 2;
        if (kind == 0) {
            // 计划列表四色块图标
            g.fill(ix + 1, iy + 1, ix + 5, iy + 5, Color.ACCENT.value());
            g.fill(ix + 7, iy + 1, ix + 11, iy + 5, Color.READY.value());
            g.fill(ix + 1, iy + 7, ix + 5, iy + 11, Color.WARNING.value());
            g.fill(ix + 7, iy + 7, ix + 11, iy + 11, Color.REFERENCE.value());
        } else if (kind == 1) {
            // 绑定机器矩阵图标
            int ac = Color.ACCENT.value();
            for (int r = 0; r < 2; r++) {
                for (int c = 0; c < 2; c++) {
                    g.fill(ix + 1 + c * 6, iy + 1 + r * 6, ix + 5 + c * 6, iy + 5 + r * 6, ac);
                }
            }
        } else {
            // 运行监控柱状进度图标
            g.fill(ix + 1, iy + 7, ix + 3, iy + 11, Color.READY.value());
            g.fill(ix + 5, iy + 4, ix + 7, iy + 11, Color.ACCENT.value());
            g.fill(ix + 9, iy + 2, ix + 11, iy + 11, Color.WARNING.value());
        }
    }

    /** 多词中文 + 全拼 + 拼音首字母匹配（所有控制中心搜索框共用）。 */
    public static boolean matchesPinyinQuery(String rawQuery, String... fields) {
        String normalized = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) return true;
        StringBuilder joined = new StringBuilder();
        for (String f : fields) {
            if (f != null && !f.isEmpty()) {
                if (!joined.isEmpty()) joined.append(' ');
                joined.append(f);
            }
        }
        String lower = joined.toString().toLowerCase(Locale.ROOT);
        String pinyin = null;
        String initials = null;
        for (String term : normalized.split("\\s+")) {
            if (term.isEmpty() || lower.contains(term)) continue;
            if (pinyin == null) {
                try {
                    pinyin = PinyinUtil.toPinyin(lower);
                    initials = PinyinUtil.toPinyinInitials(lower);
                } catch (RuntimeException ignored) {
                    return false;
                }
            }
            if (!pinyin.contains(term) && !initials.contains(term)) return false;
        }
        return true;
    }

    /** 统一绘制控制中心按钮的 2~3 行规范悬浮提示（同时兼容独立屏与 RS 监控托管屏，禁用的按钮也会展示说明）。 */
    public static boolean renderWidgetTooltips(GuiGraphics g, Font font,
                                               List<? extends GuiEventListener> children,
                                               int mouseX, int mouseY, boolean includeThemeButton) {
        return renderWidgetTooltips(g, font, children, mouseX, mouseY, 0, 0, includeThemeButton);
    }

    public static boolean renderWidgetTooltips(GuiGraphics g, Font font,
                                               List<? extends GuiEventListener> children,
                                               int mouseX, int mouseY, int originX, int originY,
                                               boolean includeThemeButton) {
        for (int i = children.size() - 1; i >= 0; i--) {
            GuiEventListener child = children.get(i);
            if (!(child instanceof AbstractWidget widget) || !widget.visible) continue;
            if (mouseX < widget.getX() || mouseX >= widget.getX() + widget.getWidth()
                    || mouseY < widget.getY() || mouseY >= widget.getY() + widget.getHeight()) {
                continue;
            }
            if (widget instanceof NavTabButton tab && !tab.tipLines.isEmpty()) {
                g.renderComponentTooltip(font, tab.tipLines, mouseX - originX, mouseY - originY);
                return true;
            }
            if (widget instanceof FlatButton flat && !flat.tipLines.isEmpty()) {
                g.renderComponentTooltip(font, flat.tipLines, mouseX - originX, mouseY - originY);
                return true;
            }
            if (includeThemeButton && widget instanceof CraftingThemeButton theme) {
                List<Component> lines = theme.currentTooltipLines();
                if (!lines.isEmpty()) {
                    g.renderComponentTooltip(font, lines, mouseX - originX, mouseY - originY);
                    return true;
                }
            }
        }
        return false;
    }

    /** 顶栏三段式凹槽导航页签（真正 Button 子类，兼容键盘导航与测试契约，带明确选中态与角标）。 */
    public static final class NavTabButton extends Button {
        private final boolean selected;
        @Nullable
        private final IntSupplier countSupplier;
        @Nullable
        private final BooleanSupplier alertSupplier;
        private List<Component> tipLines = List.of();

        public NavTabButton(int x, int y, int width, int height, Component message,
                            boolean selected, @Nullable IntSupplier countSupplier,
                            @Nullable BooleanSupplier alertSupplier, OnPress press) {
            super(x, y, width, height, message, press, DEFAULT_NARRATION);
            this.selected = selected;
            this.countSupplier = countSupplier;
            this.alertSupplier = alertSupplier;
        }

        public NavTabButton tip(List<Component> lines) {
            this.tipLines = lines == null ? List.of() : List.copyOf(lines);
            return this;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            boolean hover = active && isHoveredOrFocused();
            if (selected) {
                PlanUiDraw.bevelButton(g, getX(), getY(), width, height,
                        Color.SELECTED.value(), Color.ACTIVE_BORDER.value(), false);
                g.fill(getX() + 2, getY() + height - 2, getX() + width - 2, getY() + height - 1,
                        Color.ACCENT.value());
            } else if (hover) {
                g.fill(getX(), getY(), getX() + width, getY() + height,
                        PlanUiDraw.withAlpha(Color.HOVER.value(), 0xC8));
            }
            int count = countSupplier == null ? -1 : countSupplier.getAsInt();
            boolean alert = alertSupplier != null && alertSupplier.getAsBoolean();
            String badge = count >= 0 ? String.valueOf(count) : "";
            int badgeW = badge.isEmpty() ? 0 : font.width(badge) + 6;
            int gap = badgeW > 0 ? 4 : 0;
            String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(),
                    Math.max(8, width - 8 - badgeW - gap));
            int totalW = font.width(label) + gap + badgeW;
            int startX = getX() + Math.max(3, (width - totalW) / 2);
            int textColor = (!active ? Color.DISABLED : selected ? Color.ACCENT : hover ? Color.TEXT : Color.MUTED).value();
            g.drawString(font, label, startX, PlanUiDraw.textCenterY(font, getY(), height), textColor, false);
            if (badgeW > 0 && startX + font.width(label) + gap + badgeW <= getX() + width - 2) {
                int bx = startX + font.width(label) + gap;
                int bh = 11;
                int by = getY() + (height - bh) / 2;
                int bCol = alert ? Color.ERROR.value() : (selected ? Color.ACCENT.value() : Color.MUTED.value());
                g.fill(bx, by, bx + badgeW, by + bh, PlanUiDraw.withAlpha(bCol, alert ? 0x30 : 0x22));
                g.drawString(font, badge, bx + 3, PlanUiDraw.textCenterY(font, by, bh), bCol, false);
            }
        }
    }

    /** 统一扁平工业斜角按钮（支持常规 / 强调 / 危险 / 成功 / 状态点），供底栏、筛选条与弹窗使用。 */
    public static final class FlatButton extends Button {
        public enum Style { NORMAL, SELECTED, DANGER, SUCCESS }

        private Style style = Style.NORMAL;
        private int dotColor;
        private List<Component> tipLines = List.of();

        public FlatButton(int x, int y, int width, int height, Component message, OnPress press) {
            super(x, y, width, height, message, press, DEFAULT_NARRATION);
        }

        public FlatButton style(Style style) {
            this.style = style == null ? Style.NORMAL : style;
            return this;
        }

        public FlatButton dot(int argb) {
            this.dotColor = argb;
            return this;
        }

        public FlatButton tip(List<Component> lines) {
            this.tipLines = lines == null ? List.of() : List.copyOf(lines);
            return this;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            boolean hover = active && isHoveredOrFocused();
            boolean pressed = style == Style.SELECTED;
            int fill;
            int border;
            int textColor;
            if (!active) {
                fill = Color.SURFACE.value();
                border = Color.BORDER.value();
                textColor = Color.DISABLED.value();
            } else if (style == Style.SELECTED) {
                fill = Color.SELECTED.value();
                border = Color.ACTIVE_BORDER.value();
                textColor = Color.ACCENT.value();
            } else if (style == Style.DANGER) {
                fill = hover ? PlanUiDraw.blend(Color.HOVER.value(), Color.ERROR.value(), 0.25f) : Color.ERROR_SURFACE.value();
                border = Color.ERROR.value();
                textColor = Color.ERROR.value();
            } else if (style == Style.SUCCESS) {
                fill = hover ? PlanUiDraw.blend(Color.HOVER.value(), Color.READY.value(), 0.22f)
                        : PlanUiDraw.blend(Color.BUTTON.value(), Color.READY.value(), 0.14f);
                border = Color.READY.value();
                textColor = Color.READY.value();
            } else {
                fill = hover ? Color.HOVER.value() : Color.BUTTON.value();
                border = hover ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
                textColor = Color.TEXT.value();
            }
            PlanUiDraw.bevelButton(g, getX(), getY(), width, height, fill, border, pressed);
            int dotReserve = dotColor != 0 ? 8 : 0;
            String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(), Math.max(4, width - 8 - dotReserve));
            int contentW = font.width(label) + dotReserve;
            int startX = getX() + Math.max(3, (width - contentW) / 2);
            if (dotColor != 0) {
                int dy = getY() + (height - 4) / 2;
                g.fill(startX, dy, startX + 4, dy + 4, dotColor);
                startX += 8;
            }
            g.drawString(font, label, startX, PlanUiDraw.textCenterY(font, getY(), height), textColor, false);
        }
    }
}
