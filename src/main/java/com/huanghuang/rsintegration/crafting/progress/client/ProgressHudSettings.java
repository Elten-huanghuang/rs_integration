package com.huanghuang.rsintegration.crafting.progress.client;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.client.ui.CloseToGame;
import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ControlCenterScreen;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;

import java.util.function.DoubleConsumer;

/** Preview in normal HUD coordinates. Only commit the draft when Done is pressed. */
public final class ProgressHudSettings extends ControlCenterScreen {
    private static final int W = 204, H = 211;
    private int left, top;
    private double px = CraftProgressPresentation.horizontalPosition();
    private double py = CraftProgressPresentation.verticalPosition();
    private double zoom = RSIntegrationConfig.PROGRESS_HUD_SCALE.get();
    private boolean plan = PlanningProgressOverlay.isVisible();
    private boolean execution = CraftProgressTracker.isVisible();
    private boolean right = px < .5;

    private ProgressHudSettings() {
        super(Component.translatable("rsi.hud.position"));
    }

    public static void open() {
        if (RSIntegrationConfig.CLIENT_SPEC.isLoaded()) Minecraft.getInstance().pushGuiLayer(new ProgressHudSettings());
    }

    @Override public void onClose() {
        minecraft.popGuiLayer();
    }

    private void save() {
        RSIntegrationConfig.PLANNING_HUD_VISIBLE.set(plan);
        RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.set(px);
        RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.set(py);
        RSIntegrationConfig.PROGRESS_HUD_SCALE.set(zoom);
        RSIntegrationConfig.saveClientConfig();
        if (execution != CraftProgressTracker.isVisible()) CraftProgressTracker.toggleVisible();
        onClose();
    }

    @Override protected void initCenter() {
        left = right ? canvasWidth() - W - 12 : 12;
        top = (canvasHeight() - H) / 2;
        int x = left + 12;
        addRenderableWidget(new FlatButton(left + W - 52, top + 5, 20, 20, Component.translatable("rsi.hud.side"),
                b -> { right = !right; rebuildWidgets(); }).tool(PlanControlIcon.SWAP));
        addRenderableWidget(new FlatButton(left + W - 28, top + 5, 20, 20, Component.translatable("rsi.control_center.close.title"),
                b -> {
                    minecraft.popGuiLayer();
                    CloseToGame.close(minecraft);
                }).tool(PlanControlIcon.CLOSE));
        addRenderableWidget(new FlatButton(x, top + 32, 87, 20, Component.translatable("rsi.planning.tasks.hud_label"),
                b -> { plan = !plan; ((FlatButton)b).toggle(plan); }).toggle(plan));
        addRenderableWidget(new FlatButton(x + 93, top + 32, 87, 20, Component.translatable("rsi.monitor.hud_label"),
                b -> { execution = !execution; ((FlatButton)b).toggle(execution); }).toggle(execution));
        addRenderableWidget(new Slider(x, top + 60, "rsi.hud.x", px, 0, 1, v -> px = v));
        addRenderableWidget(new Slider(x, top + 98, "rsi.hud.y", py, 0, 1, v -> py = v));
        addRenderableWidget(new Slider(x, top + 136, "rsi.hud.scale", zoom, .75, 1.5, v -> zoom = v));
        addRenderableWidget(new FlatButton(x, top + H - 33, 87, 21, Component.translatable("controls.reset"), b -> {
            px = RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.getDefault();
            py = RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.getDefault();
            zoom = RSIntegrationConfig.PROGRESS_HUD_SCALE.getDefault();
            rebuildWidgets();
        }));
        addRenderableWidget(new FlatButton(x + 93, top + H - 33, 87, 21, Component.translatable("gui.done"), b -> save())
                .dot(Color.READY.value()));
    }

    @Override protected Rect2i centerBounds() { return new Rect2i(left, top, W, H); }

    @Override protected boolean centerMouseClicked(double x, double y, int button) {
        if (button == 0 && (x < left || x >= left + W || y < top || y >= top + H)) {
            onClose();
            return true;
        }
        return super.centerMouseClicked(x, y, button);
    }

    @Override protected void renderUnderlay(GuiGraphics g) {
        g.fill(0, 0, width, height, 0xa0000000);
        if (plan || execution) CraftProgressHud.preview(g, px, py, zoom, plan, execution);
    }

    @Override protected void renderCenter(GuiGraphics g, int mx, int my, float pt) {
        g.pose().pushPose();
        try {
            g.pose().translate(0, 0, UiDepth.PROGRESS_SETTINGS);
            if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                PlanSurface.frame(g, left, top, W, H, Color.PANEL.value(), Color.BORDER.value());
                // Vanilla sliders blit immediately, before the managed panel batch would flush.
                g.flush();
            } else PlanSurface.card(g, left, top, W, H, Color.PANEL.value(), Color.ACTIVE_BORDER.value(), false);
            PlanSurface.strong(g, font, title.getString(), left + 12, top + 10, Color.TEXT.value());
            renderWidgets(g, mx, my, pt);
        } finally {
            g.pose().popPose();
        }
    }

    private final class Slider extends AbstractSliderButton {
        private final Component label;
        private final double min, range;
        private final DoubleConsumer changed;
        private String percent;

        Slider(int x, int y, String key, double initial, double min, double max, DoubleConsumer changed) {
            super(x, y + (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 6 : 0), W - 24,
                    CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 20 : 32,
                    Component.empty(), (initial - min) / (max - min));
            label = Component.translatable(key);
            this.min = min;
            this.range = max - min;
            this.changed = changed;
            updateMessage();
        }

        @Override protected void applyValue() { changed.accept(min + value * range); }
        @Override protected void updateMessage() {
            percent = Math.round((min + value * range) * 100) + "%";
            setMessage(label.copy().append(" " + percent));
        }

        @Override public void renderWidget(GuiGraphics g, int mx, int my, float pt) {
            if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                super.renderWidget(g, mx, my, pt);
                return;
            }
            int x = getX(), y = getY() + 23;
            int thumb = x + 4 + (int) Math.round(value * (width - 8));
            g.drawString(font, label, x, getY() + 3, Color.TEXT.value(), false);
            g.drawString(font, percent, x + width - font.width(percent), getY() + 3, Color.ACCENT.value(), false);
            g.fill(x, y - 1, x + width, y + 1, Color.BORDER.value());
            g.fill(x, y - 1, thumb, y + 1, Color.ACCENT.value());
            PlanControlIcon.DISC.paint(g, thumb, y, WidgetHighlight.visible(this) ? 12 : 10, Color.ACCENT.value());
        }
    }
}
