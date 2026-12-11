package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ImmutableRecipeGraphProjectorTest extends BootstrapTest {
    @Nested
    class RequestPredicates {
        @Test
        void displaylessInputUsesOnlyVerifiedStockAndGuaranteedOutputs() {
            var predicate = new Ingredient(Stream.empty()) {
                @Override public boolean test(ItemStack stack) {
                    return stack != null && stack.is(Items.IRON_INGOT)
                            && stack.getTag() != null && stack.getTag().getBoolean("verified");
                }
            };
            var spec = ScaledIngredientSpec.of(new IngredientSpec(predicate, 1), 2);
            var plain = new ItemStack(Items.IRON_INGOT);
            var marked = plain.copy();
            marked.getOrCreateTag().putBoolean("verified", true);
            var expected = ImmutableRecipeGraphProjector.material(marked, true);
            var producer = new RecipeNode(ResourceLocation.parse("test:verified_ingot"), expected, 1,
                    List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(plain, true)), 1)));
            var graph = new ImmutableRecipeGraph(Map.of(expected, List.of(producer)));

            assertFalse(spec.isEmpty());
            assertNull(ImmutableRecipeGraphProjector.projectIngredient(spec));
            assertNull(ImmutableRecipeGraphProjector.freezeRequestIngredient(spec, List.of(StackKey.of(plain, true)),
                    List.of(), new ImmutableRecipeGraph(Map.of()), () -> {}));
            var frozen = ImmutableRecipeGraphProjector.freezeRequestIngredient(spec,
                    List.of(StackKey.of(plain, true)), List.of(), graph, () -> {});
            assertNotNull(frozen);
            assertEquals(List.of(expected), frozen.alternatives());
            assertEquals(NbtMatchMode.STACK_IDENTITY, frozen.nbtMatchMode());
            assertEquals(2, frozen.count());
        }
    }

    @Test
    void matchingBucketKeepsBothProducersAndOnlySpecializesTargetableDynamicOutputs() {
        var wanted = material("{grade:1}");
        var other = material("{grade:2}");
        var unknown = new MaterialRef(wanted.itemId(), "", true);
        var inputs = List.of(any(material("")));
        var first = new RecipeNode(ResourceLocation.parse("test:a"), wanted, 1, inputs);
        var second = new RecipeNode(ResourceLocation.parse("test:b"), wanted, 2, inputs);
        var wrong = new RecipeNode(ResourceLocation.parse("test:c"), other, 1, inputs);
        var opaque = new RecipeNode(ResourceLocation.parse("test:d"), unknown, 1, inputs);
        var dynamic = new RecipeNode(ResourceLocation.parse("test:e"), unknown, 1, inputs,
                "generic", ResourceLocation.parse("minecraft:crafting"), List.of(), false, true);
        var graph = new ImmutableRecipeGraph(Map.of(wanted, List.of(second, first), other, List.of(wrong),
                unknown, List.of(opaque, dynamic)));

        var result = ImmutableRecipeGraphProjector.candidates(graph, wanted, NbtMatchMode.EXACT);
        assertEquals(List.of(second, first), result.stream().filter(node -> node == first || node == second).toList());
        assertEquals(3, result.size());
        assertTrue(result.stream().anyMatch(node -> node.recipeId().equals(dynamic.recipeId()) && node.output().equals(wanted)));
    }

    @Test
    void installedStampContextLeavesCopperShortageVisibleInRecursiveGraph() {
        ResourceLocation recipeId = new ResourceLocation("embers", "stamping/copper_aspectus");
        MaterialRef copper = new MaterialRef(new ResourceLocation("minecraft", "copper_ingot"), "");
        MaterialRef stamp = new MaterialRef(new ResourceLocation("minecraft", "gold_nugget"), "");
        MaterialRef output = new MaterialRef(new ResourceLocation("minecraft", "diamond"), "");
        IngredientRef copperInput = new IngredientRef(List.of(copper), 1);
        IngredientRef stampInput = new IngredientRef(List.of(stamp), 1,
                NbtMatchMode.ANY, DemandRole.CATALYST);
        ImmutableRecipeGraph.RecipeNode original = new ImmutableRecipeGraph.RecipeNode(
                recipeId, output, 1, List.of(copperInput, stampInput),
                "embers_stamper", new ResourceLocation("embers", "stamping"));
        ImmutableRecipeGraph published = new ImmutableRecipeGraph(Map.of(output, List.of(original)));

        ImmutableRecipeGraph contextual = ImmutableRecipeGraphProjector.withRecipeInputs(
                published, Map.of(recipeId, List.of(copperInput)));

        assertEquals(2, published.recipesById().get(recipeId).inputs().size());
        assertEquals(List.of(copperInput), contextual.recipesById().get(recipeId).inputs());
        assertEquals("embers_stamper", contextual.recipesById().get(recipeId).modTypeId());
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS,
                PureDemandTreeInspector.inspect(contextual, Map.of(), recipeId, 1).status());
        PureRecipePlanner.Result missing = PureRecipePlanner.resolve(
                contextual, Map.of(), contextual.recipesById().get(recipeId).inputs(), 16);
        assertFalse(missing.feasible());
        assertEquals(copper, missing.missing().get(0).alternatives().get(0));
        assertTrue(PureRecipePlanner.resolve(contextual, Map.of(copper, 1),
                contextual.recipesById().get(recipeId).inputs(), 16).feasible());
    }

    @Test
    void missingCopperBehindMoltenFluidKeepsMixerTreeAvailable() {
        ResourceLocation mixerId = new ResourceLocation("embers", "mixing/molten_dawnstone");
        ResourceLocation melterId = new ResourceLocation("embers", "melting/copper_ingot");
        ResourceLocation fluidItemId = new ResourceLocation("rs_integration", "alchemist_ink_fluid");
        MaterialRef copper = new MaterialRef(new ResourceLocation("minecraft", "copper_ingot"), "");
        MaterialRef moltenCopper = new MaterialRef(fluidItemId,
                "{Amount:1,FluidName:\"embers:molten_copper\"}");
        MaterialRef moltenGold = new MaterialRef(fluidItemId,
                "{Amount:1,FluidName:\"embers:molten_gold\"}");
        MaterialRef dawnstone = new MaterialRef(fluidItemId,
                "{Amount:1,FluidName:\"embers:molten_dawnstone\"}");
        ImmutableRecipeGraph.RecipeNode melter = new ImmutableRecipeGraph.RecipeNode(
                melterId, moltenCopper, 144,
                List.of(new IngredientRef(List.of(copper), 1, NbtMatchMode.ANY)),
                "embers_melter", new ResourceLocation("embers", "melting"));
        ImmutableRecipeGraph.RecipeNode mixer = new ImmutableRecipeGraph.RecipeNode(
                mixerId, dawnstone, 4000,
                List.of(new IngredientRef(List.of(moltenCopper), 2000, NbtMatchMode.EXACT),
                        new IngredientRef(List.of(moltenGold), 2000, NbtMatchMode.EXACT)),
                "embers_mixer", new ResourceLocation("embers", "mixing"));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                moltenCopper, List.of(melter), dawnstone, List.of(mixer)));
        Map<MaterialRef, Integer> available = Map.of(moltenGold, 16_000);

        PureDemandTreeInspector.Result route = PureDemandTreeInspector.inspect(
                graph, available, mixerId, 8);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, route.status());
        assertEquals(copper, route.unresolved());
        PureRecipePlanner.Result plan = PureRecipePlanner.resolve(graph, available,
                List.of(mixer.inputs().get(0).withCount(16_000),
                        mixer.inputs().get(1).withCount(16_000)), 4096);
        assertFalse(plan.feasible());
        assertTrue(plan.missing().stream().anyMatch(ingredient ->
                ingredient.alternatives().contains(copper)));
    }

    @Test
    void projectsReusableCatalystAndPreservesItsRole() {
        IngredientRef projected = ImmutableRecipeGraphProjector.projectIngredient(
                new IngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1,
                        DemandRole.CATALYST));

        assertNotNull(projected);
        assertEquals(DemandRole.CATALYST, projected.role());
        assertEquals(1, projected.count());
    }

    @Test
    void containerReturningInputProjectsAsPerExecutionConsumption() {
        IngredientRef projected = ImmutableRecipeGraphProjector.projectIngredient(
                new IngredientSpec(Ingredient.of(Items.WATER_BUCKET), 3,
                        DemandRole.CONTAINER_RETURNING));

        assertNotNull(projected);
        assertEquals(3, projected.count());
        assertEquals(DemandRole.CONTAINER_RETURNING, projected.role());
        assertEquals(new ResourceLocation("minecraft", "water_bucket"),
                projected.alternatives().get(0).itemId());
    }

    @Test
    void transformedInputRemainsTypedOnly() {
        assertNull(ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(
                Ingredient.of(Items.SHEARS), 1, DemandRole.TRANSFORMED)));
    }

    @Test
    void containerReturningRecipeStaysOnPureMissingMaterialRoute() {
        ResourceLocation recipeId = new ResourceLocation("test", "returned_container");
        ImmutableRecipeGraph.RecipeNode projected =
                ImmutableRecipeGraphProjector.projectRecipe(
                        recipeId, new ItemStack(Items.DIAMOND),
                        java.util.List.of(new IngredientSpec(
                                Ingredient.of(Items.WATER_BUCKET), 1,
                                DemandRole.CONTAINER_RETURNING)),
                        "generic", new ResourceLocation("minecraft", "crafting"));

        assertNotNull(projected);
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(java.util.Map.of(
                projected.output(), java.util.List.of(projected)));
        PureDemandTreeInspector.Result route = PureDemandTreeInspector.inspect(
                graph, java.util.Map.of(), recipeId, 1);

        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, route.status());
        assertTrue(route.pureCompatible());
        assertEquals(new ResourceLocation("minecraft", "water_bucket"),
                route.unresolved().itemId());
    }


    @Test
    void vanillaIngredientDoesNotProjectDisplayNbtOrDamageAsARequirement() {
        ItemStack damaged = new ItemStack(Items.IRON_HELMET);
        damaged.setDamageValue(37);

        IngredientRef projected = ImmutableRecipeGraphProjector.projectIngredient(
                new IngredientSpec(Ingredient.of(damaged), 1));

        assertTrue(projected.alternatives().get(0).nbt().isEmpty());
    }

    @Test
    void strictIngredientStillProjectsExactNbt() {
        ItemStack damaged = new ItemStack(Items.IRON_HELMET);
        damaged.setDamageValue(37);

        IngredientRef projected = ImmutableRecipeGraphProjector.projectIngredient(
                new IngredientSpec(StrictNBTIngredient.of(damaged), 1));

        assertEquals(damaged.getTag().toString(), projected.alternatives().get(0).nbt());
        assertEquals(NbtMatchMode.EXACT, projected.nbtMatchMode());
    }

    @Test
    void craftTweakerPartialTagAcceptsSupersetNbtWithoutAcceptingWrongValue() {
        assertTrue(ImmutableRecipeGraphProjector.isPartialNbtIngredientClass(
                "com.blamejared.crafttweaker.api.ingredient.type.IngredientPartialTag"));
        IngredientRef projected = new IngredientRef(
                java.util.List.of(material("{level:1}")), 1, NbtMatchMode.PARTIAL);
        assertEquals(NbtMatchMode.PARTIAL, projected.nbtMatchMode());

        MaterialRef superset = material("{level:1,owner:\"player\"}");
        MaterialRef wrong = material("{level:2,owner:\"player\"}");
        IngredientRef bound = ImmutableRecipeGraphProjector.bindIngredient(
                projected, java.util.Map.of(superset, 1, wrong, 1));

        assertTrue(bound.alternatives().contains(superset));
        assertFalse(bound.alternatives().contains(wrong));
    }

    @Test
    void duplicateAlternativesDoNotHideAReallyAddedInventoryVariant() {
        MaterialRef expected = material("{level:1}");
        MaterialRef actual = material("{level:1,owner:\"player\"}");
        IngredientRef input = new IngredientRef(java.util.List.of(expected, expected),
                1, NbtMatchMode.PARTIAL);

        IngredientRef bound = ImmutableRecipeGraphProjector.bindIngredient(
                input, java.util.Map.of(actual, 1));

        assertEquals(java.util.List.of(expected, actual), bound.alternatives());
    }

    @Test
    void findsPartialTagInsideCraftTweakerWrapperJson() {
        assertTrue(ImmutableRecipeGraphProjector.containsPartialTagType(JsonParser.parseString("""
                {"type":"crafttweaker:transformed","ingredient":{
                  "type":"crafttweaker:conditioned","ingredient":{
                    "type":"crafttweaker:partial_tag","item":"minecraft:diamond_sword"
                  }
                }}
                """)));
        assertFalse(ImmutableRecipeGraphProjector.containsPartialTagType(JsonParser.parseString("""
                {"type":"forge:nbt","item":"minecraft:diamond_sword"}
                """)));
    }

    @Test
    void strictNbtDoesNotBindAStackWithExtraData() {
        ItemStack expected = new ItemStack(Items.DIAMOND_SWORD);
        CompoundTag expectedTag = new CompoundTag();
        expectedTag.putInt("level", 1);
        expected.setTag(expectedTag);
        IngredientRef projected = ImmutableRecipeGraphProjector.projectIngredient(
                new IngredientSpec(StrictNBTIngredient.of(expected), 1));
        MaterialRef superset = material("{level:1,owner:\"player\"}");

        IngredientRef bound = ImmutableRecipeGraphProjector.bindIngredient(
                projected, java.util.Map.of(superset, 1));

        assertFalse(bound.alternatives().contains(superset));
    }

    @Test
    void partialNbtBindingMakesTheBackgroundPlanFeasible() {
        MaterialRef output = new MaterialRef(
                new ResourceLocation("minecraft", "nether_star"), "");
        IngredientRef partial = new IngredientRef(
                java.util.List.of(material("{level:1}")), 1, NbtMatchMode.PARTIAL);
        ResourceLocation recipeId = new ResourceLocation("test", "partial_nbt");
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(java.util.Map.of(
                output, java.util.List.of(new ImmutableRecipeGraph.RecipeNode(
                        recipeId, output, 1, java.util.List.of(partial)))));
        MaterialRef actual = material("{level:1,owner:\"player\"}");
        java.util.Map<MaterialRef, Integer> stock = java.util.Map.of(actual, 1);

        ImmutableRecipeGraph bound = ImmutableRecipeGraphProjector.bindAvailability(graph, stock);
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(bound, stock,
                bound.recipesById().get(recipeId).inputs(), 8);

        assertTrue(result.feasible());
    }

    @Test
    void taggedAvailabilityIsNotDuplicatedAsTaglessStock() {
        StackKey tagged =
                new StackKey(
                        Items.DIAMOND_SWORD, "{level:1}");

        java.util.Map<MaterialRef, Long> projected =
                ImmutableRecipeGraphProjector.projectAvailability(java.util.Map.of(tagged, 1L));

        assertEquals(1, projected.size());
        assertEquals(1L, projected.get(material("{level:1}")));
    }

    @Test
    void genericProjectionCarriesTypedExecutionMetadata() {
        ResourceLocation recipeId = new ResourceLocation("test", "smithing_intermediate");
        ResourceLocation recipeTypeId = new ResourceLocation("minecraft", "smithing");

        ImmutableRecipeGraph.RecipeNode projected =
                ImmutableRecipeGraphProjector.projectRecipe(
                        recipeId, new ItemStack(Items.DIAMOND),
                        java.util.List.of(new IngredientSpec(
                                Ingredient.of(Items.IRON_INGOT), 1)),
                        "smithing", recipeTypeId);

        assertEquals("smithing", projected.modTypeId());
        assertEquals(recipeTypeId, projected.recipeTypeId());
        assertEquals(NbtMatchMode.ANY, projected.inputs().get(0).nbtMatchMode());
    }

    @Test
    void stockOnlyPortsDoNotAskForDynamicProducersButKeepTheirDemand() {
        var output = new MaterialRef(ResourceLocation.parse("test:meal"), "");
        var food = new MaterialRef(ResourceLocation.parse("test:reserved_food"), "");
        var required = new MaterialRef(ResourceLocation.parse("test:fixed_input"), "");
        var upstream = new MaterialRef(ResourceLocation.parse("test:upstream"), "");
        var recipeId = ResourceLocation.parse("test:pot");
        var root = new RecipeNode(recipeId, output, 1, List.of(any(food).withPolicy(false, null), any(required)));
        var producer = new RecipeNode(ResourceLocation.parse("test:producer"), required, 1, List.of(any(upstream)));
        var graph = ImmutableRecipeGraphProjector.captureDynamicTarget(new ImmutableRecipeGraph(Map.of()), root,
                List.of(), new DynamicTargetRecipeProvider.CaptureBudget(), id -> {
                    assertNotEquals(food.itemId(), id);
                    return id.equals(required.itemId()) ? List.of(producer) : List.of();
                });

        var roots = graph.recipesById().get(recipeId).inputs();
        assertTrue(PureRecipePlanner.resolve(graph, Map.of(food, 1, upstream, 1), roots, 10).feasible());
        var missing = PureRecipePlanner.resolve(graph, Map.of(upstream, 1), roots, 10);
        assertFalse(missing.feasible());
        assertTrue(missing.missing().stream().anyMatch(input -> input.alternatives().contains(food)));
    }

    @Test
    void fixedTerminalCanKeepWideStaticDependenciesWithoutSpendingDynamicMatchBudget() {
        var output = new MaterialRef(ResourceLocation.parse("test:terminal_result"), "");
        var component = new MaterialRef(ResourceLocation.parse("test:terminal_component"), "");
        var raw = new MaterialRef(ResourceLocation.parse("test:raw"), "");
        var root = new RecipeNode(ResourceLocation.parse("test:terminal"), output, 1, List.of(any(component)));
        var family = IntStream.range(0, 600)
                .mapToObj(i -> new MaterialRef(ResourceLocation.parse("test:family_" + i), "")).toList();
        var broadInput = new IngredientRef(family, 1, NbtMatchMode.ANY);
        var direct = new RecipeNode(ResourceLocation.parse("test:make_component"), component, 1, List.of(any(raw)));
        var producers = Stream.concat(Stream.of(direct), IntStream.range(0, 40)
                .mapToObj(i -> new RecipeNode(ResourceLocation.parse("test:other_" + i),
                        component, 1, List.of(broadInput)))).toList();
        var catalog = new ImmutableRecipeGraph(Map.of(component, producers));

        try {
            ImmutableRecipeGraphProjector.publishCompiled(null, 1L, catalog, 0L);
            var frozen = ImmutableRecipeGraphProjector.captureDynamicTarget(
                    catalog, root, List.of(), new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L));
            assertEquals(producers.size(), frozen.recipesByOutput().get(component).size());
            var result = PureRecipePlanner.resolve(frozen, Map.of(raw, 1), root.inputs(), 10);
            assertTrue(result.feasible());
        } finally {
            ImmutableRecipeGraphProjector.clearCache();
        }
    }

    @Test
    void graphTraversalStillStopsAtTheDeadlineAndDynamicSearchStillHasAWorkLimit() {
        var time = new AtomicLong();
        var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
        for (int i = 0; i < 20_000; i++) budget.checkpoint();
        budget.checkpointTraversal();
        var scanLimit = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, budget::checkpoint);
        assertTrue(scanLimit.getMessage().contains("扫描工作量"));
        time.set(100_000_000L);
        var deadline = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, budget::checkpointTraversal);
        assertTrue(deadline.getMessage().contains("主线程耗时"));
    }

    @Nested
    class SlicedDependencies {
        @Test
        void resumesWideDependenciesWithoutRepeatingDynamicCallbacksOrLosingVariants() {
            var output = new MaterialRef(ResourceLocation.parse("test:terminal"), "");
            var component = new MaterialRef(ResourceLocation.parse("test:component"), "");
            var componentVariant = new MaterialRef(component.itemId(), "{variant:1}");
            var raw = new MaterialRef(ResourceLocation.parse("test:stock_component"), "");
            var side = new MaterialRef(ResourceLocation.parse("test:side"), "");
            var producerId = ResourceLocation.parse("test:produce_component");
            var broadInput = new IngredientRef(IntStream.range(0, 300)
                    .mapToObj(i -> new MaterialRef(ResourceLocation.parse("test:family_" + i), "")).toList(),
                    1, NbtMatchMode.ANY);
            var root = new RecipeNode(output.itemId(), output, 1, List.of(any(component)));
            var producer = new RecipeNode(producerId, component, 1, List.of(any(raw)));
            var variant = new RecipeNode(producerId, componentVariant, 1,
                    List.of(broadInput)).withAdditionalGuaranteedOutputs(Map.of(side, 1L));
            var stockProducer = new RecipeNode(raw.itemId(), raw, 1, List.of());
            var catalog = new ImmutableRecipeGraph(Map.of(component, List.of(producer),
                    componentVariant, List.of(variant)));
            var time = new AtomicLong();
            var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
            var calls = new HashMap<ResourceLocation, Integer>();
            var capture = ImmutableRecipeGraphProjector.startDynamicTargetCapture(
                    catalog, root, List.of(root), budget, id -> {
                        calls.merge(id, 1, Integer::sum);
                        if (!id.equals(raw.itemId())) return List.of();
                        budget.captureNode();
                        return List.of(stockProducer);
                    });

            int slices = 0;
            boolean complete;
            do {
                time.addAndGet(150_000_000L);
                var operations = new AtomicLong(32);
                complete = capture.advance(() -> operations.getAndDecrement() > 0);
                if (!complete) assertThrows(IllegalStateException.class, capture::result);
                assertTrue(++slices < 100);
            } while (!complete);

            var frozen = capture.result();
            assertTrue(slices > 1);
            assertEquals(1, calls.get(raw.itemId()));
            assertTrue(calls.values().stream().allMatch(count -> count == 1));
            assertEquals(List.of(producer), frozen.recipesByOutput().get(component));
            assertEquals(List.of(variant), frozen.recipesByOutput().get(componentVariant));
            assertEquals(List.of(stockProducer), frozen.recipesByOutput().get(raw));
            assertTrue(frozen.coProductsByItem().get(side.itemId()).contains(side));
            assertEquals(List.of(root), frozen.frozenVariants());
            assertTrue(PureRecipePlanner.resolve(frozen, Map.of(), root.inputs(), 10).feasible());
        }

        @Test
        void cancellationBetweenSlicesLeavesNoPartialGraph() {
            var rootOutput = new MaterialRef(ResourceLocation.parse("test:terminal"), "");
            var ingredient = new MaterialRef(ResourceLocation.parse("test:ingredient"), "");
            var root = new RecipeNode(rootOutput.itemId(), rootOutput, 1, List.of(any(ingredient)));
            var capture = ImmutableRecipeGraphProjector.startDynamicTargetCapture(
                    new ImmutableRecipeGraph(Map.of()), root, List.of(),
                    new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L), null);
            var operations = new AtomicLong(3);
            assertFalse(capture.advance(() -> operations.getAndDecrement() > 0));
            try {
                Thread.currentThread().interrupt();
                assertThrows(CancellationException.class, () -> capture.advance(() -> true));
            } finally {
                Thread.interrupted();
            }
            assertThrows(IllegalStateException.class, capture::result);
        }

        @Test
        void nativeDeadlineAndDynamicWorkLimitStillApplyAcrossSlices() {
            var time = new AtomicLong();
            var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
            budget.allowSlicing();
            for (int i = 0; i < 20_000; i++) budget.checkpoint();
            time.set(200_000_000L);
            budget.checkpointTraversal();
            var scanLimit = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class,
                    () -> budget.runNative(() -> {
                        budget.checkpoint();
                        return null;
                    }));
            assertTrue(scanLimit.getMessage().contains("扫描工作量"));
            var deadline = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class,
                    () -> budget.runNative(() -> time.addAndGet(100_000_000L)));
            assertTrue(deadline.getMessage().contains("主线程耗时"));
        }
    }

    @Test
    void publishedDependencyGraphsAndIndexesAreReusedOnlyWithinOneGeneration() {
        ResourceLocation rawId = new ResourceLocation("test", "raw");
        ResourceLocation middleId = new ResourceLocation("test", "middle");
        ResourceLocation firstOutputId = new ResourceLocation("test", "first_output");
        ResourceLocation secondOutputId = new ResourceLocation("test", "second_output");
        MaterialRef raw = new MaterialRef(rawId, "");
        MaterialRef middle = new MaterialRef(middleId, "");
        MaterialRef firstOutput = new MaterialRef(firstOutputId, "");
        MaterialRef secondOutput = new MaterialRef(secondOutputId, "");
        ResourceLocation middleRecipeId = new ResourceLocation("test", "make_middle");
        ResourceLocation firstRecipeId = new ResourceLocation("test", "make_first");
        ResourceLocation secondRecipeId = new ResourceLocation("test", "make_second");
        ImmutableRecipeGraph.RecipeNode middleRecipe = new ImmutableRecipeGraph.RecipeNode(
                middleRecipeId, middle, 1, java.util.List.of(any(raw)));
        ImmutableRecipeGraph.RecipeNode firstRecipe = new ImmutableRecipeGraph.RecipeNode(
                firstRecipeId, firstOutput, 1, java.util.List.of(any(middle)));
        ImmutableRecipeGraph.RecipeNode secondRecipe = new ImmutableRecipeGraph.RecipeNode(
                secondRecipeId, secondOutput, 1, java.util.List.of(any(raw)));
        ImmutableRecipeGraph firstGeneration = new ImmutableRecipeGraph(java.util.Map.of(
                middle, java.util.List.of(middleRecipe),
                firstOutput, java.util.List.of(firstRecipe),
                secondOutput, java.util.List.of(secondRecipe)));

        try {
            ImmutableRecipeGraphProjector.publishCompiled(null, 1L, firstGeneration, 0L);
            ImmutableRecipeGraph firstScoped = ImmutableRecipeGraphProjector.restrictToDependencies(
                    firstGeneration, firstRecipeId);
            assertSame(firstScoped, ImmutableRecipeGraphProjector.restrictToDependencies(
                    firstGeneration, firstRecipeId));
            assertNotSame(firstScoped, ImmutableRecipeGraphProjector.restrictToDependencies(
                    firstGeneration, secondRecipeId));

            PlanningLookupCache.run(() -> {
                assertEquals(java.util.List.of(firstRecipe),
                        PlanningLookupCache.producers(firstScoped, firstOutputId));
                assertEquals(java.util.List.of(firstOutput),
                        PlanningLookupCache.outputVariants(firstScoped, firstOutputId));
                assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
                return null;
            });

            ImmutableRecipeGraph secondGeneration = new ImmutableRecipeGraph(java.util.Map.of(
                    firstOutput, java.util.List.of(firstRecipe)));
            ImmutableRecipeGraphProjector.publishCompiled(null, 2L, secondGeneration, 0L);
            ImmutableRecipeGraph replacementScoped =
                    ImmutableRecipeGraphProjector.restrictToDependencies(
                            secondGeneration, firstRecipeId);
            assertNotSame(firstScoped, replacementScoped);
            assertSame(replacementScoped, ImmutableRecipeGraphProjector.restrictToDependencies(
                    secondGeneration, firstRecipeId));
        } finally {
            ImmutableRecipeGraphProjector.clearCache();
        }
    }

    private static IngredientRef any(MaterialRef material) {
        return new IngredientRef(java.util.List.of(material), 1, NbtMatchMode.ANY);
    }

    private static MaterialRef material(String nbt) {
        return new MaterialRef(new ResourceLocation("minecraft", "diamond_sword"), nbt);
    }
}
