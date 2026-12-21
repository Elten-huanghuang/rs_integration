package com.huanghuang.rsintegration.client.widget;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** RS 工作站和机器快捷入口共用的右侧创造栏页签。 */
public final class CreativeSideTab {
    private CreativeSideTab() {}

    private static final ResourceLocation GRID = ResourceLocation.fromNamespaceAndPath(
            "refinedstorage", "textures/gui/grid.png");
    public static final int BUTTON_SIZE = 20;
    public static final int BUTTON_GAP = 1;

    public static void draw(GuiGraphics graphics, int x, int y,
                                       ItemStack icon, boolean selected, boolean hovered) {
        // Use the RS grid's empty upper-right header and lower inventory rim. Both
        // slices retain the active pack's bevel and native texel scale, including HD packs.
        int depth = selected ? BUTTON_SIZE + 1 : BUTTON_SIZE - 2;
        int left = x + BUTTON_SIZE - depth;
        graphics.blit(GRID, left, y, 193 - depth, 0, depth, 17);
        graphics.blit(GRID, left, y + 17, 177 - depth, 169, depth, 3);
        if (!selected) {
            graphics.fill(left, y + 1, x + 19, y + 19, hovered ? 0x30FFFFFF : 0x28000000);
        }
        graphics.renderItem(icon, x + 2, y + 2);
    }
}
