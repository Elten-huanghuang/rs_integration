package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.DollTitle;
import com.huanghuang.rsintegration.feature.doll.LovinState;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.client.LovinTitleList.Filter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.function.BooleanSupplier;

/** The Curios inventory stays open underneath this client-only layer. */
public final class LovinTitleScreen extends Screen {
    private static final int W = 556, H = 356, PAD = 11;
    private static final int LIST_Y = 123, LIST_W = 327, ROW_H = 31, STRIDE = 34;
    private static final int GALLERY_X = 347, GALLERY_Y = 105, GALLERY_W = W - PAD - GALLERY_X, GALLERY_H = 183;
    private static final float INITIAL_YAW = 24f;
    private static final DollDisplayStyle[] STYLES = DollDisplayStyle.values();
    private final LovinTitleList list = new LovinTitleList();
    private final ListScrollState scroll = new ListScrollState();
    private final Row[] rows = new Row[6];
    private final Component[] labels = new Component[LovinState.COUNT];
    private final Component[] previews = new Component[LovinState.COUNT + 1];
    private final Component[] styles = new Component[STYLES.length];
    private final Component[] hints = {
            common("rotate"), common("rename", "Dinnerbone / Grumm"),
            common("rename", "Mini / 迷你"), common("rename", "Big / Giant / 大")
    };
    private final Component chat = common("chat"), heading = common("list"), gallery = common("styles");
    private final Component locked = common("locked"), choose = common("choose");
    private final Component wearing = text("wearing"), auto = common("wearing");
    private Component unlocked, hours;
    private ListScrollBar bar;
    private LovinState state;
    private int left, top, vw, vh, style;
    private float scale, yaw = INITIAL_YAW;
    private boolean rotating;

    private LovinTitleScreen() {
        super(text("title"));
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

    private static Component common(String key, Object... args) {
        return Component.translatable(DollTitle.KEY + key, args);
    }

    @Override
    protected void init() {
        // Keep all six rows on screen while following the player's GUI size preference.
        double guiScale = minecraft.getWindow().getGuiScale();
        double pixels = guiScale <= 1 ? 1.55 : 1.96 + (guiScale - 2) * .39;
        scale = Math.min((float) (pixels / guiScale),
                Math.min(width / (W + 10f), height / (H + 10f)));
        vw = (int) (width / scale);
        vh = (int) (height / scale);
        left = (vw - W) / 2;
        top = (vh - H) / 2;
        rotating = false;
        String player = minecraft.player == null ? minecraft.getUser().getName() : minecraft.player.getScoreboardName();
        for (int i = -1; i < labels.length; i++) {
            if (i >= 0) labels[i] = LovinTitle.label(i);
            previews[i + 1] = LovinTitle.preview(i, player);
        }
        button(W - PAD - 19, 6, 19, 18, Component.literal("×"), this::onClose, null)
                .setTooltip(Tooltip.create(common("close")));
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
        for (int i = 0; i < rows.length; i++) rows[i] = addRenderableWidget(new Row(i));
        int barWidth = ScrollBarStyle.COMPACT_WIDTH;
        bar = addRenderableWidget(new ListScrollBar(left + PAD + LIST_W - barWidth, top + LIST_Y, barWidth,
                (rows.length - 1) * STRIDE + ROW_H, scroll, this::bindRows));
        button(W - PAD - 21, GALLERY_Y + 4, 17, 17, Component.literal("↺"), () -> yaw = INITIAL_YAW, null)
                .setTooltip(Tooltip.create(common("reset")));
        for (int i = 0; i < STYLES.length; i++) {
            int id = i;
            styles[i] = common(STYLES[i].getSerializedName());
            int start = i * (GALLERY_W + 3) / STYLES.length;
            int end = (i + 1) * (GALLERY_W + 3) / STYLES.length;
            button(GALLERY_X + start, 292, end - start - 3, 17, styles[i], () -> style = id, () -> style == id);
        }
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

    private void select(int index) {
        LovinState current = LovinClient.state();
        if (!canUse(current)) return;
        if (current != state) {
            boolean unlocked = list.unlocked(index);
            sync(current);
            if (unlocked != list.unlocked(index)) return;
        }
        // Re-selecting the same title can give Lovin priority over another doll.
        list.choose(index, LovinClient::select);
    }

    private Component condition(int index) {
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
    public boolean isPauseScreen() {
        return false;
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

    private void drawPanel(GuiGraphics g, int mx, int my, float partial) {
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
        g.pose().pushPose();
        g.pose().translate(x + 9, top + 58, 0);
        float zoom = Math.min(1.5f, 325f / Math.max(1, font.width(name)));
        g.pose().scale(zoom, zoom, 1);
        g.drawString(font, name, 0, 0, 0xFFFFFFFF, true);
        g.pose().popPose();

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
        super.render(g, mx, my, partial);
        LovinTitleArt.doll(g, cx, top + GALLERY_Y + GALLERY_H / 2, GALLERY_H, yaw, STYLES[style]);
    }

    private void right(GuiGraphics g, Component message, int end, int y, int color) {
        g.drawString(font, message, end - font.width(message), y, color, false);
    }

    private Button button(int x, int y, int w, int h, Component label, Runnable press, BooleanSupplier selected) {
        return addRenderableWidget(new Button(left + x, top + y, w, h, label, b -> press.run(), n -> n.get()) {
            @Override
            protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
                boolean hot = isHovered() || isFocused() && minecraft.getLastInputType().isKeyboard();
                boolean chosen = selected != null && selected.getAsBoolean();
                boolean primary = label == CommonComponents.GUI_DONE && !CraftingUiTheme.current().usesVanillaEdges();
                int fill = primary ? Color.PRIMARY.value() : chosen ? Color.SELECTED.value()
                        : hot ? Color.HOVER.value() : Color.BUTTON.value();
                int edge = hot ? Color.TEXT.value() : chosen || primary ? Color.ACCENT.value() : Color.BORDER.value();
                LovinTitleArt.panel(g, getX(), getY(), w, h, fill, edge, 3, chosen);
                int ink = primary ? (PlanUiDraw.isLight(fill) ? 0xFF152019 : 0xFFFFFFFF)
                        : chosen ? Color.ACCENT.value() : Color.TEXT.value();
                g.drawString(font, label, getX() + (w - font.width(label)) / 2,
                        getY() + (h - font.lineHeight) / 2, ink, false);
            }
        });
    }

    private final class Row extends Button {
        private int index = -1;
        private String description;

        Row(int row) {
            super(left + PAD, top + LIST_Y + STRIDE * row, LIST_W - ScrollBarStyle.COMPACT_WIDTH - 2,
                    ROW_H, Component.empty(), ignored -> {}, DEFAULT_NARRATION);
        }

        void bind(int id) {
            index = id;
            visible = active = id >= 0;
            if (!visible) return;
            setMessage(labels[id]);
            Component tip = condition(id);
            int space = width - 14 - Math.max(font.width(auto), font.width(choose)) - 6;
            description = UiDraw.ellipsize(font, tip.getString(), space);
            setTooltip(description.equals(tip.getString()) ? null : Tooltip.create(tip));
        }

        @Override
        public void onPress() {
            if (index >= 0) select(index);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
            boolean hot = isHovered() || isFocused() && minecraft.getLastInputType().isKeyboard();
            boolean highlighted = list.displayed() == index;
            int fill = highlighted ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.SURFACE.value();
            int edge = highlighted || hot ? Color.ACCENT.value() : Color.BORDER.value();
            LovinTitleArt.panel(g, getX(), getY(), width, height, fill, edge, 3, highlighted);
            g.drawString(font, getMessage(), getX() + 7, getY() + 4, 0xFFFFFFFF, false);
            g.drawString(font, description, getX() + 7, getY() + 18, Color.MUTED.value(), false);
            boolean equipped = state.shown() == index;
            Component action = !list.unlocked(index) ? locked : !equipped ? choose
                    : state.choice() == LovinState.AUTO ? auto : wearing;
            right(g, action, getX() + width - 7, getY() + 11, equipped ? Color.READY.value() : Color.MUTED.value());
        }
    }

    private double map(double pos, boolean horizontal) {
        var w = minecraft.getWindow();
        int pixels = horizontal ? w.getWidth() : w.getHeight();
        int units = horizontal ? width : height;
        return pos * pixels / (units * w.getGuiScale() * scale);
    }

    // Render receives whole GUI units. Recover subpixel mouse coordinates so hover and clicks agree.
    private int hover(int pos, boolean horizontal) {
        var w = minecraft.getWindow();
        double raw = horizontal ? minecraft.mouseHandler.xpos() * width / w.getScreenWidth()
                : minecraft.mouseHandler.ypos() * height / w.getScreenHeight();
        return (int) Math.floor(map(pos >= 0 && Math.floor(raw) == pos ? raw : pos, horizontal));
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        double mx = map(x, true), my = map(y, false);
        if (super.mouseClicked(mx, my, button)) return true;
        rotating = button == 0 && mx >= left + GALLERY_X && mx < left + GALLERY_X + GALLERY_W
                && my >= top + GALLERY_Y && my < top + GALLERY_Y + GALLERY_H;
        return rotating;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (rotating && button == 0) {
            yaw = (float) ((yaw + map(dx, true) * 1.4) % 360);
            return true;
        }
        return super.mouseDragged(map(x, true), map(y, false), button, map(dx, true), map(dy, false));
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        boolean drag = rotating;
        rotating = false;
        boolean released = super.mouseReleased(map(x, true), map(y, false), button);
        if (button == 0) bar.mouseReleased(map(x, true), map(y, false), button);
        return released || drag;
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        double mx = map(x, true) - left, my = map(y, false) - top;
        if (mx >= PAD && mx < PAD + LIST_W && my >= LIST_Y && my < LIST_Y + rows.length * STRIDE) {
            scroll.scroll(-(int) Math.signum(delta));
            bindRows();
            return true;
        }
        return super.mouseScrolled(mx + left, my + top, delta);
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        int step = switch (key) {
            case GLFW.GLFW_KEY_PAGE_UP -> -rows.length;
            case GLFW.GLFW_KEY_PAGE_DOWN -> rows.length;
            case GLFW.GLFW_KEY_UP -> getFocused() == rows[0] ? -1 : 0;
            case GLFW.GLFW_KEY_DOWN -> getFocused() == rows[rows.length - 1] ? 1 : 0;
            default -> 0;
        };
        if (step != 0) {
            int previous = scroll.offset();
            scroll.scroll(step);
            if (previous != scroll.offset()) {
                bindRows();
                return true;
            }
        }
        return super.keyPressed(key, scanCode, modifiers);
    }
}
