package com.huanghuang.rsintegration.client.storage;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/** 雨夜插画始终完整等比贴右下。文字多时向上、提示较宽时向左补暗青色。 */
final class LovinTooltipArt {
    private static final int BASE = 0xFF031619;
    private static final int CLEAR = 0x00031619;
    private static final int TEXT_SHADE = 0xBD031619;

    private LovinTooltipArt() {}

    static void draw(GuiGraphics graphics, ResourceLocation texture, int left, int top, int width, int height,
                     List<ClientTooltipComponent> components) {
        LovinTooltipPanel panel = LovinTooltipPanel.find(components);
        if (panel == null) return;
        DollTooltipArt.draw(graphics, texture, left, top, width, height,
                components, panel, BASE, CLEAR, TEXT_SHADE, false);
    }
}
