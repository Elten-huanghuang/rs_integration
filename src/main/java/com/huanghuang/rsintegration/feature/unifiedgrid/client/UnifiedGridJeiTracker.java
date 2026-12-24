package com.huanghuang.rsintegration.feature.unifiedgrid.client;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPatternProvider;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.screen.grid.stack.ItemGridStack;
import com.refinedmods.refinedstorage.util.ItemStackKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** JEI 内部汇总保留任意精度计数，写入显示接口时再限制到 int 范围。 */
public final class UnifiedGridJeiTracker {
    private static final BigInteger MAX_JEI_QUANTITY = BigInteger.valueOf(Integer.MAX_VALUE);

    private UnifiedGridJeiTracker() { }

    public static void attach(UnifiedGridView view, Map<ItemStackKey, Integer> storedItems) {
        Map<UUID, ItemStackKey> keysById = new HashMap<>();
        // 合并后的数量可能超过 long 上限，必须保留完整总数才能在后续扣减时恢复正确余量。
        Map<ItemStackKey, BigInteger> totals = new HashMap<>();
        for (IGridStack stack : view.getAllStacks()) {
            if (!(stack instanceof ItemGridStack item) || item.isCraftable()
                    || item.getStack().getItem() instanceof ICraftingPatternProvider) continue;
            // 与 IngredientTrackerMixin 一致：仅维护空 tag 归一化后的精确 key，宽松降级在查询阶段按真实 key 扣减。
            ItemStackKey key = normalizedKey(item.getStack());
            keysById.put(item.getId(), key);
            totals.merge(key, BigInteger.valueOf(quantityOf(item)), BigInteger::add);
        }
        totals.forEach((key, total) -> storedItems.put(key, clamp(total)));
        view.addQuantityListener(change -> {
            ItemStackKey key = keysById.get(change.stack().getId());
            if (key == null) return;
            long delta = change.after() - change.before();
            BigInteger total = totals.getOrDefault(key, BigInteger.ZERO)
                    .add(BigInteger.valueOf(delta)).max(BigInteger.ZERO);
            totals.put(key, total);
            storedItems.put(key, clamp(total));
        });
    }

    static ItemStackKey normalizedKey(ItemStack stack) {
        ItemStack template = stack.copyWithCount(1);
        CompoundTag tag = template.getTag();
        // 注意：ItemStack.hasTag() 对空 CompoundTag 返回 false，这里必须直接检查 getTag()。
        if (tag != null && tag.isEmpty()) {
            template.setTag(null);
        }
        return new ItemStackKey(template);
    }

    static long quantityOf(ItemGridStack item) {
        if (item instanceof LongItemGridStack longItem) {
            return Math.max(0L, longItem.getLongQuantity());
        }
        return Math.max(0L, item.getQuantity());
    }

    private static int clamp(BigInteger total) {
        return total.max(BigInteger.ZERO).min(MAX_JEI_QUANTITY).intValue();
    }
}
