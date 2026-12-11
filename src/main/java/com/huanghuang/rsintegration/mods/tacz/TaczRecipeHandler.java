package com.huanghuang.rsintegration.mods.tacz;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class TaczRecipeHandler extends SimpleModRecipeHandler {

    private static final String RECIPE_CLASS = "com.tacz.guns.crafting.GunSmithTableRecipe";
    private static final String[] FALLBACK_RESULT_METHODS = {
            "getResultItem", "getResult", "getOutput", "getRecipeOutput"
    };

    static {
        registerRecipePrefixes(TaczRecipeHandler.class, RECIPE_CLASS);
    }

    public TaczRecipeHandler() {
        super(ModType.byId("tacz"));
    }

    @Override
    public boolean supportsIntermediateProjection(Recipe<?> recipe) {
        // TACZ validates the bound workbench during execution; material inputs
        // and the initialized output are still safe to expose to the graph.
        return true;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess registryAccess) {
        Class<?> clazz = recipe.getClass();

        // 1. Canonical getOutput accessor on GunSmithTableRecipe
        ItemStack direct = callItemStackMethod(recipe, "getOutput");
        if (!direct.isEmpty()) return direct;

        // 2. Older/generated TACZ recipes wrap the ItemStack inside getResult().getResult()
        Object wrapper = Reflect.call(Reflect.methodHandle(clazz, "getResult"), recipe);
        if (wrapper != null
                && Reflect.call(Reflect.methodHandle(wrapper.getClass(), "getResult"), wrapper) instanceof ItemStack s
                && !s.isEmpty()) {
            return s.copy();
        }

        // 3. Resource-generated recipes may need idempotent init() before getOutput()
        MethodHandle init = Reflect.methodHandle(clazz, "init");
        if (init != null) {
            Reflect.call(init, recipe);
            ItemStack initialized = callItemStackMethod(recipe, "getOutput");
            if (!initialized.isEmpty()) return initialized;
        }

        // 4. Standard 1.20+ RegistryAccess overload
        try {
            ItemStack result = recipe.getResultItem(registryAccess);
            if (result != null && !result.isEmpty()) return result.copy();
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-Recipe] reflection probe failed", e);
        }

        // 5. No-arg getResultItem() and alternate TACZ result accessors
        for (String methodName : FALLBACK_RESULT_METHODS) {
            ItemStack probed = callItemStackMethod(recipe, methodName);
            if (!probed.isEmpty()) return probed;
        }

        // 6. Smart field scan: skip input fields, accept NBT-bearing or output/result-named stacks
        for (Class<?> scan = clazz; scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            for (Field f : scan.getDeclaredFields()) {
                if (f.getType() != ItemStack.class) continue;
                String name = f.getName().toLowerCase(Locale.ROOT);
                if (name.contains("input") || name.contains("ingredient") || name.equals("in")) continue;
                if (Reflect.read(Reflect.getterHandle(scan, f.getName()), recipe) instanceof ItemStack stack
                        && !stack.isEmpty()
                        && (stack.hasTag() || name.contains("out") || name.contains("result"))) {
                    return stack.copy();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!(Reflect.call(Reflect.methodHandle(recipe.getClass(), "getInputs"), recipe) instanceof List<?> inputs)) {
            return null;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Object input : inputs) {
            if (input == null) return null;
            Class<?> ic = input.getClass();
            Object ing = Reflect.call(Reflect.methodHandle(ic, "getIngredient"), input);
            Object count = Reflect.call(Reflect.methodHandle(ic, "getCount"), input);
            if (!(ing instanceof Ingredient i) || !(count instanceof Number n)) return null;
            if (!i.isEmpty()) specs.add(new IngredientSpec(i, n.intValue()));
        }
        return specs.isEmpty() ? null : specs;
    }
}
