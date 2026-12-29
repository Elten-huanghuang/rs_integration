package com.huanghuang.rsintegration.feature.goety.brewing;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 仅保存服务端配方的展示信息，执行前仍须重新按 ID 查找和验证原生配方。 */
public record CauldronCraft(ResourceLocation id, ItemStack output, List<Ingredient> ingredients,
                            Ingredient takeWith, int souls, int portions) {
    private static final ResourceLocation STARTER = ResourceLocation.parse("goety:nightshade_blossom");

    public boolean acceptsContainer(ItemStack stack) {
        return takeWith.isEmpty() ? stack.isEmpty() : takeWith.test(stack);
    }

    /** 旧批次合同、当前匹配配方、原生实际产物必须是相同输出；容器/魂费仍按已完成批次结算。 */
    public boolean matchesClaimOutput(CauldronCraft current, ItemStack actual) {
        return current != null && id.equals(current.id()) && !output.isEmpty() && !actual.isEmpty()
                && ItemStack.matches(output, current.output()) && ItemStack.matches(output, actual);
    }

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

    /** 请求内独占的一份实际物品及可用数量；不经会合并空标签的规划 StackKey 重建。 */
    public record Stock(ItemStack stack, long amount) {}

    /** 每个原生槽位消耗一个。遇到重叠条件时，重新分配先前的槽位。 */
    public static List<ItemStack> allocate(List<Ingredient> inputs, List<Stock> stock) {
        int[] assigned = new int[inputs.size()];
        Arrays.fill(assigned, -1);
        int[] used = new int[stock.size()];
        boolean[] seen = new boolean[stock.size()];
        for (int slot = 0; slot < inputs.size(); slot++) {
            Arrays.fill(seen, false);
            if (!assign(slot, inputs, stock, assigned, used, seen)) return List.of();
        }
        var result = new ItemStack[inputs.size()];
        for (int slot = 0; slot < result.length; slot++) {
            result[slot] = stock.get(assigned[slot]).stack().copy();
        }
        return List.of(result);
    }

    private static boolean assign(int slot, List<Ingredient> inputs, List<Stock> stock,
                                  int[] assigned, int[] used, boolean[] seen) {
        for (int i = 0; i < stock.size(); i++) {
            var candidate = stock.get(i);
            if (seen[i] || candidate.amount() <= 0 || candidate.stack().isEmpty()
                    || !inputs.get(slot).test(candidate.stack())) continue;
            seen[i] = true;
            if (used[i] < candidate.amount()) {
                used[i]++;
                assigned[slot] = i;
                return true;
            }
            for (int previous = 0; previous < assigned.length; previous++) {
                if (assigned[previous] == i && assign(previous, inputs, stock, assigned, used, seen)) {
                    // 旧槽位已移到其它身份，新槽位接替它，不改变当前身份占用数。
                    assigned[slot] = i;
                    return true;
                }
            }
        }
        return false;
    }
}
