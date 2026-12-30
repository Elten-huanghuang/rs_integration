package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.foundation.recipe.ItemCopyingRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * Specialized {@code ModRecipeHandler} (priority {@link #CLAIM_PRIORITY_SPECIALIZED}, overriding
 * {@code GenericRecipeHandler}) for Create {@link ItemCopyingRecipe} ({@code create:item_copying}).
 *
 * <p>Covers all 5 Create 6.0.8 {@link ItemCopyingRecipe.SupportsItemCopying} items
 * ({@code clipboard}, {@code filter}, {@code attribute_filter}, {@code package_filter},
 * {@code schedule}), producing {@code N+1} copies with {@code "Enchantments"} stripped and
 * ALL-EMPTY {@code getRemainingItems} (source consumed with the {@code N} blanks).</p>
 */
public final class CreateItemCopyingRecipeHandler extends AbstractRecipeHandler {

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.GENERIC;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof ItemCopyingRecipe;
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
        // Dynamic CustomRecipe: concrete item, NBT, and N+1 count depend on the selected source.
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
        if (!(recipe instanceof ItemCopyingRecipe)) return List.of();
        return CreateSpecialCraftingSupport.itemCopyingTargetIngredients(targetOutput);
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
