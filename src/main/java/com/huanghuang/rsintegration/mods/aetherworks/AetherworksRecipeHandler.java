package com.huanghuang.rsintegration.mods.aetherworks;

import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class AetherworksRecipeHandler extends AbstractRecipeHandler {
    private static final List<String> RESULT_METHODS = List.of(
            "getResult", "getOutput", "getOutputCopy", "getAssembledItem", "getResultItem");

    @Override
    public ModType modType() { return ModType.byId(ModIds.ID_AETHERWORKS_ANVIL); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        for (Class<?> type = recipe.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> iface : type.getInterfaces()) {
                if ("net.sirplop.aetherworks.recipe.IAetheriumAnvilRecipe".equals(iface.getName())) return true;
            }
        }
        return false;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (AetherworksRecipeAccess.hasNoArgMethod(recipe, "getAllResults")) {
            var results = AetherworksRecipeAccess.list(recipe, "getAllResults");
            // 原生方法每次按权重选出一项；预览不能用一次随机抽样充当保证产物。
            return results != null && results.size() == 1 && results.get(0) instanceof ItemStack stack
                    ? stack.copy() : ItemStack.EMPTY;
        }
        return AetherworksRecipeAccess.result(recipe, access, RESULT_METHODS);
    }

    @Override
    public boolean hasDeterministicPrimaryOutput(Recipe<?> recipe) {
        if (!AetherworksRecipeAccess.hasNoArgMethod(recipe, "getAllResults")) return true;
        List<?> results = AetherworksRecipeAccess.list(recipe, "getAllResults");
        return results != null && results.size() == 1
                && results.get(0) instanceof ItemStack stack && !stack.isEmpty();
    }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.ATTEMPTS;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        List<IngredientSpec> specs = new ArrayList<>();
        Ingredient displayInput = AetherworksRecipeAccess.ingredient(recipe, "getDisplayInput");
        if (displayInput != null) specs.add(new IngredientSpec(displayInput, 1));
        Ingredient addition = AetherworksRecipeAccess.ingredient(recipe, "getAddition");
        if (addition != null) specs.add(new IngredientSpec(addition, 1));
        return specs.isEmpty() ? null : specs;
    }
}
