package com.huanghuang.rsintegration.feature.goety.brewing;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 仅保存服务端配方的展示信息，执行前仍须重新按 ID 查找和验证原生配方。 */
public record CauldronCraft(ResourceLocation id, ItemStack output, List<Ingredient> ingredients,
                            Ingredient takeWith, int souls, int portions) {
    private static final ResourceLocation STARTER = ResourceLocation.parse("goety:nightshade_blossom");

    public List<Ingredient> inputs() {
        var result = new ArrayList<Ingredient>();
        var starter = ForgeRegistries.ITEMS.getValue(STARTER);
        if (starter == null) return List.of();
        result.add(Ingredient.of(starter));
        result.addAll(ingredients);
        return result;
    }

    public CompoundTag display() {
        var tag = new CompoundTag();
        tag.putString("id", id.toString());
        tag.put("output", output.save(new CompoundTag()));
        tag.putInt("souls", souls);
        tag.putInt("portions", portions);
        var materials = new ListTag();
        for (var ingredient : inputs()) materials.add(example(ingredient));
        tag.put("inputs", materials);
        if (!takeWith.isEmpty()) tag.put("take", example(takeWith));
        return tag;
    }

    private static CompoundTag example(Ingredient ingredient) {
        var options = ingredient.getItems();
        return options.length == 0 ? new CompoundTag() : options[0].save(new CompoundTag());
    }

    /** 每个原生槽位消耗一个。遇到标签与指定物品重叠时，允许重新分配先前的槽位。 */
    public static List<ItemStack> allocate(List<Ingredient> inputs, Map<StackKey, Long> stock) {
        Map<StackKey, List<Integer>> assigned = new LinkedHashMap<>();
        stock.forEach((key, count) -> {
            if (count > 0) assigned.put(key, new ArrayList<>());
        });
        for (int slot = 0; slot < inputs.size(); slot++) {
            if (!assign(slot, inputs, stock, assigned, new HashSet<>())) return List.of();
        }
        var result = new ItemStack[inputs.size()];
        assigned.forEach((key, slots) -> slots.forEach(slot -> result[slot] = key.toStack()));
        return List.of(result);
    }

    private static boolean assign(int slot, List<Ingredient> inputs, Map<StackKey, Long> stock,
                                  Map<StackKey, List<Integer>> assigned, Set<StackKey> seen) {
        for (var entry : assigned.entrySet()) {
            var key = entry.getKey();
            if (seen.contains(key) || !inputs.get(slot).test(key.toStack())) continue;
            seen.add(key);
            var slots = entry.getValue();
            if (slots.size() < stock.get(key)) return slots.add(slot);
            for (int i = 0; i < slots.size(); i++) {
                if (assign(slots.get(i), inputs, stock, assigned, seen)) {
                    slots.set(i, slot);
                    return true;
                }
            }
        }
        return false;
    }
}
