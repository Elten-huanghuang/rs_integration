package com.huanghuang.rsintegration.client.storage;

import com.mojang.math.Axis;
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
        graphics.fill(left, top, left + width, top + height, BASE);
        graphics.flush();

        int bottom = top + height;
        int space = height;
        if (panel.bottomArt() > 0) {
            // 调试信息、额外属性等可能跟在正文之后。留在原来的位置，插图只占正文自己的底部留白。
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
            graphics.fillGradient(x, y, left + width, y + Math.max(1, imageHeight / 7), BASE, CLEAR);
        }
        int textEnd = panel.bottomArt() > 0 ? x : Math.max(x, left + 6 + panel.textWidth());
        if (textEnd > x) graphics.fill(x, y, textEnd, bottom, TEXT_SHADE);
        // 沿水平方向淡出，插画主体和灯笼保持原色。
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(textEnd, bottom, 0);
            pose.mulPose(Axis.ZP.rotationDegrees(-90));
            int fade = Math.min(left + width - textEnd, Math.max(1, imageWidth / 14));
            graphics.fillGradient(0, 0, imageHeight, fade, textEnd == x ? BASE : TEXT_SHADE, CLEAR);
        } finally {
            pose.popPose();
        }
    }
}
