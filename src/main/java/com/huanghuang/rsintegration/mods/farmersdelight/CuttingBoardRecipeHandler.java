package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;
import java.util.LinkedHashMap;

/** 切割板专属配方语义，确保预览和执行都使用切割板机器类型。 */
public final class CuttingBoardRecipeHandler extends AbstractRecipeHandler {
    private final FarmersDelightRecipeHandler semantics = new FarmersDelightRecipeHandler();

    @Override
    public ModType modType() {
        return ModType.byId(ModIds.ID_FD_CUTTING_BOARD);
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return FarmersDelightRecipeHandler.isCuttingBoardRecipe(recipe);
    }

    @Override
    public boolean preferHandlerIngredients() {
        return true;
    }

    @Override
    public boolean blocksDirectTerminalShortcut(Recipe<?> recipe) {
        return true;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        return semantics.getResultItem(recipe, access);
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        return semantics.getIngredients(recipe);
    }

    @Override
    public List<ItemStack> getSecondaryOutputs(Recipe<?> recipe, RegistryAccess access) {
        return semantics.getSecondaryOutputs(recipe, access);
    }

    @Override
    public List<RecipeOutputSpec> getDeclaredOutputs(Recipe<?> recipe, RegistryAccess access) {
        return FarmersDelightRecipeHandler.cuttingBoardDeclaredOutputs(recipe);
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return true;
    }

    @Override
    public TerminalMode terminalMode(Recipe<?> recipe) {
        return hasDeterministicPrimaryOutput(recipe) ? null : TerminalMode.ACTUAL_OUTPUT;
    }

    @Override
    public boolean usesFrozenTerminalPrefix(Recipe<?> recipe) {
        // 先按批量和剩余耐久预留工具，切割节点负责实际磨损及返还。
        return true;
    }

    @Override
    public List<RecipeNode> projectImmutableRecipes(Recipe<?> recipe) {
        if (!supportsDeterministicProjection(recipe)) return List.of();
        var specs = getIngredients(recipe);
        if (specs == null || specs.size() != 2) return List.of();
        var input = ImmutableRecipeGraphProjector.projectIngredient(specs.get(0));
        var wear = ImmutableRecipeGraphProjector.projectFixedMachineWear(specs.get(1));
        var output = getResultItem(recipe, RegistryAccess.EMPTY);
        if (input == null || wear == null || output.isEmpty()) return List.of();
        var primary = ImmutableRecipeGraphProjector.material(output, true);
        var guaranteed = new LinkedHashMap<MaterialRef, Long>();
        guaranteed.put(primary, (long) output.getCount());
        for (var byproduct : getSecondaryOutputs(recipe, RegistryAccess.EMPTY)) {
            guaranteed.merge(ImmutableRecipeGraphProjector.material(byproduct, true),
                    (long) byproduct.getCount(), Math::addExact);
        }
        return List.of(new RecipeNode(recipe.getId(), primary, guaranteed.get(primary), List.of(input, wear),
                ModIds.ID_FD_CUTTING_BOARD, ResourceLocation.parse("farmersdelight:cutting"),
                List.of(), false, false, guaranteed));
    }

    @Override
    public List<ScaledIngredientSpec> getRecursiveScaledIngredients(
            Recipe<?> recipe, @Nullable List<ScaledIngredientSpec> ingredients) {
        return semantics.getRecursiveScaledIngredients(recipe, ingredients);
    }
}
