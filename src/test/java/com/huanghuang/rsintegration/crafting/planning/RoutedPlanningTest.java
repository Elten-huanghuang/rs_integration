package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import net.minecraft.world.item.crafting.Ingredient;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;

class RoutedPlanningTest extends BootstrapTest {
    @Test
    void deepBackgroundRouteSurvivesConfiguredInspectionLimit() {
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        MaterialRef previous = IRON;
        RecipeNode target = null;
        for (int index = 0; index < 2_000; index++) {
            MaterialRef output = new MaterialRef(id("deep_" + index), "");
            target = new RecipeNode(id("deep_" + index), output, 1L, List.of(new IngredientRef(List.of(previous), 1L)));
            recipes.put(output, List.of(target));
            previous = output;
        }
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, target.recipeId(),
                Map.of(new StackKey(Items.IRON_INGOT, null), 1L), Map.of(), new ImmutableRecipeGraph(recipes),
                "network", "binding", false);
        for (int maxNodes : new int[] {512, 4096}) {
            var routing = routing(snapshot, Set.of(), maxNodes);
            var routed = PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(
                    snapshot, routing, 1, 65_536, 65_536, 8192, 10_000));
            assertEquals(maxNodes == 512 ? PureDemandTreeInspector.Status.NODE_LIMIT
                    : PureDemandTreeInspector.Status.COMPLETE, routed.inspection().status());
            assertNotNull(routed.plan());
            assertEquals(PureRecipePlanner.Status.SUCCESS, routed.plan().status());
            assertEquals(1_999, routed.plan().steps().size());
            assertTrue(routed.plan().remaining().isEmpty());
        }
    }

    private static final ResourceLocation TARGET = new ResourceLocation("test:target");
    private static final MaterialRef IRON = new MaterialRef(new ResourceLocation("minecraft:iron_ingot"), "");
    private static final MaterialRef RESULT = new MaterialRef(new ResourceLocation("minecraft:iron_block"), "");

    @Test
    void inspectionAndSearchFinishBeforeOneServerHandoff() throws Exception {
        PlanningSnapshot snapshot = snapshot(1, false, false);
        var routing = routing(snapshot, Set.of(), 512);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        var failure = new AtomicReference<Throwable>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            long inspectedBefore = PerformanceMonitor.planningLatency(
                    PerformanceMonitor.PlanningLatencyPhase.HANDOFF_WAIT).calls();
            new AsyncPurePlanningService(coordinator).submitRouted(snapshot, routing, 1,
                    callbacks::add, 30, 1000, 100, 1500, result::set, failure::set);
            Runnable handoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(handoff);
            assertNull(result.get());
            assertTrue(callbacks.isEmpty());
            handoff.run();
            assertNull(failure.get());
            assertNotNull(result.get());
            assertTrue(result.get().plan().feasible());
            assertEquals(PureDemandTreeInspector.Status.COMPLETE, result.get().inspection().status());
            assertEquals(inspectedBefore + 1, PerformanceMonitor.planningLatency(
                    PerformanceMonitor.PlanningLatencyPhase.HANDOFF_WAIT).calls());
            assertFalse(PlanningLookupCache.isActive());
        }
    }

    @Test
    void boundedSearchCarriesAReplayedDraftAcrossTheWorkerHandoff() {
        var raw = new MaterialRef(ResourceLocation.parse("minecraft:raw_iron"), "");
        var stick = new MaterialRef(ResourceLocation.parse("minecraft:stick"), "");
        var paper = new MaterialRef(ResourceLocation.parse("minecraft:paper"), "");
        var log = new MaterialRef(ResourceLocation.parse("minecraft:oak_log"), "");
        var smelt = new RecipeNode(id("draft_smelt"), IRON, 1, List.of(new IngredientRef(List.of(raw), 1)));
        var cut = new RecipeNode(id("draft_cut"), stick, 1,
                List.of(new IngredientRef(List.of(log), 1), new IngredientRef(List.of(paper), 1)));
        var target = new RecipeNode(TARGET, RESULT, 1,
                List.of(new IngredientRef(List.of(IRON), 1), new IngredientRef(List.of(stick), 1)));
        var graph = new ImmutableRecipeGraph(Map.of(IRON, List.of(smelt), stick, List.of(cut), RESULT, List.of(target)));
        var stock = Map.of(new StackKey(Items.RAW_IRON, null), 1L, new StackKey(Items.OAK_LOG, null), 1L,
                new StackKey(Items.PAPER, null), 1L);
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, TARGET, stock, Map.of(), graph,
                "network", "binding", false);
        var routed = PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(
                snapshot, routing(snapshot, Set.of(), 512), 1, 20, 5, 0, 5_000));
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, routed.plan().status());
        assertNull(routed.plan().materialFlow());
        assertNotNull(routed.boundedPreview());
        assertEquals(List.of(smelt.recipeId()), routed.boundedPreview().nodes().stream()
                .map(node -> node.recipeId()).toList());
        assertEquals(1, routed.boundedPreview().rootDemands().stream()
                .filter(root -> root.allocations().isEmpty()).count());
    }

    @Test
    void combinedJobMatchesSeparateInspectorAndPlanner() {
        PlanningSnapshot snapshot = snapshot(1, false, false);
        var routing = routing(snapshot, Set.of(), 512);
        var expectedTree = PureDemandTreeInspector.inspect(snapshot.recipeGraph(), routing.available(),
                TARGET, 1, 512, Set.of(), Set.of(), Set.of());
        var bound = ImmutableRecipeGraphProjector.bindAvailability(snapshot.recipeGraph(), routing.available());
        var expected = PureRecipePlanner.resolve(bound, routing.available(),
                bound.recipesById().get(TARGET).inputs(), 30, 1000, 100, Long.MAX_VALUE);
        var actual = compute(snapshot, routing, 1);
        assertEquals(expectedTree, actual.inspection());
        assertEquals(expected, actual.plan());
    }

    @Test
    void incompleteProjectionStillReturnsThePureMissingPlan() {
        var snapshot = snapshot(0, false, false);
        var routed = compute(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, routed.inspection().status());
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, routed.plan().feasibility());
        assertEquals(List.of(IRON), routed.plan().missing().get(0).alternatives());
    }

    @Test
    void guaranteedCoProductCoversTypedAlternativeInEitherRootOrder() {
        var residue = new MaterialRef(id("residue"), "");
        var ore = new MaterialRef(new ResourceLocation("minecraft:iron_ore"), "");
        var smelt = new RecipeNode(id("smelt_with_residue"), IRON, 1,
                List.of(new IngredientRef(List.of(ore), 1)), "generic", id("furnace"),
                List.of(), false, false, Map.of(IRON, 1L, residue, 2L));
        var plain = new RecipeNode(id("smelt_plain"), IRON, 1,
                List.of(new IngredientRef(List.of(ore), 1)));
        var main = new IngredientRef(List.of(IRON), 1);
        for (boolean residueFirst : List.of(true, false)) {
            for (int needed : List.of(2, 3)) {
                var side = new IngredientRef(List.of(residue), needed);
                var target = new RecipeNode(TARGET, RESULT, 1,
                        residueFirst ? List.of(side, main) : List.of(main, side));
                var graph = new ImmutableRecipeGraph(Map.of(RESULT, List.of(target),
                        IRON, List.of(plain, smelt)));
                for (var selection : List.of(Map.<ResourceLocation, ResourceLocation>of(),
                        Map.of(IRON.itemId(), smelt.recipeId()), Map.of(IRON.itemId(), plain.recipeId()))) {
                    var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET,
                            Map.of(new StackKey(Items.IRON_ORE, null), 1L),
                            selection, graph, "network", "binding", false);
                    var routed = compute(snapshot, routing(snapshot, Set.of(residue.itemId()), 512), 1);
                    if (!selection.containsValue(plain.recipeId()) && needed == 2) {
                        assertNotNull(routed.plan());
                        assertEquals(PureRecipePlanner.Status.SUCCESS, routed.plan().status());
                        assertNotNull(routed.plan().materialFlow());
                        assertEquals(List.of(smelt.recipeId()), routed.plan().steps().stream()
                                .map(PureRecipePlanner.PlannedStep::recipeId).toList());
                        assertTrue(routed.plan().remaining().isEmpty());
                    } else {
                        assertTrue(routed.plan() == null || !routed.plan().feasible()
                                && routed.coverage().status() == PurePlanningCoverage.Status.GAP);
                    }
                }
            }
        }
    }

    @Test
    void missingRawMaterialStillUsesPurePlanner() {
        var snapshot = snapshot(0, false, false);
        var routed = compute(snapshot, routing(snapshot, Set.of(), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, routed.inspection().status());
        assertNotNull(routed.plan());
        assertFalse(routed.plan().feasible());
    }

    @Test
    void targetOutsideProjectionKeepsTypedRoute() {
        var original = snapshot(1, false, false);
        var empty = new PlanningSnapshot(original.playerId(), 1, 1, TARGET, original.availableItems(),
                Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
        var routed = compute(empty, routing(empty, Set.of(), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED, routed.inspection().status());
        assertNull(routed.plan());
    }

    @Test
    void mainThreadOnlySkipsPureSearchAndOutOfScopeForcedSelectionsAreIgnored() {
        var mainThreadOnly = snapshot(1, true, false);
        assertNull(compute(mainThreadOnly, routing(mainThreadOnly, Set.of(), 512), 1).plan());

        var original = snapshot(1, false, false);
        var staleForced = new PlanningSnapshot(original.playerId(), 1, 1, TARGET,
                original.availableItems(), Map.of(id("unrelated_material"), id("old_recipe")),
                original.recipeGraph(), "network", "binding", false);
        assertNotNull(compute(staleForced, routing(staleForced, Set.of(), 512), 1).plan());
    }

    @Test
    void currentInputSelectionCannotBeDiscardedAsAnOutOfScopePreference() {
        var selected = snapshot(1, false, true);

        var routed = compute(selected, routing(selected, Set.of(), 512), 1);

        assertFalse(routed.forcedRecipesProjected());
        assertNull(routed.plan());
    }

    @Test
    void routedPlanningUsesThePreparedForcedRecipeProjectionOnce() {
        MaterialRef wood = new MaterialRef(new ResourceLocation("minecraft:oak_log"), "");
        MaterialRef planks = new MaterialRef(new ResourceLocation("minecraft:oak_planks"), "");
        RecipeNode cheap = new RecipeNode(id("cheap"), planks, 1,
                List.of(new IngredientRef(List.of(wood), 1)));
        RecipeNode forced = new RecipeNode(id("forced"), planks, 1,
                List.of(new IngredientRef(List.of(wood), 1)));
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, id("forced"),
                Map.of(new StackKey(Items.OAK_LOG, null), 1L),
                Map.of(PlanningPreferences.preferenceKey(planks), id("forced")),
                new ImmutableRecipeGraph(Map.of(planks, List.of(cheap, forced))),
                "network", "binding", false);

        var routed = compute(snapshot, routing(snapshot, Set.of(), 512), 1);

        assertNotNull(routed.plan());
        assertTrue(routed.plan().feasible());
        assertTrue(routed.forcedRecipesProjected());
    }

    @Test
    void repeatQuantityAndNewInventoryAreNotReusedFromPreviousQuery() {
        var first = snapshot(1, false, false);
        assertFalse(compute(first, routing(first, Set.of(), 512), 2).plan().feasible());
        var next = snapshot(2, false, false);
        assertTrue(compute(next, routing(next, Set.of(), 512), 2).plan().feasible());
        assertTrue(compute(first, routing(first, Set.of(), 512), 1).plan().feasible());
    }

    @Test
    void routingPolicyCopiesMutableInputsAndDetectsChanges() {
        var stock = new java.util.LinkedHashMap<MaterialRef, Long>();
        stock.put(IRON, 1L);
        var catalysts = new java.util.HashSet<ResourceLocation>();
        var routing = new AsyncPurePlanningService.RouteInputs(stock, 512, catalysts, Set.of(), Set.of());
        stock.clear();
        catalysts.add(TARGET);
        assertEquals(Map.of(IRON, 1L), routing.available());
        assertTrue(routing.catalystOutputs().isEmpty());
        assertTrue(routing.matchesPolicy(512, Set.of(), Set.of(), Set.of()));
        assertFalse(routing.matchesPolicy(513, Set.of(), Set.of(), Set.of()));
        assertFalse(routing.matchesPolicy(512, catalysts, Set.of(), Set.of()));
        assertFalse(routing.matchesPolicy(512, Set.of(), Set.of(TARGET), Set.of()));
        assertFalse(routing.matchesPolicy(512, Set.of(), Set.of(), Set.of(TARGET)));
        assertThrows(UnsupportedOperationException.class, () -> routing.available().clear());
    }

    @Test
    void sameSnapshotReusesTheOriginalProjectionAndKeepsItsValueSemantics() {
        var snapshot = snapshot(2, false, false);
        var routing = routing(snapshot, Set.of(), 512);
        var legacy = new AsyncPurePlanningService.RouteInputs(
                ImmutableRecipeGraphProjector.projectAvailability(snapshot.availableItems()),
                512, Set.of(), Set.of(), Set.of());

        assertSame(routing.available(), routing.projectedAvailabilityFor(snapshot));
        assertNull(legacy.projectedAvailabilityFor(snapshot));
        assertEquals(legacy, routing);
        assertEquals(legacy.hashCode(), routing.hashCode());
        assertEquals(legacy.toString(), routing.toString());
        try (var projection = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            var expected = compute(snapshot, legacy, 2);
            projection.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(
                    snapshot.availableItems()), times(1));
            projection.clearInvocations();
            assertEquals(expected, compute(snapshot, routing, 2));
            projection.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(
                    snapshot.availableItems()), never());
        }
        assertEquals(Map.of(IRON, 2L), routing.available());
        assertThrows(UnsupportedOperationException.class, () -> routing.available().clear());
    }

    @Test
    void immutableExecutionSourceCanBeProjectedBeforeTheSnapshotIsCaptured() {
        var original = snapshot(1, false, false);
        var routing = AsyncPurePlanningService.RouteInputs.fromItems(
                original.availableItems(), 512, Set.of(), Set.of(), Set.of());
        var captured = new PlanningSnapshot(original.playerId(), 2, 1, TARGET,
                original.availableItems(), Map.of(), original.recipeGraph(), "network", "binding", false);

        assertSame(original.availableItems(), captured.availableItems());
        assertSame(routing.available(), routing.projectedAvailabilityFor(captured));
        assertTrue(compute(captured, routing, 1).plan().feasible());
        assertEquals(Map.of(IRON, 1L), routing.available());
    }

    @Test
    void differentRoutingStockNeverReplacesTheSearchSnapshotOrItsMissingMaterials() {
        for (int searchCount : List.of(0, 1)) {
            var snapshot = snapshot(searchCount, false, false);
            var routeSource = snapshot(1 - searchCount, false, false);
            var routing = routing(routeSource, Set.of(), 512);
            var legacy = new AsyncPurePlanningService.RouteInputs(
                    new LinkedHashMap<>(routing.available()), 512, Set.of(), Set.of(), Set.of());

            assertNull(routing.projectedAvailabilityFor(snapshot));
            var actual = compute(snapshot, routing, 1);
            assertEquals(compute(snapshot, legacy, 1), actual);
            assertNotNull(actual.plan());
            assertEquals(searchCount == 1, actual.plan().feasible());
            assertEquals(searchCount == 1, actual.plan().missing().isEmpty());
        }
    }

    @Test
    void mutableOrEqualButDistinctSourcesCannotEnableProjectionReuse() {
        var original = snapshot(1, false, false);
        var source = new HashMap<>(original.availableItems());
        var routing = AsyncPurePlanningService.RouteInputs.fromItems(
                source, 512, Set.of(), Set.of(), Set.of());
        var snapshot = new PlanningSnapshot(original.playerId(), 1, 1, TARGET, source,
                Map.of(), original.recipeGraph(), "network", "binding", false);

        assertEquals(source, snapshot.availableItems());
        assertNotSame(source, snapshot.availableItems());
        assertNull(routing.projectedAvailabilityFor(snapshot));
        source.clear();
        assertEquals(Map.of(IRON, 1L), routing.available());
        var actual = compute(snapshot, routing, 2);
        assertNotNull(actual.plan());
        assertFalse(actual.plan().feasible());
        assertFalse(actual.plan().missing().isEmpty());
        assertEquals(1L, snapshot.availableItems().get(new StackKey(Items.IRON_INGOT, null)));
    }

    @Test
    void nbtHashCollisionsKeepVariantOrderAndIndependentLedgers() {
        MaterialRef first = new MaterialRef(IRON.itemId(), "{variant:\"Aa\"}");
        MaterialRef second = new MaterialRef(IRON.itemId(), "{variant:\"BB\"}");
        assertNotEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        RecipeNode target = new RecipeNode(TARGET, RESULT, 1, List.of(
                new IngredientRef(List.of(IRON), 1, NbtMatchMode.ANY),
                new IngredientRef(List.of(first), 1)));
        var items = new LinkedHashMap<StackKey, Long>();
        items.put(new StackKey(Items.IRON_INGOT, second.nbt()), 1L);
        items.put(new StackKey(Items.IRON_INGOT, first.nbt()), 1L);
        items.put(new StackKey(Items.DIRT, null), 0L);
        items.put(new StackKey(Items.STONE, null), Long.MAX_VALUE);
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET, items,
                Map.of(), new ImmutableRecipeGraph(Map.of(RESULT, List.of(target))),
                "network", "binding", false);
        var routing = routing(snapshot, Set.of(), 512);
        var legacy = new AsyncPurePlanningService.RouteInputs(
                ImmutableRecipeGraphProjector.projectAvailability(snapshot.availableItems()),
                512, Set.of(), Set.of(), Set.of());
        var order = List.copyOf(legacy.available().entrySet());

        assertSame(routing.available(), routing.projectedAvailabilityFor(snapshot));
        assertEquals(order, List.copyOf(routing.available().entrySet()));
        for (int repeats : List.of(1, 2)) {
            var actual = compute(snapshot, routing, repeats);
            assertEquals(compute(snapshot, legacy, repeats), actual);
            assertNotNull(actual.plan());
            assertEquals(repeats == 1, actual.plan().feasible());
            assertEquals(order, List.copyOf(routing.available().entrySet()));
        }
    }

    @Test
    void cancelledJobDoesNotLeaveLookupScopeOrTurnIntoMissingMaterials() {
        var snapshot = snapshot(1, false, false);
        Thread.currentThread().interrupt();
        try {
            assertThrows(java.util.concurrent.CancellationException.class,
                    () -> compute(snapshot, routing(snapshot, Set.of(), 512), 1));
        } finally {
            Thread.interrupted();
        }
        assertFalse(PlanningLookupCache.isActive());
        assertTrue(compute(snapshot, routing(snapshot, Set.of(), 512), 1).plan().feasible());
    }

    @Test
    void nodeLimitOnlyRoutesToBackgroundRatherThanRejectingTheSearch() {
        var missing = new MaterialRef(new ResourceLocation("minecraft:gold_ingot"), "");
        var intermediate = new MaterialRef(new ResourceLocation("minecraft:gold_block"), "");
        var target = new RecipeNode(TARGET, RESULT, 1, List.of(new IngredientRef(List.of(intermediate), 1)));
        var gold = new RecipeNode(new ResourceLocation("test:gold"), missing, 1,
                List.of(new IngredientRef(List.of(IRON), 1)));
        var block = new RecipeNode(new ResourceLocation("test:block"), intermediate, 1,
                List.of(new IngredientRef(List.of(missing), 1)));
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET,
                Map.of(new StackKey(Items.IRON_INGOT, null), 1L),
                Map.of(), new ImmutableRecipeGraph(Map.of(RESULT, List.of(target),
                        missing, List.of(gold), intermediate, List.of(block))), "network", "binding", false);
        var combined = compute(snapshot, routing(snapshot, Set.of(), 1), 1);
        assertEquals(PureDemandTreeInspector.Status.NODE_LIMIT, combined.inspection().status());
        assertNotNull(combined.plan());
        assertTrue(combined.plan().feasible());
    }

    @Test
    void separateRoutedRequestsKeepTheirOwnHandoffs() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var snapshot = snapshot(1, false, false);
        var latest = new PlanningSnapshot(snapshot.playerId(), 2, snapshot.recipeRevision(), TARGET,
                snapshot.availableItems(), Map.of(), snapshot.recipeGraph(), "network", "binding", false);
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        var failure = new AtomicReference<Throwable>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            var service = new AsyncPurePlanningService(coordinator);
            var routing = routing(snapshot, Set.of(), 512);
            service.submitRouted(snapshot, routing, 1, callbacks::add, 30, 1000, 100, 1500,
                    result::set, failure::set);
            Runnable handoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(handoff);
            var legacy = new AsyncPurePlanningService.RouteInputs(
                    new LinkedHashMap<>(routing.available()), 512, Set.of(), Set.of(), Set.of());
            assertNull(legacy.projectedAvailabilityFor(latest));
            service.submitRouted(latest, legacy, 1, callbacks::add, 30, 1000, 100, 1500,
                    result::set, failure::set);
            handoff.run();
            assertNull(failure.get());
            assertEquals(1, result.get().snapshot().requestGeneration());
            Runnable secondHandoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(secondHandoff);
            secondHandoff.run();
            assertEquals(2, result.get().snapshot().requestGeneration());
            assertTrue(callbacks.isEmpty());
        }
    }

    @Test
    void cancellationBeforeHandoffDoesNotPublishCompletedPlan() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var snapshot = snapshot(1, false, false);
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        var failure = new AtomicReference<Throwable>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            new AsyncPurePlanningService(coordinator).submitRouted(snapshot, routing(snapshot, Set.of(), 512),
                    1, callbacks::add, 30, 1000, 100, 1500, result::set, failure::set);
            Runnable handoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(handoff);
            coordinator.cancel(snapshot.playerId());
            handoff.run();
            Runnable cancellation = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(cancellation);
            cancellation.run();
            assertNull(result.get());
            assertInstanceOf(java.util.concurrent.CancellationException.class, failure.get());
        }
    }

    @Test
    void changedRoutingPolicyCannotShareOldComputedPlan() throws Exception {
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var snapshot = snapshot(0, false, false);
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            var service = new AsyncPurePlanningService(coordinator);
            service.submitRouted(snapshot, routing(snapshot, Set.of(), 512), 1,
                    callbacks::add, 30, 1000, 100, 1500, result::set, failure -> {});
            Runnable oldHandoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(oldHandoff);
            service.submitRouted(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1,
                    callbacks::add, 30, 1000, 100, 1500, result::set, failure -> fail(failure));
            oldHandoff.run();
            assertNull(result.get());
            for (int index = 0; index < 2; index++) {
                Runnable callback = callbacks.poll(5, TimeUnit.SECONDS);
                assertNotNull(callback);
                callback.run();
            }
            assertNotNull(result.get());
            assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, result.get().plan().feasibility());
            assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY,
                    result.get().inspection().status());
        }
    }

    @Test
    void pureShortageDoesNotHideTypedAlternativeBehindAnExistingProducer() {
        var snapshot = mixedProducerSnapshot(false);
        var routed = compute(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1);
        assertNotNull(routed.plan(), "覆盖证据应单独传递，不能清除纯图的原始求解结果");
        assertFalse(routed.plan().feasible());
        assertEquals(PurePlanningCoverage.Status.GAP, routed.coverage().status());
        assertEquals(IRON, routed.coverage().uncovered());
    }

    @Test
    void asynchronousHandoffPreservesCoverageAndOriginalFailure() throws Exception {
        var snapshot = mixedProducerSnapshot(false);
        var callbacks = new LinkedBlockingQueue<Runnable>();
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            new AsyncPurePlanningService(coordinator).submitRouted(snapshot,
                    routing(snapshot, Set.of(IRON.itemId()), 512), 1, callbacks::add,
                    30, 1000, 100, 1500, result::set, failure -> fail(failure));
            Runnable handoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(handoff);
            assertNull(result.get());
            handoff.run();
            assertNotNull(result.get().plan());
            assertFalse(result.get().plan().feasible());
            assertEquals(PurePlanningCoverage.Status.GAP, result.get().coverage().status());
            assertEquals(IRON, result.get().coverage().uncovered());
            assertEquals(snapshot, result.get().snapshot());
        }
    }

    @Test
    void successfulPureRouteDoesNotFallBackForUnusedTypedAlternatives() {
        var snapshot = mixedProducerSnapshot(true);
        var routed = compute(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1);
        assertTrue(routed.plan().feasible());
        assertEquals(PurePlanningCoverage.Status.GAP, routed.coverage().status());
    }

    @Test
    void normalRequestsKeepTheSamePlanWithoutCollectingCoverageDiagnostics() {
        for (boolean stocked : List.of(true, false)) {
            var snapshot = mixedProducerSnapshot(stocked);
            var normal = AsyncPurePlanningService.RouteInputs.fromItems(
                    snapshot.availableItems(), 512, Set.of(), Set.of(), Set.of(IRON.itemId()));
            var plan = compute(snapshot, normal, 1);
            var debugPlan = compute(snapshot, normal.withCoverageDiagnostics(), 1);

            assertEquals(PurePlanningCoverage.Probe.notChecked(), plan.coverage());
            assertEquals(PurePlanningCoverage.Status.GAP, debugPlan.coverage().status());
            assertEquals(stocked, plan.plan().feasible());
            assertEquals(debugPlan.plan().steps(), plan.plan().steps());
            assertEquals(debugPlan.plan().missing(), plan.plan().missing());
        }
    }

    @Test
    void unrelatedUnprojectedOutputDoesNotForceTypedPlanning() {
        var snapshot = mixedProducerSnapshot(false);
        var routed = compute(snapshot, routing(snapshot, Set.of(id("unrelated")), 512), 1);
        assertNotNull(routed.plan());
        assertFalse(routed.plan().feasible());
        assertEquals(PurePlanningCoverage.Status.COMPLETE, routed.coverage().status());
    }

    @Test
    void routeProbeDoesNotBuildADiscardedPartialTreeAfterItsDeadline() {
        var snapshot = mixedProducerSnapshot(false);
        var target = snapshot.recipeGraph().recipesById().get(TARGET);
        var probe = PureRecipePlanner.resolve(snapshot.recipeGraph(), Map.of(), target.inputs(),
                30, 1000, 100, 1L, () -> 2L, Set.of(), Map.of(), PlanningPreferences.empty(), false);

        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, probe.status());
        assertTrue(probe.steps().isEmpty());
        assertNull(probe.materialFlow());
        assertFalse(probe.feasible());
    }

    @Test
    void coverageProbeBudgetCannotTurnAnUnknownTypedRouteIntoAFalseShortage() {
        var snapshot = mixedProducerSnapshot(false);
        var uncovered = PurePlanningCoverage.unprojectedDependency(snapshot.recipeGraph(), TARGET,
                Set.of(IRON.itemId()), Map.of(), PlanningPreferences.empty(), System.nanoTime() - 1L);
        assertNotNull(uncovered.uncovered(), "探测预算耗尽时仍保留最后检查的材料");
        assertEquals(PurePlanningCoverage.Status.UNCERTAIN, uncovered.status(),
                "探测超时不能当成已确认的目录缺口而削减正常搜索预算");
    }

    @Test
    void unfinishedCoverageKeepsItsStatusAlongsideThePureResult() {
        var snapshot = mixedProducerSnapshot(false);
        var uncertain = new PurePlanningCoverage.Probe(IRON, PurePlanningCoverage.Status.UNCERTAIN);
        try (var coverage = mockStatic(PurePlanningCoverage.class, CALLS_REAL_METHODS)) {
            coverage.when(() -> PurePlanningCoverage.unprojectedDependency(
                    any(), eq(TARGET), anySet(), anyMap(), any(), anyLong())).thenReturn(uncertain);
            var routed = compute(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1);
            assertEquals(uncertain, routed.coverage());
            assertNotNull(routed.plan());
            assertFalse(routed.plan().feasible());
            assertNotEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, routed.inspection().status());
        }
    }

    @Test
    void explicitProjectedRecipeDoesNotFallBackToAnUnselectedProducer() {
        var base = mixedProducerSnapshot(false);
        var snapshot = new PlanningSnapshot(base.playerId(), 1, 1, TARGET, base.availableItems(),
                Map.of(IRON.itemId(), id("smelting")), base.recipeGraph(), "network", "binding", false);
        var routed = compute(snapshot, routing(snapshot, Set.of(IRON.itemId()), 512), 1);
        assertNotNull(routed.plan());
        assertFalse(routed.plan().feasible());
    }

    @Test
    void sharedQuoteIsDebitedAcrossPortsAndReplayedBySource() {
        var source = id("shared_source");
        var quote = DeepPlanningFixture.sharedOffers(source, 10, 1, Items.IRON_INGOT, Items.GOLD_INGOT);
        var iron = new StackKey(Items.IRON_INGOT, null);
        var gold = new StackKey(Items.GOLD_INGOT, null);
        var goldRef = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        for (int count : List.of(6, 4)) {
            var root = new RecipeNode(TARGET, RESULT, 1, List.of(
                    new IngredientRef(List.of(IRON), 6), new IngredientRef(List.of(goldRef), count)));
            var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET, Map.of(), Map.of(),
                    new ImmutableRecipeGraph(Map.of(RESULT, List.of(root))), "network", "binding", false)
                    .withExtensionStock(quote, true);
            var routed = compute(snapshot, routing(snapshot, Set.of(), 512), 1);
            assertNotNull(routed.plan());
            assertEquals(count == 4, routed.plan().feasible());
            assertEquals(quote.covers(Map.of(iron, 6L, gold, (long) count), Map.of()), routed.plan().feasible());
            if (count == 6) {
                assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, routed.plan().failureReason());
                assertNull(routed.plan().materialFlow());
                continue;
            }
            var shares = routed.plan().materialFlow().events().stream()
                    .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                    .map(PureRecipePlanner.MaterialUse.class::cast)
                    .flatMap(use -> use.sourceShares().stream()).toList();
            assertEquals(List.of(new Share(source, iron, 6), new Share(source, gold, 4)), shares);
            var graph = PurePlanGraphAdapter.toInputGraph(routed.plan(), Map.of(),
                    List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_INGOT), 6, InputConsumption.consumed()),
                            new ScaledIngredientSpec(Ingredient.of(Items.GOLD_INGOT), 4, InputConsumption.consumed())));
            assertEquals(10, graph.rootDemands().stream().flatMap(demand -> demand.allocations().stream())
                    .filter(allocation -> ((MaterialSource.InitialPool) allocation.source()).extensionId().equals(source))
                    .mapToLong(allocation -> allocation.quantity()).sum());

            var limited = AsyncPurePlanningService.computeRouted(snapshot, routing(snapshot, Set.of(), 512),
                    1, 20, 1, 100, 5000).plan();
            assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, limited.status());
            assertTrue(limited.missing().isEmpty());
            assertNull(limited.materialFlow());
        }
    }

    @Test
    void failedQuotedRecipeRestoresBudgetForTheNextRecipe() {
        var gold = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        var diamond = new MaterialRef(ResourceLocation.parse("minecraft:diamond"), "");
        var target = new RecipeNode(TARGET, RESULT, 1, List.of(new IngredientRef(List.of(IRON), 1)));
        var impossible = new RecipeNode(id("a_fails_after_quote"), IRON, 1,
                List.of(new IngredientRef(List.of(gold), 10), new IngredientRef(List.of(diamond), 1)));
        var viable = new RecipeNode(id("z_restored"), IRON, 1, List.of(new IngredientRef(List.of(gold), 10)));
        var graph = new ImmutableRecipeGraph(Map.of(RESULT, List.of(target), IRON, List.of(impossible, viable)));
        var source = id("rollback_source");
        var quote = DeepPlanningFixture.sharedOffers(source, 10, 1, Items.GOLD_INGOT);
        var preferences = new PlanningPreferences(
                Map.of(PlanningPreferences.preferenceKey(IRON).toString(), new RecipeChoice.Normal(impossible.recipeId())),
                Map.of(), Set.of());
        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(), target.inputs(), 20, 500, 100,
                Long.MAX_VALUE, Set.of(RESULT), Map.of(), preferences, false, quote);
        assertTrue(result.feasible(), result.toString());
        assertTrue(result.backtracks() > 0, "应先进入使用报价后失败的分支");
        assertEquals(List.of(viable.recipeId()), result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
        var shares = result.materialFlow().events().stream()
                .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                .map(PureRecipePlanner.MaterialUse.class::cast)
                .flatMap(use -> use.sourceShares().stream()).toList();
        assertEquals(List.of(new Share(source, new StackKey(Items.GOLD_INGOT, null), 10)), shares);
    }

    @Test
    void quotedAlternativeLeavesPhysicalStockForTheNextStrictDemand() {
        var gold = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        var root = new RecipeNode(TARGET, RESULT, 1, List.of(
                new IngredientRef(List.of(IRON, gold), 2),
                new IngredientRef(List.of(IRON), 1, ImmutableRecipeGraph.NbtMatchMode.STACK_IDENTITY)));
        var graph = new ImmutableRecipeGraph(Map.of(RESULT, List.of(root)));
        var source = id("quoted_alternative");
        var quote = DeepPlanningFixture.sharedOffers(source, 2, 1, Items.GOLD_INGOT);
        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(IRON, 1L), root.inputs(),
                20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), false, quote);
        assertTrue(result.feasible(), result.toString());
        var uses = result.materialFlow().events().stream().filter(PureRecipePlanner.MaterialUse.class::isInstance)
                .map(PureRecipePlanner.MaterialUse.class::cast).toList();
        assertEquals(List.of(new Share(source, new StackKey(Items.GOLD_INGOT, null), 2)), uses.get(0).sourceShares());
        assertEquals(Map.of(IRON, 1L), uses.get(1).materials());
    }

    @Test
    void limitedQuoteCombinesWithPartialProductionOfTheSameMaterial() {
        var ore = new MaterialRef(ResourceLocation.parse("minecraft:iron_ore"), "");
        var target = new RecipeNode(TARGET, RESULT, 1, List.of(new IngredientRef(List.of(IRON), 10)));
        var smelting = new RecipeNode(id("quoted_partial_production"), IRON, 1,
                List.of(new IngredientRef(List.of(ore), 1)));
        var graph = new ImmutableRecipeGraph(Map.of(RESULT, List.of(target), IRON, List.of(smelting)));
        var source = id("partial_source");
        var quote = DeepPlanningFixture.sharedOffers(source, 6, 1, Items.IRON_INGOT);
        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(ore, 4L), target.inputs(),
                20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), false, quote);
        assertTrue(result.feasible(), result.toString());
        assertEquals(4L, result.steps().stream().mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        assertEquals(6L, result.materialFlow().events().stream()
                .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                .map(PureRecipePlanner.MaterialUse.class::cast)
                .flatMap(use -> use.sourceShares().stream()).mapToLong(Share::count).sum());
    }

    private static PlanningSnapshot mixedProducerSnapshot(boolean stocked) {
        var ore = new MaterialRef(new ResourceLocation("minecraft:iron_ore"), "");
        var other = new MaterialRef(new ResourceLocation("minecraft:echo_shard"), "");
        var target = new RecipeNode(TARGET, RESULT, 1, List.of(
                new IngredientRef(List.of(other), 1), new IngredientRef(List.of(IRON), 2)));
        var smelting = new RecipeNode(id("smelting"), IRON, 1, List.of(new IngredientRef(List.of(ore), 1)));
        return new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET,
                stocked ? Map.of(new StackKey(Items.IRON_ORE, null), 2L,
                        new StackKey(Items.ECHO_SHARD, null), 1L) : Map.of(), Map.of(),
                new ImmutableRecipeGraph(Map.of(RESULT, List.of(target), IRON, List.of(smelting))),
                "network", "binding", false);
    }

    private static AsyncPurePlanningService.RoutedPlan compute(PlanningSnapshot snapshot,
                                                                AsyncPurePlanningService.RouteInputs routing,
                                                                int repeats) {
        return PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(
                snapshot, routing, repeats, 30, 1000, 100, 1500));
    }

    private static AsyncPurePlanningService.RouteInputs routing(PlanningSnapshot snapshot,
                                                                Set<ResourceLocation> incompatible, int nodes) {
        var inputs = AsyncPurePlanningService.RouteInputs.fromItems(
                snapshot.availableItems(),
                nodes, Set.of(), Set.of(), incompatible);
        return incompatible.isEmpty() ? inputs : inputs.withCoverageDiagnostics();
    }

    private static PlanningSnapshot snapshot(int count, boolean mainThreadOnly, boolean forced) {
        var target = new RecipeNode(TARGET, RESULT, 1, List.of(new IngredientRef(List.of(IRON), 1)));
        return new PlanningSnapshot(UUID.randomUUID(), 1, 1, TARGET,
                count > 0 ? Map.of(new StackKey(Items.IRON_INGOT, null), (long) count) : Map.of(),
                forced ? Map.of(IRON.itemId(), TARGET) : Map.of(),
                new ImmutableRecipeGraph(Map.of(RESULT, List.of(target))), "network", "binding", mainThreadOnly);
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }
}
