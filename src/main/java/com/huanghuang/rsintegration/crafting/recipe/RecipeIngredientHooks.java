package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 反射/通用配方原料提取的模组扩展点。 */
public final class RecipeIngredientHooks {
    private static final List<Function<Object, List<IngredientSpec>>> COUNTED_EXTRACTORS = new CopyOnWriteArrayList<>();
    private static final List<Function<Object, List<Ingredient>>> FALLBACK_EXTRACTORS = new CopyOnWriteArrayList<>();
    private static final List<BiFunction<Object, List<Ingredient>, List<Ingredient>>> FILTERS = new CopyOnWriteArrayList<>();

    private RecipeIngredientHooks() {}

    public static void registerCountedExtractor(Function<Object, List<IngredientSpec>> extractor) {
        Objects.requireNonNull(extractor, "extractor");
        if (!COUNTED_EXTRACTORS.contains(extractor)) COUNTED_EXTRACTORS.add(extractor);
    }

    public static void registerFallbackExtractor(Function<Object, List<Ingredient>> extractor) {
        Objects.requireNonNull(extractor, "extractor");
        if (!FALLBACK_EXTRACTORS.contains(extractor)) FALLBACK_EXTRACTORS.add(extractor);
    }

    public static void registerIngredientFilter(BiFunction<Object, List<Ingredient>, List<Ingredient>> filter) {
        Objects.requireNonNull(filter, "filter");
        if (!FILTERS.contains(filter)) FILTERS.add(filter);
    }

    @Nullable
    public static List<IngredientSpec> tryExtractCountedSpecs(Object recipe) {
        for (int i = 0, n = COUNTED_EXTRACTORS.size(); i < n; i++) {
            List<IngredientSpec> specs = COUNTED_EXTRACTORS.get(i).apply(recipe);
            if (specs != null) return specs;
        }
        return null;
    }

    @Nullable
    public static List<Ingredient> tryExtractFallbackIngredients(Object recipe) {
        for (int i = 0, n = FALLBACK_EXTRACTORS.size(); i < n; i++) {
            List<Ingredient> list = FALLBACK_EXTRACTORS.get(i).apply(recipe);
            if (list != null) return list;
        }
        return null;
    }

    public static List<Ingredient> filterIngredients(Object recipe, List<Ingredient> ingredients) {
        List<Ingredient> current = ingredients;
        for (int i = 0, n = FILTERS.size(); i < n; i++) {
            current = FILTERS.get(i).apply(recipe, current);
        }
        return current;
    }
}
