package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.MachineFavoritesSavedData;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Supplier;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.PacketDistributor;

public record MachineFavoritesSyncPacket(List<MachineFavoriteKey> favorites,
                                         List<MachineFavoriteKey> blocked,
                                         Map<MachineFavoriteKey, Integer> priorities,
                                         boolean priorityDelta) {
    private static final int PRIORITY_DELTA_MARKER = -1;

    public MachineFavoritesSyncPacket(List<MachineFavoriteKey> favorites, List<MachineFavoriteKey> blocked) {
        this(favorites, blocked, Map.of());
    }

    public MachineFavoritesSyncPacket(List<MachineFavoriteKey> favorites, List<MachineFavoriteKey> blocked,
                                      Map<MachineFavoriteKey, Integer> priorities) {
        this(favorites, blocked, priorities, false);
    }

    public static MachineFavoritesSyncPacket priorityUpdate(MachineFavoriteKey key, int priority) {
        return new MachineFavoritesSyncPacket(List.of(), List.of(), Map.of(key, priority), true);
    }

    public MachineFavoritesSyncPacket {
        favorites = List.copyOf(favorites);
        blocked = List.copyOf(blocked);
        priorities = Map.copyOf(priorities);
        if (priorityDelta && (!favorites.isEmpty() || !blocked.isEmpty() || priorities.size() != 1)) {
            throw new IllegalArgumentException("A priority delta must contain exactly one machine");
        }
        for (int value : priorities.values()) {
            if (value < -MachineFavoritesSavedData.MAX_PRIORITY
                    || value > MachineFavoritesSavedData.MAX_PRIORITY || (!priorityDelta && value == 0)) {
                throw new IllegalArgumentException("Invalid machine priority");
            }
        }
        if (priorities.size() > MachineFavoritesSavedData.MAX_BLOCKED) {
            throw new IllegalArgumentException("Too many machine priorities");
        }
        if (favorites.size() > MachineFavoritesSavedData.MAX_FAVORITES) {
            throw new IllegalArgumentException("Too many machine favorites");
        }
        if (blocked.size() > MachineFavoritesSavedData.MAX_BLOCKED) {
            throw new IllegalArgumentException("Too many blocked machines");
        }
    }

    public static void encode(MachineFavoritesSyncPacket packet, FriendlyByteBuf buf) {
        if (packet.priorityDelta) {
            buf.writeVarInt(PRIORITY_DELTA_MARKER);
            var entry = packet.priorities.entrySet().iterator().next();
            entry.getKey().encode(buf);
            buf.writeByte(entry.getValue());
            return;
        }
        buf.writeVarInt(packet.favorites.size());
        for (MachineFavoriteKey key : packet.favorites) key.encode(buf);
        buf.writeVarInt(packet.blocked.size());
        for (MachineFavoriteKey key : packet.blocked) key.encode(buf);
        if (!packet.priorities.isEmpty()) {
            buf.writeVarInt(packet.priorities.size());
            packet.priorities.forEach((key, priority) -> {
                key.encode(buf);
                buf.writeByte(priority);
            });
        }
    }

    public static MachineFavoritesSyncPacket decode(FriendlyByteBuf buf) {
        int count = buf.readVarInt();
        if (count == PRIORITY_DELTA_MARKER) {
            return priorityUpdate(MachineFavoriteKey.decode(buf), buf.readByte());
        }
        if (count < 0 || count > MachineFavoritesSavedData.MAX_FAVORITES) {
            throw new IllegalArgumentException("Invalid machine favorite count: " + count);
        }
        List<MachineFavoriteKey> favorites = new ArrayList<>(count);
        for (int index = 0; index < count; index++) favorites.add(MachineFavoriteKey.decode(buf));
        int blockedCount = buf.readVarInt();
        if (blockedCount < 0 || blockedCount > MachineFavoritesSavedData.MAX_BLOCKED) {
            throw new IllegalArgumentException("Invalid blocked machine count: " + blockedCount);
        }
        List<MachineFavoriteKey> blocked = new ArrayList<>(blockedCount);
        for (int index = 0; index < blockedCount; index++) {
            blocked.add(MachineFavoriteKey.decode(buf));
        }
        int size = buf.isReadable() ? buf.readVarInt() : 0;
        if (size < 0 || size > MachineFavoritesSavedData.MAX_BLOCKED)
            throw new IllegalArgumentException("Invalid machine priority count");
        var priorities = new LinkedHashMap<MachineFavoriteKey, Integer>();
        for (int i = 0; i < size; i++) {
            priorities.put(MachineFavoriteKey.decode(buf), (int) buf.readByte());
        }
        return new MachineFavoritesSyncPacket(favorites, blocked, priorities);
    }

    public static void sendPriority(ServerPlayer player, MachineFavoriteKey key, int priority) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), priorityUpdate(key, priority));
    }

    public static void sendTo(ServerPlayer player) {
        MachineFavoritesSavedData data = MachineFavoritesSavedData.get(player.server);
        NetworkHandler.CHANNEL.send(
                PacketDistributor.PLAYER.with(() -> player),
                new MachineFavoritesSyncPacket(
                        data.getFavorites(player.getUUID()),
                        data.getBlocked(player.getUUID()), data.priorities(player.getUUID())));
    }

    public static void handle(MachineFavoritesSyncPacket packet,
                              Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        context.setPacketHandled(true);
    }
}
