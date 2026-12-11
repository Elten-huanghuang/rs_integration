package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PlannerCapacityTest extends BootstrapTest {
    private record Scenario(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock, List<IngredientRef> roots) {}

    private static ResourceLocation id(String name) { return ResourceLocation.fromNamespaceAndPath("capacity_test", name); }
    private static MaterialRef mat(String name) { return new MaterialRef(id(name), ""); }
    private static MaterialRef mat(String name, String snbt) { return new MaterialRef(id(name), snbt); }
    private static IngredientRef need(MaterialRef m, long c) { return new IngredientRef(List.of(m), c); }
    private static IngredientRef any(MaterialRef m, long c) { return new IngredientRef(List.of(m), c, NbtMatchMode.ANY); }
    private static IngredientRef anyOf(long c, MaterialRef... ms) { return new IngredientRef(List.of(ms), c, NbtMatchMode.ANY); }
    private static IngredientRef partial(MaterialRef m, long c) { return new IngredientRef(List.of(m), c, NbtMatchMode.PARTIAL); }
    private static RecipeNode rec(String name, MaterialRef out, long count, IngredientRef... ins) { return new RecipeNode(id(name), out, count, List.of(ins)); }
    private static RecipeNode withSide(RecipeNode r, MaterialRef side) {
        return new RecipeNode(r.recipeId(), r.output(), r.outputCount(), r.inputs(), r.modTypeId(), r.recipeTypeId(),
                r.magicCosts(), false, false, Map.of(r.output(), r.outputCount(), side, 1L));
    }
    private static RecipeNode copyWithId(RecipeNode r, ResourceLocation newId) {
        return new RecipeNode(newId, r.output(), r.outputCount(), r.inputs(), r.modTypeId(), r.recipeTypeId(),
                r.magicCosts(), r.hasFluidOutputs(), r.dynamicIdentityTargetable(), r.guaranteedOutputs());
    }
    private static long batchesOf(PureRecipePlanner.Result r, String name) {
        ResourceLocation target = id(name);
        return r.steps().stream().filter(s -> s.recipeId().equals(target)).mapToLong(PureRecipePlanner.PlannedStep::batches).sum();
    }
    private static long countOf(PureRecipePlanner.Result r, String name) {
        ResourceLocation target = id(name);
        return r.steps().stream().filter(s -> s.recipeId().equals(target)).count();
    }
    private static PureRecipePlanner.Result plan(Scenario s, int maxSteps) {
        var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), maxSteps, 200_000, 8_192);
        assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
        return r;
    }
    private static DeterministicRecipePlanner.Plan aggregate(Scenario s, int maxSteps) {
        return DeterministicRecipePlanner.tryPlan(s.graph(), s.stock(), s.roots(), Set.of(), Map.of(), PlanningPreferences.empty(), maxSteps, 200_000, () -> {});
    }
    private static void assertFlow(Scenario s, PureRecipePlanner.Result r) { RsiTestKit.assertPlannerFlow(s.stock(), r); }

    @Test void nbtMatchViewsTrackNewVariantsReservationsAndFailedBranchRestoration() {
        MaterialRef pat = mat("view_item", "{family:1}"), rare = mat("view_item", "{family:1,kind:\"rare\"}"),
                common = mat("view_item", "{family:1,kind:\"common\"}"), created = mat("view_item", "{family:1,kind:\"created\"}"),
                raw = mat("view_raw"), target = mat("view_target");
        IngredientRef broad = new IngredientRef(List.of(pat, pat, rare), 1, NbtMatchMode.PARTIAL);
        RecipeNode supply = rec("view_supply", created, 2, need(raw, 1)), good = rec("view_good", target, 1, broad),
                bad = rec("view_bad", target, 1, need(created, 1), need(common, 2)), commonSup = rec("view_common_supply", common, 1, need(raw, 1));
        Map<MaterialRef, Long> stock = Map.of(raw, 1L, common, 1L, rare, 1L);
        var graph = new ImmutableRecipeGraph(Map.of(target, List.of(good), created, List.of(supply)));
        Scenario produced = new Scenario(graph, stock, List.of(need(target, 1), need(created, 1), broad, need(rare, 1)));
        var res = plan(produced, 3);
        assertFlow(produced, res); assertTrue(res.remaining().isEmpty()); assertEquals(2, res.steps().size());

        var alt = new ImmutableRecipeGraph(Map.of(target, List.of(bad, good), created, List.of(supply), common, List.of(commonSup)));
        Scenario rollback = new Scenario(alt, stock, List.of(need(target, 1), need(rare, 1)));
        var prefs = new PlanningPreferences(Map.of(target.itemId().toString(), new RecipeChoice.Normal(bad.recipeId())), Map.of(), Set.of());
        var recRes = PureRecipePlanner.resolve(alt, stock, rollback.roots(), 20, 10_000, 8192, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), prefs);
        assertEquals(PureRecipePlanner.Status.SUCCESS, recRes.status());
        assertTrue(recRes.backtracks() > 0);
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(good.recipeId(), 1)), recRes.steps());
        assertEquals(Map.of(raw, 1L), recRes.remaining());
        assertFlow(rollback, recRes);

        var insuff = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()), Map.of(rare, 1L, common, 1L, MaterialRef.fluid(id("view_item")), 100L), List.of(broad.withCount(3)), 10);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, insuff.status());
        Scenario cat = new Scenario(new ImmutableRecipeGraph(Map.of()), stock, List.of(new IngredientRef(broad.alternatives(), 2, NbtMatchMode.PARTIAL, DemandRole.CATALYST), broad, need(rare, 1)));
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, PureRecipePlanner.resolve(cat.graph(), cat.stock(), cat.roots(), 10).status());
        Scenario stockedCat = new Scenario(cat.graph(), Map.of(raw, 1L, common, 2L, rare, 2L), cat.roots());
        assertFlow(stockedCat, plan(stockedCat, 10));
    }

    @Test void cachedNbtTotalsRemainExactAfterSaturatedSupplyAndReservedConsumption() {
        MaterialRef pat = mat("huge_view", "{family:1}"), first = mat("huge_view", "{family:1,v:1}"), second = mat("huge_view", "{family:1,v:2}");
        Scenario s = new Scenario(new ImmutableRecipeGraph(Map.of()), Map.of(first, Long.MAX_VALUE, second, 1L), List.of(partial(pat, Long.MAX_VALUE), need(first, 1)));
        var r = plan(s, 10);
        assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void branchingSnapshotsKeepDeepSearchAndMaterialFlowAcrossInputOrders() {
        for (int depth : new int[] {64, 256, 1000, 2000}) {
            for (int cands : new int[] {2, 6}) {
                for (boolean tokFirst : new boolean[] {true, false}) {
                    Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
                    Map<MaterialRef, Long> stock = new LinkedHashMap<>();
                    MaterialRef prev = mat("snapshot_raw"); stock.put(prev, 1L);
                    for (int i = 0; i < depth; i++) {
                        MaterialRef out = mat("snapshot_" + i);
                        IngredientRef dep = partial(prev, 1);
                        List<RecipeNode> choices = new ArrayList<>();
                        for (int c = 0; c < cands; c++) {
                            MaterialRef tok = mat("snapshot_token_" + i + "_" + c); stock.put(tok, 1L);
                            choices.add(tokFirst ? rec("snapshot_" + i + "_" + c, out, 1, need(tok, 1), dep) : rec("snapshot_" + i + "_" + c, out, 1, dep, need(tok, 1)));
                        }
                        recs.put(out, choices); prev = out;
                    }
                    Scenario s = new Scenario(new ImmutableRecipeGraph(recs), stock, List.of(partial(prev, 1)));
                    var r = PureRecipePlanner.resolve(s.graph(), stock, s.roots(), depth, 262_144, 8192);
                    assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
                    assertEquals(depth, r.steps().size());
                    assertTrue(r.expandedStates() <= 4 * depth + 10);
                    assertFlow(s, r);
                }
            }
        }
    }

    @Test void sharedFailureSnapshotsStillHitAndAgreeWithDisabledMemoOnRandomDags() {
        int hits = 0, cachedSt = 0, uncachedSt = 0;
        for (int seed = 0; seed < 30; seed++) {
            Random rnd = new Random(seed);
            List<MaterialRef> mats = new ArrayList<>();
            Map<MaterialRef, Long> stock = new LinkedHashMap<>();
            for (int i = 0; i < 4; i++) {
                MaterialRef raw = mat("random_raw_" + i); mats.add(raw);
                long cnt = rnd.nextInt(6); if (cnt > 0) stock.put(raw, cnt);
            }
            Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
            for (int i = 0; i < 12; i++) {
                MaterialRef out = mat("random_" + i);
                List<RecipeNode> cs = new ArrayList<>();
                for (int c = 0; c < 1 + rnd.nextInt(3); c++) {
                    List<IngredientRef> ins = new ArrayList<>();
                    for (int k = 0; k < 1 + rnd.nextInt(2); k++) ins.add(partial(mats.get(rnd.nextInt(mats.size())), 1 + rnd.nextInt(2)));
                    cs.add(new RecipeNode(id("random_" + i + "_" + c), out, 1 + rnd.nextInt(2), ins));
                }
                recs.put(out, cs); mats.add(out);
            }
            Scenario s = new Scenario(new ImmutableRecipeGraph(recs), stock, List.of(need(mats.get(mats.size() - 1), 1), need(mats.get(mats.size() - 2), 1)));
            var cached = PureRecipePlanner.resolve(s.graph(), stock, s.roots(), 65_536, 262_144, 8192);
            var uncached = PureRecipePlanner.resolve(s.graph(), stock, s.roots(), 65_536, 262_144, 0);
            assertEquals(uncached.status(), cached.status(), "seed=" + seed);
            if (cached.feasible()) { assertFlow(s, cached); assertFlow(s, uncached); } else assertEquals(stock, cached.remaining());
            hits += cached.memoHits(); cachedSt += cached.expandedStates(); uncachedSt += uncached.expandedStates();
        }
        assertTrue(hits > 0); assertTrue(cachedSt < uncachedSt);
    }

    @Test void coProductDeferralScalesWithinConfiguredStateBudgets() {
        for (int count : new int[] {64, 256, 512, 1024, 2048}) {
            MaterialRef raw = mat("deferral_raw");
            Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
            List<IngredientRef> roots = new ArrayList<>(), prims = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                MaterialRef p = mat("deferral_primary_" + i), side = mat("deferral_side_" + i);
                recs.put(p, List.of(withSide(rec("deferral_" + i, p, 1, need(raw, 1)), side)));
                roots.add(need(side, 1)); prims.add(need(p, 1));
            }
            roots.addAll(prims);
            Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(raw, (long) count), roots);
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), roots, count, count <= 512 ? 65_536 : 262_144, 8192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status(), "count=" + count);
            assertEquals(count, r.steps().size()); assertEquals(0, r.backtracks());
            assertTrue(r.expandedStates() < 40 * count + 128);
            assertFlow(s, r);
        }
    }

    @Test void transitiveMissingRoutesAndCraftedAuxiliaryKeepSparseGraphsCompact() {
        for (int lvls : new int[] {10, 100, 200, 500}) {
            for (boolean crafted : new boolean[] {false, true}) {
                Scenario orig = reviewedLayers(lvls, true, true, false);
                Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(orig.graph().recipesByOutput());
                Map<MaterialRef, Long> stock = new LinkedHashMap<>(orig.stock());
                if (crafted) {
                    recs.put(mat("fuel"), List.of(rec("fuel", mat("fuel"), 16L, need(mat("fuel_raw"), 1L))));
                    long f = stock.remove(mat("fuel")); stock.put(mat("fuel_raw"), (f + 15L) / 16L);
                } else recs.put(mat("absent"), List.of(rec("absent", mat("absent"), 1L, need(mat("missing_raw"), 1L))));
                Scenario s = new Scenario(new ImmutableRecipeGraph(recs), stock, orig.roots());
                var r = PureRecipePlanner.resolve(s.graph(), stock, s.roots(), 4096, 65_536, 8192);
                assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
                assertEquals(2 * lvls + (crafted ? 2 : 1), r.steps().size()); assertEquals(0, r.backtracks());
                if (crafted) {
                    long fUse = r.steps().stream().filter(st -> !st.recipeId().equals(id("fuel")) && !st.recipeId().equals(id("root"))).mapToLong(PureRecipePlanner.PlannedStep::batches).sum();
                    assertEquals(1, countOf(r, "fuel"));
                    long b = batchesOf(r, "fuel");
                    assertEquals((fUse + 15L) / 16L, b);
                    assertEquals(b * 16L - fUse, r.remaining().getOrDefault(mat("fuel"), 0L));
                }
                assertFlow(s, r);
            }
        }
    }

    @Test void craftedCommonSupplyAndDistinctRoutesCanRollBackAfterConsumersFinish() {
        MaterialRef fuel = mat("fuel"), raw = mat("raw"), rare = mat("rare"), common = mat("common"),
                pA = mat("part_a"), pB = mat("part_b"), shared = mat("shared"), left = mat("left"), right = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                fuel, List.of(rec("fuel", fuel, 16L, need(raw, 1L))), pA, List.of(rec("part_a", pA, 1L, need(rare, 1L))),
                pB, List.of(rec("part_b", pB, 1L, need(common, 1L))),
                shared, List.of(rec("a_shared", shared, 3L, need(fuel, 1L), need(pA, 1L)), rec("b_shared", shared, 2L, need(fuel, 1L), need(pB, 1L))),
                left, List.of(rec("left", left, 1L, need(shared, 1L))), right, List.of(rec("right", right, 1L, need(shared, 1L)))));
        Scenario s = new Scenario(g, Map.of(raw, 1L, rare, 1L, common, 1L), List.of(need(left, 1L), need(right, 1L), partial(rare, 1L)));
        var r = plan(s, 5);
        assertEquals(5, r.steps().size()); assertTrue(r.backtracks() > 0);
        assertEquals(0, countOf(r, "a_shared")); assertEquals(Map.of(fuel, 15L), r.remaining());
        assertFlow(s, r);
    }

    @Test void transitiveHintsIncludeAlternativeProducersCoProductsAndSeededCycles() {
        MaterialRef raw = mat("raw"), mid = mat("middle"), side = mat("side"), joint = mat("joint"), cA = mat("cycle_a"), cB = mat("cycle_b");
        RecipeNode miss = rec("missing", mid, 1L, need(mat("missing_raw"), 1L)), alt = rec("alternative", mid, 1L, need(raw, 1L)),
                co = withSide(rec("joint", joint, 1L, need(mid, 1L)), side), useS = rec("cycle_a", cA, 1L, need(cB, 1L), need(side, 1L)),
                retS = rec("cycle_b", cB, 2L, need(cA, 1L));
        var g = new ImmutableRecipeGraph(Map.of(mid, List.of(miss, alt), joint, List.of(co), cA, List.of(useS), cB, List.of(retS)));
        var noSeed = new PureRecipePlanner.SeededReachability(g, Map.of(raw, 1L), () -> {});
        assertFalse(noSeed.canReach(miss)); assertTrue(noSeed.canReach(alt)); assertTrue(noSeed.canReach(co)); assertFalse(noSeed.canReach(useS));
        var seeded = new PureRecipePlanner.SeededReachability(g, Map.of(raw, 1L, cB, 1L), () -> {});
        assertTrue(seeded.canReach(useS)); assertTrue(seeded.canReach(retS));
        var empty = new PureRecipePlanner.SeededReachability(g, Map.of(cB, 1L), () -> {});
        assertFalse(empty.canReach(alt)); assertFalse(empty.canReach(useS));
        AtomicInteger work = new AtomicInteger();
        assertThrows(CancellationException.class, () -> new PureRecipePlanner.SeededReachability(g, Map.of(raw, 1L),
                () -> { if (work.incrementAndGet() == 10) throw new CancellationException(); }).canReach(useS));
        assertEquals(10, work.get());
    }

    @Test void craftedAuxiliaryWithDistinctProductionInputsStillSplitsSixAndFour() {
        MaterialRef fuel = mat("fuel"), raw = mat("raw"), rare = mat("rare"), common = mat("common"),
                pA = mat("part_a"), pB = mat("part_b"), shared = mat("shared"), left = mat("left"), right = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                fuel, List.of(rec("fuel", fuel, 16L, need(raw, 1L))), pA, List.of(rec("part_a", pA, 1L, need(rare, 1L))),
                pB, List.of(rec("part_b", pB, 1L, need(common, 1L))),
                shared, List.of(rec("a_shared", shared, 1L, need(fuel, 1L), need(pA, 1L)), rec("b_shared", shared, 1L, need(fuel, 1L), need(pB, 1L))),
                left, List.of(rec("left", left, 1L, need(shared, 5L))), right, List.of(rec("right", right, 1L, need(shared, 5L)))));
        Scenario s = new Scenario(g, Map.of(raw, 1L, rare, 6L, common, 4L), List.of(need(left, 1L), need(right, 1L)));
        var r = plan(s, 20);
        assertEquals(6L, batchesOf(r, "a_shared")); assertEquals(4L, batchesOf(r, "b_shared"));
        assertEquals(Map.of(fuel, 6L), r.remaining()); assertFlow(s, r);
    }

    @Test void differentYieldSharedLayersMixFiniteStockWithoutEnumeratingRouteCombinations() {
        for (int lvls : new int[] {10, 50, 100, 200, 500, 1000}) {
            Scenario s = reviewedLayers(lvls, false, false, true);
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 4096, 65_536, 8192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
            assertEquals(2 * lvls + 1, r.steps().size()); assertEquals(8 * lvls + 2, r.materialFlow().events().size());
            assertTrue(r.expandedStates() < 60 * lvls);
            assertEquals(0L, r.remaining().getOrDefault(mat("token_a"), 0L));
            assertEquals(0L, r.remaining().getOrDefault(mat("token_b"), 0L));
            assertFlow(s, r);
        }
    }

    @Test void oneStepCraftedRouteInputsDoNotConsumeTheSharedAggregationBudget() {
        for (int lvls : new int[] {10, 100, 1000}) {
            for (boolean split : new boolean[] {false, true}) {
                Scenario s = craftedRouteTokens(lvls, split);
                var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 4096, 65_536, 8192);
                assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
                assertTrue(r.expandedStates() < 65_536); assertTrue(r.steps().size() <= 4 * lvls + 1);
                assertFlow(s, r);
            }
        }
    }

    @Test void stockedCommonAuxiliaryDoesNotHideSparseSharedProduction() {
        for (int lvls : new int[] {20, 50, 100, 200, 500}) {
            for (boolean aux : new boolean[] {false, true}) {
                Scenario s = reviewedLayers(lvls, true, aux, false);
                var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 4096, 65_536, 8192);
                assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
                assertEquals(2 * lvls + 1, r.steps().size()); assertTrue(r.expandedStates() < 40 * lvls);
                assertFlow(s, r);
            }
        }
    }

    @Test void unsuccessfulRouteProbesLeaveBudgetForOrdinaryInventoryAllocation() {
        MaterialRef rare = mat("rare"), common = mat("common"), rareMid = mat("rare_intermediate"), rareRaw = mat("rare_raw");
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        recs.put(rare, List.of(rec("rare", rare, 1L, need(rareMid, 1L))));
        recs.put(rareMid, List.of(rec("rare_intermediate", rareMid, 1L, need(rareRaw, 1L))));
        List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            MaterialRef out = mat("choice_" + i);
            recs.put(out, List.of(rec("a_" + i, out, 2L, need(rare, 1L)), rec("b_" + i, out, 2L, need(common, 1L))));
            roots.add(need(out, 2L));
        }
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(rareRaw, 10L, common, 10L), roots);
        for (int budget : new int[] {4096, 65_536}) {
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 64, budget, 8192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
            assertEquals(20L, r.steps().stream().filter(st -> st.recipeId().getPath().startsWith("a_") || st.recipeId().getPath().startsWith("b_")).count());
            assertTrue(r.expandedStates() >= budget / 2); assertTrue(r.expandedStates() < budget);
            assertTrue(r.backtracks() > 0); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
    }

    @Test void commonInputLowerBoundStillSuppliesExtraBatchesAndPreservesSurplus() {
        MaterialRef raw = mat("raw"), up = mat("upstream"), out = mat("output"), tA = mat("token_a"), tB = mat("token_b"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                up, List.of(rec("upstream", up, 2L, need(raw, 1L))),
                out, List.of(rec("a_output", out, 2L, need(up, 1L), need(tA, 1L)), rec("b_output", out, 3L, need(up, 1L), need(tB, 1L))),
                l, List.of(rec("left", l, 1L, need(out, 3L))), r, List.of(rec("right", r, 1L, need(out, 2L)))));
        for (var stock : List.of(Map.of(raw, 2L, tA, 3L), Map.of(raw, 1L, tA, 1L, tB, 1L), Map.of(raw, 1L, tA, 2L, out, 1L))) {
            Scenario s = new Scenario(g, stock, List.of(need(l, 1L), need(r, 1L)));
            var res = plan(s, 10); assertFlow(s, res);
            assertEquals(stock.get(tA).longValue(), batchesOf(res, "a_output"));
            assertEquals(stock.containsKey(tB) ? 1L : 0L, batchesOf(res, "b_output"));
            assertEquals(stock.get(tA) == 3L ? Map.of(up, 1L, out, 1L) : Map.of(), res.remaining());
        }
    }

    @Test void differentYieldCommonSupplyRollsBackAfterLaterScarceMaterialConflict() {
        MaterialRef raw = mat("raw"), up = mat("upstream"), sh = mat("shared"), rare = mat("rare"), com = mat("common"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                up, List.of(rec("upstream", up, 2L, need(raw, 1L))),
                sh, List.of(rec("a_shared", sh, 3L, need(up, 1L), need(rare, 1L)), rec("b_shared", sh, 2L, need(up, 1L), need(com, 1L))),
                l, List.of(rec("left", l, 1L, need(sh, 1L))), r, List.of(rec("right", r, 1L, need(sh, 1L)))));
        Scenario s = new Scenario(g, Map.of(raw, 1L, rare, 1L, com, 1L), List.of(need(l, 1L), need(r, 1L), partial(rare, 1L)));
        var res = plan(s, 4);
        assertEquals(4, res.steps().size()); assertTrue(res.backtracks() > 0);
        assertEquals(0, countOf(res, "a_shared")); assertEquals(Map.of(up, 1L), res.remaining()); assertFlow(s, res);
    }

    @Test void allSharedProducersCanBeAmbiguousIncludingRequestedRoots() {
        Scenario orig = nonEquivalentLayers(14, true, true);
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(orig.graph().recipesByOutput()); recs.remove(mat("root"));
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), orig.stock(), List.of(need(mat("left_14"), 1L), need(mat("right_14"), 1L)));
        var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 65_536, 8192);
        assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
        assertTrue(r.steps().size() <= 56); assertTrue(r.expandedStates() < 2_100); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void sharedRouteCompilationHonorsCancellationAndSearchBudget() {
        Scenario s = nonEquivalentLayers(14, false, false);
        var lim = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 50, 8192);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, lim.status()); assertEquals(s.stock(), lim.remaining()); assertTrue(lim.steps().isEmpty());
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 65_536);
        var routes = cache.routes(m -> s.graph().recipesByOutput().getOrDefault(m, List.of()), bc -> new PureRecipePlanner.SeededReachability(s.graph(), s.stock(), bc));
        AtomicInteger vis = new AtomicInteger();
        try {
            assertThrows(CancellationException.class, () -> routes.prepare(s.stock(), s.roots(), Set.of(), 65_536, 65_536, () -> {
                if (vis.incrementAndGet() == 30) Thread.currentThread().interrupt();
                PlanningThreadContext.throwIfCancelled();
            }));
            assertEquals(30, vis.get());
        } finally { Thread.interrupted(); }
        assertFlow(s, plan(s, 29));
    }

    @Test void branchLocalRoutesCanChangeAfterAnAggregatedPlanHasCompleted() {
        MaterialRef sh = mat("shared"), rare = mat("rare"), com = mat("common"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("a_shared", sh, 3L, need(rare, 1L)), rec("b_shared", sh, 2L, need(com, 1L))),
                l, List.of(rec("left", l, 1L, need(sh, 1L))), r, List.of(rec("right", r, 1L, need(sh, 1L)))));
        Scenario s = new Scenario(g, Map.of(rare, 1L, com, 1L), List.of(need(l, 1L), need(r, 1L), partial(rare, 1L)));
        var res = plan(s, 3);
        assertEquals(3, res.steps().size()); assertEquals(id("b_shared"), res.steps().get(0).recipeId());
        assertTrue(res.backtracks() > 0); assertTrue(res.remaining().isEmpty()); assertFlow(s, res);
    }

    @Test void nonEquivalentRoutesAcrossEverySharedLayerStayCompact() {
        for (int lvls : new int[] {10, 12, 14, 20}) {
            for (boolean both : new boolean[] {false, true}) {
                Scenario s = nonEquivalentLayers(lvls, both, false);
                var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 65_536, 8192);
                assertEquals(PureRecipePlanner.Status.SUCCESS, r.status(), r.toString());
                assertEquals(2 * lvls + 1, r.steps().size()); assertEquals(4 * lvls + 1, s.graph().recipesById().size());
                assertTrue(r.expandedStates() < 150 * lvls, r.toString()); assertEquals(0, r.backtracks()); assertFlow(s, r);
            }
        }
    }

    @Test void manyNonEquivalentLayersMixLimitedRoutesWithoutReexpandingSharedInputs() {
        for (int lvls : new int[] {10, 12, 14}) {
            Scenario s = nonEquivalentLayers(lvls, true, true);
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 65_536, 8192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status(), r.toString());
            assertTrue(r.steps().size() <= 4 * lvls + 1); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
    }

    @Test void splitSixAndFourAggregatesCommonUpstreamBeforeEitherRouteConsumesIt() {
        Scenario s = sharedRoutes(10, false);
        var r = plan(s, 20);
        assertEquals(13, r.steps().size()); assertEquals(1, countOf(r, "upstream")); assertEquals(5L, r.steps().get(0).batches());
        assertEquals(6L, batchesOf(r, "a_shared")); assertEquals(4L, batchesOf(r, "b_shared"));
        assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void sharedRouteSelectionRollsBackAcrossCompletedConsumers() {
        Scenario s = sharedRoutes(6, true);
        var r = plan(s, 10);
        assertEquals(8, r.steps().size()); assertTrue(r.backtracks() > 6);
        assertEquals(0, countOf(r, "a_shared")); assertEquals(6L, batchesOf(r, "b_shared"));
        assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void routeChoicesDoNotSurviveInventoryChangesAndRoundOnlyCombinedDemand() {
        MaterialRef raw = mat("raw"), up = mat("upstream"), sh = mat("shared"), tA = mat("token_a"), tB = mat("token_b"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                up, List.of(rec("upstream", up, 2L, need(raw, 1L))),
                sh, List.of(rec("a_shared", sh, 3L, need(up, 1L), need(tA, 1L)), rec("b_shared", sh, 4L, need(up, 2L), need(tB, 1L))),
                l, List.of(rec("left", l, 1L, need(sh, 1L))), r, List.of(rec("right", r, 1L, need(sh, 1L)))));
        var roots = List.of(need(l, 1L), need(r, 1L));
        var cache = new DeterministicRecipePlanner.CompilationCache(g, Map.of(), PlanningPreferences.empty(), 65_536);
        for (boolean useA : new boolean[] {true, false, true}) {
            var stock = Map.of(raw, 1L, useA ? tA : tB, 1L);
            assertNotNull(cache.prepare(stock, roots, Set.of(), 10, 65_536, () -> {}));
            var routes = cache.routes(m -> g.recipesByOutput().getOrDefault(m, List.of()), bc -> new PureRecipePlanner.SeededReachability(g, stock, bc));
            var prep = routes.prepare(stock, roots, Set.of(), 10, 65_536, () -> {});
            if (prep.plan() == null) prep = routes.prepare(stock, roots, Set.of(), 10, 65_536, () -> {});
            assertNotNull(prep.plan());
            Scenario s = new Scenario(g, stock, roots);
            var res = plan(s, 10);
            assertEquals(4, res.steps().size()); assertEquals(1L, batchesOf(res, useA ? "a_shared" : "b_shared"));
            assertEquals(useA ? Map.of(sh, 1L, up, 1L) : Map.of(sh, 2L), res.remaining()); assertFlow(s, res);
        }
    }

    @Test void localComplexBoundaryKeepsTheOuterCoProductGraphAggregated() {
        for (boolean part : new boolean[] {false, true}) {
            Scenario orig = layered(14, 1, true);
            Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(orig.graph().recipesByOutput());
            MaterialRef bot = mat("left_1"); RecipeNode f = recs.get(bot).get(0);
            recs.put(bot, part
                    ? List.of(new RecipeNode(f.recipeId(), bot, 1L, List.of(partial(mat("raw"), 2L)), f.modTypeId(), f.recipeTypeId(), f.magicCosts(), false, false, f.guaranteedOutputs()))
                    : List.of(f, withSide(rec("unavailable", bot, 1L, need(mat("absent"), 2L)), mat("left_1_side"))));
            Scenario s = new Scenario(new ImmutableRecipeGraph(recs), orig.stock(), orig.roots());
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 65_536, 8_192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
            assertEquals(29, r.steps().size()); assertEquals(86, r.materialFlow().events().size()); assertTrue(r.expandedStates() < 2_000); assertFlow(s, r);
        }
    }

    @Test void localBoundaryKeepsSplitRoutesAndReevaluatesStock() {
        Scenario orig = shared(10, 1L, 1L, 0L);
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        orig.graph().recipesByOutput().forEach((m, cs) -> recs.put(m, List.of(withSide(cs.get(0), mat(m.itemId().getPath() + "_side")))));
        MaterialRef sh = mat("shared"); RecipeNode f = recs.get(sh).get(0);
        RecipeNode sec = withSide(rec("second", sh, 1L, need(mat("other_raw"), 1L)), mat("shared_side"));
        recs.put(sh, List.of(f, sec));
        var g = new ImmutableRecipeGraph(recs);
        var cache = new DeterministicRecipePlanner.CompilationCache(g, Map.of(), PlanningPreferences.empty(), 65_536);
        for (var stock : List.of(Map.of(mat("raw"), 6L, mat("other_raw"), 4L), Map.of(mat("raw"), 10L), Map.of(mat("other_raw"), 10L))) {
            assertNotNull(cache.prepare(stock, orig.roots(), Set.of(), 20, 65_536, () -> {}));
            Scenario s = new Scenario(g, stock, orig.roots()); var r = plan(s, 20);
            assertEquals(stock.getOrDefault(mat("raw"), 0L), batchesOf(r, f.recipeId().getPath()));
            assertEquals(stock.getOrDefault(mat("other_raw"), 0L), batchesOf(r, sec.recipeId().getPath()));
            assertEquals(10L, r.remaining().get(mat("shared_side"))); assertTrue(r.steps().size() <= 12); assertFlow(s, r);
        }
    }

    @Test void localBoundaryChoiceRollsBackAfterCoProductConsumersFinish() {
        MaterialRef sh = mat("shared"), rare = mat("rare"), com = mat("common"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("a_rare", sh, 2L, need(rare, 1L)), rec("b_common", sh, 2L, need(com, 1L))),
                l, List.of(withSide(rec("left", l, 1L, need(sh, 1L)), mat("left_side"))),
                r, List.of(withSide(rec("right", r, 1L, need(sh, 1L)), mat("right_side")))));
        Scenario s = new Scenario(g, Map.of(rare, 1L, com, 1L), List.of(need(l, 1L), need(r, 1L), partial(rare, 1L)));
        var res = plan(s, 3);
        assertEquals(id("b_common"), res.steps().get(0).recipeId()); assertTrue(res.backtracks() > 0);
        assertEquals(Map.of(mat("left_side"), 1L, mat("right_side"), 1L), res.remaining()); assertFlow(s, res);
    }

    @Test void boundarySafetyIncludesCurrentlyUnavailableAlternativeWithCoProductInput() {
        MaterialRef raw = mat("raw"), out = mat("output"), side = mat("side"), bnd = mat("boundary");
        RecipeNode prod = new RecipeNode(id("producer"), out, 1L, List.of(need(raw, 1L)), "generic", id("crafting"), List.of(), false, false, Map.of(out, 1L, side, 2L));
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(prod), bnd, List.of(rec("missing", bnd, 1L, need(mat("absent"), 1L)), rec("uses_side", bnd, 1L, need(side, 1L)))));
        for (var roots : List.of(List.of(need(out, 1L), need(bnd, 1L), need(side, 1L)), List.of(need(side, 1L), need(bnd, 1L), need(out, 1L)))) {
            Scenario s = new Scenario(g, Map.of(raw, 1L), roots);
            var r = PureRecipePlanner.resolve(g, s.stock(), roots, 3);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status()); assertEquals(2, r.steps().size()); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
    }

    @Test void layeredSharedGraphStaysCompactWithCoProductsAndEquivalentRoutes() {
        for (int lvls : new int[] {10, 12, 14}) for (int alts : new int[] {1, 2}) for (boolean co : new boolean[] {false, true}) {
            Scenario s = layered(lvls, alts, co);
            var r = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 65_536, 65_536, 8_192);
            assertEquals(PureRecipePlanner.Status.SUCCESS, r.status());
            assertEquals(2 * lvls + 1, r.steps().size()); assertEquals(2 * lvls * alts + 1, s.graph().recipesById().size());
            assertEquals(6 * lvls + 2, r.materialFlow().events().size()); assertTrue(r.expandedStates() < 40 * (2 * lvls + 1));
            assertEquals(0, r.backtracks()); assertFlow(s, r);
        }
    }

    @Test void wideSharedGraphsAggregateThousandsOfCoProductAndEquivalentProducers() {
        for (int cons : new int[] {3_000, 10_000}) {
            Scenario orig = shared(cons, 3L, 2L, 1L);
            Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
            orig.graph().recipesByOutput().forEach((o, cs) -> {
                RecipeNode f = withSide(cs.get(0), mat(o.itemId().getPath() + "_side"));
                recs.put(o, List.of(f, copyWithId(f, id(f.recipeId().getPath() + "_other"))));
            });
            Scenario s = new Scenario(new ImmutableRecipeGraph(recs), orig.stock(), orig.roots());
            var r = plan(s, cons + 1);
            assertEquals(cons + 1, r.steps().size()); assertEquals(2 * (cons + 1), s.graph().recipesById().size());
            assertEquals(3 * cons + 2, r.materialFlow().events().size()); assertEquals(3L * cons / 2L, r.steps().get(0).batches());
            assertEquals(1L, r.remaining().get(mat("shared"))); assertEquals(0, r.backtracks()); assertFlow(s, r);
        }
    }

    @Test void coProductOverlapAndHiddenBoundaryDependenciesUseSearch() {
        MaterialRef raw = mat("raw"), main = mat("main"), side = mat("side"), target = mat("target");
        RecipeNode prod = withSide(rec("joint", main, 1L, need(raw, 1L)), side);
        var g = new ImmutableRecipeGraph(Map.of(main, List.of(prod)));
        for (var roots : List.of(List.of(need(side, 3L), need(main, 3L)), List.of(need(main, 3L), need(side, 3L)))) {
            Scenario s = new Scenario(g, Map.of(raw, 3L), roots);
            assertNull(aggregate(s, 4));
            var r = plan(s, 4); assertEquals(1, r.steps().size()); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
        Scenario hid = new Scenario(new ImmutableRecipeGraph(Map.of(main, List.of(prod), target, List.of(rec("hidden", target, 1L, partial(side, 1L))))),
                Map.of(raw, 1L), List.of(need(main, 1L), need(target, 1L)));
        assertNull(aggregate(hid, 4)); assertFlow(hid, plan(hid, 4));
    }

    @Test void twentyThousandIndependentProducersKeepOneRecordPerRecipe() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        List<IngredientRef> roots = new ArrayList<>(); MaterialRef raw = mat("raw");
        for (int i = 0; i < 20_000; i++) { MaterialRef o = mat("wide_" + i); recs.put(o, List.of(rec("wide_" + i, o, 1L, need(raw, 1L)))); roots.add(need(o, 1L)); }
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(raw, 20_000L), roots);
        var r = plan(s, 20_000);
        assertEquals(20_000, r.steps().size()); assertEquals(60_000, r.materialFlow().events().size());
        assertEquals(0, r.backtracks()); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void equivalentSubsetCannotHideAnotherRouteNeededForSplitProduction() {
        MaterialRef fRaw = mat("first_raw"), sRaw = mat("second_raw"), out = mat("output");
        RecipeNode f = withSide(rec("first", out, 1L, need(fRaw, 1L)), mat("side"));
        RecipeNode eq = copyWithId(f, id("first_other")), sec = withSide(rec("second", out, 1L, need(sRaw, 1L)), mat("side"));
        Scenario s = new Scenario(new ImmutableRecipeGraph(Map.of(out, List.of(f, eq, sec))), Map.of(fRaw, 6L, sRaw, 4L), List.of(need(out, 10L)));
        assertNull(aggregate(s, 10));
        var r = plan(s, 10);
        assertEquals(6L, r.steps().stream().filter(st -> !st.recipeId().equals(sec.recipeId())).mapToLong(PureRecipePlanner.PlannedStep::batches).sum());
        assertEquals(4L, batchesOf(r, "second")); assertEquals(Map.of(mat("side"), 10L), r.remaining()); assertFlow(s, r);
    }

    @Test void differentCoProductsAndNbtFamilyOverlapRemainBoundaries() {
        MaterialRef raw = mat("raw"), out = mat("output"), side = mat("side");
        RecipeNode f = withSide(rec("first", out, 1L, need(raw, 1L)), side), sec = withSide(rec("second", out, 1L, need(raw, 1L)), mat("other_side"));
        assertNull(aggregate(new Scenario(new ImmutableRecipeGraph(Map.of(out, List.of(f, sec))), Map.of(raw, 1L), List.of(need(out, 1L))), 4));
        Scenario s = new Scenario(new ImmutableRecipeGraph(Map.of(out, List.of(withSide(rec("tagged", out, 1L, need(raw, 1L)), mat("side", "{variant:1}"))))),
                Map.of(raw, 1L), List.of(any(side, 1L), need(out, 1L)));
        assertNull(aggregate(s, 4));
        var r = plan(s, 4); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
    }

    @Test void failedCompactCoProductBranchRestoresEveryOutput() {
        MaterialRef tgt = mat("target"), rare = mat("rare"), com = mat("common"), l = mat("left"), r = mat("right"), side = mat("side");
        var g = new ImmutableRecipeGraph(Map.of(
                tgt, List.of(rec("a_target", tgt, 1L, need(l, 1L)), rec("b_target", tgt, 1L, need(r, 1L))),
                l, List.of(withSide(rec("left", l, 1L, need(rare, 1L)), side)), r, List.of(withSide(rec("right", r, 1L, need(com, 1L)), side))));
        Scenario s = new Scenario(g, Map.of(rare, 1L, com, 1L), List.of(need(tgt, 1L), partial(rare, 1L)));
        var res = plan(s, 4);
        assertTrue(res.backtracks() > 0); assertEquals(Map.of(side, 1L), res.remaining());
        assertEquals(id("b_target"), res.steps().get(1).recipeId()); assertFlow(s, res);
    }

    @Test void coProductProgramReevaluatesStockAndDoesNotCacheShortage() {
        Scenario s = layered(12, 2, true);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 65_536);
        assertNull(cache.prepare(Map.of(), s.roots(), Set.of(), 100, 65_536, () -> {}).plan());
        var ok = cache.prepare(s.stock(), s.roots(), Set.of(), 100, 65_536, () -> {});
        assertNotNull(ok.plan()); assertEquals(25, ok.plan().steps().size());
        assertNull(cache.prepare(Map.of(mat("raw"), 1L), s.roots(), Set.of(), 100, 65_536, () -> {}).plan());
        assertNotNull(cache.prepare(s.stock(), s.roots(), Set.of(), 100, 65_536, () -> {}).plan());
    }

    @Test void equivalentRoutesRespectPreferenceExclusionAndForcedChoice() {
        MaterialRef out = mat("output"); RecipeNode f = rec("a", out, 1L, need(mat("raw"), 1L)), sec = copyWithId(f, id("b"));
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(sec, f))); var stock = Map.of(mat("raw"), 1L); var roots = List.of(need(out, 1L));
        for (var prefs : List.of(new PlanningPreferences(Map.of(out.itemId().toString(), new RecipeChoice.Normal(sec.recipeId())), Map.of(), Set.of()),
                new PlanningPreferences(Map.of(), Map.of(), Set.of(f.recipeId())))) {
            var p = DeterministicRecipePlanner.tryPlan(g, stock, roots, Set.of(), Map.of(), prefs, 2, 100, () -> {});
            assertNotNull(p); assertEquals(sec.recipeId(), p.steps().get(0).recipeId());
        }
        var forced = DeterministicRecipePlanner.tryPlan(g, stock, roots, Set.of(), Map.of(out.itemId(), sec.recipeId()), PlanningPreferences.empty(), 2, 100, () -> {});
        assertEquals(sec.recipeId(), forced.steps().get(0).recipeId());
    }

    @Test void partiallyStockedChainDoesNotRecompileEveryLayer() {
        Scenario s = chain(1000, 1L, false);
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        s.graph().recipesByOutput().keySet().forEach(m -> stock.put(m, 1L)); stock.put(mat("raw"), 2L);
        var roots = List.of(need(s.roots().get(0).alternatives().get(0), 1002L));
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 10000);
        var prep = cache.prepare(stock, roots, Set.of(), 1000, 10000, () -> {});
        assertNotNull(prep); assertNotNull(prep.plan()); assertEquals(2, cache.compilationCount());
        assertEquals(1000, prep.plan().steps().size()); assertTrue(prep.plan().remaining().isEmpty());
        Scenario s2 = new Scenario(s.graph(), stock, roots); assertFlow(s2, plan(s2, 1000));
    }

    @Test void stockedIntermediateDoesNotCompileItsTenThousandRecipeAncestors() {
        Scenario s = chain(10_000, 1L, false);
        MaterialRef ready = s.roots().get(0).alternatives().get(0);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 65_536);
        int[] work = {0};
        cache.prepare(Map.of(ready, 1L), s.roots(), Set.of(), 10_000, 65_536, () -> work[0]++);
        assertTrue(work[0] < 100, "work=" + work[0]);
    }

    @Test void depletedStockBoundaryExpandsAgainAndStillSharesConsumerDemand() {
        Scenario s = chain(20, 1L, false);
        MaterialRef ready = s.roots().get(0).alternatives().get(0);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 10_000);
        cache.prepare(Map.of(ready, 2L), s.roots(), Set.of(), 20, 10_000, () -> {});
        var sup = cache.prepare(Map.of(ready, 1L, mat("raw"), 2L), List.of(need(ready, 3L)), Set.of(), 20, 10_000, () -> {});
        assertNotNull(sup); assertNotNull(sup.plan()); assertEquals(20, sup.plan().steps().size());
        assertTrue(sup.plan().steps().stream().allMatch(st -> st.batches() == 2L)); assertTrue(sup.plan().remaining().isEmpty());
    }

    @Test void tenThousandRecipeChainWithTagBoundaryDoesNotFallBackAtEveryAncestor() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef raw = mat("tagged_chain_raw"), prev = mat("tagged_chain_0");
        recs.put(prev, List.of(rec("tagged_chain_0", prev, 1L, anyOf(1L, raw, mat("missing_raw")))));
        for (int i = 1; i < 10_000; i++) { MaterialRef o = mat("tagged_chain_" + i); recs.put(o, List.of(rec("tagged_chain_" + i, o, 1L, any(prev, 1L)))); prev = o; }
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(raw, 50_000_000L), List.of(any(prev, 50_000_000L)));
        var r = plan(s, 10_000);
        assertEquals(10_000, r.steps().size()); assertTrue(r.steps().stream().allMatch(st -> st.batches() == 50_000_000L));
        assertEquals(0, r.backtracks()); assertFlow(s, r);
    }

    @Test void multipleComplexBoundariesCanShareAProducedIntermediate() {
        MaterialRef raw = mat("raw"), sh = mat("shared"), bA = mat("boundary_a"), bB = mat("boundary_b"), tgt = mat("target");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("shared", sh, 2L, need(raw, 1L))),
                bA, List.of(rec("boundary_a", bA, 1L, anyOf(1L, sh, mat("absent_a")))),
                bB, List.of(rec("boundary_b", bB, 1L, anyOf(1L, sh, mat("absent_b")))),
                tgt, List.of(rec("target", tgt, 1L, need(bA, 1L), need(bB, 1L)))));
        Scenario s = new Scenario(g, Map.of(raw, 1L), List.of(need(tgt, 1L)));
        var r = plan(s, 4); assertEquals(4, r.steps().size()); assertFlow(s, r);
    }

    @Test void boundaryDependencyAcrossScheduledRootsFallsBackWithoutPoisoningSearch() {
        MaterialRef raw = mat("raw"), mid = mat("intermediate"), bnd = mat("boundary"), tgt = mat("target");
        var g = new ImmutableRecipeGraph(Map.of(
                mid, List.of(rec("intermediate", mid, 1L, need(raw, 1L))),
                bnd, List.of(rec("boundary", bnd, 1L, anyOf(1L, mid, mat("absent")))),
                tgt, List.of(rec("target", tgt, 1L, need(bnd, 1L)))));
        Scenario s = new Scenario(g, Map.of(raw, 2L), List.of(need(tgt, 1L), need(mid, 1L)));
        var r = plan(s, 4); assertEquals(4, r.steps().size()); assertFlow(s, r);
    }

    @Test void stockedFirstRootCannotReuseInitialPreparationForADifferentSuffix() {
        MaterialRef st = mat("stored"), raw = mat("raw"), bnd = mat("boundary"), tgt = mat("target");
        var g = new ImmutableRecipeGraph(Map.of(
                bnd, List.of(rec("boundary", bnd, 1L, anyOf(1L, raw, mat("absent")))),
                tgt, List.of(rec("target", tgt, 1L, need(bnd, 1L)))));
        Scenario s = new Scenario(g, Map.of(st, 1L, raw, 1L), List.of(need(st, 1L), need(tgt, 1L)));
        assertFlow(s, plan(s, 2));
    }

    @Test void sharedTagBoundaryIsProducedOnceForAllConsumersAtAnyQuantity() {
        MaterialRef raw = mat("boundary_raw"), sh = mat("boundary_shared"), l = mat("boundary_left"), r = mat("boundary_right");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("boundary_shared", sh, 4L, anyOf(1L, raw, mat("absent_variant")))),
                l, List.of(rec("boundary_left", l, 1L, need(sh, 3L))), r, List.of(rec("boundary_right", r, 1L, need(sh, 3L)))));
        int states = -1;
        for (long amt : new long[] {1L, 50_000_000L}) {
            long b = (6L * amt + 3L) / 4L;
            Scenario s = new Scenario(g, Map.of(raw, b), List.of(need(l, amt), need(r, amt)));
            var res = plan(s, 3);
            assertEquals(3, res.steps().size()); assertEquals(new PureRecipePlanner.PlannedStep(id("boundary_shared"), b), res.steps().get(0));
            if (states >= 0) assertEquals(states, res.expandedStates());
            states = res.expandedStates(); assertFlow(s, res);
        }
    }

    @Test void compilationIsReusedWhileStockQuantitiesAndAncestorsAreReevaluated() {
        Scenario s = chain(20, 1L, false);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 10_000);
        var miss = cache.prepare(Map.of(), s.roots(), Set.of(), 20, 10_000, () -> {});
        assertNotNull(miss); assertNull(miss.plan());
        var sup = cache.prepare(s.stock(), s.roots(), Set.of(), 20, 10_000, () -> {});
        assertNotNull(sup.plan()); assertEquals(20, sup.plan().steps().size());
        var scaled = cache.prepare(Map.of(mat("raw"), 50_000_000L), List.of(s.roots().get(0).withCount(50_000_000L)), Set.of(), 20, 10_000, () -> {});
        assertTrue(scaled.plan().steps().stream().allMatch(st -> st.batches() == 50_000_000L));
        var anc = cache.prepare(s.stock(), s.roots(), Set.of(mat("chain_10")), 20, 10_000, () -> {});
        assertNull(anc.plan());
        assertTrue(anc.schedule().stream().anyMatch(e -> e instanceof DeterministicRecipePlanner.Boundary b && b.ingredient().alternatives().contains(mat("chain_10"))));
        assertNotNull(cache.prepare(s.stock(), s.roots(), Set.of(), 20, 10_000, () -> {}).plan());
        assertEquals(1, cache.compilationCount());
    }

    @Test void zeroCacheCapacityStillPlansWithoutRetainingPrograms() {
        Scenario s = chain(20, 1L, false);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 0);
        assertEquals(cache.prepare(s.stock(), s.roots(), Set.of(), 20, 10_000, () -> {}).plan(),
                cache.prepare(s.stock(), s.roots(), Set.of(), 20, 10_000, () -> {}).plan());
        assertEquals(2, cache.compilationCount());
    }

    @Test void boundarySupplyPreservesExactNbtAndDoesNotCreateSyntheticConsumption() {
        MaterialRef raw = mat("raw"), sh = mat("shared"), tagged = mat("shared", "{variant:1}"), flex = mat("flexible"), exact = mat("exact");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("a_shared", sh, 1L, need(raw, 1L)), rec("b_shared", sh, 1L, need(mat("absent"), 1L))),
                flex, List.of(rec("flexible", flex, 1L, any(sh, 1L))), exact, List.of(rec("exact", exact, 1L, need(sh, 1L)))));
        for (var roots : List.of(List.of(need(flex, 2L), need(exact, 1L)), List.of(need(exact, 1L), need(flex, 2L)))) {
            Scenario s = new Scenario(g, Map.of(raw, 1L, tagged, 2L), roots);
            var r = plan(s, 3); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
    }

    @Test void boundaryChoiceCanBacktrackAfterCompiledConsumersHaveFinished() {
        MaterialRef rare = mat("rare"), com = mat("common"), sh = mat("shared"), l = mat("left"), r = mat("right");
        var g = new ImmutableRecipeGraph(Map.of(
                sh, List.of(rec("a_rare", sh, 2L, need(rare, 1L)), rec("b_common", sh, 2L, need(com, 1L))),
                l, List.of(rec("left", l, 1L, need(sh, 1L))), r, List.of(rec("right", r, 1L, need(sh, 1L)))));
        Scenario s = new Scenario(g, Map.of(rare, 1L, com, 1L), List.of(need(l, 1L), need(r, 1L), partial(rare, 1L)));
        var res = plan(s, 3);
        assertEquals(id("b_common"), res.steps().get(0).recipeId()); assertEquals(3, res.steps().size()); assertFlow(s, res);
    }

    @Test void boundaryCannotProduceAnUnseededAncestorButCanUseAStoredTagAlternative() {
        MaterialRef blank = mat("blank_rune"), scarlet = mat("scarlet_rune"), lightning = mat("lightning_rune");
        var g = new ImmutableRecipeGraph(Map.of(
                blank, List.of(rec("blank", blank, 1L, anyOf(1L, scarlet, lightning))),
                scarlet, List.of(rec("scarlet", scarlet, 1L, need(blank, 1L)))));
        assertFalse(PureRecipePlanner.resolve(g, Map.of(), List.of(need(scarlet, 1L)), 10).feasible());
        Scenario s = new Scenario(g, Map.of(lightning, 1L), List.of(need(scarlet, 1L)));
        assertFlow(s, plan(s, 2));
    }

    @Test void cachedProgramDoesNotRememberInsufficientStepBudget() {
        Scenario s = chain(20, 1L, false);
        var cache = new DeterministicRecipePlanner.CompilationCache(s.graph(), Map.of(), PlanningPreferences.empty(), 10_000);
        assertNull(cache.prepare(s.stock(), s.roots(), Set.of(), 19, 10_000, () -> {}));
        assertNotNull(cache.prepare(s.stock(), s.roots(), Set.of(), 20, 10_000, () -> {}).plan());
        assertEquals(1, cache.compilationCount());
    }

    @Test void anyChainAggregatesFiftyMillionWithoutQuantityExpansion() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); MaterialRef prev = mat("raw");
        for (int i = 0; i < 10_000; i++) { MaterialRef o = mat("any_" + i); recs.put(o, List.of(rec("any_" + i, o, 1L, any(prev, 1L)))); prev = o; }
        int states = -1;
        for (long amt : new long[] {1L, 50_000_000L}) {
            Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(mat("raw"), amt), List.of(any(prev, amt)));
            var r = plan(s, 10_000); assertEquals(10_000, r.steps().size());
            if (states >= 0) assertEquals(states, r.expandedStates());
            states = r.expandedStates(); assertEquals(0, r.backtracks()); assertFlow(s, r);
        }
    }

    @Test void anyVariantsLeaveTaglessStockForExactDemandInEitherOrder() {
        MaterialRef raw = mat("raw"), tA = mat("raw", "{variant:1}"), tB = mat("raw", "{variant:2}"), flex = mat("flexible"), exact = mat("exact");
        var g = new ImmutableRecipeGraph(Map.of(flex, List.of(rec("flexible", flex, 1L, any(raw, 1L))), exact, List.of(rec("exact", exact, 1L, need(raw, 1L)))));
        for (var roots : List.of(List.of(any(flex, 7L), need(exact, 3L)), List.of(need(exact, 3L), any(flex, 7L)))) {
            Scenario s = new Scenario(g, Map.of(raw, 3L, tA, 2L, tB, 5L), roots);
            assertNotNull(aggregate(s, 2)); var r = plan(s, 2); assertTrue(r.remaining().isEmpty()); assertFlow(s, r);
        }
    }

    @Test void anyDoesNotHideAnotherNbtProducer() {
        MaterialRef raw = mat("raw"), out = mat("output"), tagged = mat("output", "{variant:1}");
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(rec("missing", out, 1L, need(mat("missing"), 1L))), tagged, List.of(rec("tagged", tagged, 1L, any(raw, 1L)))));
        Scenario s = new Scenario(g, Map.of(raw, 10L), List.of(any(out, 10L)));
        assertNull(aggregate(s, 2));
        var r = plan(s, 2); assertEquals(id("tagged"), r.steps().get(0).recipeId()); assertFlow(s, r);
    }

    @Test void complexBoundaryStillAggregatesSharedSubgraph() {
        Scenario sh = shared(2, 3L, 4L, 0L); MaterialRef tgt = mat("target"), ch = mat("choice");
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(sh.graph().recipesByOutput());
        recs.put(tgt, List.of(rec("target", tgt, 1L, any(mat("consumer_0"), 1L), any(mat("consumer_1"), 1L), anyOf(1L, ch, mat("absent_choice")))));
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(mat("raw"), 2L, ch, 1L), List.of(any(tgt, 1L)));
        assertNull(aggregate(s, 4));
        var r = plan(s, 4);
        assertEquals(1, countOf(r, "shared")); assertEquals(2L, batchesOf(r, "shared")); assertEquals(4, r.steps().size()); assertFlow(s, r);
    }

    @Test void failedAggregatedBranchRestoresInventoryAndFlow() {
        MaterialRef tgt = mat("target"), mid = mat("intermediate"), rare = mat("rare"), com = mat("common"), comMid = mat("common_intermediate");
        var g = new ImmutableRecipeGraph(Map.of(
                tgt, List.of(rec("a_rare", tgt, 1L, any(mid, 1L)), rec("b_common", tgt, 1L, any(comMid, 1L))),
                mid, List.of(rec("intermediate", mid, 1L, any(rare, 1L))), comMid, List.of(rec("common_intermediate", comMid, 1L, any(com, 1L)))));
        Scenario s = new Scenario(g, Map.of(rare, 1L, com, 1L), List.of(any(tgt, 1L), partial(rare, 1L)));
        var r = plan(s, 4);
        assertEquals(2, r.steps().size()); assertEquals(id("b_common"), r.steps().get(1).recipeId()); assertTrue(r.backtracks() > 0); assertFlow(s, r);
    }

    @Test void laterMultipleProducerBoundaryDoesNotDisableEarlierSharedConsumers() {
        Scenario sh = shared(2, 3L, 4L, 0L); MaterialRef tgt = mat("target"), ch = mat("choice");
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(sh.graph().recipesByOutput());
        recs.put(ch, List.of(rec("choice_a", ch, 1L, need(mat("raw"), 1L)), rec("choice_b", ch, 1L, need(mat("missing"), 1L))));
        recs.put(tgt, List.of(rec("target", tgt, 1L, any(mat("consumer_0"), 1L), any(mat("consumer_1"), 1L), any(ch, 1L))));
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), Map.of(mat("raw"), 2L, ch, 1L), List.of(any(tgt, 1L)));
        assertNotNull(aggregate(s, 4));
        var r = plan(s, 4); assertEquals(1, countOf(r, "shared")); assertEquals(4, r.steps().size()); assertFlow(s, r);
    }

    @Test void tenThousandRecipeChainKeepsQuantitiesAggregated() {
        Scenario ch = chain(10_000, 1L, false); int states = -1;
        for (long amt : new long[] {1L, 10_000_000L, 50_000_000L}) {
            Scenario s = new Scenario(ch.graph(), Map.of(mat("raw"), amt), List.of(ch.roots().get(0).withCount(amt)));
            var r = plan(s, 10_000);
            assertEquals(10_000, r.steps().size()); assertTrue(r.steps().stream().allMatch(st -> st.batches() == amt));
            if (states != -1) assertEquals(states, r.expandedStates());
            states = r.expandedStates(); assertFlow(s, r);
        }
    }

    @Test void generalSearchCompletesDeepChainWithoutAggregation() {
        Scenario s = chain(2_000, 1L, true);
        assertNull(aggregate(s, 2_000));
        var r = plan(s, 2_000); assertEquals(2_000, r.steps().size()); assertFlow(s, r);
    }

    @Test void generalSearchCompletesWideGraphAndStockOnlyRequests() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>(); List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < 3_000; i++) {
            MaterialRef raw = mat("raw_" + i), out = mat("wide_" + i); stock.put(raw, 1L);
            recs.put(out, List.of(rec("wide_" + i, out, 1L, need(raw, 1L)))); roots.add(partial(out, 1L));
        }
        Scenario wide = new Scenario(new ImmutableRecipeGraph(recs), stock, roots);
        assertNull(aggregate(wide, 3_000)); assertFlow(wide, plan(wide, 3_000));
        Scenario stocked = new Scenario(new ImmutableRecipeGraph(Map.of()), stock, stock.keySet().stream().map(m -> need(m, 1L)).toList());
        assertFlow(stocked, plan(stocked, 1));
    }

    @Test void sharedIntermediateIsProducedOnceForTenThousandConsumers() {
        Scenario s = shared(10_000, 1L, 1L, 0L);
        var r = plan(s, 10_001);
        assertEquals(10_001, r.steps().size()); assertEquals(1, countOf(r, "shared")); assertEquals(10_000L, batchesOf(r, "shared")); assertFlow(s, r);
    }

    @Test void aggregateRoundingUsesExistingStockAndPreservesLeftovers() {
        Scenario s = shared(3, 5L, 4L, 2L);
        var r = plan(s, 4);
        assertEquals(4L, r.steps().get(0).batches()); assertEquals(3L, r.remaining().get(mat("shared"))); assertFlow(s, r);
    }

    @Test void smallSharedGraphAlsoAggregatesWithoutHiddenSizeThreshold() {
        Scenario s = shared(2, 1L, 1L, 0L);
        assertNotNull(aggregate(s, 3));
        var r = plan(s, 3); assertEquals(3, r.steps().size()); assertEquals(2L, r.steps().get(0).batches()); assertFlow(s, r);
    }

    @Test void rollbackAcrossHundredsOfCompletedTasksRestoresStockAndFlow() {
        MaterialRef rare = mat("rare"), com = mat("common"), tgt = mat("target");
        Map<MaterialRef, List<RecipeNode>> recs = Map.of(tgt, List.of(rec("a_spends_rare", tgt, 1L, need(rare, 1L)), rec("b_spends_common", tgt, 1L, need(com, 1L))));
        List<IngredientRef> roots = new ArrayList<>(List.of(need(tgt, 1L)));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(Map.of(rare, 1L, com, 1L));
        for (int i = 0; i < 700; i++) { MaterialRef st = mat("stored_" + i); roots.add(need(st, 1L)); stock.put(st, 1L); }
        roots.add(need(rare, 1L));
        Scenario s = new Scenario(new ImmutableRecipeGraph(recs), stock, roots);
        var r = plan(s, 1);
        assertTrue(r.backtracks() > 700); assertEquals(id("b_spends_common"), r.steps().get(0).recipeId()); assertFlow(s, r);
    }

    @Test void unsupportedSemanticsFallBackWithoutChangingInventory() {
        Scenario s = shared(2, 1L, 1L, 0L); var root = s.roots().get(0);
        for (var unsup : List.of(new IngredientRef(root.alternatives(), 1L, NbtMatchMode.PARTIAL),
                new IngredientRef(root.alternatives(), 1L, NbtMatchMode.EXACT, DemandRole.CATALYST),
                new IngredientRef(root.alternatives(), 1L, NbtMatchMode.EXACT, DemandRole.CONSUMED, false))) {
            assertNull(aggregate(new Scenario(s.graph(), s.stock(), List.of(unsup)), 10));
        }
        Map<MaterialRef, List<RecipeNode>> cyc = new LinkedHashMap<>(s.graph().recipesByOutput());
        cyc.put(mat("raw"), List.of(rec("cycle", mat("raw"), 1L, need(mat("shared"), 1L))));
        Scenario stocked = new Scenario(new ImmutableRecipeGraph(cyc), s.stock(), s.roots());
        assertNotNull(aggregate(stocked, 10)); assertFlow(stocked, plan(stocked, 10));
        assertNull(aggregate(new Scenario(new ImmutableRecipeGraph(cyc), Map.of(), s.roots()), 10));
    }

    @Test void forcedExcludedAndNoRecipeChoicesApplyToAggregation() {
        Scenario s = shared(2, 1L, 1L, 0L); MaterialRef sh = mat("shared");
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(s.graph().recipesByOutput());
        recs.put(sh, List.of(rec("shared", sh, 1L, need(mat("raw"), 1L)), rec("other", sh, 1L, need(mat("absent"), 1L))));
        var g = new ImmutableRecipeGraph(recs);
        assertNotNull(DeterministicRecipePlanner.tryPlan(g, s.stock(), s.roots(), Set.of(), Map.of(sh.itemId(), id("shared")), PlanningPreferences.empty(), 10, 1_000, () -> {}));
        assertNull(DeterministicRecipePlanner.tryPlan(g, s.stock(), s.roots(), Set.of(), Map.of(sh.itemId(), id("other")), PlanningPreferences.empty(), 10, 1_000, () -> {}));
        assertNull(DeterministicRecipePlanner.tryPlan(s.graph(), s.stock(), s.roots(), Set.of(sh), Map.of(), PlanningPreferences.empty(), 10, 1_000, () -> {}));
        assertNull(DeterministicRecipePlanner.tryPlan(s.graph(), s.stock(), s.roots(), Set.of(), Map.of(), new PlanningPreferences(Map.of(), Map.of(), Set.of(id("shared"))), 10, 1_000, () -> {}));
        assertNull(DeterministicRecipePlanner.tryPlan(s.graph(), s.stock(), s.roots(), Set.of(), Map.of(), new PlanningPreferences(Map.of(sh.itemId().toString(), RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of()), 10, 1_000, () -> {}));
    }

    @Test void budgetsStillStopLargePlansWithoutReturningPartialSuccess() {
        Scenario s = chain(1_000, 1L, false);
        var states = PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 1_000, 10, 100);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, states.status()); assertEquals(s.stock(), states.remaining());
        assertEquals(PureRecipePlanner.Status.STEP_LIMIT, PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 999, 100_000, 100).status());
        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, PureRecipePlanner.resolve(s.graph(), s.stock(), s.roots(), 1_000, 100_000, 100, 1L, () -> 2L).status());
    }

    @Test void aggregationRejectsOverflowInsteadOfSaturatingTheDemand() {
        assertNull(aggregate(shared(2, Long.MAX_VALUE, 1L, 0L), 10));
    }

    // ── Shared Scenario Factories ───────────────────────────────

    private static Scenario reviewedLayers(int lvls, boolean sparse, boolean aux, boolean split) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef raw = mat("raw"), fuel = mat("fuel"), left = raw, right = raw;
        for (int lvl = 1; lvl <= lvls; lvl++) {
            MaterialRef nl = mat("left_" + lvl), nr = mat("right_" + lvl);
            for (MaterialRef out : List.of(nl, nr)) {
                List<IngredientRef> f = sparse && lvl % 10 != 0 ? new ArrayList<>(List.of(need(out.equals(nl) ? left : right, 1L))) : new ArrayList<>(List.of(need(left, 1L), need(right, 1L)));
                List<IngredientRef> s = sparse ? new ArrayList<>(List.of(need(mat("absent"), 1L))) : new ArrayList<>(f);
                if (sparse) { if (aux) { f.add(need(fuel, 1L)); s.add(need(fuel, 1L)); } }
                else { f.add(need(mat("token_a"), 1L)); s.add(need(mat("token_b"), 1L)); }
                String name = out.itemId().getPath();
                recs.put(out, List.of(new RecipeNode(id(name + "_a"), out, sparse ? 1L : 2L, f), new RecipeNode(id(name + "_b"), out, sparse ? 1L : 3L, s)));
            }
            left = nl; right = nr;
        }
        MaterialRef root = mat("root");
        recs.put(root, List.of(rec("root", root, 1L, need(left, 1L), need(right, 1L))));
        long qty = sparse ? 1L << (lvls / 10 + 1) : 4L;
        return new Scenario(new ImmutableRecipeGraph(recs),
                sparse ? Map.of(raw, qty, fuel, qty * Math.max(4L, lvls * 2L))
                        : Map.of(raw, qty, mat("token_a"), split ? lvls : lvls * 4L, mat("token_b"), split ? lvls : lvls * 4L),
                List.of(need(root, 1L)));
    }

    private static Scenario craftedRouteTokens(int lvls, boolean split) {
        Scenario orig = reviewedLayers(lvls, false, false, split);
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(orig.graph().recipesByOutput());
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(orig.stock());
        for (String side : List.of("a", "b")) {
            MaterialRef tok = mat("token_" + side), rTok = mat("token_raw_" + side);
            recs.put(tok, List.of(rec("make_token_" + side, tok, 1L, need(rTok, 1L))));
            stock.put(rTok, stock.remove(tok));
        }
        return new Scenario(new ImmutableRecipeGraph(recs), stock, orig.roots());
    }

    private static Scenario sharedRoutes(int cons, boolean laterConflict) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef raw = mat("raw"), up = mat("upstream"), sh = mat("shared"), rare = mat("rare"), com = mat("common");
        recs.put(up, List.of(rec("upstream", up, 2L, need(raw, 1L))));
        recs.put(sh, List.of(rec("a_shared", sh, 1L, need(up, 1L), need(rare, 1L)), rec("b_shared", sh, 1L, need(up, 1L), need(com, 1L))));
        List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < cons; i++) { MaterialRef o = mat("consumer_" + i); recs.put(o, List.of(rec("consumer_" + i, o, 1L, need(sh, 1L)))); roots.add(need(o, 1L)); }
        if (laterConflict) roots.add(partial(rare, 6L));
        return new Scenario(new ImmutableRecipeGraph(recs), Map.of(raw, cons / 2L, rare, 6L, com, laterConflict ? 6L : 4L), roots);
    }

    private static Scenario nonEquivalentLayers(int lvls, boolean both, boolean split) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef raw = mat("raw"), left = raw, right = raw;
        for (int lvl = 1; lvl <= lvls; lvl++) {
            MaterialRef nl = mat("left_" + lvl), nr = mat("right_" + lvl);
            for (MaterialRef out : List.of(nl, nr)) {
                String n = out.itemId().getPath();
                RecipeNode f = both ? rec(n + "_a", out, 1L, need(left, 1L), need(right, 1L), need(mat("token_a"), 1L)) : rec(n + "_a", out, 1L, need(left, 1L), need(right, 1L));
                RecipeNode s = both ? rec(n + "_b", out, 1L, need(left, 1L), need(right, 1L), need(mat("token_b"), 1L)) : rec(n + "_b", out, 1L, need(mat("unavailable_raw"), 1L));
                recs.put(out, List.of(f, s));
            }
            left = nl; right = nr;
        }
        MaterialRef root = mat("root"); recs.put(root, List.of(rec("root", root, 1L, need(left, 1L), need(right, 1L))));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(); long q = 1L << (lvls + 1); stock.put(raw, q);
        if (both) { stock.put(mat("token_a"), split ? (q - 2L) / 2L : q); stock.put(mat("token_b"), split ? (q - 2L) / 2L : q); }
        return new Scenario(new ImmutableRecipeGraph(recs), stock, List.of(need(root, 1L)));
    }

    private static Scenario layered(int lvls, int alts, boolean co) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        MaterialRef left = mat("raw"), right = left;
        for (int lvl = 1; lvl <= lvls; lvl++) {
            MaterialRef nl = mat("left_" + lvl), nr = mat("right_" + lvl);
            for (MaterialRef out : List.of(nl, nr)) {
                RecipeNode f = rec(out.itemId().getPath(), out, 1L, need(left, 1L), need(right, 1L));
                if (co) f = withSide(f, mat(out.itemId().getPath() + "_side"));
                recs.put(out, alts == 1 ? List.of(f) : List.of(f, copyWithId(f, id(f.recipeId().getPath() + "_other"))));
            }
            left = nl; right = nr;
        }
        MaterialRef root = mat("root"); recs.put(root, List.of(rec("root", root, 1L, need(left, 1L), need(right, 1L))));
        return new Scenario(new ImmutableRecipeGraph(recs), Map.of(mat("raw"), 1L << (lvls + 1)), List.of(need(root, 1L)));
    }

    private static Scenario chain(int len, long amt, boolean general) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); MaterialRef prev = mat("raw");
        for (int i = 0; i < len; i++) {
            MaterialRef o = mat("chain_" + i);
            recs.put(o, List.of(rec("chain_" + i, o, 1L, new IngredientRef(List.of(prev), 1L, general ? NbtMatchMode.PARTIAL : NbtMatchMode.EXACT))));
            prev = o;
        }
        return new Scenario(new ImmutableRecipeGraph(recs), Map.of(mat("raw"), amt),
                List.of(new IngredientRef(List.of(prev), amt, general ? NbtMatchMode.PARTIAL : NbtMatchMode.EXACT)));
    }

    private static Scenario shared(int cons, long perCons, long outCnt, long existing) {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); MaterialRef sh = mat("shared");
        recs.put(sh, List.of(rec("shared", sh, outCnt, need(mat("raw"), 1L))));
        List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < cons; i++) { MaterialRef o = mat("consumer_" + i); recs.put(o, List.of(rec("consumer_" + i, o, 1L, need(sh, perCons)))); roots.add(need(o, 1L)); }
        Map<MaterialRef, Long> stock = new HashMap<>(Map.of(mat("raw"), Long.MAX_VALUE));
        if (existing > 0L) stock.put(sh, existing);
        return new Scenario(new ImmutableRecipeGraph(recs), stock, roots);
    }
}
