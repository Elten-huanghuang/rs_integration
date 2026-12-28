package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** 仅发给进度所属玩家。进入世界或目录变化时替换图鉴，喂食时只更新对应的种类。 */
public record GooseBook(Map<ResourceLocation, Long> counts, boolean incremental) {
    private static final int MAX_ENTRIES = 10000;
    public record Request() {}

    static void register(Consumer<ServerPlayer> onRequest) {
        PacketRegistrar.registerC2S(NetworkPacketIds.GOOSE_BOOK_REQUEST, Request.class,
                (p, b) -> {}, b -> new Request(), (player, p) -> onRequest.accept(player));
        PacketRegistrar.registerS2C(NetworkPacketIds.GOOSE_BOOK, GooseBook.class,
                GooseBook::encode, GooseBook::decode);
    }

    static void sendSnapshot(ServerPlayer player, Set<ResourceLocation> available, GooseProgress progress) {
        GooseBook book = snapshot(available, progress);
        if (book.counts.size() <= MAX_ENTRIES) {
            PacketRegistrar.sendToPlayer(player, book);
            return;
        }
        // 超大整合包也不能让首次登录的图鉴超过单包解码上限。
        var entries = book.counts.entrySet().iterator();
        boolean incremental = false;
        while (entries.hasNext()) {
            Map<ResourceLocation, Long> page = new HashMap<>();
            while (entries.hasNext() && page.size() < MAX_ENTRIES) {
                var entry = entries.next();
                page.put(entry.getKey(), entry.getValue());
            }
            PacketRegistrar.sendToPlayer(player, new GooseBook(page, incremental));
            incremental = true;
        }
    }

    static GooseBook update(ResourceLocation id, long count) {
        return new GooseBook(Map.of(id, count), true);
    }

    static GooseBook snapshot(Set<ResourceLocation> available, GooseProgress progress) {
        Set<ResourceLocation> owned = progress.ids();
        Map<ResourceLocation, Long> counts = new HashMap<>();
        for (ResourceLocation id : available) {
            counts.put(id, owned.contains(id) ? Math.max(1, progress.repeated(id)) : 0L);
        }
        return new GooseBook(counts, false);
    }

    void encode(FriendlyByteBuf b) {
        b.writeBoolean(incremental);
        b.writeVarInt(counts.size());
        counts.forEach((id, count) -> {
            b.writeResourceLocation(id);
            b.writeVarLong(count);
        });
    }

    static GooseBook decode(FriendlyByteBuf b) {
        boolean incremental = b.readBoolean();
        int size = b.readVarInt();
        if (size < 0 || size > MAX_ENTRIES || size > b.readableBytes() / 2) throw new IllegalArgumentException("Invalid Goose book length");
        Map<ResourceLocation, Long> counts = new HashMap<>();
        for (int i = 0; i < size; i++) counts.put(b.readResourceLocation(), b.readVarLong());
        return new GooseBook(counts, incremental);
    }
}
