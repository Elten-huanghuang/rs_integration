package com.huanghuang.rsintegration.crafting.progress.protocol;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.Util;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public record MonitorOpenPacket(long requestId, @Nullable StorageReference network,
                                @Nullable UUID craftId, int terminalId, boolean countOnly) {
    private static final PlayerRateLimiter COUNT_LIMIT = new PlayerRateLimiter();

    public MonitorOpenPacket(long requestId, @Nullable StorageReference network, @Nullable UUID craftId, int terminalId) {
        this(requestId, network, craftId, terminalId, false);
    }

    public static void onPlayerLogout(UUID player) { COUNT_LIMIT.remove(player); }
    public static void clearServerState() { COUNT_LIMIT.clear(); }

    @FunctionalInterface
    public interface BackendOpener {
        MonitorNavigationResultPacket handle(MonitorOpenPacket request, ServerPlayer player,
                                             StorageReference reference, boolean ownsCraft);
    }

    private static final Map<StorageBackendId, BackendOpener> BACKEND_OPENERS = new ConcurrentHashMap<>();

    public static void registerBackendOpener(StorageBackendId backendId, BackendOpener opener) {
        BACKEND_OPENERS.put(Objects.requireNonNull(backendId), Objects.requireNonNull(opener));
    }

    public MonitorOpenPacket {
        if (requestId <= 0 || network != null && craftId != null
                || terminalId < -1 || terminalId >= 0 && (countOnly || network != null || craftId != null)) {
            throw new IllegalArgumentException("invalid monitor request");
        }
    }

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(requestId);
        StorageReferenceCodec.write(buffer, network);
        buffer.writeNullable(craftId, FriendlyByteBuf::writeUUID);
        buffer.writeVarInt(terminalId);
        buffer.writeBoolean(countOnly);
    }

    public static MonitorOpenPacket decode(FriendlyByteBuf buffer) {
        return new MonitorOpenPacket(buffer.readVarLong(), StorageReferenceCodec.read(buffer),
                buffer.readNullable(FriendlyByteBuf::readUUID), buffer.readVarInt(), buffer.readBoolean());
    }

    public static void handle(MonitorOpenPacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> {
            var player = context.getSender();
            if (player == null) return;
            if (packet.countOnly && COUNT_LIMIT.isRateLimited(player.getUUID(), Util.getMillis(), 500)) return;
            NetworkHandler.CHANNEL.sendTo(packet.open(player),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        });
        context.setPacketHandled(true);
    }

    public MonitorNavigationResultPacket open(ServerPlayer player) {
        var reference = network;
        boolean ownsCraft = false;
        if (terminalId >= 0) {
            if (!ModList.get().isLoaded(StorageBackendDescriptors.BEYOND_DIMENSIONS.modId())) {
                return result(MonitorNavigationResultPacket.Result.UNAVAILABLE, null);
            }
            reference = BeyondDimensionsReflection.terminalReference(player, terminalId);
            return result(reference == null ? MonitorNavigationResultPacket.Result.UNAVAILABLE
                    : MonitorNavigationResultPacket.Result.GENERIC, reference);
        }
        if (craftId != null) {
            var chain = AsyncCraftManager.getInstance().getCraft(craftId);
            if (chain == null || chain.isDone() || !chain.belongsTo(player.getUUID())) {
                return result(MonitorNavigationResultPacket.Result.UNAVAILABLE, null);
            }
            reference = chain.monitorStorageReference();
            ownsCraft = true;
        } else if (reference == null) {
            var endpoint = CraftStorageEndpoints.resolveDefault(player).orElse(null);
            if (endpoint != null && endpoint.session() != null) reference = endpoint.session().reference();
        }
        if (reference != null) {
            var backend = BACKEND_OPENERS.get(reference.backendId());
            if (backend != null) return backend.handle(this, player, reference, ownsCraft);
        }
        return result(MonitorNavigationResultPacket.Result.GENERIC, reference);
    }

    public MonitorNavigationResultPacket result(MonitorNavigationResultPacket.Result status, @Nullable StorageReference reference) {
        return new MonitorNavigationResultPacket(requestId,
                countOnly ? MonitorNavigationResultPacket.Result.COUNT : status, reference);
    }
}
