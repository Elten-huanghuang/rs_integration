package com.huanghuang.rsintegration.client.ui;

import net.minecraft.client.Minecraft;

/** 退出整个工作区，清理由各页面的移除回调负责。 */
public final class CloseToGame {
    private CloseToGame() {}

    public static void close(Minecraft mc) {
        if (mc == null) return;
        var player = mc.player;
        if (player != null && player.containerMenu != player.inventoryMenu) {
            // 非容器界面下方仍可能有打开的服务端菜单。
            player.closeContainer();
        } else {
            mc.setScreen(null);
        }
    }
}
