package com.huanghuang.rsintegration.client.gui;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

/** 主题卡围成一圈；中央显示名称与翻页，不用大色块遮住整个界面。 */
public final class CraftingThemeWheel {
    private static final CraftingUiTheme[] THEMES = java.util.Arrays.stream(CraftingUiTheme.values())
            .filter(theme -> theme != CraftingUiTheme.MOONLIGHT && theme != CraftingUiTheme.CUSTOM)
            .sorted(java.util.Comparator.comparingInt(theme -> theme == CraftingUiTheme.CLASSIC ? 0 : 1))
            .toArray(CraftingUiTheme[]::new);
    public static int themeCount() { return THEMES.length; }
    static CraftingUiTheme theme(int index) { return THEMES[index]; }
    static int indexOf(CraftingUiTheme theme) {
        for (int i = 0; i < THEMES.length; i++) if (THEMES[i] == theme) return i;
        return 0; // Moonlight is a separate button outside the page grid.
    }
    public static final int PAGE_SIZE = 8;
    public static final int PAGE_COUNT = (THEMES.length + PAGE_SIZE - 1) / PAGE_SIZE;
    public record Card(int x, int y, int width, int height) {
        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    static Component themeName(CraftingUiTheme theme) {
        return Component.translatable("config.rs_integration.crafting_theme." + theme.name().toLowerCase(java.util.Locale.ROOT));
    }

    public record Layout(int x, int y, int radiusX, int radiusY, int cardWidth, int cardHeight) {
        public static Layout forViewport(int width, int height) {
            int panel = panelWidth(width);
            int cw = Math.min(98, (panel - 20) / 4);
            int ch = Math.min(49, Math.max(21, (height - 62) / 7));
            int rx = (panel - cw) / 2 - 11;
            int ry = Math.min(rx, (height - 66 - ch) / 2);
            return new Layout(width - panel / 2, height / 2 - 8, rx, ry, cw, ch);
        }
        static int panelWidth(int width) {
            return Math.min(width, Math.max(242, Math.min(424, width * 45 / 100))) & ~1;
        }
        private double angle(int index) {
            int count = Math.max(1, Math.min(PAGE_SIZE, THEMES.length - index / PAGE_SIZE * PAGE_SIZE));
            return index % PAGE_SIZE * Math.PI * 2 / count - Math.PI / 2;
        }
        public int pointX(int index) { return x + (int) Math.round(Math.cos(angle(index)) * radiusX); }
        public int pointY(int index) { return y + (int) Math.round(Math.sin(angle(index)) * radiusY); }
        public Card card(int index) { return new Card(pointX(index) - cardWidth / 2, pointY(index) - cardHeight / 2, cardWidth, cardHeight); }
        public int themeAt(double mouseX, double mouseY, int page) {
            for (int i = page * PAGE_SIZE; i < Math.min(THEMES.length, (page + 1) * PAGE_SIZE); i++) {
                if (card(i).contains(mouseX, mouseY)) return i;
            }
            return -1;
        }
        public Card previousPage() { return new Card(x - 36, y + 10, 14, 13); }
        public Card nextPage() { return new Card(x + 22, y + 10, 14, 13); }
        public Card pageIndicator(int page) { return new Card(x - PAGE_COUNT * 8 + page * 16 + 2, y + 10, 12, 13); }
        public int pageAt(double mouseX, double mouseY) {
            for (int page = 0; page < PAGE_COUNT; page++) {
                if (pageIndicator(page).contains(mouseX, mouseY)) return page;
            }
            return -1;
        }
        public int pageStepAt(double mouseX, double mouseY) {
            return previousPage().contains(mouseX, mouseY) ? -1 : nextPage().contains(mouseX, mouseY) ? 1 : 0;
        }
        public Card customBackgroundButton(int viewportWidth, int viewportHeight) {
            Card edit = editButton(viewportWidth, viewportHeight);
            return new Card(edit.x + edit.width + 4, edit.y, edit.width, edit.height);
        }

        public Card editButton(int viewportWidth, int viewportHeight) {
            Card moon = moonlightButton(viewportWidth, viewportHeight);
            int left = moon.x + moon.width + 5;
            return new Card(left, moon.y, (2 * x - moon.x - left - 4) / 2, moon.height);
        }

        /** Additional palette below the existing pages of shared themes. */
        public Card moonlightButton(int width, int height) {
            int groupW = Math.min(324, panelWidth(width) - 20);
            int btnY = Math.min(height - 32, y + radiusY + cardHeight / 2 + 7);
            return new Card(x - groupW / 2, btnY, Math.min(82, groupW / 3), 18);
        }

        public Card backgroundButton(int width, int height, UiBackgroundTarget target) {
            return backgroundButton(width, height, target == UiBackgroundTarget.PLAN);
        }

        public Card backgroundButton(int width, int height, boolean hasMoonlight) {
            return customBackgroundButton(width, height);
        }
    }

    private Layout layout = Layout.forViewport(320, 180);
    private boolean moonlightFocused;
    boolean moonlightFocused() { return moonlightFocused; }
    void setMoonlightFocused(boolean focused) { moonlightFocused = focused; }
    public Layout layout() { return layout; }
    private int cachedWidth, cachedHeight;
    private final int[] points = new int[192];
    public void resize(int width, int height) {
        if (width == cachedWidth && height == cachedHeight) return;
        cachedWidth = width;
        cachedHeight = height;
        layout = Layout.forViewport(width, height);
        for (int i = 0; i < points.length; i += 2) {
            double angle = i * 2 * Math.PI / points.length;
            points[i] = layout.x + (int) Math.round(Math.cos(angle) * layout.radiusX);
            points[i+1] = layout.y + (int) Math.round(Math.sin(angle) * layout.radiusY);
        }
    }

    public void render(GuiGraphics graphics, Font font, int width, int height, CraftingUiTheme.Scope scope,
                       UiBackgroundTarget bgTarget, int highlighted, CraftingUiTheme current,
                       boolean saveFailed, int mouseX, int mouseY) {
        boolean plan = bgTarget == UiBackgroundTarget.PLAN;
        render(graphics, font, width, height, scope, bgTarget, highlighted, current, saveFailed, mouseX, mouseY,
                plan, plan && PlanUiConfig.usesMoonlight());
    }

    void render(GuiGraphics graphics, Font font, int width, int height, CraftingUiTheme.Scope scope,
                UiBackgroundTarget bgTarget, int highlighted, CraftingUiTheme current,
                boolean saveFailed, int mouseX, int mouseY, boolean hasMoonlight, boolean moonlight) {
        resize(width, height);
        CraftingUiTheme[] themes = THEMES;
        int panel = Color.PANEL.value() | 0xFF000000, line = Color.BORDER.value();
        int accent = Color.ACCENT.value(), text = Color.TEXT.value(), muted = Color.MUTED.value();
        int surface = Color.SURFACE.value(), selected = Color.SELECTED.value(), ready = Color.READY.value();
        int page = highlighted / PAGE_SIZE;
        int first = page * PAGE_SIZE, end = Math.min(themes.length, first + PAGE_SIZE);
        graphics.pose().pushPose();
        graphics.pose().translate(0, 0, UiDepth.THEME);
        graphics.drawManaged(() -> {
            int left = width - Layout.panelWidth(width);
            graphics.fill(0, 0, left, height, 0x420A0D17);
            graphics.fill(left, 0, width, height, panel);
            graphics.fill(left, 0, left + 1, height, line);
            for (int i = 0; i < points.length; i += 2) {
                int px = points[i], py = points[i + 1];
                graphics.fill(px, py, px + 1, py + 1, muted);
            }
            int radius = Math.min(56, Math.min(layout.radiusX - layout.cardWidth / 2 - 4,
                    layout.radiusY - layout.cardHeight / 2 - 4));
            if (radius >= 40) {
                for (int r = -radius; r <= radius; r++) {
                    int span = (int) Math.sqrt(radius * radius - r * r);
                    int y = layout.y + r;
                    graphics.fill(layout.x - span, y, layout.x + span + 1, y + 1, accent);
                    int inside = Math.abs(r) >= radius - 1 ? 0 : (int) Math.sqrt((radius - 1) * (radius - 1) - r * r);
                    if (inside > 0) graphics.fill(layout.x - inside, y, layout.x + inside + 1, y + 1, selected);
                }
            }
            for (int i = first; i < end; i++) {
                Card card = layout.card(i);
                boolean focus = i == highlighted && !moonlightFocused;
                box(graphics, card, focus ? selected : surface,
                        focus ? accent : !moonlight && themes[i] == current ? ready : line);
                int sampleWidth = card.width - 16, sampleX = card.x + 8;
                int sampleY = card.y + Math.max(3, card.height / 7);
                int sampleHeight = Math.min(card.height - 14 - (sampleY - card.y), card.height / 3);
                for (int band = 0; band < 5; band++) {
                    graphics.fill(sampleX + band * sampleWidth / 5, sampleY,
                            sampleX + (band + 1) * sampleWidth / 5, sampleY + sampleHeight, themes[i].swatch(band));
                }
                if (!moonlight && themes[i] == current) {
                    graphics.fill(card.x + card.width - 6, card.y + 3, card.x + card.width - 3, card.y + 6, ready);
                }
            }
            int ruleY = layout.y + 6;
            graphics.fill(layout.x - 21, ruleY, layout.x + 21, ruleY + 1, line);
            chevron(graphics, layout.x - 29, layout.y + 16, -1,
                    layout.previousPage().contains(mouseX, mouseY) ? accent : muted);
            chevron(graphics, layout.x + 29, layout.y + 16, 1,
                    layout.nextPage().contains(mouseX, mouseY) ? accent : muted);
            for (int p = 0; p < PAGE_COUNT; p++) {
                Card indicator = layout.pageIndicator(p);
                int cx = indicator.x + indicator.width / 2;
                int color = p == page ? accent : indicator.contains(mouseX, mouseY) ? muted : line;
                int halfWidth = p == page ? 4 : 1;
                graphics.fill(cx - halfWidth, layout.y + 15, cx + halfWidth + 1, layout.y + 18, color);
            }
        });
        for (int i = first; i < end; i++) {
            Card card = layout.card(i);
            String name = CraftingUiStyle.fit(font, themeName(themes[i]).getString(), card.width - 10);
            centered(graphics, font, name, card.x + card.width / 2, card.y + card.height - Math.max(11, card.height / 3),
                    text);
        }
        var lines = font.split(moonlightFocused ? Component.translatable("rsi.theme.moonlight")
                : themeName(themes[highlighted]), 74);
        int lineCount = Math.min(2, lines.size());
        int textY = layout.y - (lineCount > 1 ? 17 : 8);
        for (int i = 0; i < lineCount; i++) {
            var titleLine = lines.get(i);
            graphics.drawString(font, titleLine, layout.x - font.width(titleLine) / 2, textY + i * (font.lineHeight + 1), text, false);
        }
        centered(graphics, font, Component.translatable("rsi.theme.tree").getString(), layout.x, Math.max(4,
                layout.y - layout.radiusY - layout.cardHeight / 2 - 20), text);

        // 最底部二级入口：自定义背景 / 插入图片（按当前界面显示独立启用状态）
        if (hasMoonlight) {
            Card swatch = layout.moonlightButton(width, height);
            box(graphics, swatch, moonlightFocused ? selected : surface,
                    moonlightFocused || moonlight ? accent : line);
            int y = swatch.y + swatch.height / 2;
            graphics.fill(swatch.x + 6, y - 3, swatch.x + 12, y + 3, accent);
            if (!moonlight) graphics.fill(swatch.x + 7, y - 2, swatch.x + 11, y + 2, surface);
            String label = Component.translatable("rsi.theme.moonlight").getString() + " [M]";
            centered(graphics, font, CraftingUiStyle.fit(font, label, swatch.width - 18), swatch.x + swatch.width / 2 + 5,
                    y - font.lineHeight / 2, text);
        }
        Card edit = layout.editButton(width, height);
        boolean editing = edit.contains(mouseX, mouseY);
        box(graphics, edit, editing ? selected : surface, editing || current == CraftingUiTheme.CUSTOM ? accent : line);
        String label = Component.translatable("rsi.theme.edit_palette").getString();
        if (font.width(label + " [C]") <= edit.width - 6) label += " [C]";
        centered(graphics, font, CraftingUiStyle.fit(font, label, edit.width - 4),
                edit.x + edit.width / 2, edit.y + (edit.height - font.lineHeight) / 2 + 1, text);
        Card bgBtn = layout.backgroundButton(width, height, hasMoonlight);
        boolean bgHover = bgBtn.contains(mouseX, mouseY);
        UiBackgroundStore store = UiBackgroundStore.instance();
        boolean bgActive = store.isEnabled(bgTarget);
        UiBackgroundTemplate activeTpl = store.activeTemplate(bgTarget);
        box(graphics, bgBtn, bgHover ? selected : surface,
                bgHover ? accent : bgActive ? muted : line);
        if (bgActive) {
            graphics.fill(bgBtn.x + 6, bgBtn.y + bgBtn.height / 2 - 2,
                    bgBtn.x + 10, bgBtn.y + bgBtn.height / 2 + 2, ready);
        }
        String bgLabel = bgActive && activeTpl != null
                ? Component.translatable("rsi.bg.entry_active", activeTpl.name()).getString()
                : Component.translatable("rsi.bg.entry").getString();
        String fittedBg = CraftingUiStyle.fit(font, bgLabel, bgBtn.width - (bgActive ? 22 : 12));
        centered(graphics, font, fittedBg, bgBtn.x + bgBtn.width / 2 + (bgActive ? 3 : 0),
                bgBtn.y + (bgBtn.height - font.lineHeight) / 2 + 1,
                text);

        String hint = Component.translatable(saveFailed ? "rsi.theme.save_failed_short" : "rsi.theme.wheel_hint").getString();
        centered(graphics, font, CraftingUiStyle.fit(font, hint, Layout.panelWidth(width) - 12), layout.x,
                Math.min(height - font.lineHeight - 2, bgBtn.y + bgBtn.height + 4),
                saveFailed ? Color.ERROR.value() : muted);
        int free = width - Layout.panelWidth(width);
        if (free >= 164 && height >= 164) {
            CraftingUiTheme sample = editing ? CraftingUiTheme.CUSTOM
                    : moonlightFocused ? CraftingUiTheme.MOONLIGHT : themes[highlighted];
            sample.preview(() -> preview(graphics, font, free, height, sample));
        }
        graphics.pose().popPose();
    }

    private static void preview(GuiGraphics g, Font font, int free, int height, CraftingUiTheme theme) {
        int width = Math.min(244, free - 20), x = (free - width) / 2, y = height / 2 - 71;
        int line = Color.BORDER.value(), ink = Color.TEXT.value();
        PlanSurface.frame(g, x, y, width, 142, Color.FRAME.value() | 0xFF000000, line);
        PlanSurface.strong(g, font, themeName(theme).getString(), x + 10, y + 11, ink);
        int inner = width - 20;
        for (int i = 0; i < 5; i++) {
            g.fill(x + 10 + inner * i / 5, y + 27, x + 10 + inner * (i + 1) / 5, y + 38, theme.swatch(i));
        }
        for (int i = 0; i < 2; i++) {
            int top = y + 46 + 29 * i;
            PlanSurface.button(g, x + 10, top, inner, 25, (i == 0 ? Color.SELECTED : Color.SURFACE).value(),
                    i == 0 ? Color.ACCENT.value() : line);
            String name = Component.translatable(i == 0 ? "item.minecraft.iron_ingot" : "item.minecraft.redstone").getString();
            g.drawString(font, CraftingUiStyle.fit(font, name, inner - 64), x + 16, top + 8, ink, false);
            String count = i == 0 ? "12 / 64" : "8 / 4";
            g.drawString(font, count, x + width - 17 - font.width(count), top + 8,
                    i == 0 ? Color.READY.value() : Color.ERROR.value(), false);
        }
        int half = (inner - 6) / 2;
        PlanSurface.button(g, x + 10, y + 110, half, 21, Color.SURFACE.value(), line);
        PlanSurface.button(g, x + 16 + half, y + 110, half, 21, Color.PRIMARY.value(), Color.ACCENT.value());
        centered(g, font, Component.translatable("rsi.plan.cancel").getString(), x + 10 + half / 2, y + 116, ink);
        centered(g, font, Component.translatable("rsi.plan.confirm").getString(), x + 16 + half + half / 2, y + 116, PlanUiConfig.primaryText());
    }

    private static void box(GuiGraphics g, Card c, int fill, int border) {
        PlanSurface.button(g, c.x, c.y, c.width, c.height, fill, border);
    }

    private static void chevron(GuiGraphics g, int x, int y, int direction, int color) {
        for (int row = -3; row <= 3; row++) {
            int px = x + direction * (3 - Math.abs(row));
            g.fill(px, y + row, px + 2, y + row + 1, color);
        }
    }

    private static void centered(GuiGraphics g, Font font, String value, int x, int y, int color) {
        g.drawString(font, value, x - font.width(value) / 2, y, color, false);
    }
}
