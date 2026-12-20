package com.huanghuang.rsintegration.mods.aetherworks.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ThemedPopupScreen;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

/** 天华砧温控与自动补货配置界面（手持工匠锤潜行右键天华砧打开），使用独立主题。 */
@OnlyIn(Dist.CLIENT)
public final class AnvilConfigScreen extends ThemedPopupScreen {

    private static final int SEGMENTS = 96;
    private static final float[] CX = new float[SEGMENTS + 1], CY = new float[SEGMENTS + 1];
    static {
        for (int i = 0; i <= SEGMENTS; i++) {
            double angle = i * Math.PI / SEGMENTS;
            CX[i] = -(float) Math.cos(angle);
            CY[i] = -(float) Math.sin(angle);
        }
    }
    private BlockEntity forge;
    private int nextProbe;
    private double heat = Double.NaN;
    private int settingsX;
    private int inputX;
    private int inputW;
    private int minRowY;
    private int maxRowY;

    private PlanFlatEditBox tempMinField;
    private PlanFlatEditBox tempMaxField;
    private Integer minValue;
    private Integer maxValue;
    private FlatButton saveButton;
    private FlatButton autoRefillButton;
    private FlatButton leverControlButton;
    private boolean leverControl;
    private boolean autoRefill;

    public AnvilConfigScreen() {
        super(Component.translatable("rsi.aetherworks.config.title"), UiBackgroundTarget.AETHERWORKS_ANVIL, 482, 226);
        this.leverControl = LeverBinder.isLeverControlEnabled();
        this.autoRefill = LeverBinder.isAutoRefillEnabled();
    }

    @Override
    protected void initPopup() {
        settingsX = panel.x() + Math.max(96, panel.w() * 42 / 100);
        int stride = Math.min(30, (panel.h() - HEADER_H - FOOTER_H - 22) / 4);
        minRowY = panel.y() + HEADER_H + (panel.h() - HEADER_H - FOOTER_H - 4 * stride) / 2 + 12;
        maxRowY = minRowY + stride;
        inputX = settingsX + 81;
        inputW = panel.right() - inputX - 40;
        nextProbe = 0;

        String minDraft = tempMinField == null ? String.valueOf(LeverBinder.getTempMin()) : tempMinField.getValue();
        String maxDraft = tempMaxField == null ? String.valueOf(LeverBinder.getTempMax()) : tempMaxField.getValue();

        tempMinField = new PlanFlatEditBox(font, inputX + 6, minRowY + 6, Math.max(1, inputW - 12), 10,
                Component.translatable("rsi.aetherworks.config.min_temp"));
        tempMinField.setValue(minDraft);
        addRenderableWidget(tempMinField);

        tempMaxField = new PlanFlatEditBox(font, inputX + 6, maxRowY + 6, Math.max(1, inputW - 12), 10,
                Component.translatable("rsi.aetherworks.config.max_temp"));
        tempMaxField.setValue(maxDraft);
        addRenderableWidget(tempMaxField);

        addSteppers(minRowY, tempMinField);
        addSteppers(maxRowY, tempMaxField);
        int toggleY = maxRowY + stride;
        int toggleW = panel.right() - settingsX - 28;
        leverControlButton = addRenderableWidget(new FlatButton(settingsX + 10, toggleY, toggleW, 20,
                toggleLabel("rsi.aetherworks.config.lever_control", leverControl), b -> {
                    leverControl = !leverControl;
                    updateToggleButtons();
                }));
        autoRefillButton = addRenderableWidget(new FlatButton(settingsX + 10, toggleY + stride, toggleW, 20,
                toggleLabel("rsi.aetherworks.config.auto_refill", autoRefill), b -> {
                    autoRefill = !autoRefill;
                    updateToggleButtons();
                }));
        updateToggleButtons();

        int footerBtnY = panel.bottom() - FOOTER_H + 6;
        int btnW = Math.min(72, (panel.w() - 30) / 2);
        addRenderableWidget(new FlatButton(panel.right() - 12 - btnW * 2 - 6, footerBtnY,
                btnW, 20, Component.translatable("gui.cancel"), b -> onClose()));
        saveButton = addRenderableWidget(new FlatButton(panel.right() - 12 - btnW, footerBtnY,
                btnW, 20, Component.translatable("gui.done"), b -> saveAndClose())
                .style(FlatButton.Style.SELECTED));
        tempMinField.setResponder(text -> validateDraft());
        tempMaxField.setResponder(text -> validateDraft());
        validateDraft();
    }

    private void addSteppers(int y, PlanFlatEditBox field) {
        for (int delta : new int[]{-10, 10}) {
            int x = delta < 0 ? inputX - 22 : inputX + inputW + 2;
            addRenderableWidget(new FlatButton(x, y, 20, 20, Component.literal(delta < 0 ? "-" : "+"), b -> {
                Integer old = temperature(field);
                long value = (old == null ? 0L : old.longValue()) + delta;
                field.setValue(Long.toString(Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value))));
            }));
        }
    }

    private void updateToggleButtons() {
        leverControlButton.setMessage(toggleLabel("rsi.aetherworks.config.lever_control", leverControl));
        leverControlButton.style(leverControl ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
        autoRefillButton.setMessage(toggleLabel("rsi.aetherworks.config.auto_refill", autoRefill));
        autoRefillButton.style(autoRefill ? FlatButton.Style.SELECTED : FlatButton.Style.NORMAL);
    }

    private static Component toggleLabel(String key, boolean enabled) {
        return Component.translatable(key,
                Component.translatable(enabled ? "options.on" : "options.off"));
    }

    @Override
    public void tick() {
        if (minecraft.level != null && --nextProbe <= 0) {
            nextProbe = 20;
            var anvil = AetherworksHelper.getTargetAnvil();
            forge = anvil == null ? null : AetherworksHelper.findForge(minecraft.level, anvil.getBlockPos());
        }
        if (nextProbe % 5 == 0) {
            heat = forge != null && !forge.isRemoved() ? AetherworksHelper.getForgeHeat(forge) : Double.NaN;
        }
        if (tempMinField != null) tempMinField.tick();
        if (tempMaxField != null) tempMaxField.tick();
    }

    @Override
    protected void renderPopup(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderHeader(graphics, title.getString(), Component.translatable(LeverBinder.isBound()
                ? "rsi.aetherworks.hud.lever_bound" : "rsi.aetherworks.hud.lever_unbound").getString());
        int top = panel.y() + HEADER_H + 7;
        int h = panel.h() - HEADER_H - FOOTER_H - 14;
        int w = settingsX - panel.x() - 15;
        PlanSurface.card(graphics, panel.x() + 8, top, w, h, Color.SURFACE.value(), Color.BORDER.value(), false);
        PlanSurface.card(graphics, settingsX, top, panel.right() - settingsX - 8, h,
                Color.SURFACE.value(), Color.BORDER.value(), false);
        PlanSurface.strong(graphics, font, Component.translatableWithFallback("rsi.aetherworks.config.automation", "Automation").getString(),
                settingsX + 10, top + 8, Color.TEXT.value());
        renderGauge(graphics, panel.x() + 8 + w / 2, top, w, h);
        leverControlButton.dot(leverControl ? Color.READY.value() : Color.DISABLED.value());
        autoRefillButton.dot(autoRefill ? Color.READY.value() : Color.DISABLED.value());
        renderTempInputRow(graphics, "rsi.aetherworks.config.min_temp_label", minRowY, tempMinField, minValue != null);
        renderTempInputRow(graphics, "rsi.aetherworks.config.max_temp_label", maxRowY, tempMaxField, maxValue != null);

        renderWidgets(graphics, mouseX, mouseY, partialTick);
    }

    private void renderGauge(GuiGraphics g, int x, int top, int w, int h) {
        int radius = Math.min(w / 2 - 12, h - 66);
        int y = top + (h + radius) / 2 - 4;
        boolean live = Double.isFinite(heat);
        boolean valid = saveButton.active && minValue <= maxValue;
        String label = valid ? minValue + "° – " + maxValue + "°"
                : Component.translatableWithFallback("rsi.aetherworks.config.invalid", "Check limits").getString();
        int rangeColor = valid ? Color.READY.value() : Color.ERROR.value();
        center(g, PlanWorkspaceChrome.fitText(font, label, w - 8), x, top + h - 16, rangeColor);
        if (radius < 20) return;
        // All arc segments use the same GUI batch. Only the interval and heat change.
        int filled = live ? segment(heat) : 0;
        int start = valid ? segment(minValue) : 0, end = valid ? segment(maxValue) : 0;
        var v = g.bufferSource().getBuffer(RenderType.gui());
        var matrix = g.pose().last().pose();
        int track = Color.BACKGROUND.value(), accent = Color.ACCENT.value(), hot = Color.WARNING.value();
        for (int i = 0; i < SEGMENTS; i++) {
            int color = i < filled ? net.minecraft.util.FastColor.ARGB32.lerp((float) i / SEGMENTS, accent, hot) : track;
            int inner = radius - 5;
            v.vertex(matrix, x + CX[i] * inner, y + CY[i] * inner, 0).color(color).endVertex();
            v.vertex(matrix, x + CX[i+1] * inner, y + CY[i+1] * inner, 0).color(color).endVertex();
            v.vertex(matrix, x + CX[i+1] * radius, y + CY[i+1] * radius, 0).color(color).endVertex();
            v.vertex(matrix, x + CX[i] * radius, y + CY[i] * radius, 0).color(color).endVertex();
        }
        if (valid) {
            int r = radius - 7;
            for (int i = Math.min(start, SEGMENTS - 1); i < Math.max(end, Math.min(start + 1, SEGMENTS)); i++) {
                v.vertex(matrix, x + CX[i] * (r - 2), y + CY[i] * (r - 2), 0).color(rangeColor).endVertex();
                v.vertex(matrix, x + CX[i+1] * (r - 2), y + CY[i+1] * (r - 2), 0).color(rangeColor).endVertex();
                v.vertex(matrix, x + CX[i+1] * r, y + CY[i+1] * r, 0).color(rangeColor).endVertex();
                v.vertex(matrix, x + CX[i] * r, y + CY[i] * r, 0).color(rangeColor).endVertex();
            }
        }
        int muted = Color.MUTED.value();
        g.drawString(font, "0°", x - radius, y + 4, muted, false);
        g.drawString(font, "3000°", x + radius - font.width("3000°"), y + 4, muted, false);
        String current = live ? Math.round(heat) + "°" : "—";
        g.pose().pushPose();
        g.pose().translate(x, y - 17, 0);
        float scale = Math.min(1.9f, (radius * 1.4f) / Math.max(1, font.width(current)));
        g.pose().scale(scale, scale, 1);
        center(g, current, 0, 0, !live ? muted : !valid || heat < minValue || heat > maxValue
                ? hot : Color.TEXT.value());
        g.pose().popPose();
        center(g, PlanWorkspaceChrome.fitText(font, Component.translatableWithFallback(
                "rsi.aetherworks.config.heat", "Forge heat").getString(), w - 10), x, top + 9, muted);
    }

    private static int segment(double value) {
        return (int) Math.round(Math.max(0, Math.min(1, value / 3000.0)) * SEGMENTS);
    }

    private void center(GuiGraphics g, String text, int x, int y, int color) {
        g.drawString(font, text, x - font.width(text) / 2, y, color, false);
    }

    private void renderTempInputRow(GuiGraphics graphics, String labelKey, int rowY, PlanFlatEditBox field, boolean valid) {
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font,
                        Component.translatable(labelKey).getString(), inputX - settingsX - 33),
                settingsX + 10, PlanUiDraw.textCenterY(font, rowY, 20), Color.MUTED.value(), false);
        PlanUiDraw.well(graphics, inputX, rowY, inputW, 20);
        field.setTextColor(valid ? Color.TEXT.value() : Color.ERROR.value());
        if (!valid || field.isFocused()) {
            graphics.renderOutline(inputX, rowY, inputW, 20, valid ? Color.ACTIVE_BORDER.value() : Color.ERROR.value());
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (themeButton.isWheelOpen()) {
            return themeButton.mouseClicked(mouseX, mouseY, button);
        }
        if (button == 0) {
            if (mouseX >= inputX && mouseX < inputX + inputW) {
                if (mouseY >= minRowY && mouseY < minRowY + 20) return focusInput(tempMinField, mouseX, mouseY);
                if (mouseY >= maxRowY && mouseY < maxRowY + 20) return focusInput(tempMaxField, mouseX, mouseY);
            }
            setFocused(null);
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (!themeButton.isWheelOpen() && getFocused() instanceof PlanFlatEditBox
                && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            saveAndClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static Integer temperature(PlanFlatEditBox field) {
        try {
            return Integer.valueOf(field.getValue().trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private void validateDraft() {
        minValue = temperature(tempMinField);
        maxValue = temperature(tempMaxField);
        saveButton.active = minValue != null && maxValue != null;
    }

    private void saveAndClose() {
        if (minValue == null || maxValue == null) {
            setFocused(minValue == null ? tempMinField : tempMaxField);
            return;
        }
        LeverBinder.setTempRange(minValue, maxValue);
        LeverBinder.setLeverControlEnabled(leverControl);
        LeverBinder.setAutoRefill(autoRefill);
        onClose();
    }
}
