package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** 从 CraftTweaker 适配层读取带消耗行为的材料。 */
public final class CraftTweakerRecipeInputs {
    private CraftTweakerRecipeInputs() {}

    @Nullable
    static List<IngredientSpec> tryExtractCraftTweakerSpecs(Object recipe) {
        if (recipe == null || !recipe.getClass().getName()
                .startsWith("com.blamejared.crafttweaker.api.recipe.type.CT")) {
            return null;
        }
        try {
            Object ingredients = recipe.getClass().getMethod("getCtIngredients").invoke(recipe);
            List<IngredientSpec> result = new ArrayList<>();
            collectCraftTweakerSpecs(ingredients, result);
            return result.stream().anyMatch(spec -> !spec.isEmpty()) ? result : null;
        } catch (ReflectiveOperationException e) {
            RSIntegrationMod.LOGGER.debug("[RSI] CraftTweaker ingredient metadata unavailable for {}",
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

        Object vanilla = type.getMethod("asVanillaIngredient").invoke(value);
        if (!(vanilla instanceof Ingredient ingredient) || ingredient.isEmpty()) {
            result.add(IngredientSpec.EMPTY);
            return;
        }

        InputConsumption consumption = InputConsumption.consumed();
        try {
            Object transformer = type.getMethod("getTransformer").invoke(value);
            if (transformer != null) {
                consumption = craftTweakerTransformerConsumption(transformer);
            }
        } catch (NoSuchMethodException ignored) {
            // Plain CraftTweaker ingredients are consumed normally.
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

    private static int transformerDamageAmount(Object transformer) {
        for (String name : new String[]{"getAmount", "getDamage"}) {
            try {
                Object value = transformer.getClass().getMethod(name).invoke(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
                // 尝试兼容字段。
            }
        }
        for (String name : new String[]{"amount", "damage"}) {
            try {
                Field field = transformer.getClass().getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(transformer);
                if (value instanceof Number number && number.intValue() > 0) {
                    return number.intValue();
                }
            } catch (ReflectiveOperationException ignored) {
                // 使用安全的最小伤害值。
            }
        }
        return 1;
    }
}
