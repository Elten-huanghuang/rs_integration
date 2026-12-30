package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 Spout filling ({@link FillingRecipe},
 * JEI {@code create:spout_filling}).
 *
 * <p>Static deterministic {@code FillingRecipe}s within the Spout's 1000 mB tank limit opt into
 * intermediate recursive projection via {@link #supportsIntermediateProjection(Recipe)}, while
 * dynamic JEI container recipes ({@code create:fill_*_with_*}) remain on-demand so RSI's
 * {@code FluidContainerCatalog} continues handling vanilla bucket/bottle virtual conversions
 * without duplication.</p>
 */
public final class CreateFillingRecipeHandler extends CreateProcessingRecipeHandlerBase {
    public CreateFillingRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_SPOUT));
    }

    /** Package-private constructor for unit tests with custom {@link ModType}. */
    CreateFillingRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof FillingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean supportsIntermediateProjection(@Nonnull Recipe<?> recipe) {
        if (!(recipe instanceof FillingRecipe filling) || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        // Keep dynamic container recipes out of the global graph so FluidContainerCatalog is undisturbed.
        if (CreateFluidDynamicRecipeResolver.isDynamicFluidRecipeId(filling.getId())) {
            return false;
        }
        if (!hasValidSpoutFluidRequirement(filling)) {
            return false;
        }
        return supportsDeterministicProjection(recipe) && !hasRandomizedOutputs(recipe);
    }

    /** Package-private test overload allowing an explicit fluid token item. */
    @Nullable
    List<IngredientSpec> getIngredientsWithToken(Recipe<?> recipe, @Nullable Item fluidTokenItem) {
        if (!(recipe instanceof FillingRecipe filling) || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return null;
        }
        List<IngredientSpec> items = extractItemIngredients(filling);
        if (items == null || items.isEmpty()) return null;

        List<FluidIngredient> fluids = filling.getFluidIngredients();
        if (fluids == null || fluids.isEmpty()) return null;

        List<IngredientSpec> combined = new ArrayList<>(items.size() + fluids.size());
        combined.addAll(items);
        for (FluidIngredient fi : fluids) {
            if (fi == null || fi == FluidIngredient.EMPTY) continue;
            IngredientSpec spec = CreateFluidIngredients.toIngredientSpec(fi, fluidTokenItem);
            if (spec == null) return null;
            combined.add(spec);
        }
        return combined.size() > items.size() ? List.copyOf(combined) : null;
    }

    static boolean hasValidSpoutFluidRequirement(FillingRecipe filling) {
        try {
            FluidIngredient fluid = filling.getRequiredFluid();
            if (fluid == null || fluid == FluidIngredient.EMPTY) return false;
            int amount = fluid.getRequiredAmount();
            return amount > 0 && amount <= CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY;
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
