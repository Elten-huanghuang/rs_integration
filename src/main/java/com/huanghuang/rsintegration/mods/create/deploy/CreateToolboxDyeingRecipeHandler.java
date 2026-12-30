package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.equipment.toolbox.ToolboxDyeingRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * Specialized {@code ModRecipeHandler} (priority {@link #CLAIM_PRIORITY_SPECIALIZED}, overriding
 * {@code GenericRecipeHandler}) for Create {@link ToolboxDyeingRecipe} ({@code create:toolbox_dyeing}).
 *
 * <p>Because {@link ToolboxDyeingRecipe} extends {@code CustomRecipe}, its {@code getIngredients()}
 * and {@code getResultItem()} are empty; RSI's default {@code GenericRecipeHandler} cannot resolve
 * target ingredients or preserve deep-copied toolbox NBT. This handler integrates with
 * {@code DynamicTargetRecipeProvider} and {@code TargetedCraftExecution} while keeping the recipe
 * out of the static global index to avoid color-cycle loops.</p>
 */
public final class CreateToolboxDyeingRecipeHandler extends AbstractRecipeHandler {

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.GENERIC;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof ToolboxDyeingRecipe;
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_SPECIALIZED;
    }

    @Override
    public boolean cacheByRecipeClass() {
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        // Dynamic CustomRecipe: concrete color and deep-copied NBT depend on the selected target.
        return ItemStack.EMPTY;
    }

    @Nonnull
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return List.of();
    }

    @Nonnull
    @Override
    public List<IngredientSpec> getTargetIngredients(
            @Nonnull Recipe<?> recipe, @Nullable ItemStack targetOutput) {
        if (!(recipe instanceof ToolboxDyeingRecipe)) return List.of();
        return CreateSpecialCraftingSupport.toolboxDyeingTargetIngredients(targetOutput);
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Nullable
    @Override
    public Integer getPrimaryOutputNbtSourceInput(@Nonnull Recipe<?> recipe) {
        return 0;
    }

    @Override
    public boolean indexPrimaryOutput(@Nonnull Recipe<?> recipe) {
        return false;
    }
}
