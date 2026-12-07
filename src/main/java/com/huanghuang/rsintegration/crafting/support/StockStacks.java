package com.huanghuang.rsintegration.crafting.support;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 将库存计数恢复为物品栈表示。 */
public final class StockStacks {
    private StockStacks() {}

    public static List<ItemStack> stacksFromKeyedCounts(Map<StackKey, ? extends Number> counts) {
        List<ItemStack> list = new ArrayList<>();
        for (var entry : counts.entrySet()) {
            long remaining = Math.max(0L, entry.getValue().longValue());
            while (remaining > 0L) {
                int count = SaturatingLongMath.clampToInt(remaining);
                StackKey key = entry.getKey();
                ItemStack stack = new ItemStack(key.item(), count);
                if (key.tag() != null) {
                    try {
                        stack.setTag(TagParser.parseTag(key.tag()));
                    } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] NBT parse failed", e); }
                }
                list.add(stack);
                remaining -= count;
            }
        }
        return list;
    }
}
