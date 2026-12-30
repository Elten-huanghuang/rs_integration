package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Shared {@code ModRecipeHandler} base for Create {@link ProcessingRecipe} handlers.
 *
 * <p>Enforces RSI's structured output contract so {@code ModRecipeHandlers.tryGetSecondaryOutputs}
 * never scrapes raw {@code getRollableResults()} as guaranteed outputs, routes probabilistic
 * outputs through {@link CreateProcessingOutputSemantics}, includes fluid ingredients as
 * {@code FluidTokenItem} specs, and rejects excluded fan/display/manual-only recipes.</p>
 */
public abstract class CreateProcessingRecipeHandlerBase extends AbstractRecipeHandler {
    private final ModType modType;

    protected CreateProcessingRecipeHandlerBase(ModType modType) {
        this.modType = Objects.requireNonNull(modType, "modType");
    }

    @Nonnull
    @Override
    public ModType modType() {
        return modType;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    /**
     * Exclusions depend on recipe ID ({@code _manual_only}) and recipe-level properties
     * rather than only class name, so class-level caching must stay disabled.
     */
    @Override
    public boolean cacheByRecipeClass() {
        return false;
    }

    @Override
    public boolean hasCustomSecondaryOutputs(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean hasStructuredOutputContract(@Nonnull Recipe<?> recipe) {
        return true;
    }

    /**
     * Subclasses whose primary output is a fluid even when an item container is also returned
     * (e.g. {@code EmptyingRecipe}) override this to return {@code true}.
     */
    protected boolean fluidOutputIsPrimary(ProcessingRecipe<?> recipe) {
        return false;
    }

    /**
     * Extracts item {@link IngredientSpec}s from a {@link ProcessingRecipe}. Subclasses that need
     * special demand roles (for example {@code CATALYST} for {@code keepHeldItem} in Deploying or
     * {@code DURABILITY} for Sandpaper) override this hook.
     */
    @Nullable
    protected List<IngredientSpec> extractItemIngredients(ProcessingRecipe<?> recipe) {
        List<Ingredient> raw = recipe.getIngredients();
        List<IngredientSpec> specs = new ArrayList<>(raw.size());
        for (Ingredient ingredient : raw) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return null;
        if (!(recipe instanceof ProcessingRecipe<?> processing)) return null;

        List<IngredientSpec> itemSpecs = extractItemIngredients(processing);
        if (itemSpecs == null) return null;

        List<FluidIngredient> fluidIngredients = processing.getFluidIngredients();
        List<IngredientSpec> combined = new ArrayList<>(itemSpecs.size() + fluidIngredients.size());
        combined.addAll(itemSpecs);
        for (FluidIngredient fluidIngredient : fluidIngredients) {
            if (fluidIngredient == null || fluidIngredient == FluidIngredient.EMPTY) continue;
            IngredientSpec fluidSpec = CreateFluidIngredients.toIngredientSpec(fluidIngredient);
            if (fluidSpec == null) {
                // Fail closed: never drop a required fluid ingredient silently.
                return null;
            }
            combined.add(fluidSpec);
        }
        return combined.isEmpty() ? null : List.copyOf(combined);
    }

    @Nonnull
    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return List.of();
        if (recipe instanceof ProcessingRecipe<?> processing) {
            return CreateProcessingOutputSemantics.declareProcessingOutputs(
                    processing, fluidOutputIsPrimary(processing));
        }
        return super.getDeclaredOutputs(recipe, access);
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return ItemStack.EMPTY;
        return CreateProcessingOutputSemantics.primaryResultStack(getDeclaredOutputs(recipe, access));
    }

    @Nonnull
    @Override
    public List<ItemStack> getSecondaryOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return List.of();
        return CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(
                getDeclaredOutputs(recipe, access));
    }

    @Override
    public boolean hasFluidOutputs(@Nonnull Recipe<?> recipe) {
        if (recipe instanceof ProcessingRecipe<?> processing) {
            return processing.getFluidResults().stream().anyMatch(f -> f != null && !f.isEmpty());
        }
        return getDeclaredOutputs(recipe, RegistryAccess.EMPTY).stream()
                .anyMatch(spec -> spec.resource().kind() == IntegrationResourceKey.ResourceKind.FLUID);
    }

    @Nullable
    @Override
    public IntegrationResourceKey getPrimaryOutputResource(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return null;
        return CreateProcessingOutputSemantics.primaryOutputResource(
                getDeclaredOutputs(recipe, access));
    }

    @Override
    public long getPrimaryOutputUnits(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (CreateExclusionRules.isExcludedRecipe(recipe)) return 0L;
        return CreateProcessingOutputSemantics.primaryOutputUnits(
                getDeclaredOutputs(recipe, access));
    }

    @Override
    public boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return !CreateExclusionRules.isExcludedRecipe(recipe)
                && super.supportsDeterministicProjection(recipe);
    }

    @Nullable
    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.ACTUAL_OUTPUT;
    }

    /**
     * Enables targeted secondary-output selection in JEI/EMI when a structured Create recipe
     * contains any probabilistic output (e.g. wheat seeds from wheat milling or flint from
     * crushing gravel), while keeping deterministic primary projection intact.
     */
    @Override
    public boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        return hasRandomizedOutputs(recipe);
    }
}
