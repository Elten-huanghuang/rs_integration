package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link CrushingRecipe} ({@code create:crushing}).
 *
 * <p>{@code MillingRecipe} fallback on crushing wheels is wired via {@code RecipeAliasHooks}
 * in {@link CreateCrushingWheelSupport} so {@code CreateMillstoneRecipeHandler} remains the
 * unambiguous owner of {@code MillingRecipe} while crushing wheels execute both
 * {@code CrushingRecipe} and unshadowed {@code MillingRecipe} fallbacks.</p>
 */
public final class CreateCrushingRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public CreateCrushingRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_CRUSHING_WHEEL));
    }

    CreateCrushingRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof CrushingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe);
    }
}
