package com.huanghuang.rsintegration.mods.youkaishomecoming.cuisine;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 统一规划和执行使用的料理材料，包含基础模型或作为基底的成品食物。 */
public final class CuisineRecipeMaterials {
    private static final String MODEL_PACKAGE =
            "dev.xkmc.youkaishomecoming.content.pot.table.item.";

    private static final ClassValue<RecipeAccessor> RECIPE_ACCESSORS = new ClassValue<>() {
        @Override
        protected RecipeAccessor computeValue(Class<?> type) {
            Method baseMethod = findPublicMethod(type, "base");
            Method customMethod = findPublicMethod(type, "getCustomIngredients");
            Field variantMapField = findStaticField(type.getClassLoader(), MODEL_PACKAGE + "VariantTableItemBase", "MAP");
            Field fixedMapField = findStaticField(type.getClassLoader(), MODEL_PACKAGE + "IngredientTableItem", "FIXED");
            return new RecipeAccessor(baseMethod, customMethod, variantMapField, fixedMapField);
        }
    };

    private static final ClassValue<Method> VARIANT_COLLECT_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            return findPublicMethod(type, "collectIngredients", List.class, List.class);
        }
    };

    private static final ClassValue<Method> FIXED_COLLECT_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            return findPublicMethod(type, "collectIngredients", List.class);
        }
    };

    private CuisineRecipeMaterials() {}

    @SuppressWarnings("unchecked")
    public static List<Ingredient> collect(Recipe<?> recipe) {
        try {
            RecipeAccessor accessor = RECIPE_ACCESSORS.get(recipe.getClass());
            if (accessor.base() == null || accessor.customIngredients() == null
                    || accessor.variantMapField() == null || accessor.fixedMapField() == null) {
                throw new NoSuchMethodException("Cuisine recipe reflection handles unavailable for "
                        + recipe.getClass().getName());
            }
            ResourceLocation base = (ResourceLocation) accessor.base().invoke(recipe);
            List<Ingredient> custom = (List<Ingredient>) accessor.customIngredients().invoke(recipe);
            Map<?, ?> variants = (Map<?, ?>) accessor.variantMapField().get(null);
            Map<?, ?> fixed = (Map<?, ?>) accessor.fixedMapField().get(null);
            return collect(base, custom, variants, fixed);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            RsiCore.LOGGER.warn("[RSI-Cuisine] 无法读取完整料理材料：recipe={}",
                    recipe.getId(), failure);
            return List.of();
        }
    }

    static List<Ingredient> collect(ResourceLocation base, List<Ingredient> custom,
                                    Map<?, ?> variants, Map<?, ?> fixed)
            throws ReflectiveOperationException {
        List<Ingredient> all = new ArrayList<>();
        Object variant = variants.get(base);
        Object fixedModel = fixed.get(base);
        if (variant != null) {
            Method collectMethod = VARIANT_COLLECT_METHOD.get(variant.getClass());
            if (collectMethod == null) {
                throw new NoSuchMethodException(variant.getClass().getName() + ".collectIngredients(List, List)");
            }
            collectMethod.invoke(variant, all, new ArrayList<Ingredient>());
        } else if (fixedModel != null) {
            Method collectMethod = FIXED_COLLECT_METHOD.get(fixedModel.getClass());
            if (collectMethod == null) {
                throw new NoSuchMethodException(fixedModel.getClass().getName() + ".collectIngredients(List)");
            }
            collectMethod.invoke(fixedModel, all);
        } else {
            // 与原生 CuisineRecipe.recreate() 一致：非模型基底按成品物品投入，
            // 例如蟹籽加州卷必须先放入一个加州卷，不能只投入蟹籽。
            Item item = BuiltInRegistries.ITEM.getOptional(base).orElse(Items.AIR);
            if (item == Items.AIR) return List.of();
            all.add(Ingredient.of(item));
        }
        if (custom != null) all.addAll(custom);
        all.removeIf(Ingredient::isEmpty);
        return List.copyOf(all);
    }

    @Nullable
    private static Method findPublicMethod(Class<?> type, String name, Class<?>... params) {
        try {
            return type.getMethod(name, params);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    @Nullable
    private static Field findStaticField(ClassLoader loader, String className, String fieldName) {
        try {
            return Class.forName(className, true, loader).getField(fieldName);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    private record RecipeAccessor(
            @Nullable Method base,
            @Nullable Method customIngredients,
            @Nullable Field variantMapField,
            @Nullable Field fixedMapField) {}
}
