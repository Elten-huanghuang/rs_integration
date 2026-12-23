package com.huanghuang.rsintegration.client.storage;

import com.mojang.math.Axis;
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
        graphics.fill(left, top, left + width, top + height, BASE);
        graphics.flush();

        int bottom = top + height;
        int space = height;
        if (panel.bottomArt() > 0) {
            space = panel.bottomArt();
            bottom = top + 6 + panel.getHeight();
            if (components.get(0) != panel) bottom += 2;
            for (var component : components) {
                if (component == panel) break;
                bottom += component.getHeight();
            }
        }

        int imageWidth = Math.min(width, Math.round(space * (16.0F / 9.0F)));
        int imageHeight = Math.max(1, Math.round(imageWidth * (9.0F / 16.0F)));
        int x = left + width - imageWidth;
        int y = bottom - imageHeight;
        graphics.blit(texture, x, y, imageWidth, imageHeight, 0.0F, 0.0F,
                FluidDiskTooltipArt.TEXTURE_WIDTH, FluidDiskTooltipArt.TEXTURE_HEIGHT,
                FluidDiskTooltipArt.TEXTURE_WIDTH, FluidDiskTooltipArt.TEXTURE_HEIGHT);

        if (y > top) {
            graphics.fillGradient(x, y, left + width, y + Math.max(1, imageHeight / 6), BASE, CLEAR);
        }

        // Smoothly dissolve the left edge of the illustration into BASE (no hard seam).
        int leftBlend = Math.min(imageWidth / 3, 44);
        if (leftBlend > 0) {
            drawHorizontalGradient(graphics, x, y, bottom, leftBlend, BASE, CLEAR);
        }

        // Gentle veil under the left text column that fades smoothly before the figurines and goose.
        if (panel.bottomArt() == 0) {
            int textEnd = Math.max(x, Math.min(left + width, left + 6 + panel.textWidth() - 10));
            if (textEnd > x) {
                graphics.fill(x, y, textEnd, bottom, TEXT_SHADE);
            }
            int fade = Math.min(left + width - textEnd, Math.max(24, imageWidth / 5));
            if (fade > 0) {
                drawHorizontalGradient(graphics, textEnd, y, bottom, fade, TEXT_SHADE, CLEAR);
            }
        }
    }

    private static void drawHorizontalGradient(GuiGraphics graphics, int startX, int top, int bottom,
                                               int span, int startColor, int endColor) {
        int h = bottom - top;
        if (h <= 0 || span <= 0) return;
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(startX, bottom, 0);
            pose.mulPose(Axis.ZP.rotationDegrees(-90));
            graphics.fillGradient(0, 0, h, span, startColor, endColor);
        } finally {
            pose.popPose();
        }
    }
}
