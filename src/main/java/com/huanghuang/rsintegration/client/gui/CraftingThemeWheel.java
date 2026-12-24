package com.huanghuang.rsintegration.client.gui;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.client.gui.style.CraftingUiStyle;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;

/** 固定深色轮盘，圆心展示候选主题，悬停不改变外圈的对比度。 */
public final class CraftingThemeWheel {
    private static final CraftingUiTheme[] THEMES = Arrays.stream(CraftingUiTheme.values())
            .sorted(Comparator.comparingInt(theme -> switch (theme) {
                case CLASSIC -> 0;
                case MOONLIGHT -> 1;
                case CUSTOM -> 3;
                default -> 2;
            }))
            .toArray(CraftingUiTheme[]::new);
    public static int themeCount() { return THEMES.length; }
    static CraftingUiTheme theme(int index) { return THEMES[index]; }
    static int indexOf(CraftingUiTheme theme) {
        for (int i = 0; i < THEMES.length; i++) if (THEMES[i] == theme) return i;
        return 0;
    }
    public static final int PAGE_SIZE = 6;
    public static final int PAGE_COUNT = (THEMES.length + PAGE_SIZE - 1) / PAGE_SIZE;
    public record Card(int x, int y, int width, int height) {
        public boolean contains(double mouseX, double mouseY) {
            return mouseX >= x && mouseX < x + width && mouseY >= y && mouseY < y + height;
        }
    }

    static Component themeName(CraftingUiTheme theme) {
        return Component.translatable("config.rs_integration.crafting_theme." + theme.name().toLowerCase(Locale.ROOT));
    }

    public record Layout(int x, int y, int radiusX, int radiusY, int cardWidth, int cardHeight) {
        public static Layout forViewport(int width, int height) {
            int cw = Math.min(96, width / 4 - 6);
            int ch = Math.min(36, Math.max(22, (height - 50) / 7));
            int rx = Math.min(204, (int) ((width - cw - 20) / Math.sqrt(3)));
            int ry = Math.min(122, (height - 64 - ch) / 2);
            return new Layout(width / 2, height / 2 - 7, rx, ry, cw, ch);
        }
        public UiRect preview() {
            int w = Math.min(182, 2 * (pointX(1) - x) - cardWidth - 16);
            int h = Math.min(98, 2 * radiusY - cardHeight - 26);
            return new UiRect(x - w / 2, y - h / 2 - 9, w, h);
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
        private int pageY() { return preview().bottom() + 3; }
        public Card previousPage() { return new Card(x - 40, pageY(), 16, 14); }
        public Card nextPage() { return new Card(x + 24, pageY(), 16, 14); }
        public Card pageIndicator(int page) { return new Card(x - PAGE_COUNT * 8 + page * 16 + 2, pageY(), 12, 14); }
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
            int groupW = Math.min(332, viewportWidth - 20);
            int btnY = Math.min(viewportHeight - 32, y + radiusY + cardHeight / 2 + 7);
            return new Card(x - groupW / 2, btnY, (groupW - 4) / 2, 18);
        }

        public Card backgroundButton(int width, int height, UiBackgroundTarget target) {
            return backgroundButton(width, height, target == UiBackgroundTarget.PLAN);
        }

        public Card backgroundButton(int width, int height, boolean hasMoonlight) {
            return customBackgroundButton(width, height);
        }
    }

    private Layout layout = Layout.forViewport(320, 180);
    public Layout layout() { return layout; }
    private int cachedWidth, cachedHeight;
    private final int[] points = new int[480];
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
        resize(width, height);
        graphics.pose().pushPose();
        try {
            graphics.pose().translate(0, 0, UiDepth.THEME);
            CraftingUiTheme.OBSIDIAN.preview(() -> drawWheel(graphics, font, width, height, bgTarget,
                    highlighted, current, saveFailed, mouseX, mouseY));
        } finally {
            graphics.pose().popPose();
        }
    }

    private void drawWheel(GuiGraphics graphics, Font font, int width, int height, UiBackgroundTarget bgTarget,
                           int highlighted, CraftingUiTheme current, boolean saveFailed, int mouseX, int mouseY) {
        CraftingUiTheme[] themes = THEMES;
        int line = Color.NODE_BORDER.value(), accent = Color.ACCENT.value(CraftingUiTheme.BRASS_WORKS);
        int text = Color.TEXT.value(), muted = Color.MUTED.value();
        int surface = Color.SURFACE.value(), selected = Color.HOVER.value(), ready = Color.READY.value();
        int page = highlighted / PAGE_SIZE;
        int first = page * PAGE_SIZE, end = Math.min(themes.length, first + PAGE_SIZE);
        int pageY = layout.pageY() + 7;
        graphics.drawManaged(() -> {
            graphics.fill(0, 0, width, height, PlanUiDraw.withAlpha(Color.BACKGROUND.value(), 0xB0));
            int ring = PlanUiDraw.withAlpha(muted, 0x80);
            for (int i = 0; i < points.length; i += 2) {
                int px = points[i], py = points[i + 1];
                graphics.fill(px, py, px + 1, py + 1, ring);
            }
            for (int i = first; i < end; i++) {
                Card card = layout.card(i);
                boolean focus = i == highlighted;
                box(graphics, card, focus ? selected : surface,
                        focus ? accent : themes[i] == current ? ready : line);
                CraftingUiTheme theme = themes[i];
                theme.preview(() -> ThemePreview.swatches(graphics, card.x + 10, card.y + 4,
                        card.width - 20, Math.min(10, card.height - 17)));
                if (themes[i] == current) {
                    graphics.fill(card.x + card.width - 6, card.y + 3, card.x + card.width - 3, card.y + 6, ready);
                }
            }
            chevron(graphics, layout.x - 32, pageY, -1,
                    layout.previousPage().contains(mouseX, mouseY) ? accent : muted);
            chevron(graphics, layout.x + 32, pageY, 1,
                    layout.nextPage().contains(mouseX, mouseY) ? accent : muted);
            for (int p = 0; p < PAGE_COUNT; p++) {
                Card indicator = layout.pageIndicator(p);
                int cx = indicator.x + indicator.width / 2;
                int color = p == page ? accent : indicator.contains(mouseX, mouseY) ? muted : line;
                int halfWidth = p == page ? 4 : 1;
                graphics.fill(cx - halfWidth, pageY - 1, cx + halfWidth + 1, pageY + 2, color);
            }
        });
        for (int i = first; i < end; i++) {
            Card card = layout.card(i);
            String name = CraftingUiStyle.fit(font, themeName(themes[i]).getString(), card.width - 10);
            centered(graphics, font, name, card.x + card.width / 2, card.y + card.height - Math.max(11, card.height / 3),
                    i == highlighted ? accent : text);
        }
        centered(graphics, font, Component.translatable("rsi.theme.tree").getString(), layout.x, Math.max(4,
                layout.y - layout.radiusY - layout.cardHeight / 2 - 20), text);

        // 最底部二级入口：自定义背景 / 插入图片（按当前界面显示独立启用状态）
        Card edit = layout.editButton(width, height);
        boolean editing = edit.contains(mouseX, mouseY);
        box(graphics, edit, editing ? selected : surface, editing || current == CraftingUiTheme.CUSTOM ? accent : line);
        String label = Component.translatable("rsi.theme.edit_palette").getString();
        if (font.width(label + " [C]") <= edit.width - 6) label += " [C]";
        centered(graphics, font, CraftingUiStyle.fit(font, label, edit.width - 4),
                edit.x + edit.width / 2, edit.y + (edit.height - font.lineHeight) / 2 + 1, text);
        Card bgBtn = layout.backgroundButton(width, height, bgTarget);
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
        centered(graphics, font, CraftingUiStyle.fit(font, hint, width - 12), layout.x,
                Math.min(height - font.lineHeight - 2, bgBtn.y + bgBtn.height + 4),
                saveFailed ? Color.ERROR.value() : muted);
        CraftingUiTheme sample = editing ? CraftingUiTheme.CUSTOM : themes[highlighted];
        sample.preview(() -> ThemePreview.draw(graphics, font, layout.preview(), themeName(sample).getString(),
                bgTarget == UiBackgroundTarget.CONTROL_CENTER, null));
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
