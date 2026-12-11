package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;

import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

@OnlyIn(Dist.CLIENT)
public final class PlanningProgressClientPacketHandler {
    private PlanningProgressClientPacketHandler() {}

    public static void handle(PlanningProgressSnapshot snapshot) {
        PlanningProgressTracker.update(snapshot);
    }
}
