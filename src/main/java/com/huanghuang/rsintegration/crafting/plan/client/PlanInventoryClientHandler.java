package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class PlanInventoryClientHandler {
    private PlanInventoryClientHandler() {}

    public static void handle(PlanInventoryUpdatePacket packet) {
        CraftingPlanScreen screen = CraftingPlanScreen.current();
        if (screen != null) screen.updateInventory(packet);
    }
}
