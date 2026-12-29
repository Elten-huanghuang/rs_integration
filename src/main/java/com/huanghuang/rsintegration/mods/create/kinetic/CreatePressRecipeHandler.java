package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 single-item {@link PressingRecipe} ({@code create:pressing}).
 *
 * <p>Strictly handles standalone {@link PressingRecipe} executed over a single-item base
 * (such as a {@code DepotBlockEntity}); basin compacting ({@code CompactingRecipe} /
 * {@code automatic_packing}) is owned by {@code mods.create.basin}.</p>
 */
public final class CreatePressRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public CreatePressRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_PRESS));
    }

    CreatePressRecipeHandler(ModType modType) {
        super(modType);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof PressingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe);
    }
}
