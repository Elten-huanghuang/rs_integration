package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for real Create {@link ManualApplicationRecipe} ({@code create:item_application}).
 *
 * <p>Clearly separates the two entry classes appearing in Create's {@code create:item_application} JEI category:</p>
 * <ul>
 *     <li>{@code LogStrippingFakeRecipes} ({@code *_via_vanilla_stripping}) and other display-only entries:
 *         explicitly rejected so NO fake execution entry is ever exposed.</li>
 *     <li>Real {@link ManualApplicationRecipe} (such as Andesite/Brass/Copper/Railway Casings, including
 *         {@code _manual_only} recipes): handled cleanly with structured output contracts. Automatable
 *         recipes automatically prefer a bound Deployer+Depot when available and fall back to real manual
 *         application; {@code _manual_only} recipes always use real manual application and never automate
 *         on a Deployer.</li>
 * </ul>
 */
public final class ManualApplicationRecipeHandler extends AbstractRecipeHandler {

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.byId(CreateModIds.ID_ITEM_APPLICATION);
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return isRealManualApplicationRecipe(recipe);
    }

    /**
     * Returns {@code true} for real {@link ManualApplicationRecipe} entries (including {@code _manual_only})
     * and {@code false} for {@code LogStrippingFakeRecipes}, display-only recipes, and fan recipes.
     */
    public static boolean isRealManualApplicationRecipe(@Nullable Recipe<?> recipe) {
        if (!(recipe instanceof ManualApplicationRecipe)) return false;
        if (CreateExclusionRules.isExcludedFanRecipe(recipe)) return false;
        if (CreateExclusionRules.isDisplayOnlyRecipe(recipe)) return false;
        return !CreateExclusionRules.isLogStrippingFakeRecipe(recipe);
    }

    /** Returns {@code true} iff this manual application recipe may also be automated by a Deployer. */
    public static boolean allowsDeployerAutomation(@Nullable Recipe<?> recipe) {
        return isRealManualApplicationRecipe(recipe)
                && !CreateExclusionRules.isIgnoredInAutomation(recipe);
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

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

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!isRealManualApplicationRecipe(recipe)) return null;
        ManualApplicationRecipe manual = (ManualApplicationRecipe) recipe;
        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(manual);
        if (inputs == null) return null;
        IngredientSpec baseSpec = new IngredientSpec(inputs.base(), 1, DemandRole.CONSUMED);
        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.isEmpty()) return null;
        return List.of(baseSpec, heldSpec);
    }

    @Nonnull
    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isRealManualApplicationRecipe(recipe)) return List.of();
        ManualApplicationRecipe manual = (ManualApplicationRecipe) recipe;
        return CreateProcessingOutputSemantics.declareProcessingOutputs(manual, false);
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isRealManualApplicationRecipe(recipe)) return ItemStack.EMPTY;
        return CreateProcessingOutputSemantics.primaryResultStack(getDeclaredOutputs(recipe, access));
    }

    @Nonnull
    @Override
    public List<ItemStack> getSecondaryOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isRealManualApplicationRecipe(recipe)) return List.of();
        return CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(
                getDeclaredOutputs(recipe, access));
    }

    @Nullable
    @Override
    public IntegrationResourceKey getPrimaryOutputResource(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isRealManualApplicationRecipe(recipe)) return null;
        return CreateProcessingOutputSemantics.primaryOutputResource(getDeclaredOutputs(recipe, access));
    }

    @Override
    public long getPrimaryOutputUnits(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!isRealManualApplicationRecipe(recipe)) return 0L;
        return CreateProcessingOutputSemantics.primaryOutputUnits(getDeclaredOutputs(recipe, access));
    }

    @Override
    public boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return isRealManualApplicationRecipe(recipe) && super.supportsDeterministicProjection(recipe);
    }

    @Nullable
    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.ACTUAL_OUTPUT;
    }

    @Override
    public boolean blocksDirectTerminalShortcut(@Nonnull Recipe<?> recipe) {
        List<IngredientSpec> specs = getIngredients(recipe);
        return CreateDeployToolSemantics.containsDurabilitySpec(specs) || hasRandomizedOutputs(recipe);
    }

    @Override
    public boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        if (hasRandomizedOutputs(recipe)) return true;
        List<IngredientSpec> specs = getIngredients(recipe);
        return CreateDeployToolSemantics.containsDurabilitySpec(specs);
    }

    @Nullable
    @Override
    public List<RecipeNode> projectImmutableRecipes(@Nonnull Recipe<?> recipe) {
        if (!isRealManualApplicationRecipe(recipe)) return List.of();
        List<IngredientSpec> specs = getIngredients(recipe);
        if (!CreateDeployToolSemantics.containsDurabilitySpec(specs)) {
            return null;
        }
        if (!supportsDeterministicProjection(recipe)) {
            return List.of();
        }
        ItemStack primary = getResultItem(recipe, RegistryAccess.EMPTY);
        List<ItemStack> secondaries = getSecondaryOutputs(recipe, RegistryAccess.EMPTY);
        return CreateDeployToolSemantics.projectWithWear(
                recipe,
                specs,
                primary,
                secondaries,
                CreateModIds.ID_ITEM_APPLICATION,
                CreateModIds.RECIPE_TYPE_ITEM_APPLICATION);
    }
}
