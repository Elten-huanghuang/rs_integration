package com.huanghuang.rsintegration.crafting.progress.client;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;

import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;

public final class CraftProgressClientEvents {

    private CraftProgressClientEvents() {}

    public static void onClientLogin(ClientPlayerNetworkEvent.LoggingIn event) {
        CraftProgressTracker.requestStatusSync();
    }

    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.END) CraftProgressTracker.tickStatusSync();
    }

    public static void onClientLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        CraftProgressTracker.clear();
        ExecutionMonitorClient.clear();
        PlanningProgressTracker.clear();
    }
}
