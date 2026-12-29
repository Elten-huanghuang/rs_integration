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

    /** 原生正常领取减少一份；额外产出保持液位但增加原生计数。未发生任一结算则不能交付。 */
    public static boolean craftTakeAccepted(int waterBefore, int bonusBefore, int remaining, int bonusAfter) {
        return waterBefore > 0 && remaining >= 0 && bonusBefore >= 0
                && (remaining == waterBefore - 1 && bonusAfter == bonusBefore
                || remaining == waterBefore && (long) bonusAfter == (long) bonusBefore + 1L);
    }

    public static boolean canOpen(String mode, boolean hasIngredients, boolean busy) {
        // 已完成的合成锅允许重新打开取出成品。未完成的投料、药液和废液仍交给原生交互。
        return !busy && ("IDLE".equals(mode) && !hasIngredients || "CRAFTED".equals(mode) && hasIngredients);
    }
}
