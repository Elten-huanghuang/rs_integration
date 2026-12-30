package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link CuttingRecipe} ({@code create:sawing}).
 *
 * <p>{@code StonecutterRecipe} ({@code create:block_cutting}) intentionally stays owned by
 * {@code VanillaMachineRecipeHandler} so vanilla stonecutters keep working unaffected; the
 * Mechanical Saw attaches to {@code StonecutterRecipe} via {@code RecipeAliasHooks} in
 * {@link CreateSawSupport} while respecting {@code CRecipes.allowStonecuttingOnSaw}.</p>
 */
public final class CreateSawRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public CreateSawRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_SAW));
    }

    CreateSawRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof CuttingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe);
    }
}
