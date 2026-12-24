package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.crafting.batch.CraftExecutionPolicy;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.SmithingRecipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

public final class FaRecipeHandler extends AbstractRecipeHandler {

    static void registerTargets() {
        var handler = new FaRecipeHandler();
        ModType.registerRecipeExclusion("forbidden_arcanus_apply_modifier", FaRecipeHandler::isModifierRecipe);
        CraftExecutionPolicy.registerFaApplyModifierMatcher(FaRecipeHandler::isModifierRecipe);
        DynamicTargetRecipeProvider.register(FaRecipeHandler::isModifierRecipe,
                (recipe, requested, level, base) -> level == null ? null
                        : handler.modifierTarget((SmithingRecipe) recipe, requested, base, level.registryAccess()),
                (recipe, registries, shown, carried) -> handler.modifierVariants((SmithingRecipe) recipe, registries, carried));
    }

    public static boolean isModifierRecipe(Recipe<?> recipe) {
        return recipe instanceof SmithingRecipe && "ApplyModifierRecipe".equals(recipe.getClass().getSimpleName());
    }

    @Override
    public boolean indexPrimaryOutput(Recipe<?> recipe) {
        return !isModifierRecipe(recipe);
    }

    private List<DynamicTargetRecipeProvider.Variant> modifierVariants(SmithingRecipe recipe,
            RegistryAccess registries, List<ItemStack> carried) {
        var bases = new LinkedHashMap<StackKey, ItemStack>();
        for (List<ItemStack> source : List.of(carried, modifierBases(recipe))) {
            for (ItemStack stack : source) {
                if (recipe.isBaseIngredient(stack)) bases.putIfAbsent(StackKey.of(stack, true), stack);
            }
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
        return !className.equals("com.stal111.forbidden_arcanus.common.recipe.ClibanoRecipe")
                && className.startsWith("com.stal111.forbidden_arcanus.");
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (recipe instanceof FaRitualWrapper w) return w.getResultItem(access);
        if (isModifierRecipe(recipe)) return ItemStack.EMPTY;
        ItemStack result = recipe.getResultItem(access);
        if (result != null && !result.isEmpty()) return result;

        // 对仍声明固定产物的旧配方尝试原生组装。
        List<IngredientSpec> specs = collectIngredients(recipe, recipe);
        if (specs.isEmpty()) return ItemStack.EMPTY;

        SimpleContainer container = new SimpleContainer(3);
        for (IngredientSpec spec : specs) {
            ItemStack[] items = spec.ingredient().getItems();
            for (int s = 0; s < 3 && s < items.length; s++) {
                if (container.getItem(s).isEmpty()) container.setItem(s, items[s].copy());
            }
        }
        if (container.getItem(0).isEmpty()) {
            ItemStack[] items = specs.get(0).ingredient().getItems();
            if (items.length > 0) container.setItem(0, items[0].copy());
        }
        if (container.getItem(2).isEmpty() && specs.size() > 1) {
            ItemStack[] items = specs.get(1).ingredient().getItems();
            if (items.length > 0) container.setItem(2, items[0].copy());
        }
        if (container.getItem(1).isEmpty()) container.setItem(1, container.getItem(0).copy());

        MethodHandle assemble = Reflect.methodHandleAny(recipe.getClass(),
                new String[]{"assemble", "m_5874_"}, Container.class, RegistryAccess.class);
        return Reflect.callWithArgs(assemble, recipe, container, access) instanceof ItemStack st && !st.isEmpty()
                ? st : ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        Object target = recipe instanceof FaRitualWrapper w ? w.ritual() : recipe;
        List<IngredientSpec> specs = collectIngredients(target, recipe);
        return specs.isEmpty() ? null : specs;
    }

    private List<IngredientSpec> collectIngredients(Object target, Recipe<?> recipe) {
        List<IngredientSpec> specs = new ArrayList<>();
        Class<?> targetClass = target.getClass();

        if (Reflect.read(Reflect.getterHandle(targetClass, "mainIngredient"), target)
                instanceof Ingredient ing && !ing.isEmpty()) {
            specs.add(new IngredientSpec(ing, 1));
        }

        if (Reflect.read(Reflect.getterHandle(targetClass, "inputs"), target) instanceof List<?> inputs) {
            for (Object ri : inputs) {
                if (ri == null) continue;
                Class<?> rc = ri.getClass();
                if (Reflect.read(Reflect.getterHandle(rc, "ingredient"), ri) instanceof Ingredient ing
                        && !ing.isEmpty()) {
                    specs.add(new IngredientSpec(ing, Math.max(1,
                            Reflect.readInt(Reflect.getterHandle(rc, "amount"), ri, 1))));
                }
            }
        }

        if (specs.isEmpty() && recipe.getClass().getName().startsWith("com.stal111.forbidden_arcanus.")) {
            for (String name : new String[]{"getTemplate", "getAddition"}) {
                if (Reflect.call(Reflect.methodHandle(recipe.getClass(), name), recipe)
                        instanceof Ingredient ing && !ing.isEmpty()) {
                    specs.add(new IngredientSpec(ing, 1));
                }
            }
        }

        if (specs.isEmpty() && !(recipe instanceof FaRitualWrapper)) {
            for (Ingredient ing : recipe.getIngredients()) {
                if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
            }
        }
        return specs;
    }

    /** 修饰锻造没有固定底材标签，读取修饰自身公布的适用物品。 */
    @SuppressWarnings("unchecked")
    private static List<ItemStack> modifierBases(Recipe<?> recipe) {
        Object modifier = Reflect.call(Reflect.methodHandle(recipe.getClass(), "getModifier"), recipe);
        if (modifier == null) return List.of();
        Object valid = Reflect.call(Reflect.methodHandle(modifier.getClass(), "getValidItems"), modifier);
        return valid instanceof List<?> ? (List<ItemStack>) valid : List.of();
    }
}
