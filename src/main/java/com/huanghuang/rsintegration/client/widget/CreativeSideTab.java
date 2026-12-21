package com.huanghuang.rsintegration.client.widget;

import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** RS 工作站和机器快捷入口共用的右侧创造栏页签。 */
public final class CreativeSideTab {
    private CreativeSideTab() {}

    private static final ResourceLocation TABS = ResourceLocation.fromNamespaceAndPath(
            "minecraft", "textures/gui/container/creative_inventory/tabs.png");
    public static final int BUTTON_SIZE = 20;
    public static final int BUTTON_GAP = 1;

    public static void draw(GuiGraphics graphics, int x, int y,
                                       ItemStack icon, boolean selected, boolean hovered) {
        // 将顶部页签转到右侧，只有选中项跨过容器的三像素边框。
        // 图标保持正向，且不能超出 JEI 排除区域。
        int depth = selected ? BUTTON_SIZE + 1 : BUTTON_SIZE - 2;
        graphics.pose().pushPose();
        try {
            graphics.pose().translate(x + BUTTON_SIZE, y, 0);
            graphics.pose().mulPose(Axis.ZP.rotationDegrees(90));
            graphics.blit(TABS, 0, 0, BUTTON_SIZE, depth, 26, selected ? 32 : 0, 26, 32, 256, 256);
        } finally {
            graphics.pose().popPose();
        }
        if (hovered && !selected) graphics.fill(x + 2, y + 2, x + 18, y + 18, 0x50FFFFFF);
        graphics.renderItem(icon, x + 2, y + 2);
    }
}
