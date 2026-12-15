package com.huanghuang.rsintegration.mods.biomancy;

import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.minecraftforge.fml.ModList;

import javax.annotation.Nullable;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** 将 Biomancy 食物消化展示 ID 解析为可执行的静态消化配方。 */
public final class BiomancyDigestingRecipeResolver {
    private static final String DISPLAY_MARKER = "_jei_";
    private static final String RECIPE_PACKAGE = "com.github.elenterius.biomancy.crafting.recipe.";

    private static volatile Bridge cachedBridge;

    private BiomancyDigestingRecipeResolver() {}

    @Nullable
    public static Recipe<?> resolve(Level level, ResourceLocation id) {
        return resolve(level.getRecipeManager(), level.registryAccess(), id);
    }

    @Nullable
    static Recipe<?> resolve(RecipeManager manager, RegistryAccess access, ResourceLocation id) {
        Recipe<?> direct = manager.byKey(id).orElse(null);
        if (direct != null) return direct;
        ResourceLocation sourceId = sourceId(id);
        if (sourceId == null) return null;
        Recipe<?> source = manager.byKey(sourceId).orElse(null);
        if (source == null) return null;
        Bridge bridge = bridge();
        if (bridge == null || !bridge.foodRecipeClass().isInstance(source)) return null;
        try {
            Object ingredient = bridge.getIngredient().invoke(source);
            if (!(ingredient instanceof Ingredient foods)) return null;
            ItemStack food = findFood(foods, sourceId, id);
            if (food.isEmpty()) return null;
            SimpleContainer input = new SimpleContainer(food.copyWithCount(1));
            ItemStack output = assemble(source, input, access);
            if (output.isEmpty()) return null;
            int duration = ((Number) bridge.getCraftingTimeTicks().invoke(source, input)).intValue();
            int cost = ((Number) bridge.getCraftingCostNutrients().invoke(source, input)).intValue();
            Object result = bridge.staticDigestingCtor().newInstance(
                    id, output.copy(), duration, cost, Ingredient.of(food));
            return result instanceof Recipe<?> recipe ? recipe : null;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static Bridge bridge() {
        Bridge ready = cachedBridge;
        if (ready != null) return ready;
        ModList modList = ModList.get();
        if (modList != null && !modList.isLoaded(ModIds.BIOMANCY)) return null;
        synchronized (BiomancyDigestingRecipeResolver.class) {
            ready = cachedBridge;
            if (ready != null) return ready;
            try {
                Class<?> foodRecipe = Class.forName(RECIPE_PACKAGE + "FoodDigestingRecipe");
                Method getIngredient = foodRecipe.getMethod("getIngredient");
                Method getTime = foodRecipe.getMethod("getCraftingTimeTicks", Container.class);
                Method getCost = foodRecipe.getMethod("getCraftingCostNutrients", Container.class);
                Constructor<?> ctor = Class.forName(RECIPE_PACKAGE + "StaticDigestingRecipe")
                        .getConstructor(ResourceLocation.class, ItemStack.class, int.class, int.class, Ingredient.class);
                ready = new Bridge(foodRecipe, getIngredient, getTime, getCost, ctor);
                cachedBridge = ready;
                return ready;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                return null;
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static ItemStack assemble(Recipe<?> source, Container input, RegistryAccess access) {
        return ((Recipe<Container>) source).assemble(input, access);
    }

    @Nullable
    static ResourceLocation sourceId(ResourceLocation id) {
        String path = id.getPath();
        int marker = path.lastIndexOf(DISPLAY_MARKER);
        if (marker <= 0 || marker + DISPLAY_MARKER.length() >= path.length()) return null;
        return ResourceLocation.tryParse(id.getNamespace() + ":" + path.substring(0, marker));
    }

    static ItemStack findFood(Ingredient foods, ResourceLocation sourceId, ResourceLocation displayId) {
        for (ItemStack food : foods.getItems()) {
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(food.getItem());
            String suffix = itemId.getNamespace() + "." + itemId.getPath();
            if (displayId.getNamespace().equals(sourceId.getNamespace())
                    && displayId.getPath().equals(sourceId.getPath() + DISPLAY_MARKER + suffix)) {
                return food.copyWithCount(1);
            }
        }
        return ItemStack.EMPTY;
    }

    private record Bridge(
            Class<?> foodRecipeClass,
            Method getIngredient,
            Method getCraftingTimeTicks,
            Method getCraftingCostNutrients,
            Constructor<?> staticDigestingCtor) {}
}
