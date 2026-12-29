package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.GooseState;
import com.huanghuang.rsintegration.feature.doll.GooseTitle;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Unified RSI PlanSurface title and doll-gallery overlay for the Goose Doll (matching DollTitleScreen & LovinTitleScreen). */
public final class GooseTitleScreen extends DollTitleSelectionScreen {
    private static final int ALL_MASK = (1 << GooseState.TITLE_COUNT) - 1;
    // Basic milestones (0..5: first, 10/25/50/100, 25%); special feats & high tiers are bits 6..21.
    private static final int SPECIAL_MASK = ALL_MASK & ~((1 << 6) - 1);

    private enum Filter {
        ALL("all"), UNLOCKED("unlocked"), SPECIAL("special");
        final String key;
        Filter(String key) { this.key = key; }
    }

    private final Component[] hints = {
            common("rotate"),
            common("rename", "Dinnerbone / Grumm / 倒立"),
            common("rename", "Mini / 迷你"),
            common("rename", "Big / Giant / 巨大 / 大")
    };
    private final Component chat = common("chat"), heading = common("list"), gallery = common("styles");

    private Filter filter = Filter.ALL;
    private int preview = GooseState.HIDDEN;
    private Component unlockedLabel, collectedFooter;
    private GooseState state;

    private GooseTitleScreen() {
        super(text("title"), GooseState.TITLE_COUNT, text("wearing"));
    }

    public static void open() {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null && RsiItems.GOOSE_DOLL.isPresent()
                && !(client.screen instanceof GooseTitleScreen) && canUse(GooseClient.state())) {
            client.pushGuiLayer(new GooseTitleScreen());
        }
    }

    private static boolean canUse(GooseState state) {
        return state.active() && state.wearing();
    }

    static String formatNumber(double value) {
        if (!Double.isFinite(value)) return "0";
        BigDecimal rounded = BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return rounded.compareTo(BigDecimal.ZERO) == 0 ? "0" : rounded.toPlainString();
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("screen.rs_integration.goose." + key, args);
    }


    @Override
    protected void init() {
        initViewport();

        initTitles(GooseTitle::label, GooseTitle::preview);

        int fx = PAD;
        for (Filter f : Filter.values()) {
            Component label = text("filter_title." + f.key);
            int w = Math.max(32, font.width(label) + 13);
            button(fx, GALLERY_Y, w, 15, label, () -> {
                filter = f;
                updateRows(true);
            }, () -> filter == f);
            fx += w + 3;
        }

        initTitleRows(this::bindRows);

        button(PAD, H - 22, 64, 17, common("auto"), () -> select(GooseState.AUTO),
                () -> state != null && state.choice() == GooseState.AUTO);
        button(PAD + 68, H - 22, 64, 17, common("hidden"), () -> select(GooseState.HIDDEN),
                () -> state != null && state.choice() == GooseState.HIDDEN);
        button(PAD + 136, H - 22, 60, 17, text("book"), () -> GooseBookScreen.open(this::onClose), null);
        button(W - PAD - 56, H - 22, 56, 17, CommonComponents.GUI_DONE, this::onClose, null);

        sync(GooseClient.state());
    }

    private int visibleMask() {
        int unlocked = state == null ? 0 : (state.unlocked() & ALL_MASK);
        return switch (filter) {
            case ALL -> ALL_MASK;
            case UNLOCKED -> unlocked;
            case SPECIAL -> SPECIAL_MASK;
        };
    }

    private int titleAt(int row) {
        int mask = visibleMask();
        if (row < 0 || row >= Integer.bitCount(mask)) return -1;
        for (int i = 0; i < row; i++) mask &= mask - 1;
        return Integer.numberOfTrailingZeros(mask);
    }

    @Override protected boolean isUnlocked(int index) {
        return state != null && index >= 0 && index < GooseState.TITLE_COUNT
                && (state.unlocked() & (1 << index)) != 0;
    }

    @Override protected int displayed() {
        if (preview >= 0 && preview < GooseState.TITLE_COUNT) return preview;
        return state == null ? GooseState.HIDDEN : state.shown();
    }

    private void sync(GooseState next) {
        boolean initial = state == null;
        state = next;
        if (preview >= 0 && isUnlocked(preview)) preview = GooseState.HIDDEN;
        unlockedLabel = text("unlocked", Integer.bitCount(next.unlocked() & ALL_MASK), GooseState.TITLE_COUNT);
        collectedFooter = text("collected_footer", next.collected(), next.total());
        updateRows(initial);
    }

    private void updateRows(boolean reveal) {
        int mask = visibleMask();
        scroll.range(Integer.bitCount(mask), rows.length);
        if (reveal) {
            int current = displayed();
            int initialOffset = current >= 0 && (mask & (1 << current)) != 0
                    ? Math.max(0, Integer.bitCount(mask & ((1 << current) - 1)) - 2) : 0;
            scroll.offset(initialOffset);
        }
        bar.visible = scroll.maximum() > 0;
        bindRows();
    }

    private void bindRows() {
        for (int i = 0; i < rows.length; i++) rows[i].bind(titleAt(scroll.offset() + i));
    }

    @Override protected void select(int index) {
        GooseState current = GooseClient.state();
        if (!canUse(current)) return;
        if (!current.equals(state)) sync(current);
        if (index != GooseState.AUTO && index != GooseState.HIDDEN) {
            if (!isUnlocked(index)) {
                preview = index;
                return;
            }
        }
        preview = GooseState.HIDDEN;
        GooseClient.select(index);
    }

    @Override protected int shown() { return state == null ? GooseState.HIDDEN : state.shown(); }
    @Override protected boolean automatic() { return state != null && state.choice() == GooseState.AUTO; }

    @Override protected Component condition(int index) {
        if (index == 17 && state != null) {
            return Component.translatable("screen.rs_integration.goose.title.17.condition.dynamic",
                    formatNumber(state.awakeningRatio() * 100.0));
        }
        return Component.translatable("screen.rs_integration.goose.title." + index + ".condition");
    }

    @Override
    public void tick() {
        if (!canUse(GooseClient.state())) onClose();
    }

    @Override
    protected void beforeRender() {
        GooseState current = GooseClient.state();
        if (!current.equals(state)) sync(current);
    }

    @Override
    protected void drawPanel(GuiGraphics g, int mx, int my, float partial) {
        int x = left + PAD, right = left + W - PAD;
        int ink = Color.TEXT.value(), muted = Color.MUTED.value();

        drawFrameShell(g);

        GooseTitleArt.banner(g, x, top + 36, W - PAD * 2, 46);
        g.drawString(font, chat, x + 9, top + 44, 0xFFF3F5FF, false);
        int shownIndex = displayed();
        Component name = previews[Math.max(0, Math.min(previews.length - 1, shownIndex + 1))];
        drawChatPreview(g, x, name);

        PlanSurface.strong(g, font, heading.getString(), x, top + 91, ink);
        right(g, unlockedLabel, x + LIST_W, top + 91, muted);
        PlanSurface.strong(g, font, gallery.getString(), left + GALLERY_X, top + 91, ink);
        right(g, styles[style], right, top + 91, muted);

        LovinTitleArt.stage(g, left + GALLERY_X, top + GALLERY_Y, GALLERY_W, GALLERY_H);
        int cx = left + GALLERY_X + GALLERY_W / 2;
        Component tip = hints[style];
        g.drawString(font, UiDraw.ellipsize(font, tip.getString(), GALLERY_W),
                cx - Math.min(GALLERY_W, font.width(tip)) / 2, top + 314, muted, false);

        right(g, collectedFooter, right - 62, top + H - 18, state != null && state.awake() ? Color.READY.value() : muted);

        renderWidgets(g, mx, my, partial);
        GooseTitleArt.doll(g, cx, top + GALLERY_Y + GALLERY_H / 2, GALLERY_H, yaw, STYLES[style]);
    }

}
