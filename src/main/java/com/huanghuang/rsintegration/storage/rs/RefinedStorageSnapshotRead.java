package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.List;
import java.util.ArrayList;
import java.util.Objects;
import java.util.function.Consumer;

public final class RefinedStorageSnapshotRead {
    private final boolean available;
    private final List<ItemStack> items;
    @Nullable
    private final long[] exactAmounts;

    RefinedStorageSnapshotRead(boolean available, List<ItemStack> items) {
        this(available, items, null, false);
    }

    private RefinedStorageSnapshotRead(boolean available, List<ItemStack> items,
                                       @Nullable long[] exactAmounts, boolean ownedCopies) {
        Objects.requireNonNull(items, "items");
        if (ownedCopies) {
            this.items = List.copyOf(items);
        } else {
            List<ItemStack> copied = new ArrayList<>(items.size());
            for (ItemStack item : items) {
                copied.add(Objects.requireNonNull(item, "item").copy());
            }
            this.items = List.copyOf(copied);
        }
        this.available = available;
        this.exactAmounts = exactAmounts;
        if (!available && !this.items.isEmpty()) {
            throw new IllegalArgumentException("unavailable snapshot cannot contain items");
        }
        if (exactAmounts != null && exactAmounts.length != this.items.size()) {
            throw new IllegalArgumentException("exactAmounts length must match items size");
        }
    }

    static RefinedStorageSnapshotRead available(List<ItemStack> items) {
        return new RefinedStorageSnapshotRead(true, items, null, false);
    }

    static RefinedStorageSnapshotRead availableWithExactAmounts(List<ItemStack> ownedItems, long[] exactAmounts) {
        return new RefinedStorageSnapshotRead(true, ownedItems, exactAmounts, true);
    }

    static RefinedStorageSnapshotRead unavailable() {
        return new RefinedStorageSnapshotRead(false, List.of(), null, true);
    }

    boolean available() {
        return available;
    }

    public List<ItemStack> items() {
        return items.stream().map(ItemStack::copy).toList();
    }

    boolean hasExactAmounts() {
        return exactAmounts != null;
    }

    // 仅供同包内的映射器读取；对外访问仍返回防御性副本。
    void forEachInternalItem(Consumer<ItemStack> consumer) {
        items.forEach(consumer);
    }

    @FunctionalInterface
    interface InternalItemConsumer {
        void accept(ItemStack stack, long precomputedExactAmount);
    }

    void forEachInternalItemWithAmount(InternalItemConsumer consumer) {
        int size = items.size();
        long[] amounts = this.exactAmounts;
        for (int i = 0; i < size; i++) {
            consumer.accept(items.get(i), amounts != null ? amounts[i] : -1L);
        }
    }
}
