package com.huanghuang.rsintegration.crafting.model;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.Objects;

/**
 * 计划协议和配方树共用的物品身份。按物品实例和规范化 NBT 比较，不计数量，
 * 以便在刷新计划后仍能识别同一材料和折叠节点。
 */
public final class IngredientKey {
    private final Item item;
    @Nullable
    private final CompoundTag tag;
    private final int hash;

    private IngredientKey(Item item, @Nullable CompoundTag tag) {
        this.item = item;
        this.tag = tag == null || tag.isEmpty() ? null : CanonicalNbt.canonicalCopy(tag);
        this.hash = Objects.hash(item, this.tag);
    }

    public static IngredientKey of(ItemStack stack) {
        return new IngredientKey(stack.getItem(), stack.getTag());
    }

    public Item item() { return item; }

    public void write(FriendlyByteBuf buf) { buf.writeItem(stack(1)); }

    public static IngredientKey read(FriendlyByteBuf buf) { return of(buf.readItem()); }

    public ItemStack stack(int count) {
        ItemStack stack = new ItemStack(item, count);
        if (tag != null) {
            stack.setTag(tag.copy());
        }
        return stack;
    }

    public boolean matches(ItemStack stack) {
        return stack.is(item) && Objects.equals(tag, stack.getTag());
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof IngredientKey other)) return false;
        return item == other.item && Objects.equals(tag, other.tag);
    }

    @Override
    public int hashCode() {
        return hash;
    }
}
