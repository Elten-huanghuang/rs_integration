package com.huanghuang.rsintegration.crafting.fluid.client;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.extensions.common.IClientFluidTypeExtensions;

/** 配方树与材料清单使用流体贴图和颜色。 */
@OnlyIn(Dist.CLIENT)
public final class FluidTokenRenderer {
    private FluidTokenRenderer() {}
    @FunctionalInterface
    private interface IconRenderer {
        void render(GuiGraphics graphics, ItemStack stack, int x, int y);
    }

    private static IconRenderer fluidIcon = (graphics, stack, x, y) -> {};

    public static void bindForgeIcons() {
        fluidIcon = FluidTokenRenderer::renderForgeIcon;
    }

    public static void render(GuiGraphics graphics, ItemStack stack, int x, int y) {
        if (FluidTokenItem.isToken(stack)) {
            fluidIcon.render(graphics, stack, x, y);
        } else {
            graphics.renderItem(stack, x, y);
        }
    }

    public static void render(GuiGraphics graphics, ItemStack stack, int x, int y, int size) {
        if (size == 16) {
            render(graphics, stack, x, y);
            return;
        }
        var pose = graphics.pose();
        pose.pushPose();
        try {
            pose.translate(x, y, 0);
            pose.scale(size / 16f, size / 16f, 1f);
            render(graphics, stack, 0, 0);
        } finally {
            pose.popPose();
        }
    }

    private static void renderForgeIcon(GuiGraphics graphics, ItemStack stack, int x, int y) {
        var fluid = FluidTokenItem.fluid(stack);
        if (fluid.isEmpty()) return;
        var extension = IClientFluidTypeExtensions.of(fluid.getFluid());
        var texture = extension.getStillTexture(fluid);
        if (texture == null) return;
        var sprite = Minecraft.getInstance().getTextureAtlas(InventoryMenu.BLOCK_ATLAS).apply(texture);
        int color = extension.getTintColor(fluid);
        graphics.setColor(((color >> 16) & 255) / 255f, ((color >> 8) & 255) / 255f,
                (color & 255) / 255f, ((color >> 24) & 255) / 255f);
        graphics.blit(x, y, 0, 16, 16, sprite);
        graphics.setColor(1, 1, 1, 1);
    }
    public static String quantity(ItemStack stack, int amount) {
        return FluidTokenItem.isToken(stack) ? amount + " mB" : "×" + amount;
    }

    public static String compactQuantity(ItemStack stack, long amount) {
        return FluidTokenItem.isToken(stack)
                ? CompactQuantityFormat.format(amount) + " mB" : "×" + CompactQuantityFormat.format(amount);
    }
}
