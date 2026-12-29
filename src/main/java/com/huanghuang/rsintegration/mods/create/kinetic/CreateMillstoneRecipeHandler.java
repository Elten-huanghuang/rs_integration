package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link MillingRecipe} ({@code create:milling}).
 *
 * <p>Preserves full structured output semantics via {@link CreateProcessingRecipeHandlerBase}:
 * guaranteed primary outputs enter deterministic supply while independent probabilistic
 * byproducts and same-item bonus rolls (such as wheat milling's {@code 1x flour 100% +
 * 2x flour 25% + 1x seeds 25%}) stay strictly non-supply and targetable.</p>
 */
public final class CreateMillstoneRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public CreateMillstoneRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_MILLSTONE));
    }

    CreateMillstoneRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof MillingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe);
    }
}
