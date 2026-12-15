package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** 从 CraftTweaker 适配层读取带消耗行为的材料。 */
public final class CraftTweakerRecipeInputs {
    private static final String[] DAMAGE_METHOD_NAMES = {"getAmount", "getDamage"};
    private static final String[] DAMAGE_FIELD_NAMES = {"amount", "damage"};

    private static final ClassValue<Method> RECIPE_INGREDIENTS_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            return findPublicMethod(type, "getCtIngredients");
        }
    };

    private static final ClassValue<IngredientAccessor> INGREDIENT_ACCESSORS = new ClassValue<>() {
        @Override
        protected IngredientAccessor computeValue(Class<?> type) {
            return new IngredientAccessor(
                    findPublicMethod(type, "asVanillaIngredient"),
                    findPublicMethod(type, "getTransformer"));
        }
    };

    private static final ClassValue<TransformerAccessor> TRANSFORMER_ACCESSORS = new ClassValue<>() {
        @Override
        protected TransformerAccessor computeValue(Class<?> type) {
            Method replaceWith = findPublicMethod(type, "getReplaceWith");
            List<Method> damageMethods = new ArrayList<>(DAMAGE_METHOD_NAMES.length);
            for (String name : DAMAGE_METHOD_NAMES) {
                Method m = findPublicMethod(type, name);
                if (m != null) damageMethods.add(m);
            }
            List<Field> damageFields = new ArrayList<>(DAMAGE_FIELD_NAMES.length);
            for (String name : DAMAGE_FIELD_NAMES) {
                Field f = findDeclaredField(type, name);
                if (f != null) damageFields.add(f);
            }
            return new TransformerAccessor(
                    replaceWith, List.copyOf(damageMethods), List.copyOf(damageFields));
        }
    };

    private static final ClassValue<Method> REPLACEMENT_STACK_METHOD = new ClassValue<>() {
        @Override
        protected Method computeValue(Class<?> type) {
            return findPublicMethod(type, "getImmutableInternal");
        }
    };

    private CraftTweakerRecipeInputs() {}

    @Nullable
    public static List<IngredientSpec> tryExtractCraftTweakerSpecs(Object recipe) {
        if (recipe == null || !recipe.getClass().getName()
                .startsWith("com.blamejared.crafttweaker.api.recipe.type.CT")) {
            return null;
        }
        try {
            Method method = RECIPE_INGREDIENTS_METHOD.get(recipe.getClass());
            if (method == null) {
                throw new NoSuchMethodException(recipe.getClass().getName() + ".getCtIngredients");
            }
            Object ingredients = method.invoke(recipe);
            List<IngredientSpec> result = new ArrayList<>();
            collectCraftTweakerSpecs(ingredients, result);
            return result.stream().anyMatch(spec -> !spec.isEmpty()) ? result : null;
        } catch (ReflectiveOperationException e) {
            RsiCore.LOGGER.debug("[RSI] CraftTweaker ingredient metadata unavailable for {}",
                    recipe.getClass().getName(), e);
            return null;
        }
    }

    private static void collectCraftTweakerSpecs(Object value, List<IngredientSpec> result)
            throws ReflectiveOperationException {
        if (value == null) {
            result.add(IngredientSpec.EMPTY);
            return;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            int length = Array.getLength(value);
            for (int i = 0; i < length; i++) {
                collectCraftTweakerSpecs(Array.get(value, i), result);
            }
            return;
        }

        IngredientAccessor accessor = INGREDIENT_ACCESSORS.get(type);
        if (accessor.asVanillaIngredient() == null) {
            throw new NoSuchMethodException(type.getName() + ".asVanillaIngredient");
        }
        Object vanilla = accessor.asVanillaIngredient().invoke(value);
        if (!(vanilla instanceof Ingredient ingredient) || ingredient.isEmpty()) {
            result.add(IngredientSpec.EMPTY);
            return;
        }

        InputConsumption consumption = InputConsumption.consumed();
        if (accessor.getTransformer() != null) {
            Object transformer = accessor.getTransformer().invoke(value);
            if (transformer != null) {
                consumption = craftTweakerTransformerConsumption(transformer);
            }
        }
        result.add(new IngredientSpec(ingredient, 1, consumption));
    }

    public static InputConsumption craftTweakerTransformerConsumption(Object transformer) {
        String transformerName = transformer.getClass().getName();
        if (transformerName.endsWith(".TransformReuse")) {
            return InputConsumption.catalyst();
        }
        if (transformerName.endsWith(".TransformReplace")) {
            return InputConsumption.containerReturned();
        }
        if (transformerName.endsWith(".TransformDamage")) {
            return InputConsumption.durability(transformerDamageAmount(transformer));
        }
        return InputConsumption.transformed();
    }

    @Nullable
    public static ItemStack fixedReplacement(Object recipe, int specIndex) {
        if (recipe == null) return null;
        try {
            Method ingredientsMethod = RECIPE_INGREDIENTS_METHOD.get(recipe.getClass());
            if (ingredientsMethod == null) return null;
            Object raw = ingredientsMethod.invoke(recipe);
            List<Object> ingredients = new ArrayList<>();
            flattenIngredients(raw, ingredients);
            Object ingredient = ingredients.get(specIndex);
            if (ingredient == null) return null;
            Method getTransformer = INGREDIENT_ACCESSORS.get(ingredient.getClass()).getTransformer();
            if (getTransformer == null) return null;
            Object transformer = getTransformer.invoke(ingredient);
            if (transformer == null || !transformer.getClass().getName()
                    .equals("com.blamejared.crafttweaker.api.ingredient.transform.type.TransformReplace")) {
                return null;
            }
            Method getReplaceWith = TRANSFORMER_ACCESSORS.get(transformer.getClass()).getReplaceWith();
            if (getReplaceWith == null) return null;
            Object replacement = getReplaceWith.invoke(transformer);
            if (replacement == null) return null;
            Method getImmutableInternal = REPLACEMENT_STACK_METHOD.get(replacement.getClass());
            if (getImmutableInternal == null) return null;
            Object stack = getImmutableInternal.invoke(replacement);
            return stack instanceof ItemStack item ? item.copy() : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static void flattenIngredients(@Nullable Object value, List<Object> target) {
        if (value != null && value.getClass().isArray()) {
            for (int i = 0; i < Array.getLength(value); i++) flattenIngredients(Array.get(value, i), target);
        } else {
            target.add(value);
        }
    }

    private static int transformerDamageAmount(Object transformer) {
        TransformerAccessor accessor;
        try {
            accessor = TRANSFORMER_ACCESSORS.get(transformer.getClass());
        } catch (RuntimeException ignored) {
            return 1;
        }
        for (Method method : accessor.damageMethods()) {
            try {
                Object value = method.invoke(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 继续尝试下一个候选方法或字段。
            }
        }
        for (Field field : accessor.damageFields()) {
            try {
                field.setAccessible(true);
                Object value = field.get(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // 继续尝试下一个候选字段，全部失败时使用最小安全耐久消耗。
            }
        }
        return 1;
    }

    @Nullable
    private static Method findPublicMethod(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    @Nullable
    private static Field findDeclaredField(Class<?> type, String name) {
        try {
            return type.getDeclaredField(name);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private record IngredientAccessor(@Nullable Method asVanillaIngredient, @Nullable Method getTransformer) {}

    private record TransformerAccessor(@Nullable Method getReplaceWith,
                                       List<Method> damageMethods,
                                       List<Field> damageFields) {}
}
