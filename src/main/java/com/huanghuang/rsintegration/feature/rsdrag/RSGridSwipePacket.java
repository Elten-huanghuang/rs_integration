package com.huanghuang.rsintegration.feature.rsdrag;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.RsiChatNotifier.Level;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;

import java.util.ArrayList;
import java.util.List;

/** Ctrl 滑动只从发起操作的终端取物，不能回退到背包中的另一张网络。 */
public record RSGridSwipePacket(int containerId, List<ItemStack> items) {
    private static final RSDragQueue SWIPES = new RSDragQueue();
    private static final PlayerRateLimiter LIMITER = new PlayerRateLimiter();

    public RSGridSwipePacket {
        if (items.isEmpty() || items.size() > RSDragQueue.MAX_ITEMS) {
            throw new IllegalArgumentException("invalid grid swipe size");
        }
        items = List.copyOf(items);
    }

    public static void register() {
        PacketRegistrar.registerC2S(NetworkPacketIds.RS_GRID_SWIPE, RSGridSwipePacket.class,
                RSGridSwipePacket::encode, RSGridSwipePacket::decode, RSGridSwipePacket::handle);
        MinecraftForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) LIMITER.remove(player.getUUID());
        });
        MinecraftForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> LIMITER.clear());
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeVarInt(containerId);
        buf.writeVarInt(items.size());
        for (ItemStack item : items) buf.writeItem(item);
    }

    static RSGridSwipePacket decode(FriendlyByteBuf buf) {
        int menu = buf.readVarInt();
        int count = buf.readVarInt();
        if (count <= 0 || count > RSDragQueue.MAX_ITEMS) throw new IllegalArgumentException("invalid grid swipe size");
        List<ItemStack> items = new ArrayList<>(count);
        for (int i = 0; i < count; i++) items.add(buf.readItem());
        return new RSGridSwipePacket(menu, items);
    }

    static void handle(ServerPlayer player, RSGridSwipePacket packet) {
        if (!(player.containerMenu instanceof GridContainerMenu menu) || menu.containerId != packet.containerId
                || LIMITER.isRateLimited(player.getUUID(), 100)) {
            report(player, new RSDragQueue.Result(RSDragQueue.Outcome.BUSY, 0));
            return;
        }
        SWIPES.submit(player, packet.items, current -> resolve(current, menu), RSGridSwipePacket::report);
    }

    private static INetwork resolve(ServerPlayer player, GridContainerMenu menu) {
        if (player.containerMenu != menu || player.isSpectator()
                || !RSIntegrationConfig.enabled(RSIntegrationConfig.COMMON_SPEC,
                        RSIntegrationConfig.ENABLE_RS_GRID_SWIPE_EXTRACT)
                || !(menu.getGrid() instanceof INetworkAwareGrid grid)
                || (grid.getGridType() != GridType.NORMAL && grid.getGridType() != GridType.CRAFTING)
                || !menu.stillValid(player) || !grid.isGridActive()) return null;
        return grid.getNetwork();
    }

    private static void report(ServerPlayer player, RSDragQueue.Result result) {
        boolean complete = result.outcome() == RSDragQueue.Outcome.COMPLETE;
        String key = complete ? "rsi.swipe.extracted"
                : result.actual() > 0 ? "rsi.swipe.partial" : "rsi.swipe.failed";
        player.displayClientMessage(RsiChatNotifier.formatBody(
                complete ? Level.SUCCESS : Level.WARN, key, result.actual()), true);
    }
}
