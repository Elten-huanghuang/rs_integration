package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** 可充能/可耗尽特殊工具材料（如灵魂图腾）的通用扩展点。 */
public final class CustomToolIngredientHooks {
    public interface Hook {
        boolean isSpecialTool(@Nullable ItemStack stack);
        boolean isSpecialToolIngredient(@Nullable Ingredient ingredient);
        int priorityScore(@Nullable ItemStack stack);
        List<IngredientSpec> requireBatchCharge(List<IngredientSpec> specs, int executions);
    }

    private static final List<Hook> HOOKS = new CopyOnWriteArrayList<>();

    private CustomToolIngredientHooks() {}

    public static void register(Hook hook) {
        Objects.requireNonNull(hook, "hook");
        if (!HOOKS.contains(hook)) {
            HOOKS.add(hook);
        }
    }

    public static boolean isSpecialTool(@Nullable ItemStack stack) {
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            if (HOOKS.get(i).isSpecialTool(stack)) return true;
        }
        return false;
    }

    public static boolean isSpecialToolIngredient(@Nullable Ingredient ingredient) {
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            if (HOOKS.get(i).isSpecialToolIngredient(ingredient)) return true;
        }
        return false;
    }

    public static int priorityScore(@Nullable ItemStack stack) {
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            Hook hook = HOOKS.get(i);
            if (hook.isSpecialTool(stack)) return hook.priorityScore(stack);
        }
        return 0;
    }

    public static List<IngredientSpec> requireBatchCharge(List<IngredientSpec> specs, int executions) {
        List<IngredientSpec> current = specs;
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            current = HOOKS.get(i).requireBatchCharge(current, executions);
        }
        return current;
    }
}
