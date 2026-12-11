package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.NonNullList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.ShapedRecipe;

import java.util.ArrayList;
import java.util.List;

/** 将配方材料下标映射到三列工作台的槽位，并提供无上下文的余物计算原语。 */
public final class CraftingGridLayout {
    private CraftingGridLayout() {}

    public static int craftingGridSlot(CraftingRecipe recipe, int ingredientIndex) {        if (recipe instanceof ShapedRecipe shaped) {
            int width = shaped.getWidth();
            if (width > 0 && width <= 3) {
                return (ingredientIndex / width) * 3 + ingredientIndex % width;
            }
        }
        return ingredientIndex;
    }

    public static AbstractContainerMenu dummyMenu() {        return new AbstractContainerMenu(null, -1) {
            @Override
            public ItemStack quickMoveStack(Player player, int index) {
                return ItemStack.EMPTY;
            }

            @Override
            public boolean stillValid(Player player) {
                return false;
            }
        };
    }

    public static List<ItemStack> computeRemaindersBySpec(            CraftingRecipe recipe, ItemStack[] consumed, List<IngredientSpec> specs) {
        var container = new TransientCraftingContainer(dummyMenu(), 3, 3);
        int slots = Math.min(specs.size(), 9);
        for (int i = 0; i < slots; i++) {
            if (i < consumed.length && consumed[i] != null && !consumed[i].isEmpty()) {
                container.setItem(craftingGridSlot(recipe, i), consumed[i].copy());
            } else if (!specs.get(i).isEmpty()) {
                ItemStack[] items = specs.get(i).ingredient().getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    container.setItem(craftingGridSlot(recipe, i), items[0].copy());
                }
            }
        }
        NonNullList<ItemStack> allRemainders = recipe.getRemainingItems(container);
        List<ItemStack> result = new ArrayList<>(specs.size());
        for (int i = 0; i < specs.size(); i++) {
            int slot = craftingGridSlot(recipe, i);
            ItemStack remainder = slot >= 0 && slot < allRemainders.size()
                    ? allRemainders.get(slot) : ItemStack.EMPTY;
            result.add(remainder == null ? ItemStack.EMPTY : remainder.copy());
        }
        return List.copyOf(result);
    }
}
