package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.planning.DeterministicRecipePlanner.CompilationCache.StockLookup;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.mods.enigmaticlegacy.EnigmaticLegacyPlanning;
import com.huanghuang.rsintegration.mods.slashblade.SlashBladePlanning;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static com.huanghuang.rsintegration.testutil.SlashBladeFixtures.blade;
import static com.huanghuang.rsintegration.testutil.SlashBladeFixtures.ingredient;
import static org.junit.jupiter.api.Assertions.*;

class PlanningLookupCacheTest extends BootstrapTest {
    private static final PlanningLookupCache.Limits UNCACHED = new PlanningLookupCache.Limits(0, 0, 0, 0);
    private static final ResourceLocation TOOL = id("tool"), POTION = ResourceLocation.parse("minecraft:potion"), EARTH_HEART = ResourceLocation.parse("enigmaticlegacy:earth_heart");
    private static final String REQUIRED = "{Unbreakable:1}", STOCKED = "{Damage:0,Unbreakable:1b}", AWKWARD_POTION = "{Potion:\"minecraft:awkward\"}";

    @BeforeAll static void registerNbtRules() { EnigmaticLegacyPlanning.register(); SlashBladePlanning.register(); }

    private static MaterialRef mat(String p) { return new MaterialRef(id(p), ""); }
    private static MaterialRef mat(ResourceLocation r, String nbt) { return new MaterialRef(r, nbt); }
    private static IngredientRef ing(MaterialRef m, long c) { return new IngredientRef(List.of(m), c); }
    private static IngredientRef any(MaterialRef m) { return new IngredientRef(List.of(m), 1, NbtMatchMode.ANY); }
    private static IngredientRef partial(MaterialRef m, long c) { return new IngredientRef(List.of(m), c, NbtMatchMode.PARTIAL); }
    private static RecipeNode rec(String p, MaterialRef out, long c, IngredientRef... ins) { return new RecipeNode(id(p), out, c, List.of(ins)); }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void coldProducerIndexHonorsBudgetInsideOneOutputBucket(boolean manyCoProducts) {
        var out = mat("single_bucket");
        var nodes = new ArrayList<RecipeNode>();
        var extras = new LinkedHashMap<MaterialRef, Long>();
        for (int i = 0; i < 64; i++) {
            if (manyCoProducts) extras.put(mat("side_" + i), 1L);
            else nodes.add(rec("free_" + i, out, 1));
        }
        if (manyCoProducts) nodes.add(rec("many_outputs", out, 1).withAdditionalGuaranteedOutputs(extras));
        var graph = new ImmutableRecipeGraph(Map.of(out, nodes));
        var work = new AtomicInteger();
        Runnable limit = () -> {
            if (work.incrementAndGet() > 8) throw new CancellationException();
        };
        if (!manyCoProducts) {
            assertThrows(CancellationException.class, () -> PlanningLookupCache.producers(graph, out.itemId(), limit));
            work.set(0);
        }
        assertThrows(CancellationException.class, () -> PlanningLookupCache.producerIndex(graph, limit));
        assertEquals(nodes, PlanningLookupCache.producerIndex(graph).producers(out.itemId()));
    }

    @Test void compilerSuffixesVisitUnrelatedInventoryOnlyDuringRequestIndexConstruction() {
        MaterialRef raw = mat(TOOL, "{v:1}"); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < 128; i++) { MaterialRef o = mat("suffix_" + i); recs.put(o, List.of(rec("suffix_recipe_" + i, o, 1, partial(raw, 1)))); roots.add(ing(o, 1)); }
        var g = new ImmutableRecipeGraph(recs); int base = 0;
        for (int u : new int[] {0, 10000}) {
            Map<MaterialRef, Long> stock = new LinkedHashMap<>(); stock.put(raw, 128L);
            for (int i = 0; i < u; i++) stock.put(mat("suffix_unrelated_" + i), 1L);
            var cache = new DeterministicRecipePlanner.CompilationCache(g, Map.of(), PlanningPreferences.empty(), 65_536); cache.trackStock(stock);
            AtomicInteger work = new AtomicInteger();
            for (int i = 0; i < roots.size(); i++) assertNull(cache.prepare(stock, roots.subList(i, roots.size()), Set.of(), 1000, 65_536, work::incrementAndGet));
            if (u == 0) base = work.get(); else assertTrue(work.get() - base <= u + 128 * 128, "work=" + work.get());
        }
    }

    @Test void compilerStockFamiliesShareOneBuildAndTrackPositiveVariantsThroughRollback() {
        MaterialRef fam = mat(TOOL, ""), f = mat(TOOL, "{v:1}"), s = mat(TOOL, "{v:2}"), fl = MaterialRef.fluid(TOOL);
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(); stock.put(f, 1L); stock.put(s, 2L); stock.put(fl, 3L);
        for (int i = 0; i < 10000; i++) stock.put(mat("compiler_unrelated_" + i), 1L);
        var cache = new DeterministicRecipePlanner.CompilationCache(lookupGraph(2), Map.of(), PlanningPreferences.empty(), 65_536); cache.trackStock(stock);
        AtomicInteger work = new AtomicInteger();
        for (int i = 0; i < 128; i++) { assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet)); assertTrue(cache.hasStockFamily(stock, fl, work::incrementAndGet)); }
        assertEquals(stock.size(), work.get());
        cache.stockChanged(f, 1, 0); stock.remove(f); assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet));
        cache.stockChanged(s, 2, 0); stock.remove(s); assertFalse(cache.hasStockFamily(stock, fam, work::incrementAndGet)); assertTrue(cache.hasStockFamily(stock, fl, work::incrementAndGet));
        MaterialRef cr = mat(TOOL, "{new:1}"); cache.stockChanged(cr, 0, 4); stock.put(cr, 4L); assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet));
        cache.stockChanged(s, 0, 2); stock.put(s, 2L); cache.stockChanged(cr, 4, 0); stock.remove(cr); assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet));
        cache.stockChanged(s, 2, 0); stock.remove(s); assertFalse(cache.hasStockFamily(stock, fam, work::incrementAndGet));
        cache.stockChanged(f, 0, 1); stock.put(f, 1L); assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet)); assertEquals(10003, work.get());
        assertFalse(cache.hasStockFamily(Map.of(fl, 1L), fam, work::incrementAndGet));
        assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet)); assertEquals(10004, work.get());
        cache.trackStock(stock);
        assertThrows(CancellationException.class, () -> cache.hasStockFamily(stock, fam, () -> { throw new CancellationException(); }));
        work.set(0); assertTrue(cache.hasStockFamily(stock, fam, work::incrementAndGet)); assertEquals(stock.size(), work.get());
    }

    @Test void persistentFailureSnapshotsCompareExactValuesAcrossHashCollisionsAndRollback() {
        var empty = PureRecipePlanner.StateMap.<String, Long>empty(); var first = empty.with("Aa", 1L).with("BB", 2L);
        assertEquals("Aa".hashCode(), "BB".hashCode()); assertEquals(first, empty.with("BB", 2L).with("Aa", 1L));
        assertNotEquals(first, empty.with("Aa", 2L).with("BB", 1L)); assertEquals(1L, first.get("Aa"));
        var ch = first.with("Aa", 4L).with("BB", null); assertEquals(1L, first.get("Aa")); assertEquals(2L, first.get("BB"));
        assertEquals(first, ch.with("BB", 2L).with("Aa", 1L));
        var fwd = empty; var rev = empty;
        for (int i = 0; i < 2000; i++) { fwd = fwd.with("key-" + i, (long) i); rev = rev.with("key-" + (1999 - i), (long) (1999 - i)); }
        assertEquals(fwd, rev); var snap = fwd;
        for (int i = 0; i < 2000; i++) fwd = fwd.with("key-" + i, null);
        assertEquals(empty, fwd); assertEquals(2000, snap.size()); assertEquals(1999L, snap.get("key-1999"));
    }

    @Test void routeStockLookupPreservesMatchingCountsAndStopsWhenSufficient() {
        MaterialRef f = mat(TOOL, "{grade:1,owner:\"a\"}"), s = mat(TOOL, "{grade:1,owner:\"b\"}"), rej = mat(TOOL, "{grade:2}"), p = mat(TOOL, "{grade:1}");
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(f, 2L); stock.put(s, 3L); stock.put(rej, Long.MAX_VALUE); stock.put(MaterialRef.fluid(TOOL), Long.MAX_VALUE); stock.put(mat("unrelated"), Long.MAX_VALUE);
        var ov = new IngredientRef(List.of(p, p, mat(TOOL, "{owner:\"b\"}")), 5, NbtMatchMode.PARTIAL);
        var lk = new StockLookup(stock, () -> {});
        assertTrue(lk.stockCanSatisfy(ov, 5, () -> {})); assertFalse(lk.stockCanSatisfy(ov, 6, () -> {}));
        assertTrue(lk.stockCanSatisfy(ing(f, 2), 2, () -> {})); assertFalse(lk.stockCanSatisfy(ing(f, 3), 3, () -> {}));
        assertTrue(lk.stockCanSatisfy(any(p), Long.MAX_VALUE, () -> {}));
        stock.put(f, 0L); stock.put(s, 2L); assertFalse(lk.stockCanSatisfy(ov, 3, () -> {}));
        stock.remove(s); assertFalse(lk.stockCanSatisfy(ov, 1, () -> {}));
        stock.put(s, 3L); stock.put(f, 2L); assertTrue(lk.stockCanSatisfy(ov, 5, () -> {}));
        stock.put(f, null); stock.put(s, -1L); assertFalse(lk.stockCanSatisfy(ov, 1, () -> {}));
        stock.put(f, 10L); for (int i = 0; i < 1000; i++) stock.put(mat(TOOL, "{tail:" + i + "}"), 1L);
        lk = new StockLookup(stock, () -> {}); AtomicInteger checks = new AtomicInteger();
        assertTrue(lk.stockCanSatisfy(new IngredientRef(List.of(p), 10, NbtMatchMode.ANY), 10, checks::incrementAndGet));
        assertEquals(2, checks.get());
        assertFalse(new StockLookup(Map.of(MaterialRef.fluid(TOOL), Long.MAX_VALUE), () -> {}).stockCanSatisfy(any(f), 1, () -> {}));
    }

    @Test void routeStockLookupKeepsSpecialNbtAndAlternativeSemantics() {
        List<MaterialRef> vars = List.of(mat(TOOL, ""), mat(TOOL, REQUIRED), mat(TOOL, STOCKED), mat(TOOL, "{Damage:2}"),
                new MaterialRef(TOOL, "", true), new MaterialRef(TOOL, "{Damage:1}", false, true),
                mat(POTION, AWKWARD_POTION), mat(POTION, "{Potion:\"minecraft:awkward\",Purity:2}"),
                mat(EARTH_HEART, ""), mat(EARTH_HEART, "{isTainted:1b}"), mat(EARTH_HEART, "{isTainted:1}"));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(); for (int i = 0; i < vars.size(); i++) stock.put(vars.get(i), (long) (i + 1));
        var lk = new StockLookup(stock, () -> {});
        for (NbtMatchMode m : NbtMatchMode.values()) for (MaterialRef v : vars) {
            var dem = new IngredientRef(List.of(v, vars.get(0), v), 1, m);
            long exp = stock.entrySet().stream().filter(e -> ImmutableRecipeGraphProjector.matchesIngredient(e.getKey(), dem)).mapToLong(Map.Entry::getValue).sum();
            assertEquals(exp > 0, lk.stockCanSatisfy(dem, 1, () -> {})); assertTrue(lk.stockCanSatisfy(dem, exp, () -> {})); assertFalse(lk.stockCanSatisfy(dem, exp + 1, () -> {}));
        }
        var heart = new IngredientRef(List.of(mat(EARTH_HEART, "{isTainted:1}")), 1, NbtMatchMode.EXACT);
        assertTrue(new StockLookup(Map.of(mat(EARTH_HEART, "{isTainted:1b}"), 1L), () -> {}).stockCanSatisfy(heart, 1, () -> {}));
        assertFalse(new StockLookup(Map.of(mat(EARTH_HEART, ""), 1L), () -> {}).stockCanSatisfy(heart, 1, () -> {}));
        var bd = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(ingredient("ak:rage", 1000, 10), 1));
        assertTrue(new StockLookup(Map.of(ImmutableRecipeGraphProjector.material(blade("ak:rage", 1200, 15), true), 1L), () -> {}).stockCanSatisfy(bd, 1, () -> {}));
        assertFalse(new StockLookup(Map.of(ImmutableRecipeGraphProjector.material(blade("ak:rage", 999, 15), true), 1L,
                ImmutableRecipeGraphProjector.material(blade("ak:greedy", 1200, 15), true), 1L), () -> {}).stockCanSatisfy(bd, 1, () -> {}));
    }

    @Test void routePrecheckRefreshesStockAndReusesLookupForOneStepSupply() {
        MaterialRef out = mat("one_step_target"), mid = mat("one_step_middle"), raw = mat("one_step_raw"), oth = mat("one_step_other");
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(rec("one_step_left", out, 1, ing(mid, 3)), rec("one_step_right", out, 1, ing(oth, 1))),
                mid, List.of(rec("one_step_supply", mid, 2, ing(raw, 2), ing(raw, 1)))));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(Map.of(raw, 6L, oth, 1L));
        for (int i = 0; i < 3770; i++) stock.put(mat("one_step_unrelated_" + i), 1L);
        var cache = new DeterministicRecipePlanner.CompilationCache(g, Map.of(), PlanningPreferences.empty(), 65_536);
        cache.prepare(stock, List.of(ing(out, 1)), Set.of(), 64, 65_536, () -> {}); assertTrue(cache.hasRouteChoices());
        AtomicInteger work = new AtomicInteger(); assertFalse(cache.needsTransitiveRouteProbe(stock, work::incrementAndGet)); assertTrue(work.get() < stock.size() + 30);
        stock.put(raw, 5L); assertTrue(cache.needsTransitiveRouteProbe(stock, () -> {}));
        stock.put(mid, 3L); assertFalse(cache.needsTransitiveRouteProbe(stock, () -> {}));
        stock.remove(mid); assertTrue(cache.needsTransitiveRouteProbe(stock, () -> {}));
        stock.put(raw, 6L); assertFalse(cache.needsTransitiveRouteProbe(stock, () -> {}));
        for (int failAt : List.of(1, stock.size(), stock.size() + 2)) {
            AtomicInteger vis = new AtomicInteger();
            assertThrows(DeterministicRecipePlanner.ProbeLimitReached.class, () -> cache.needsTransitiveRouteProbe(stock, () -> { if (vis.incrementAndGet() == failAt) throw new DeterministicRecipePlanner.ProbeLimitReached(); }));
            assertEquals(failAt, vis.get()); assertFalse(cache.needsTransitiveRouteProbe(stock, () -> {}));
        }
        var canc = new CancellationException(); assertSame(canc, assertThrows(CancellationException.class, () -> cache.needsTransitiveRouteProbe(stock, () -> { throw canc; })));
        var dl = new IllegalStateException("deadline"); assertSame(dl, assertThrows(IllegalStateException.class, () -> cache.needsTransitiveRouteProbe(stock, () -> { throw dl; })));
    }

    @Test void routeInputChecksIndexUnrelatedStockOnlyOnce() {
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); List<IngredientRef> roots = new ArrayList<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int i = 0; i < 20; i++) {
            MaterialRef o = mat("review_choice_" + i), l = mat("review_raw_a_" + i), r = mat("review_raw_b_" + i);
            recs.put(o, List.of(rec("review_a_" + i, o, 1, ing(l, 1)), rec("review_b_" + i, o, 1, ing(r, 1))));
            stock.put(l, 1L); stock.put(r, 1L); roots.add(ing(o, 1));
        }
        for (int i = 40; i < 3770; i++) stock.put(mat("review_unrelated_" + i), 1L);
        var cache = new DeterministicRecipePlanner.CompilationCache(new ImmutableRecipeGraph(recs), Map.of(), PlanningPreferences.empty(), 65_536);
        cache.prepare(stock, roots, Set.of(), 64, 65_536, () -> {}); assertTrue(cache.hasRouteChoices());
        for (int r = 0; r < 3; r++) { AtomicInteger v = new AtomicInteger(); assertFalse(cache.needsTransitiveRouteProbe(stock, v::incrementAndGet)); assertEquals(stock.size() + 120, v.get()); }
        for (int i = 3770; i < 4770; i++) stock.put(mat("review_unrelated_" + i), 1L);
        AtomicInteger lg = new AtomicInteger(); assertFalse(cache.needsTransitiveRouteProbe(stock, lg::incrementAndGet)); assertEquals(4770 + 120, lg.get());
    }

    @Test void fifthDerivedGraphEvictsOnlyLeastRecentlyUsedIndex() {
        ImmutableRecipeGraphProjector.clearCache();
        MaterialRef o = mat("review_cache_output");
        var hot = new ImmutableRecipeGraph(Map.of(o, List.of(rec("review_cache_recipe", o, 1, ing(mat("review_cache_raw"), 1)))));
        AtomicInteger b = new AtomicInteger(); var init = countedProducerIndex(hot, b);
        var oldest = new ImmutableRecipeGraph(hot.recipesByOutput()); var oldIdx = countedProducerIndex(oldest, b);
        List<ImmutableRecipeGraph> others = new ArrayList<>(); List<RecipeProducerIndex> oIdxs = new ArrayList<>();
        for (int i = 0; i < 2; i++) { var g = new ImmutableRecipeGraph(hot.recipesByOutput()); others.add(g); oIdxs.add(countedProducerIndex(g, b)); }
        assertEquals(4, b.get()); assertSame(init, countedProducerIndex(hot, b));
        countedProducerIndex(new ImmutableRecipeGraph(hot.recipesByOutput()), b);
        assertSame(init, countedProducerIndex(hot, b)); assertEquals(5, b.get());
        for (int i = 0; i < others.size(); i++) assertSame(oIdxs.get(i), countedProducerIndex(others.get(i), b));
        assertEquals(5, b.get()); assertNotSame(oldIdx, countedProducerIndex(oldest, b)); assertEquals(6, b.get());
        ImmutableRecipeGraphProjector.clearCache();
    }

    private static RecipeProducerIndex countedProducerIndex(ImmutableRecipeGraph g, AtomicInteger b) {
        AtomicBoolean s = new AtomicBoolean(); return PlanningLookupCache.producerIndex(g, () -> { if (s.compareAndSet(false, true)) b.incrementAndGet(); });
    }

    @Test void requestLocalHitsAlsoRefreshSharedProducerRecency() {
        ImmutableRecipeGraphProjector.clearCache(); var hot = lookupGraph(2); var oldest = new ImmutableRecipeGraph(hot.recipesByOutput());
        RecipeProducerIndex[] ret = new RecipeProducerIndex[2];
        try {
            PlanningLookupCache.run(() -> {
                ret[0] = PlanningLookupCache.producerIndex(hot); ret[1] = PlanningLookupCache.producerIndex(oldest);
                PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(hot.recipesByOutput()));
                PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(hot.recipesByOutput()));
                assertSame(ret[0], PlanningLookupCache.producerIndex(hot));
                PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(hot.recipesByOutput())); return null;
            });
            assertSame(ret[0], PlanningLookupCache.producerIndex(hot)); assertNotSame(ret[1], PlanningLookupCache.producerIndex(oldest));
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }

    @Test void reloadDoesNotRepublishOldRequestLocalProducerIndex() {
        ImmutableRecipeGraphProjector.clearCache(); var g = lookupGraph(2);
        try {
            var old = PlanningLookupCache.run(() -> { var idx = PlanningLookupCache.producerIndex(g); ImmutableRecipeGraphProjector.clearCache(); assertSame(idx, PlanningLookupCache.producerIndex(g)); return idx; });
            assertNotSame(old, PlanningLookupCache.producerIndex(g));
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }

    @Test void concurrentProducerBuildsConvergeWithoutHoldingCacheLock() throws Exception {
        ImmutableRecipeGraphProjector.clearCache(); var g = lookupGraph(2); var bar = new CyclicBarrier(2); var ex = Executors.newFixedThreadPool(2);
        try {
            var f1 = ex.submit(() -> concurrentProducerBuild(g, bar)); var f2 = ex.submit(() -> concurrentProducerBuild(g, bar));
            var res = f1.get(10, TimeUnit.SECONDS); assertSame(res, f2.get(10, TimeUnit.SECONDS)); assertSame(res, PlanningLookupCache.producerIndex(g));
            for (int i = 0; i < 3; i++) PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(g.recipesByOutput()));
            var hA = ex.submit(() -> PlanningLookupCache.producerIndex(g)); var hB = ex.submit(() -> PlanningLookupCache.producerIndex(g));
            assertSame(res, hA.get(5, TimeUnit.SECONDS)); assertSame(res, hB.get(5, TimeUnit.SECONDS));
            PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(g.recipesByOutput())); assertSame(res, PlanningLookupCache.producerIndex(g));
        } finally { ex.shutdownNow(); ImmutableRecipeGraphProjector.clearCache(); }
    }

    private static RecipeProducerIndex concurrentProducerBuild(ImmutableRecipeGraph g, CyclicBarrier bar) {
        AtomicBoolean first = new AtomicBoolean(true);
        return PlanningLookupCache.producerIndex(g, () -> { if (first.compareAndSet(true, false)) try { bar.await(5, TimeUnit.SECONDS); } catch (Exception e) { throw new IllegalStateException(e); } });
    }

    @Test void reloadDuringProducerBuildCannotReplaceNewGeneration() throws Exception {
        ImmutableRecipeGraphProjector.clearCache(); var g = lookupGraph(2); CountDownLatch b = new CountDownLatch(1), res = new CountDownLatch(1);
        var ex = Executors.newFixedThreadPool(2);
        try {
            AtomicBoolean first = new AtomicBoolean(true);
            var old = ex.submit(() -> PlanningLookupCache.producerIndex(g, () -> {
                if (!first.compareAndSet(true, false)) return; b.countDown();
                try { if (!res.await(5, TimeUnit.SECONDS)) throw new IllegalStateException(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new CancellationException(); }
            }));
            assertTrue(b.await(5, TimeUnit.SECONDS));
            var cur = ex.submit(() -> { ImmutableRecipeGraphProjector.clearCache(); return PlanningLookupCache.producerIndex(g); }).get(5, TimeUnit.SECONDS);
            res.countDown(); assertNotSame(cur, old.get(5, TimeUnit.SECONDS)); assertSame(cur, PlanningLookupCache.producerIndex(g));
        } finally { res.countDown(); ex.shutdownNow(); ImmutableRecipeGraphProjector.clearCache(); }
    }

    @Test void staticDependencyIndexUsesGraphIdentityAndReloadBoundary() {
        MaterialRef raw = mat("index_seed"), mid = mat("index_middle"), out = mat("index_target");
        RecipeNode f = rec("index_first", mid, 1, ing(raw, 1)), l = rec("index_last", out, 1, ing(mid, 1));
        var g = new ImmutableRecipeGraph(Map.of(mid, List.of(f), out, List.of(l))); ImmutableRecipeGraphProjector.clearCache();
        for (int run = 0; run < 3; run++) {
            int rep = run;
            PlanningLookupCache.run(() -> {
                assertEquals(rep != 1, new PureRecipePlanner.SeededReachability(g, rep == 1 ? Map.of() : Map.of(raw, 1L), () -> {}).canReach(l));
                assertEquals(rep == 0 ? 1 : 0, PlanningLookupCache.currentStats().producerIndexBuilds()); return null;
            });
        }
        var der = new ImmutableRecipeGraph(Map.of(mid, List.of(f.withOutputAndInputs(mid, List.of(ing(mat("other_seed"), 1)))), out, List.of(l)));
        assertNotSame(PlanningLookupCache.producerIndex(g), PlanningLookupCache.producerIndex(der));
        assertFalse(new PureRecipePlanner.SeededReachability(der, Map.of(raw, 1L), () -> {}).canReach(l));
        var prev = PlanningLookupCache.producerIndex(g); ImmutableRecipeGraphProjector.clearCache(); assertNotSame(prev, PlanningLookupCache.producerIndex(g));
        ImmutableRecipeGraphProjector.clearCache(); AtomicBoolean rel = new AtomicBoolean();
        var ig = PlanningLookupCache.producerIndex(g, () -> { if (rel.compareAndSet(false, true)) ImmutableRecipeGraphProjector.clearCache(); });
        assertNotSame(ig, PlanningLookupCache.producerIndex(g));
        var ret = PlanningLookupCache.producerIndex(g); for (int i = 0; i < 4; i++) PlanningLookupCache.producerIndex(new ImmutableRecipeGraph(g.recipesByOutput()));
        assertNotSame(ret, PlanningLookupCache.producerIndex(g)); ImmutableRecipeGraphProjector.clearCache();
    }

    @Test void exhaustedLocalProbeRetainsCandidatesAndMainSearchStillSolves() {
        MaterialRef raw = mat("budget_raw"), tgt = mat("budget_target"); List<MaterialRef> ch = new ArrayList<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int i = 0; i < 1200; i++) ch.add(mat("budget_missing_" + i)); ch.add(raw); stock.put(raw, 1L);
        for (int i = 0; i < 3000; i++) stock.put(new MaterialRef(id("budget_unrelated"), "{variant:" + i + "}"), 1L);
        RecipeNode r = new RecipeNode(id("budget_recipe"), tgt, 1, List.of(new IngredientRef(ch, 1)));
        var g = new ImmutableRecipeGraph(Map.of(tgt, List.of(r)));
        PlanningLookupCache.run(() -> {
            assertTrue(new PureRecipePlanner.SeededReachability(g, stock, () -> {}).canReach(r));
            assertTrue(PlanningLookupCache.currentStats().localProbeExhaustions() > 0);
            assertTrue(PureRecipePlanner.resolve(g, stock, List.of(ing(tgt, 1)), 64).feasible()); return null;
        });
    }

    @Test void fixedLargeGraphReachabilityMeasurement() {
        MaterialRef seed = mat("bench_seed"), tgt = mat("bench_target"); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); List<RecipeNode> tgts = new ArrayList<>();
        for (int i = 0; i < 8; i++) tgts.add(rec("bench_target_" + i, tgt, 1, ing(seed, 1))); recs.put(tgt, tgts);
        for (int i = 0; i < 12102; i++) {
            MaterialRef o = mat("bench_output_" + i); List<IngredientRef> ins = new ArrayList<>();
            for (int j = 0; j < 5; j++) ins.add(ing(mat("bench_raw_" + (i % 3770)), 1));
            recs.put(o, List.of(new RecipeNode(id("bench_recipe_" + i), o, 1, ins)));
        }
        var g = new ImmutableRecipeGraph(recs); Map<MaterialRef, Long> stock = new LinkedHashMap<>(); stock.put(seed, 1L);
        for (int i = 0; i < 3769; i++) stock.put(mat("bench_raw_" + i), 1L);
        PlanningLookupCache.run(() -> { ImmutableRecipeGraphProjector.publishCompiled(null, 0, g, 0); return null; });
        try {
            for (int rep = 0; rep < 6; rep++) {
                PlanningLookupCache.run(() -> {
                    var reach = new PureRecipePlanner.SeededReachability(g, stock, () -> {});
                    for (RecipeNode n : tgts) assertTrue(reach.canReach(n));
                    assertTrue(PureRecipePlanner.resolve(g, stock, List.of(partial(tgt, 1)), 64).feasible()); return null;
                });
            }
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }

    @Test void cachedNbtMatchesUncachedReferenceIncludingMalformedAndOrdinaryTags() {
        List<String> tags = Arrays.asList(null, "", " ", "{}", REQUIRED, STOCKED, "{Damage:1,Unbreakable:1b}", "{Damage:0,Unbreakable:0b}",
                "{Damage:0,Unbreakable:1b,RepairCost:8,itemModifier:\"celestial_forge:vicious\"}", "{Damage:0,Unbreakable:1b,RepairCost:8,itemModifier:\"celestial_forge:other\"}",
                "{Damage:2}", "{Potion:\"minecraft:water\"}", "{Enchantments:[{id:\"test:sharpness\",lvl:1s}]}", "{custom:{level:1}}", "{custom:{level:1b}}", "{broken", "{Damage:\"zero\"}");
        PlanningLookupCache.run(() -> {
            for (int r = 0; r < 3; r++) for (String e : tags) for (String a : tags) for (boolean p : List.of(false, true))
                assertEquals(referenceNbt(e, a, p), PlanningLookupCache.matchesNbt(e, a, p));
            assertTrue(PlanningLookupCache.currentStats().nbtCacheHits() > 0); return null;
        });
        assertFalse(PlanningLookupCache.isActive());
    }

    @Test void normalizationDoesNotMutateCachedOrdinaryExactState() {
        PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.exactNbtMatches(REQUIRED, STOCKED));
            assertFalse(ImmutableRecipeGraphProjector.exactNbtMatches("{Damage:0}", STOCKED));
            assertFalse(ImmutableRecipeGraphProjector.partialNbtMatches("{Damage:1}", STOCKED));
            assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches("{Damage:0}", STOCKED));
            assertTrue(ImmutableRecipeGraphProjector.exactNbtMatches(REQUIRED, STOCKED)); return null;
        });
    }

    @Test void repeatedIngredientMatchReusesTheCompleteResult() {
        var act = mat(TOOL, STOCKED); var i = partial(mat(TOOL, REQUIRED), 1);
        PlanningLookupCache.run(() -> {
            for (int r = 0; r < 100; r++) assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(act, i));
            assertEquals(2, PlanningLookupCache.currentStats().nbtParses()); assertEquals(0, PlanningLookupCache.currentStats().nbtCacheHits()); return null;
        });
    }

    @Test void identicalPotionExactMatchUsesStringFastPathBeforePurityFallback() {
        var p = mat(POTION, AWKWARD_POTION);
        PlanningLookupCache.run(() -> { assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(p, new IngredientRef(List.of(p), 1, NbtMatchMode.EXACT))); assertEquals(0, PlanningLookupCache.currentStats().nbtParses()); return null; });
    }

    @Test void potionPurityFallbackUsesPlanningNbtCacheWithoutChangingExactSemantics() {
        var tagged = mat(POTION, "{Potion:\"minecraft:awkward\",Purity:2}");
        PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(tagged, new IngredientRef(List.of(mat(POTION, AWKWARD_POTION)), 1, NbtMatchMode.EXACT)));
            assertEquals(2, PlanningLookupCache.currentStats().nbtParses()); assertTrue(PlanningLookupCache.currentStats().nbtCacheHits() > 0); return null;
        });
        PlanningLookupCache.run(() -> { assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(tagged, new IngredientRef(List.of(mat(POTION, "{Potion:\"minecraft:healing\"}")), 1, NbtMatchMode.EXACT))); return null; });
    }

    @Test void taintedEarthHeartFallbackUsesPlanningNbtCacheAcrossNumericTagTypes() {
        PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(mat(EARTH_HEART, "{isTainted:1b}"), new IngredientRef(List.of(mat(EARTH_HEART, "{isTainted:1}")), 1, NbtMatchMode.EXACT)));
            assertEquals(2, PlanningLookupCache.currentStats().nbtParses()); assertTrue(PlanningLookupCache.currentStats().nbtCacheHits() > 0); return null;
        });
    }

    @Test void ingredientMatchCacheIsIdentityScopedAndPreservesNbtModes() {
        var act = mat(TOOL, STOCKED); var exp = mat(TOOL, REQUIRED);
        PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(act, new IngredientRef(List.of(exp), 1, NbtMatchMode.EXACT)));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(act, partial(exp, 1)));
            assertEquals(2, PlanningLookupCache.currentStats().nbtCacheHits()); return null;
        });
        var oa = mat(TOOL, "{quality:1,owner:7}"); var oe = mat(TOOL, "{quality:1}");
        PlanningLookupCache.run(() -> {
            assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(oa, new IngredientRef(List.of(oe), 1, NbtMatchMode.EXACT)));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(oa, partial(oe, 1))); return null;
        });
    }

    @Test void nestedScopesReuseParsingAndReleaseItAfterTheRequest() {
        var st = PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.exactNbtMatches(REQUIRED, STOCKED));
            PlanningLookupCache.run(() -> { assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(REQUIRED, STOCKED)); return null; });
            assertTrue(ImmutableRecipeGraphProjector.exactNbtMatches(REQUIRED, STOCKED));
            return PlanningLookupCache.currentStats();
        });
        assertEquals(2, st.nbtParses()); assertEquals(4, st.nbtCacheHits()); assertFalse(PlanningLookupCache.isActive());
        PlanningLookupCache.run(() -> {
            assertEquals(0, PlanningLookupCache.currentStats().cachedTags());
            assertTrue(ImmutableRecipeGraphProjector.exactNbtMatches(REQUIRED, STOCKED));
            assertEquals(2, PlanningLookupCache.currentStats().nbtParses()); return null;
        });
    }

    @Test void generationCacheReusesParsedNbtAcrossRequestsAndClearsOnReload() {
        String nbt = "{owner:42,quality:3}"; PlanningLookupCache.replaceSharedNbtCache(lookupGraph(1));
        try {
            var s1 = PlanningLookupCache.run(() -> { assertTrue(PlanningLookupCache.matchesNbt(nbt, nbt, true)); return PlanningLookupCache.currentStats(); });
            var s2 = PlanningLookupCache.run(() -> { assertTrue(PlanningLookupCache.matchesNbt(nbt, nbt, true)); return PlanningLookupCache.currentStats(); });
            assertEquals(1, s1.nbtParses()); assertEquals(0, s2.nbtParses()); assertTrue(s2.nbtCacheHits() > 0);
            PlanningLookupCache.clearSharedNbtCache();
            assertEquals(1, PlanningLookupCache.run(() -> { assertTrue(PlanningLookupCache.matchesNbt(nbt, nbt, true)); return PlanningLookupCache.currentStats(); }).nbtParses());
        } finally { PlanningLookupCache.clearSharedNbtCache(); }
    }

    @Test void exceptionAndCancellationReleaseTheRequestScope() {
        assertThrows(IllegalStateException.class, () -> PlanningLookupCache.run(() -> { ImmutableRecipeGraphProjector.partialNbtMatches(REQUIRED, STOCKED); throw new IllegalStateException(); }));
        assertFalse(PlanningLookupCache.isActive());
        var g = lookupGraph(0);
        try { Thread.currentThread().interrupt(); assertThrows(CancellationException.class, () -> PlanningLookupCache.run(() -> ImmutableRecipeGraphProjector.candidates(g, mat(TOOL, ""), NbtMatchMode.ANY))); }
        finally { Thread.interrupted(); }
        assertFalse(PlanningLookupCache.isActive());
    }

    @Test void concurrentRequestsDoNotShareMutableParsedState() throws Exception {
        var w = Executors.newFixedThreadPool(2); var bar = new CyclicBarrier(2);
        try {
            for (var fut : List.of(w.submit(() -> parallelRequest("{owner:1}", bar)), w.submit(() -> parallelRequest("{owner:2}", bar)))) {
                var st = fut.get(10, TimeUnit.SECONDS); assertEquals(1, st.nbtParses()); assertEquals(3, st.nbtCacheHits()); assertEquals(1, st.cachedTags());
            }
        } finally { w.shutdownNow(); }
    }

    @Test void nbtEntryLimitFallsBackWithoutChangingMatches() {
        PlanningLookupCache.run(new PlanningLookupCache.Limits(1, 1000, 0, 0), () -> {
            for (int v = 0; v < 20; v++) { String t = "{value:" + v + "}"; assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(t, t)); assertFalse(ImmutableRecipeGraphProjector.partialNbtMatches("{value:-1}", t)); }
            assertEquals(1, PlanningLookupCache.currentStats().cachedTags()); return null;
        });
    }

    @Test void oversizedNbtIsNotRetainedButStillMatches() {
        PlanningLookupCache.run(new PlanningLookupCache.Limits(10, 5, 0, 0), () -> {
            for (int r = 0; r < 2; r++) assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(REQUIRED, STOCKED));
            var st = PlanningLookupCache.currentStats(); assertEquals(0, st.cachedTags()); assertEquals(0, st.cachedNbtCharacters()); assertEquals(4, st.nbtParses()); return null;
        });
    }

    @Test void aggregateNbtCharacterLimitFallsBackWithoutRejectingInput() {
        PlanningLookupCache.run(new PlanningLookupCache.Limits(100, 10, 0, 0), () -> {
            for (int v = 0; v < 20; v++) assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches("{v:" + v + "}", "{v:" + v + "}"));
            assertEquals(2, PlanningLookupCache.currentStats().cachedTags()); assertEquals(10, PlanningLookupCache.currentStats().cachedNbtCharacters()); return null;
        });
    }

    @Test void defaultRequestCacheRetainsNbtBeyondTheOldEntryLimit() {
        var st = PlanningLookupCache.run(() -> {
            for (int v = 0; v < 700; v++) assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches("{variant:" + v + "}", "{variant:" + v + "}"));
            for (int r = 0; r < 1000; r++) assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches("{variant:699}", "{variant:699}"));
            return PlanningLookupCache.currentStats();
        });
        assertEquals(700, st.nbtParses()); assertEquals(700, st.cachedTags()); assertTrue(st.nbtCacheHits() >= 2_700);
    }

    @Test void indexedCandidatesKeepAllModesAndOriginalCandidateOrder() {
        var g = lookupGraph(50);
        PlanningLookupCache.run(() -> {
            for (NbtMatchMode m : NbtMatchMode.values()) for (String nbt : List.of("", REQUIRED, STOCKED, "{Damage:4,Unbreakable:1b}", "{Enchantments:[{id:\"test:sharpness\",lvl:1s}]}", "{other:1}")) {
                var w = mat(TOOL, nbt); assertEquals(referenceCandidates(g, w, m), ImmutableRecipeGraphProjector.candidates(g, w, m));
            }
            assertTrue(ImmutableRecipeGraphProjector.candidates(g, mat(id("unknown_output"), REQUIRED), NbtMatchMode.PARTIAL).isEmpty());
            assertEquals(1, PlanningLookupCache.currentStats().outputIndexBuilds());
            assertThrows(UnsupportedOperationException.class, () -> PlanningLookupCache.outputVariants(g, TOOL).clear()); return null;
        });
    }

    @Test void graphAndVariantCapacityLimitsKeepTheFullCandidateSet() {
        var g = lookupGraph(5); var o = lookupGraph(6);
        for (var lim : List.of(UNCACHED, new PlanningLookupCache.Limits(1, 20, 1, 1), new PlanningLookupCache.Limits(1, 20, 10, g.recipesByOutput().size()), new PlanningLookupCache.Limits(1, 20, 1, 1000))) {
            PlanningLookupCache.run(lim, () -> {
                for (var cur : List.of(g, o, g, o)) assertEquals(referenceCandidates(cur, mat(TOOL, REQUIRED), NbtMatchMode.PARTIAL), ImmutableRecipeGraphProjector.candidates(cur, mat(TOOL, REQUIRED), NbtMatchMode.PARTIAL));
                assertTrue(PlanningLookupCache.currentStats().indexedGraphs() <= lim.maxGraphs());
                assertTrue(PlanningLookupCache.currentStats().indexedVariants() <= lim.maxOutputVariants()); return null;
            });
        }
    }

    @Test void outputIndexConstructionAndFallbackHonorBudgetWithoutPublishingPartialResults() {
        for (int unrelated : List.of(128, 5000)) {
            for (var limits : List.of(UNCACHED, PlanningLookupCache.DEFAULT_LIMITS)) {
                var graph = lookupGraph(unrelated);
                var expected = graph.recipesByOutput().keySet().stream()
                        .filter(output -> output.itemId().equals(TOOL)).toList();
                PlanningLookupCache.run(limits, () -> {
                    AtomicInteger work = new AtomicInteger();
                    assertThrows(CancellationException.class,
                            () -> PlanningLookupCache.outputVariants(graph, TOOL, () -> {
                                if (work.incrementAndGet() > 16) throw new CancellationException();
                            }));
                    assertEquals(17, work.get());
                    assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
                    assertEquals(expected, PlanningLookupCache.outputVariants(graph, TOOL));
                    return null;
                });
            }
        }
    }

    @Test void compactIndexLinkingAndCachedBucketTraversalHonorBudget() {
        var graph = lookupGraph(5000);
        PlanningLookupCache.run(() -> {
            AtomicInteger work = new AtomicInteger();
            int collectionWork = graph.recipesByOutput().size();
            assertThrows(CancellationException.class,
                    () -> PlanningLookupCache.outputVariants(graph, TOOL, () -> {
                        if (work.incrementAndGet() > collectionWork + 16) throw new CancellationException();
                    }));
            assertEquals(collectionWork + 17, work.get());
            assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
            var expected = PlanningLookupCache.outputVariants(graph, TOOL);
            assertFalse(expected.isEmpty());
            assertThrows(CancellationException.class,
                    () -> PlanningLookupCache.outputVariants(graph, TOOL, () -> {
                        throw new CancellationException();
                    }));
            assertEquals(expected, PlanningLookupCache.outputVariants(graph, TOOL));
            return null;
        });
    }

    @Test void frozenStockBudgetStopsColdIndexesAndDeletedBaseScansWithoutLosingVariants() {
        Map<MaterialRef, Long> base = new LinkedHashMap<>();
        for (int i = 0; i < 600; i++) base.put(mat("stock_budget_" + i), 1L);
        MaterialRef first = mat(TOOL, "{variant:1}"), removed = mat(TOOL, "{variant:2}");
        MaterialRef added = mat(TOOL, "{variant:3}");
        base.put(first, 1L);
        base.put(removed, 1L);
        Map<MaterialRef, Long> edits = new LinkedHashMap<>();
        base.keySet().forEach(material -> edits.put(material, 0L));
        edits.remove(first);
        edits.put(added, 2L);
        var indexed = new StockViews.IndexedStockMap(new LinkedHashMap<>(base), null);
        var frozenDelta = (StockViews.FrozenStockMap) StockViews.DeltaStockMap.of(
                new StockViews.IndexedStockMap(new LinkedHashMap<>(base), null), edits);
        var rawDelta = (StockViews.FrozenStockMap) StockViews.DeltaStockMap.of(
                Collections.unmodifiableMap(base), edits);
        for (var stock : List.of(indexed, frozenDelta, rawDelta)) {
            AtomicInteger work = new AtomicInteger();
            assertThrows(CancellationException.class, () -> stock.variantsByItem(TOOL, () -> {
                if (work.incrementAndGet() > 16) throw new CancellationException();
            }));
            assertEquals(17, work.get());
            Set<MaterialRef> expected = stock == indexed ? Set.of(first, removed) : Set.of(first, added);
            assertEquals(expected, new HashSet<>(stock.variantsByItem(TOOL, work::incrementAndGet)));
            assertEquals(expected, new HashSet<>(stock.variantsByItem(TOOL)));
        }
    }

    @Test void boundedDeltaQueriesOnlyVisitTheRequestedFamilyAfterConstruction() {
        MaterialRef first = mat(TOOL, "{variant:1}"), added = mat(TOOL, "{variant:2}");
        Map<MaterialRef, Long> edits = new LinkedHashMap<>();
        for (int i = 0; i < 1000; i++) edits.put(mat("delta_budget_" + i), 1L);
        edits.put(added, 2L);
        var stock = (StockViews.FrozenStockMap) StockViews.DeltaStockMap.of(
                new StockViews.IndexedStockMap(Map.of(first, 1L), null), edits);
        AtomicInteger work = new AtomicInteger();
        assertEquals(Set.of(first, added), new HashSet<>(stock.variantsByItem(TOOL, work::incrementAndGet)));
        assertEquals(3, work.get(), "仅扫描一个底座项、一个匹配变体和一个新增变体");
        work.set(0);
        assertTrue(stock.variantsByItem(id("delta_missing"), work::incrementAndGet).isEmpty());
        assertEquals(0, work.get());
    }

    @Test void graphIndexesAreIdentityScopedAndDoNotSurviveTheRequest() {
        var g = lookupGraph(1); var eq = new ImmutableRecipeGraph(g.recipesByOutput(), g.recipesById()); assertEquals(g, eq);
        PlanningLookupCache.run(() -> { PlanningLookupCache.outputVariants(g, TOOL); PlanningLookupCache.outputVariants(eq, TOOL); assertEquals(2, PlanningLookupCache.currentStats().outputIndexBuilds()); return null; });
        PlanningLookupCache.run(() -> { assertEquals(0, PlanningLookupCache.currentStats().indexedGraphs()); PlanningLookupCache.outputVariants(g, TOOL); assertEquals(1, PlanningLookupCache.currentStats().outputIndexBuilds()); return null; });
    }

    @Test void oversizedGraphUsesOneBoundedCompactIndexAndKeepsCandidateOrder() {
        var g = lookupGraph(100_000); var w = mat(TOOL, REQUIRED); var exp = referenceCandidates(g, w, NbtMatchMode.PARTIAL);
        PlanningLookupCache.run(() -> {
            for (int r = 0; r < 100; r++) {
                assertEquals(exp, ImmutableRecipeGraphProjector.candidates(g, w, NbtMatchMode.PARTIAL));
                assertEquals(1, PlanningLookupCache.outputVariants(g, id("unrelated_" + r)).size());
            }
            var st = PlanningLookupCache.currentStats();
            assertEquals(1, st.outputIndexBuilds()); assertEquals(g.recipesByOutput().size(), st.outputScans());
            assertEquals(1, st.indexedGraphs()); assertTrue(st.compactIndexBytes() > 0L && st.compactIndexBytes() <= PlanningLookupCache.DEFAULT_LIMITS.maxCompactIndexBytes()); return null;
        });
        // 同一张大图跨请求作用域应复用按 graph 身份缓存的大型输出索引。
        PlanningLookupCache.run(() -> {
            assertEquals(1, PlanningLookupCache.outputVariants(
                    g, id("unrelated_0")).size());
            assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
            assertEquals(0, PlanningLookupCache.currentStats().outputScans());
            return null;
        });
        ImmutableRecipeGraphProjector.clearCache();
    }

    @Test
    void dependencyProjectionIsReusedByGraphIdentityAcrossScopes() {
        ImmutableRecipeGraphProjector.clearCache();
        MaterialRef raw = new MaterialRef(id("dep_cache_raw"), "");
        MaterialRef output = new MaterialRef(id("dep_cache_output"), "");
        RecipeNode target = new RecipeNode(id("dep_cache_target"), output, 1,
                List.of(new IngredientRef(List.of(raw), 1)));
        RecipeNode rawSource = new RecipeNode(id("dep_cache_raw_source"), raw, 1, List.of());
        MaterialRef unrelated = new MaterialRef(id("dep_cache_unrelated"), "");
        RecipeNode unrelatedSource = new RecipeNode(id("dep_cache_unrelated_source"), unrelated, 1, List.of());
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                output, List.of(target), raw, List.of(rawSource), unrelated, List.of(unrelatedSource)));
        ImmutableRecipeGraph first = PlanningLookupCache.run(() ->
                ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId()));
        ImmutableRecipeGraph second = PlanningLookupCache.run(() ->
                ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId()));
        assertSame(first, second);
        ImmutableRecipeGraphProjector.clearCache();
        assertNotSame(first, PlanningLookupCache.run(() ->
                ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId())));
    }

    @Test void compactIndexBudgetIsSharedAcrossGraphsWithoutDroppingFallbackCandidates() {
        var f = lookupGraph(20); var s = lookupGraph(21); var lim = new PlanningLookupCache.Limits(0, 0, 2, 16);
        PlanningLookupCache.run(lim, () -> {
            for (var g : List.of(f, s, f, s)) assertEquals(referenceCandidates(g, mat(TOOL, ""), NbtMatchMode.ANY), ImmutableRecipeGraphProjector.candidates(g, mat(TOOL, ""), NbtMatchMode.ANY));
            var st = PlanningLookupCache.currentStats(); assertEquals(1, st.outputIndexBuilds());
            assertTrue(st.compactIndexBytes() <= lim.maxCompactIndexBytes());
            assertEquals(f.recipesByOutput().size() + 2L * s.recipesByOutput().size(), st.outputScans()); return null;
        });
    }

    @Test void replacementRecipeGraphDoesNotReuseOldCandidates() {
        var o = mat(TOOL, REQUIRED); var r1 = rec("old_recipe", o, 1); var r2 = rec("new_recipe", o, 2);
        PlanningLookupCache.run(() -> {
            assertEquals(List.of(r1), ImmutableRecipeGraphProjector.candidates(new ImmutableRecipeGraph(Map.of(o, List.of(r1))), o, NbtMatchMode.PARTIAL));
            assertEquals(List.of(r2), ImmutableRecipeGraphProjector.candidates(new ImmutableRecipeGraph(Map.of(o, List.of(r2))), o, NbtMatchMode.PARTIAL)); return null;
        });
    }

    @ParameterizedTest @ValueSource(strings = {"generic", "smelting"})
    void machineProjectionPlanningAndInspectionAreUnchanged(String machineType) {
        MaterialRef raw = mat(id("raw"), "{quality:1,owner:7}"), req = mat(raw.itemId(), "{quality:1}"), mid = mat(id("intermediate"), "{quality:2}"), out = mat("finished");
        var prod = new RecipeNode(id("producer"), mid, 1, List.of(partial(req, 1)), machineType, id("machine_recipe_type"));
        var term = rec("terminal", out, 1, partial(mid, 1));
        var g = new ImmutableRecipeGraph(Map.of(mid, List.of(prod), out, List.of(term)));
        for (var stock : List.of(Map.of(raw, 1), Map.<MaterialRef, Integer>of())) {
            var u = PlanningLookupCache.run(UNCACHED, () -> PureRecipePlanner.resolve(g, stock, term.inputs(), 32));
            var c = PureRecipePlanner.resolve(g, stock, term.inputs(), 32);
            assertEquals(u, c); assertEquals(!stock.isEmpty(), c.feasible());
            assertEquals(PlanningLookupCache.run(UNCACHED, () -> PureDemandTreeInspector.inspect(g, stock, term.recipeId(), 1)),
                    PureDemandTreeInspector.inspect(g, stock, term.recipeId(), 1));
        }
    }

    @Test void taglessExactLookupKeepsTheDirectMapFastPath() {
        var g = lookupGraph(100); var w = mat(TOOL, "");
        PlanningLookupCache.run(() -> {
            assertSame(g.recipesByOutput().get(w), ImmutableRecipeGraphProjector.candidates(g, w, NbtMatchMode.EXACT));
            assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds()); assertEquals(0, PlanningLookupCache.currentStats().outputScans()); return null;
        });
    }

    @Test void reachabilityIndexesOnlyRelevantSeedsAndAllocatesReachedRecipeState() {
        MaterialRef tgt = mat("reachable_target"), seed = mat("reachable_seed"); List<RecipeNode> prods = new ArrayList<>();
        for (int i = 0; i < 5; i++) prods.add(rec("reachable_recipe_" + i, tgt, 1, ing(seed, 1)));
        var g = new ImmutableRecipeGraph(Map.of(tgt, prods));
        Map<MaterialRef, Integer> stock = new LinkedHashMap<>(); stock.put(seed, 1);
        for (int i = 0; i < 100; i++) stock.put(mat("unrelated_stock_" + i), 1);
        var st = PlanningLookupCache.run(() -> { assertTrue(PureRecipePlanner.resolve(g, stock, List.of(partial(tgt, 1)), 64).feasible()); return PlanningLookupCache.currentStats(); });
        assertEquals(0, st.reachabilityBuilds()); assertEquals(0, st.localProbeWork());

        prods.add(rec("reachable_recipe_unseeded", tgt, 1, ing(mat("unseeded_missing"), 1)));
        var mixed = new ImmutableRecipeGraph(Map.of(tgt, prods));
        var us = PlanningLookupCache.run(() -> { assertTrue(PureRecipePlanner.resolve(mixed, stock, List.of(partial(tgt, 1)), 64).feasible()); return PlanningLookupCache.currentStats(); });
        assertEquals(1, us.reachabilityBuilds()); assertEquals(101, us.reachabilitySeedCandidates()); assertEquals(101, us.reachabilitySeeds());
        assertTrue(us.reachabilityIndexedEdges() <= 6); assertTrue(us.localProbeWork() <= 30);
        assertEquals(0, us.localProbeExhaustions()); assertEquals(0, us.reachabilityStateAllocations());
    }

    @Test
    void frozenReachabilityCountsOnlyActualSeedBuilds() {
        MaterialRef seed = mat("metric_seed");
        RecipeNode direct = rec("metric_direct", mat("metric_direct_output"), 1, ing(seed, 1));
        RecipeNode wide = new RecipeNode(id("metric_wide"), mat("metric_wide_output"), 1,
                Collections.nCopies(32, ing(seed, 1)));
        var graph = new ImmutableRecipeGraph(Map.of(
                direct.output(), List.of(direct), wide.output(), List.of(wide)));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(seed, 64L);
        for (int i = 0; i < 1023; i++) stock.put(mat("metric_unrelated_" + i), 1L);

        PlanningLookupCache.run(() -> {
            var reachability = new PureRecipePlanner.SeededReachability(graph,
                    new StockViews.IndexedStockMap(stock, null), () -> {});
            assertEquals(0, PlanningLookupCache.currentStats().reachabilityBuilds());
            assertTrue(reachability.canReach(direct));
            assertEquals(0, PlanningLookupCache.currentStats().reachabilityBuilds(),
                    "局部查询直接命中冻结索引时没有全量构建种子");

            assertTrue(reachability.canReach(wide));
            var stats = PlanningLookupCache.currentStats();
            assertEquals(1, stats.reachabilityBuilds());
            assertEquals(stock.size(), stats.reachabilitySeedCandidates());
            assertEquals(stock.size(), stats.reachabilitySeeds());
            assertTrue(reachability.canReach(wide));
            assertEquals(1, PlanningLookupCache.currentStats().reachabilityBuilds(),
                    "请求内复用种子时不重复计数");
            return null;
        });
    }

    @Test
    void frozenInventorySeedsUseRequestBudgetInsteadOfRouteProbeBudget() {
        MaterialRef seed = mat("route_seed");
        RecipeNode recipe = new RecipeNode(id("route_recipe"), mat("route_output"), 1,
                Collections.nCopies(32, ing(seed, 1)));
        var graph = new ImmutableRecipeGraph(Map.of(recipe.output(), List.of(recipe)));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        stock.put(seed, 64L);
        for (int i = 0; i < 1023; i++) stock.put(mat("route_unrelated_" + i), 1L);
        AtomicInteger requestWork = new AtomicInteger();
        AtomicInteger routeWork = new AtomicInteger();
        var reachability = new PureRecipePlanner.SeededReachability(graph,
                new StockViews.IndexedStockMap(stock, null), requestWork::incrementAndGet);
        Runnable routeBudget = () -> {
            if (routeWork.incrementAndGet() > 1000) {
                throw new IllegalStateException("路线预算耗尽");
            }
        };

        assertTrue(reachability.canReach(recipe, routeBudget));
        assertEquals(stock.size(), requestWork.get());
        assertTrue(routeWork.get() <= 1000);
        routeWork.set(0);
        assertTrue(reachability.canReach(recipe, routeBudget));
        assertEquals(stock.size(), requestWork.get(), "请求内只构建一次库存种子");
    }

    @Test
    void deferredFrozenSeedsStillHonorRequestCancellation() {
        MaterialRef seed = mat("cancel_seed");
        RecipeNode recipe = new RecipeNode(id("cancel_recipe"), mat("cancel_output"), 1,
                Collections.nCopies(32, ing(seed, 1)));
        var graph = new ImmutableRecipeGraph(Map.of(recipe.output(), List.of(recipe)));
        AtomicBoolean cancelled = new AtomicBoolean();
        var reachability = new PureRecipePlanner.SeededReachability(graph,
                new StockViews.IndexedStockMap(Map.of(seed, 64L), null), () -> {
                    if (cancelled.get()) throw new CancellationException();
                });
        cancelled.set(true);

        assertThrows(CancellationException.class, () -> reachability.canReach(recipe, () -> {}));
        cancelled.set(false);
        assertTrue(reachability.canReach(recipe, () -> {}));
    }

    @Test void changingInventoryInsideOneScopeDoesNotReuseOldFeasibility() {
        MaterialRef raw = mat(id("raw"), "{quality:1}"), out = mat(id("output"), "{quality:2}"), termOut = mat("terminal_output");
        var term = rec("terminal", termOut, 1, partial(out, 1));
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(rec("producer", out, 1, partial(raw, 1))), termOut, List.of(term)));
        PlanningLookupCache.run(() -> {
            for (int c : List.of(1, 0, 1)) {
                var stock = Map.of(raw, c);
                assertEquals(c == 1, PureRecipePlanner.resolve(g, stock, term.inputs(), 32).feasible());
                assertEquals(c == 1 ? PureDemandTreeInspector.Status.COMPLETE : PureDemandTreeInspector.Status.MISSING_MATERIALS, PureDemandTreeInspector.inspect(g, stock, term.recipeId(), 1).status());
            }
            assertEquals(1, PlanningLookupCache.currentStats().outputIndexBuilds()); return null;
        });
    }

    @Test void repeatedLookupsReduceWorkWithoutDroppingAnyCandidates() {
        var g = lookupGraph(10_000); var w = mat(TOOL, ""); var exp = referenceCandidates(g, w, NbtMatchMode.ANY);
        List<PlanningLookupCache.Stats> samples = new ArrayList<>();
        for (var lim : List.of(UNCACHED, PlanningLookupCache.DEFAULT_LIMITS)) {
            samples.add(PlanningLookupCache.run(lim, () -> {
                for (int r = 0; r < 100; r++) { assertEquals(exp, ImmutableRecipeGraphProjector.candidates(g, w, NbtMatchMode.ANY)); assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(REQUIRED, STOCKED)); }
                return PlanningLookupCache.currentStats();
            }));
        }
        var u = samples.get(0); var c = samples.get(1);
        assertEquals((long) g.recipesByOutput().size() * 100, u.outputScans()); assertEquals(g.recipesByOutput().size(), c.outputScans());
        assertEquals(u.candidateVariants(), c.candidateVariants()); assertEquals(200, u.nbtParses()); assertEquals(2, c.nbtParses());
    }

    private static PlanningLookupCache.Stats parallelRequest(String tag, CyclicBarrier bar) {
        var st = PlanningLookupCache.run(() -> {
            assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(tag, tag));
            try { bar.await(5, TimeUnit.SECONDS); } catch (Exception e) { throw new IllegalStateException(e); }
            assertTrue(ImmutableRecipeGraphProjector.partialNbtMatches(tag, tag));
            return PlanningLookupCache.currentStats();
        });
        assertFalse(PlanningLookupCache.isActive()); return st;
    }

    private static boolean referenceNbt(String exp, String act, boolean partial) {
        if (!partial && Objects.equals(exp, act)) return true;
        try { return IngredientMatcher.nbtMatches(exp == null || exp.isBlank() ? null : TagParser.parseTag(exp), act == null || act.isBlank() ? null : TagParser.parseTag(act), partial); }
        catch (Exception ignored) { return false; }
    }

    private static List<RecipeNode> referenceCandidates(ImmutableRecipeGraph g, MaterialRef w, NbtMatchMode mode) {
        if (mode == NbtMatchMode.SLASHBLADE) return List.of();
        if ((mode == NbtMatchMode.EXACT || mode == NbtMatchMode.STACK_IDENTITY) && w.nbt().isEmpty()) return g.recipesByOutput().getOrDefault(w, List.of());
        List<RecipeNode> out = new ArrayList<>();
        g.recipesByOutput().forEach((o, recs) -> {
            if (!o.itemId().equals(w.itemId())) return;
            for (RecipeNode r : recs) {
                boolean match = mode == NbtMatchMode.STACK_IDENTITY ? w.equals(o) : mode == NbtMatchMode.ANY || referenceNbt(w.nbt(), o.nbt(), mode == NbtMatchMode.PARTIAL);
                if (match) out.add(r);
                else if (!w.nbt().isEmpty() && "smithing".equals(r.modTypeId())) {
                    var spec = RecipeOutputNbtSpecializer.bindDemand(r, w, mode);
                    if (spec != null && (mode == NbtMatchMode.STACK_IDENTITY ? w.equals(spec.output()) : referenceNbt(w.nbt(), spec.output().nbt(), mode == NbtMatchMode.PARTIAL))) out.add(spec);
                }
            }
        });
        return out;
    }

    private static ImmutableRecipeGraph lookupGraph(int unrelated) {
        Map<MaterialRef, List<RecipeNode>> outs = new LinkedHashMap<>(); MaterialRef raw = mat("raw");
        List<String> tags = List.of("", REQUIRED, STOCKED, "{Damage:0,Unbreakable:1b,RepairCost:8,itemModifier:\"celestial_forge:vicious\"}",
                "{Damage:4,Unbreakable:1b}", "{Enchantments:[{id:\"test:sharpness\",lvl:1s}]}", "{Potion:\"minecraft:water\"}");
        for (int v = 0; v < tags.size(); v++) {
            MaterialRef o = mat(TOOL, tags.get(v)); List<RecipeNode> rs = new ArrayList<>(List.of(rec("variant_" + v, o, 1, any(raw))));
            if (v == 0) rs.add(new RecipeNode(id("smithing_variant"), o, 1, List.of(any(raw), any(raw), any(raw)), "smithing", id("smithing")));
            outs.put(o, rs);
        }
        for (int i = 0; i < unrelated; i++) { MaterialRef o = mat("unrelated_" + i); outs.put(o, List.of(rec("unrelated_recipe_" + i, o, 1, any(raw)))); }
        return new ImmutableRecipeGraph(outs);
    }
}
