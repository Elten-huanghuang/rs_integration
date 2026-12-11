package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredientHooks;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/** 读取 Lodestone 计数材料和 Malum 额外消耗，缓存可选依赖探测结果。 */
public final class LodestoneRecipeInputs {
    static {
        register();
    }

    public static void register() {
        RecipeIngredientHooks.registerCountedExtractor(LodestoneRecipeInputs::tryExtractIngredientSpecsWithCount);
        RecipeIngredientHooks.registerFallbackExtractor(LodestoneRecipeInputs::extractLodestoneIngredients);
    }

    private LodestoneRecipeInputs() {}

    private static final String INGREDIENT_WITH_COUNT_CLASS =
            "team.lodestar.lodestone.systems.recipe.IngredientWithCount";
    private static final IngredientWithCountProbe UNAVAILABLE_INGREDIENT_WITH_COUNT =
            new IngredientWithCountProbe(null, null, null);
    /** 可选 Lodestone API 探针，同时缓存成功和缺失结果。 */
    private static volatile IngredientWithCountProbe ingredientWithCountProbe;

    private record IngredientWithCountProbe(Class<?> type, Field ingredientField, Field countField) {}

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<Ingredient> extractLodestoneIngredients(Object recipe) {
        List<IngredientSpec> specs = tryExtractIngredientSpecsWithCount(recipe);
        if (specs == null) return null;
        return specs.stream().map(IngredientSpec::ingredient).collect(Collectors.toList());
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<IngredientSpec> tryExtractIngredientSpecsWithCount(Object recipe) {
        IngredientWithCountProbe probe = resolveIngredientWithCountProbe();
        if (probe == null) return null;

        try {
            Class<?> iwcClass = probe.type();
            Field ingField = probe.ingredientField();
            Field countField = probe.countField();
            List<IngredientSpec> result = new ArrayList<>();

            Field inputField = Reflect.findField(recipe.getClass(), "input").orElse(null);
            if (inputField != null && iwcClass.isAssignableFrom(inputField.getType())) {
                inputField.setAccessible(true);
                Object iwc = inputField.get(recipe);
                if (iwc != null) {
                    Ingredient ing = (Ingredient) ingField.get(iwc);
                    int count = countField.getInt(iwc);
                    if (ing != null && count > 0) result.add(new IngredientSpec(ing, count));
                }
            }

            Field extraField = Reflect.findField(recipe.getClass(), "extraItems").orElse(null);
            if (extraField != null && List.class.isAssignableFrom(extraField.getType())) {
                extraField.setAccessible(true);
                List<?> list = (List<?>) extraField.get(recipe);
                if (list != null) {
                    for (Object iwc : list) {
                        if (iwcClass.isInstance(iwc)) {
                            Ingredient ing = (Ingredient) ingField.get(iwc);
                            int count = countField.getInt(iwc);
                            if (ing != null && count > 0) result.add(new IngredientSpec(ing, count));
                        }
                    }
                }
            }

            Field spiritsField = Reflect.findField(recipe.getClass(), "spirits").orElse(null);
            if (spiritsField != null && List.class.isAssignableFrom(spiritsField.getType())) {
                spiritsField.setAccessible(true);
                List<?> spiritList = (List<?>) spiritsField.get(recipe);
                if (spiritList != null) {
                    for (Object swc : spiritList) {
                        try {
                            Optional<Object> itemOpt = Reflect.invoke(swc, "getItem");
                            if (itemOpt.isPresent() && itemOpt.get() instanceof Item it) {
                                int count = Reflect.getIntField(swc, "count").orElse(1);
                                result.add(new IngredientSpec(Ingredient.of(it), count));
                            }
                        } catch (Exception e) { RsiCore.LOGGER.debug("[RSI] Reflection probe failed", e); }
                    }
                }
            }

            return result.isEmpty() ? null : result;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            RsiCore.LOGGER.debug("[RSI] Lodestone IngredientWithCount parse failed for {}: {}",
                    recipe.getClass().getName(), e.toString());
            return null;
        }
    }

    /**
     * 只解析一次可选的 Lodestone 类型。没有安装 Lodestone/Malum 时类缺失是正常情况，
     * 不应为每个配方重复探测或打印堆栈。
     */
    @Nullable
    private static IngredientWithCountProbe resolveIngredientWithCountProbe() {
        IngredientWithCountProbe cached = ingredientWithCountProbe;
        if (cached == UNAVAILABLE_INGREDIENT_WITH_COUNT) return null;
        if (cached != null) return cached;

        synchronized (LodestoneRecipeInputs.class) {
            cached = ingredientWithCountProbe;
            if (cached != null) {
                return cached == UNAVAILABLE_INGREDIENT_WITH_COUNT ? null : cached;
            }
            try {
                Class<?> type = Class.forName(INGREDIENT_WITH_COUNT_CLASS, false,
                        LodestoneRecipeInputs.class.getClassLoader());
                Field ingredientField = type.getField("ingredient");
                Field countField = type.getField("count");
                ingredientField.setAccessible(true);
                countField.setAccessible(true);
                cached = new IngredientWithCountProbe(type, ingredientField, countField);
            } catch (ClassNotFoundException | LinkageError e) {
                // 这是未安装相关可选依赖时的正常情况，不记录逐配方告警。
                cached = UNAVAILABLE_INGREDIENT_WITH_COUNT;
            } catch (ReflectiveOperationException | RuntimeException e) {
                RsiCore.LOGGER.warn("[RSI] Lodestone IngredientWithCount API unavailable: {}",
                        e.toString());
                cached = UNAVAILABLE_INGREDIENT_WITH_COUNT;
            }
            ingredientWithCountProbe = cached;
            return cached == UNAVAILABLE_INGREDIENT_WITH_COUNT ? null : cached;
        }
    }

    static int readIngredientCount(@Nullable Object iwcObj, int fallback) {
        if (iwcObj == null) return fallback;
        return Reflect.getIntField(iwcObj, "count").orElse(fallback);
    }
}
