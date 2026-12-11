package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PureDemandTreeInspectorTest {
    @Test
    void deepInspectionUsesExplicitFramesAndStillHonorsNodeLimit() {
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        MaterialRef raw = material("raw");
        MaterialRef previous = raw;
        RecipeNode target = null;
        for (int index = 0; index < 10_000; index++) {
            MaterialRef output = material("deep_" + index);
            target = recipe("deep_" + index, output, 1, ingredient(previous, 1));
            recipes.put(output, List.of(target));
            previous = output;
        }
        var graph = new ImmutableRecipeGraph(recipes);
        for (int budget : new int[] {512, 4096, 12_000}) {
            var result = PureDemandTreeInspector.inspect(graph, Map.of(raw, 1L), target.recipeId(), 1, budget);
            assertEquals(budget < 10_000 ? PureDemandTreeInspector.Status.NODE_LIMIT
                    : PureDemandTreeInspector.Status.COMPLETE, result.status());
            assertEquals(Math.min(budget + 1, 9999), result.visitedNodes());
        }
    }

    @Test
    void deepFailedAlternativeRestoresInventoryBeforeTryingNextIngredient() {
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        MaterialRef raw = material("raw");
        MaterialRef missing = material("missing");
        MaterialRef previous = missing;
        for (int index = 0; index < 2_000; index++) {
            MaterialRef output = material("failed_" + index);
            recipes.put(output, List.of(recipe("failed_" + index, output, 1, ingredient(previous, 1))));
            previous = output;
        }
        MaterialRef failed = material("failed");
        MaterialRef success = material("success");
        recipes.put(failed, List.of(recipe("failed", failed, 1, ingredient(raw, 1), ingredient(previous, 1))));
        recipes.put(success, List.of(recipe("success", success, 1, ingredient(raw, 1))));
        RecipeNode target = recipe("target", material("target"), 1, new IngredientRef(List.of(failed, success), 1));
        recipes.put(target.output(), List.of(target));
        var result = PureDemandTreeInspector.inspect(new ImmutableRecipeGraph(recipes), Map.of(raw, 1L),
                target.recipeId(), 1, 4096);
        assertEquals(PureDemandTreeInspector.Status.COMPLETE, result.status());
        assertTrue(result.visitedNodes() > 2_000);
    }

    @Test
    void acceptsRecursivelyProjectedDemandTree() {
        MaterialRef log = material("log");
        MaterialRef plank = material("plank");
        MaterialRef target = material("target");
        RecipeNode planks = recipe("planks", plank, 4, ingredient(log, 1));
        RecipeNode assemble = recipe("assemble", target, 1, ingredient(plank, 2));

        var result = PureDemandTreeInspector.inspect(graph(planks, assemble), Map.of(log, 1),
                assemble.recipeId(), 1);

        assertTrue(result.complete());
        assertEquals(PureDemandTreeInspector.Status.COMPLETE, result.status());
    }

    @Test
    void crossItemAlternativesKeepStockOrderForTheNextDemand() {
        MaterialRef first = material("needed_later");
        MaterialRef second = material("spare");
        RecipeNode target = recipe("target", material("target"), 1,
                new IngredientRef(List.of(first, second), 1), ingredient(first, 1));
        var graph = graph(target);
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(second, 1L);
        stock.put(first, 1L);
        assertTrue(PureDemandTreeInspector.inspect(graph, stock, target.recipeId(), 1).complete());
        assertEquals(List.of(second, first), List.copyOf(stock.keySet()));

        stock.remove(second);
        stock.put(second, 1L);
        var result = PureDemandTreeInspector.inspect(graph, stock, target.recipeId(), 1);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, result.status());
        assertEquals(first, result.unresolved());
    }

    @Test
    void routesMissingUnprojectedDependencyToTypedPlanner() {
        MaterialRef special = material("special_intermediate");
        RecipeNode target = recipe("target", material("result"), 1, ingredient(special, 1));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(),
                target.recipeId(), 1, 64, Set.of(), Set.of(), Set.of(special.itemId()));

        assertFalse(result.complete());
        assertFalse(result.pureCompatible());
        assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, result.status());
        assertEquals(special, result.unresolved());
    }

    @Test
    void missingRawMaterialRemainsPureCompatible() {
        MaterialRef raw = material("raw");
        RecipeNode target = recipe("target", material("result"), 1, ingredient(raw, 3));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(),
                target.recipeId(), 1, 64, Set.of(), Set.of(), Set.of());

        assertFalse(result.complete());
        assertTrue(result.pureCompatible());
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, result.status());
        assertEquals(raw, result.unresolved());
    }

    @Test
    void rawShortageDoesNotHideLaterTypedOnlyDependency() {
        MaterialRef raw = material("raw");
        MaterialRef special = material("special");
        RecipeNode target = recipe("target", material("result"), 1,
                ingredient(raw, 1), ingredient(special, 1));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(),
                target.recipeId(), 1, 64, Set.of(), Set.of(), Set.of(special.itemId()));

        assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, result.status());
        assertFalse(result.pureCompatible());
    }

    @Test
    void advancedFarmStyleTreeWithMissingLogsStaysOnPureRoute() {
        List<MaterialRef> logs = java.util.stream.IntStream.range(0, 67)
                .mapToObj(index -> material("farm_log_" + index)).toList();
        MaterialRef bundle = material("farm_bundle");
        MaterialRef heap = material("farm_heap");
        MaterialRef ton = material("farm_ton");
        MaterialRef dirt = material("farm_dirt");
        MaterialRef compressedDirt = material("farm_compressed_dirt");
        MaterialRef doubleDirt = material("farm_double_dirt");
        RecipeNode bundleRecipe = recipe("farm_bundle", bundle, 1,
                new IngredientRef(logs, 9));
        RecipeNode heapRecipe = recipe("farm_heap", heap, 1, ingredient(bundle, 9));
        RecipeNode tonRecipe = recipe("farm_ton", ton, 1, ingredient(heap, 9));
        RecipeNode compressedDirtRecipe = recipe("farm_compressed_dirt", compressedDirt, 1,
                ingredient(dirt, 9));
        RecipeNode doubleDirtRecipe = recipe("farm_double_dirt", doubleDirt, 1,
                ingredient(compressedDirt, 9));
        RecipeNode target = recipe("farm_advanced", material("farm"), 1,
                ingredient(ton, 1), ingredient(doubleDirt, 3));

        var result = PureDemandTreeInspector.inspect(graph(
                        bundleRecipe, heapRecipe, tonRecipe,
                        compressedDirtRecipe, doubleDirtRecipe, target), Map.of(),
                target.recipeId(), 1, 512, Set.of(logs.get(66).itemId()), Set.of(), Set.of());

        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, result.status());
        assertTrue(result.pureCompatible());
        assertFalse(result.catalystRouteAvailable());
        assertTrue(result.visitedNodes() < 100);
    }

    @Test
    void exactCompressionRingDoesNotConsumeTheDemandNodeBudget() {
        MaterialRef brick = material("brick");
        MaterialRef pile = material("pile");
        MaterialRef pallet = material("pallet");
        RecipeNode pileFromBrick = recipe("pile_from_brick", pile, 1, ingredient(brick, 9));
        RecipeNode brickFromPile = recipe("brick_from_pile", brick, 9, ingredient(pile, 1));
        RecipeNode palletFromPile = recipe("pallet_from_pile", pallet, 1, ingredient(pile, 9));
        RecipeNode pileFromPallet = recipe("pile_from_pallet", pile, 9, ingredient(pallet, 1));
        RecipeNode target = recipe("farm", material("farm"), 1, ingredient(pallet, 1));
        ImmutableRecipeGraph graph = graph(
                pileFromBrick, brickFromPile, palletFromPile, pileFromPallet, target);

        var missing = PureDemandTreeInspector.inspect(
                graph, Map.of(), target.recipeId(), 1, 32, Set.of(), Set.of(), Set.of());
        var complete = PureDemandTreeInspector.inspect(
                graph, Map.of(brick, 81), target.recipeId(), 1, 32,
                Set.of(), Set.of(), Set.of());

        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, missing.status());
        assertTrue(missing.pureCompatible());
        assertTrue(missing.visitedNodes() < 10);
        assertTrue(complete.pureCompatible());
        assertTrue(complete.visitedNodes() < 10);
    }

    @Test
    void inventoryPrunesAnUnprojectedDependency() {
        MaterialRef special = material("special_intermediate");
        RecipeNode target = recipe("target", material("result"), 1, ingredient(special, 3));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(special, 3),
                target.recipeId(), 1);

        assertTrue(result.complete());
        assertEquals(0, result.visitedNodes());
    }

    @Test
    void tagNeedsOnlyOneCompletableAlternative() {
        MaterialRef unsupported = material("unsupported_ingot");
        MaterialRef supported = material("supported_ingot");
        MaterialRef ore = material("ore");
        RecipeNode smelt = recipe("smelt", supported, 1, ingredient(ore, 1));
        RecipeNode target = recipe("target", material("result"), 1,
                new IngredientRef(List.of(unsupported, supported), 1));

        var result = PureDemandTreeInspector.inspect(graph(smelt, target), Map.of(ore, 1),
                target.recipeId(), 1);

        assertTrue(result.complete());
    }

    @Test
    void partialTagStockDoesNotReduceThePurePlannerProductionDemand() {
        MaterialRef unsupported = material("unsupported_ingot");
        MaterialRef supported = material("supported_ingot");
        MaterialRef ore = material("ore");
        RecipeNode smelt = recipe("smelt", supported, 1, ingredient(ore, 1));
        RecipeNode target = recipe("target", material("result"), 1,
                new IngredientRef(List.of(unsupported, supported), 2));

        var result = PureDemandTreeInspector.inspect(graph(smelt, target),
                Map.of(unsupported, 1, ore, 1), target.recipeId(), 1);

        assertFalse(result.complete());
    }

    @Test
    void stockedTagVariantAvoidsAbsentVariantExpansion() {
        MaterialRef plank = material("oak_plank");
        MaterialRef oakChest = material("oak_chest");
        List<MaterialRef> variants = new java.util.ArrayList<>();
        List<RecipeNode> allRecipes = new java.util.ArrayList<>();
        for (int i = 0; i < 16; i++) {
            MaterialRef variant = material("absent_chest_" + i);
            variants.add(variant);
            allRecipes.add(recipe("absent_chest_" + i, variant, 1,
                    ingredient(material("missing_" + i), 1)));
        }
        variants.add(oakChest);
        allRecipes.add(recipe("oak_chest", oakChest, 1, ingredient(plank, 1)));
        RecipeNode target = new RecipeNode(id("compressed_chest"), material("compressed_chest"),
                1, java.util.stream.IntStream.range(0, 8)
                .mapToObj(ignored -> new IngredientRef(variants, 1)).toList());
        allRecipes.add(target);

        var result = PureDemandTreeInspector.inspect(
                graph(allRecipes.toArray(RecipeNode[]::new)),
                Map.of(oakChest, 1, plank, 7), target.recipeId(), 1, 2);

        assertTrue(result.complete());
        assertEquals(1, result.visitedNodes());
    }

    @Test
    void doesNotReuseOneStackAcrossTwoInputs() {
        MaterialRef token = material("token");
        RecipeNode target = recipe("target", material("result"), 1,
                ingredient(token, 1), ingredient(token, 1));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(token, 1),
                target.recipeId(), 1);

        assertFalse(result.complete());
    }

    @Test
    void doesNotDoubleCountNbtStackForPlainAndExactDemands() {
        MaterialRef plain = material("charm");
        MaterialRef exact = new MaterialRef(plain.itemId(), "{quality:1}");
        RecipeNode target = recipe("target", material("result"), 1,
                ingredient(plain, 1), ingredient(exact, 1));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(exact, 1),
                target.recipeId(), 1);

        assertFalse(result.complete());
    }

    @Test
    void repeatCountConsumesDistinctInventory() {
        MaterialRef token = material("token");
        RecipeNode target = recipe("target", material("result"), 1, ingredient(token, 1));

        assertTrue(PureDemandTreeInspector.inspect(graph(target), Map.of(token, 2),
                target.recipeId(), 2).complete());
        assertFalse(PureDemandTreeInspector.inspect(graph(target), Map.of(token, 1),
                target.recipeId(), 2).complete());
    }

    @Test
    void repeatedAmplificationTargetRequiresOneSeedAndScaledCosts() {
        MaterialRef template = material("template");
        MaterialRef diamond = material("diamond");
        MaterialRef stone = material("stone");
        RecipeNode duplicate = recipe("duplicate", template, 2,
                ingredient(template, 1), ingredient(diamond, 7), ingredient(stone, 1));

        assertTrue(PureDemandTreeInspector.inspect(graph(duplicate),
                Map.of(template, 1, diamond, 42, stone, 6), duplicate.recipeId(), 6).complete());
        assertFalse(PureDemandTreeInspector.inspect(graph(duplicate),
                Map.of(diamond, 42, stone, 6), duplicate.recipeId(), 6).complete());
        assertFalse(PureDemandTreeInspector.inspect(graph(duplicate),
                Map.of(template, 1, diamond, 41, stone, 6), duplicate.recipeId(), 6).complete());
    }

    @Test
    void cycleTerminatesConservatively() {
        MaterialRef left = material("left");
        MaterialRef right = material("right");
        RecipeNode leftFromRight = recipe("left_from_right", left, 1, ingredient(right, 1));
        RecipeNode rightFromLeft = recipe("right_from_left", right, 1, ingredient(left, 1));
        RecipeNode target = recipe("target", material("result"), 1, ingredient(left, 1));

        var result = PureDemandTreeInspector.inspect(
                graph(leftFromRight, rightFromLeft, target), Map.of(), target.recipeId(), 1);

        assertFalse(result.complete());
        assertTrue(result.pureCompatible());
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, result.status());
    }

    @Test
    void nodeBudgetOverflowRoutesConservatively() {
        MaterialRef source = material("source");
        MaterialRef raw = material("raw");
        MaterialRef middle = material("middle");
        RecipeNode rawRecipe = recipe("raw", raw, 1, ingredient(source, 1));
        RecipeNode middleRecipe = recipe("middle", middle, 1, ingredient(raw, 1));
        RecipeNode target = recipe("target", material("result"), 1, ingredient(middle, 1));

        var result = PureDemandTreeInspector.inspect(graph(rawRecipe, middleRecipe, target),
                Map.of(source, 1), target.recipeId(), 1, 1);

        assertFalse(result.complete());
        assertEquals(PureDemandTreeInspector.Status.NODE_LIMIT, result.status());
        assertTrue(result.supportsSearchWithoutExtraEvidence(),
                "node-limit is a conservative probe cutoff, not a typed-only dependency");
    }

    @Test
    void missingTargetProjectionRoutesConservatively() {
        ResourceLocation target = id("not_projected");

        var result = PureDemandTreeInspector.inspect(new ImmutableRecipeGraph(Map.of()), Map.of(),
                target, 1);

        assertFalse(result.complete());
        assertEquals(PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED, result.status());
    }

    @Test
    void catalystAlternativeDoesNotDisplaceCompletablePureRecipe() {
        MaterialRef block = material("iron_block");
        MaterialRef nugget = material("iron_nugget");
        MaterialRef ingot = material("iron_ingot");
        RecipeNode direct = recipe("ingots_from_block", ingot, 9, ingredient(block, 1));
        RecipeNode compress = recipe("ingot_from_nuggets", ingot, 1, ingredient(nugget, 9));
        RecipeNode target = recipe("door", material("iron_door"), 1, ingredient(ingot, 6));

        var result = PureDemandTreeInspector.inspect(graph(direct, compress, target),
                Map.of(block, 1), target.recipeId(), 1, 64, Set.of(nugget.itemId()));

        assertTrue(result.complete());
        assertFalse(result.catalystRouteAvailable());
    }

    @Test
    void stockedCatalystOutputKeepsPureRoute() {
        MaterialRef block = material("iron_block");
        MaterialRef nugget = material("iron_nugget");
        MaterialRef ingot = material("iron_ingot");
        RecipeNode direct = recipe("ingots_from_block", ingot, 9, ingredient(block, 1));
        RecipeNode compress = recipe("ingot_from_nuggets", ingot, 1, ingredient(nugget, 9));
        RecipeNode target = recipe("door", material("iron_door"), 1, ingredient(ingot, 6));

        var result = PureDemandTreeInspector.inspect(graph(direct, compress, target),
                Map.of(block, 1, nugget, 54), target.recipeId(), 1, 64,
                Set.of(nugget.itemId()));

        assertTrue(result.complete());
        assertFalse(result.catalystRouteAvailable());
    }

    @Test
    void oneCatalystProducerDoesNotPoisonABroadMaterialTag() {
        MaterialRef ordinaryLog = material("ordinary_log");
        MaterialRef exoticLog = material("exotic_log");
        RecipeNode target = recipe("bundle", material("bundle"), 1,
                new IngredientRef(List.of(ordinaryLog, exoticLog), 9));

        var result = PureDemandTreeInspector.inspect(graph(target), Map.of(),
                target.recipeId(), 1, 64, Set.of(exoticLog.itemId()));

        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, result.status());
        assertTrue(result.pureCompatible());
        assertFalse(result.catalystRouteAvailable());
    }

    @Test
    void projectedTargetCatalystStaysOnPureRouteWhenInputsAreStocked() {
        MaterialRef catalyst = material("catalyst");
        MaterialRef cost = material("cost");
        RecipeNode target = recipe("copy", material("result"), 3,
                catalyst(catalyst, 1), ingredient(cost, 1));

        var result = PureDemandTreeInspector.inspect(graph(target),
                Map.of(catalyst, 1, cost, 1), target.recipeId(), 1, 64,
                Set.of(), Set.of(target.recipeId()));

        assertTrue(result.complete());
        assertFalse(result.catalystRouteAvailable());
    }

    private static ImmutableRecipeGraph graph(RecipeNode... recipes) {
        Map<MaterialRef, List<RecipeNode>> byOutput = new LinkedHashMap<>();
        for (RecipeNode recipe : recipes) {
            byOutput.computeIfAbsent(recipe.output(), ignored -> new java.util.ArrayList<>())
                    .add(recipe);
        }
        return new ImmutableRecipeGraph(byOutput);
    }

    private static RecipeNode recipe(String name, MaterialRef output, int outputCount,
                                     IngredientRef... inputs) {
        return new RecipeNode(id(name), output, outputCount, List.of(inputs));
    }

    private static IngredientRef ingredient(MaterialRef material, int count) {
        return new IngredientRef(List.of(material), count);
    }

    private static IngredientRef catalyst(MaterialRef material, int count) {
        return new IngredientRef(List.of(material), count,
                ImmutableRecipeGraph.NbtMatchMode.EXACT, DemandRole.CATALYST);
    }

    private static MaterialRef material(String name) {
        return new MaterialRef(id(name), "");
    }

    private static ResourceLocation id(String name) {
        return new ResourceLocation("test", name);
    }
}
