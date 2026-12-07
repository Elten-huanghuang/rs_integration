package com.huanghuang.rsintegration.mods.farmersdelight;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FarmersDelightRecipeHandlerTest extends BootstrapTest {

    @Test
    void cookingPotContainerIsAPlannedMaterialAfterOrdinaryInputs() {
        List<IngredientSpec> inputs = List.of(
                new IngredientSpec(Ingredient.of(Items.CARROT), 1));

        List<IngredientSpec> specs = FarmersDelightRecipeHandler.appendOutputContainerSpec(
                inputs, new ItemStack(Items.BOWL));

        assertEquals(2, specs.size());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.CARROT)));
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.BOWL)));
        assertEquals(1, specs.get(1).count());
    }

    @Test
    void recipeWithoutContainerKeepsOnlyOrdinaryInputs() {
        List<IngredientSpec> inputs = List.of(
                new IngredientSpec(Ingredient.of(Items.CARROT), 1));

        assertEquals(inputs, FarmersDelightRecipeHandler.appendOutputContainerSpec(
                inputs, ItemStack.EMPTY));
    }

    @Test
    void multiServingCookingRecipePlansOneContainerPerResult() {
        ItemStack container = FarmersDelightRecipeHandler.withResultCount(
                new ItemStack(Items.GLASS_BOTTLE), new ItemStack(Items.HONEY_BOTTLE, 2));
        List<IngredientSpec> specs = FarmersDelightRecipeHandler.appendOutputContainerSpec(
                List.of(new IngredientSpec(Ingredient.of(Items.SUGAR), 1)), container);

        assertEquals(2, container.getCount());
        assertEquals(2, specs.get(1).count());
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.GLASS_BOTTLE)));
    }

    @Test
    void cuttingBoardTreatsInputAsConsumedAndToolAsDurabilityState() {
        List<IngredientSpec> specs = FarmersDelightRecipeHandler.cuttingBoardIngredients(
                Ingredient.of(Items.CARROT), Ingredient.of(Items.IRON_SWORD));

        assertEquals(2, specs.size());
        assertEquals(DemandRole.CONSUMED, specs.get(0).role());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.CARROT)));
        assertEquals(DemandRole.DURABILITY, specs.get(1).role());
        assertTrue(specs.get(1).ingredient().test(new ItemStack(Items.IRON_SWORD)));
    }

    @Test
    void cuttingBoardToolEntersRecursiveMaterialGraph() {
        List<IngredientSpec> specs = FarmersDelightRecipeHandler.cuttingBoardIngredients(
                Ingredient.of(Items.STONE), Ingredient.of(Items.DIAMOND_PICKAXE));

        List<IngredientSpec> graphSpecs =
                FarmersDelightRecipeHandler.cuttingBoardGraphIngredients(specs);

        assertEquals(2, graphSpecs.size());
        assertEquals(DemandRole.CONSUMED, graphSpecs.get(0).role());
        assertTrue(graphSpecs.get(0).ingredient().test(new ItemStack(Items.STONE)));
        assertEquals(DemandRole.DURABILITY, graphSpecs.get(1).role());
        assertTrue(graphSpecs.get(1).ingredient().test(new ItemStack(Items.DIAMOND_PICKAXE)));
    }

    @Test
    void cuttingBoardBatchSizeRetainsTheRecursiveToolDemand() {
        List<IngredientSpec> scaled = List.of(
                new IngredientSpec(Ingredient.of(Items.STONE), 12, DemandRole.CONSUMED),
                new IngredientSpec(Ingredient.of(Items.IRON_SWORD), 1, DemandRole.DURABILITY));

        List<IngredientSpec> graphSpecs =
                FarmersDelightRecipeHandler.cuttingBoardGraphIngredients(scaled);

        assertEquals(2, graphSpecs.size());
        assertEquals(12, graphSpecs.get(0).count());
        assertEquals(DemandRole.DURABILITY, graphSpecs.get(1).role());
        assertTrue(graphSpecs.get(1).ingredient().test(new ItemStack(Items.IRON_SWORD)));
    }

    @Test
    void doughRecipeIsClaimedAsWorkbenchCraft() throws Exception {
        Recipe<?> dough = newDoughRecipe();

        assertTrue(FarmersDelightRecipeHandler.isDoughRecipe(dough));
        assertTrue(new FarmersDelightRecipeHandler().canHandle(dough));

        List<IngredientSpec> specs = FarmersDelightRecipeHandler.doughMaterials();

        assertEquals(2, specs.size());
        assertEquals(1, specs.get(0).count());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.WHEAT)));
        assertEquals(DemandRole.CONSUMED, specs.get(0).role());
        assertEquals(1, specs.get(1).count());
        assertEquals(DemandRole.CATALYST, specs.get(1).role());
        assertEquals("forge:buckets/water", specs.get(1).ingredient().toJson()
                .getAsJsonObject().get("tag").getAsString());
        assertFalse(specs.get(1).ingredient().test(new ItemStack(Items.WHEAT)));
    }

    @Test
    void doughRecipeProvidesItsOwnIngredientsThroughHandlerContract() throws Exception {
        Recipe<?> dough = newDoughRecipe();

        List<IngredientSpec> specs = new FarmersDelightRecipeHandler()
                .getIngredients(dough);

        assertEquals(2, specs.size());
        assertTrue(specs.get(0).ingredient().test(new ItemStack(Items.WHEAT)));
        assertEquals(DemandRole.CATALYST, specs.get(1).role());
    }

    private static Recipe<?> newDoughRecipe() throws Exception {
        Class<?> type = Class.forName(
                "vectorwing.farmersdelight.common.crafting.DoughRecipe");
        Constructor<?> constructor = type.getConstructor(
                ResourceLocation.class, CraftingBookCategory.class);
        return (Recipe<?>) constructor.newInstance(
                new ResourceLocation("farmersdelight", "wheat_dough_from_water"),
                CraftingBookCategory.MISC);
    }
}
