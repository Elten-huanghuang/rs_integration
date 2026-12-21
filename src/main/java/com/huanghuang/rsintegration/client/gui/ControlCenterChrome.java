package com.huanghuang.rsintegration.client.gui;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.gui.style.CraftingGlassBackground;
import com.huanghuang.rsintegration.client.gui.style.CraftingThemeDecoration;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.client.CraftingPlanScreen;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanMoonArt;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.PinyinUtil;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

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
    public static final int NATIVE_SIDE_BUTTON_GAP = 3;
    private static final int STACKED_HEADER_HEIGHT = 58;
    private static final int SINGLE_ROW_HEADER_MIN_WIDTH = 480;
    private static final int NAV_TAB_WIDTH = 62;
    private static final int NAV_HEIGHT = 24;
    private static final int NATIVE_SIDE_SPACE = 18 + NATIVE_SIDE_BUTTON_GAP;
    private static final int COMPACT_PANEL_WIDTH = 278;
    // JEI 至少显示四列（每列 18px），另外留出边距和可选背景。
    private static final int JEI_SIDE_SPACE = 100;

    public record NavLayout(int wellX, int wellY, int wellW, int tabW, int titleRight,
                            int returnX, int returnWidth, int themeX, int closeX) {
        public int tabX(int index) { return wellX + 2 + index * (tabW + 2); }
        public int tabY() { return wellY + 2; }
    }
    public record FilterLayout(int searchWidth, int chipOffset, int chipWidth, int chipRowOffset) {
        public int chipX(int index) { return chipOffset + index * (chipWidth + 3); }
    }

    private ControlCenterChrome() {}

    public static int panelWidth(int viewportWidth) {
        ModList mods = ModList.get();
        return panelWidth(viewportWidth, mods != null && mods.isLoaded(ModIds.JEI));
    }

    public static int panelWidth(int viewportWidth, boolean jeiLoaded) {
        int width = Math.min(PANEL_MAX_WIDTH, viewportWidth - 2 * NATIVE_SIDE_SPACE);
        if (!jeiLoaded) return width;
        // 窗口太窄时优先保住控制中心的紧凑布局，不再挤压控件。
        int jeiBudget = viewportWidth - 2 * (JEI_SIDE_SPACE + NATIVE_SIDE_SPACE);
        return Math.min(width, Math.max(COMPACT_PANEL_WIDTH, jeiBudget));
    }

    public static int panelHeight(int viewportHeight) {
        return Math.max(210, Math.min(PANEL_MAX_HEIGHT, viewportHeight - 24));
    }

    public static int headerHeight(int panelWidth) {
        return panelWidth < SINGLE_ROW_HEADER_MIN_WIDTH ? STACKED_HEADER_HEIGHT : HEADER_HEIGHT;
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

    /** 三页统一预留「返回终端」的位置，切页时导航不跳动。 */
    public static NavLayout layoutHeaderNav(int panelX, int panelY, int panelWidth) {
        boolean stacked = headerHeight(panelWidth) != HEADER_HEIGHT;
        int closeX = panelX + panelWidth - 26;
        int themeX = closeX - CraftingThemeButton.SIZE - 4;
        int returnWidth = stacked ? 20 : 44;
        int returnX = themeX - returnWidth - 4;
        int tabW = Math.max(1, Math.min(NAV_TAB_WIDTH, (panelWidth - 28) / 3));
        int wellW = tabW * 3 + 8;
        int wellX = panelX + (panelWidth - wellW) / 2;
        return new NavLayout(wellX, panelY + (stacked ? 31 : 6), wellW, tabW,
                stacked ? returnX - 6 : wellX, returnX, returnWidth, themeX, closeX);
    }

    /** Only the workspace owns the help and expand controls. Native container tabs keep their offsets. */
    public static NavLayout centerHeader(int x, int y, int w) {
        int close = x + w - 27, theme = close - 42;
        int backWidth = w < 608 ? 20 : 44;
        int back = theme - 24 - backWidth;
        int tab = Math.min(104, Math.max(64, (w - 266) / 3));
        int span = tab * 3 + 8;
        int start = x + (w - span) / 2;
        return new NavLayout(start, y + 6, span, tab, start, back, backWidth, theme, close);
    }

    public static void drawHeaderNav(GuiGraphics g, NavLayout nav, int panelY, boolean hasReturn) {
        if (g instanceof PlanGraphics) return;
        PlanUiDraw.well(g, nav.wellX(), nav.wellY(), nav.wellW(), NAV_HEIGHT);
        int toolsX = (hasReturn ? nav.returnX() : nav.themeX()) - 6;
        int divider = PlanUiDraw.blend(Color.BORDER.value(), Color.HEADER.value(), 0.45f);
        g.fill(toolsX, panelY + 10, toolsX + 1, panelY + 26, divider);
    }

    /** Automatic banners keep the underlying theme card unless the theme supplies artwork. */
    public static boolean hasBannerArt() {
        return CraftingUiTheme.current() == CraftingUiTheme.MOONLIGHT
                || TargetBanner.forTarget(UiBackgroundTarget.CONTROL_CENTER).saved().mode() != TargetBanner.Mode.AUTO;
    }

    public static int bannerTitle() { return hasBannerArt() ? 0xffffffff : Color.TEXT.value(); }
    public static int bannerHint() { return hasBannerArt() ? 0xffebedf4 : Color.MUTED.value(); }

    public static void drawCenterBanner(GuiGraphics g, int x, int y, int width, int height) {
        if (hasBannerArt()) PlanMoonArt.banner(g, x, y, width, height, UiBackgroundTarget.CONTROL_CENTER);
    }

    /** Page counts and status belong to the active tab, list and its tooltip. */
    public static void drawCenterTitle(GuiGraphics g, Font font, int x, int y, int right) {
        if (g instanceof PlanGraphics) {
            CenterLook.title(g, font, x, y, right);
        } else {
            String label = Component.translatable("rsi.center.title").getString();
            g.drawString(font, PlanWorkspaceChrome.fitText(font, label, right - x - 5),
                    x, PlanUiDraw.textCenterY(font, y, HEADER_HEIGHT), Color.TEXT.value(), false);
        }
    }

    public static void drawHeaderTitle(GuiGraphics g, Font font, int x, int y, int right,
                                       Component title, Component subtitle, int subtitleColor) {
        int width = right - x - 8;
        Component bold = title.copy().withStyle(ChatFormatting.BOLD);
        if (font.width(bold) > width) bold = Component.literal(PlanWorkspaceChrome.fitText(font, title.getString(), width));
        g.drawString(font, bold, x, y + 8, Color.TEXT.value(), false);
        g.drawString(font, PlanWorkspaceChrome.fitText(font, subtitle.getString(), width),
                x, y + 20, subtitleColor, false);
    }

    /** 绘制与合成计划界面一致的 5 层明度主窗体（背景压暗 + 投影 + 顶栏 + 底栏 + 主题装饰）。 */
    public static void renderFrame(GuiGraphics g, int screenW, int screenH,
                                   int x, int y, int w, int h,
                                   int headerH, int footerH, float partialTick) {
        renderFrame(g, screenW, screenH, x, y, w, h, headerH, footerH, partialTick, UiBackgroundTarget.CONTROL_CENTER);
    }

    public static void renderFrame(GuiGraphics g, int screenW, int screenH,
                                   int x, int y, int w, int h,
                                   int headerH, int footerH, float partialTick,
                                   UiBackgroundTarget backgroundTarget) {
        renderBackdrop(g, screenW, screenH, partialTick, backgroundTarget);
        renderWindow(g, x, y, w, h, headerH, footerH, backgroundTarget);
    }

    /** 容器界面需要在全屏背景与窗口之间通知 Forge 绘制叠层。 */
    public static void renderBackdrop(GuiGraphics g, int screenW, int screenH, float partialTick,
                                      UiBackgroundTarget backgroundTarget) {
        if (g instanceof PlanGraphics) {
            CenterLook.backdrop(g, screenW, screenH, backgroundTarget);
            return;
        }
        CraftingUiTheme theme = CraftingUiTheme.current();
        CraftingGlassBackground.render(g, theme, partialTick);
        boolean fullscreenImage = UiBackgroundRenderer.hasFullscreenBackground(backgroundTarget);

        if (!fullscreenImage) {
            int scrim = theme.isGlass() ? 0x16000000
                    : PlanUiDraw.isLight(Color.FRAME.value()) ? 0x42000000 : 0x5C000000;
            g.fill(0, 0, screenW, screenH, scrim);
        }
        UiBackgroundRenderer.renderFullscreen(g, backgroundTarget, screenW, screenH);
    }

    public static void renderWindow(GuiGraphics g, int x, int y, int w, int h,
                                    int headerH, int footerH, UiBackgroundTarget backgroundTarget) {
        if (g instanceof PlanGraphics) {
            CenterLook.frame(g, x, y, w, h, headerH, footerH, backgroundTarget);
            return;
        }
        CraftingUiTheme theme = CraftingUiTheme.current();
        boolean windowImage = UiBackgroundRenderer.hasWindowBackground(backgroundTarget);
        int frameColor = windowImage && !theme.isGlass()
                ? PlanUiDraw.withAlpha(Color.FRAME.value(), 0x58)
                : Color.FRAME.value();
        int borderColor = Color.NODE_BORDER.value();
        PlanUiDraw.dropShadow(g, x, y, w, h, theme.isGlass() ? 2 : 3);
        PlanUiDraw.framed(g, x, y, w, h, 2, frameColor, borderColor);
        if (!theme.isGlass()) {
            int hi = PlanUiDraw.isLight(Color.FRAME.value()) ? 0x70FFFFFF : 0x16FFFFFF;
            int lo = PlanUiDraw.isLight(Color.FRAME.value()) ? 0x26000000 : 0x50000000;
            g.fill(x + 1, y + 1, x + w - 1, y + 2, hi);
            g.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, lo);
        }

        UiBackgroundRenderer.renderFrame(g, backgroundTarget, x + 1, y + 1, Math.max(0, w - 2), Math.max(0, h - 2));

        if (headerH > 0) {
            int headerFill = windowImage && !theme.isGlass()
                    ? PlanUiDraw.withAlpha(Color.HEADER.value(), 0x8C)
                    : Color.HEADER.value();
            g.fill(x + 1, y + 1, x + w - 1, y + headerH, headerFill);
            g.fill(x + 1, y + headerH, x + w - 1, y + headerH + 1, Color.BORDER.value());
        }
        if (footerH > 0) {
            int footerTop = y + h - footerH;
            int baseFooter = theme.isGlass() ? Color.HEADER.value()
                    : PlanUiDraw.darken(Color.PANEL.value(), PlanUiDraw.isLight(Color.PANEL.value()) ? 0.04f : 0.14f);
            int footerFill = windowImage && !theme.isGlass() ? PlanUiDraw.withAlpha(baseFooter, 0x94) : baseFooter;
            g.fill(x + 1, footerTop + 1, x + w - 1, y + h - 1, footerFill);
            g.fill(x + 1, footerTop, x + w - 1, footerTop + 1, Color.BORDER.value());
        }
        if (theme.isGlass()) {
            PlanUiDraw.glassSpecular(g, x, y, w, h, theme.isLightGlass(), false);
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
        PlanUiDraw.rounded(g, x, y, w, h, h / 2f, bg);
        int fill = Math.round(w * Math.max(0f, Math.min(1f, fraction)));
        if (fill > 0) PlanUiDraw.rounded(g, x, y, fill, h, h / 2f, color);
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
        UiDraw.scrollRail(g, trackX, top, 3, trackH, thumbY, thumbH, Color.BORDER.value(), Color.ACCENT.value());
    }

    /** 顶栏左侧像素图标（计划网格 / 机器阵列 / 监控波形）。 */
    public static void drawHubIcon(GuiGraphics g, int x, int y, int size, int kind) {
        if (g instanceof PlanGraphics) {
            PlanControlIcon.DASHBOARD.paint(g, x + size / 2, y + size / 2, 14, Color.ACCENT.value());
            return;
        }
        int accent = Color.ACCENT.value();
        PlanUiDraw.framed(g, x, y, size, size, 0,
                PlanUiDraw.blend(Color.SURFACE.value(), accent, 0.10f), Color.BORDER.value());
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
            g.fill(ix + 1, iy + 7, ix + 3, iy + 11, accent);
            g.fill(ix + 5, iy + 4, ix + 7, iy + 11, accent);
            g.fill(ix + 9, iy + 2, ix + 11, iy + 11, accent);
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

    /** 顶栏导航页签，支持键盘导航、选中态与数量角标。 */
    public static final class NavTabButton extends Button {
        private final boolean selected;
        private final PlanControlIcon icon;
        private long nextCountRefresh;
        private int cachedCount;
        private boolean cachedAlert;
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
            this.icon = CenterLook.tabIcon(message);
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
            boolean hover = active && WidgetHighlight.visible(this);
            if (g instanceof PlanGraphics) {
                // Some providers enumerate binding books or task snapshots. Coalesce those reads per tab.
                long now = net.minecraft.Util.getMillis();
                if (now >= nextCountRefresh) {
                    cachedCount = countSupplier == null ? -1 : countSupplier.getAsInt();
                    cachedAlert = alertSupplier != null && alertSupplier.getAsBoolean();
                    nextCountRefresh = now + 100;
                }
                CenterLook.tab(g, font, this, icon, selected, hover, cachedCount, cachedAlert);
                return;
            }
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
            String fullLabel = getMessage().getString();
            if (badgeW > 0 && font.width(fullLabel) + badgeW + 10 > width) {
                badge = "";
                badgeW = 0;
            }
            int gap = badgeW > 0 ? 4 : 0;
            String label = PlanWorkspaceChrome.fitText(font, fullLabel,
                    Math.max(0, width - 6 - badgeW - gap));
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
        private int dot;
        private int count = -1, countColor;
        @Nullable private PlanControlIcon icon;
        @Nullable private Boolean toggle;
        private boolean tool;

        public FlatButton chip(int count, int color) {
            this.count = count;
            this.countColor = color;
            return this;
        }

        public FlatButton toggle(boolean on) {
            toggle = on;
            return this;
        }

        public FlatButton icon(PlanControlIcon icon) {
            this.icon = icon;
            return this;
        }

        boolean isTool() { return tool; }

        public FlatButton tool(PlanControlIcon icon) {
            tool = true;
            return icon(icon);
        }

        private List<Component> tipLines = List.of();

        public FlatButton(int x, int y, int width, int height, Component message, OnPress press) {
            super(x, y, width, height, message, press, DEFAULT_NARRATION);
        }

        public FlatButton style(Style style) {
            this.style = style == null ? Style.NORMAL : style;
            return this;
        }

        public FlatButton dot(int argb) {
            this.dot = argb;
            return this;
        }

        public FlatButton tip(List<Component> lines) {
            this.tipLines = lines == null ? List.of() : List.copyOf(lines);
            return this;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            Font font = Minecraft.getInstance().font;
            boolean hover = active && WidgetHighlight.visible(this);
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
            if (g instanceof PlanGraphics || CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                CenterLook.button(g, font, this, icon, tool, toggle, count, countColor, dot,
                        fill, border, textColor, hover, pressed);
                return;
            }
            PlanUiDraw.bevelButton(g, getX(), getY(), width, height, fill, border, pressed);
            int dotReserve = dot != 0 ? 8 : 0;
            String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(), Math.max(4, width - 8 - dotReserve));
            int contentW = font.width(label) + dotReserve;
            int startX = getX() + Math.max(3, (width - contentW) / 2);
            if (dot != 0) {
                int dy = getY() + (height - 4) / 2;
                g.fill(startX, dy, startX + 4, dy + 4, dot);
                startX += 8;
            }
            g.drawString(font, label, startX, PlanUiDraw.textCenterY(font, getY(), height), textColor, false);
        }
    }
}
