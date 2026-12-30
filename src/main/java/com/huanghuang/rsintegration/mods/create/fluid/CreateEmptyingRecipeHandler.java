package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.fluids.transfer.EmptyingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nonnull;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 Item Drain emptying ({@link EmptyingRecipe},
 * JEI {@code create:draining}).
 *
 * <p>Declares the drained fluid as the {@code PRIMARY} output ({@code FluidTokenItem}) and the
 * optional returned container/item as a guaranteed (or probabilistic) {@code SECONDARY} output,
 * enabling bidirectional accounting in both planning and physical execution.</p>
 */
public final class CreateEmptyingRecipeHandler extends CreateProcessingRecipeHandlerBase {
    public CreateEmptyingRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_DRAIN));
    }

    /** Package-private constructor for unit tests with custom {@link ModType}. */
    CreateEmptyingRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof EmptyingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    protected boolean fluidOutputIsPrimary(ProcessingRecipe<?> recipe) {
        return true;
    }

    @Override
    public boolean supportsIntermediateProjection(@Nonnull Recipe<?> recipe) {
        if (!(recipe instanceof EmptyingRecipe emptying) || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        // Keep dynamic container recipes out of the global graph so FluidContainerCatalog is undisturbed.
        if (CreateFluidDynamicRecipeResolver.isDynamicFluidRecipeId(emptying.getId())) {
            return false;
        }
        if (!hasValidDrainFluidOutput(emptying)) {
            return false;
        }
        return supportsDeterministicProjection(recipe) && !hasRandomizedOutputs(recipe);
    }

    static boolean hasValidDrainFluidOutput(EmptyingRecipe emptying) {
        try {
            FluidStack fluid = emptying.getResultingFluid();
            return fluid != null && !fluid.isEmpty()
                    && fluid.getAmount() > 0
                    && fluid.getAmount() <= CreateFluidRecipeVerifier.DRAIN_TANK_CAPACITY;
        } catch (RuntimeException ignored) {
            return false;
        }
    }
}
