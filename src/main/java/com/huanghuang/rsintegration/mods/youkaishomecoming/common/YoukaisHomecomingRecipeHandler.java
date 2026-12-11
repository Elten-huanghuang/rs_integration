package com.huanghuang.rsintegration.mods.youkaishomecoming.common;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.youkaishomecoming.cuisine.CuisineRecipeMaterials;
import com.huanghuang.rsintegration.mods.youkaishomecoming.ferment.FermentationRecipeOutputs;
import com.huanghuang.rsintegration.mods.youkaishomecoming.kettle.KettleRecipeSupport;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import dev.xkmc.youkaishomecoming.content.block.food.PotFoodBlock;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class YoukaisHomecomingRecipeHandler implements ModRecipeHandler {

    private static final String POT_PREFIX = "dev.xkmc.youkaishomecoming.content.pot";
    private static final String MOKA_RECIPE = POT_PREFIX + ".moka.MokaRecipe";
    private static final String STEAMING_RECIPE = POT_PREFIX + ".steamer.SteamingRecipe";
    private static final String FERMENT_RECIPE = POT_PREFIX + ".ferment.SimpleFermentationRecipe";

    @Override
    public ModType modType() { return ModType.byId("youkaishomecoming"); }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return KettleRecipeSupport.isKettleRecipe(recipe) || recipe.getClass().getName().startsWith(POT_PREFIX);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (KettleRecipeSupport.isKettleRecipe(recipe)) {
            var brewing = KettleRecipeSupport.brewing(recipe);
            return brewing == null ? ItemStack.EMPTY : brewing.result();
        }
        if (isPotCookingRecipe(recipe)) {
            ItemStack bowls = potFoodServings(recipe, access);
            if (!bowls.isEmpty()) return bowls;
        }
        // SteamingRecipe overrides deprecated 0-arg getResultItem() to return the rack icon;
        // call the compile-bound AbstractCookingRecipe.getResultItem(RegistryAccess) directly.
        if (STEAMING_RECIPE.equals(recipe.getClass().getName()) && recipe instanceof AbstractCookingRecipe cooking) {
            ItemStack out = cooking.getResultItem(access);
            return out == null ? ItemStack.EMPTY : out.copy();
        }
        if (FERMENT_RECIPE.equals(recipe.getClass().getName())) {
            int inputs = FermentationRecipeOutputs.effectiveIngredientCount(recipe);
            ItemStack output = FermentationRecipeOutputs.fromRecipe(recipe, inputs).primary();
            RsiCore.LOGGER.debug("[RSI-YHK] Ferment production: recipe={} simple={} inputs={} output={}x{}",
                    recipe.getId(), FermentationRecipeOutputs.isSimple(recipe), inputs,
                    output.isEmpty() ? "EMPTY" : output.getHoverName().getString(), output.getCount());
            return output;
        }
        return ModRecipeHandlers.probeResultItem(recipe, access);
    }

    @Nonnull
    @Override
    public List<ItemStack> getSecondaryOutputs(Recipe<?> recipe, RegistryAccess access) {
        if (!FERMENT_RECIPE.equals(recipe.getClass().getName())) return List.of();
        int inputs = FermentationRecipeOutputs.effectiveIngredientCount(recipe);
        List<ItemStack> outputs = new ArrayList<>(FermentationRecipeOutputs.fromRecipe(recipe, inputs).secondary());
        ItemStack emptyContainers = FermentationRecipeOutputs.inputFluidMaterial(recipe).emptyContainers();
        if (!emptyContainers.isEmpty()) outputs.add(emptyContainers);
        return List.copyOf(outputs);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (KettleRecipeSupport.isKettleRecipe(recipe)) {
            var brewing = KettleRecipeSupport.brewing(recipe);
            return brewing == null ? List.of() : brewing.ingredients();
        }
        String cn = recipe.getClass().getName();
        if (cn.equals(FERMENT_RECIPE)) {
            if (!(Reflect.read(Reflect.getterHandle(recipe.getClass(), "ingredients"), recipe) instanceof List<?> list)) {
                return null;
            }
            List<IngredientSpec> specs = toSpecs(list);
            var fluidMaterial = FermentationRecipeOutputs.inputFluidMaterial(recipe);
            if (!fluidMaterial.supported()) {
                RsiCore.LOGGER.warn("[RSI-YHK] Unsupported fermentation input fluid: recipe={} fluid={}",
                        recipe.getId(), fluidMaterial.fluid());
                return null;
            }
            if (fluidMaterial.requiresPlannedContainers()) {
                ItemStack holders = fluidMaterial.filledContainers();
                specs.add(new IngredientSpec(Ingredient.of(holders), holders.getCount()));
            }
            return specs.isEmpty() ? null : specs;
        }
        if (isPotCookingRecipe(recipe)) {
            if (!(Reflect.call(Reflect.methodHandle(recipe.getClass(), "getInput"), recipe) instanceof List<?> list)) {
                return null;
            }
            List<IngredientSpec> specs = toSpecs(list);
            ItemStack bowls = serveBowls(recipe);
            if (!bowls.isEmpty()) specs.add(new IngredientSpec(Ingredient.of(bowls), bowls.getCount()));
            return specs.isEmpty() ? null : specs;
        }
        if (isCuisineRecipe(recipe)) {
            List<IngredientSpec> specs = toSpecs(CuisineRecipeMaterials.collect(recipe));
            return specs.isEmpty() ? null : specs;
        }
        List<IngredientSpec> specs = toSpecs(recipe.getIngredients());
        if (cn.equals(MOKA_RECIPE)) return appendMokaContainerSpec(specs, getMokaOutputContainer(recipe));
        return specs.isEmpty() ? null : specs;
    }

    public static List<IngredientSpec> appendMokaContainerSpec(
            List<IngredientSpec> inputSpecs, ItemStack container) {
        List<IngredientSpec> specs = new ArrayList<>(inputSpecs == null ? List.of() : inputSpecs);
        if (container != null && !container.isEmpty()) {
            specs.add(new IngredientSpec(Ingredient.of(container.copyWithCount(1)), container.getCount()));
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    public static ItemStack getMokaOutputContainer(Recipe<?> recipe) {
        if (recipe == null) return ItemStack.EMPTY;
        Class<?> cls = recipe.getClass();
        if (Reflect.call(Reflect.methodHandle(cls, "getOutputContainer"), recipe)
                instanceof ItemStack stack && !stack.isEmpty()) {
            return stack.copy();
        }
        return Reflect.read(Reflect.getterHandle(cls, "container"), recipe)
                instanceof ItemStack stack && !stack.isEmpty() ? stack.copy() : ItemStack.EMPTY;
    }

    private static List<IngredientSpec> toSpecs(List<?> list) {
        List<IngredientSpec> specs = new ArrayList<>(list.size());
        for (Object obj : list) {
            if (obj instanceof Ingredient ing && !ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs;
    }

    private static boolean isPotCookingRecipe(Recipe<?> recipe) {
        return recipe.getClass().getName().startsWith(POT_PREFIX + ".cooking");
    }

    private static boolean isCuisineRecipe(Recipe<?> recipe) {
        return recipe.getClass().getName().startsWith(POT_PREFIX + ".table.recipe");
    }

    private static ItemStack potFoodServings(Recipe<?> recipe, RegistryAccess access) {
        ItemStack result = recipe.getResultItem(access);
        if (result == null || result.isEmpty()
                || !(result.getItem() instanceof BlockItem blockItem)
                || !(blockItem.getBlock() instanceof PotFoodBlock potFood)) {
            return ItemStack.EMPTY;
        }
        ItemStack servings = potFood.asBowls();
        return servings.isEmpty() ? ItemStack.EMPTY : servings.copy();
    }

    private static ItemStack serveBowls(Recipe<?> recipe) {
        ItemStack servings = potFoodServings(recipe, RegistryAccess.EMPTY);
        if (servings.isEmpty()) return ItemStack.EMPTY;
        ItemStack unit = servings.copyWithCount(1);
        if (!unit.hasCraftingRemainingItem()) return ItemStack.EMPTY;
        Item bowl = unit.getCraftingRemainingItem().getItem();
        return bowl == Items.AIR ? ItemStack.EMPTY : new ItemStack(bowl, servings.getCount());
    }
}
