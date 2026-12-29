package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link MixingRecipe} (both JSON
 * {@code create:mixing} recipes and dynamic {@code create:automatic_brewing}
 * {@code PotionMixingRecipes.ALL} entries).
 *
 * <p>Strictly rejects standalone {@code AllRecipeTypes.BASIN} base/wrapper recipes and
 * excluded fan/manual-only entries. Deterministic mixing recipes (e.g. copper + zinc +
 * HEATED -&gt; 2 brass ingots, or 1000 mB fluid brewing) cleanly project into RSI's
 * recursive {@code ImmutableRecipeGraph}; probabilistic outputs stay isolated under
 * {@code CreateProcessingOutputSemantics}.</p>
 */
public final class CreateMixingRecipeHandler extends CreateProcessingRecipeHandlerBase {
    @Nullable
    private final Item testFluidTokenItem;

    public CreateMixingRecipeHandler() {
        this(ModType.byId(CreateModIds.ID_MIXER), null);
    }

    CreateMixingRecipeHandler(ModType modType, @Nullable Item testFluidTokenItem) {
        super(modType);
        this.testFluidTokenItem = testFluidTokenItem;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        if (CreateBasinRecipes.isStandaloneBasinBaseRecipe(recipe)) return false;
        return CreateBasinRecipes.isMixingRecipe(recipe);
    }

    @Override
    public boolean isCompatibleBinding(@Nonnull Recipe<?> recipe, @Nullable String blockKey) {
        return blockKey != null && blockKey.contains(CreateModIds.ID_MIXER);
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
