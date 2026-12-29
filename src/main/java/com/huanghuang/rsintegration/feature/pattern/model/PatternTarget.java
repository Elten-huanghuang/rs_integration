package com.huanghuang.rsintegration.feature.pattern.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import javax.annotation.Nullable;
import java.util.Objects;

/** 原生样板精确物品身份；不能用会合并空标签与无标签的库存键代替。 */
public final class PatternTarget {
    private final Item item;
    @Nullable private final CompoundTag tag;
    private final int hash;

    private PatternTarget(Item item, @Nullable CompoundTag tag) {
        this.item = Objects.requireNonNull(item, "item");
        this.tag = tag == null ? null : tag.copy();
        this.hash = 31 * item.hashCode() + Objects.hashCode(this.tag);
    }

    /** 只用于原始栈或已经证明保留原始标签的栈，不用于从普通库存键还原的栈。 */
    @Nullable
    public static PatternTarget of(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : fromKnownTag(stack.getItem(), stack.getTag());
    }

    /** 调用方必须已知原始标签；null 表示确实无标签，而不是标签信息已丢失。 */
    @Nullable
    public static PatternTarget fromKnownTag(Item item, @Nullable CompoundTag tag) {
        return item == null || item == Items.AIR ? null : new PatternTarget(item, tag);
    }

    public Item item() { return item; }

    /** 独立、单件的精确查询栈。特殊物品若改写标签，返回空栈，不猜测原生身份。 */
    public ItemStack toStack() {
        try {
            ItemStack stack = new ItemStack(item);
            stack.setTag(tag == null ? null : tag.copy());
            return Objects.equals(tag, stack.getTag()) ? stack : ItemStack.EMPTY;
        } catch (RuntimeException | LinkageError unsupported) {
            return ItemStack.EMPTY;
        }
    }

    @Override
    public boolean equals(Object other) {
        return this == other || other instanceof PatternTarget key
                && item == key.item && Objects.equals(tag, key.tag);
    }

    @Override
    public int hashCode() { return hash; }
}