package com.huanghuang.rsintegration.mods.touhoulittlemaid;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.common.SimpleModRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class TlmAltarRecipeHandler extends SimpleModRecipeHandler {

    private static final String[] RESULT_METHODS = {
            "getResult", "getOutput", "getOutputCopy", "getAssembledItem", "getResultItem"
    };

    static {
        registerRecipePrefixes(TlmAltarRecipeHandler.class, "com.github.tartaricacid.touhoulittlemaid.");
    }

    public TlmAltarRecipeHandler() {
        super(ModType.byId("touhou_little_maid"));
    }

    @Override public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) { return hasRuntimeDependentPrimaryNbt(recipe); }
    @Override public boolean hasStructuredOutputContract(Recipe<?> recipe) { return hasRuntimeDependentPrimaryNbt(recipe); }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return getResultItem(recipe, RegistryAccess.EMPTY).isEmpty() ? TerminalMode.SIDE_EFFECT : null;
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        // 原生祭坛按谓词挑实物，把整段或子标签交给实体加载；没有固定输入槽的整份标签继承。
        return Reflect.read(Reflect.getterHandle(recipe.getClass(), "copyInput"), recipe) instanceof Ingredient ing
                && !ing.isEmpty();
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        Class<?> cls = recipe.getClass();
        for (String name : RESULT_METHODS) {
            Object r = Reflect.callWithArgs(Reflect.methodHandle(cls, name, RegistryAccess.class), recipe, access);
            if (r instanceof ItemStack s && !s.isEmpty()) return s;
            r = Reflect.call(Reflect.methodHandle(cls, name), recipe);
            if (r instanceof ItemStack s && !s.isEmpty()) return s;
        }
        return tryGetOutputField(recipe);
    }

    /** Scan fields for an ItemStack that looks like a recipe output. */
    private static ItemStack tryGetOutputField(Recipe<?> recipe) {
        for (Class<?> scan = recipe.getClass(); scan != null && scan != Object.class; scan = scan.getSuperclass()) {
            for (Field f : scan.getDeclaredFields()) {
                if (!ItemStack.class.isAssignableFrom(f.getType())) continue;
                String fn = f.getName().toLowerCase(Locale.ROOT);
                if (!fn.contains("output") && !fn.contains("result") && !fn.contains("assembled")) continue;
                if (Reflect.read(Reflect.getterHandle(scan, f.getName()), recipe) instanceof ItemStack s && !s.isEmpty()) {
                    return s.copy();
                }
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : recipe.getIngredients()) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }
}
