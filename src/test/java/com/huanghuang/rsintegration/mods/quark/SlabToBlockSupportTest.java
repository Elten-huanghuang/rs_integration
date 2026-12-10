package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.ShapedRecipe;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SlabToBlockSupportTest extends BootstrapTest {

    @Test
    void standardThreeBlockRecipesMapEverySlabBackToItsBlock() {
        Map<Item, Item> mapping = SlabToBlockSupport.scan(List.of(
                slabRecipe("oak_slab", Items.OAK_SLAB, Items.OAK_PLANKS),
                slabRecipe("cobblestone_slab", Items.COBBLESTONE_SLAB,
                        Items.COBBLESTONE),
                slabRecipe("polished_diorite_slab", Items.POLISHED_DIORITE_SLAB,
                        Items.POLISHED_DIORITE)));

        assertEquals(3, mapping.size());
        assertEquals(Items.OAK_PLANKS, mapping.get(Items.OAK_SLAB));
        assertEquals(Items.COBBLESTONE, mapping.get(Items.COBBLESTONE_SLAB));
        assertEquals(Items.POLISHED_DIORITE,
                mapping.get(Items.POLISHED_DIORITE_SLAB));
    }

    @Test
    void nonStandardShapeCountOrMixedIngredientsAreIgnored() {
        ShapedRecipe wrongCount = recipe("wrong_count", 3, 1,
                new ItemStack(Items.OAK_SLAB, 3),
                List.of(Items.OAK_PLANKS, Items.OAK_PLANKS, Items.OAK_PLANKS));
        ShapedRecipe mixed = recipe("mixed", 3, 1,
                new ItemStack(Items.OAK_SLAB, 6),
                List.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS, Items.OAK_PLANKS));
        // 1×3 竖排不是原版台阶配方；必须显式覆盖，避免退回旧实现。
        ShapedRecipe vertical = recipe("vertical", 1, 3,
                new ItemStack(Items.OAK_SLAB, 6),
                List.of(Items.OAK_PLANKS, Items.OAK_PLANKS, Items.OAK_PLANKS));
        ShapedRecipe twoByTwo = recipe("two_by_two", 2, 2,
                new ItemStack(Items.OAK_SLAB, 6),
                List.of(Items.OAK_PLANKS, Items.OAK_PLANKS,
                        Items.OAK_PLANKS, Items.OAK_PLANKS));
        ShapedRecipe nonSlab = recipe("non_slab", 3, 1,
                new ItemStack(Items.STONE, 6),
                List.of(Items.COBBLESTONE, Items.COBBLESTONE,
                        Items.COBBLESTONE));

        assertTrue(SlabToBlockSupport.scan(
                List.of(wrongCount, mixed, vertical, twoByTwo, nonSlab)).isEmpty());
    }

    @Test
    void twoIdenticalSlabsAreRequiredForOneBlock() {
        List<IngredientSpec> specs = SlabToBlockSupport.ingredients(Items.OAK_SLAB);

        assertEquals(2, specs.size());
        for (IngredientSpec spec : specs) {
            assertTrue(spec.ingredient().test(new ItemStack(Items.OAK_SLAB)));
            assertFalse(spec.ingredient().test(new ItemStack(Items.BIRCH_SLAB)));
        }
    }

    @Test
    void dynamicTargetResolvesTwoSlabsFromTheClickedBlock() {
        ShapedRecipe recipe = slabRecipe("oak_slab", Items.OAK_SLAB,
                Items.OAK_PLANKS);
        RecipeManager manager = mock(RecipeManager.class);
        when(manager.getRecipes()).thenReturn(List.of(recipe));
        ServerLevel level = mock(ServerLevel.class);
        when(level.getRecipeManager()).thenReturn(manager);

        DynamicTargetRecipeProvider.Target target =
                SlabToBlockDynamicTarget.freeze(mock(Recipe.class),
                        new ItemStack(Items.OAK_PLANKS), level, null);

        assertNotNull(target);
        assertEquals(Items.OAK_PLANKS, target.output().getItem());
        assertEquals(1, target.output().getCount());
        assertEquals(2, target.terminalInputs().size());
        for (IngredientSpec spec : target.terminalInputs()) {
            assertTrue(spec.ingredient().test(new ItemStack(Items.OAK_SLAB)));
            assertFalse(spec.ingredient().test(new ItemStack(Items.BIRCH_SLAB)));
        }
    }

    private static ShapedRecipe slabRecipe(String path, Item slab, Item block) {
        return recipe(path, 3, 1, new ItemStack(slab, 6),
                List.of(block, block, block));
    }

    private static ShapedRecipe recipe(String path, int width, int height,
                                       ItemStack result, List<Item> ingredients) {
        NonNullList<Ingredient> inputs = NonNullList.withSize(
                ingredients.size(), Ingredient.EMPTY);
        for (int index = 0; index < ingredients.size(); index++) {
            inputs.set(index, Ingredient.of(ingredients.get(index)));
        }
        return new ShapedRecipe(new ResourceLocation("test", path), "",
                CraftingBookCategory.BUILDING, width, height, inputs, result);
    }
}
