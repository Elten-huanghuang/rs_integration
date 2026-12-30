package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link CompactingRecipe}
 * ({@code create:compacting} / JEI {@code create:packing}).
 *
 * <p>Strictly excludes standalone {@code AllRecipeTypes.BASIN} base wrappers and
 * excluded recipes. Supports item + fluid inputs, multi-output/probabilistic drops,
 * and heat-gated compacting recipes.</p>
 */
public final class CreateCompactingRecipeHandler extends CreateProcessingRecipeHandlerBase {
    @Nullable
    private final Item testFluidTokenItem;

    public CreateCompactingRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_COMPACTING), null);
    }

    CreateCompactingRecipeHandler(ModType modType, @Nullable Item testFluidTokenItem) {
        super(modType);
        this.testFluidTokenItem = testFluidTokenItem;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        if (CreateBasinRecipes.isStandaloneBasinBaseRecipe(recipe)) return false;
        return CreateBasinRecipes.isCompactingRecipe(recipe);
    }

    @Override
    public boolean isCompatibleBinding(@Nonnull Recipe<?> recipe, @Nullable String blockKey) {
        return blockKey != null
                && (blockKey.contains(CreateModIds.ID_COMPACTING)
                        || blockKey.contains(CreateModIds.ID_PRESS));
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!canHandle(recipe)) return null;
        if (testFluidTokenItem != null) {
            return CreateBasinRecipes.ingredientSpecsFor(recipe, testFluidTokenItem);
        }
        return super.getIngredients(recipe);
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return ItemStack.EMPTY;
        if (testFluidTokenItem != null) {
            return CreateProcessingOutputSemantics.primaryResultStack(
                    getDeclaredOutputs(recipe, access), testFluidTokenItem);
        }
        return super.getResultItem(recipe, access);
    }

    @Override
    public boolean supportsBackgroundPlanning(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe) && super.supportsBackgroundPlanning(recipe);
    }

    @Override
    public boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe)
                && !CreateExclusionRules.isExcludedRecipe(recipe)
                && CreateBasinRecipes.validateRecipeFluidBounds(recipe)
                && super.supportsDeterministicProjection(recipe);
    }
}
