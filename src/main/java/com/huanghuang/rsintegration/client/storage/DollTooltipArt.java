package com.huanghuang.rsintegration.client.storage;

import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/** 共用画幅的等比右下定位，保留月夜/雨夜各自的文字遮罩、过渡颜色与插画比例。 */
final class DollTooltipArt {
    private DollTooltipArt() {}

    static void draw(GuiGraphics graphics, ResourceLocation texture, int left, int top,
                     int width, int height, List<ClientTooltipComponent> components, boolean goose) {
        DollTooltipPanel panel = goose ? GooseTooltipPanel.find(components) : LovinTooltipPanel.find(components);
        if (panel == null) return;
        int base = goose ? 0xFF07111A : 0xFF031619;
        int clear = goose ? 0x0007111A : 0x00031619;
        int textShade = goose ? 0x6A07111A : 0xBD031619;
        graphics.fill(left, top, left + width, top + height, base);
        graphics.flush();
        int bottom = top + height, space = height;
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
        int x = left + width - imageWidth, y = bottom - imageHeight;
        graphics.blit(texture, x, y, imageWidth, imageHeight, 0.0F, 0.0F,
                FluidDiskTooltipArt.TEXTURE_WIDTH, FluidDiskTooltipArt.TEXTURE_HEIGHT,
                FluidDiskTooltipArt.TEXTURE_WIDTH, FluidDiskTooltipArt.TEXTURE_HEIGHT);
        if (y > top) graphics.fillGradient(x, y, left + width, y + Math.max(1, imageHeight / (goose ? 6 : 7)), base, clear);
        if (goose) {
            // 月夜插图左缘与底色融合，左栏文字的薄雾只在右侧插图模式出现。
            int leftBlend = Math.min(imageWidth / 3, 44);
            if (leftBlend > 0) horizontalGradient(graphics, x, bottom, imageHeight, leftBlend, base, clear);
            if (panel.bottomArt() == 0) {
                int textEnd = Math.max(x, Math.min(left + width, left + 6 + panel.textWidth() - 10));
                if (textEnd > x) graphics.fill(x, y, textEnd, bottom, textShade);
                int fade = Math.min(left + width - textEnd, Math.max(24, imageWidth / 5));
                if (fade > 0) horizontalGradient(graphics, textEnd, bottom, imageHeight, fade, textShade, clear);
            }
        } else {
            // 雨夜插图较窄的文字遮罩不改变人物和灯笼的原色。
            int textEnd = panel.bottomArt() > 0 ? x : Math.max(x, left + 6 + panel.textWidth());
            if (textEnd > x) graphics.fill(x, y, textEnd, bottom, textShade);
            int fade = Math.min(left + width - textEnd, Math.max(1, imageWidth / 14));
            horizontalGradient(graphics, textEnd, bottom, imageHeight, fade, textEnd == x ? base : textShade, clear);
        }
    }

    private static void horizontalGradient(GuiGraphics graphics, int x, int bottom, int height,
                                   int span, int startColor, int endColor) {
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(x, bottom, 0);
            pose.mulPose(Axis.ZP.rotationDegrees(-90));
            graphics.fillGradient(0, 0, height, span, startColor, endColor);
        } finally {
            pose.popPose();
        }
    }
}
