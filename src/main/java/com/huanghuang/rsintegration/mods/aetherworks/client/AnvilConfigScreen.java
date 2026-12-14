package com.huanghuang.rsintegration.mods.aetherworks.client;

import com.huanghuang.rsintegration.client.gui.ControlCenterChrome.FlatButton;
import com.huanghuang.rsintegration.client.gui.ThemedPopupScreen;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.lwjgl.glfw.GLFW;

/** 天华砧温控与自动补货配置界面（手持工匠锤潜行右键天华砧打开），使用独立主题。 */
@OnlyIn(Dist.CLIENT)
public final class AnvilConfigScreen extends ThemedPopupScreen {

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
        super(Component.translatable("rsi.aetherworks.config.title"), UiBackgroundTarget.AETHERWORKS_ANVIL, 248, 172);
        this.leverControl = LeverBinder.isLeverControlEnabled();
        this.autoRefill = LeverBinder.isAutoRefillEnabled();
    }

    @Override
    protected void initPopup() {
        inputX = panel.x() + Math.min(108, panel.w() / 2);
        inputW = panel.right() - inputX - 12;
        int stride = Math.min(28, (panel.h() - HEADER_H - FOOTER_H - 32) / 2);
        minRowY = panel.y() + HEADER_H + (panel.h() - HEADER_H - FOOTER_H - 2 * stride - 20) / 2;
        maxRowY = minRowY + stride;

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

        int toggleY = maxRowY + stride;
        int toggleW = (panel.w() - 30) / 2;
        leverControlButton = addRenderableWidget(new FlatButton(panel.x() + 12, toggleY, toggleW, 20,
                toggleLabel("rsi.aetherworks.config.lever_control", leverControl), b -> {
                    leverControl = !leverControl;
                    updateToggleButtons();
                }));
        autoRefillButton = addRenderableWidget(new FlatButton(panel.x() + 18 + toggleW, toggleY, toggleW, 20,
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
        if (tempMinField != null) tempMinField.tick();
        if (tempMaxField != null) tempMaxField.tick();
    }

    @Override
    protected void renderPopup(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderHeader(graphics, title.getString(), "");
        leverControlButton.dot(leverControl ? Color.READY.value() : Color.DISABLED.value());
        autoRefillButton.dot(autoRefill ? Color.READY.value() : Color.DISABLED.value());
        renderTempInputRow(graphics, "rsi.aetherworks.config.min_temp_label", minRowY, tempMinField, minValue != null);
        renderTempInputRow(graphics, "rsi.aetherworks.config.max_temp_label", maxRowY, tempMaxField, maxValue != null);

        renderWidgets(graphics, mouseX, mouseY, partialTick);
    }

    private void renderTempInputRow(GuiGraphics graphics, String labelKey, int rowY, PlanFlatEditBox field, boolean valid) {
        graphics.drawString(font, PlanWorkspaceChrome.fitText(font,
                        Component.translatable(labelKey).getString(), inputX - panel.x() - 18),
                panel.x() + 12, PlanUiDraw.textCenterY(font, rowY, 20), Color.MUTED.value(), false);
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
