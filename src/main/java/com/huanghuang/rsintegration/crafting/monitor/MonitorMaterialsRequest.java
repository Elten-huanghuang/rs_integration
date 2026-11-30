package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import net.minecraft.Util;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

public record MonitorMaterialsRequest(long request, UUID craft, int knownRevision) {
    private static final Map<UUID, Long> NEXT_REQUEST = new HashMap<>();
    private static final long INTERVAL_MS = 250;

    public void encode(FriendlyByteBuf buffer) {
        buffer.writeVarLong(request).writeUUID(craft).writeVarInt(knownRevision);
    }

    public static MonitorMaterialsRequest decode(FriendlyByteBuf buffer) {
        return new MonitorMaterialsRequest(buffer.readVarLong(), buffer.readUUID(), buffer.readVarInt());
    }

    public static void handle(MonitorMaterialsRequest packet, Supplier<NetworkEvent.Context> supplier) {
        var context = supplier.get();
        context.enqueueWork(() -> {
            var player = context.getSender();
            if (player == null || packet.request() <= 0) return;
            var owner = player.getUUID();
            long now = Util.getMillis();
            if (now < NEXT_REQUEST.getOrDefault(owner, 0L)) return;
            NEXT_REQUEST.put(owner, now + INTERVAL_MS);
            var chain = AsyncCraftManager.getInstance().getCraft(packet.craft());
            if (chain == null || chain.isDone() || !chain.belongsTo(owner)) return;
            int revision = chain.monitorMaterialRevision();
            if (revision == packet.knownRevision()) return;
            BatchCraftNetworkHandler.CHANNEL.sendTo(new MonitorMaterialsResponse(
                    packet.request(), packet.craft(), revision, chain.monitorMaterialView()),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        });
        context.setPacketHandled(true);
    }

    public static void clear(UUID player) { NEXT_REQUEST.remove(player); }
    public static void clearAll() { NEXT_REQUEST.clear(); }
}
