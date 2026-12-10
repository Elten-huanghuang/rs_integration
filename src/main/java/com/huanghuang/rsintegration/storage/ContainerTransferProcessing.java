package com.huanghuang.rsintegration.storage;

import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.CommitResult;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Consumption;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Context;
import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Processor;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Registry and settlement of one slot's offer, owned by the server transfer loop. */
public final class ContainerTransferProcessing {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<ResourceLocation, Processor> PROCESSORS = new TreeMap<>();

    private ContainerTransferProcessing() {}

    public static synchronized boolean register(ResourceLocation id, Processor processor) {
        return PROCESSORS.putIfAbsent(Objects.requireNonNull(id), Objects.requireNonNull(processor)) == null;
    }

    static synchronized boolean hasProcessors() {
        return !PROCESSORS.isEmpty();
    }

    static synchronized List<Map.Entry<ResourceLocation, Processor>> processors() {
        return PROCESSORS.entrySet().stream().map(Map.Entry::copyOf).toList();
    }

    static Plan prepare(List<Map.Entry<ResourceLocation, Processor>> processors, Context context,
                        ItemStack offered, int slotIndex) {
        for (var entry : processors) {
            try {
                var candidate = entry.getValue().prepare(context, offered.copy());
                if (candidate.isEmpty()) continue;
                Consumption consumption = candidate.get();
                int count = consumption.count();
                if (count > 0 && count <= offered.getCount()) {
                    return new Plan(entry.getKey(), count, consumption);
                }
                LOGGER.warn("Transfer processor {} offered invalid count {} for slot {} (available {})",
                        entry.getKey(), count, slotIndex, offered.getCount());
            } catch (Exception | LinkageError | AssertionError e) {
                LOGGER.warn("Transfer processor {} failed to prepare slot {}", entry.getKey(), slotIndex, e);
            }
        }
        return null;
    }

    // Count is checked as an int separately. Include serialized Forge capabilities in identity.
    private static CompoundTag identity(ItemStack stack) {
        CompoundTag tag = stack.save(new CompoundTag());
        tag.remove("Count");
        return tag;
    }

    static boolean matches(ItemStack actual, ItemStack template, int count) {
        return count == 0 ? actual.isEmpty() : actual.getCount() == count && sameItem(actual, template);
    }

    private static boolean sameItem(ItemStack left, ItemStack right) {
        return !left.isEmpty() && left.getItem() == right.getItem() && identity(left).equals(identity(right));
    }

    record Plan(ResourceLocation id, int count, Consumption consumption) {
        ItemStack detach(ServerPlayer player, Slot slot, int slotIndex, ItemStack offered) {
            ItemStack detached = slot.remove(count);
            if (!detached.isEmpty()) slot.setChanged();
            ItemStack live = slot.getItem();
            if (matches(detached, offered, count) && matches(live, offered, offered.getCount() - count)) {
                return detached;
            }
            // A custom slot may return a short extraction, or a copy without debiting anything.
            int stillPresent = sameItem(live, offered) ? live.getCount() : 0;
            int removed = Math.min(detached.getCount(), offered.getCount() - stillPresent);
            if (removed > 0) restore(player, slot, detached.copyWithCount(removed));
            LOGGER.warn("Transfer processor {} skipped slot {} after inconsistent extraction (requested {}, returned {}, left {})",
                    id, slotIndex, count, detached.getCount(), live.getCount());
            return ItemStack.EMPTY;
        }

        CommitResult commit(ItemStack detached, int slotIndex) {
            try {
                CommitResult result = consumption.commit(detached.copy());
                if (result == CommitResult.CONSUMED || result == CommitResult.DECLINED) return result;
                LOGGER.error("Indeterminate transfer from processor {} at slot {}, detached {}", id, slotIndex, count);
            } catch (Exception | LinkageError | AssertionError e) {
                LOGGER.error("Transfer processor {} failed at slot {}, detached {}", id, slotIndex, count, e);
            }
            return CommitResult.INDETERMINATE;
        }
    }

    static void restore(ServerPlayer player, Slot slot, ItemStack detached) {
        ItemStack live = slot.getItem();
        if (live.isEmpty()) {
            slot.set(detached);
        } else if (sameItem(live, detached)) {
            slot.set(live.copyWithCount(live.getCount() + detached.getCount()));
        } else {
            // Preserve a replacement stack (for example, a machine that refilled its output).
            player.getInventory().placeItemBackInInventory(detached);
        }
    }
}
