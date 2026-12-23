package com.huanghuang.rsintegration.client.storage;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;

import java.util.List;

/** 特殊物品提示底板的主题定义与留白定位叶工具，打破 DiskTooltipBackground 与各 *TooltipArt 的环。 */
@OnlyIn(Dist.CLIENT)
public final class DiskTooltipFrame {
    private DiskTooltipFrame() {}

    enum Artwork { NEBULA, RESONANCE, GUIXU, EXPERIENCE, FOOD, MANA, SOURCE, DIMENSION, VOID, FLUID_STORY, LOVIN_STORY, GOOSE_STORY }

    record Theme(ResourceLocation background, int glowA, int glowB,
                 int borderA, int borderB, Artwork artwork) {}

    static int tooltipWidth(Font font, List<ClientTooltipComponent> components) {
        int width = 0;
        for (ClientTooltipComponent component : components) {
            width = Math.max(width, component.getWidth(font));
        }
        return width;
    }

    static int tooltipHeight(List<ClientTooltipComponent> components) {
        int height = 0;
        for (ClientTooltipComponent component : components) {
            height += component.getHeight();
        }
        return components.size() == 1 ? height - 2 : height;
    }

    static void reserveFrameSpace(RenderTooltipEvent.Pre event, int leftMargin, int rightMargin,
                                  int topMargin, int bottomMargin) {
        if (event.getTooltipPositioner() != DefaultTooltipPositioner.INSTANCE
                || event.getComponents().isEmpty()) return;
        int width = tooltipWidth(event.getFont(), event.getComponents());
        int height = tooltipHeight(event.getComponents());
        var position = event.getTooltipPositioner().positionTooltip(event.getScreenWidth(),
                event.getScreenHeight(), event.getX(), event.getY(), width, height);
        int maxX = event.getScreenWidth() - width - rightMargin;
        int maxY = event.getScreenHeight() - height - bottomMargin;
        if (maxX >= leftMargin) event.setX(Math.max(leftMargin, Math.min(maxX, position.x())) - 12);
        if (maxY >= topMargin) event.setY(Math.max(topMargin, Math.min(maxY, position.y())) + 12);
    }
}
