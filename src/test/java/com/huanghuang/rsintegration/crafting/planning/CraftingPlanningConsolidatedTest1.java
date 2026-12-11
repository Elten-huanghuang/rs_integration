package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.PlanResponseDraft;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingPlanningConsolidatedTest1 {
    @Nested
    class AsyncMaxCraftablePlanningServiceTest extends BootstrapTest {

        @Test
        void accountsForMultiItemRecipeOutputs() {
            MaterialRef log = material("oak_log");
            MaterialRef plank = material("oak_planks");
            MaterialRef stick = material("stick");
            RecipeNode planks = recipe("planks", plank, 4, ingredient(log, 1));
            RecipeNode sticks = recipe("sticks", stick, 4, ingredient(plank, 2));
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                    plank, List.of(planks), stick, List.of(sticks)));
            PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L,
                    sticks.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 10L), Map.of(),
                    graph, "network", "bindings", false);

            AsyncMaxCraftablePlanningService.CompletedSearch result =
                    AsyncMaxCraftablePlanningService.compute(snapshot, 1024, 100, 65_536, 8_192);

            assertTrue(result.determined());
            assertEquals(20, result.maximum());
            assertNotNull(result.plan());
        }

        @Test
        void checksTheFullMaterialDemandAboveTheIntRange() {
            MaterialRef log = material("oak_log");
            MaterialRef plank = material("oak_planks");
            RecipeNode target = recipe("bulk_planks", plank, 1, ingredient(log, 300_000));
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(plank, List.of(target)));
            PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L,
                    target.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 2_700_000_000L), Map.of(),
                    graph, "network", "bindings", false);

            var result = AsyncMaxCraftablePlanningService.compute(snapshot, 10_000, 100, 65_536, 8_192);

            assertTrue(result.determined());
            assertEquals(9_000, result.maximum());
        }

        @Test
        void reportsUnknownInsteadOfLoweringMaximumOnSearchLimit() {
            MaterialRef base = material("cobblestone");
            MaterialRef input = material("input");
            MaterialRef output = material("output");
            RecipeNode producer = recipe("producer", input, 1, ingredient(base, 1));
            RecipeNode target = recipe("target", output, 1, ingredient(input, 1));
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                    input, List.of(producer), output, List.of(target)));
            PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L,
                    target.recipeId(), Map.of(new StackKey(Items.COBBLESTONE, null), 1L), Map.of(),
                    graph, "network", "bindings", false);

            AsyncMaxCraftablePlanningService.CompletedSearch result =
                    AsyncMaxCraftablePlanningService.compute(snapshot, 1024, 100, 1, 0);

            assertFalse(result.determined());
            assertEquals(0, result.maximum());
        }

        @Test
        void maximumProbesSkipStatePreparationForOrdinaryRecipes() {
            MaterialRef log = material("oak_log");
            MaterialRef plank = material("oak_planks");
            MaterialRef stick = material("stick");
            RecipeNode planks = recipe("planks", plank, 4, ingredient(log, 1));
            RecipeNode sticks = recipe("sticks", stick, 4, ingredient(plank, 2));
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(plank, List.of(planks), stick, List.of(sticks)));
            PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L,
                    sticks.recipeId(), Map.of(new StackKey(Items.OAK_LOG, null), 10L), Map.of(),
                    graph, "network", "bindings", false);
            var expected = PlanningLookupCache.run(new PlanningLookupCache.Limits(0, 0, 0, 0),
                    () -> AsyncMaxCraftablePlanningService.compute(snapshot, 1024, 100, 65_536, 8_192));
            PlanningLookupCache.run(() -> {
                var actual = AsyncMaxCraftablePlanningService.compute(snapshot, 1024, 100, 65_536, 8_192);
                assertEquals(expected, actual);
                assertTrue(actual.determined());
                assertEquals(20, actual.maximum());
                var stats = PlanningLookupCache.preparationStats(PlanningLookupCache.PreparationStage.SMITHING);
                assertEquals(0, stats.builds());
                assertEquals(0, stats.hits());
                return null;
            });
        }

        private static RecipeNode recipe(String id, MaterialRef output, int outputCount,
                                         IngredientRef... inputs) {
            return new RecipeNode(new ResourceLocation("test", id), output, outputCount,
                    List.of(inputs));
        }

        private static IngredientRef ingredient(MaterialRef material, int count) {
            return new IngredientRef(List.of(material), count);
        }

        private static MaterialRef material(String path) {
            return new MaterialRef(new ResourceLocation("minecraft", path), "");
        }
    }

    @Nested
    class AsyncPlanResponseServiceTest extends BootstrapTest {
        @Test
        void finalizesOnWorkerAndCommitsOnlyThroughServerExecutor() throws Exception {
            try (AsyncPlanningCoordinator coordinator = new AsyncPlanningCoordinator(1)) {
                LinkedBlockingQueue<Runnable> serverTasks = new LinkedBlockingQueue<>();
                Executor serverExecutor = serverTasks::add;
                AtomicBoolean committed = new AtomicBoolean();
                AtomicReference<Thread> revalidationThread = new AtomicReference<>();
                Thread testThread = Thread.currentThread();

                new AsyncPlanResponseService(coordinator).submit(snapshot(), draft(), serverExecutor,
                        ignored -> {
                            revalidationThread.set(Thread.currentThread());
                            return true;
                        }, response -> committed.set(true), failure -> committed.set(true));

                Runnable callback = serverTasks.poll(2, TimeUnit.SECONDS);
                assertTrue(callback != null);
                assertFalse(committed.get());
                callback.run();
                assertTrue(committed.get());
                assertSame(testThread, revalidationThread.get());
            }
        }

        @Test
        void staleDraftRollsBackInsteadOfCommitting() throws Exception {
            try (AsyncPlanningCoordinator coordinator = new AsyncPlanningCoordinator(1)) {
                CountDownLatch completed = new CountDownLatch(1);
                AtomicBoolean committed = new AtomicBoolean();
                AtomicReference<Throwable> failure = new AtomicReference<>();
                new AsyncPlanResponseService(coordinator).submit(snapshot(), draft(), Runnable::run,
                        ignored -> false, response -> committed.set(true), thrown -> {
                            failure.set(thrown);
                            completed.countDown();
                        });

                assertTrue(completed.await(2, TimeUnit.SECONDS));
                assertFalse(committed.get());
                assertTrue(failure.get() instanceof AsyncPlanningCoordinator.StalePlanningResultException);
            }
        }

        private static PlanResponseDraft draft() {
            return new PlanResponseDraft(true, "stone", new ItemStack(Items.STONE),
                    List.of(), Map.of(), List.of(), "test:recipe", null, null,
                    0, 0, 0, List.of(), 1, null, null, null, 0L,
                    false, false, false, null, Set.of(), Map.of(), null, null);
        }

        private static PlanningSnapshot snapshot() {
            return new PlanningSnapshot(UUID.randomUUID(), 1L, 1L,
                    new ResourceLocation("test", "recipe"), Map.of(), Map.of(),
                    new ImmutableRecipeGraph(Map.of()), "network", "binding", false);
        }
    }

    @Nested
    class CompactOutputIndexTest {
        @Test
        void hashCollisionsKeepDistinctItemsAndOriginalVariantOrder() {
            ResourceLocation firstId = new ResourceLocation("test", "collision_an");
            ResourceLocation secondId = new ResourceLocation("test", "collision_c0");
            assertEquals(firstId.hashCode(), secondId.hashCode());
            MaterialRef first = new MaterialRef(firstId, "{variant:1}");
            MaterialRef second = new MaterialRef(secondId, "");
            MaterialRef third = new MaterialRef(firstId, "{variant:2}");
            CompactOutputIndex index = new CompactOutputIndex(new LinkedHashSet<>(List.of(first, second, third)));
            assertEquals(List.of(first, third), index.find(firstId));
            assertEquals(List.of(second), index.find(secondId));
            assertTrue(index.find(new ResourceLocation("test", "missing")).isEmpty());
            assertThrows(UnsupportedOperationException.class, () -> index.find(firstId).clear());
        }

        @Test
        void emptyIndexAndInterruptedLookupAreHandled() {
            ResourceLocation itemId = new ResourceLocation("test", "item");
            assertTrue(new CompactOutputIndex(Set.of()).find(itemId).isEmpty());
            CompactOutputIndex index = new CompactOutputIndex(Set.of(new MaterialRef(itemId, "")));
            try {
                Thread.currentThread().interrupt();
                assertThrows(CancellationException.class, () -> index.find(itemId));
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Nested
    class CompoundIngredientProjectionTest extends BootstrapTest {
        @ParameterizedTest
        @EnumSource(value = DemandRole.class, names = {"CONSUMED", "CATALYST", "CONTAINER_RETURNING"})
        void partialAlternativesKeepTheirOwnRequirementsAndDemandRole(DemandRole role) {
            CompoundTag first = tag(1);
            CompoundTag second = tag(2);
            Ingredient ingredient = CompoundIngredient.of(
                    PartialNBTIngredient.of(Items.DIAMOND, first),
                    PartialNBTIngredient.of(Items.EMERALD, second));
            var projected = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(ingredient, 3, role));
            assertNotNull(projected);
            assertEquals(NbtMatchMode.PARTIAL, projected.nbtMatchMode());
            assertEquals(role, projected.role());
            assertEquals(3, projected.count());
            assertEquals(2, projected.alternatives().size());

            // 实际物品携带额外 NBT 时仍满足子集要求；各候选不能串用另一分支的等级。
            MaterialRef diamond = material(Items.DIAMOND, 1, true);
            MaterialRef emerald = material(Items.EMERALD, 2, true);
            MaterialRef wrong = material(Items.EMERALD, 1, true);
            var bound = ImmutableRecipeGraphProjector.bindIngredient(projected,
                    Map.of(diamond, 3L, emerald, 3L, wrong, 3L));
            assertTrue(bound.alternatives().contains(diamond));
            assertTrue(bound.alternatives().contains(emerald));
            assertFalse(bound.alternatives().contains(wrong));
            first.putInt("level", 99);
            second.putInt("level", 99);
            assertEquals(projected, ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(
                    CompoundIngredient.of(PartialNBTIngredient.of(Items.DIAMOND, tag(1)),
                            PartialNBTIngredient.of(Items.EMERALD, tag(2))), 3, role)),
                    "后台值不能继续引用主线程的可变 NBT");
        }

        @Test
        void strictAlternativesDoNotAcceptExtraNbt() {
            Ingredient ingredient = CompoundIngredient.of(
                    StrictNBTIngredient.of(stack(Items.DIAMOND, 1)),
                    StrictNBTIngredient.of(stack(Items.EMERALD, 2)));
            var projected = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(ingredient, 1));
            assertNotNull(projected);
            assertEquals(NbtMatchMode.EXACT, projected.nbtMatchMode());
            MaterialRef extra = material(Items.DIAMOND, 1, true);
            assertFalse(ImmutableRecipeGraphProjector.bindIngredient(projected, Map.of(extra, 1L))
                    .alternatives().contains(extra));
        }

        @Test
        void mixedMatchRulesCannotSilentlyLoseConstraints() {
            Ingredient strict = StrictNBTIngredient.of(stack(Items.DIAMOND, 1));
            Ingredient partial = PartialNBTIngredient.of(Items.EMERALD, tag(2));
            var projected = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(
                    CompoundIngredient.of(CompoundIngredient.of(strict, partial), Ingredient.of(Items.IRON_INGOT)), 1));
            assertTrue(projected.mixedModes());
            assertEquals(Set.of(NbtMatchMode.EXACT, NbtMatchMode.PARTIAL, NbtMatchMode.ANY),
                    Set.copyOf(projected.branchModes()));
            assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(material(Items.DIAMOND, 1, true), projected));
            assertFalse(ImmutableRecipeGraphProjector.matchesIngredient(material(Items.EMERALD, 1, true), projected));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(material(Items.EMERALD, 2, true), projected));
            assertTrue(ImmutableRecipeGraphProjector.matchesIngredient(material(Items.IRON_INGOT, 3, true), projected));
        }

        @Test
        void nestedAlternativesAreFlattenedWithoutDuplicatingMaterials() {
            Ingredient diamond = PartialNBTIngredient.of(Items.DIAMOND, tag(1));
            Ingredient emerald = PartialNBTIngredient.of(Items.EMERALD, tag(2));
            var projected = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(
                    CompoundIngredient.of(CompoundIngredient.of(diamond, emerald), diamond), 1));
            assertNotNull(projected);
            assertEquals(NbtMatchMode.PARTIAL, projected.nbtMatchMode());
            assertEquals(2, projected.alternatives().size());
        }

        private static CompoundTag tag(int level) {
            CompoundTag tag = new CompoundTag();
            tag.putInt("level", level);
            return tag;
        }

        private static ItemStack stack(Item item, int level) {
            ItemStack stack = new ItemStack(item);
            stack.setTag(tag(level));
            return stack;
        }

        private static MaterialRef material(Item item, int level, boolean extra) {
            ItemStack stack = stack(item, level);
            if (extra) stack.getOrCreateTag().putString("owner", "test");
            return ImmutableRecipeGraphProjector.material(stack, true);
        }
    }

    @Nested
    class ContextualDependencyProjectionTest extends BootstrapTest {
        private MockedStatic<ServerLifecycleHooks> lifecycle;

        @BeforeEach
        void serverThread() {
            MinecraftServer server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            lifecycle = mockStatic(ServerLifecycleHooks.class);
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
        }

        @AfterEach
        void closeServer() { lifecycle.close(); }

        @Test
        void newDependenciesAreCapturedTransitivelyOnceAndCyclesTerminate() {
            RecipeNode target = recipe("target", "raw");
            RecipeNode first = recipe("first", "raw");
            RecipeNode second = recipe("second", "raw");
            RecipeNode unrelated = recipe("unrelated", "raw");
            ImmutableRecipeGraph graph = graph(target, first, second, unrelated);
            Map<ResourceLocation, Integer> captures = new HashMap<>();
            ImmutableRecipeGraph scoped = ImmutableRecipeGraphProjector.captureContextualDependencies(
                    graph, target.recipeId(), recipe -> {
                        captures.merge(recipe.recipeId(), 1, Integer::sum);
                        if (recipe == target) return List.of(catalyst(first.output()));
                        if (recipe == first) return List.of(catalyst(second.output()));
                        if (recipe == second) return List.of(catalyst(first.output()));
                        fail("无关配方不能读取世界状态");
                        return null;
                    });
            assertEquals(Map.of(target.recipeId(), 1, first.recipeId(), 1, second.recipeId(), 1), captures);
            assertEquals(3, scoped.recipesById().size());
            assertFalse(scoped.recipesById().containsKey(unrelated.recipeId()));
            assertEquals(first.output(), scoped.recipesById().get(target.recipeId()).inputs().get(0).alternatives().get(0));
            assertEquals(material("raw"), graph.recipesById().get(target.recipeId()).inputs().get(0).alternatives().get(0));
        }

        @Test
        void removingAnInstalledCatalystPrunesItsUnusedRecipeAndLaterRequestsRecapture() {
            RecipeNode tool = recipe("tool", "raw");
            RecipeNode target = new RecipeNode(id("target"), material("target"), 1, List.of(catalyst(tool.output())));
            ImmutableRecipeGraph graph = graph(target, tool);
            AtomicInteger captures = new AtomicInteger();
            ImmutableRecipeGraph installed = ImmutableRecipeGraphProjector.captureContextualDependencies(
                    graph, target.recipeId(), recipe -> {
                        captures.incrementAndGet();
                        assertEquals(target.recipeId(), recipe.recipeId());
                        return List.of();
                    });
            assertEquals(1, captures.get());
            assertEquals(1, installed.recipesById().size());
            assertTrue(installed.recipesById().get(target.recipeId()).inputs().isEmpty());
            ImmutableRecipeGraph removed = ImmutableRecipeGraphProjector.captureContextualDependencies(
                    graph, target.recipeId(), recipe -> null);
            assertEquals(2, removed.recipesById().size());
            assertFalse(removed.recipesById().get(target.recipeId()).inputs().isEmpty());
        }

        @Test
        void changesAreKeptWhenTheWholeGraphIsRelatedAndOutputVariantsSurvive() {
            RecipeNode target = recipe("target", "raw");
            MaterialRef variant = new MaterialRef(target.output().itemId(), "{variant:1}");
            RecipeNode variantNode = new RecipeNode(target.recipeId(), variant, 2, target.inputs());
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                    Map.of(target.output(), List.of(target), variant, List.of(variantNode)),
                    Map.of(target.recipeId(), target));
            AtomicInteger captures = new AtomicInteger();
            ImmutableRecipeGraph scoped = ImmutableRecipeGraphProjector.captureContextualDependencies(
                    graph, target.recipeId(), recipe -> {
                        captures.incrementAndGet();
                        return List.of(catalyst(material("tool")));
                    });
            assertEquals(1, captures.get());
            assertEquals(2, scoped.recipesByOutput().size());
            assertEquals(2, scoped.recipesByOutput().get(variant).get(0).outputCount());
            assertEquals(DemandRole.CATALYST, scoped.recipesById().get(target.recipeId()).inputs().get(0).role());
            assertEquals(scoped.recipesById().get(target.recipeId()).inputs(),
                    scoped.recipesByOutput().get(variant).get(0).inputs());
        }

        @Test
        void backgroundThreadCannotInvokeContextCapture() {
            RecipeNode target = recipe("target", "raw");
            assertThrows(PlanningThreadContext.MainThreadPlanningRequiredException.class, () ->
                    PlanningThreadContext.runInBackground(() -> ImmutableRecipeGraphProjector.captureContextualDependencies(
                            graph(target), target.recipeId(), recipe -> {
                                fail("后台不能访问上下文采集回调");
                                return null;
                            })));
        }

        private static IngredientRef catalyst(MaterialRef material) {
            return new IngredientRef(List.of(material), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);
        }

        private static RecipeNode recipe(String output, String input) {
            return new RecipeNode(id(output), material(output), 1,
                    List.of(new IngredientRef(List.of(material(input)), 1)));
        }

        private static ImmutableRecipeGraph graph(RecipeNode... recipes) {
            Map<MaterialRef, List<RecipeNode>> outputs = new HashMap<>();
            for (RecipeNode recipe : recipes) outputs.put(recipe.output(), List.of(recipe));
            return new ImmutableRecipeGraph(outputs);
        }

        private static ResourceLocation id(String name) { return new ResourceLocation("test", name); }
        private static MaterialRef material(String name) { return new MaterialRef(id(name), ""); }
    }

    @Nested
    class DependencyProjectionTest {
        @Test
        void sparseProjectionKeepsEveryVariantOfTheSelectedRecipeAndBucketOrder() {
            MaterialRef raw = material("raw");
            MaterialRef middle = material("middle");
            MaterialRef result = material("result");
            MaterialRef taggedResult = new MaterialRef(result.itemId(), "{state:1}");
            MaterialRef alternateOutput = material("alternate_result");
            RecipeNode producer = recipe("producer", middle, raw);
            RecipeNode target = recipe("target", result, middle);
            RecipeNode taggedTarget = recipe("target", taggedResult, middle);
            RecipeNode alternateTarget = recipe("target", alternateOutput, middle);
            RecipeNode unrelated = recipe("unrelated", result, raw);
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                    result, List.of(unrelated, target), taggedResult, List.of(taggedTarget),
                    alternateOutput, List.of(alternateTarget), middle, List.of(producer)),
                    Map.of(target.recipeId(), target, producer.recipeId(), producer, unrelated.recipeId(), unrelated));
            for (boolean compiled : List.of(false, true)) {
                try {
                    if (compiled) ImmutableRecipeGraphProjector.publishCompiled(null, 1L, graph, 0L);
                    ImmutableRecipeGraph scoped = ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId());
                    assertEquals(Set.of(target.recipeId(), producer.recipeId()), scoped.recipesById().keySet());
                    assertSame(target, scoped.recipesById().get(target.recipeId()));
                    assertEquals(List.of(target), scoped.recipesByOutput().get(result));
                    assertEquals(List.of(taggedTarget), scoped.recipesByOutput().get(taggedResult));
                    assertEquals(List.of(alternateTarget), scoped.recipesByOutput().get(alternateOutput));
                    assertEquals(List.of(producer), scoped.recipesByOutput().get(middle));
                } finally {
                    ImmutableRecipeGraphProjector.clearCache();
                }
            }
        }

        @Test
        void largePublishedCatalogKeepsOnlyTheRequestedChainAndChecksCancellationOnCacheHit() {
            MaterialRef raw = material("raw");
            MaterialRef middle = material("middle");
            MaterialRef result = material("result");
            RecipeNode producer = recipe("producer", middle, raw);
            RecipeNode target = recipe("target", result, middle);
            Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
            outputs.put(middle, List.of(producer));
            outputs.put(result, List.of(target));
            for (int i = 0; i < 50_000; i++) {
                MaterialRef output = material("unrelated_" + i);
                outputs.put(output, List.of(recipe("unrelated_" + i, output, raw)));
            }
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(outputs);
            try {
                ImmutableRecipeGraphProjector.publishCompiled(null, 1L, graph, 0L);
                ImmutableRecipeGraph scoped = ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId());
                assertEquals(Map.of(middle, List.of(producer), result, List.of(target)), scoped.recipesByOutput());
                assertSame(scoped, ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId()));
                Thread.currentThread().interrupt();
                assertThrows(CancellationException.class,
                        () -> ImmutableRecipeGraphProjector.restrictToDependencies(graph, target.recipeId()));
            } finally {
                Thread.interrupted();
                ImmutableRecipeGraphProjector.clearCache();
            }
        }

        private static MaterialRef material(String name) {
            return new MaterialRef(new ResourceLocation("test", name), "");
        }

        private static RecipeNode recipe(String name, MaterialRef output, MaterialRef input) {
            return new RecipeNode(new ResourceLocation("test", name), output, 1,
                    List.of(new IngredientRef(List.of(input), 1)));
        }
    }

    @Nested
    class PersistentTaskQueueTest {
        @Test
        void prependSharesTheExistingTail() {
            PersistentTaskQueue<String> shared =
                    PersistentTaskQueue.from(List.of("shared-1", "shared-2"));

            PersistentTaskQueue<String> left = shared.prepend("left");
            PersistentTaskQueue<String> right = shared.prepend("right");

            assertSame(shared, left.tail());
            assertSame(shared, right.tail());
            assertEquals(List.of("left", "shared-1", "shared-2"), values(left));
            assertEquals(List.of("right", "shared-1", "shared-2"), values(right));
        }

        @Test
        void equalityAndHashDoNotDependOnConstructionShape() {
            PersistentTaskQueue<String> fromList =
                    PersistentTaskQueue.from(List.of("a", "b", "c"));
            PersistentTaskQueue<String> fromPrepend =
                    PersistentTaskQueue.from(List.of("c")).prepend("b").prepend("a");

            assertEquals(fromList, fromPrepend);
            assertEquals(fromList.hashCode(), fromPrepend.hashCode());
            assertFalse(fromList.isEmpty());
            assertTrue(PersistentTaskQueue.empty().isEmpty());
        }

        private static List<String> values(PersistentTaskQueue<String> queue) {
            List<String> values = new ArrayList<>();
            queue.forEach(values::add);
            return List.copyOf(values);
        }
    }

}
