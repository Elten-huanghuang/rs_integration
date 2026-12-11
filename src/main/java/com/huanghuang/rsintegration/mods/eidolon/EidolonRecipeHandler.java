package com.huanghuang.rsintegration.mods.eidolon;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.recipe.ReflectiveRecipeIngredients;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class EidolonRecipeHandler extends SimpleModRecipeHandler {

    static {
        registerRecipePrefixes(EidolonRecipeHandler.class, "elucent.eidolon.");
    }

    public EidolonRecipeHandler() {
        super(ModType.byId("eidolon"));
    }

    @Override
    public boolean isCompatibleBinding(Recipe<?> recipe, @Nullable String blockKey) {
        if (blockKey == null) return false;
        String required = requiredMachineKey(recipe);
        return required == null || blockKey.toLowerCase(Locale.ROOT).contains(required);
    }

    @Nullable
    static String requiredMachineKey(Recipe<?> recipe) {
        String className = recipe.getClass().getName().toLowerCase(Locale.ROOT);
        if (className.contains("worktable")) return "worktable";
        if (className.contains("ritual")) return "brazier";
        if (className.contains("crucible")) return "crucible";

        String classHint = ModType.filterForRecipeClass(recipe.getClass().getName());
        if ("ritual".equals(classHint) || "rituals".equals(classHint)) return "brazier";
        if ("crucible".equals(classHint)) return "crucible";
        return null;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        // CrucibleRecipe: getSteps() → Step.matches
        if (Reflect.call(Reflect.methodHandle(recipe.getClass(), "getSteps"), recipe) instanceof List<?> steps
                && !steps.isEmpty()) {
            List<IngredientSpec> result = new ArrayList<>();
            for (Object step : steps) {
                if (step == null) continue;
                if (Reflect.read(Reflect.getterHandle(step.getClass(), "matches"), step) instanceof List<?> matches) {
                    for (Object o : matches) {
                        if (o instanceof Ingredient ing && !ing.isEmpty()) result.add(new IngredientSpec(ing, 1));
                    }
                }
            }
            if (!result.isEmpty()) return result;
        }

        // RitualRecipe: reagent, pedestal items and focus items are consumed; invariants stay out.
        Class<?> ritualClass = Reflect.forName("elucent.eidolon.recipe.RitualRecipe").orElse(null);
        if (ritualClass != null && ritualClass.isInstance(recipe)) {
            Object reagent = Reflect.read(Reflect.getterHandle(ritualClass, "reagent"), recipe);
            return ritualNetworkIngredients(
                    reagent instanceof Ingredient ing ? ing : null,
                    readRitualItems(ritualClass, recipe, "pedestalItems"),
                    readRitualItems(ritualClass, recipe, "focusItems"));
        }

        // WorktableRecipe: Ingredient[] core + Ingredient[] extras
        List<IngredientSpec> result = readWorktableArrays(recipe);
        if (result != null) return result;

        // Other Eidolon recipe types: low-level extractIngredients (avoid extractIngredientSpecs recursion)
        List<Ingredient> raw = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (raw == null || raw.isEmpty()) return null;
        result = new ArrayList<>();
        for (Ingredient ing : raw) {
            if (!ing.isEmpty()) result.add(new IngredientSpec(ing, 1));
        }
        return result.isEmpty() ? null : result;
    }

    static List<IngredientSpec> ritualNetworkIngredients(Ingredient reagent,
                                                           List<Ingredient> pedestalItems,
                                                           List<Ingredient> focusItems) {
        List<IngredientSpec> result = new ArrayList<>();
        addRitualIngredient(result, reagent);
        addRitualIngredients(result, pedestalItems);
        addRitualIngredients(result, focusItems);
        return result.isEmpty() ? null : result;
    }

    @SuppressWarnings("unchecked")
    private static List<Ingredient> readRitualItems(Class<?> ritualClass, Recipe<?> recipe, String fieldName) {
        Object value = Reflect.read(Reflect.getterHandle(ritualClass, fieldName), recipe);
        return value instanceof List<?> items ? (List<Ingredient>) items : List.of();
    }

    private static void addRitualIngredients(List<IngredientSpec> result, List<Ingredient> ingredients) {
        if (ingredients == null) return;
        for (Ingredient ingredient : ingredients) addRitualIngredient(result, ingredient);
    }

    private static void addRitualIngredient(List<IngredientSpec> result, Ingredient ingredient) {
        if (ingredient != null && !ingredient.isEmpty()) result.add(new IngredientSpec(ingredient, 1));
    }

    private static List<IngredientSpec> readWorktableArrays(Recipe<?> recipe) {
        Class<?> cls = recipe.getClass();
        Object core = Reflect.call(Reflect.methodHandle(cls, "getCore"), recipe);
        Object outer = Reflect.call(Reflect.methodHandle(cls, "getOuter"), recipe);
        if (core == null && outer == null) {
            core = Reflect.read(Reflect.getterHandle(cls, "core"), recipe);
            outer = Reflect.read(Reflect.getterHandle(cls, "extras"), recipe);
        }
        if (core == null && outer == null) return null;

        List<IngredientSpec> specs = new ArrayList<>();
        addArraySpecs(core, specs);
        addArraySpecs(outer, specs);
        return specs.isEmpty() ? null : specs;
    }

    private static void addArraySpecs(@Nullable Object raw, List<IngredientSpec> out) {
        if (raw instanceof Ingredient[] arr) {
            for (Ingredient ing : arr) {
                if (ing != null && !ing.isEmpty()) out.add(new IngredientSpec(ing, 1));
            }
        }
    }
}
