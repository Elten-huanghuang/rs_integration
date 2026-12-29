package com.huanghuang.rsintegration.client.storage;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/** Renders the moonlit lakeside Goose illustration on the right, seamlessly dissolving into #07111A on the left. */
final class GooseTooltipArt {
    private static final int BASE = 0xFF07111A;
    private static final int CLEAR = 0x0007111A;
    private static final int TEXT_SHADE = 0x6A07111A;

    private GooseTooltipArt() {}

    static void draw(GuiGraphics graphics, ResourceLocation texture, int left, int top, int width, int height,
                     List<ClientTooltipComponent> components) {
        GooseTooltipPanel panel = GooseTooltipPanel.find(components);
        if (panel == null) return;
        DollTooltipArt.draw(graphics, texture, left, top, width, height,
                components, panel, BASE, CLEAR, TEXT_SHADE, true);
    }
}
