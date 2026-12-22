package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.LovinState.Wing;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.crafting.CraftingHelper;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.event.config.ModConfigEvent;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.server.ServerLifecycleHooks;

/** 客户端请求不携带进度或跳跃力度。 */
public final class LovinRegistry {
    private LovinRegistry() {}

    public record Select(int choice) {}
    public record OpenBook() {}
    public record AirJump() {}

    static void register(IEventBus bus) {
        LovinCopyRecipe.register(bus);
        bus.addListener((FMLCommonSetupEvent event) ->
                event.enqueueWork(() -> CraftingHelper.register(new LovinCondition.Serializer())));
        var forge = MinecraftForge.EVENT_BUS;
        forge.addListener(EventPriority.HIGHEST, (ServerAboutToStartEvent event) -> LovinGate.refresh());
        forge.addListener(EventPriority.HIGHEST, (OnDatapackSyncEvent event) -> {
            if (event.getPlayer() != null) return;
            LovinGate.refresh();
            LovinService.reload(event.getPlayerList().getServer());
        });
        forge.addListener((ServerStoppedEvent event) -> LovinGate.stop());
        forge.register(LovinService.class);
        bus.addListener(LovinRegistry::reload);
        PacketRegistrar.registerS2C(NetworkPacketIds.LOVIN_STATE, LovinState.class,
                LovinState::encode, LovinState::decode);
        PacketRegistrar.registerS2C(NetworkPacketIds.LOVIN_WING, Wing.class,
                (p, b) -> b.writeVarInt(p.entityId()).writeUUID(p.owner()).writeBoolean(p.visible()),
                b -> new Wing(b.readVarInt(), b.readUUID(), b.readBoolean()));
        PacketRegistrar.registerC2S(NetworkPacketIds.LOVIN_SELECT, Select.class,
                (p, b) -> b.writeByte(p.choice()), b -> new Select(b.readByte()),
                (player, p) -> LovinService.select(player, p.choice()));
        PacketRegistrar.registerC2S(NetworkPacketIds.LOVIN_OPEN_BOOK, OpenBook.class,
                (p, b) -> {}, b -> new OpenBook(), (player, p) -> LovinService.openBook(player));
        PacketRegistrar.registerC2S(NetworkPacketIds.LOVIN_AIR_JUMP, AirJump.class,
                (p, b) -> {}, b -> new AirJump(), (player, p) -> LovinService.airJump(player));
        PacketRegistrar.registerS2C(NetworkPacketIds.LOVIN_JUMP_GRANTED, LovinJump.Granted.class,
                (p, b) -> b.writeDouble(p.speed()), b -> new LovinJump.Granted(b.readDouble()));
    }

    private static void reload(ModConfigEvent.Reloading event) {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        var spec = event.getConfig().getSpec();
        if (spec == RSIntegrationConfig.COMMON_SPEC) server.execute(() -> {
            if (!server.isRunning() || !LovinGate.modeChanged()) return;
            LovinService.reload(server);
            server.reloadResources(server.getPackRepository().getSelectedIds()).exceptionally(error -> {
                RsiCore.LOGGER.error("Failed to reload Lovin integration data", error);
                return null;
            });
        });
        if (spec == RSIntegrationConfig.SERVER_SPEC) server.execute(() -> LovinService.reload(server));
    }
}
