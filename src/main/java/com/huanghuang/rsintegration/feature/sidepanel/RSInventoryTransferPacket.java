package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.wrapper.CombinedInvWrapper;
import net.minecraftforge.items.wrapper.PlayerArmorInvWrapper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;
import net.minecraftforge.items.wrapper.PlayerOffhandInvWrapper;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 点击 JEI 配方页的侧边栏加号后，从 RS 网络提取一组材料，
 * 放入玩家主背包、护甲栏和副手栏。
 */
public final class RSInventoryTransferPacket {

    final ResourceLocation recipeId;

    public RSInventoryTransferPacket(ResourceLocation recipeId) {
        this.recipeId = recipeId;
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(recipeId);
    }

    static RSInventoryTransferPacket decode(FriendlyByteBuf buf) {
        return new RSInventoryTransferPacket(buf.readResourceLocation());
    }

    static void handle(RSInventoryTransferPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player == null) {
            context.setPacketHandled(true);
            return;
        }
        if (player instanceof FakePlayer) {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> {
            // 每项材料都可能扫描整个网络缓存，先限制请求频率。
            if (SidePanelRequestRateLimiter.isTransferRateLimited(player.getUUID())) {
                return;
            }
            try {
                execute(player, packet.recipeId);
            } catch (Exception e) {
                RsiCore.LOGGER.error("[RSI-InvTransfer] Failed for {}:",
                        packet.recipeId, e);
                RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE,
                        "rsi.side_panel.transfer_failed", packet.recipeId.toString());
            }
        });
        context.setPacketHandled(true);
    }

    private static final int MAX_DROPS = 20; // §13.5 N-3：掉落数量限制

    private static void execute(ServerPlayer player, ResourceLocation recipeId) {
        if (!RSIntegrationConfig.ENABLE_RS_SIDE_PANEL.get()) return;

        Recipe<?> recipe = player.serverLevel().getRecipeManager()
                .byKey(recipeId).orElse(null);
        if (recipe == null) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.side_panel.transfer_no_recipe", recipeId.toString());
            return;
        }

        List<IngredientSpec> specs = RecipeIngredients.extractIngredientSpecs(recipe);
        RsiCore.LOGGER.debug("[RSI-InvTransfer] Recipe {} → {} ingredient specs",
                recipeId, specs != null ? specs.size() : 0);
        if (specs != null) {
            for (int i = 0; i < specs.size(); i++) {
                IngredientSpec s = specs.get(i);
                ItemStack[] items = s.ingredient().getItems();
                RsiCore.LOGGER.debug("[RSI-InvTransfer]   spec[{}]: count={}, items={}",
                        i, s.count(), items.length > 0 ? items[0].getDescriptionId() : "(empty)");
            }
        }
        if (specs == null || specs.isEmpty()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.side_panel.transfer_no_ingredients");
            return;
        }

        // JEI / EMI 的加号无须已展开侧栏，但不能操作已经关闭的旧终端。
        INetwork network = RSIntegrationNetwork.resolveSidePanelAccess(player);
        if (network == null || !network.canRun()) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.side_panel.transfer_no_network");
            return;
        }

        if (network.getSecurityManager() != null
                && !network.getSecurityManager().hasPermission(Permission.EXTRACT, player)) {
            RsiChatNotifier.sendError(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.side_panel.transfer_no_permission");
            return;
        }

        CraftStorageEndpoint endpoint = CraftStorageEndpoints.fromResolvedNetwork(network);
        var inv = new CombinedInvWrapper(
                new PlayerMainInvWrapper(player.getInventory()),
                new PlayerArmorInvWrapper(player.getInventory()),
                new PlayerOffhandInvWrapper(player.getInventory()));

        var cacheList = network.getItemStorageCache().getList();
        List<ItemStack> cacheStacks = new ArrayList<>();
        if (cacheList != null) {
            for (var entry : cacheList.getStacks()) {
                cacheStacks.add(entry.getStack());
            }
        }

        int transferred = 0;
        int missing = 0;
        int dropsRemaining = MAX_DROPS;
        for (IngredientSpec spec : specs) {
            if (spec.isEmpty()) continue;
            int needed = spec.count();

            for (ItemStack stored : cacheStacks) {
                if (needed <= 0) break;
                if (!spec.ingredient().test(stored)) continue;
                int take = Math.min(needed, stored.getCount());
                if (take <= 0) continue;

                ItemStack req = stored.copy();
                req.setCount(take);
                ItemStack extracted = CraftStorageEndpoints.extractExact(
                        endpoint, player, req, take, false);
                if (!extracted.isEmpty()) {
                    ItemStack remainder = ItemHandlerHelper.insertItemStacked(inv, extracted, false);
                    if (!remainder.isEmpty()) {
                        if (dropsRemaining > 0) {
                            player.drop(remainder, false);
                            dropsRemaining--;
                        } else {
                            returnOverflow(endpoint, player, remainder);
                        }
                    }
                    transferred += extracted.getCount() - remainder.getCount();
                    needed -= extracted.getCount();
                }
            }
            if (needed > 0) missing++;
        }

        player.containerMenu.broadcastChanges();
        player.connection.send(new ClientboundContainerSetSlotPacket(
                -1, player.containerMenu.getStateId(), -1, player.containerMenu.getCarried()));

        int finalTransferred = transferred;
        if (finalTransferred > 0) {
            player.displayClientMessage(Component.translatable(
                    "rsi.side_panel.transferred", finalTransferred), false);
        }
        if (missing > 0) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE,
                    "rsi.side_panel.transfer_missing", missing);
        }
    }

    private static void returnOverflow(CraftStorageEndpoint endpoint, ServerPlayer player, ItemStack stack) {
        var result = CraftStorageEndpoint.insertInternal(endpoint, player, stack, false);
        var remainder = result.remainder();
        if (remainder.isEmpty()) {
            RsiCore.LOGGER.error("[RSI-InvTransfer] 退料写回结果不确定，不重复返还：{}（{}）",
                    stack, result.diagnosticCode());
            return;
        }
        ItemStack rejected = remainder.orElseThrow();
        if (rejected.isEmpty()) return;

        // 掉落额度已用完，只暂存 RS 明确退回的数量。
        CraftItemRecovery recovery = CraftItemRecovery.get(player.server);
        var owner = player.getUUID();
        boolean alreadyPending = recovery.hasPending(owner);
        recovery.retain(owner, rejected);
        if (!alreadyPending) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.CRAFTING, "rsi.item_recovery.pending");
        }
    }
}
