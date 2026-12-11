package com.huanghuang.rsintegration.crafting.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Item and optional NBT identity used by material-flow allocations. */
public record MaterialKey(Item item, @Nullable String tag) {
    private static final ConcurrentHashMap<Item, MaterialKey> PLAIN_CACHE = new ConcurrentHashMap<>(512);

    public MaterialKey {
        Objects.requireNonNull(item, "item");
        tag = CanonicalNbt.normalizeSnbt(tag);
    }

    public static MaterialKey plain(Item item) {
        Objects.requireNonNull(item, "item");
        return PLAIN_CACHE.computeIfAbsent(item, key -> new MaterialKey(key, null));
    }

    /** 构造已知规范 SNBT（或 null/空串）的键，跳过冗余的 TagParser 归一化。 */
    public static MaterialKey fromCanonical(Item item, @Nullable String canonicalTag) {
        Objects.requireNonNull(item, "item");
        if (canonicalTag == null || canonicalTag.isEmpty()) {
            return plain(item);
        }
        return new MaterialKey(item, CanonicalNbt.trustCanonical(canonicalTag));
    }

    public static MaterialKey of(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        Item item = stack.getItem();
        CompoundTag raw = stack.getTag();
        if (raw == null || raw.isEmpty()) {
            return plain(item);
        }
        return new MaterialKey(item, CanonicalNbt.exactSnbt(raw));
    }

    public ItemStack toStack(int count) {
        ItemStack stack = new ItemStack(item, Math.max(1, count));
        if (tag != null) {
            CompoundTag parsed = CanonicalNbt.copyParsedTag(tag);
            if (parsed != null) stack.setTag(parsed);
        }
        return stack;
    }
}
