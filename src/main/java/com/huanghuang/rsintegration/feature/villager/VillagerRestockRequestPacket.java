package com.huanghuang.rsintegration.feature.villager;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

public record VillagerRestockRequestPacket(int offerIndex) {
    private static final int INVENTORY_START = 3;
    private static final int INVENTORY_END = 39;

    public static void encode(VillagerRestockRequestPacket p, FriendlyByteBuf b) { b.writeVarInt(p.offerIndex); }
    public static VillagerRestockRequestPacket decode(FriendlyByteBuf b) { return new VillagerRestockRequestPacket(b.readVarInt()); }
    public static void handle(VillagerRestockRequestPacket p, Supplier<NetworkEvent.Context> cs) {
        NetworkEvent.Context c=cs.get(); c.enqueueWork(() -> run(c.getSender(), p.offerIndex)); c.setPacketHandled(true);
    }

    static void runFor(ServerPlayer player, int index) { run(player, index); }

    private static void run(ServerPlayer player, int index) {
        if (player == null || !(player.containerMenu instanceof MerchantMenu menu)
                || index < 0 || index >= menu.getOffers().size()) {
            send(player, new VillagerRestockResultPacket(VillagerRestockResultPacket.Status.INVALID, 0, 0, List.of()));
            return;
        }
        send(player, restock(player, menu, index, () -> StorageRestockSupport.resolve(player).orElse(null)));
    }

    static VillagerRestockResultPacket restock(ServerPlayer player, MerchantMenu menu, int index,
                                               Supplier<CraftStorageEndpoint> resolveEndpoint) {
        MerchantOffer offer = menu.getOffers().get(index);
        // 上一批可能刚好售罄，此时不再从物品栏或网络提取。
        if (offer.isOutOfStock()) {
            return new VillagerRestockResultPacket(VillagerRestockResultPacket.Status.INVALID, 0, 0, List.of());
        }
        menu.setSelectionHint(index);
        ItemStack[] costs = {offer.getCostA(), offer.getCostB()};
        for (int i = 0; i < costs.length; i++) {
            Slot slot = menu.getSlot(i);
            if (slot.hasItem() && !accepts(costs[i], slot.getItem())) {
                menu.quickMoveStack(player, i);
                if (slot.hasItem()) {
                    menu.broadcastChanges();
                    return new VillagerRestockResultPacket(VillagerRestockResultPacket.Status.INVALID, 0, 0, List.of());
                }
            }
        }

        int inventory = 0;
        int fromRs = 0;
        CraftStorageEndpoint endpoint = resolveEndpoint.get();
        boolean denied = endpoint != null && !StorageRestockSupport.canExtract(endpoint, player);
        List<VillagerRestockResultPacket.Missing> missing = new ArrayList<>(2);
        // 两项付款是同种物品时，先补有标签要求的槽，避免宽松付款抢走其材料。
        int first = !costs[1].isEmpty() && costs[0].is(costs[1].getItem())
                && !costs[0].hasTag() && costs[1].hasTag() ? 1 : 0;
        for (int i = 0; i < costs.length; i++) {
            int slotIndex = (first + i) % costs.length;
            ItemStack cost = costs[slotIndex];
            if (cost.isEmpty()) continue;
            Slot slot = menu.getSlot(slotIndex);
            ItemStack payment = slot.getItem();
            ItemStack template = payment.isEmpty()
                    ? selectVariant(menu, slot, cost, denied ? null : endpoint, player) : payment;
            int needed = target(slot, template) - payment.getCount();
            int moved = fillFromInventory(menu, slot, template, needed);
            inventory += moved;
            needed -= moved;
            if (needed > 0 && endpoint != null && !denied) {
                ItemStack extracted = StorageRestockSupport.extractStackable(endpoint, player, template, needed);
                if (!extracted.isEmpty()) {
                    addPayment(slot, extracted, extracted.getCount());
                    fromRs += extracted.getCount();
                    needed -= extracted.getCount();
                }
            }
            if (needed > 0) missing.add(new VillagerRestockResultPacket.Missing(template.copyWithCount(1), needed));
        }
        menu.broadcastChanges();
        var status = missing.isEmpty() ? VillagerRestockResultPacket.Status.COMPLETE
                : denied ? VillagerRestockResultPacket.Status.NO_PERMISSION
                : endpoint == null ? VillagerRestockResultPacket.Status.NO_NETWORK
                : VillagerRestockResultPacket.Status.PARTIAL;
        return new VillagerRestockResultPacket(status, inventory, fromRs, missing);
    }

    private static boolean accepts(ItemStack cost, ItemStack stack) {
        // 原版交易只要求付款包含配方指定的标签，不要求完整标签相同。
        return !cost.isEmpty() && !stack.isEmpty() && stack.is(cost.getItem())
                && (!cost.hasTag() || stack.hasTag() && NbtUtils.compareNbt(cost.getTag(), stack.getTag(), false));
    }

    private static int fillFromInventory(MerchantMenu menu, Slot slot, ItemStack template, int needed) {
        int moved = 0;
        for (int i = INVENTORY_START; i < INVENTORY_END && moved < needed; i++) {
            Slot source = menu.getSlot(i);
            ItemStack stack = source.getItem();
            if (!stack.isEmpty() && ItemStack.isSameItemSameTags(template, stack)) {
                moved += source.remove(Math.min(needed - moved, stack.getCount())).getCount();
                source.setChanged();
            }
        }
        if (moved > 0) addPayment(slot, template, moved);
        return moved;
    }

    private static ItemStack selectVariant(MerchantMenu menu, Slot slot, ItemStack cost,
                                           CraftStorageEndpoint endpoint, ServerPlayer player) {
        ItemStack best = cost;
        int bestAmount = 0;
        for (int i = INVENTORY_START; i < INVENTORY_END; i++) {
            ItemStack candidate = menu.getSlot(i).getItem();
            if (!accepts(cost, candidate)) continue;
            int amount = inventoryAmount(menu, candidate, target(slot, candidate));
            if (prefer(cost, candidate, amount, best, bestAmount)) {
                best = candidate;
                bestAmount = amount;
            }
        }
        if (endpoint == null || bestAmount >= cost.getCount()) return best.copyWithCount(1);

        var snapshot = endpoint.snapshot(player, Set.of(cost.getItem())).snapshot().orElse(null);
        // 没有库存快照时，仍可按物品栏选中的变体或原版模板精确取物。
        if (snapshot == null) return best.copyWithCount(1);
        for (var entry : snapshot.items()) {
            ItemStack candidate = entry.stack();
            if (!accepts(cost, candidate)) continue;
            int limit = target(slot, candidate);
            int stored = (int) Math.min(limit, entry.amount());
            int amount = stored + inventoryAmount(menu, candidate, limit - stored);
            if (prefer(cost, candidate, amount, best, bestAmount)) {
                best = candidate;
                bestAmount = amount;
            }
        }
        return best.copyWithCount(1);
    }

    private static int inventoryAmount(MerchantMenu menu, ItemStack template, int limit) {
        int amount = 0;
        for (int i = INVENTORY_START; i < INVENTORY_END && amount < limit; i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (!stack.isEmpty() && ItemStack.isSameItemSameTags(template, stack)) {
                amount += Math.min(limit - amount, stack.getCount());
            }
        }
        return amount;
    }

    private static boolean prefer(ItemStack cost, ItemStack candidate, int amount, ItemStack best, int bestAmount) {
        if (amount <= 0) return false;
        // 没有足够的原样物品完成一笔交易时，优先选择数量更多的可堆叠变体。
        boolean exact = amount >= cost.getCount() && ItemStack.isSameItemSameTags(cost, candidate);
        boolean bestExact = bestAmount >= cost.getCount() && ItemStack.isSameItemSameTags(cost, best);
        return exact != bestExact ? exact : amount > bestAmount;
    }

    private static int target(Slot slot, ItemStack stack) {
        return Math.min(slot.getMaxStackSize(stack), stack.getMaxStackSize());
    }

    private static void addPayment(Slot slot, ItemStack stack, int count) {
        ItemStack payment = slot.getItem();
        slot.set(payment.isEmpty() ? stack.copyWithCount(count) : payment.copyWithCount(payment.getCount() + count));
    }

    private static void send(ServerPlayer p, VillagerRestockResultPacket result) {
        if (p != null) NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> p), result);
    }
}
