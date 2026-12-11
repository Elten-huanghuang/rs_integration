package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.PartialNBTIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.MockedStatic;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CraftingPlanningConsolidatedTest1 {
    @Nested class AsyncMaxCraftablePlanningServiceTest extends BootstrapTest {
        private static RecipeNode rec(String name, MaterialRef out, int cnt, IngredientRef... ins) { return new RecipeNode(id(name), out, cnt, List.of(ins)); }
        private static PlanningSnapshot snap(ResourceLocation rid, Map<StackKey, Long> st, ImmutableRecipeGraph g) { return new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, rid, st, Map.of(), g, "network", "bindings", false); }

        @Test void accountsForMultiItemRecipeOutputs() {
            MaterialRef log = RsiTestKit.mcMat("oak_log"), pl = RsiTestKit.mcMat("oak_planks"), st = RsiTestKit.mcMat("stick");
            var sticks = rec("sticks", st, 4, RsiTestKit.ing(2, pl));
            var r = AsyncMaxCraftablePlanningService.compute(snap(sticks.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 10L),
                    new ImmutableRecipeGraph(Map.of(pl, List.of(rec("planks", pl, 4, RsiTestKit.ing(1, log))), st, List.of(sticks)))), 1024, 100, 65536, 8192);
            assertTrue(r.determined()); assertEquals(20, r.maximum()); assertNotNull(r.plan());
        }

        @Test void checksTheFullMaterialDemandAboveTheIntRange() {
            MaterialRef log = RsiTestKit.mcMat("oak_log"), pl = RsiTestKit.mcMat("oak_planks");
            var tgt = rec("bulk_planks", pl, 1, RsiTestKit.ing(300_000, log));
            var r = AsyncMaxCraftablePlanningService.compute(snap(tgt.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 2_700_000_000L),
                    new ImmutableRecipeGraph(Map.of(pl, List.of(tgt)))), 10_000, 100, 65536, 8192);
            assertTrue(r.determined()); assertEquals(9000, r.maximum());
        }

        @Test void reportsUnknownInsteadOfLoweringMaximumOnSearchLimit() {
            MaterialRef base = RsiTestKit.mcMat("cobblestone"), in = RsiTestKit.mcMat("input"), out = RsiTestKit.mcMat("output");
            var tgt = rec("target", out, 1, RsiTestKit.ing(1, in));
            var r = AsyncMaxCraftablePlanningService.compute(snap(tgt.recipeId(), Map.of(new StackKey(Items.COBBLESTONE, null), 1L),
                    new ImmutableRecipeGraph(Map.of(in, List.of(rec("producer", in, 1, RsiTestKit.ing(1, base))), out, List.of(tgt)))), 1024, 100, 1, 0);
            assertFalse(r.determined()); assertEquals(0, r.maximum());
        }

        @Test void maximumProbesSkipStatePreparationForOrdinaryRecipes() {
            MaterialRef log = RsiTestKit.mcMat("oak_log"), pl = RsiTestKit.mcMat("oak_planks"), st = RsiTestKit.mcMat("stick");
            var sticks = rec("sticks", st, 4, RsiTestKit.ing(2, pl));
            var s = snap(sticks.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 10L),
                    new ImmutableRecipeGraph(Map.of(pl, List.of(rec("planks", pl, 4, RsiTestKit.ing(1, log))), st, List.of(sticks))));
            var exp = PlanningLookupCache.run(new PlanningLookupCache.Limits(0, 0, 0, 0), () -> AsyncMaxCraftablePlanningService.compute(s, 1024, 100, 65536, 8192));
            PlanningLookupCache.run(() -> {
                var act = AsyncMaxCraftablePlanningService.compute(s, 1024, 100, 65536, 8192);
                assertEquals(exp, act); assertTrue(act.determined()); assertEquals(20, act.maximum());
                var stats = PlanningLookupCache.preparationStats(PlanningLookupCache.PreparationStage.SMITHING);
                assertEquals(0, stats.builds()); assertEquals(0, stats.hits()); return null;
            });
        }
    }

    @Nested class AsyncPlanResponseServiceTest extends BootstrapTest {
        private static PlanResponseDraft draft() { return new PlanResponseDraft(true, "stone", new ItemStack(Items.STONE), List.of(), Map.of(), List.of(), "test:recipe", null, null, 0, 0, 0, List.of(), 1, null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null, null); }
        private static PlanningSnapshot snap() { return new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, id("recipe"), Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of()), "network", "binding", false); }

        @Test void finalizesOnWorkerAndCommitsOnlyThroughServerExecutor() throws Exception {
            try (var coord = new AsyncPlanningCoordinator(1)) {
                var tasks = new LinkedBlockingQueue<Runnable>(); var com = new AtomicBoolean(); var th = new AtomicReference<Thread>();
                new AsyncPlanResponseService(coord).submit(snap(), draft(), tasks::add, i -> { th.set(Thread.currentThread()); return true; }, r -> com.set(true), f -> com.set(true));
                Runnable cb = tasks.poll(2, TimeUnit.SECONDS); assertNotNull(cb); assertFalse(com.get());
                cb.run(); assertTrue(com.get()); assertSame(Thread.currentThread(), th.get());
            }
        }
        @Test void staleDraftRollsBackInsteadOfCommitting() throws Exception {
            try (var coord = new AsyncPlanningCoordinator(1)) {
                var done = new CountDownLatch(1); var com = new AtomicBoolean(); var fail = new AtomicReference<Throwable>();
                new AsyncPlanResponseService(coord).submit(snap(), draft(), Runnable::run, i -> false, r -> com.set(true), t -> { fail.set(t); done.countDown(); });
                assertTrue(done.await(2, TimeUnit.SECONDS)); assertFalse(com.get()); assertInstanceOf(AsyncPlanningCoordinator.StalePlanningResultException.class, fail.get());
            }
        }
    }

    @Nested class CompactOutputIndexTest {
        @Test void hashCollisionsKeepDistinctItemsAndOriginalVariantOrder() {
            ResourceLocation a = id("collision_an"), b = id("collision_c0"); assertEquals(a.hashCode(), b.hashCode());
            MaterialRef m1 = new MaterialRef(a, "{variant:1}"), m2 = new MaterialRef(b, ""), m3 = new MaterialRef(a, "{variant:2}");
            var idx = new CompactOutputIndex(new LinkedHashSet<>(List.of(m1, m2, m3)));
            assertEquals(List.of(m1, m3), idx.find(a)); assertEquals(List.of(m2), idx.find(b));
            assertTrue(idx.find(id("missing")).isEmpty()); assertThrows(UnsupportedOperationException.class, () -> idx.find(a).clear());
        }
        @Test void emptyIndexAndInterruptedLookupAreHandled() {
            ResourceLocation item = id("item"); assertTrue(new CompactOutputIndex(Set.of()).find(item).isEmpty());
            var idx = new CompactOutputIndex(Set.of(new MaterialRef(item, "")));
            try { Thread.currentThread().interrupt(); assertThrows(CancellationException.class, () -> idx.find(item)); }
            finally { Thread.interrupted(); }
        }
    }

    @Nested class CompoundIngredientProjectionTest extends BootstrapTest {
        private static CompoundTag tag(int l) { CompoundTag t = new CompoundTag(); t.putInt("level", l); return t; }
        private static ItemStack st(Item i, int l) { ItemStack s = new ItemStack(i); s.setTag(tag(l)); return s; }
        private static MaterialRef mat(Item i, int l, boolean ex) { ItemStack s = st(i, l); if (ex) s.getOrCreateTag().putString("owner", "test"); return ImmutableRecipeGraphProjector.material(s, true); }

        @ParameterizedTest @EnumSource(value = DemandRole.class, names = {"CONSUMED", "CATALYST", "CONTAINER_RETURNING"})
        void partialAlternativesKeepTheirOwnRequirementsAndDemandRole(DemandRole role) {
            CompoundTag f = tag(1), s = tag(2);
            var proj = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(CompoundIngredient.of(PartialNBTIngredient.of(Items.DIAMOND, f), PartialNBTIngredient.of(Items.EMERALD, s)), 3, role));
            assertNotNull(proj); assertEquals(NbtMatchMode.PARTIAL, proj.nbtMatchMode()); assertEquals(role, proj.role()); assertEquals(3, proj.count()); assertEquals(2, proj.alternatives().size());
            MaterialRef dia = mat(Items.DIAMOND, 1, true), em = mat(Items.EMERALD, 2, true), wr = mat(Items.EMERALD, 1, true);
            var bound = ImmutableRecipeGraphProjector.bindIngredient(proj, Map.of(dia, 3L, em, 3L, wr, 3L));
            assertTrue(bound.alternatives().contains(dia) && bound.alternatives().contains(em) && !bound.alternatives().contains(wr));
            f.putInt("level", 99); s.putInt("level", 99);
            assertEquals(proj, ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(CompoundIngredient.of(PartialNBTIngredient.of(Items.DIAMOND, tag(1)), PartialNBTIngredient.of(Items.EMERALD, tag(2))), 3, role)));
        }
        @Test void strictAlternativesDoNotAcceptExtraNbt() {
            var proj = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(CompoundIngredient.of(StrictNBTIngredient.of(st(Items.DIAMOND, 1)), StrictNBTIngredient.of(st(Items.EMERALD, 2))), 1));
            assertNotNull(proj); assertEquals(NbtMatchMode.EXACT, proj.nbtMatchMode());
            MaterialRef ex = mat(Items.DIAMOND, 1, true); assertFalse(ImmutableRecipeGraphProjector.bindIngredient(proj, Map.of(ex, 1L)).alternatives().contains(ex));
        }
        @Test void mixedMatchRulesCannotSilentlyLoseConstraints() {
            var proj = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(CompoundIngredient.of(CompoundIngredient.of(StrictNBTIngredient.of(st(Items.DIAMOND, 1)), PartialNBTIngredient.of(Items.EMERALD, tag(2))), Ingredient.of(Items.IRON_INGOT)), 1));
            assertTrue(proj.mixedModes()); assertEquals(Set.of(NbtMatchMode.EXACT, NbtMatchMode.PARTIAL, NbtMatchMode.ANY), Set.copyOf(proj.branchModes()));
            assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(mat(Items.DIAMOND, 1, true), proj));
            assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(mat(Items.EMERALD, 1, true), proj));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(mat(Items.EMERALD, 2, true), proj));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(mat(Items.IRON_INGOT, 3, true), proj));
        }
        @Test void nestedAlternativesAreFlattenedWithoutDuplicatingMaterials() {
            Ingredient d = PartialNBTIngredient.of(Items.DIAMOND, tag(1)), e = PartialNBTIngredient.of(Items.EMERALD, tag(2));
            var proj = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(CompoundIngredient.of(CompoundIngredient.of(d, e), d), 1));
            assertNotNull(proj); assertEquals(NbtMatchMode.PARTIAL, proj.nbtMatchMode()); assertEquals(2, proj.alternatives().size());
        }
    }

    @Nested class ContextualDependencyProjectionTest extends BootstrapTest {
        private MockedStatic<ServerLifecycleHooks> lc;
        @BeforeEach void serverThread() { var srv = mock(MinecraftServer.class); when(srv.isSameThread()).thenReturn(true); lc = mockStatic(ServerLifecycleHooks.class); lc.when(ServerLifecycleHooks::getCurrentServer).thenReturn(srv); }
        @AfterEach void closeServer() { lc.close(); }
        private static MaterialRef m(String n) { return new MaterialRef(id(n), ""); }
        private static RecipeNode rec(String o, String i) { return new RecipeNode(id(o), m(o), 1, List.of(RsiTestKit.ing(1, m(i)))); }
        private static ImmutableRecipeGraph g(RecipeNode... rs) { var out = new HashMap<MaterialRef, List<RecipeNode>>(); for (var r : rs) out.put(r.output(), List.of(r)); return new ImmutableRecipeGraph(out); }

        @Test void newDependenciesAreCapturedTransitivelyOnceAndCyclesTerminate() {
            RecipeNode t = rec("target", "raw"), f = rec("first", "raw"), s = rec("second", "raw"), u = rec("unrelated", "raw");
            var gr = g(t, f, s, u); Map<ResourceLocation, Integer> caps = new HashMap<>();
            var sc = ImmutableRecipeGraphProjector.captureContextualDependencies(gr, t.recipeId(), r -> {
                caps.merge(r.recipeId(), 1, Integer::sum);
                if (r == t) return List.of(RsiTestKit.catalyst(1, f.output())); if (r == f) return List.of(RsiTestKit.catalyst(1, s.output()));
                if (r == s) return List.of(RsiTestKit.catalyst(1, f.output())); fail("无关配方不能读取世界状态"); return null;
            });
            assertEquals(Map.of(t.recipeId(), 1, f.recipeId(), 1, s.recipeId(), 1), caps);
            assertEquals(3, sc.recipesById().size()); assertFalse(sc.recipesById().containsKey(u.recipeId()));
            assertEquals(f.output(), sc.recipesById().get(t.recipeId()).inputs().get(0).alternatives().get(0));
            assertEquals(m("raw"), gr.recipesById().get(t.recipeId()).inputs().get(0).alternatives().get(0));
        }
        @Test void removingAnInstalledCatalystPrunesItsUnusedRecipeAndLaterRequestsRecapture() {
            RecipeNode tool = rec("tool", "raw"), t = new RecipeNode(id("target"), m("target"), 1, List.of(RsiTestKit.catalyst(1, tool.output())));
            var gr = g(t, tool); var caps = new AtomicInteger();
            var inst = ImmutableRecipeGraphProjector.captureContextualDependencies(gr, t.recipeId(), r -> { caps.incrementAndGet(); assertEquals(t.recipeId(), r.recipeId()); return List.of(); });
            assertEquals(1, caps.get()); assertEquals(1, inst.recipesById().size()); assertTrue(inst.recipesById().get(t.recipeId()).inputs().isEmpty());
            var rem = ImmutableRecipeGraphProjector.captureContextualDependencies(gr, t.recipeId(), r -> null);
            assertEquals(2, rem.recipesById().size()); assertFalse(rem.recipesById().get(t.recipeId()).inputs().isEmpty());
        }
        @Test void changesAreKeptWhenTheWholeGraphIsRelatedAndOutputVariantsSurvive() {
            RecipeNode t = rec("target", "raw"); MaterialRef v = new MaterialRef(t.output().itemId(), "{variant:1}");
            var gr = new ImmutableRecipeGraph(Map.of(t.output(), List.of(t), v, List.of(new RecipeNode(t.recipeId(), v, 2, t.inputs()))), Map.of(t.recipeId(), t));
            var caps = new AtomicInteger();
            var sc = ImmutableRecipeGraphProjector.captureContextualDependencies(gr, t.recipeId(), r -> { caps.incrementAndGet(); return List.of(RsiTestKit.catalyst(1, m("tool"))); });
            assertEquals(1, caps.get()); assertEquals(2, sc.recipesByOutput().size()); assertEquals(2, sc.recipesByOutput().get(v).get(0).outputCount());
            assertEquals(DemandRole.CATALYST, sc.recipesById().get(t.recipeId()).inputs().get(0).role());
            assertEquals(sc.recipesById().get(t.recipeId()).inputs(), sc.recipesByOutput().get(v).get(0).inputs());
        }
        @Test void backgroundThreadCannotInvokeContextCapture() {
            var t = rec("target", "raw");
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class, () -> PlanningThreadContext.runInBackground(() ->
                    ImmutableRecipeGraphProjector.captureContextualDependencies(g(t), t.recipeId(), r -> { fail("后台不能访问上下文采集回调"); return null; })));
        }
    }

    @Nested class DependencyProjectionTest {
        private static MaterialRef m(String n) { return new MaterialRef(id(n), ""); }
        private static RecipeNode rec(String n, MaterialRef o, MaterialRef i) { return new RecipeNode(id(n), o, 1, List.of(RsiTestKit.ing(1, i))); }

        @Test void sparseProjectionKeepsEveryVariantOfTheSelectedRecipeAndBucketOrder() {
            MaterialRef raw = m("raw"), mid = m("middle"), res = m("result"), tr = new MaterialRef(res.itemId(), "{state:1}"), ao = m("alternate_result");
            RecipeNode prod = rec("producer", mid, raw), tgt = rec("target", res, mid), tt = rec("target", tr, mid), at = rec("target", ao, mid), un = rec("unrelated", res, raw);
            var g = new ImmutableRecipeGraph(Map.of(res, List.of(un, tgt), tr, List.of(tt), ao, List.of(at), mid, List.of(prod)), Map.of(tgt.recipeId(), tgt, prod.recipeId(), prod, un.recipeId(), un));
            for (boolean comp : List.of(false, true)) {
                try {
                    if (comp) ImmutableRecipeGraphProjector.publishCompiled(null, 1L, g, 0L);
                    var sc = ImmutableRecipeGraphProjector.restrictToDependencies(g, tgt.recipeId());
                    assertEquals(Set.of(tgt.recipeId(), prod.recipeId()), sc.recipesById().keySet()); assertSame(tgt, sc.recipesById().get(tgt.recipeId()));
                    assertEquals(List.of(tgt), sc.recipesByOutput().get(res)); assertEquals(List.of(tt), sc.recipesByOutput().get(tr));
                    assertEquals(List.of(at), sc.recipesByOutput().get(ao)); assertEquals(List.of(prod), sc.recipesByOutput().get(mid));
                } finally { ImmutableRecipeGraphProjector.clearCache(); }
            }
        }
        @Test void largePublishedCatalogKeepsOnlyTheRequestedChainAndChecksCancellationOnCacheHit() {
            MaterialRef raw = m("raw"), mid = m("middle"), res = m("result");
            RecipeNode prod = rec("producer", mid, raw), tgt = rec("target", res, mid);
            var outs = new LinkedHashMap<MaterialRef, List<RecipeNode>>(); outs.put(mid, List.of(prod)); outs.put(res, List.of(tgt));
            for (int i = 0; i < 50_000; i++) { var o = m("unrelated_" + i); outs.put(o, List.of(rec("unrelated_" + i, o, raw))); }
            var g = new ImmutableRecipeGraph(outs);
            try {
                ImmutableRecipeGraphProjector.publishCompiled(null, 1L, g, 0L);
                var sc = ImmutableRecipeGraphProjector.restrictToDependencies(g, tgt.recipeId());
                assertEquals(Map.of(mid, List.of(prod), res, List.of(tgt)), sc.recipesByOutput());
                assertSame(sc, ImmutableRecipeGraphProjector.restrictToDependencies(g, tgt.recipeId()));
                Thread.currentThread().interrupt();
                assertThrows(CancellationException.class, () -> ImmutableRecipeGraphProjector.restrictToDependencies(g, tgt.recipeId()));
            } finally { Thread.interrupted(); ImmutableRecipeGraphProjector.clearCache(); }
        }
    }

    @Nested class PersistentTaskQueueTest {
        private static List<String> vals(PersistentTaskQueue<String> q) { var l = new ArrayList<String>(); q.forEach(l::add); return List.copyOf(l); }
        @Test void prependSharesTheExistingTail() {
            var sh = PersistentTaskQueue.from(List.of("shared-1", "shared-2")); var l = sh.prepend("left"); var r = sh.prepend("right");
            assertSame(sh, l.tail()); assertSame(sh, r.tail());
            assertEquals(List.of("left", "shared-1", "shared-2"), vals(l)); assertEquals(List.of("right", "shared-1", "shared-2"), vals(r));
        }
        @Test void equalityAndHashDoNotDependOnConstructionShape() {
            var a = PersistentTaskQueue.from(List.of("a", "b", "c")); var b = PersistentTaskQueue.from(List.of("c")).prepend("b").prepend("a");
            assertEquals(a, b); assertEquals(a.hashCode(), b.hashCode()); assertFalse(a.isEmpty()); assertTrue(PersistentTaskQueue.empty().isEmpty());
        }
    }
}
