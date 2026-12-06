package com.huanghuang.rsintegration.crafting.model;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.CanonicalNbt;
import net.minecraft.nbt.TagParser;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;

/** 库存快照和规划共用的物品变体身份。 */
public record StackKey(Item item, @Nullable String tag) {
    public StackKey {
        tag = CanonicalNbt.normalizeSnbt(tag);
    }

    public static StackKey of(ItemStack stack, boolean includeNbt) {
        Item item = stack.getItem();
        String tag = includeNbt ? CanonicalNbt.exactSnbt(stack.getTag()) : null;
        return new StackKey(item, tag);
    }

    public ItemStack toStack() {
        ItemStack stack = new ItemStack(item);
        if (tag != null) {
            try {
                stack.setTag(TagParser.parseTag(tag));
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] NBT parse failed", e); }
        }
        return stack;
    }
}
