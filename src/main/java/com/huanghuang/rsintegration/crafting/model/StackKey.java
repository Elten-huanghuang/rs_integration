package com.huanghuang.rsintegration.crafting.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.concurrent.ConcurrentHashMap;

/** 库存快照和规划共用的物品变体身份。 */
public record StackKey(Item item, @Nullable String tag) {
    private static final ConcurrentHashMap<Item, StackKey> PLAIN_CACHE = new ConcurrentHashMap<>(512);

    public StackKey {
        tag = CanonicalNbt.normalizeSnbt(tag);
    }

    public static StackKey plain(Item item) {
        return PLAIN_CACHE.computeIfAbsent(item, key -> new StackKey(key, null));
    }

    /** 构造已知规范 SNBT（或 null/空串）的键，跳过冗余的 TagParser 归一化。 */
    public static StackKey fromCanonical(Item item, @Nullable String canonicalTag) {
        if (canonicalTag == null || canonicalTag.isEmpty()) {
            return plain(item);
        }
        return new StackKey(item, CanonicalNbt.trustCanonical(canonicalTag));
    }

    public static StackKey of(ItemStack stack, boolean includeNbt) {
        Item item = stack.getItem();
        CompoundTag raw = includeNbt ? stack.getTag() : null;
        if (raw == null || raw.isEmpty()) {
            return plain(item);
        }
        return new StackKey(item, CanonicalNbt.exactSnbt(raw));
    }

    public ItemStack toStack() {
        ItemStack stack = new ItemStack(item);
        if (tag != null) {
            CompoundTag parsed = CanonicalNbt.copyParsedTag(tag);
            if (parsed != null) stack.setTag(parsed);
        }
        return stack;
    }
}
