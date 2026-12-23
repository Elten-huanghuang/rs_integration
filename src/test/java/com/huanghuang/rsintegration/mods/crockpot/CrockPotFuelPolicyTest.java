package com.huanghuang.rsintegration.mods.crockpot;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;

import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.planning.ForcedRecipeGraphProjector;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.CaptureBudget;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotFuelPolicy.Candidate;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sihenzhang.crockpot.base.FoodCategory;
import com.sihenzhang.crockpot.base.FoodValues;
import com.sihenzhang.crockpot.recipe.FoodValuesDefinition;
import com.sihenzhang.crockpot.recipe.ParrotFeedingRecipe;
import com.sihenzhang.crockpot.recipe.RangedItem;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrockPotFuelPolicyTest extends BootstrapTest {
    @Nested
    class Birdcage {
        private final ParrotFeedingRecipeHandler handler = new ParrotFeedingRecipeHandler();
        private final ResourceLocation id = ResourceLocation.parse("crockpot:parrot_feeding/moonstone_ectoplasmcloub");

        private ParrotFeedingRecipe feed(int min, int max) {
            return new ParrotFeedingRecipe(id, Ingredient.of(Items.IRON_HORSE_ARMOR),
                    new RangedItem(Items.WHITE_WOOL, min, max));
        }

        @Test
        void forcedBirdcageRoutePlansOnlyTheGuaranteedAmount() {
            var recipe = feed(4, 8);
            var output = handler.getResultItem(recipe, RegistryAccess.EMPTY);
            assertEquals(4, output.getCount());
            assertNull(handler.terminalMode(recipe));
            assertTrue(handler.hasRandomizedOutputs(recipe));
            assertTrue(handler.supportsDeterministicProjection(recipe));
            assertFalse(handler.requiresTargetedProduction(recipe, output));
            assertTrue(RecipeIndex.isTypedPureProjectionCandidate(handler, handler.modType(), recipe));
            var port = handler.getDeclaredOutputs(recipe, RegistryAccess.EMPTY).get(0);
            assertEquals(4, port.guaranteedMinimum());
            assertEquals(8, port.maximumAmount());
            var node = ImmutableRecipeGraphProjector.projectRecipe(id, output, handler.getIngredients(recipe),
                    "crockpot_birdcage", ResourceLocation.parse("crockpot:parrot_feeding"));
            assertNotNull(node);
            var graph = ForcedRecipeGraphProjector.apply(new ImmutableRecipeGraph(Map.of(node.output(), List.of(node))),
                    Map.of(node.output().itemId(), id));
            assertNotNull(graph);
            var food = node.inputs().get(0).alternatives().get(0);
            for (int needed : List.of(4, 5, 8)) {
                var plan = PureRecipePlanner.resolve(graph, Map.of(food, 2L),
                        List.of(new IngredientRef(List.of(node.output()), needed)), 64);
                assertTrue(plan.feasible());
                assertEquals(1, plan.steps().size());
                assertEquals(id, plan.steps().get(0).recipeId());
                assertEquals(needed == 4 ? 1 : 2, plan.steps().get(0).batches());
            }
            assertFalse(PureRecipePlanner.resolve(graph, Map.of(food, 1L),
                    List.of(new IngredientRef(List.of(node.output()), 5)), 64).feasible());
        }

        @Test
        void zeroMinimumAndColorDependentEggsRemainStandalone() {
            var random = feed(0, 3);
            assertFalse(handler.getResultItem(random, RegistryAccess.EMPTY).isEmpty());
            assertTrue(ParrotFeedingRecipeHandler.canProduceNoOutput(random));
            assertEquals(0, handler.getDeclaredOutputs(random, RegistryAccess.EMPTY).get(0).guaranteedMinimum());
            var egg = new BirdcageEggRecipe(BirdcageEggCatalog.MEAT_EGG_ID,
                    Ingredient.of(Items.BEEF), false, new ItemStack(Items.EGG));
            assertFalse(handler.indexPrimaryOutput(egg));
            for (var recipe : List.of(random, egg)) {
                assertEquals(TerminalMode.SIDE_EFFECT, handler.terminalMode(recipe));
                assertFalse(RecipeIndex.isTypedPureProjectionCandidate(handler, handler.modType(), recipe));
            }
        }
    }

    @Nested
    class CategoryInputs {
        @Test
        void missingSweetenerDoesNotEnumerateEveryPairFromALargePantry() {
            var candidates = new ArrayList<CrockPotFoodValues.Candidate>();
            var remaining = new HashMap<MaterialKey, Integer>();
            for (int i = 0; i < 300; i++) {
                var key = new MaterialKey(Items.APPLE, "{pantry:" + i + "}");
                candidates.add(new CrockPotFoodValues.Candidate(key,
                        CrockPotTestFixtures.value(FoodCategory.FRUIT, 1F), false));
                remaining.put(key, 2);
            }
            var attempts = new AtomicInteger();
            var checks = new AtomicInteger();
            CrockPotFoodValues.findFillers(new float[CrockPotRecipeHandler.CAT_COUNT],
                    CrockPotTestFixtures.value(FoodCategory.SWEETENER, 2F), CrockPotTestFixtures.noMaximums(),
                    2, candidates, remaining, pair -> { attempts.incrementAndGet(); return true; },
                    () -> assertTrue(checks.incrementAndGet() <= 1_000), true);
            assertEquals(0, attempts.get());
        }

        @Test
        void foodCatalogKeepsDirectItemsAndFallsBackForCustomMatchers() {
            var item = new FoodValuesDefinition(ResourceLocation.parse("test:sugar"),
                    Set.of(ResourceLocation.parse("minecraft:sugar")), FoodValues.create(), true);
            var tag = new FoodValuesDefinition(ResourceLocation.parse("test:logs"),
                    Set.of(ResourceLocation.parse("minecraft:logs")), FoodValues.create(), false);
            var custom = new FoodValuesDefinition(ResourceLocation.parse("test:custom"),
                    Set.of(), FoodValues.create(), true) {};
            assertTrue(CrockPotFoodValues.cataloguedItems(List.of(item, tag), () -> {}).contains(Items.SUGAR));
            assertFalse(CrockPotFoodValues.cataloguedItems(List.of(item, tag), () -> {}).contains(Items.DIAMOND));
            assertNull(CrockPotFoodValues.cataloguedItems(List.of(item, custom), () -> {}));
        }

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
                var ports = handler.freezeTerminalInputs(recipe,
                        specs.stream().map(spec -> ScaledIngredientSpec.of(spec, 2L * spec.count())).toList(), 2);
                assertNotNull(ports);
                assertEquals(List.of(true, true, false), ports.stream().map(IngredientRef::recursive).toList());
                assertEquals(List.of(2L, 2L, 4L), ports.stream().map(IngredientRef::count).toList());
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
            var entry = new RecipeCatalogEntry(recipe, type, ResourceLocation.parse("crockpot:crock_pot_cooking"));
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
                assertTrue(candidates.get(0).inputs().get(0).recursive(), "缺少的固定材料仍可补产");
                assertTrue(candidates.get(0).inputs().stream().skip(2).noneMatch(IngredientRef::recursive),
                        "已按库存选定的补位食材不递归展开");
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
