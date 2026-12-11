package com.huanghuang.rsintegration.crafting.tree;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/** 客户端配方树预览与 JEI 运行时扩展点，消除 tree 层对具体模组的直接依赖。 */
public final class RecipePreviewHooks {
    public interface Provider {
        default boolean handles(ResourceLocation recipeId) { return false; }
        default ItemStack workstationStack(ResourceLocation recipeId) { return ItemStack.EMPTY; }
        @Nullable default Component categoryTitle(ResourceLocation recipeId) { return null; }
        @Nullable default Recipe<?> resolveRecipe(Level level, ResourceLocation recipeId) { return null; }
        @Nullable default String customCandidateName(ResourceLocation id, Recipe<?> recipe) { return null; }
        @Nullable default List<ItemStack> customPreviewInputs(Recipe<?> recipe) { return null; }
    }

    private static volatile Supplier<Object> jeiRuntimeSupplier = () -> null;
    private static final List<Provider> PROVIDERS = new CopyOnWriteArrayList<>();

    private RecipePreviewHooks() {}

    public static void setJeiRuntimeSupplier(Supplier<Object> supplier) {
        jeiRuntimeSupplier = supplier == null ? () -> null : supplier;
    }

    @Nullable
    public static Object getJeiRuntime() {
        return jeiRuntimeSupplier.get();
    }

    public static void registerProvider(Provider provider) {
        Objects.requireNonNull(provider, "provider");
        if (!PROVIDERS.contains(provider)) PROVIDERS.add(provider);
    }

    public static ItemStack workstationStack(ResourceLocation recipeId) {
        if (recipeId == null) return ItemStack.EMPTY;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            Provider provider = PROVIDERS.get(i);
            if (!provider.handles(recipeId)) continue;
            ItemStack stack = provider.workstationStack(recipeId);
            if (stack != null && !stack.isEmpty()) return stack;
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    public static Component categoryTitle(ResourceLocation recipeId) {
        if (recipeId == null) return null;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            Provider provider = PROVIDERS.get(i);
            if (!provider.handles(recipeId)) continue;
            Component title = provider.categoryTitle(recipeId);
            if (title != null) return title;
        }
        return null;
    }

    @Nullable
    public static Recipe<?> resolveRecipe(Level level, ResourceLocation recipeId) {
        if (level == null || recipeId == null) return null;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            Provider provider = PROVIDERS.get(i);
            if (!provider.handles(recipeId)) continue;
            Recipe<?> recipe = provider.resolveRecipe(level, recipeId);
            if (recipe != null) return recipe;
        }
        return null;
    }

    @Nullable
    public static String customCandidateName(ResourceLocation id, Recipe<?> recipe) {
        if (id == null || recipe == null) return null;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            String name = PROVIDERS.get(i).customCandidateName(id, recipe);
            if (name != null) return name;
        }
        return null;
    }

    @Nullable
    public static List<ItemStack> customPreviewInputs(Recipe<?> recipe) {
        if (recipe == null) return null;
        for (int i = 0, n = PROVIDERS.size(); i < n; i++) {
            List<ItemStack> inputs = PROVIDERS.get(i).customPreviewInputs(recipe);
            if (inputs != null) return inputs;
        }
        return null;
    }
}
