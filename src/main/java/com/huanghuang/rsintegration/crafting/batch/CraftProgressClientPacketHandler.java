package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.plan.client.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.progress.CraftFailureClientCommands;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;
import java.util.UUID;

@OnlyIn(Dist.CLIENT)
final class CraftProgressClientPacketHandler {
    private CraftProgressClientPacketHandler() {}

    static void onStarted(CraftStartedPacket packet) {
        if (packet.previewRequestId() > 0) {
            RSIntegrationMod.LOGGER.info("[RSI-Diagnostic] craft={} stage=client-start previewRequest={}",
                    packet.craftId(), packet.previewRequestId());
        }
        CraftProgressTracker.onStarted(packet);
        PlanBackgroundClient.accepted(packet.previewRequestId(), packet.craftId());
    }

    static void onProgress(CraftProgressSnapshot snapshot) {
        if (CraftProgressTracker.onProgress(snapshot)) {
            notifyFailure(snapshot.craftId(), snapshot.reason());
        }
    }

    static void onDelta(CraftProgressDeltaPacket packet) {
        if (CraftProgressTracker.onDelta(packet)) {
            notifyFailure(packet.craftId(), packet.reason());
        }
    }

    private static void notifyFailure(UUID craftId, CraftProgressSnapshot.Reason reason) {
        RSIntegrationMod.LOGGER.info("[RSI-Diagnostic] craft={} stage=client-failure reason={}", craftId, reason);
        CraftFailureClientCommands.notifyFailure(craftId);
    }

    static void onStatusSync(boolean full, List<UUID> craftIds) {
        if (full) CraftProgressTracker.retainOnly(craftIds);
        else CraftProgressTracker.remove(craftIds.get(0));
    }
}
