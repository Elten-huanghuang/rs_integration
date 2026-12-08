package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.crafting.batch.PlanMaterialSummary;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.RecipeIndex;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.CaptureBudget;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotFuelPolicy.Candidate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sihenzhang.crockpot.base.FoodCategory;
import com.sihenzhang.crockpot.recipe.cooking.CrockPotCookingRecipe;
import com.sihenzhang.crockpot.recipe.cooking.requirement.RequirementCategoryMin;
import com.sihenzhang.crockpot.recipe.cooking.requirement.RequirementMustContainIngredient;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraftforge.common.ForgeHooks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrockPotFuelPolicyTest extends BootstrapTest {
    @Nested
    class CategoryInputs {
        @Test
        void twoFixedIngredientsAndACategoryFreezeAllFourSlots() {
            var recipe = CrockPotTestFixtures.recipe(
                    new RequirementMustContainIngredient(Ingredient.of(Items.CARROT, Items.BEEF), 1),
                    new RequirementMustContainIngredient(Ingredient.of(Items.STICK), 1),
                    new RequirementCategoryMin(FoodCategory.FRUIT, 2F));
            var handler = new CrockPotRecipeHandler();
            assertFalse(handler.supportsBackgroundPlanning(recipe));
            assertTrue(handler.usesFrozenTerminalPrefix(recipe));
            var level = mock(Level.class);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var apple = StackKey.of(new ItemStack(Items.APPLE), true);
            var stick = StackKey.of(new ItemStack(Items.STICK), true);
            try (var fixture = new CrockPotTestFixtures()) {
                var specs = CrockPotCategoryPlanning.ingredients(CrockPotCategoryPlanning.capture(
                        recipe, null, Map.of(apple, 2L, stick, 1L), level, 4));
                assertNotNull(specs);
                assertEquals(4, specs.stream().mapToInt(spec -> spec.count()).sum());
                assertEquals(2, CrockPotTestFixtures.count(specs, Items.APPLE));
                assertEquals(1, CrockPotTestFixtures.count(specs, Items.CARROT));
                assertEquals(0, CrockPotTestFixtures.count(specs, Items.BEEF));
                assertTrue(CrockPotTestFixtures.matches(recipe, specs, level));
                assertNull(CrockPotCategoryPlanning.ingredients(CrockPotCategoryPlanning.capture(
                        recipe, null, Map.of(apple, 1L, stick, 2L), level, 4)));
            }
        }

        @Test
        void recursiveProducerBindsFourSlotsAndCanRequestAnAbsentFixedIngredient() {
            var recipe = CrockPotTestFixtures.recipe(
                    new RequirementMustContainIngredient(Ingredient.of(Items.CARROT), 1),
                    new RequirementMustContainIngredient(Ingredient.of(Items.STICK), 1),
                    new RequirementCategoryMin(FoodCategory.FRUIT, 1F));
            var level = mock(Level.class);
            when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
            var type = mock(ModType.class);
            when(type.id()).thenReturn("crockpot");
            var entry = new RecipeIndex.Entry(recipe, type, ResourceLocation.parse("crockpot:crock_pot_cooking"));
            var stock = Map.of(StackKey.of(new ItemStack(Items.APPLE), true), 2L,
                    StackKey.of(new ItemStack(Items.BEEF), true), 1L,
                    StackKey.of(new ItemStack(Items.STICK), true), 1L,
                    StackKey.of(new ItemStack(Items.WHEAT), true), 1L);
            var cooked = ImmutableRecipeGraphProjector.material(new ItemStack(Items.COOKED_COD), true);
            var carrot = ImmutableRecipeGraphProjector.material(new ItemStack(Items.CARROT), true);
            var wheat = ImmutableRecipeGraphProjector.material(new ItemStack(Items.WHEAT), true);
            var carrotRecipe = new RecipeNode(ResourceLocation.parse("test:grow_carrot"), carrot, 1,
                    List.of(new IngredientRef(List.of(wheat), 1)));
            var served = ImmutableRecipeGraphProjector.material(new ItemStack(Items.DIAMOND), true);
            var root = new RecipeNode(ResourceLocation.parse("test:serve"), served, 1, List.of(
                    new IngredientRef(List.of(cooked), 1)));
            var base = new ImmutableRecipeGraph(Map.of(served, List.of(root), carrot, List.of(carrotRecipe)));
            try (var fixture = new CrockPotTestFixtures()) {
                var context = CrockPotCategoryPlanning.capture(recipe, null, stock, level, 4);
                var candidates = CrockPotCategoryPlanning.freezeDependency(entry, context, new ItemStack(Items.COOKED_COD),
                        // 两个苹果会命中竞争配方；仍应找到一个苹果加一份其他食材的合法方案。
                        items -> items.stream().mapToInt(ItemStack::getCount).sum() == 4
                                && items.stream().anyMatch(stack -> stack.is(Items.BEEF)), new CaptureBudget());
                assertEquals(1, candidates.size());
                assertEquals(4, candidates.get(0).inputs().stream().mapToLong(IngredientRef::count).sum());
                assertTrue(CrockPotCategoryPlanning.freezeDependency(entry, context, new ItemStack(Items.COOKED_COD),
                        items -> false, new CaptureBudget()).isEmpty());
                var graph = ImmutableRecipeGraphProjector.captureRequestDependencies(
                        base, root.recipeId(), item -> item.equals(cooked.itemId()) ? candidates : List.of());
                assertFalse(base.recipesById().containsKey(recipe.getId()));
                assertTrue(graph.recipesById().containsKey(carrotRecipe.recipeId()));
                assertTrue(graph.requestLocal());
                var result = PureRecipePlanner.resolve(graph,
                        ImmutableRecipeGraphProjector.projectAvailability(stock), root.inputs(), 20);
                assertTrue(result.feasible(), () -> result.toString());
                assertTrue(result.steps().stream().anyMatch(step -> step.recipeId().equals(recipe.getId())));
                assertTrue(result.steps().stream().anyMatch(step -> step.recipeId().equals(carrotRecipe.recipeId())));
            }
        }

        @Test
        void requestedRecipeMustBeTheOnlyWeightedWinner() {
            var recipe = CrockPotTestFixtures.recipe(new RequirementCategoryMin(FoodCategory.FRUIT, 1F));
            var rival = mock(CrockPotCookingRecipe.class);
            when(rival.getId()).thenReturn(ResourceLocation.parse("test:rival"));
            when(rival.getPriority()).thenReturn(recipe.getPriority());
            when(rival.getWeight()).thenReturn(1);
            assertFalse(CrockPotCategoryPlanning.guaranteesRecipe(recipe, List.of(recipe, rival)));
            when(rival.getPriority()).thenReturn(recipe.getPriority() + 1);
            assertFalse(CrockPotCategoryPlanning.guaranteesRecipe(recipe, List.of(recipe, rival)));
            when(rival.getPriority()).thenReturn(recipe.getPriority() - 1);
            assertTrue(CrockPotCategoryPlanning.guaranteesRecipe(recipe, List.of(recipe, rival)));
        }
    }
    @Test
    void configuredFuelWinsOverLargerStock() {
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.CHARCOAL), 64L),
                        new Candidate(new ItemStack(Items.COAL), 1L)),
                List.of("minecraft:coal", "minecraft:charcoal"), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.COAL));
    }

    @Test
    void fallbackUsesSnapshotQuantityRatherThanDisplayStackCount() {
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.OAK_PLANKS), 1L),
                        new Candidate(new ItemStack(Items.STICK), 4L)),
                List.of(), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.STICK));
        assertEquals(1, fuel.getCount());
    }

    @Test
    void fallbackSkipsContainerFuelAndTaggedVariants() {
        ItemStack tagged = new ItemStack(Items.OAK_PLANKS);
        tagged.getOrCreateTag().putString("test", "marked");
        var fuel = CrockPotFuelPolicy.select(List.of(
                        new Candidate(new ItemStack(Items.LAVA_BUCKET), 64L),
                        new Candidate(tagged, 64L),
                        new Candidate(new ItemStack(Items.STICK), 1L)),
                List.of(), CrockPotFuelPolicyTest::burnTime);

        assertTrue(fuel.is(Items.STICK));
    }

    @Test
    void legacyMaterialBillShowsCoalShortageWhenOnlyUnsafeFuelIsAvailable() {
        if (!RSIntegrationConfig.SERVER_SPEC.isLoaded()) {
            var config = CommentedConfig.inMemory();
            RSIntegrationConfig.SERVER_SPEC.correct(config);
            RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        }
        Map<Item, Long> needed = new HashMap<>();
        Map<Item, Ingredient> sources = new HashMap<>();
        Map<StackKey, Long> stock = Map.of(new StackKey(Items.LAVA_BUCKET, null), 64L);
        try (var hooks = mockStatic(ForgeHooks.class)) {
            hooks.when(() -> ForgeHooks.getBurnTime(any(ItemStack.class), isNull()))
                    .thenAnswer(call -> burnTime(call.getArgument(0)));
            CrockPotFuelPolicy.addPreviewMaterials(stock, sources, needed, 1601L);
        }
        var bill = PlanMaterialSummary.summarize(needed, sources, Map.of(Items.LAVA_BUCKET, 64L), stock,
                new ItemStack(Items.COOKED_COD), List.of(), 1, null, false);

        assertFalse(bill.feasible());
        var coal = bill.materials().get(IngredientKey.of(new ItemStack(Items.COAL)));
        assertNotNull(coal);
        assertEquals(2L, coal.missingCount());
    }

    private static int burnTime(ItemStack stack) {
        if (stack.is(Items.COAL) || stack.is(Items.CHARCOAL)) return 1600;
        if (stack.is(Items.OAK_PLANKS)) return 300;
        if (stack.is(Items.STICK)) return 100;
        if (stack.is(Items.LAVA_BUCKET)) return 20000;
        return 0;
    }
}
