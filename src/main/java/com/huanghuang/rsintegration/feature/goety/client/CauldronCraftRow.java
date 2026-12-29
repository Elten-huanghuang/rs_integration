package com.huanghuang.rsintegration.feature.goety.client;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

/** 客户端只使用服务端同步的配方目录，不推测材料或产量。 */
record CauldronCraftRow(ResourceLocation id, ItemStack output, int souls, int portions,
                        List<Component> tooltip, BrewSearchIndex search) {
    static CauldronCraftRow read(CompoundTag tag) {
        var id = ResourceLocation.parse(tag.getString("id"));
        var output = ItemStack.of(tag.getCompound("output"));
        int souls = tag.getInt("souls"), portions = tag.getInt("portions");
        var tips = new ArrayList<Component>();
        var labels = new ArrayList<String>();
        labels.add(id.toString());
        labels.add(String.valueOf(ForgeRegistries.ITEMS.getKey(output.getItem())));
        labels.add(output.getHoverName().getString());
        tips.add(output.getHoverName());
        tips.add(Component.translatable("gui.rs_integration.craft_yield", output.getCount(), portions, souls));
        var stacks = new ArrayList<ItemStack>();
        for (var input : tag.getList("inputs", Tag.TAG_COMPOUND)) {
            var item = ItemStack.of((CompoundTag) input);
            var same = stacks.stream().filter(s -> ItemStack.isSameItemSameTags(s, item)).findFirst();
            if (same.isPresent()) same.get().grow(1);
            else stacks.add(item.copyWithCount(1));
        }
        for (var stack : stacks) {
            labels.add(stack.getHoverName().getString());
            tips.add(Component.literal("  " + stack.getCount() + " × ").append(stack.getHoverName()));
        }
        if (tag.contains("take")) tips.add(Component.translatable("gui.rs_integration.craft_take_with",
                ItemStack.of(tag.getCompound("take")).getHoverName()));
        tips.add(Component.literal(id.toString()));
        return new CauldronCraftRow(id, output, souls, portions, tips, new BrewSearchIndex(labels));
    }
}
