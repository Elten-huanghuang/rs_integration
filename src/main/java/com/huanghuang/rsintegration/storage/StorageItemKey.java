package com.huanghuang.rsintegration.storage;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Backend-qualified canonical identity, reconstruction payload, and defensive display stack. */
public final class StorageItemKey {
    public static final int MAX_BACKEND_PAYLOAD_BYTES = StorageIdentityBytes.MAX_PAYLOAD_BYTES;
    public static final int MAX_CANONICAL_IDENTITY_BYTES = StorageIdentityBytes.MAX_PAYLOAD_BYTES;
    public static final int MAX_NBT_DEPTH = StorageIdentityBytes.MAX_NBT_DEPTH;
    private static final int PLAIN_CACHE_MAX_BACKENDS = 16;
    private static final ConcurrentHashMap<StorageBackendId, ConcurrentHashMap<Item, StorageItemKey>> PLAIN_CACHE =
            new ConcurrentHashMap<>(4);

    private final StorageBackendId backendId;
    private final ResourceLocation itemType;
    private final CompoundTag backendPayload;
    private final byte[] canonicalIdentity;
    private final ItemStack displayStack;
    private final int hashCode;

    /** Uses deterministic vanilla-compatible NBT identity; NaN is rejected as non-equivalent. */
    public StorageItemKey(StorageBackendId backendId, CompoundTag backendPayload, ItemStack displayStack) {
        this(backendId, backendPayload, StorageIdentityBytes.exact(
                Objects.requireNonNull(backendPayload, "backendPayload")), displayStack, false, true, false);
    }

    private StorageItemKey(StorageBackendId backendId, CompoundTag backendPayload,
                           byte[] canonicalIdentity, ItemStack displayStack,
                           boolean ownedPayload, boolean ownedCanonical, boolean ownedDisplayStack) {
        this.backendId = Objects.requireNonNull(backendId, "backendId");
        Objects.requireNonNull(backendPayload, "backendPayload");
        Objects.requireNonNull(canonicalIdentity, "canonicalIdentity");
        Objects.requireNonNull(displayStack, "displayStack");
        if (backendPayload.isEmpty()) throw new IllegalArgumentException("storage item payload must not be empty");
        if (canonicalIdentity.length == 0) {
            throw new IllegalArgumentException("canonical storage identity must not be empty");
        }
        if (canonicalIdentity.length > MAX_CANONICAL_IDENTITY_BYTES) {
            throw new IllegalArgumentException("canonical storage identity is too large");
        }
        if (displayStack.isEmpty()) throw new IllegalArgumentException("display stack must not be empty");
        this.itemType = BuiltInRegistries.ITEM.getResourceKey(displayStack.getItem())
                .orElseThrow(() -> new IllegalArgumentException("display stack item is not registered"))
                .location();
        this.backendPayload = ownedPayload ? backendPayload : backendPayload.copy();
        this.canonicalIdentity = ownedCanonical ? canonicalIdentity : canonicalIdentity.clone();
        this.displayStack = ownedDisplayStack ? displayStack : displayStack.copyWithCount(1);
        int hash = 31 * backendId.hashCode() + itemType.hashCode();
        this.hashCode = 31 * hash + Arrays.hashCode(this.canonicalIdentity);
    }

    /** Creates a key using the backend's authoritative equality/hash representation. */
    public static StorageItemKey withCanonicalIdentity(StorageBackendId backendId,
                                                       CompoundTag backendPayload,
                                                       byte[] canonicalIdentity,
                                                       ItemStack displayStack) {
        StorageIdentityBytes.validateBounds(Objects.requireNonNull(backendPayload, "backendPayload"));
        return new StorageItemKey(backendId, backendPayload, canonicalIdentity, displayStack, false, false, false);
    }

    /** Creates a key from a structured backend identity while retaining a separate reconstruction payload. */
    public static StorageItemKey withCanonicalIdentity(StorageBackendId backendId,
                                                       CompoundTag backendPayload,
                                                       CompoundTag canonicalIdentity,
                                                       ItemStack displayStack) {
        StorageIdentityBytes.validateBounds(Objects.requireNonNull(backendPayload, "backendPayload"));
        return new StorageItemKey(backendId, backendPayload,
                StorageIdentityBytes.exact(Objects.requireNonNull(canonicalIdentity, "canonicalIdentity")),
                displayStack, false, true, false);
    }

    /** 内部快速工厂：调用方移交私有 payload/displayStack 所有权，省去冗余深拷贝。 */
    public static StorageItemKey withOwnedCanonicalIdentity(StorageBackendId backendId,
                                                            CompoundTag ownedPayload,
                                                            CompoundTag canonicalIdentity,
                                                            ItemStack ownedDisplayStack) {
        StorageIdentityBytes.validateBounds(Objects.requireNonNull(ownedPayload, "backendPayload"));
        return new StorageItemKey(backendId, ownedPayload,
                StorageIdentityBytes.exact(Objects.requireNonNull(canonicalIdentity, "canonicalIdentity")),
                ownedDisplayStack, true, true, true);
    }

    /** Creates a vanilla/Forge stack identity, including serialized capabilities. */
    public static StorageItemKey fromItemStack(StorageBackendId backendId, ItemStack stack) {
        Objects.requireNonNull(backendId, "backendId");
        Objects.requireNonNull(stack, "stack");
        if (stack.isEmpty()) throw new IllegalArgumentException("stack must not be empty");
        // 无 NBT 且无 Forge 能力的纯物品直接复用不可变缓存键，零 save/编码/分配。
        if (stack.getTag() == null && stack.areCapsCompatible((CapabilityDispatcher) null)) {
            ConcurrentHashMap<Item, StorageItemKey> byItem = PLAIN_CACHE.get(backendId);
            if (byItem == null && PLAIN_CACHE.size() < PLAIN_CACHE_MAX_BACKENDS) {
                byItem = PLAIN_CACHE.computeIfAbsent(backendId, ignored -> new ConcurrentHashMap<>(256));
            }
            if (byItem != null) {
                StorageItemKey cached = byItem.get(stack.getItem());
                if (cached != null) return cached;
                ItemStack normalized = new ItemStack(stack.getItem(), 1);
                CompoundTag payload = normalized.save(new CompoundTag());
                StorageItemKey built = new StorageItemKey(backendId, payload,
                        StorageIdentityBytes.exact(payload), normalized, true, true, true);
                if (!payload.contains("tag") && !payload.contains("ForgeCaps")) {
                    StorageItemKey raced = byItem.putIfAbsent(stack.getItem(), built);
                    return raced != null ? raced : built;
                }
                return built;
            }
        }
        ItemStack normalized = stack.copyWithCount(1);
        CompoundTag payload = normalized.save(new CompoundTag());
        return new StorageItemKey(backendId, payload, StorageIdentityBytes.exact(payload),
                normalized, true, true, true);
    }

    public StorageBackendId backendId() { return backendId; }
    public ResourceLocation itemType() { return itemType; }
    Item displayItem() { return displayStack.getItem(); }
    public CompoundTag backendPayload() { return backendPayload.copy(); }
    /** @deprecated use backendPayload(); retained while the adapter prototype is being revised. */
    @Deprecated(forRemoval = false)
    public CompoundTag identity() { return backendPayload(); }
    public byte[] canonicalIdentity() { return canonicalIdentity.clone(); }
    public ItemStack displayStack() { return displayStack.copy(); }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof StorageItemKey key
                && backendId.equals(key.backendId)
                && itemType.equals(key.itemType)
                && Arrays.equals(canonicalIdentity, key.canonicalIdentity);
    }

    @Override
    public int hashCode() {
        return hashCode;
    }
}
