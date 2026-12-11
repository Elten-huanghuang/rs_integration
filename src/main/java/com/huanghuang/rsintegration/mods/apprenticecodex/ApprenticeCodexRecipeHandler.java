package com.huanghuang.rsintegration.mods.apprenticecodex;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import java.util.ArrayList;
import java.util.List;

final class ApprenticeCodexRecipeHandler extends SimpleModRecipeHandler {
    public static final String ESSENCE_SMOKER_TYPE = "apprenticecodex_essence_smoker";
    public static final String SPELLCASTER_WORKBENCH_TYPE = "apprenticecodex_spellcaster_workbench";
    static final String ESSENCE_RECIPE =
            "jp.aquafactory.apprenticecodex.recipe.essencesmoker.EssenceSmokerRecipe";
    static final String WORKBENCH_RECIPE =
            "jp.aquafactory.apprenticecodex.recipe.spellcasterworkbench.SpellcasterWorkbenchRecipe";
    static final int ESSENCE_SMOKER_MATERIAL_SLOTS = 8;

    private final boolean essenceSmoker;
    private final String recipeClass;

    static ApprenticeCodexRecipeHandler essenceSmoker() {
        return new ApprenticeCodexRecipeHandler(true, ESSENCE_RECIPE, ESSENCE_SMOKER_TYPE);
    }

    static ApprenticeCodexRecipeHandler spellcasterWorkbench() {
        return new ApprenticeCodexRecipeHandler(false, WORKBENCH_RECIPE, SPELLCASTER_WORKBENCH_TYPE);
    }

    private ApprenticeCodexRecipeHandler(boolean essenceSmoker, String recipeClass, String typeId) {
        super(ModType.byId(typeId));
        this.essenceSmoker = essenceSmoker;
        this.recipeClass = recipeClass;
    }

    @Override public boolean canHandle(Recipe<?> recipe) { return recipe.getClass().getName().equals(recipeClass); }
    @Override public boolean preferHandlerIngredients() { return true; }
    @Override public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) { return essenceSmoker; }
    @Override public int terminalBatchLimit(Recipe<?> recipe) {
        return essenceSmoker ? ESSENCE_SMOKER_MATERIAL_SLOTS : Integer.MAX_VALUE;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return callItemStackMethod(recipe, essenceSmoker ? "getResultTemplate" : "getPrimaryResultTemplate");
    }

    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (essenceSmoker) {
            Object catalyst = call(recipe, "getCatalyst");
            Object material = call(recipe, "getMaterial");
            if (!(catalyst instanceof Ingredient c) || !(material instanceof Ingredient m)) return null;
            // 一枚催化剂供同一炉内最多八份材料使用；整批按实际炉次计费。
            return List.of(new IngredientSpec(c, 1), new IngredientSpec(m, 1));
        }
        if (!(call(recipe, "getSizedIngredients") instanceof List<?> sized) || sized.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>(sized.size());
        for (Object entry : sized) {
            if (entry == null) return null;
            Object ingredient = call(entry, "ingredient");
            Object count = call(entry, "count");
            if (!(ingredient instanceof Ingredient ing) || !(count instanceof Number n) || n.intValue() <= 0) {
                return null;
            }
            specs.add(new IngredientSpec(ing, n.intValue()));
        }
        return List.copyOf(specs);
    }

    @Override
    public int requiredIngredientCount(Recipe<?> recipe, IngredientSpec spec, int inputIndex, int executions) {
        return essenceSmoker && inputIndex == 0
                ? requiredCatalystCount(executions)
                : super.requiredIngredientCount(recipe, spec, inputIndex, executions);
    }

    @Override
    public long requiredIngredientCountLong(Recipe<?> recipe, IngredientSpec spec, int inputIndex, long executions) {
        return essenceSmoker && inputIndex == 0
                ? requiredCatalystCountLong(executions)
                : super.requiredIngredientCountLong(recipe, spec, inputIndex, executions);
    }

    static int requiredCatalystCount(int executions) {
        return executions <= 0 ? 0 : 1 + (executions - 1) / ESSENCE_SMOKER_MATERIAL_SLOTS;
    }

    static long requiredCatalystCountLong(long executions) {
        return executions <= 0L ? 0L : 1L + (executions - 1L) / ESSENCE_SMOKER_MATERIAL_SLOTS;
    }

    @Override
    public List<ItemStack> getSecondaryOutputs(Recipe<?> recipe, RegistryAccess access) {
        if (essenceSmoker) return List.of();
        if (!(call(recipe, "getResultTemplates") instanceof List<?> results) || results.size() <= 1) return List.of();
        List<ItemStack> copies = new ArrayList<>();
        for (int i = 1; i < results.size(); i++) {
            if (results.get(i) instanceof ItemStack stack && !stack.isEmpty()) copies.add(stack.copy());
        }
        return List.copyOf(copies);
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        // 实际成品由原生菜单组装；展示模板不能证明从某个槽位完整复制标签。
        return !essenceSmoker;
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return hasRuntimeDependentPrimaryNbt(recipe);
    }

    private static Object call(Object target, String name) {
        return Reflect.call(Reflect.methodHandle(target.getClass(), name), target);
    }
}
