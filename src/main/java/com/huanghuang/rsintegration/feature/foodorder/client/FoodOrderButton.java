package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** 点单终端操作按钮。 */
@OnlyIn(Dist.CLIENT)
public final class FoodOrderButton extends Button {

    public FoodOrderButton(int x, int y, int width, int height,
                           Component message, OnPress onPress) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
    }

    private java.util.function.BooleanSupplier selected;
    FoodOrderButton selected(java.util.function.BooleanSupplier condition) {
        selected = condition;
        return this;
    }

    private boolean primary;
    FoodOrderButton primary() {
        primary = true;
        return this;
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC && (selected == null || !selected.getAsBoolean())) {
            com.huanghuang.rsintegration.crafting.ui.PlanSurface.nativeButton(graphics, getX(), getY(),
                    getWidth(), getHeight(), WidgetHighlight.visible(this), active);
            var font = Minecraft.getInstance().font;
            String label = font.plainSubstrByWidth(getMessage().getString(), getWidth() - 6);
            graphics.drawString(font, label, getX() + (getWidth() - font.width(label)) / 2,
                    getY() + (getHeight() - 8) / 2, active ? 0xFFFFFFFF : 0xFFA0A0A0, true);
            return;
        }
        if (primary && active) {
            var font = Minecraft.getInstance().font;
            int border = WidgetHighlight.visible(this) ? Color.TEXT.value() : Color.PRIMARY_BORDER.value();
            com.huanghuang.rsintegration.crafting.ui.PlanSurface.button(graphics, getX(), getY(),
                    getWidth(), getHeight(), Color.PRIMARY.value(), border);
            String name = font.plainSubstrByWidth(getMessage().getString(), getWidth() - 6);
            graphics.drawString(font, name, getX() + (getWidth() - font.width(name)) / 2,
                    getY() + (getHeight() - 8) / 2, PlanUiConfig.primaryText(), false);
            return;
        }
        FoodOrderTheme.button(graphics, Minecraft.getInstance().font, getMessage(),
                getX(), getY(), getWidth(), getHeight(), WidgetHighlight.visible(this) || selected != null && selected.getAsBoolean(), active);
    }
}
