package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.network.packet.PacketRegistrar;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.machine.MachineInteractType;
import com.huanghuang.rsintegration.machine.MachineStatus;
import com.huanghuang.rsintegration.machine.MachineStatusKey;
import com.huanghuang.rsintegration.machine.MachineStatusReader;
import com.huanghuang.rsintegration.network.binding.MachineBindingService;
import com.huanghuang.rsintegration.network.binding.MachineBindingSnapshotService;
import com.huanghuang.rsintegration.network.gui.GuiOpenRateLimiter;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** 机器标签、Hub、收藏、绑定快照和实时状态的网络入口。 */
public final class MachineNetworkHandler {
    public static final SimpleChannel CHANNEL = NetworkHandler.CHANNEL;

    private static final Map<UUID, MachineStatusDeltaPublisher> statusPublishers = new ConcurrentHashMap<>();
    private static final Set<UUID> dirtyMachinePlayers =
            ConcurrentHashMap.newKeySet();
    private static int machineScanCounter;
    private static long machineStatusSequence;
    private static boolean packetsRegistered;
    private static boolean eventsRegistered;

    private MachineNetworkHandler() {}

    public static void registerPackets(SimpleChannel channel) {
        if (packetsRegistered) return;
        packetsRegistered = true;
        reg(channel, NetworkPacketIds.OPEN_BOUND_MACHINE_GUI, OpenBoundMachineGuiPacket.class,
                OpenBoundMachineGuiPacket::encode, OpenBoundMachineGuiPacket::decode, OpenBoundMachineGuiPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.MACHINE_STATUS_DELTA, MachineStatusDeltaPacket.class,
                MachineStatusDeltaPacket::encode, MachineStatusDeltaPacket::decode, PacketRegistrar::handleS2C, NetworkDirection.PLAY_TO_CLIENT);
        reg(channel, NetworkPacketIds.MACHINE_COLLECT, MachineCollectPacket.class,
                MachineCollectPacket::encode, MachineCollectPacket::decode, MachineCollectPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.MACHINE_INSERT, MachineInsertPacket.class,
                MachineInsertPacket::encode, MachineInsertPacket::decode, MachineInsertPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.RS_BINDING_SYNC, RSBindingSyncPacket.class,
                RSBindingSyncPacket::encode, RSBindingSyncPacket::decode, PacketRegistrar::handleS2C, NetworkDirection.PLAY_TO_CLIENT);
        reg(channel, NetworkPacketIds.UNBIND_MACHINE, UnbindMachinePacket.class,
                UnbindMachinePacket::encode, UnbindMachinePacket::decode, UnbindMachinePacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.MACHINE_FAVORITE_TOGGLE, MachineFavoriteTogglePacket.class,
                MachineFavoriteTogglePacket::encode, MachineFavoriteTogglePacket::decode, MachineFavoriteTogglePacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.MACHINE_FAVORITES_SYNC, MachineFavoritesSyncPacket.class,
                MachineFavoritesSyncPacket::encode, MachineFavoritesSyncPacket::decode, PacketRegistrar::handleS2C, NetworkDirection.PLAY_TO_CLIENT);
        reg(channel, NetworkPacketIds.MACHINE_AUTOMATION_BLOCK_TOGGLE, MachineAutomationBlockTogglePacket.class,
                MachineAutomationBlockTogglePacket::encode, MachineAutomationBlockTogglePacket::decode, MachineAutomationBlockTogglePacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.MACHINE_AUTOMATION_BLOCK_BATCH, MachineAutomationBlockBatchPacket.class,
                MachineAutomationBlockBatchPacket::encode, MachineAutomationBlockBatchPacket::decode, MachineAutomationBlockBatchPacket::handle, NetworkDirection.PLAY_TO_SERVER);
        reg(channel, NetworkPacketIds.RS_BINDING_SYNC_REQUEST, RSBindingSyncRequestPacket.class,
                RSBindingSyncRequestPacket::encode, RSBindingSyncRequestPacket::decode, RSBindingSyncRequestPacket::handle, NetworkDirection.PLAY_TO_SERVER);
    }

    private static <P> void reg(SimpleChannel ch, int id, Class<P> cls,
                                BiConsumer<P, FriendlyByteBuf> enc,
                                Function<FriendlyByteBuf, P> dec,
                                BiConsumer<P, Supplier<NetworkEvent.Context>> h,
                                NetworkDirection dir) {
        ch.registerMessage(id, cls, enc, dec, h, Optional.of(dir));
    }

    public static void registerEvents() {
        if (eventsRegistered) return;
        eventsRegistered = true;
        MinecraftForge.EVENT_BUS.register(MachineNetworkHandler.class);
        MinecraftForge.EVENT_BUS.addListener(
                MachineNetworkHandler::onServerTickEnd);
    }

    public static void markMachineStatusDirty(UUID playerId) {
        if (playerId != null) dirtyMachinePlayers.add(playerId);
    }

    public static void sendBindingSyncRequest() {
        CHANNEL.sendToServer(new RSBindingSyncRequestPacket());
    }

    public static void sendCurrentState(
            ServerPlayer player, boolean forceBindings) {
        if (player == null) return;
        markMachineStatusDirty(player.getUUID());
        sendMachineFavoritesSync(player);
        MachineBindingSnapshotService.INSTANCE.send(
                player, MachineBindingSnapshotService.Scope.ALL, forceBindings,
                chunk -> CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new RSBindingSyncPacket(chunk.bindings(), chunk.generation(),
                                chunk.chunkIndex(), chunk.totalChunks())));
    }

    public static void sendMachineFavoritesSync(ServerPlayer player) {
        MachineFavoritesSyncPacket.sendTo(player);
    }

    @SubscribeEvent
    public static void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        UUID playerId = player.getUUID();
        var publisher = statusPublishers.get(playerId);
        if (publisher != null) {
            publisher.invalidateDimension(event.getFrom().location());
            publisher.invalidateDimension(event.getTo().location());
        }
        markMachineStatusDirty(playerId);
    }

    @SubscribeEvent
    public static void onPlayerLogout(
            PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        UUID playerId = player.getUUID();
        GuiOpenRateLimiter.onPlayerLogout(playerId);
        statusPublishers.remove(playerId);
        dirtyMachinePlayers.remove(playerId);
    }

    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        dirtyMachinePlayers.clear();
        statusPublishers.clear();
        machineScanCounter = 0;
        machineStatusSequence = 0;
    }

    private static void onServerTickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        machineScanCounter++;
        if (machineScanCounter % 40 != 0) return;
        for (UUID playerId : List.copyOf(dirtyMachinePlayers)) {
            if (!dirtyMachinePlayers.remove(playerId)) continue;
            ServerPlayer player =
                    findPlayer(event.getServer(), playerId);
            if (player == null) continue;
            try {
                pushMachineStatusDeltasFor(player);
            } catch (RuntimeException exception) {
                markMachineStatusDirty(playerId);
                RsiCore.LOGGER.warn("[RSI-Delta] Will retry machine status sync for {}", playerId, exception);
            }
        }
    }

    private static void pushMachineStatusDeltasFor(
            ServerPlayer player) {
        List<MachineBindingService.PlayerEndpoint> endpoints =
                MachineBindingService.collectPlayerEndpoints(player);
        Map<MachineStatusKey, MachineStatus> current = new LinkedHashMap<>();

        for (MachineBindingService.PlayerEndpoint endpoint : endpoints) {
            var entry = endpoint.entry();
            if (entry.dim() == null) {
                RsiCore.LOGGER.warn(
                        "[RSI-Delta] Skipping binding with invalid dim: dim={} blockKey={}",
                        entry.dim(), entry.blockKey());
                continue;
            }
            if (MachineInteractType.fromBlockKey(entry.blockKey())
                    != MachineInteractType.QUICK) {
                continue;
            }
            ResourceKey<Level> dimension =
                    ResourceKey.create(Registries.DIMENSION, entry.dim());
            var machineLevel = player.server.getLevel(dimension);
            if (machineLevel == null) continue;

            MachineStatusKey key =
                    new MachineStatusKey(entry.dim(), entry.pos());
            current.computeIfAbsent(key, k -> MachineStatusReader.read(machineLevel, k.pos()));
        }

        statusPublishers.computeIfAbsent(player.getUUID(), ignored -> new MachineStatusDeltaPublisher())
                .publish(current, () -> ++machineStatusSequence,
                        packet -> CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet));
    }

    private static ServerPlayer findPlayer(
            MinecraftServer server, UUID playerId) {
        if (server == null || server.getPlayerList() == null) return null;
        return server.getPlayerList().getPlayer(playerId);
    }
}
