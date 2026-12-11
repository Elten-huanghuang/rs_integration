package com.huanghuang.rsintegration.feature.containertransfer;

import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

import java.util.function.BiPredicate;
import java.util.function.Consumer;

/** 批量转移中单个源槽的取出与返还。 */
public final class ContainerTransferProcessing {
    private final BiPredicate<ItemStack, ItemStack> sameIdentity;

    public ContainerTransferProcessing(BiPredicate<ItemStack, ItemStack> sameIdentity) {
        this.sameIdentity = sameIdentity;
    }

    public boolean matches(ItemStack actual, ItemStack template, int count) {
        return count == 0 ? actual.isEmpty() : actual.getCount() == count
                && sameIdentity.test(actual, template);
    }

    public ItemStack detach(Slot slot, ItemStack offered, int count, Consumer<ItemStack> recover) {
        ItemStack before = slot.getItem();
        ItemStack detached = slot.remove(count);
        if (detached.isEmpty()) return ItemStack.EMPTY;
        ItemStack live = slot.getItem();
        // 原堆仍是同一实例且未扣减时，不能接受槽位返回的副本。
        if (live == before && matches(live, offered, offered.getCount())) return ItemStack.EMPTY;
        slot.setChanged();
        // 槽位可能同步补货；提交按取出的实物结算，余量由调用方另行复核。
        if (!matches(detached, offered, count)) {
            restore(slot, offered, detached, recover);
            return ItemStack.EMPTY;
        }
        return detached;
    }

    /** 只恢复仍与原堆余量相符的槽；替换品留在原处，取出的物品交给返还入口。 */
    public boolean restore(Slot slot, ItemStack original, ItemStack detached, Consumer<ItemStack> recover) {
        ItemStack live = slot.getItem();
        int expected = original.getCount() - detached.getCount();
        if (expected >= 0 && sameIdentity.test(original, detached)
                && matches(live, original, expected)) {
            slot.set(detached.copyWithCount(original.getCount()));
            return true;
        }
        recover.accept(detached);
        return false;
    }
}
