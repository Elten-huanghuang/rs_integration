package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;

import java.lang.reflect.Method;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.mods.forbidden.FaRitualWrapper;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraft.world.Container;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.function.Predicate;

public final class FaRecipeHandler extends AbstractRecipeHandler {

    static void registerTargets() {
        var handler = new FaRecipeHandler();
        DynamicTargetRecipeProvider.register(FaRecipeHandler::isModifierRecipe,
                (recipe, requested, level, base) -> level == null ? null
                        : handler.modifierTarget((SmithingRecipe) recipe, requested, base, level.registryAccess()),
                (recipe, registries, shown, carried) -> handler.modifierVariants((SmithingRecipe) recipe, registries, carried));
    }

    public static boolean isModifierRecipe(Recipe<?> recipe) {
        return recipe instanceof SmithingRecipe && recipe.getClass().getSimpleName().equals("ApplyModifierRecipe");
    }

    @Override
    public boolean indexPrimaryOutput(Recipe<?> recipe) {
        return !isModifierRecipe(recipe);
    }

    private List<DynamicTargetRecipeProvider.Variant> modifierVariants(SmithingRecipe recipe,
            RegistryAccess registries, List<ItemStack> carried) {
        var bases = new LinkedHashMap<StackKey, ItemStack>();
        for (ItemStack stack : carried) {
            if (recipe.isBaseIngredient(stack)) bases.putIfAbsent(StackKey.of(stack, true), stack);
        }
        for (ItemStack stack : modifierBases(recipe)) {
            if (recipe.isBaseIngredient(stack)) bases.putIfAbsent(StackKey.of(stack, true), stack);
        }
        var specs = getIngredients(recipe);
        if (specs == null || specs.size() != 2) return List.of();
        return bases.values().stream().map(stack -> {
            var base = stack.copyWithCount(1);
            var target = modifierTarget(recipe, null, base, registries, specs);
            return target == null ? null : new DynamicTargetRecipeProvider.Variant(base, target.output());
        }).filter(Objects::nonNull).toList();
    }

    @Nullable
    private DynamicTargetRecipeProvider.Target modifierTarget(SmithingRecipe recipe, @Nullable ItemStack requested,
            @Nullable ItemStack base, RegistryAccess registries) {
        var specs = getIngredients(recipe);
        return specs == null ? null : modifierTarget(recipe, requested, base, registries, specs);
    }

    @Nullable
    private static DynamicTargetRecipeProvider.Target modifierTarget(SmithingRecipe recipe, @Nullable ItemStack requested,
            @Nullable ItemStack base, RegistryAccess registries, List<IngredientSpec> specs) {
        if (base == null || base.isEmpty() || !recipe.isBaseIngredient(base) || specs.size() != 2) return null;
        var template = matchingStack(specs.get(0), recipe::isTemplateIngredient);
        var addition = matchingStack(specs.get(1), recipe::isAdditionIngredient);
        if (template.isEmpty() || addition.isEmpty()) return null;
        var result = recipe.assemble(new SimpleContainer(template, base.copyWithCount(1), addition), registries);
        if (result.isEmpty() || requested != null && !requested.isEmpty()
                && !ItemStack.isSameItemSameTags(requested, result)) return null;
        return new DynamicTargetRecipeProvider.Target(result, List.of(specs.get(0),
                new IngredientSpec(StrictNBTIngredient.of(base.copyWithCount(1)), 1), specs.get(1)), List.of());
    }

    private static ItemStack matchingStack(IngredientSpec spec, Predicate<ItemStack> predicate) {
        for (ItemStack stack : spec.ingredient().getItems()) {
            if (!stack.isEmpty() && predicate.test(stack)) return stack.copyWithCount(1);
        }
        return ItemStack.EMPTY;
    }

    @Override
    public ModType modType() { return ModType.byId("forbidden_arcanus"); }

    @Override
    public ModType modType(Recipe<?> recipe) { return isModifierRecipe(recipe) ? ModType.byId("smithing") : modType(); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        if (recipe instanceof FaRitualWrapper) return true;
        String className = recipe.getClass().getName();
        if (className.equals("com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe")) return false;
        return className.startsWith("com.stal111.forbidden_arcanus.");
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (recipe instanceof FaRitualWrapper w) return w.getResultItem(access);
        if (isModifierRecipe(recipe)) return ItemStack.EMPTY;
        ItemStack result = recipe.getResultItem(access);
        if (result != null && !result.isEmpty()) return result;

        // 对仍声明固定产物的旧配方尝试原生组装。
        Object target = recipe instanceof FaRitualWrapper w ? w.ritual() : recipe;
        List<IngredientSpec> specs = collectIngredients(target, recipe);
        if (specs.isEmpty()) return ItemStack.EMPTY;

        SimpleContainer container = new SimpleContainer(3);
        for (IngredientSpec spec : specs) {
            ItemStack[] items = spec.ingredient().getItems();
            if (items.length > 0) {
                // Fill slots 0..2 — SmithingRecipe uses template(0), base(1), addition(2)
                for (int s = 0; s < 3 && s < items.length; s++) {
                    if (container.getItem(s).isEmpty()) {
                        container.setItem(s, items[s].copy());
                    }
                }
            }
        }
        // Ensure at least template (slot 0) and addition (slot 2) are populated
        if (container.getItem(0).isEmpty() && specs.size() > 0) {
            ItemStack[] items = specs.get(0).ingredient().getItems();
            if (items.length > 0) container.setItem(0, items[0].copy());
        }
        if (container.getItem(2).isEmpty() && specs.size() > 1) {
            ItemStack[] items = specs.get(1).ingredient().getItems();
            if (items.length > 0) container.setItem(2, items[0].copy());
        }
        // Use template item as stand-in base if slot 1 is empty
        if (container.getItem(1).isEmpty()) {
            container.setItem(1, container.getItem(0).copy());
        }

        try {
            Method assemble = Reflect.findMethod(recipe.getClass(),
                    "assemble", new Class<?>[]{Container.class, RegistryAccess.class});
            if (assemble == null) {
                assemble = Reflect.findMethod(recipe.getClass(),
                        "m_5874_", new Class<?>[]{Container.class, RegistryAccess.class});
            }
            if (assemble != null) {
                Object assembled = assemble.invoke(recipe, container, access);
                if (assembled instanceof ItemStack st && !st.isEmpty()) return st;
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-FaHandler] assemble failed", e);
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    @SuppressWarnings("unchecked")
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        Object target = recipe instanceof FaRitualWrapper w ? w.ritual() : recipe;
        List<IngredientSpec> specs = collectIngredients(target, recipe);
        return specs.isEmpty() ? null : specs;
    }

    private List<IngredientSpec> collectIngredients(Object target, Recipe<?> recipe) {
        List<IngredientSpec> specs = new ArrayList<>();

        // mainIngredient field (Hephaestus Forge wrapper recipes)
        Reflect.findField(target.getClass(), "mainIngredient").ifPresent(f -> {
            if (!Ingredient.class.isAssignableFrom(f.getType())) return;
            f.setAccessible(true);
            try {
                Ingredient ing = (Ingredient) f.get(target);
                if (ing != null && !ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
        });

        // inputs field — list of objects with ingredient + amount (Hephaestus Forge)
        Reflect.findField(target.getClass(), "inputs").ifPresent(f -> {
            if (!List.class.isAssignableFrom(f.getType())) return;
            f.setAccessible(true);
            try {
                List<?> inputs = (List<?>) f.get(target);
                if (inputs == null) return;
                for (Object ri : inputs) {
                    Optional<Field> ingField = Reflect.findField(ri.getClass(), "ingredient");
                    Optional<Field> amtField = Reflect.findField(ri.getClass(), "amount");
                    if (ingField.isEmpty() || !Ingredient.class.isAssignableFrom(ingField.get().getType())) continue;
                    ingField.get().setAccessible(true);
                    Ingredient ing = (Ingredient) ingField.get().get(ri);
                    if (ing == null || ing.isEmpty()) continue;
                    int amt = 1;
                    if (amtField.isPresent()) {
                        amtField.get().setAccessible(true);
                        amt = Math.max(1, amtField.get().getInt(ri));
                    }
                    specs.add(new IngredientSpec(ing, amt));
                }
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Reflection probe failed", e); }
        });

        // ApplyModifierRecipe — has getTemplate() + getAddition() (not on SmithingRecipe
        // interface in 1.20.1, must reflect the concrete class)
        if (specs.isEmpty() && recipe.getClass().getName().startsWith("com.stal111.forbidden_arcanus.")) {
            try {
                Method getTemplate = Reflect.findMethod(
                        recipe.getClass(), "getTemplate", new Class<?>[0]);
                if (getTemplate != null) {
                    Ingredient tmpl = (Ingredient) getTemplate.invoke(recipe);
                    if (tmpl != null && !tmpl.isEmpty()) specs.add(new IngredientSpec(tmpl, 1));
                }
                Method getAddition = Reflect.findMethod(
                        recipe.getClass(), "getAddition", new Class<?>[0]);
                if (getAddition != null) {
                    Ingredient add = (Ingredient) getAddition.invoke(recipe);
                    if (add != null && !add.isEmpty()) specs.add(new IngredientSpec(add, 1));
                }
            } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RSI] Smithing ingredient extraction failed", e); }
        }

        // Fallback: for non-FaRitualWrapper recipes, try recipe.getIngredients()
        if (specs.isEmpty() && !(recipe instanceof FaRitualWrapper)) {
            var ingredients = recipe.getIngredients();
            for (Ingredient ing : ingredients) {
                if (!ing.isEmpty()) {
                    specs.add(new IngredientSpec(ing, 1));
                }
            }
        }

        return specs;
    }

    /** 修饰锻造没有固定底材标签，读取修饰自身公布的适用物品。 */
    private static List<ItemStack> modifierBases(Recipe<?> recipe) {
        try {
            Method getModifier = Reflect.findMethod(recipe.getClass(), "getModifier", new Class<?>[0]);
            Object modifier = getModifier == null ? null : getModifier.invoke(recipe);
            if (modifier == null) return List.of();
            Method getValidItems = Reflect.findMethod(modifier.getClass(), "getValidItems", new Class<?>[0]);
            if (getValidItems == null) return List.of();
            @SuppressWarnings("unchecked")
            List<ItemStack> valid = (List<ItemStack>) getValidItems.invoke(modifier);
            return valid == null ? List.of() : valid;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            RSIntegrationMod.LOGGER.debug("读取禁忌魔法修饰底材失败", failure);
            return List.of();
        }
    }
}
