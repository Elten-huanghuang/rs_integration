package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.doll.LovinState;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.client.LovinTitleList.Filter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;


/** 仅在客户端叠加头衔页，保留下层 Curios 物品栏。 */
public final class LovinTitleScreen extends DollTitleSelectionScreen {
    private final LovinTitleList list = new LovinTitleList();
    private final Component[] hints = {
            common("rotate"), common("rename", "Dinnerbone / Grumm"),
            common("rename", "Mini / 迷你"), common("rename", "Big / Giant / 大")
    };
    private final Component chat = common("chat"), heading = common("list"), gallery = common("styles");
    private Component unlocked, hours;
    private LovinState state;

    private LovinTitleScreen() {
        super(text("title"), LovinState.COUNT, text("wearing"));
    }

    public static void open() {
        Minecraft client = Minecraft.getInstance();
        if (client.player != null && RsiItems.LOVIN_DOLL.isPresent()
                && !(client.screen instanceof LovinTitleScreen) && canUse(LovinClient.state())) {
            client.pushGuiLayer(new LovinTitleScreen());
        }
    }

    private static boolean canUse(LovinState state) {
        return state.active() && state.wearing();
    }

    private static Component text(String key, Object... args) {
        return Component.translatable("screen.rs_integration.lovin." + key, args);
    }


    @Override
    protected float preferredScale() {
        // Lovin 保留原来的目标像素密度及六行布局，不切换到 Goose 的预览字体比例。
        double guiScale = minecraft.getWindow().getGuiScale();
        double pixels = guiScale <= 1 ? 1.55 : 1.96 + (guiScale - 2) * .39;
        return (float) (pixels / guiScale);
    }

    @Override
    protected void init() {
        initViewport();
        initTitles(LovinTitle::label, LovinTitle::preview);

        int x = PAD;
        for (Filter filter : Filter.values()) {
            Component label = text("filter." + filter.key);
            int w = Math.max(32, font.width(label) + 13);
            button(x, GALLERY_Y, w, 15, label, () -> {
                list.filter(filter);
                updateRows(true);
            }, () -> list.filter() == filter);
            x += w + 3;
        }
        initTitleRows(this::bindRows);

        button(PAD, H - 22, 64, 17, common("auto"), () -> select(LovinState.AUTO),
                () -> state.choice() == LovinState.AUTO);
        button(PAD + 68, H - 22, 64, 17, common("hidden"), () -> select(LovinState.HIDDEN),
                () -> state.choice() == LovinState.HIDDEN);
        button(W - PAD - 56, H - 22, 56, 17, CommonComponents.GUI_DONE, this::onClose, null);
        sync(LovinClient.state());
    }

    private void sync(LovinState next) {
        boolean initial = state == null;
        state = next;
        list.sync(next.availableTitles(), next.unlocked(), next.shown());
        unlocked = text("unlocked", list.unlockedCount(), list.total());
        hours = text("hours", next.ticks() / 72_000L);
        updateRows(initial);
    }

    private void updateRows(boolean reveal) {
        scroll.range(list.size(), rows.length);
        if (reveal) scroll.offset(list.initialOffset());
        bar.visible = scroll.maximum() > 0;
        bindRows();
    }

    private void bindRows() {
        for (int i = 0; i < rows.length; i++) rows[i].bind(list.titleAt(scroll.offset() + i));
    }

    @Override protected void select(int index) {
        LovinState current = LovinClient.state();
        if (!canUse(current)) return;
        if (current != state) {
            boolean unlocked = list.unlocked(index);
            sync(current);
            if (unlocked != list.unlocked(index)) return;
        }
        // 重新选择同一头衔可以让 Lovin 优先于其他玩偶显示。
        list.choose(index, LovinClient::select);
    }

    @Override protected int displayed() { return list.displayed(); }
    @Override protected int shown() { return state.shown(); }
    @Override protected boolean isUnlocked(int index) { return list.unlocked(index); }
    @Override protected boolean automatic() { return state.choice() == LovinState.AUTO; }

    @Override protected Component condition(int index) {
        String key = "condition." + index;
        return switch (index) {
            case 13 -> text(key, Integer.bitCount(state.availableFoods() & LovinTitleList.ORDINARY));
            case 15 -> text(key, state.hoursRequired());
            case 16 -> text(key, state.booksRequired());
            case 17 -> text(key, state.deathsRequired());
            default -> text(key);
        };
    }

    @Override
    public void tick() {
        if (!canUse(LovinClient.state())) onClose();
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partial) {
        LovinState current = LovinClient.state();
        if (current != state) sync(current);
        int mx = hover(mouseX, true), my = hover(mouseY, false);
        g.pose().pushPose();
        try {
            g.pose().scale(scale, scale, 1);
            CraftingUiTheme.withScope(null, () -> g.drawManaged(() -> drawPanel(g, mx, my, partial)));
        } finally {
            g.pose().popPose();
        }
    }

    @Override
    protected void drawPanel(GuiGraphics g, int mx, int my, float partial) {
        int x = left + PAD, right = left + W - PAD;
        int ink = Color.TEXT.value(), muted = Color.MUTED.value();
        int rim = CraftingUiTheme.current().usesVanillaEdges() ? 2 : 1;
        g.fill(0, 0, vw + 1, vh + 1, Color.SHADOW.value());
        LovinTitleArt.panel(g, left, top, W, H, Color.FRAME.value(), Color.NODE_BORDER.value(), 8, false);
        g.drawString(font, title, x, top + 11, ink, false);
        g.fill(left + rim, top + 30, left + W - rim, top + 31, Color.BORDER.value());

        LovinTitleArt.banner(g, x, top + 36, W - PAD * 2, 46);
        g.drawString(font, chat, x + 9, top + 44, 0xFFF3F5FF, false);
        Component name = previews[list.displayed() + 1];
        drawChatPreview(g, x, name);

        g.drawString(font, heading, x, top + 91, ink, false);
        right(g, unlocked, x + LIST_W, top + 91, muted);
        g.drawString(font, gallery, left + GALLERY_X, top + 91, ink, false);
        right(g, styles[style], right, top + 91, muted);
        LovinTitleArt.stage(g, left + GALLERY_X, top + GALLERY_Y, GALLERY_W, GALLERY_H);
        int cx = left + GALLERY_X + GALLERY_W / 2;
        Component tip = hints[style];
        g.drawString(font, tip, cx - font.width(tip) / 2, top + 314, muted, false);
        g.fill(left + rim, top + H - 27, left + W - rim, top + H - 26, Color.BORDER.value());
        right(g, hours, right - 62, top + H - 18, muted);
        renderWidgets(g, mx, my, partial);
        LovinTitleArt.doll(g, cx, top + GALLERY_Y + GALLERY_H / 2, GALLERY_H, yaw, STYLES[style]);
    }

    @Override
    protected boolean primaryDoneButton() {
        return !CraftingUiTheme.current().usesVanillaEdges();
    }

    @Override
    protected int primaryTextColor(int fill) {
        return PlanUiDraw.isLight(fill) ? 0xFF152019 : 0xFFFFFFFF;
    }

    @Override
    protected void drawControlSurface(GuiGraphics g, int x, int y, int w, int h, int fill, int edge, boolean chosen) {
        LovinTitleArt.panel(g, x, y, w, h, fill, edge, 3, chosen);
    }

    // 绘制入口只提供整数坐标，恢复小数部分使悬停和点击位置一致。
    private int hover(int pos, boolean horizontal) {
        var w = minecraft.getWindow();
        double raw = horizontal ? minecraft.mouseHandler.xpos() * width / w.getScreenWidth()
                : minecraft.mouseHandler.ypos() * height / w.getScreenHeight();
        return (int) Math.floor(map(pos >= 0 && Math.floor(raw) == pos ? raw : pos, horizontal));
    }

}
