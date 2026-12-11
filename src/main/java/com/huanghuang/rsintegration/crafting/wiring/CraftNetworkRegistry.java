package com.huanghuang.rsintegration.crafting.wiring;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressDeltaPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressPacket;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.service.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStatusSyncPacket;
import com.huanghuang.rsintegration.crafting.service.GenericCraftPacket;
import com.huanghuang.rsintegration.crafting.service.PrepareIntermediateMaterialsPacket;
import com.huanghuang.rsintegration.crafting.service.RecipeAvailabilityRequestPacket;
import com.huanghuang.rsintegration.crafting.batch.RecipeAvailabilityResultPacket;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryWatchPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePagePacket;
import com.huanghuang.rsintegration.crafting.plan.server.PreviewInventorySyncManager;
import com.huanghuang.rsintegration.crafting.planning.PlanningCancelPacket;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressPacket;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorNavigationResultPacket;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.function.Supplier;

/** 合成子系统顶层网络包注册入口，避免 batch 包反向依赖 monitor / progress / plan.server。 */
public final class CraftNetworkRegistry {
    private static boolean registered;

    private CraftNetworkRegistry() {}

    private static void handlePlanningCancel(PlanningCancelPacket packet, Supplier<NetworkEvent.Context> supplier) {
        NetworkEvent.Context context = supplier.get();
        context.enqueueWork(() -> {
            var player = context.getSender();
            if (player != null) CraftRequestCoordinator.cancelPlanning(player, packet.requestId());
        });
        context.setPacketHandled(true);
    }

    @SuppressWarnings("resource")
    private static void handlePlanResponse(PlanResponsePacket packet, Supplier<NetworkEvent.Context> ctxSupplier) {
        RsiCore.LOGGER.debug(
                "[RSI-PlanPkt] Client received PlanResponsePacket: recipeId={} success={} steps={} graphNodes={}",
                packet.plan().recipeId(), packet.plan().success(), packet.plan().steps().size(),
                packet.plan().graph() != null ? packet.plan().graph().nodes().size() : 0);
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            try {
                CraftClientPacketBridge.dispatch(packet);
            } catch (Throwable failure) {
                RsiCore.LOGGER.error(
                        "[RSI-PlanPkt] Client plan response handling failed recipe={} request={}",
                        packet.plan().recipeId(), packet.requestId(), failure);
            }
        });
        ctx.setPacketHandled(true);
    }

    public static void register() {
        if (registered) return;
        var ch = NetworkHandler.CHANNEL;
        ch.registerMessage(NetworkPacketIds.RECIPE_AVAILABILITY_REQUEST, RecipeAvailabilityRequestPacket.class,
                RecipeAvailabilityRequestPacket::encode, RecipeAvailabilityRequestPacket::decode,
                RecipeAvailabilityRequestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.RECIPE_AVAILABILITY_RESULT, RecipeAvailabilityResultPacket.class,
                RecipeAvailabilityResultPacket::encode, RecipeAvailabilityResultPacket::decode,
                RecipeAvailabilityResultPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.GENERIC_CRAFT, GenericCraftPacket.class,
                GenericCraftPacket::encode, GenericCraftPacket::decode, GenericCraftPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.PLAN_RESPONSE, PlanResponsePacket.class,
                PlanResponsePacket::encode, PlanResponsePacket::decode, CraftNetworkRegistry::handlePlanResponse,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLAN_RESPONSE_PAGE, PlanResponsePagePacket.class,
                PlanResponsePagePacket::encode, PlanResponsePagePacket::decode,
                CraftClientPacketBridge::enqueue,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLAN_INVENTORY_WATCH, PlanInventoryWatchPacket.class,
                PlanInventoryWatchPacket::encode, PlanInventoryWatchPacket::decode,
                PreviewInventorySyncManager::handleWatchPacket, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.PLAN_INVENTORY_UPDATE, PlanInventoryUpdatePacket.class,
                PlanInventoryUpdatePacket::encode, PlanInventoryUpdatePacket::decode,
                CraftClientPacketBridge::enqueue, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_STARTED, CraftStartedPacket.class,
                CraftStartedPacket::encode, CraftStartedPacket::decode, CraftStartedPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_PROGRESS, CraftProgressPacket.class,
                CraftProgressPacket::encode, CraftProgressPacket::decode, CraftProgressPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLANNING_PROGRESS, PlanningProgressPacket.class,
                PlanningProgressPacket::encode, PlanningProgressPacket::decode,
                CraftClientPacketBridge::enqueue,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLANNING_CANCEL, PlanningCancelPacket.class,
                PlanningCancelPacket::encode, PlanningCancelPacket::decode,
                CraftNetworkRegistry::handlePlanningCancel, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.CRAFT_PROGRESS_DELTA, CraftProgressDeltaPacket.class,
                CraftProgressDeltaPacket::encode, CraftProgressDeltaPacket::decode,
                CraftProgressDeltaPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PREPARE_INTERMEDIATE_MATERIALS,
                PrepareIntermediateMaterialsPacket.class,
                PrepareIntermediateMaterialsPacket::encode,
                PrepareIntermediateMaterialsPacket::decode,
                PrepareIntermediateMaterialsPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.CRAFT_CANCEL, CraftCancelPacket.class,
                CraftCancelPacket::encode, CraftCancelPacket::decode, CraftCancelPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.CRAFT_STATUS_REQUEST, CraftStatusRequestPacket.class,
                CraftStatusRequestPacket::encode, CraftStatusRequestPacket::decode, CraftStatusRequestPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.CRAFT_STATUS_SYNC, CraftStatusSyncPacket.class,
                CraftStatusSyncPacket::encode, CraftStatusSyncPacket::decode, CraftStatusSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.MONITOR_MATERIALS_REQUEST, MonitorMaterialsRequest.class,
                MonitorMaterialsRequest::encode, MonitorMaterialsRequest::decode, MonitorMaterialsRequest::handle,
                Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.MONITOR_MATERIALS_RESPONSE, MonitorMaterialsResponse.class,
                MonitorMaterialsResponse::encode, MonitorMaterialsResponse::decode, MonitorMaterialsResponse::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.OPEN_EXECUTION_MONITOR, MonitorOpenPacket.class,
                MonitorOpenPacket::encode, MonitorOpenPacket::decode,
                MonitorOpenPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.MONITOR_NAVIGATION_RESULT, MonitorNavigationResultPacket.class,
                MonitorNavigationResultPacket::encode, MonitorNavigationResultPacket::decode,
                MonitorNavigationResultPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        registered = true;
    }
}
