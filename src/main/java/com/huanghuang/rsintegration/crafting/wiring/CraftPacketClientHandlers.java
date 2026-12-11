package com.huanghuang.rsintegration.crafting.wiring;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeAvailabilityClient;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressDeltaPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStatusSyncPacket;
import com.huanghuang.rsintegration.crafting.batch.RecipeAvailabilityResultPacket;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePagePacket;
import com.huanghuang.rsintegration.crafting.plan.client.PlanInventoryClientHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanResponseClientPacketHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanResponsePageClientHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningProgressClientPacketHandler;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressPacket;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.progress.client.CraftFailureClientCommands;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressTracker;
import com.huanghuang.rsintegration.crafting.progress.client.CraftProgressScreen;
import com.huanghuang.rsintegration.crafting.progress.client.ExecutionMonitorClient;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorNavigationResultPacket;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.util.List;
import java.util.UUID;

@OnlyIn(Dist.CLIENT)
public final class CraftPacketClientHandlers {
    private CraftPacketClientHandlers() {}

    public static void bind() {
        CraftClientPacketBridge.bind(MonitorMaterialsResponse.class, CraftPacketClientHandlers::onMonitorMaterials);
        CraftClientPacketBridge.bind(MonitorNavigationResultPacket.class, ExecutionMonitorClient::accept);
        CraftClientPacketBridge.bind(CraftStartedPacket.class, CraftPacketClientHandlers::onStarted);
        CraftClientPacketBridge.bind(CraftProgressPacket.class, packet -> onProgress(packet.snapshot()));
        CraftClientPacketBridge.bind(CraftProgressDeltaPacket.class, CraftPacketClientHandlers::onDelta);
        CraftClientPacketBridge.bind(CraftStatusSyncPacket.class, packet -> onStatusSync(packet.fullSync(), packet.craftIds()));
        CraftClientPacketBridge.bind(RecipeAvailabilityResultPacket.class,
                packet -> RecipeAvailabilityClient.accept(packet.key(), packet.ticket(), packet.state()));
        CraftClientPacketBridge.bind(PlanResponsePacket.class,
                packet -> PlanResponseClientPacketHandler.handle(packet.plan(), packet.requestId()));
        CraftClientPacketBridge.bind(PlanResponsePagePacket.class, PlanResponsePageClientHandler::handle);
        CraftClientPacketBridge.bind(PlanInventoryUpdatePacket.class, PlanInventoryClientHandler::handle);
        CraftClientPacketBridge.bind(PlanningProgressPacket.class,
                packet -> PlanningProgressClientPacketHandler.handle(packet.snapshot()));
    }

    private static void onMonitorMaterials(MonitorMaterialsResponse packet) {
        if (Minecraft.getInstance().screen instanceof CraftProgressScreen screen) screen.acceptMaterials(packet);
    }

    private static void onStarted(CraftStartedPacket packet) {
        if (packet.previewRequestId() > 0) {
            RsiCore.LOGGER.info("[RSI-Diagnostic] craft={} stage=client-start previewRequest={}",
                    packet.craftId(), packet.previewRequestId());
        }
        CraftProgressTracker.onStarted(packet);
        PlanBackgroundClient.accepted(packet.previewRequestId(), packet.craftId());
    }

    private static void onProgress(CraftProgressSnapshot snapshot) {
        if (CraftProgressTracker.onProgress(snapshot)) {
            notifyFailure(snapshot.craftId(), snapshot.reason());
        }
    }

    private static void onDelta(CraftProgressDeltaPacket packet) {
        if (CraftProgressTracker.onDelta(packet)) {
            notifyFailure(packet.craftId(), packet.reason());
        }
    }

    private static void notifyFailure(UUID craftId, CraftProgressSnapshot.Reason reason) {
        RsiCore.LOGGER.info("[RSI-Diagnostic] craft={} stage=client-failure reason={}", craftId, reason);
        CraftFailureClientCommands.notifyFailure(craftId);
    }

    private static void onStatusSync(boolean full, List<UUID> craftIds) {
        if (full) CraftProgressTracker.retainOnly(craftIds);
        else CraftProgressTracker.remove(craftIds.get(0));
    }
}
