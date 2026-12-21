package com.huanghuang.rsintegration.client.config;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.crafting.ui.ClassicCheckbox;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

import java.util.function.BooleanSupplier;

final class ConfigTheme {
    private ConfigTheme() {}

    static class ConfigButton extends Button {
        boolean primary, selected;
        PlanControlIcon icon;
        ConfigButton(int x, int y, int width, int height, Component message, OnPress press) {
            super(x, y, width, height, message, press, DEFAULT_NARRATION);
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean hot = active && WidgetHighlight.visible(this);
            int x = getX(), y = getY(), w = getWidth(), h = getHeight();
            int color = !active ? Color.DISABLED.value()
                    : primary ? PlanUiConfig.primaryText()
                    : selected || hot ? Color.ACCENT.value() : Color.TEXT.value();
            boolean bare = icon != null && !hot && !selected;
            boolean vanilla = icon == null && !selected && CraftingUiTheme.current() == CraftingUiTheme.CLASSIC;
            if (vanilla) {
                PlanSurface.nativeButton(g, x, y, w, h, hot, active);
                color = active ? 0xFFFFFFFF : 0xFFA0A0A0;
            } else if (!bare) {
                int fill = primary && active ? Color.PRIMARY.value()
                        : selected ? Color.SELECTED.value() : hot ? Color.HOVER.value() : Color.BUTTON.value();
                int stroke = primary && active ? (hot ? Color.TEXT.value() : Color.PRIMARY_BORDER.value())
                        : selected || hot ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
                PlanSurface.button(g, x, y, w, h, fill, stroke);
            }
            var font = Minecraft.getInstance().font;
            boolean iconOnly = icon != null && w <= h + 2;
            String label = iconOnly ? "" : font.plainSubstrByWidth(getMessage().getString(), w - (icon == null ? 6 : 18));
            int left = x + (w - font.width(label) - (icon == null || iconOnly ? 0 : 14)) / 2;
            if (icon != null) {
                icon.paint(g, iconOnly ? x + w/2 : left + 5, y + h/2, 10, bare && active ? Color.MUTED.value() : color);
                left += 14;
            }
            if (!iconOnly) g.drawString(font, label, left, y + (h - 8) / 2, color, vanilla);
        }
    }

    static final class ToggleButton extends Button {
        private final BooleanSupplier enabled;

        ToggleButton(int x, int y, int width, int height, Component message, BooleanSupplier enabled, OnPress press) {
            super(x, y, width, height, message, press, DEFAULT_NARRATION);
            this.enabled = enabled;
        }

        @Override
        protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            boolean on = enabled.getAsBoolean();
            if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
                ClassicCheckbox.draw(g, getX() + getWidth() / 2, getY() + getHeight() / 2, on, active,
                        WidgetHighlight.visible(this));
                return;
            }
            int x = getX() + getWidth() - 26, y = getY() + 3;
            PlanSurface.button(g, x, y, 26, 13, on ? active ? Color.ACCENT.value() : Color.ACTIVE_BORDER.value() : Color.BACKGROUND.value(),
                    active && WidgetHighlight.visible(this) ? Color.TEXT.value() : on ? 0 : Color.NODE_BORDER.value());
            PlanSurface.button(g, x + (on ? 15 : 2), y + 2, 9, 9, on ? Color.BACKGROUND.value() : Color.MUTED.value(), 0);
        }
    }
}
