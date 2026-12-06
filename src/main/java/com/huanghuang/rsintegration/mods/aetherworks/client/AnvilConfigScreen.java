package com.huanghuang.rsintegration.mods.aetherworks.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * 天华砧温控与自动补货配置界面（手持工匠锤潜行右键天华砧打开）。
 */
public final class AnvilConfigScreen extends Screen {

    private static final int WIDTH = 210;
    private static final int HEIGHT = 150;

    private EditBox tempMinField;
    private EditBox tempMaxField;
    private boolean leverControl;
    private boolean autoRefill;

    public AnvilConfigScreen() {
        super(Component.translatable("rsi.aetherworks.config.title"));
        this.leverControl = LeverBinder.isLeverControlEnabled();
        this.autoRefill = LeverBinder.isAutoRefillEnabled();
    }

    @Override
    protected void init() {
        super.init();
        int cx = (this.width - WIDTH) / 2;
        int cy = (this.height - HEIGHT) / 2;

        tempMinField = new EditBox(font, cx + 80, cy + 20, 90, 20,
                Component.translatable("rsi.aetherworks.config.min_temp"));
        tempMinField.setValue(String.valueOf(LeverBinder.getTempMin()));
        addRenderableWidget(tempMinField);

        tempMaxField = new EditBox(font, cx + 80, cy + 46, 90, 20,
                Component.translatable("rsi.aetherworks.config.max_temp"));
        tempMaxField.setValue(String.valueOf(LeverBinder.getTempMax()));
        addRenderableWidget(tempMaxField);

        addRenderableWidget(Button.builder(
                toggleLabel("rsi.aetherworks.config.auto_refill", autoRefill),
                b -> {
                    autoRefill = !autoRefill;
                    b.setMessage(toggleLabel("rsi.aetherworks.config.auto_refill", autoRefill));
                })
                .pos(cx + 112, cy + 74).size(90, 20).build());

        addRenderableWidget(Button.builder(
                toggleLabel("rsi.aetherworks.config.lever_control", leverControl),
                b -> {
                    leverControl = !leverControl;
                    b.setMessage(toggleLabel("rsi.aetherworks.config.lever_control", leverControl));
                })
                .pos(cx + 10, cy + 98).size(95, 20).build());

        addRenderableWidget(Button.builder(
                Component.translatable("gui.done"),
                b -> {
                    saveSettings();
                    Minecraft.getInstance().setScreen(null);
                })
                .pos(cx + 112, cy + 98).size(90, 20).build());
    }

    private static Component toggleLabel(String key, boolean enabled) {
        return Component.translatable(key,
                Component.translatable(enabled ? "options.on" : "options.off"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        int cx = (this.width - WIDTH) / 2;
        int cy = (this.height - HEIGHT) / 2;
        graphics.drawCenteredString(font, this.title, cx + WIDTH / 2 + 25, cy + 5, 0xFFFFFF);
        graphics.drawString(font, Component.translatable("rsi.aetherworks.config.min_temp_label"),
                cx + 10, cy + 26, 0xAAAAAA);
        graphics.drawString(font, Component.translatable("rsi.aetherworks.config.max_temp_label"),
                cx + 10, cy + 52, 0xAAAAAA);
    }

    private void saveSettings() {
        try {
            int min = Integer.parseInt(tempMinField.getValue());
            int max = Integer.parseInt(tempMaxField.getValue());
            LeverBinder.setTempRange(min, max);
        } catch (NumberFormatException ignored) {}
        LeverBinder.setLeverControlEnabled(leverControl);
        LeverBinder.setAutoRefill(autoRefill);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
