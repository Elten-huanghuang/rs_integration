package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** 带输出约束特化配方（如拔刀剑）的执行与预览收窄扩展点。 */
public final class OutputRequirementHooks {
    public interface Hook {
        boolean matchesRecipe(Recipe<?> recipe);
        ItemStack planningOutput(Recipe<?> recipe, ItemStack declared);
        List<IngredientSpec> requireOutput(Recipe<?> recipe, List<IngredientSpec> specs,
                                           RegistryAccess access, @Nullable ItemStack targetOutput);
        List<Ingredient> requireOutputIngredients(List<Ingredient> ingredients,
                                                  ItemStack declaredOutput, ItemStack requestedOutput);
        @Nullable CompoundTag extractRequirement(Ingredient ingredient);
        boolean matchesRequirement(CompoundTag requirement, @Nullable CompoundTag actualTag);
    }

    private static final List<Hook> HOOKS = new CopyOnWriteArrayList<>();

    private OutputRequirementHooks() {}

    public static void register(Hook hook) {
        Objects.requireNonNull(hook, "hook");
        if (!HOOKS.contains(hook)) HOOKS.add(hook);
    }

    public static boolean matchesRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            if (HOOKS.get(i).matchesRecipe(recipe)) return true;
        }
        return false;
    }

    public static ItemStack planningOutput(Recipe<?> recipe, ItemStack declared) {
        ItemStack current = declared;
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            Hook hook = HOOKS.get(i);
            if (hook.matchesRecipe(recipe)) {
                current = hook.planningOutput(recipe, current);
            }
        }
        return current;
    }

    public static List<IngredientSpec> requireOutput(Recipe<?> recipe, List<IngredientSpec> specs,
                                                     RegistryAccess access, @Nullable ItemStack targetOutput) {
        List<IngredientSpec> current = specs;
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            Hook hook = HOOKS.get(i);
            if (hook.matchesRecipe(recipe)) {
                current = hook.requireOutput(recipe, current, access, targetOutput);
            }
        }
        return current;
    }

    public static List<Ingredient> requireOutputIngredients(List<Ingredient> ingredients,
                                                            ItemStack declaredOutput, ItemStack requestedOutput) {
        List<Ingredient> current = ingredients;
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            current = HOOKS.get(i).requireOutputIngredients(current, declaredOutput, requestedOutput);
        }
        return current;
    }

    @Nullable
    public static CompoundTag extractRequirement(Ingredient ingredient) {
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            CompoundTag req = HOOKS.get(i).extractRequirement(ingredient);
            if (req != null) return req;
        }
        return null;
    }

    public static boolean matchesRequirement(CompoundTag requirement, @Nullable CompoundTag actualTag) {
        for (int i = 0, n = HOOKS.size(); i < n; i++) {
            if (HOOKS.get(i).matchesRequirement(requirement, actualTag)) return true;
        }
        return false;
    }
}
