package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.mcMat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class RoutedPlanningTest extends BootstrapTest {
    private static final ResourceLocation TARGET = id("target");
    private static final MaterialRef IRON = mcMat("iron_ingot"), RESULT = mcMat("iron_block");

    private static IngredientRef ing(long c, MaterialRef... ms) { return new IngredientRef(List.of(ms), c); }
    private static RecipeNode node(ResourceLocation id, MaterialRef out, IngredientRef... ins) { return new RecipeNode(id, out, 1, List.of(ins)); }
    private static PlanningSnapshot snap(UUID playerId, long gen, ResourceLocation target, Map<StackKey, Long> stock,
                                         Map<ResourceLocation, ResourceLocation> forced, ImmutableRecipeGraph g, boolean mainOnly) {
        return new PlanningSnapshot(playerId, gen, 1L, target, stock, forced, g, "network", "binding", mainOnly);
    }
    private static PlanningSnapshot snap(ResourceLocation target, Map<StackKey, Long> stock, Map<ResourceLocation, ResourceLocation> forced, ImmutableRecipeGraph g) {
        return snap(UUID.randomUUID(), 1L, target, stock, forced, g, false);
    }
    private static List<Share> sharesOf(PureRecipePlanner.Result r) {
        return r.materialFlow().events().stream().filter(PureRecipePlanner.MaterialUse.class::isInstance)
                .map(PureRecipePlanner.MaterialUse.class::cast).flatMap(u -> u.sourceShares().stream()).toList();
    }

    @Test void deepBackgroundRouteSurvivesConfiguredInspectionLimit() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef prev = IRON; RecipeNode target = null;
        for (int i = 0; i < 2_000; i++) {
            MaterialRef out = new MaterialRef(id("deep_" + i), "");
            target = node(id("deep_" + i), out, ing(1L, prev));
            recs.put(out, List.of(target)); prev = out;
        }
        var s = snap(target.recipeId(), Map.of(new StackKey(Items.IRON_INGOT, null), 1L), Map.of(), new ImmutableRecipeGraph(recs));
        for (int maxNodes : new int[] {512, 4096}) {
            var r = PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(s, routing(s, Set.of(), maxNodes), 1, 65_536, 65_536, 8192, 10_000));
            assertEquals(maxNodes == 512 ? PureDemandTreeInspector.Status.NODE_LIMIT : PureDemandTreeInspector.Status.COMPLETE, r.inspection().status());
            assertNotNull(r.plan()); assertEquals(PureRecipePlanner.Status.SUCCESS, r.plan().status());
            assertEquals(1_999, r.plan().steps().size()); assertTrue(r.plan().remaining().isEmpty());
        }
    }

    @Test void inspectionAndSearchFinishBeforeOneServerHandoff() throws Exception {
        var s = snapshot(1, false, false); var cb = new LinkedBlockingQueue<Runnable>();
        var res = new AtomicReference<AsyncPurePlanningService.RoutedPlan>(); var fail = new AtomicReference<Throwable>();
        try (var coord = new AsyncPlanningCoordinator(1)) {
            long before = PerformanceMonitor.planningLatency(PerformanceMonitor.PlanningLatencyPhase.HANDOFF_WAIT).calls();
            new AsyncPurePlanningService(coord).submitRouted(s, routing(s, Set.of(), 512), 1, cb::add, 30, 1000, 100, 1500, res::set, fail::set);
            Runnable h = cb.poll(5, TimeUnit.SECONDS); assertNotNull(h); assertNull(res.get()); assertTrue(cb.isEmpty());
            h.run(); assertNull(fail.get()); assertNotNull(res.get()); assertTrue(res.get().plan().feasible());
            assertEquals(PureDemandTreeInspector.Status.COMPLETE, res.get().inspection().status());
            assertEquals(before + 1, PerformanceMonitor.planningLatency(PerformanceMonitor.PlanningLatencyPhase.HANDOFF_WAIT).calls());
            assertFalse(PlanningLookupCache.isActive());
        }
    }

    @Test void boundedSearchCarriesAReplayedDraftAcrossTheWorkerHandoff() {
        MaterialRef raw = mcMat("raw_iron"), stick = mcMat("stick"), paper = mcMat("paper"), log = mcMat("oak_log");
        var smelt = node(id("draft_smelt"), IRON, ing(1, raw));
        var cut = node(id("draft_cut"), stick, ing(1, log), ing(1, paper));
        var target = node(TARGET, RESULT, ing(1, IRON), ing(1, stick));
        var s = snap(TARGET, Map.of(new StackKey(Items.RAW_IRON, null), 1L, new StackKey(Items.OAK_LOG, null), 1L, new StackKey(Items.PAPER, null), 1L),
                Map.of(), new ImmutableRecipeGraph(Map.of(IRON, List.of(smelt), stick, List.of(cut), RESULT, List.of(target))));
        var r = PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(s, routing(s, Set.of(), 512), 1, 20, 5, 0, 5_000));
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, r.plan().status()); assertNull(r.plan().materialFlow()); assertNotNull(r.boundedPreview());
        assertEquals(List.of(smelt.recipeId()), r.boundedPreview().nodes().stream().map(n -> n.recipeId()).toList());
        assertEquals(1, r.boundedPreview().rootDemands().stream().filter(rd -> rd.allocations().isEmpty()).count());
    }

    @Test void combinedJobMatchesSeparateInspectorAndPlanner() {
        var s = snapshot(1, false, false); var rt = routing(s, Set.of(), 512);
        var expTree = PureDemandTreeInspector.inspect(s.recipeGraph(), rt.available(), TARGET, 1, 512, Set.of(), Set.of(), Set.of());
        var bound = ImmutableRecipeGraphProjector.bindAvailability(s.recipeGraph(), rt.available());
        var exp = PureRecipePlanner.resolve(bound, rt.available(), bound.recipesById().get(TARGET).inputs(), 30, 1000, 100, Long.MAX_VALUE);
        var act = compute(s, rt, 1); assertEquals(expTree, act.inspection()); assertEquals(exp, act.plan());
    }

    @Test void incompleteProjectionStillReturnsThePureMissingPlan() {
        var s = snapshot(0, false, false); var r = compute(s, routing(s, Set.of(IRON.itemId()), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, r.inspection().status());
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, r.plan().feasibility());
        assertEquals(List.of(IRON), r.plan().missing().get(0).alternatives());
    }

    @Test void guaranteedCoProductCoversTypedAlternativeInEitherRootOrder() {
        var res = new MaterialRef(id("residue"), ""); var ore = mcMat("iron_ore");
        var smelt = new RecipeNode(id("smelt_with_residue"), IRON, 1, List.of(ing(1, ore)), "generic", id("furnace"), List.of(), false, false, Map.of(IRON, 1L, res, 2L));
        var plain = node(id("smelt_plain"), IRON, ing(1, ore)); var main = ing(1, IRON);
        for (boolean first : List.of(true, false)) for (int need : List.of(2, 3)) {
            var side = ing(need, res);
            var tgt = node(TARGET, RESULT, first ? new IngredientRef[]{side, main} : new IngredientRef[]{main, side});
            var g = new ImmutableRecipeGraph(Map.of(RESULT, List.of(tgt), IRON, List.of(plain, smelt)));
            for (var sel : List.of(Map.<ResourceLocation, ResourceLocation>of(), Map.of(IRON.itemId(), smelt.recipeId()), Map.of(IRON.itemId(), plain.recipeId()))) {
                var s = snap(TARGET, Map.of(new StackKey(Items.IRON_ORE, null), 1L), sel, g);
                var r = compute(s, routing(s, Set.of(res.itemId()), 512), 1);
                if (!sel.containsValue(plain.recipeId()) && need == 2) {
                    assertNotNull(r.plan()); assertEquals(PureRecipePlanner.Status.SUCCESS, r.plan().status()); assertNotNull(r.plan().materialFlow());
                    assertEquals(List.of(smelt.recipeId()), r.plan().steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
                    assertTrue(r.plan().remaining().isEmpty());
                } else assertTrue(r.plan() == null || !r.plan().feasible() && r.coverage().status() == PurePlanningCoverage.Status.GAP);
            }
        }
    }

    @Test void missingRawMaterialStillUsesPurePlanner() {
        var s = snapshot(0, false, false); var r = compute(s, routing(s, Set.of(), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, r.inspection().status());
        assertNotNull(r.plan()); assertFalse(r.plan().feasible());
    }

    @Test void targetOutsideProjectionKeepsTypedRoute() {
        var o = snapshot(1, false, false);
        var e = snap(o.playerId(), 1, TARGET, o.availableItems(), Map.of(), new ImmutableRecipeGraph(Map.of()), false);
        var r = compute(e, routing(e, Set.of(), 512), 1);
        assertEquals(PureDemandTreeInspector.Status.TARGET_NOT_PROJECTED, r.inspection().status()); assertNull(r.plan());
    }

    @Test void mainThreadOnlySkipsPureSearchAndOutOfScopeForcedSelectionsAreIgnored() {
        var m = snapshot(1, true, false); assertNull(compute(m, routing(m, Set.of(), 512), 1).plan());
        var o = snapshot(1, false, false);
        var stale = snap(o.playerId(), 1, TARGET, o.availableItems(), Map.of(id("unrelated_material"), id("old_recipe")), o.recipeGraph(), false);
        assertNotNull(compute(stale, routing(stale, Set.of(), 512), 1).plan());
    }

    @Test void currentInputSelectionCannotBeDiscardedAsAnOutOfScopePreference() {
        var s = snapshot(1, false, true); var r = compute(s, routing(s, Set.of(), 512), 1);
        assertFalse(r.forcedRecipesProjected()); assertNull(r.plan());
    }

    @Test void routedPlanningUsesThePreparedForcedRecipeProjectionOnce() {
        MaterialRef wood = mcMat("oak_log"), planks = mcMat("oak_planks");
        var g = new ImmutableRecipeGraph(Map.of(planks, List.of(node(id("cheap"), planks, ing(1, wood)), node(id("forced"), planks, ing(1, wood)))));
        var s = snap(id("forced"), Map.of(new StackKey(Items.OAK_LOG, null), 1L), Map.of(PlanningPreferences.preferenceKey(planks), id("forced")), g);
        var r = compute(s, routing(s, Set.of(), 512), 1);
        assertNotNull(r.plan()); assertTrue(r.plan().feasible()); assertTrue(r.forcedRecipesProjected());
    }

    @Test void repeatQuantityAndNewInventoryAreNotReusedFromPreviousQuery() {
        var s1 = snapshot(1, false, false); assertFalse(compute(s1, routing(s1, Set.of(), 512), 2).plan().feasible());
        var s2 = snapshot(2, false, false); assertTrue(compute(s2, routing(s2, Set.of(), 512), 2).plan().feasible());
        assertTrue(compute(s1, routing(s1, Set.of(), 512), 1).plan().feasible());
    }

    @Test void routingPolicyCopiesMutableInputsAndDetectsChanges() {
        var stock = new LinkedHashMap<MaterialRef, Long>(); stock.put(IRON, 1L);
        var cats = new HashSet<ResourceLocation>();
        var rt = new AsyncPurePlanningService.RouteInputs(stock, 512, cats, Set.of(), Set.of());
        stock.clear(); cats.add(TARGET);
        assertEquals(Map.of(IRON, 1L), rt.available()); assertTrue(rt.catalystOutputs().isEmpty());
        assertTrue(rt.matchesPolicy(512, Set.of(), Set.of(), Set.of()));
        assertFalse(rt.matchesPolicy(513, Set.of(), Set.of(), Set.of()));
        assertFalse(rt.matchesPolicy(512, cats, Set.of(), Set.of()));
        assertFalse(rt.matchesPolicy(512, Set.of(), Set.of(TARGET), Set.of()));
        assertFalse(rt.matchesPolicy(512, Set.of(), Set.of(), Set.of(TARGET)));
        assertThrows(UnsupportedOperationException.class, () -> rt.available().clear());
    }

    @Test void sameSnapshotReusesTheOriginalProjectionAndKeepsItsValueSemantics() {
        var s = snapshot(2, false, false); var rt = routing(s, Set.of(), 512);
        var leg = new AsyncPurePlanningService.RouteInputs(ImmutableRecipeGraphProjector.projectAvailability(s.availableItems()), 512, Set.of(), Set.of(), Set.of());
        assertSame(rt.available(), rt.projectedAvailabilityFor(s)); assertNull(leg.projectedAvailabilityFor(s));
        assertEquals(leg, rt); assertEquals(leg.hashCode(), rt.hashCode()); assertEquals(leg.toString(), rt.toString());
        try (var proj = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
            var exp = compute(s, leg, 2);
            proj.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(s.availableItems()), times(1));
            proj.clearInvocations();
            assertEquals(exp, compute(s, rt, 2));
            proj.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(s.availableItems()), never());
        }
        assertEquals(Map.of(IRON, 2L), rt.available());
        assertThrows(UnsupportedOperationException.class, () -> rt.available().clear());
    }

    @Test void immutableExecutionSourceCanBeProjectedBeforeTheSnapshotIsCaptured() {
        var o = snapshot(1, false, false);
        var rt = AsyncPurePlanningService.RouteInputs.fromItems(o.availableItems(), 512, Set.of(), Set.of(), Set.of());
        var cap = snap(o.playerId(), 2, TARGET, o.availableItems(), Map.of(), o.recipeGraph(), false);
        assertSame(o.availableItems(), cap.availableItems()); assertSame(rt.available(), rt.projectedAvailabilityFor(cap));
        assertTrue(compute(cap, rt, 1).plan().feasible()); assertEquals(Map.of(IRON, 1L), rt.available());
    }

    @Test void differentRoutingStockNeverReplacesTheSearchSnapshotOrItsMissingMaterials() {
        for (int c : List.of(0, 1)) {
            var s = snapshot(c, false, false); var rt = routing(snapshot(1 - c, false, false), Set.of(), 512);
            var leg = new AsyncPurePlanningService.RouteInputs(new LinkedHashMap<>(rt.available()), 512, Set.of(), Set.of(), Set.of());
            assertNull(rt.projectedAvailabilityFor(s));
            var act = compute(s, rt, 1); assertEquals(compute(s, leg, 1), act); assertNotNull(act.plan());
            assertEquals(c == 1, act.plan().feasible()); assertEquals(c == 1, act.plan().missing().isEmpty());
        }
    }

    @Test void mutableOrEqualButDistinctSourcesCannotEnableProjectionReuse() {
        var o = snapshot(1, false, false); var src = new HashMap<>(o.availableItems());
        var rt = AsyncPurePlanningService.RouteInputs.fromItems(src, 512, Set.of(), Set.of(), Set.of());
        var s = snap(o.playerId(), 1, TARGET, src, Map.of(), o.recipeGraph(), false);
        assertEquals(src, s.availableItems()); assertNotSame(src, s.availableItems()); assertNull(rt.projectedAvailabilityFor(s));
        src.clear(); assertEquals(Map.of(IRON, 1L), rt.available());
        var act = compute(s, rt, 2); assertNotNull(act.plan()); assertFalse(act.plan().feasible()); assertFalse(act.plan().missing().isEmpty());
        assertEquals(1L, s.availableItems().get(new StackKey(Items.IRON_INGOT, null)));
    }

    @Test void nbtHashCollisionsKeepVariantOrderAndIndependentLedgers() {
        MaterialRef f = new MaterialRef(IRON.itemId(), "{variant:\"Aa\"}"), sec = new MaterialRef(IRON.itemId(), "{variant:\"BB\"}");
        assertNotEquals(f, sec); assertEquals(f.hashCode(), sec.hashCode());
        var tgt = node(TARGET, RESULT, new IngredientRef(List.of(IRON), 1, NbtMatchMode.ANY), ing(1, f));
        var items = new LinkedHashMap<StackKey, Long>();
        items.put(new StackKey(Items.IRON_INGOT, sec.nbt()), 1L); items.put(new StackKey(Items.IRON_INGOT, f.nbt()), 1L);
        items.put(new StackKey(Items.DIRT, null), 0L); items.put(new StackKey(Items.STONE, null), Long.MAX_VALUE);
        var s = snap(TARGET, items, Map.of(), new ImmutableRecipeGraph(Map.of(RESULT, List.of(tgt))));
        var rt = routing(s, Set.of(), 512);
        var leg = new AsyncPurePlanningService.RouteInputs(ImmutableRecipeGraphProjector.projectAvailability(s.availableItems()), 512, Set.of(), Set.of(), Set.of());
        var order = List.copyOf(leg.available().entrySet());
        assertSame(rt.available(), rt.projectedAvailabilityFor(s)); assertEquals(order, List.copyOf(rt.available().entrySet()));
        for (int rep : List.of(1, 2)) {
            var act = compute(s, rt, rep); assertEquals(compute(s, leg, rep), act); assertNotNull(act.plan());
            assertEquals(rep == 1, act.plan().feasible()); assertEquals(order, List.copyOf(rt.available().entrySet()));
        }
    }

    @Test void cancelledJobDoesNotLeaveLookupScopeOrTurnIntoMissingMaterials() {
        var s = snapshot(1, false, false); Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class, () -> compute(s, routing(s, Set.of(), 512), 1)); }
        finally { Thread.interrupted(); }
        assertFalse(PlanningLookupCache.isActive());
        assertTrue(compute(s, routing(s, Set.of(), 512), 1).plan().feasible());
    }

    @Test void nodeLimitOnlyRoutesToBackgroundRatherThanRejectingTheSearch() {
        MaterialRef miss = mcMat("gold_ingot"), mid = mcMat("gold_block");
        var g = new ImmutableRecipeGraph(Map.of(RESULT, List.of(node(TARGET, RESULT, ing(1, mid))),
                miss, List.of(node(id("gold"), miss, ing(1, IRON))), mid, List.of(node(id("block"), mid, ing(1, miss)))));
        var s = snap(TARGET, Map.of(new StackKey(Items.IRON_INGOT, null), 1L), Map.of(), g);
        var r = compute(s, routing(s, Set.of(), 1), 1);
        assertEquals(PureDemandTreeInspector.Status.NODE_LIMIT, r.inspection().status()); assertNotNull(r.plan()); assertTrue(r.plan().feasible());
    }

    @Test void frozenStockProjectionRemainsOnTheSubmissionThreadAtTheSizeBoundary() throws Exception {
        for (int size : new int[]{8, 128, 512, 513, 1_024, 4_096}) {
            var items = new LinkedHashMap<StackKey, Long>();
            items.put(StackKey.plain(Items.IRON_INGOT), 1L);
            for (int i = 1; i < size; i++) items.put(new StackKey(Items.STONE, "{v:" + i + "}"), 1L);
            var ordinary = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1));
            assertNotNull(ordinary);
            var catalog = new ImmutableRecipeGraph(Map.of(RESULT, List.of(node(TARGET, RESULT, ordinary))));
            var snapshot = snap(TARGET, items, Map.of(), catalog);
            var input = routing(snapshot, Set.of(), 512);
            var handoffs = new LinkedBlockingQueue<Runnable>();
            var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
            try (var coordinator = new AsyncPlanningCoordinator(1);
                 var projection = mockStatic(ImmutableRecipeGraphProjector.class, CALLS_REAL_METHODS)) {
                var service = new AsyncPurePlanningService(coordinator);
                service.submitRouted(snapshot, input, 1, handoffs::add, 30, 1000, 100, 5000,
                        ignored -> fail("旧回调不能发布"), failure -> fail(failure));
                projection.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(anyMap()), times(1));
                Runnable handoff = handoffs.poll(5, TimeUnit.SECONDS);
                assertNotNull(handoff);
                var duplicate = routing(snapshot, Set.of(), 512);
                service.submitRouted(snapshot, duplicate, 1, handoffs::add, 30, 1000, 100, 5000,
                        result::set, failure -> fail(failure));
                // 小库和大库都在原提交线程冻结，不能把普通材料的准备工作计入后台搜索预算。
                projection.verify(() -> ImmutableRecipeGraphProjector.projectAvailability(anyMap()), times(2));
                handoff.run();
                assertTrue(result.get().plan().feasible());
            }
        }
    }

    @Test void activeRequestSharingComparesFrozenStockValuesInTheirOriginalOrder() throws Exception {
        var snapshot = snapshot(1, false, false);
        var mutable = new LinkedHashMap<StackKey, Long>();
        mutable.put(new StackKey(Items.IRON_INGOT, null), 1L);
        mutable.put(new StackKey(Items.PAPER, null), 2L);
        for (int i = 0; i < 512; i++) mutable.put(new StackKey(Items.STONE, "{v:" + i + "}"), 1L);
        var frozen = AsyncPurePlanningService.RouteInputs.fromItems(Map.copyOf(mutable), 512, Set.of(), Set.of(), Set.of());
        var same = new LinkedHashMap<>(frozen.available());
        var reversed = new LinkedHashMap<MaterialRef, Long>();
        var ordered = new ArrayList<>(same.entrySet());
        Collections.reverse(ordered);
        for (var entry : ordered) reversed.put(entry.getKey(), entry.getValue());
        assertSharing(snapshot, frozen, new AsyncPurePlanningService.RouteInputs(
                same, 512, Set.of(), Set.of(), Set.of()), true);
        assertSharing(snapshot, frozen, new AsyncPurePlanningService.RouteInputs(
                reversed, 512, Set.of(), Set.of(), Set.of()), false);

        var mutableBefore = AsyncPurePlanningService.RouteInputs.fromItems(mutable, 512, Set.of(), Set.of(), Set.of());
        mutable.put(new StackKey(Items.PAPER, null), 3L);
        var mutableAfter = AsyncPurePlanningService.RouteInputs.fromItems(mutable, 512, Set.of(), Set.of(), Set.of());
        assertSharing(snapshot, mutableBefore, mutableAfter, false);
        var changed = AsyncPurePlanningService.RouteInputs.fromItems(Map.copyOf(mutable), 512, Set.of(), Set.of(), Set.of());
        assertSharing(snapshot, frozen, changed, false);
    }

    @Test void collisionCannotMakeDistinctFrozenStockOrdersInterchangeable() throws Exception {
        var firstKey = new StackKey(Items.STONE, "{v:Aa}");
        var secondKey = new StackKey(Items.STONE, "{v:BB}");
        assertNotEquals(firstKey, secondKey);
        assertEquals(firstKey.hashCode(), secondKey.hashCode());
        var normal = new LinkedHashMap<StackKey, Long>();
        normal.put(firstKey, 1L);
        normal.put(secondKey, 1L);
        var swapped = new LinkedHashMap<StackKey, Long>();
        swapped.put(secondKey, 1L);
        swapped.put(firstKey, 1L);
        for (int i = 0; i < 512; i++) {
            var key = new StackKey(Items.STONE, "{n:" + i + "}");
            normal.put(key, 1L);
            swapped.put(key, 1L);
        }
        var snapshot = snapshot(1, false, false);
        var initial = AsyncPurePlanningService.RouteInputs.fromItems(Map.copyOf(normal), 512, Set.of(), Set.of(), Set.of());
        var equal = AsyncPurePlanningService.RouteInputs.fromItems(Map.copyOf(normal), 512, Set.of(), Set.of(), Set.of());
        var different = AsyncPurePlanningService.RouteInputs.fromItems(Map.copyOf(swapped), 512, Set.of(), Set.of(), Set.of());
        assertEquals(initial.available(), different.available());
        assertNotEquals(List.copyOf(initial.available().keySet()), List.copyOf(different.available().keySet()));
        assertSharing(snapshot, initial, equal, true);
        assertSharing(snapshot, initial, different, false);
    }

    private static void assertSharing(PlanningSnapshot snapshot, AsyncPurePlanningService.RouteInputs first,
                                      AsyncPurePlanningService.RouteInputs second, boolean expected) throws Exception {
        var handoffs = new LinkedBlockingQueue<Runnable>();
        var result = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            var service = new AsyncPurePlanningService(coordinator);
            service.submitRouted(snapshot, first, 1, handoffs::add, 30, 1000, 100, 5000,
                    ignored -> fail("旧回调不能发布"), ignored -> {});
            Runnable old = handoffs.poll(5, TimeUnit.SECONDS);
            assertNotNull(old);
            service.submitRouted(snapshot, second, 1, handoffs::add, 30, 1000, 100, 5000,
                    result::set, failure -> fail(failure));
            old.run();
            assertEquals(expected, result.get() != null);
            if (!expected) {
                for (int i = 0; i < 2 && result.get() == null; i++) {
                    Runnable pending = handoffs.poll(5, TimeUnit.SECONDS);
                    assertNotNull(pending);
                    pending.run();
                }
            }
            assertSame(second, result.get().routing());
        }
    }

    @Test void separateRoutedRequestsKeepTheirOwnHandoffs() throws Exception {
        var cb = new LinkedBlockingQueue<Runnable>(); var s = snapshot(1, false, false);
        var latest = snap(s.playerId(), 2, TARGET, s.availableItems(), Map.of(), s.recipeGraph(), false);
        var res = new AtomicReference<AsyncPurePlanningService.RoutedPlan>(); var fail = new AtomicReference<Throwable>();
        try (var coord = new AsyncPlanningCoordinator(1)) {
            var svc = new AsyncPurePlanningService(coord); var rt = routing(s, Set.of(), 512);
            svc.submitRouted(s, rt, 1, cb::add, 30, 1000, 100, 1500, res::set, fail::set);
            Runnable h1 = cb.poll(5, TimeUnit.SECONDS); assertNotNull(h1);
            var leg = new AsyncPurePlanningService.RouteInputs(new LinkedHashMap<>(rt.available()), 512, Set.of(), Set.of(), Set.of());
            assertNull(leg.projectedAvailabilityFor(latest));
            svc.submitRouted(latest, leg, 1, cb::add, 30, 1000, 100, 1500, res::set, fail::set);
            h1.run(); assertNull(fail.get()); assertEquals(1, res.get().snapshot().requestGeneration());
            Runnable h2 = cb.poll(5, TimeUnit.SECONDS); assertNotNull(h2); h2.run();
            assertEquals(2, res.get().snapshot().requestGeneration()); assertTrue(cb.isEmpty());
        }
    }

    @Test void cancellationBeforeHandoffDoesNotPublishCompletedPlan() throws Exception {
        var cb = new LinkedBlockingQueue<Runnable>(); var s = snapshot(1, false, false);
        var res = new AtomicReference<AsyncPurePlanningService.RoutedPlan>(); var fail = new AtomicReference<Throwable>();
        try (var coord = new AsyncPlanningCoordinator(1)) {
            new AsyncPurePlanningService(coord).submitRouted(s, routing(s, Set.of(), 512), 1, cb::add, 30, 1000, 100, 1500, res::set, fail::set);
            Runnable h = cb.poll(5, TimeUnit.SECONDS); assertNotNull(h);
            coord.cancel(s.playerId()); h.run();
            Runnable c = cb.poll(5, TimeUnit.SECONDS); assertNotNull(c); c.run();
            assertNull(res.get()); assertInstanceOf(CancellationException.class, fail.get());
        }
    }

    @Test void changedRoutingPolicyCannotShareOldComputedPlan() throws Exception {
        var cb = new LinkedBlockingQueue<Runnable>(); var s = snapshot(0, false, false);
        var res = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        try (var coord = new AsyncPlanningCoordinator(1)) {
            var svc = new AsyncPurePlanningService(coord);
            svc.submitRouted(s, routing(s, Set.of(), 512), 1, cb::add, 30, 1000, 100, 1500, res::set, f -> {});
            Runnable old = cb.poll(5, TimeUnit.SECONDS); assertNotNull(old);
            svc.submitRouted(s, routing(s, Set.of(IRON.itemId()), 512), 1, cb::add, 30, 1000, 100, 1500, res::set, f -> fail(f));
            old.run(); assertNull(res.get());
            for (int i = 0; i < 2; i++) { Runnable r = cb.poll(5, TimeUnit.SECONDS); assertNotNull(r); r.run(); }
            assertNotNull(res.get()); assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, res.get().plan().feasibility());
            assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, res.get().inspection().status());
        }
    }

    @Test void pureShortageDoesNotHideTypedAlternativeBehindAnExistingProducer() {
        var s = mixedProducerSnapshot(false); var r = compute(s, routing(s, Set.of(IRON.itemId()), 512), 1);
        assertNotNull(r.plan()); assertFalse(r.plan().feasible());
        assertEquals(PurePlanningCoverage.Status.GAP, r.coverage().status()); assertEquals(IRON, r.coverage().uncovered());
    }

    @Test void asynchronousHandoffPreservesCoverageAndOriginalFailure() throws Exception {
        var s = mixedProducerSnapshot(false); var cb = new LinkedBlockingQueue<Runnable>();
        var res = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        try (var coord = new AsyncPlanningCoordinator(1)) {
            new AsyncPurePlanningService(coord).submitRouted(s, routing(s, Set.of(IRON.itemId()), 512), 1, cb::add, 30, 1000, 100, 1500, res::set, f -> fail(f));
            Runnable h = cb.poll(5, TimeUnit.SECONDS); assertNotNull(h); assertNull(res.get()); h.run();
            assertNotNull(res.get().plan()); assertFalse(res.get().plan().feasible());
            assertEquals(PurePlanningCoverage.Status.GAP, res.get().coverage().status());
            assertEquals(IRON, res.get().coverage().uncovered()); assertEquals(s, res.get().snapshot());
        }
    }

    @Test void successfulPureRouteDoesNotFallBackForUnusedTypedAlternatives() {
        var s = mixedProducerSnapshot(true); var r = compute(s, routing(s, Set.of(IRON.itemId()), 512), 1);
        assertTrue(r.plan().feasible()); assertEquals(PurePlanningCoverage.Status.GAP, r.coverage().status());
    }

    @Test void normalRequestsKeepTheSamePlanWithoutCollectingCoverageDiagnostics() {
        for (boolean stocked : List.of(true, false)) {
            var s = mixedProducerSnapshot(stocked);
            var norm = AsyncPurePlanningService.RouteInputs.fromItems(s.availableItems(), 512, Set.of(), Set.of(), Set.of(IRON.itemId()));
            var p = compute(s, norm, 1); var dbg = compute(s, norm.withCoverageDiagnostics(), 1);
            assertEquals(PurePlanningCoverage.Probe.notChecked(), p.coverage());
            assertEquals(PurePlanningCoverage.Status.GAP, dbg.coverage().status());
            assertEquals(stocked, p.plan().feasible()); assertEquals(dbg.plan().steps(), p.plan().steps()); assertEquals(dbg.plan().missing(), p.plan().missing());
        }
    }

    @Test void unrelatedUnprojectedOutputDoesNotForceTypedPlanning() {
        var s = mixedProducerSnapshot(false); var r = compute(s, routing(s, Set.of(id("unrelated")), 512), 1);
        assertNotNull(r.plan()); assertFalse(r.plan().feasible()); assertEquals(PurePlanningCoverage.Status.COMPLETE, r.coverage().status());
    }

    @Test void routeProbeDoesNotBuildADiscardedPartialTreeAfterItsDeadline() {
        var s = mixedProducerSnapshot(false);
        var p = PureRecipePlanner.resolve(s.recipeGraph(), Map.of(), s.recipeGraph().recipesById().get(TARGET).inputs(), 30, 1000, 100, 1L, () -> 2L, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, p.status()); assertTrue(p.steps().isEmpty()); assertNull(p.materialFlow()); assertFalse(p.feasible());
    }

    @Test void coverageProbeBudgetCannotTurnAnUnknownTypedRouteIntoAFalseShortage() {
        var u = PurePlanningCoverage.unprojectedDependency(mixedProducerSnapshot(false).recipeGraph(), TARGET, Set.of(IRON.itemId()), Map.of(), PlanningPreferences.empty(), System.nanoTime() - 1L);
        assertNotNull(u.uncovered()); assertEquals(PurePlanningCoverage.Status.UNCERTAIN, u.status());
    }

    @Test void unfinishedCoverageKeepsItsStatusAlongsideThePureResult() {
        var s = mixedProducerSnapshot(false); var unc = new PurePlanningCoverage.Probe(IRON, PurePlanningCoverage.Status.UNCERTAIN);
        try (var cov = mockStatic(PurePlanningCoverage.class, CALLS_REAL_METHODS)) {
            cov.when(() -> PurePlanningCoverage.unprojectedDependency(any(), eq(TARGET), anySet(), anyMap(), any(), anyLong())).thenReturn(unc);
            var r = compute(s, routing(s, Set.of(IRON.itemId()), 512), 1);
            assertEquals(unc, r.coverage()); assertNotNull(r.plan()); assertFalse(r.plan().feasible());
            assertNotEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, r.inspection().status());
        }
    }

    @Test void explicitProjectedRecipeDoesNotFallBackToAnUnselectedProducer() {
        var b = mixedProducerSnapshot(false);
        var s = snap(b.playerId(), 1, TARGET, b.availableItems(), Map.of(IRON.itemId(), id("smelting")), b.recipeGraph(), false);
        var r = compute(s, routing(s, Set.of(IRON.itemId()), 512), 1);
        assertNotNull(r.plan()); assertFalse(r.plan().feasible());
    }

    @Test void sharedQuoteIsDebitedAcrossPortsAndReplayedBySource() {
        var src = id("shared_source"); var quote = DeepPlanningFixture.sharedOffers(src, 10, 1, Items.IRON_INGOT, Items.GOLD_INGOT);
        var iron = new StackKey(Items.IRON_INGOT, null); var gold = new StackKey(Items.GOLD_INGOT, null); var goldRef = mcMat("gold_ingot");
        for (int cnt : List.of(6, 4)) {
            var root = node(TARGET, RESULT, ing(6, IRON), ing(cnt, goldRef));
            var s = snap(TARGET, Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of(RESULT, List.of(root)))).withExtensionStock(quote, true);
            var r = compute(s, routing(s, Set.of(), 512), 1);
            assertNotNull(r.plan()); assertEquals(cnt == 4, r.plan().feasible());
            assertEquals(quote.covers(Map.of(iron, 6L, gold, (long) cnt), Map.of()), r.plan().feasible());
            if (cnt == 6) {
                assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, r.plan().failureReason());
                assertNull(r.plan().materialFlow());
                assertEquals(List.of(ing(2, goldRef)), r.plan().missing());
                var view = PlanGraphProjection.fromPureDraft(r.plan(), s.recipeGraph());
                assertNotNull(view);
                assertEquals(10L, view.extensionAmounts().values().stream().mapToLong(Long::longValue).sum());
                var bill = PlanMaterialSummary.buildGraphNetMaterials(view, Map.of());
                assertEquals(new PlanResponse.Availability(6, 6, 0),
                        bill.get(IngredientKey.of(Items.IRON_INGOT.getDefaultInstance())));
                assertEquals(new PlanResponse.Availability(6, 4, 2),
                        bill.get(IngredientKey.of(Items.GOLD_INGOT.getDefaultInstance())));
                continue;
            }
            assertEquals(List.of(new Share(src, iron, 6), new Share(src, gold, 4)), sharesOf(r.plan()));
            var g = PurePlanGraphAdapter.toInputGraph(r.plan(), Map.of(), List.of(
                    new ScaledIngredientSpec(Ingredient.of(Items.IRON_INGOT), 6, InputConsumption.consumed()),
                    new ScaledIngredientSpec(Ingredient.of(Items.GOLD_INGOT), 4, InputConsumption.consumed())));
            assertEquals(10, g.rootDemands().stream().flatMap(d -> d.allocations().stream())
                    .filter(a -> ((MaterialSource.InitialPool) a.source()).extensionId().equals(src)).mapToLong(a -> a.quantity()).sum());
            var lim = AsyncPurePlanningService.computeRouted(s, routing(s, Set.of(), 512), 1, 20, 1, 100, 5000).plan();
            assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, lim.status()); assertTrue(lim.missing().isEmpty()); assertNull(lim.materialFlow());
        }
    }

    @Test void failedQuotedRecipeRestoresBudgetForTheNextRecipe() {
        MaterialRef gold = mcMat("gold_ingot"), dia = mcMat("diamond");
        var target = node(TARGET, RESULT, ing(1, IRON));
        var imp = node(id("a_fails_after_quote"), IRON, ing(10, gold), ing(1, dia));
        var via = node(id("z_restored"), IRON, ing(10, gold));
        var g = new ImmutableRecipeGraph(Map.of(RESULT, List.of(target), IRON, List.of(imp, via)));
        var src = id("rollback_source"); var quote = DeepPlanningFixture.sharedOffers(src, 10, 1, Items.GOLD_INGOT);
        var prefs = new PlanningPreferences(Map.of(PlanningPreferences.preferenceKey(IRON).toString(), new RecipeChoice.Normal(imp.recipeId())), Map.of(), Set.of());
        var r = PureRecipePlanner.resolveWithSourceStock(g, Map.of(), target.inputs(), 20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), prefs, false, quote);
        assertTrue(r.feasible()); assertTrue(r.backtracks() > 0);
        assertEquals(List.of(via.recipeId()), r.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
        assertEquals(List.of(new Share(src, new StackKey(Items.GOLD_INGOT, null), 10)), sharesOf(r));
    }

    @Test void quotedAlternativeLeavesPhysicalStockForTheNextStrictDemand() {
        var gold = mcMat("gold_ingot");
        var root = node(TARGET, RESULT, ing(2, IRON, gold), new IngredientRef(List.of(IRON), 1, NbtMatchMode.STACK_IDENTITY));
        var src = id("quoted_alternative"); var quote = DeepPlanningFixture.sharedOffers(src, 2, 1, Items.GOLD_INGOT);
        var r = PureRecipePlanner.resolveWithSourceStock(new ImmutableRecipeGraph(Map.of(RESULT, List.of(root))), Map.of(IRON, 1L), root.inputs(),
                20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), false, quote);
        assertTrue(r.feasible());
        var uses = r.materialFlow().events().stream().filter(PureRecipePlanner.MaterialUse.class::isInstance).map(PureRecipePlanner.MaterialUse.class::cast).toList();
        assertEquals(List.of(new Share(src, new StackKey(Items.GOLD_INGOT, null), 2)), uses.get(0).sourceShares());
        assertEquals(Map.of(IRON, 1L), uses.get(1).materials());
    }

    @Test void limitedQuoteCombinesWithPartialProductionOfTheSameMaterial() {
        var ore = mcMat("iron_ore");
        var target = node(TARGET, RESULT, ing(10, IRON)); var smelt = node(id("quoted_partial_production"), IRON, ing(1, ore));
        var quote = DeepPlanningFixture.sharedOffers(id("partial_source"), 6, 1, Items.IRON_INGOT);
        var r = PureRecipePlanner.resolveWithSourceStock(new ImmutableRecipeGraph(Map.of(RESULT, List.of(target), IRON, List.of(smelt))),
                Map.of(ore, 4L), target.inputs(), 20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), false, quote);
        assertTrue(r.feasible());
        assertEquals(4L, r.steps().stream().mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        assertEquals(6L, sharesOf(r).stream().mapToLong(Share::count).sum());
    }

    @Test void quotedShortagePreviewMustNotCountAReusableCatalystTwice() {
        var catalyst = mcMat("stick");
        var gold = mcMat("gold_ingot");
        var goldBlock = mcMat("gold_block");
        var diamond = mcMat("diamond");
        var tool = new IngredientRef(List.of(catalyst), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);
        var first = node(id("quoted_first"), RESULT, ing(1, IRON), tool);
        var second = node(id("quoted_second"), goldBlock, ing(1, gold), tool);
        var graph = new ImmutableRecipeGraph(Map.of(RESULT, List.of(first), goldBlock, List.of(second)));
        var quote = DeepPlanningFixture.sharedOffers(id("preview_source"), 2, 1, Items.IRON_INGOT, Items.GOLD_INGOT);
        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(catalyst, 1L),
                List.of(ing(1, RESULT), ing(1, goldBlock), ing(1, diamond)), 20, 2000, 100,
                Long.MAX_VALUE, Set.of(), Map.of(), PlanningPreferences.empty(), true, quote);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(ing(1, diamond)), result.missing());
        assertTrue(result.previewTrace().hasExtensionAllocations());
        var view = PlanGraphProjection.fromPureDraft(result, graph);
        assertNotNull(view);
        var bill = PlanMaterialSummary.buildGraphNetMaterials(view, Map.of(new StackKey(Items.STICK, null), 1L));
        assertEquals(new PlanResponse.Availability(1, 1, 0),
                bill.get(IngredientKey.of(Items.STICK.getDefaultInstance())),
                "两个步骤可以复用同一根催化剂，扩展来源缺料树不能额外报缺");
    }

    @Test void quotedRecursiveShortageProvesMissingInsteadOfHittingSearchLimit() {
        var coal = mcMat("coal");
        var charcoal = mcMat("charcoal");
        var redstone = mcMat("redstone");
        var glowstone = mcMat("glowstone_dust");
        var blaze = mcMat("blaze_powder");
        var diamond = mcMat("diamond");
        var stone = new IngredientRef(List.of(mcMat("stick")), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);

        var coalToAlch = node(id("coal_to_alch"), charcoal, ing(4, coal), stone);
        var alchToCoal = new RecipeNode(id("alch_to_coal"), coal, 4, List.of(ing(1, charcoal), stone));
        var altAlch = node(id("alt_alch"), charcoal, ing(1, diamond), stone);
        var alchToMobius = node(id("alch_to_mobius"), redstone, ing(4, charcoal), stone);
        var mobiusToAlch = new RecipeNode(id("mobius_to_alch"), charcoal, 4, List.of(ing(1, redstone), stone));
        var altMobius = node(id("alt_mobius"), redstone, ing(1, blaze), stone);
        var mobiusToAeternalis = node(id("mobius_to_aeternalis"), glowstone, ing(4, redstone), stone);
        var aeternalisToMobius = new RecipeNode(id("aeternalis_to_mobius"), redstone, 4, List.of(ing(1, glowstone), stone));

        var graph = new ImmutableRecipeGraph(Map.of(
                coal, List.of(alchToCoal),
                charcoal, List.of(coalToAlch, mobiusToAlch, altAlch),
                redstone, List.of(alchToMobius, aeternalisToMobius, altMobius),
                glowstone, List.of(mobiusToAeternalis)));
        var prefs = new PlanningPreferences(Map.of(
                PlanningPreferences.preferenceKey(charcoal).toString(), new RecipeChoice.Normal(coalToAlch.recipeId()),
                PlanningPreferences.preferenceKey(redstone).toString(), new RecipeChoice.Normal(alchToMobius.recipeId())),
                Map.of(), Set.of());
        // 余额只够买 2 份煤炭，远不足合成 1 份终极燃料所需的 64 份煤炭。
        var quote = DeepPlanningFixture.sharedOffers(id("emc_source"), 2, 1, Items.COAL);

        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(mcMat("stick"), 1L),
                mobiusToAeternalis.inputs(), 32, 300, 100, Long.MAX_VALUE,
                Set.of(glowstone), Map.of(), prefs, true, quote);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertTrue(result.expandedStates() < 100, "应通过供给上界提前证明缺料，而不是耗尽搜索状态");
        assertNotNull(result.previewTrace());
        var view = PlanGraphProjection.fromPureDraft(result, graph);
        assertNotNull(view);
        assertTrue(view.nodes().size() >= 2, "缺料预览应展开多级中间合成步骤");
    }

    @Test void quotedSharedBudgetDoesNotFalselyProveShortageWhenAlternativeFits() {
        var gold = mcMat("gold_ingot");
        var diamond = mcMat("diamond");
        var target = node(TARGET, RESULT, ing(1, IRON));
        var badPreferred = node(id("pref_needs_both"), IRON, ing(1, gold), ing(1, diamond));
        var goodFallback = node(id("alt_needs_gold_only"), IRON, ing(1, gold));
        var graph = new ImmutableRecipeGraph(Map.of(
                RESULT, List.of(target),
                IRON, List.of(badPreferred, goodFallback)));
        var prefs = new PlanningPreferences(Map.of(
                PlanningPreferences.preferenceKey(IRON).toString(), new RecipeChoice.Normal(badPreferred.recipeId())),
                Map.of(), Set.of());
        // 共享池余额 10，金锭和钻石单价均为 8：各自独立上界为 1，但共享余额只能买其中一个。
        var quote = DeepPlanningFixture.sharedOffers(id("shared_emc"), 10, 8, Items.GOLD_INGOT, Items.DIAMOND);

        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(), target.inputs(),
                20, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), prefs, true, quote);

        assertTrue(result.feasible(), "共享余额不足以同时满足失败分支时，不能误杀可行的备选分支");
        assertEquals(List.of(goodFallback.recipeId()),
                result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
    }

    @Test void quotedNestedPreferredRecipeRetriesWithRemainingWholeOrderBudget() {
        var mid = mcMat("gold_ingot");
        var leaf = mcMat("copper_ingot");
        var nugget = mcMat("iron_nugget");
        var dead = mcMat("nether_star");

        // 外层和内层均为首选配方且各有无解备选，使内层首选局部预算被压到 1 步。
        var prefOuter = node(id("pref_outer"), RESULT, ing(1, mid));
        var altOuter = node(id("alt_outer"), RESULT, ing(1, dead));
        var prefMid = node(id("pref_mid"), mid, ing(1, leaf));
        var altMid = node(id("alt_mid"), mid, ing(1, dead));
        var leafChain = node(id("leaf_step"), leaf, ing(1, nugget));
        var nuggetStep1 = node(id("nugget_dead_1"), nugget, ing(1, dead));
        var nuggetStep2 = node(id("nugget_dead_2"), nugget, ing(2, dead));
        var nuggetStep3 = node(id("nugget_ok"), nugget, ing(1, IRON));

        var graph = new ImmutableRecipeGraph(Map.of(
                RESULT, List.of(prefOuter, altOuter),
                mid, List.of(prefMid, altMid),
                leaf, List.of(leafChain),
                nugget, List.of(nuggetStep1, nuggetStep2, nuggetStep3)));
        var prefs = new PlanningPreferences(Map.of(
                PlanningPreferences.preferenceKey(RESULT).toString(), new RecipeChoice.Normal(prefOuter.recipeId()),
                PlanningPreferences.preferenceKey(mid).toString(), new RecipeChoice.Normal(prefMid.recipeId())),
                Map.of(), Set.of());
        var quote = DeepPlanningFixture.sharedOffers(id("retry_emc"), 5, 1, Items.IRON_INGOT);

        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(), List.of(ing(1, RESULT)),
                20, 64, 100, Long.MAX_VALUE, Set.of(), Map.of(), prefs, true, quote);

        assertTrue(result.feasible(), "首选分支因局部预算被截断且备选无解时，应使用剩余总额度补搜成功");
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
    }

    @Test void quotedSearchLimitBuildsReadOnlyDraftWithoutConfirmedMissing() {
        var coal = mcMat("coal");
        var charcoal = mcMat("charcoal");
        var redstone = mcMat("redstone");
        var dead = mcMat("nether_star");
        var step1 = node(id("draft_step_1"), RESULT, ing(1, redstone));
        var step2 = node(id("draft_step_2"), redstone, ing(1, charcoal));
        var step3a = node(id("draft_step_3a"), charcoal, ing(1, dead));
        var step3b = node(id("draft_step_3b"), charcoal, ing(2, dead));
        var step3c = node(id("draft_step_3c"), charcoal, ing(1, coal));
        var graph = new ImmutableRecipeGraph(Map.of(
                RESULT, List.of(step1),
                redstone, List.of(step2),
                charcoal, List.of(step3a, step3b, step3c)));
        var quote = DeepPlanningFixture.sharedOffers(id("draft_emc"), 10, 1, Items.COAL);

        // 搜索上限故意极小，触发 SEARCH_LIMIT，但允许在诊断预算内构建只读草稿树。
        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(), step1.inputs(),
                20, 2, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), true, quote);

        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status());
        assertTrue(result.missing().isEmpty(), "未确认可行性时，不能把诊断路线缺口写入整单缺料");
        assertNotNull(result.previewTrace(), "搜索达上限时仍应生成展示用草稿轨迹");
        var view = PlanGraphProjection.fromPureDraft(result, graph);
        assertNotNull(view);
        assertFalse(view.nodes().isEmpty(), "草稿树应保留展开的中间合成步骤");
    }

    @Test void largeQuotedCatalogStillProvesMissingRootWithoutExhaustingProofWork() {
        var coal = mcMat("coal");
        var charcoal = mcMat("charcoal");
        var redstone = mcMat("redstone");
        var unavailable = mcMat("nether_star");
        // 根 1 有可解但会反复拆批/回溯的分支，根 2 必缺且无任何配方或报价；
        // 若根缺料证明因扫描上千个无关报价耗光局部预算，搜索会在根 1 上耗尽状态撞 SEARCH_LIMIT。
        var m1 = node(id("large_branch_1"), charcoal, ing(1, coal));
        var m2 = node(id("large_branch_2"), charcoal, ing(2, coal));
        var m3 = node(id("large_branch_3"), charcoal, ing(3, coal));
        var r1 = node(id("large_mid_1"), redstone, ing(1, charcoal));
        var r2 = node(id("large_mid_2"), redstone, ing(2, charcoal));
        var r3 = node(id("large_mid_3"), redstone, ing(3, charcoal));
        var target = node(TARGET, RESULT, ing(4, redstone), ing(1, unavailable));
        var graph = new ImmutableRecipeGraph(Map.of(
                RESULT, List.of(target),
                redstone, List.of(r1, r2, r3),
                charcoal, List.of(m1, m2, m3)));

        // 模拟后期转化桌已解锁上千种无关 EMC 物品。
        Set<Item> excluded = Set.of(Items.AIR, Items.COAL, Items.CHARCOAL, Items.REDSTONE,
                Items.NETHER_STAR, Items.IRON_BLOCK);
        List<Item> catalog = new ArrayList<>(800);
        for (Item item : BuiltInRegistries.ITEM) {
            if (excluded.contains(item)) continue;
            catalog.add(item);
            if (catalog.size() >= 800) break;
        }
        var quote = DeepPlanningFixture.sharedOffers(id("large_emc"), 100_000, 1, catalog.toArray(Item[]::new));

        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(coal, 100L), target.inputs(),
                20, 60, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(), PlanningPreferences.empty(), true, quote);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status(),
                "大量无关扩展报价不应把根缺料证明预算耗光导致退化为 SEARCH_LIMIT");
        assertTrue(result.missing().contains(ing(1, unavailable)));
    }

    @Test void sharedIntermediateMissingBranchesMergeIntoSingleProducerStep() {
        var raw = mcMat("coal");
        var mid = mcMat("charcoal");
        var left = mcMat("redstone");
        var right = mcMat("glowstone_dust");
        var midRecipe = node(id("shared_mid"), mid, ing(2, raw));
        var leftRecipe = node(id("shared_left"), left, ing(1, mid));
        var rightRecipe = node(id("shared_right"), right, ing(1, mid));
        var graph = new ImmutableRecipeGraph(Map.of(
                mid, List.of(midRecipe),
                left, List.of(leftRecipe),
                right, List.of(rightRecipe)));

        var result = PureRecipePlanner.resolve(graph, Map.of(),
                List.of(ing(1, left), ing(1, right)), 20);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertNotNull(result.previewTrace());
        var midSteps = result.steps().stream()
                .filter(step -> step.recipeId().equals(midRecipe.recipeId()))
                .toList();
        assertEquals(1, midSteps.size(), "相同中间缺料分支应合并为单个生产步骤");
        assertEquals(2L, midSteps.get(0).batches());
        assertEquals(List.of(ing(4, raw)), result.missing());
    }

    @Test void fromPureDraftRejectsPreviewTraceContainingPendingDemands() {
        var coal = mcMat("coal");
        var charcoal = mcMat("charcoal");
        var stepRecipe = node(id("pending_step"), charcoal, ing(1, coal));
        var graph = new ImmutableRecipeGraph(Map.of(charcoal, List.of(stepRecipe)));
        var pendingInput = new PureRecipePlanner.PreviewDemand(coal, 1L, DemandRole.CONSUMED, -1, false, null, true);
        var rootDemand = new PureRecipePlanner.PreviewDemand(charcoal, 1L, DemandRole.CONSUMED, 0);
        var trace = new PureRecipePlanner.PreviewTrace(
                List.of(List.of(pendingInput)), List.of(rootDemand), List.of(ing(1, charcoal)));
        var result = new PureRecipePlanner.Result(
                PureRecipePlanner.Feasibility.INFEASIBLE,
                List.of(new PureRecipePlanner.PlannedStep(stepRecipe.recipeId(), 1L, charcoal)),
                List.of(), Map.of(), List.of(), PureRecipePlanner.Status.UNRESOLVABLE,
                1, 0, 0, PureRecipePlanner.FailureReason.MISSING_INPUTS, null, trace, null, null);

        assertNull(PlanGraphProjection.fromPureDraft(result, graph),
                "含未展开 pending 输入的轨迹不能被投影为已分配的初始库存边");
    }

    @Test void quotedReverseConversionRoutesStillSolveWithoutHittingSearchLimit() {
        var coal = mcMat("coal");
        var charcoal = mcMat("charcoal");
        var redstone = mcMat("redstone");
        var glowstone = mcMat("glowstone_dust");
        var stone = new IngredientRef(List.of(mcMat("stick")), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);
        var coalToAlch = node(id("rev_coal_to_alch"), charcoal, ing(2, coal), stone);
        var alchToCoal = new RecipeNode(id("rev_alch_to_coal"), coal, 2, List.of(ing(1, charcoal), stone));
        var alchToMobius = node(id("rev_alch_to_mobius"), redstone, ing(2, charcoal), stone);
        var mobiusToAlch = new RecipeNode(id("rev_mobius_to_alch"), charcoal, 2, List.of(ing(1, redstone), stone));
        var mobiusToAet = node(id("rev_mobius_to_aet"), glowstone, ing(2, redstone), stone);
        var aetToMobius = new RecipeNode(id("rev_aet_to_mobius"), redstone, 2, List.of(ing(1, glowstone), stone));
        var target = node(TARGET, RESULT, ing(1, glowstone), stone);
        var graph = new ImmutableRecipeGraph(Map.of(
                RESULT, List.of(target),
                coal, List.of(alchToCoal),
                charcoal, List.of(mobiusToAlch, coalToAlch),
                redstone, List.of(aetToMobius, alchToMobius),
                glowstone, List.of(mobiusToAet)));
        var quote = DeepPlanningFixture.sharedOffers(id("emc_source"), 10, 1, Items.COAL);

        var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(mcMat("stick"), 1L),
                target.inputs(), 32, 500, 100, Long.MAX_VALUE, Set.of(RESULT), Map.of(),
                PlanningPreferences.empty(), true, quote);

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertTrue(result.feasible());
        assertEquals(8L, sharesOf(result).stream().mapToLong(Share::count).sum());
    }

    private static PlanningSnapshot mixedProducerSnapshot(boolean stocked) {
        var g = new ImmutableRecipeGraph(Map.of(RESULT, List.of(node(TARGET, RESULT, ing(1, mcMat("echo_shard")), ing(2, IRON))),
                IRON, List.of(node(id("smelting"), IRON, ing(1, mcMat("iron_ore"))))));
        return snap(TARGET, stocked ? Map.of(new StackKey(Items.IRON_ORE, null), 2L, new StackKey(Items.ECHO_SHARD, null), 1L) : Map.of(), Map.of(), g);
    }

    private static AsyncPurePlanningService.RoutedPlan compute(PlanningSnapshot s, AsyncPurePlanningService.RouteInputs rt, int rep) {
        return PlanningThreadContext.runInBackground(() -> AsyncPurePlanningService.computeRouted(s, rt, rep, 30, 1000, 100, 1500));
    }

    private static AsyncPurePlanningService.RouteInputs routing(PlanningSnapshot s, Set<ResourceLocation> inc, int nodes) {
        var in = AsyncPurePlanningService.RouteInputs.fromItems(s.availableItems(), nodes, Set.of(), Set.of(), inc);
        return inc.isEmpty() ? in : in.withCoverageDiagnostics();
    }

    private static PlanningSnapshot snapshot(int count, boolean mainOnly, boolean forced) {
        var g = new ImmutableRecipeGraph(Map.of(RESULT, List.of(node(TARGET, RESULT, ing(1, IRON)))));
        return snap(UUID.randomUUID(), 1, TARGET, count > 0 ? Map.of(new StackKey(Items.IRON_INGOT, null), (long) count) : Map.of(),
                forced ? Map.of(IRON.itemId(), TARGET) : Map.of(), g, mainOnly);
    }
}
