package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingRecipeHandlerBase;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.List;

/**
 * {@code ModRecipeHandler} for Create {@link SandPaperPolishingRecipe} ({@code create:sandpaper_polishing}).
 *
 * <p>Models player manual sandpaper polishing (no fictional machine!) with:</p>
 * <ul>
 *     <li>Slot 0: target item ({@link DemandRole#CONSUMED})</li>
 *     <li>Slot 1: {@code #create:sandpaper} ({@link InputConsumption#durability(long) durability(1L)})</li>
 *     <li>Pure recursive graph projection via {@code ImmutableRecipeGraphProjector.projectFixedMachineWear}</li>
 * </ul>
 * <p>Automated execution via a Deployer holding sandpaper is also supported in {@code create:deploying}
 * through {@link DeployerBatchDelegate} and {@link CreateDeployRecipeLookup}.</p>
 */
public final class SandPaperPolishingRecipeHandler extends CreateProcessingRecipeHandlerBase {

    public SandPaperPolishingRecipeHandler() {
        super(ModType.byId(CreateModIds.ID_SANDPAPER));
    }

    @Override
    public boolean canHandle(@Nonnull Recipe<?> recipe) {
        return recipe instanceof SandPaperPolishingRecipe
                && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> extractItemIngredients(ProcessingRecipe<?> recipe) {
        if (recipe.getIngredients().isEmpty()) return null;
        Ingredient target = recipe.getIngredients().get(0);
        if (target == null || target.isEmpty()) return null;
        Ingredient sandpaper = CreateDeployToolSemantics.sandPaperIngredient();
        if (sandpaper.isEmpty()) return null;
        return List.of(
                new IngredientSpec(target, 1, DemandRole.CONSUMED),
                new IngredientSpec(sandpaper, 1, InputConsumption.durability(1L)));
    }

    @Override
    public boolean blocksDirectTerminalShortcut(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(@Nonnull Recipe<?> recipe) {
        return true;
    }

    @Nullable
    @Override
    public List<RecipeNode> projectImmutableRecipes(@Nonnull Recipe<?> recipe) {
        if (!supportsDeterministicProjection(recipe)) {
            return List.of();
        }
        List<IngredientSpec> specs = getIngredients(recipe);
        ItemStack primary = getResultItem(recipe, RegistryAccess.EMPTY);
        List<ItemStack> secondaries = getSecondaryOutputs(recipe, RegistryAccess.EMPTY);
        return CreateDeployToolSemantics.projectWithWear(
                recipe,
                specs,
                primary,
                secondaries,
                CreateModIds.ID_SANDPAPER,
                CreateModIds.RECIPE_TYPE_SANDPAPER_POLISHING);
    }
}
