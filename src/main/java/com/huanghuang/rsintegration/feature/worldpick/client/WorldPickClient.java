package com.huanghuang.rsintegration.feature.worldpick.client;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.huanghuang.rsintegration.api.RSIItemRetrieval.Status;
import com.huanghuang.rsintegration.api.RSIItemRetrievalInput;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.feature.worldpick.WorldPickPacket;
import com.huanghuang.rsintegration.network.packet.ClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.RsiChatNotifier.Level;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;

import java.util.concurrent.TimeUnit;

public final class WorldPickClient {
    private static boolean initialized;
    private static long nextId;
    private static final Cache<Long, ItemStack> PENDING = CacheBuilder.newBuilder()
            .maximumSize(128).expireAfterWrite(30, TimeUnit.SECONDS).build();

    private WorldPickClient() {}

    public static void init() {
        if (initialized) return;
        initialized = true;
        ClientPacketBridge.bind(WorldPickPacket.Reply.class, WorldPickClient::onResult);
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> PENDING.invalidateAll());
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST,
                WorldPickClient::onPickBlock);
    }

    private static void onPickBlock(InputEvent.InteractionKeyMappingTriggered event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (event.isCanceled() || event.getKeyMapping() != minecraft.options.keyPickItem) return;
        if (minecraft.screen != null || minecraft.player == null || minecraft.level == null) return;
        if (minecraft.player.getAbilities().instabuild || minecraft.player.isSpectator()) return;
        if (!(minecraft.hitResult instanceof BlockHitResult hit)
                || hit.getType() != HitResult.Type.BLOCK) return;

        var state = minecraft.level.getBlockState(hit.getBlockPos());
        ItemStack target = state.getCloneItemStack(hit, minecraft.level,
                hit.getBlockPos(), minecraft.player);
        if (target.isEmpty()) return;

        if (RSIItemRetrievalInput.dispatch(new RSIItemRetrievalInput.Context(
                new RSIItemRetrievalInput.WorldPick(hit), target,
                event.getKeyMapping().getKey(),
                RSIItemRetrievalInput.Modifiers.current()))) {
            event.setCanceled(true);
            return;
        }

        // 背包已有匹配物品时交给原版选取。
        if (!minecraft.player.getMainHandItem().isEmpty()
                || minecraft.player.getInventory().findSlotMatchingItem(target) >= 0) return;

        event.setCanceled(true);
        var packet = new WorldPickPacket(++nextId, minecraft.player.getInventory().selected, target);
        PENDING.put(packet.id(), packet.target());
        PacketRegistrar.sendToServer(packet);
    }

    private static void onResult(WorldPickPacket.Reply reply) {
        ItemStack target = PENDING.asMap().remove(reply.id());
        var player = Minecraft.getInstance().player;
        if (target == null || player == null) return;
        var result = reply.result();
        if (result.status() == Status.INDETERMINATE) {
            player.displayClientMessage(RsiChatNotifier.formatBody(Level.WARN,
                    "rsi.world_pick.indeterminate", result.deliveredCount()), true);
        } else if (result.deliveredCount() > 0) {
            player.displayClientMessage(RsiChatNotifier.formatBody(Level.SUCCESS,
                    "rsi.world_pick.extracted", target.getHoverName(), result.deliveredCount()), true);
        } else {
            String key = switch (result.status()) {
                case OUT_OF_STOCK -> RecipeBrowserBridge.addFavorite(target)
                        == RecipeBrowserBridge.FavoriteResult.UNAVAILABLE
                        ? "rsi.world_pick.bookmark_unavailable" : "rsi.world_pick.bookmarked";
                case NO_NETWORK -> "rsi.jei.pull.no_network";
                case NO_PERMISSION -> "rsi.jei.pull.no_permission";
                case NO_SPACE -> "rsi.jei.pull.inventory_full";
                default -> "rsi.jei.pull.failed";
            };
            player.displayClientMessage(RsiChatNotifier.formatBody(Level.WARN, key, target.getHoverName()), true);
        }
    }
}
