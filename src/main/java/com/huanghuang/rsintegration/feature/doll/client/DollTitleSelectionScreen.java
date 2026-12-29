package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.client.gui.style.ListScrollState;
import com.huanghuang.rsintegration.client.gui.style.ScrollBarStyle;
import com.huanghuang.rsintegration.client.ui.UiDraw;
import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;

import java.util.function.BiFunction;
import java.util.function.IntFunction;

/** 两种六行头衔列表的固定布局与行控件；筛选、解锁和真实选择仍由对应玩偶维护。 */
abstract class DollTitleSelectionScreen extends DollGalleryScreen {
    static final int LIST_Y = 123, ROW_H = 31, STRIDE = 34, GALLERY_Y = 105, GALLERY_H = 183;
    static final float INITIAL_YAW = 24f;
    static final DollDisplayStyle[] STYLES = DollDisplayStyle.values();

    protected final ListScrollState scroll = new ListScrollState();
    protected final TitleRow[] rows = new TitleRow[6];
    protected final Component[] labels, previews;
    protected final Component[] styles = new Component[STYLES.length];
    protected int style;
    private final Component locked = common("locked"), choose = common("choose"), auto = common("wearing");
    private final Component wearing;

    protected DollTitleSelectionScreen(Component title, int titleCount, Component wearing) {
        super(title, INITIAL_YAW, true);
        labels = new Component[titleCount];
        previews = new Component[titleCount + 1];
        this.wearing = wearing;
    }

    @Override protected final int galleryY() { return GALLERY_Y; }
    @Override protected final int galleryH() { return GALLERY_H; }

    protected final void initTitles(IntFunction<Component> label, BiFunction<Integer, String, Component> preview) {
        String player = minecraft.player == null ? minecraft.getUser().getName() : minecraft.player.getScoreboardName();
        for (int i = -1; i < labels.length; i++) {
            if (i >= 0) labels[i] = label.apply(i);
            previews[i + 1] = preview.apply(i, player);
        }
        button(W - PAD - 19, 6, 19, 18, Component.literal("×"), this::onClose, null)
                .setTooltip(Tooltip.create(common("close")));
    }

    protected final void initTitleRows(Runnable changed) {
        for (int i = 0; i < rows.length; i++) rows[i] = addRenderableWidget(new TitleRow(i));
        initListScroll(scroll, rows, LIST_Y, ROW_H, STRIDE, changed);
        button(W - PAD - 21, GALLERY_Y + 4, 17, 17, Component.literal("↺"), () -> yaw = INITIAL_YAW, null)
                .setTooltip(Tooltip.create(common("reset")));
        for (int i = 0; i < STYLES.length; i++) {
            int id = i;
            styles[i] = common(STYLES[i].getSerializedName());
            int start = i * (GALLERY_W + 3) / STYLES.length;
            int end = (i + 1) * (GALLERY_W + 3) / STYLES.length;
            button(GALLERY_X + start, 292, end - start - 3, 17, styles[i], () -> style = id, () -> style == id);
        }
    }

    protected final void drawChatPreview(GuiGraphics g, int x, Component name) {
        g.pose().pushPose();
        g.pose().translate(x + 9, top + 58, 0);
        float zoom = Math.min(1.5f, 325f / Math.max(1, font.width(name)));
        g.pose().scale(zoom, zoom, 1);
        g.drawString(font, name, 0, 0, 0xFFFFFFFF, true);
        g.pose().popPose();
    }

    protected abstract Component condition(int index);
    protected abstract void select(int index);
    protected abstract int displayed();
    protected abstract int shown();
    protected abstract boolean isUnlocked(int index);
    protected abstract boolean automatic();

    protected final class TitleRow extends Button {
        private int index = -1;
        private String description;

        TitleRow(int row) {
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

        @Override public void onPress() { if (index >= 0) select(index); }

        @Override
        protected void renderWidget(GuiGraphics g, int mx, int my, float partial) {
            boolean hot = WidgetHighlight.visible(this), highlighted = displayed() == index;
            int fill = highlighted ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.SURFACE.value();
            int edge = highlighted || hot ? Color.ACCENT.value() : Color.BORDER.value();
            drawControlSurface(g, getX(), getY(), width, height, fill, edge, highlighted);
            g.drawString(font, getMessage(), getX() + 7, getY() + 4, 0xFFFFFFFF, false);
            g.drawString(font, description, getX() + 7, getY() + 18, Color.MUTED.value(), false);
            boolean equipped = shown() == index;
            Component action = !isUnlocked(index) ? locked : !equipped ? choose : automatic() ? auto : wearing;
            right(g, action, getX() + width - 7, getY() + 11, equipped ? Color.READY.value() : Color.MUTED.value());
        }
    }
}
