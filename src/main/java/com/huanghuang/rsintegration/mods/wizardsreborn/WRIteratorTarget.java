package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

final class WRIteratorTarget {
    private static final ResourceLocation TYPE = new ResourceLocation("wizards_reborn", "arcane_iterator");

    private WRIteratorTarget() {}

    static void register() {
        DynamicTargetRecipeProvider.register(recipe -> recipe.getClass().getName().endsWith("ArcaneIteratorRecipe")
                        && WRRecipeHandler.firstIteratorLevel(recipe) > 0,
                (recipe, output, level, base) -> WRIteratorTarget.freeze(recipe, output, level),
                (recipe, registries, shown, carried) -> displayVariants(recipe));
    }

    private static List<DynamicTargetRecipeProvider.Variant> displayVariants(Recipe<?> recipe) {
        int first = WRRecipeHandler.firstIteratorLevel(recipe);
        int max = WRRecipeHandler.maximumIteratorLevel(recipe);
        if (max > 64) throw new DynamicTargetRecipeProvider.FreezeLimit();
        var variants = new ArrayList<DynamicTargetRecipeProvider.Variant>();
        for (int level = first; level > 0 && level <= max; level++) {
            variants.add(new DynamicTargetRecipeProvider.Variant(WRRecipeHandler.buildEnchantedBookOutput(recipe, level)));
        }
        return List.copyOf(variants);
    }

    @Nullable
    static DynamicTargetRecipeProvider.Target freeze(
            Recipe<?> recipe, @Nullable ItemStack clicked, @Nullable ServerLevel level) {
        return freeze(recipe, clicked, level != null);
    }

    @Nullable
    static DynamicTargetRecipeProvider.Target freeze(Recipe<?> recipe, @Nullable ItemStack clicked, boolean expand) {
        int first = WRRecipeHandler.firstIteratorLevel(recipe);
        ItemStack output = clicked == null || clicked.isEmpty()
                ? WRRecipeHandler.buildEnchantedBookOutput(recipe, first) : clicked;
        int last = WRRecipeHandler.exactTargetLevel(recipe, output);
        if (first < 1 || last < first) return null;
        var specs = new WRRecipeHandler().getIngredients(recipe);
        if (specs == null || specs.isEmpty()) return null;

        var budget = new DynamicTargetRecipeProvider.CaptureBudget();
        List<RecipeNode> candidates = new ArrayList<>();
        for (int tier = expand ? first : last; tier <= last; tier++) {
            budget.checkpoint();
            List<IngredientSpec> inputs = new ArrayList<>(specs);
            Ingredient center = center(recipe, tier);
            if (center.isEmpty()) return null;
            var original = specs.get(0);
            inputs.set(0, new IngredientSpec(center, original.count(), original.consumption()));
            if (tier == last) return new DynamicTargetRecipeProvider.Target(output, inputs, candidates);
            var node = ImmutableRecipeGraphProjector.projectRecipe(recipe,
                    WRRecipeHandler.buildEnchantedBookOutput(recipe, tier), inputs, ModIds.WIZARDS_REBORN, TYPE);
            if (node == null) return null;
            candidates.add(node.withBoundExecutionOutput());
        }
        return null;
    }

    static Ingredient center(Recipe<?> recipe, int targetLevel) {
        int first = WRRecipeHandler.firstIteratorLevel(recipe);
        if (first < 1 || targetLevel < first) return Ingredient.EMPTY;
        ItemStack input = targetLevel == first ? new ItemStack(Items.BOOK)
                : WRRecipeHandler.buildEnchantedBookOutput(recipe, targetLevel - 1);
        return input.isEmpty() ? Ingredient.EMPTY : StrictNBTIngredient.of(input);
    }
}
