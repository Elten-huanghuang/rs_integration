package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.plan.client.PlanInventoryClientHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanResponseClientPacketHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanResponsePageClientHandler;
import com.huanghuang.rsintegration.crafting.plan.client.PlanningProgressClientPacketHandler;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorMaterialsPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsOpenCraftingMonitorPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsReturnToCraftingTerminalPacket;
import com.huanghuang.rsintegration.crafting.progress.MonitorOpenPacket;
import com.huanghuang.rsintegration.crafting.progress.MonitorNavigationResultPacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsNetworkMonitorSelectPacket;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsResponse;

import com.huanghuang.rsintegration.feature.ftbquests.QuestSubmissionRequestPacket;
import com.huanghuang.rsintegration.feature.ftbquests.QuestMissingBookmarkPacket;
import com.huanghuang.rsintegration.feature.ftbquests.CheckmarkConfirmPacket;
import com.huanghuang.rsintegration.feature.ftbquests.StorageQuestScanPacket;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorScopePacket;
import com.huanghuang.rsintegration.mods.rs.monitor.RsMonitorCancelPacket;
import java.util.Optional;
import java.util.function.Supplier;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePagePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryWatchPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressPacket;
import com.huanghuang.rsintegration.crafting.planning.PlanningCancelPacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraftforge.network.simple.SimpleChannel;

public final class BatchCraftNetworkHandler {

    public static final SimpleChannel CHANNEL = NetworkHandler.CHANNEL;

    private static boolean registered;

    private BatchCraftNetworkHandler() {}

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
        RSIntegrationMod.LOGGER.debug(
                "[RSI-PlanPkt] Client received PlanResponsePacket: recipeId={} success={} steps={} graphNodes={}",
                packet.plan().recipeId(), packet.plan().success(), packet.plan().steps().size(),
                packet.plan().graph() != null ? packet.plan().graph().nodes().size() : 0);
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> {
            try {
                DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                        () -> () -> PlanResponseClientPacketHandler.handle(
                                packet.plan(), packet.requestId()));
            } catch (Throwable failure) {
                RSIntegrationMod.LOGGER.error(
                        "[RSI-PlanPkt] Client plan response handling failed recipe={} request={}",
                        packet.plan().recipeId(), packet.requestId(), failure);
            }
        });
        ctx.setPacketHandled(true);
    }

    private static void handlePlanResponsePage(PlanResponsePagePacket packet,
                              Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ctx.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> PlanResponsePageClientHandler.handle(packet)));
        ctx.setPacketHandled(true);
    }

    private static void handlePlanInventoryUpdate(PlanInventoryUpdatePacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> PlanInventoryClientHandler.handle(packet)));
        context.setPacketHandled(true);
    }

    private static void handlePlanningProgress(PlanningProgressPacket packet,
                              Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> PlanningProgressClientPacketHandler.handle(packet.snapshot())));
        context.setPacketHandled(true);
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
                PlanResponsePacket::encode, PlanResponsePacket::decode, BatchCraftNetworkHandler::handlePlanResponse,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLAN_RESPONSE_PAGE, PlanResponsePagePacket.class,
                PlanResponsePagePacket::encode, PlanResponsePagePacket::decode,
                BatchCraftNetworkHandler::handlePlanResponsePage,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLAN_INVENTORY_WATCH, PlanInventoryWatchPacket.class,
                PlanInventoryWatchPacket::encode, PlanInventoryWatchPacket::decode,
                PlanInventoryWatchPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
        ch.registerMessage(NetworkPacketIds.PLAN_INVENTORY_UPDATE, PlanInventoryUpdatePacket.class,
                PlanInventoryUpdatePacket::encode, PlanInventoryUpdatePacket::decode,
                BatchCraftNetworkHandler::handlePlanInventoryUpdate, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_STARTED, CraftStartedPacket.class,
                CraftStartedPacket::encode, CraftStartedPacket::decode, CraftStartedPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.CRAFT_PROGRESS, CraftProgressPacket.class,
                CraftProgressPacket::encode, CraftProgressPacket::decode, CraftProgressPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLANNING_PROGRESS, PlanningProgressPacket.class,
                PlanningProgressPacket::encode, PlanningProgressPacket::decode,
                BatchCraftNetworkHandler::handlePlanningProgress,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        ch.registerMessage(NetworkPacketIds.PLANNING_CANCEL, PlanningCancelPacket.class,
                PlanningCancelPacket::encode, PlanningCancelPacket::decode,
                BatchCraftNetworkHandler::handlePlanningCancel, Optional.of(NetworkDirection.PLAY_TO_SERVER));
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
        if (ModList.get().isLoaded(ModIds.FTB_QUESTS)) {
            ch.registerMessage(NetworkPacketIds.FTB_QUEST_SUBMISSION_REQUEST,
                    QuestSubmissionRequestPacket.class,
                    QuestSubmissionRequestPacket::encode,
                    QuestSubmissionRequestPacket::decode,
                    QuestSubmissionRequestPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(NetworkPacketIds.FTB_QUEST_MISSING_BOOKMARK,
                    QuestMissingBookmarkPacket.class,
                    QuestMissingBookmarkPacket::encode,
                    QuestMissingBookmarkPacket::decode,
                    QuestMissingBookmarkPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(NetworkPacketIds.FTB_QUEST_CONFIRM_CHECKMARKS, CheckmarkConfirmPacket.class,
                    CheckmarkConfirmPacket::encode, CheckmarkConfirmPacket::decode, CheckmarkConfirmPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(NetworkPacketIds.FTB_QUEST_STORAGE_SCAN, StorageQuestScanPacket.class,
                    StorageQuestScanPacket::encode, StorageQuestScanPacket::decode, StorageQuestScanPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_SERVER));
        }
        if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            ch.registerMessage(NetworkPacketIds.RS_NETWORK_MONITOR_SELECT, RsNetworkMonitorSelectPacket.class,
                    RsNetworkMonitorSelectPacket::encode, RsNetworkMonitorSelectPacket::decode,
                    RsNetworkMonitorSelectPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(NetworkPacketIds.RS_OPEN_CRAFTING_MONITOR, RsOpenCraftingMonitorPacket.class,
                    RsOpenCraftingMonitorPacket::encode, RsOpenCraftingMonitorPacket::decode,
                    RsOpenCraftingMonitorPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(NetworkPacketIds.RS_RETURN_TO_CRAFTING_TERMINAL, RsReturnToCraftingTerminalPacket.class,
                    RsReturnToCraftingTerminalPacket::encode, RsReturnToCraftingTerminalPacket::decode,
                    RsReturnToCraftingTerminalPacket::handle, Optional.of(NetworkDirection.PLAY_TO_SERVER));
            ch.registerMessage(NetworkPacketIds.RS_MONITOR_MATERIALS, RsMonitorMaterialsPacket.class,
                    RsMonitorMaterialsPacket::encode, RsMonitorMaterialsPacket::decode,
                    RsMonitorMaterialsPacket::handle, Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(NetworkPacketIds.RS_MONITOR_SCOPE, RsMonitorScopePacket.class,
                    RsMonitorScopePacket::encode, RsMonitorScopePacket::decode, RsMonitorScopePacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_CLIENT));
            ch.registerMessage(NetworkPacketIds.RS_MONITOR_CANCEL, RsMonitorCancelPacket.class,
                    RsMonitorCancelPacket::encode, RsMonitorCancelPacket::decode, RsMonitorCancelPacket::handle,
                    Optional.of(NetworkDirection.PLAY_TO_SERVER));
        }
        registered = true;
    }
}
