package com.huanghuang.rsintegration.client.ui;

import net.minecraft.client.Minecraft;

/** Exit the whole workspace. Screen removal (including hosted pages) handles cleanup. */
public final class CloseToGame {
    private CloseToGame() {}

    public static void close(Minecraft mc) {
        if (mc == null) return;
        var player = mc.player;
        if (player != null && player.containerMenu != player.inventoryMenu) {
            // A non-container screen may still be sitting on top of a live server menu.
            player.closeContainer();
        } else {
            mc.setScreen(null);
        }
    }
}
