package com.huanghuang.rsintegration.crafting.progress.protocol;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;

import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageReferenceCodec;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;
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
                                @Nullable UUID craftId, int terminalId) {
    @FunctionalInterface
    public interface BackendOpener {
        MonitorNavigationResultPacket.Result openForTask(ServerPlayer player, StorageReference reference, boolean ownsCraft);
    }

    private static final Map<StorageBackendId, BackendOpener> BACKEND_OPENERS = new ConcurrentHashMap<>();

    public static void registerBackendOpener(StorageBackendId backendId, BackendOpener opener) {
        BACKEND_OPENERS.put(Objects.requireNonNull(backendId, "backendId"),
                Objects.requireNonNull(opener, "opener"));
    }
    public MonitorOpenPacket {
        if (requestId <= 0 || network != null && craftId != null
                || terminalId < -1 || terminalId >= 0 && (network != null || craftId != null)) {
            throw new IllegalArgumentException("invalid monitor request");
        }
    }

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(requestId);
        StorageReferenceCodec.write(buffer, network);
        buffer.writeNullable(craftId, FriendlyByteBuf::writeUUID);
        buffer.writeVarInt(terminalId);
    }

    public static MonitorOpenPacket decode(FriendlyByteBuf buffer) {
        return new MonitorOpenPacket(buffer.readVarLong(), StorageReferenceCodec.read(buffer),
                buffer.readNullable(FriendlyByteBuf::readUUID), buffer.readVarInt());
    }

    public static void handle(MonitorOpenPacket packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> {
            var player = context.getSender();
            if (player == null) return;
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
            BackendOpener opener = BACKEND_OPENERS.get(reference.backendId());
            if (opener != null) {
                return result(opener.openForTask(player, reference, ownsCraft), null);
            }
        }
        return result(MonitorNavigationResultPacket.Result.GENERIC, reference);
    }

    private MonitorNavigationResultPacket result(MonitorNavigationResultPacket.Result status, @Nullable StorageReference reference) {
        return new MonitorNavigationResultPacket(requestId, status, reference);
    }
}
