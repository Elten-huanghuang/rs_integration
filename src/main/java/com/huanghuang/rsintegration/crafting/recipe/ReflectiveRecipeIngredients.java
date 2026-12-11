package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 没有注册处理器时，按既有顺序探测并缓存配方材料。 */
public final class ReflectiveRecipeIngredients {
    private ReflectiveRecipeIngredients() {}

    private static final Map<ResourceLocation, List<Ingredient>> ingredientCache = new ConcurrentHashMap<>();
    private static final Set<ResourceLocation> emptyIngredientMarkers = ConcurrentHashMap.newKeySet();

    private static final Map<Class<?>, Field> ingredientFieldCache = new ConcurrentHashMap<>();
    private static final Field NO_INGREDIENT_FIELD;

    static {
        try { NO_INGREDIENT_FIELD = ReflectiveRecipeIngredients.class.getDeclaredField("ingredientCache"); }
        catch (NoSuchFieldException e) { throw new RuntimeException(e); }
    }

    /** 防止 extractIngredients 递归重入。 */
    private static final ThreadLocal<Boolean> extractingIngredients = ThreadLocal.withInitial(() -> false);
    /** 缓存探测不到的 className::methodName，避免重复反射失败。 */
    private static final Set<String> methodAbsenceMarkers = ConcurrentHashMap.newKeySet();

    public static void clearCache() {        ingredientCache.clear();
        emptyIngredientMarkers.clear();
        ingredientFieldCache.clear();
        methodAbsenceMarkers.clear();
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<Ingredient> extractIngredients(Object recipe) {
        if (extractingIngredients.get()) return null;
        extractingIngredients.set(true);
        try {
            return extractIngredientsImpl(recipe);
        } finally {
            extractingIngredients.set(false);
        }
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> extractIngredientsImpl(Object recipe) {
        Class<?> clazz = recipe.getClass();
        ResourceLocation recipeId = recipe instanceof Recipe<?> r ? r.getId() : null;

        if (recipeId != null) {
            List<Ingredient> cached = ingredientCache.get(recipeId);
            if (cached != null) return cached;
            if (emptyIngredientMarkers.contains(recipeId)) return null;
        }

        List<Ingredient> result = tryGetIngredients(recipe, "getIngredients");
        if (result != null) return cacheAndReturn(recipeId, RecipeIngredientHooks.filterIngredients(recipe, result));

        Class<?> scan = clazz;
        while (scan != null && scan != Object.class) {
            for (Field field : scan.getDeclaredFields()) {
                if (field.getName().equals("ingredients")
                        && List.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    try {
                        List<?> list = (List<?>) field.get(recipe);
                        if (!list.isEmpty() && list.get(0) instanceof Ingredient) {
                            return cacheAndReturn(recipeId, RecipeIngredientHooks.filterIngredients(recipe, (List<Ingredient>) list));
                        }
                    } catch (Exception e) { RsiCore.LOGGER.debug("[RSI] Reflection probe failed", e); }
                }
            }
            scan = scan.getSuperclass();
        }

        for (String name : new String[]{"getInputs", "getInputItems"}) {
            result = tryGetIngredients(recipe, name);
            if (result != null) return cacheAndReturn(recipeId, RecipeIngredientHooks.filterIngredients(recipe, result));
        }

        result = tryExtractStepBasedIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, result);

        result = tryExtractRitualBasedIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, result);

        result = scanAllFieldsForIngredients(recipe);
        if (result != null) return cacheAndReturn(recipeId, RecipeIngredientHooks.filterIngredients(recipe, result));

        result = RecipeIngredientHooks.tryExtractFallbackIngredients(recipe);
        if (result != null) result = RecipeIngredientHooks.filterIngredients(recipe, result);
        if (result != null) return cacheAndReturn(recipeId, result);

        if (recipeId != null) emptyIngredientMarkers.add(recipeId);
        return null;
    }

    private static List<Ingredient> cacheAndReturn(ResourceLocation recipeId, List<Ingredient> result) {
        if (result == null || recipeId == null) return result;
        List<Ingredient> immutable = Collections.unmodifiableList(result);
        ingredientCache.put(recipeId, immutable);
        return immutable;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryGetIngredients(Object recipe, String methodName) {
        Class<?> clazz = recipe.getClass();
        String key = clazz.getName() + "::" + methodName;
        if (methodAbsenceMarkers.contains(key)) return null;
        try {
            Object result = clazz.getMethod(methodName).invoke(recipe);
            if (result instanceof List<?> list) {
                if (!list.isEmpty()) {
                    if (list.get(0) instanceof Ingredient) return (List<Ingredient>) list;
                    if (list.get(0) instanceof ItemStack) {
                        List<Ingredient> wrapped = new ArrayList<>();
                        for (Object obj : list) {
                            if (obj instanceof ItemStack stack) wrapped.add(stack.hasTag() ? StrictNBTIngredient.of(stack.copy()) : Ingredient.of(stack));
                        }
                        if (!wrapped.isEmpty()) return wrapped;
                    }
                }
            }
        } catch (NoSuchMethodException e) {
            methodAbsenceMarkers.add(key);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] Reflection probe failed: {}.{}", clazz.getSimpleName(), methodName);
        }
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> scanAllFieldsForIngredients(Object recipe) {
        Class<?> clazz = recipe.getClass();
        Field cached = ingredientFieldCache.get(clazz);
        if (cached != null) {
            if (cached == NO_INGREDIENT_FIELD) return null;
            try {
                List<?> list = (List<?>) cached.get(recipe);
                if (list != null && !list.isEmpty() && list.get(0) instanceof Ingredient) {
                    return (List<Ingredient>) list;
                }
            } catch (Exception e) { /* fall through to rescan */ }
        }
        Class<?> scan = clazz;
        while (scan != null && scan != Object.class) {
            for (Field field : scan.getDeclaredFields()) {
                if (!List.class.isAssignableFrom(field.getType())) continue;
                field.setAccessible(true);
                try {
                    List<?> list = (List<?>) field.get(recipe);
                    if (list != null && !list.isEmpty() && list.get(0) instanceof Ingredient) {
                        ingredientFieldCache.put(clazz, field);
                        return (List<Ingredient>) list;
                    }
                } catch (Exception e) { /* skip — field may not be accessible on this hierarchy */ }
            }
            scan = scan.getSuperclass();
        }
        ingredientFieldCache.put(clazz, NO_INGREDIENT_FIELD);
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryExtractStepBasedIngredients(Object recipe) {
        Class<?> clazz = recipe.getClass();
        String key = clazz.getName() + "::getSteps";
        if (methodAbsenceMarkers.contains(key)) return null;
        try {
            Method stepsMethod = clazz.getMethod("getSteps");
            List<?> steps = (List<?>) stepsMethod.invoke(recipe);
            if (steps == null || steps.isEmpty()) return null;
            List<Ingredient> all = new ArrayList<>();
            for (Object step : steps) {
                try {
                    Field matchesField = step.getClass().getField("matches");
                    List<Ingredient> matches = (List<Ingredient>) matchesField.get(step);
                    if (matches != null) {
                        for (Ingredient ing : matches) {
                            if (!ing.isEmpty()) all.add(ing);
                        }
                    }
                } catch (Exception e) { /* skip — step structure may differ */ }
            }
            if (!all.isEmpty()) return all;
        } catch (NoSuchMethodException e) {
            methodAbsenceMarkers.add(key);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] Reflection probe failed: {}.getSteps", clazz.getSimpleName());
        }
        return null;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    private static List<Ingredient> tryExtractRitualBasedIngredients(Object recipe) {
        List<Ingredient> all = new ArrayList<>();

        try {
            Field mainField = Reflect.findField(recipe.getClass(), "mainIngredient").orElse(null);
            if (mainField != null && Ingredient.class.isAssignableFrom(mainField.getType())) {
                mainField.setAccessible(true);
                Ingredient main = (Ingredient) mainField.get(recipe);
                if (main != null && !main.isEmpty()) all.add(main);
            }
        } catch (Exception e) { }

        try {
            Field inputsField = Reflect.findField(recipe.getClass(), "inputs").orElse(null);
            if (inputsField != null && List.class.isAssignableFrom(inputsField.getType())) {
                inputsField.setAccessible(true);
                List<?> inputs = (List<?>) inputsField.get(recipe);
                if (inputs != null) {
                    for (Object ri : inputs) {
                        try {
                            Field ingField = Reflect.findField(ri.getClass(), "ingredient").orElse(null);
                            if (ingField != null && Ingredient.class.isAssignableFrom(ingField.getType())) {
                                ingField.setAccessible(true);
                                Ingredient ing = (Ingredient) ingField.get(ri);
                                if (ing != null && !ing.isEmpty()) all.add(ing);
                            }
                        } catch (Exception e) { }
                    }
                }
            }
        } catch (Exception e) { }

        return all.isEmpty() ? null : all;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    public static List<IngredientSpec> tryExtractRitualBasedSpecs(Object recipe) {        List<IngredientSpec> specs = new ArrayList<>();

        try {
            Field mainField = Reflect.findField(recipe.getClass(), "mainIngredient").orElse(null);
            if (mainField != null && Ingredient.class.isAssignableFrom(mainField.getType())) {
                mainField.setAccessible(true);
                Ingredient main = (Ingredient) mainField.get(recipe);
                if (main != null && !main.isEmpty()) specs.add(new IngredientSpec(main, 1));
            }
        } catch (Exception e) { RsiCore.LOGGER.debug("[RSI] Reflection probe failed", e); }

        try {
            Field inputsField = Reflect.findField(recipe.getClass(), "inputs").orElse(null);
            if (inputsField != null && List.class.isAssignableFrom(inputsField.getType())) {
                inputsField.setAccessible(true);
                List<?> inputs = (List<?>) inputsField.get(recipe);
                if (inputs != null) {
                    for (Object ri : inputs) {
                        try {
                            Field ingField = Reflect.findField(ri.getClass(), "ingredient").orElse(null);
                            Field amtField = Reflect.findField(ri.getClass(), "amount").orElse(null);
                            if (ingField != null && Ingredient.class.isAssignableFrom(ingField.getType())) {
                                ingField.setAccessible(true);
                                Ingredient ing = (Ingredient) ingField.get(ri);
                                if (ing != null && !ing.isEmpty()) {
                                    int amt = 1;
                                    if (amtField != null) {
                                        amtField.setAccessible(true);
                                        amt = Math.max(1, amtField.getInt(ri));
                                    }
                                    specs.add(new IngredientSpec(ing, amt));
                                }
                            }
                        } catch (Exception e) { RsiCore.LOGGER.debug("[RSI] Reflection probe failed", e); }
                    }
                }
            }
        } catch (Exception e) { RsiCore.LOGGER.debug("[RSI] Reflection probe failed", e); }

        return specs.isEmpty() ? null : specs;
    }
}
