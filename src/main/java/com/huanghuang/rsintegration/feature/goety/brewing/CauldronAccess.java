package com.huanghuang.rsintegration.feature.goety.brewing;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;

/** 公共交互入口不直接加载可选的 Goety 类型。 */
public final class CauldronAccess {
    private static final ResourceLocation BLOCK = ResourceLocation.fromNamespaceAndPath("goety", "witch_cauldron");

    private CauldronAccess() {}

    public static boolean isTarget(Block block) {
        return BLOCK.equals(ForgeRegistries.BLOCKS.getKey(block));
    }

    public static boolean canOpen(String mode, boolean hasIngredients, boolean busy) {
        // 已完成的合成锅允许重新打开取出成品。未完成的投料、药液和废液仍交给原生交互。
        return !busy && ("IDLE".equals(mode) && !hasIngredients || "CRAFTED".equals(mode) && hasIngredients);
    }
}
