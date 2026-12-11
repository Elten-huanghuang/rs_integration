package com.huanghuang.rsintegration.util;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

import java.util.List;

public final class ItemStackUtils {
    /** Maximum safe count for network serialization (FriendlyByteBuf limit ≈ 127 bytes). */
    private static final int MAX_NETWORK_COUNT = 64;

    private ItemStackUtils() {}

    /** Server-safe item identifier for diagnostics. Never resolves a hover name. */
    public static String registryId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "empty";
        var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id == null ? "unknown" : id.toString();
    }

    /** 合并虚拟库存中的同类栈，单栈放不下的数量另存一栈。 */
    public static void mergeIntoVirtualInventory(List<ItemStack> inventory, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        int remaining = stack.getCount();
        for (ItemStack existing : inventory) {
            if (existing.isEmpty() || !ItemStack.isSameItemSameTags(existing, stack)) continue;
            int moved = Math.min(remaining, Integer.MAX_VALUE - existing.getCount());
            if (moved == 0) continue;
            existing.grow(moved);
            remaining -= moved;
            if (remaining == 0) return;
        }
        inventory.add(stack.copyWithCount(remaining));
    }

    /** Returns true if the stack is safe for network transmission. */
    public static boolean isSafeForNetwork(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return true;
        return stack.getCount() <= MAX_NETWORK_COUNT;
    }

    /** Creates a network-safe display copy with count capped at 1 (base multiplier).
     *  For use in PlanResponse — the client knows repeatCount separately. */
    public static ItemStack toNetworkDisplay(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return ItemStack.EMPTY;
        ItemStack display = stack.copy();
        if (display.getCount() > 1) display.setCount(1);
        return display;
    }

    /** Clamp count to network-safe maximum. */
    public static ItemStack clampForNetwork(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return ItemStack.EMPTY;
        if (stack.getCount() > MAX_NETWORK_COUNT) {
            ItemStack safe = stack.copy();
            safe.setCount(MAX_NETWORK_COUNT);
            return safe;
        }
        return stack;
    }

    /**
     * 将没有任何字段的根物品标签视为没有标签。
     * 空 tag 不携带物品身份信息，但 RS 会把它和无 tag 当成两个变体。
     */
    public static ItemStack normalizeEmptyTag(ItemStack stack) {
        if (stack == null || stack.isEmpty() || stack.getTag() == null || !stack.getTag().isEmpty()) {
            return stack;
        }
        ItemStack normalized = stack.copy();
        normalized.setTag(null);
        return normalized;
    }

    /** 比较实物变体，忽略数量，保留 NBT 和可序列化的 Forge 能力。 */
    public static boolean sameSerializedIdentity(ItemStack left, ItemStack right) {
        if (left.isEmpty() || right.isEmpty()) return left.isEmpty() && right.isEmpty();
        return left.getItem() == right.getItem()
                && left.copyWithCount(1).save(new CompoundTag())
                .equals(right.copyWithCount(1).save(new CompoundTag()));
    }
}
