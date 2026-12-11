package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.storage.StorageItemKey;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Builds keys with RS's authoritative item-and-tag equality while retaining full Forge payloads. */
public final class RefinedStorageItemKeys {
    private static final ConcurrentHashMap<Item, StorageItemKey> PLAIN_CACHE = new ConcurrentHashMap<>(512);

    private RefinedStorageItemKeys() {}

    static StorageItemKey fromStack(ItemStack stack) {
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) throw new IllegalArgumentException("stack must not be empty");
        // 无 NBT 且无 Forge 能力的纯物品直接复用不可变缓存键，零 save/序列化分配。
        if (stack.getTag() == null && stack.areCapsCompatible((CapabilityDispatcher) null)) {
            StorageItemKey cached = PLAIN_CACHE.get(stack.getItem());
            if (cached != null) return cached;
            ItemStack normalized = new ItemStack(stack.getItem(), 1);
            CompoundTag payload = normalized.save(new CompoundTag());
            CompoundTag canonical = new CompoundTag();
            canonical.putString("item", BuiltInRegistries.ITEM.getKey(normalized.getItem()).toString());
            StorageItemKey built = StorageItemKey.withOwnedCanonicalIdentity(
                    RefinedStorageIds.BACKEND, payload, canonical, normalized);
            if (!payload.contains("tag") && !payload.contains("ForgeCaps")) {
                StorageItemKey raced = PLAIN_CACHE.putIfAbsent(stack.getItem(), built);
                return raced != null ? raced : built;
            }
            return built;
        }
        ItemStack normalized = stack.copyWithCount(1);
        CompoundTag payload = normalized.save(new CompoundTag());
        CompoundTag canonical = new CompoundTag();
        canonical.putString("item", BuiltInRegistries.ITEM.getKey(normalized.getItem()).toString());
        if (normalized.getTag() != null) canonical.put("tag", normalized.getTag().copy());
        return StorageItemKey.withOwnedCanonicalIdentity(
                RefinedStorageIds.BACKEND, payload, canonical, normalized);
    }
}
