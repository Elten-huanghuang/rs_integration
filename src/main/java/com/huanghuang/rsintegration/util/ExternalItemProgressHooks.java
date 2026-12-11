package com.huanghuang.rsintegration.util;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.function.BiConsumer;

/** 外部/合成产出物品进度汇报的叶节点 SPI，由可选的 FTB Quests 桥接层安装。 */
public final class ExternalItemProgressHooks {
    private static volatile BiConsumer<ServerPlayer, ItemStack> externalHook = (p, s) -> {};
    private static volatile BiConsumer<ServerPlayer, ItemStack> craftedHook = (p, s) -> {};

    private ExternalItemProgressHooks() {}

    public static void register(BiConsumer<ServerPlayer, ItemStack> onExternal,
                                BiConsumer<ServerPlayer, ItemStack> onCrafted) {
        if (onExternal != null) externalHook = onExternal;
        if (onCrafted != null) craftedHook = onCrafted;
    }

    public static void enqueue(ServerPlayer player, ItemStack inserted) {
        externalHook.accept(player, inserted);
    }

    public static void enqueueCrafted(ServerPlayer player, ItemStack inserted) {
        craftedHook.accept(player, inserted);
    }
}
