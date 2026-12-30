package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create 6.0.8 {@link SequencedAssemblyRecipe}.
 *
 * <ul>
 *     <li>Aggregates initial ingredient + all {@code loops}-scaled extra item/catalyst/durability/fluid
 *     inputs via {@link SequencedAssemblyRecipeSupport#analyze}.</li>
 *     <li>Delegates output semantics strictly to
 *     {@link CreateProcessingOutputSemantics#declareWeightedPoolOutputs(SequencedAssemblyRecipe)}
 *     (never calling {@code rollOutput()} and never misclassifying weight {@code 120.0} as 100%):
 *     100%-deterministic recipes (e.g. {@code sturdy_sheet}, {@code track}) enter the pure recursive
 *     graph; weighted probabilistic pools (e.g. {@code precision_mechanism}) use
 *     {@link TerminalMode#ACTUAL_OUTPUT} with one mutually exclusive {@code rollGroup}.</li>
 *     <li>Accepts any of the 4 participating real Create machines (Deployer, Mechanical Press, Spout,
 *     Mechanical Saw) required by the recipe's sequence as valid JEI/EMI anchor bindings.</li>
 *     <li>Never exposes internal {@code SequencedRecipe} sub-steps as standalone recipes.</li>
 * </ul>
 */
public final class SequencedAssemblyRecipeHandler extends AbstractRecipeHandler {
    @Nullable
    private final Item testFluidTokenOverride;

    public SequencedAssemblyRecipeHandler() {
        this(null);
    }

    /** Package-private constructor allowing headless unit tests to supply a fluid token item. */
    SequencedAssemblyRecipeHandler(@Nullable Item testFluidTokenOverride) {
        this.testFluidTokenOverride = testFluidTokenOverride;
    }

    @Nonnull
    @Override
    public ModType modType() {
        return ModType.byId(CreateModIds.ID_SEQUENCED_ASSEMBLY);
    }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_SPECIALIZED;
    }

    @Override
    public boolean cacheByRecipeClass() {
        return false;
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof SequencedAssemblyRecipe
                && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Override
    public boolean hasCustomSecondaryOutputs(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean hasStructuredOutputContract(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean isCompatibleBinding(@Nonnull Recipe<?> recipe, @Nullable String blockKey) {
        if (blockKey == null || blockKey.isBlank()) return false;
        if (SequencedAssemblyMachineSupport.isSequencedAssemblyBlockKey(blockKey)) {
            return true;
        }
        AssemblyStepKind kind = SequencedAssemblyMachineSupport.stepKindFromBlockKey(blockKey);
        if (kind == null) return false;
        if (!(recipe instanceof SequencedAssemblyRecipe seq)) return true;
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq, testFluidTokenOverride);
        if (analyzed == null) return false;
        return analyzed.requiredKinds().contains(kind);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        if (!canHandle(recipe)) return null;
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(
                (SequencedAssemblyRecipe) recipe, testFluidTokenOverride);
        return analyzed == null ? null : analyzed.aggregatedInputs();
    }

    @Nonnull
    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return List.of();
        return CreateProcessingOutputSemantics.declareWeightedPoolOutputs((SequencedAssemblyRecipe) recipe);
    }

    @Nonnull
    @Override
    public ItemStack getResultItem(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return ItemStack.EMPTY;
        return CreateProcessingOutputSemantics.primaryResultStack(getDeclaredOutputs(recipe, access));
    }

    @Nonnull
    @Override
    public List<ItemStack> getSecondaryOutputs(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return List.of();
        return CreateProcessingOutputSemantics.guaranteedSecondaryOutputs(
                getDeclaredOutputs(recipe, access));
    }

    @Nullable
    @Override
    public IntegrationResourceKey getPrimaryOutputResource(
            @Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return null;
        return CreateProcessingOutputSemantics.primaryOutputResource(
                getDeclaredOutputs(recipe, access));
    }

    @Override
    public long getPrimaryOutputUnits(@Nonnull Recipe<?> recipe, @Nonnull RegistryAccess access) {
        if (!canHandle(recipe)) return 0L;
        return CreateProcessingOutputSemantics.primaryOutputUnits(
                getDeclaredOutputs(recipe, access));
    }

    @Override
    public boolean supportsDeterministicProjection(@Nonnull Recipe<?> recipe) {
        return canHandle(recipe) && super.supportsDeterministicProjection(recipe);
    }

    @Nullable
    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.ACTUAL_OUTPUT;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        return hasRandomizedOutputs(recipe);
    }
}
