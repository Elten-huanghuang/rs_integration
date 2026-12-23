package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Sent to the wearer on opening the book, separate from frequent equipment updates. */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public record GooseBook(Map<ResourceLocation, Long> counts) {
    private static final PlayerRateLimiter REQUESTS = new PlayerRateLimiter();
    public record Request() {}

    static void register() {
        PacketRegistrar.registerC2S(NetworkPacketIds.GOOSE_BOOK_REQUEST, Request.class,
                (p, b) -> {}, b -> new Request(), (player, p) -> send(player));
        PacketRegistrar.registerS2C(NetworkPacketIds.GOOSE_BOOK, GooseBook.class,
                GooseBook::encode, GooseBook::decode);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        REQUESTS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) { REQUESTS.clear(); }

    private static void send(ServerPlayer player) {
        if (!GooseService.wearing(player) || REQUESTS.isRateLimited(player.getUUID(), 250)) return;
        PacketRegistrar.sendToPlayer(player, snapshot(GooseService.availableTypes(),
                new GooseProgress(DollTitle.saved(player))));
    }

    static GooseBook snapshot(Set<ResourceLocation> available, GooseProgress progress) {
        Set<ResourceLocation> owned = progress.ids();
        Map<ResourceLocation, Long> counts = new HashMap<>();
        for (ResourceLocation id : available) {
            counts.put(id, owned.contains(id) ? Math.max(1, progress.repeated(id)) : 0L);
        }
        return new GooseBook(counts);
    }

    void encode(FriendlyByteBuf b) {
        b.writeVarInt(counts.size());
        counts.forEach((id, count) -> {
            b.writeResourceLocation(id);
            b.writeVarLong(count);
        });
    }

    static GooseBook decode(FriendlyByteBuf b) {
        int size = b.readVarInt();
        if (size < 0 || size > 10000 || size > b.readableBytes() / 2) throw new IllegalArgumentException("Invalid Goose book length");
        Map<ResourceLocation, Long> counts = new HashMap<>();
        for (int i = 0; i < size; i++) counts.put(b.readResourceLocation(), b.readVarLong());
        return new GooseBook(counts);
    }
}
