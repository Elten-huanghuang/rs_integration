package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.batch.GenericBatchDelegate;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.AsyncPlanningCoordinator;
import com.huanghuang.rsintegration.crafting.planning.AsyncPurePlanningService;
import com.huanghuang.rsintegration.crafting.planning.CheckedRecipeBranches;
import com.huanghuang.rsintegration.crafting.planning.FrozenRecipeBranch;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PureDemandTreeInspector;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapelessRecipe;
import net.minecraft.world.item.crafting.SmeltingRecipe;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class HybridBranchPlanningTest extends BootstrapTest {
    @BeforeAll
    static void configure() {
        DeepPlanningFixture.initializeMod();
        var config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
    }

    private static CraftPlanGraph finish(CraftingResolver.TypedPreview preview) {
        while (!preview.advance(5_000_000L)) assertFalse(preview.waitingForBranch());
        return preview.graph();
    }

    @Test
    void diamondAggregatesInWorkerAndSuppliesBothConsumers() {
        try (var fixture = new DeepPlanningFixture(4, 2, true)) {
            int[] submissions = {0};
            var job = fixture.hybrid(new ArrayList<>(), (branch, callback) -> {
                var candidate = branch.solve();
                assertNotNull(candidate);
                assertEquals(7, candidate.steps().size());
                assertEquals(4, candidate.steps().stream().filter(step -> step.batches() == 2).count());
                submissions[0]++;
                callback.accept(candidate);
            }, (keys, adjust) -> true, fixture.joinedRoots());
            var graph = finish(job);
            assertEquals(1, submissions[0]);
            assertEquals(1, job.admittedBranches());
            assertEquals(0, job.sliceStats().branchPauseSlices());
            assertEquals(0L, job.sliceStats().branchResumeWaitNanos());
            var shared = graph.nodes().stream().filter(node -> node.recipeId().getPath().equals("deep_3"))
                    .findFirst().orElseThrow();
            assertEquals(2, graph.allocations().stream()
                    .filter(edge -> edge.source() instanceof MaterialSource.ProducerOutput source
                            && source.outputPort().nodeId().equals(shared.id()))
                    .map(edge -> edge.consumer().nodeId()).distinct().count());
            assertEquals(2, graph.allocations().stream().filter(edge -> edge.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(edge -> edge.quantity()).sum());
        }
    }

    @Test
    void separatesBudgetPausesFromSubmittedAndStillPendingBranches() {
        try (var fixture = new DeepPlanningFixture(4, 2, true)) {
            var delivery = new AtomicReference<Runnable>();
            var job = fixture.hybrid(new ArrayList<>(), (branch, callback) ->
                            delivery.set(() -> callback.accept(branch.solve())),
                    (keys, adjust) -> true, fixture.joinedRoots());
            int slicesBeforeDelivery = 0;
            do {
                assertFalse(job.advance(0L));
                slicesBeforeDelivery++;
            } while (!job.waitingForBranch());
            assertTrue(slicesBeforeDelivery > 1);
            var submitted = job.sliceStats();
            assertEquals(slicesBeforeDelivery - 1, submitted.budgetSlices());
            assertEquals(1, submitted.branchPauseSlices());
            assertEquals(1, submitted.branchPauseAtBudgetSlices());
            assertEquals(0, submitted.branchPendingSlices());

            assertFalse(job.advance(0L));
            assertFalse(job.advance(Long.MAX_VALUE));
            var pending = job.sliceStats();
            assertEquals(submitted.budgetSlices(), pending.budgetSlices());
            assertEquals(1, pending.branchPauseSlices());
            assertEquals(2, pending.branchPendingSlices());

            delivery.get().run();
            assertEquals(0L, job.sliceStats().branchResumeWaitNanos());
            assertTrue(job.advance(Long.MAX_VALUE), job::timeoutSummary);
            var resumed = job.sliceStats();
            assertTrue(resumed.branchResumeWaitNanos() > 0L);
            assertEquals(pending.budgetSlices(), resumed.budgetSlices());
            assertEquals(1, resumed.branchPauseSlices());
            assertEquals(2, resumed.branchPendingSlices());
            assertTrue(job.graph().unresolvedDemands().isEmpty());
        }
    }

    @Test
    void projectionGapDoesNotResubmitSettledMultiStepBranch() throws InterruptedException {
        verifyCheckedBranch(false);
    }

    @Test
    void earlierCompatibleBranchCannotSpendTheSameStockAsCheckedBranch() throws InterruptedException {
        verifyCheckedBranch(true);
    }

    @Test
    void fixedSingleStepUsesCurrentStockWithoutWaitingForWorker() {
        var level = mock(Level.class);
        var player = mock(ServerPlayer.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        var recipe = fixedRecipe("fixed_single_step", Items.IRON_BLOCK, Items.IRON_INGOT, Items.IRON_INGOT);
        var roots = List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_BLOCK), 2, InputConsumption.consumed()));
        var key = new StackKey(Items.IRON_INGOT, null);
        try (var recipes = mockStatic(RecipeIndex.class)) {
            recipes.when(() -> RecipeIndex.get(level)).thenReturn(Map.of(Items.IRON_BLOCK, List.of(gridEntry(recipe))));
            recipes.when(() -> RecipeIndex.reusableCatalystRoutes(level)).thenReturn(Map.of());
            for (long stock : new long[]{3, 4}) {
                int[] liveChecks = {0};
                var preview = CraftingResolver.startHybridPreview(roots, Map.of(key, stock), level, player, null,
                        new ArrayList<>(), Map.of(), true, 4_000, null, Map.of(), PlanningPreferences.empty(),
                        (branch, done) -> fail("固定单步不应提交后台"),
                        (keys, adjust) -> {
                            assertTrue(keys.contains(key));
                            liveChecks[0]++;
                            return true;
                        });
                var graph = finish(preview);
                assertEquals(0, preview.sliceStats().branchPauseSlices());
                assertEquals(stock == 4 ? 1 : 0, preview.admittedBranches());
                assertEquals(stock == 4 ? 1 : 0, liveChecks[0]);
                assertEquals(stock == 4, graph.unresolvedDemands().isEmpty());
                if (stock == 4) {
                    assertEquals(1, graph.nodes().size());
                    assertEquals(4L, graph.allocations().stream()
                            .filter(edge -> edge.source() instanceof MaterialSource.InitialPool)
                            .mapToLong(edge -> edge.quantity()).sum());
                }
            }
        }
    }

    private static void verifyCheckedBranch(boolean specialConsumesStock) throws InterruptedException {
        var level = mock(Level.class);
        var player = mock(ServerPlayer.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        var intermediate = fixedRecipe("intermediate", Items.IRON_INGOT, Items.RAW_IRON);
        var normal = fixedRecipe("normal", Items.IRON_BLOCK, Items.IRON_INGOT);
        var special = fixedRecipe("compat_only", Items.GLOWSTONE_DUST, Items.RAW_IRON);
        var target = fixedRecipe("mixed", Items.BEACON, Items.GLOWSTONE_DUST, Items.IRON_BLOCK);
        var projectedTarget = projected(target, Items.GLOWSTONE_DUST, Items.IRON_BLOCK);
        var projectedNormal = projected(normal, Items.IRON_INGOT);
        var projectedIntermediate = projected(intermediate, Items.RAW_IRON);
        var projected = new ImmutableRecipeGraph(Map.of(projectedTarget.output(), List.of(projectedTarget),
                projectedNormal.output(), List.of(projectedNormal),
                projectedIntermediate.output(), List.of(projectedIntermediate)));
        var stockKey = new StackKey(Items.RAW_IRON, null);
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1L, 1L, target.getId(), Map.of(stockKey, 1L),
                Map.of(), projected, "network", "binding", false);
        var routing = AsyncPurePlanningService.RouteInputs.fromItems(snapshot.availableItems(), 512, Set.of(),
                Set.of(), Set.of(material(Items.GLOWSTONE_DUST).itemId()));
        var delivered = new AtomicReference<AsyncPurePlanningService.RoutedPlan>();
        var failure = new AtomicReference<Throwable>();
        var callbacks = new LinkedBlockingQueue<Runnable>();
        try (var coordinator = new AsyncPlanningCoordinator(1)) {
            new AsyncPurePlanningService(coordinator).submitRouted(snapshot, routing, 1,
                    callbacks::add, 32, 1000, 100, 5000, delivered::set, failure::set);
            var handoff = callbacks.poll(5, TimeUnit.SECONDS);
            assertNotNull(handoff);
            handoff.run();
            assertNull(failure.get());
        }
        var inspection = delivered.get().inspection();
        assertEquals(PureDemandTreeInspector.Status.UNPROJECTED_DEPENDENCY, inspection.status());
        var checked = inspection.checkedBranches();
        assertEquals(List.of(intermediate.getId(), normal.getId()),
                checked.stepsFor(normal.getId(), 1).stream().map(CheckedRecipeBranches.Step::recipeId).toList());
        assertTrue(checked.stepsFor(special.getId(), 1).isEmpty());

        var roots = List.of(new ScaledIngredientSpec(Ingredient.of(Items.GLOWSTONE_DUST), 1, InputConsumption.consumed()),
                new ScaledIngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1, InputConsumption.consumed()));
        var index = Map.of(Items.IRON_BLOCK, List.of(gridEntry(normal)), Items.IRON_INGOT, List.of(gridEntry(intermediate)),
                Items.GLOWSTONE_DUST, specialConsumesStock ? List.of(gridEntry(special)) : List.<RecipeIndex.Entry>of());
        try (var recipes = mockStatic(RecipeIndex.class)) {
            recipes.when(() -> RecipeIndex.get(level)).thenReturn(index);
            recipes.when(() -> RecipeIndex.reusableCatalystRoutes(level)).thenReturn(Map.of());
            var preview = CraftingResolver.startHybridPreview(roots, snapshot.availableItems(), level, player, null,
                    new ArrayList<>(), Map.of(), true, 4000, null, Map.of(), PlanningPreferences.empty(),
                    (branch, done) -> done.accept(branch.solve()), (keys, adjust) -> true, StockSnapshot.EMPTY, checked);
            var graph = finish(preview);
            assertEquals(specialConsumesStock ? 0 : 1, preview.reusedCheckedBranches(), preview::timeoutSummary);
            assertEquals(0, preview.submittedBranches(), preview::timeoutSummary);
            var baseline = finish(CraftingResolver.startHybridPreview(roots, snapshot.availableItems(), level, player,
                    null, new ArrayList<>(), Map.of(), true, 4000, null, Map.of(), PlanningPreferences.empty(),
                    (branch, done) -> done.accept(branch.solve()), (keys, adjust) -> true));
            assertEquals(baseline.nodes().stream().map(node -> node.recipeId()).toList(),
                    graph.nodes().stream().map(node -> node.recipeId()).toList());
            assertEquals(baseline.allocations(), graph.allocations());
            assertEquals(baseline.rootDemands().stream().map(root -> root.allocations()).toList(),
                    graph.rootDemands().stream().map(root -> root.allocations()).toList());
            assertEquals(baseline.rootDemands().stream().map(root -> root.unresolvedQuantity()).toList(),
                    graph.rootDemands().stream().map(root -> root.unresolvedQuantity()).toList());
            if (specialConsumesStock) {
                assertTrue(graph.unresolvedDemands().stream().anyMatch(demand ->
                        demand.quantity() == 1 && demand.ingredient().test(new ItemStack(Items.IRON_INGOT))));
            } else {
                assertEquals(1, graph.rootDemands().get(0).unresolvedQuantity());
                assertEquals(0, graph.rootDemands().get(1).unresolvedQuantity());
            }
            assertEquals(1, graph.allocations().stream().filter(edge -> edge.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(edge -> edge.quantity()).sum());
        }
    }

    private static ShapelessRecipe fixedRecipe(String path, Item output, Item... inputs) {
        var ingredients = NonNullList.<Ingredient>create();
        for (Item input : inputs) ingredients.add(Ingredient.of(input));
        return new ShapelessRecipe(ResourceLocation.fromNamespaceAndPath("test", path), "", CraftingBookCategory.MISC,
                new ItemStack(output), ingredients);
    }

    private static RecipeNode projected(ShapelessRecipe recipe, Item... inputs) {
        var specs = new ArrayList<IngredientRef>();
        for (Item item : inputs) specs.add(new IngredientRef(List.of(material(item)), 1));
        return new RecipeNode(recipe.getId(), material(recipe.getResultItem(RegistryAccess.EMPTY).getItem()), 1, specs);
    }

    private static MaterialRef material(Item item) {
        return ImmutableRecipeGraphProjector.material(new ItemStack(item), true);
    }

    private static RecipeIndex.Entry gridEntry(ShapelessRecipe recipe) {
        return new RecipeIndex.Entry(recipe, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"), false);
    }

    @Test
    void fixedMachineAndGridShareOneBackgroundBranch() {
        verifyMachineBranch(true);
    }

    @Test
    void machineUnboundWhileWorkerRunsIsNotMerged() {
        verifyMachineBranch(false);
    }

    private static void verifyMachineBranch(boolean keepBinding) {
        var level = mock(Level.class);
        var player = mock(ServerPlayer.class);
        when(level.registryAccess()).thenReturn(RegistryAccess.EMPTY);
        var machine = ModType.findById("vanilla_furnace");
        if (machine == null) {
            machine = ModType.register("vanilla_furnace", new String[0], new String[0], new String[0], GenericBatchDelegate::new);
        }
        var furnace = machine;
        var smelt = new SmeltingRecipe(ResourceLocation.parse("test:smelt"), "", CookingBookCategory.MISC,
                Ingredient.of(Items.RAW_IRON), new ItemStack(Items.IRON_INGOT), 0, 100);
        var grid = new ShapelessRecipe(ResourceLocation.parse("test:assemble"), "", CraftingBookCategory.MISC,
                new ItemStack(Items.IRON_BLOCK), NonNullList.of(Ingredient.EMPTY, Ingredient.of(Items.IRON_INGOT)));
        var root = ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1), 1);
        var raw = new StackKey(Items.RAW_IRON, null);
        var available = Map.of(raw, 1L);
        var index = Map.of(
                Items.IRON_INGOT, List.of(new RecipeIndex.Entry(smelt, furnace, ResourceLocation.parse("minecraft:smelting"), false)),
                Items.IRON_BLOCK, List.of(new RecipeIndex.Entry(grid, ModType.GENERIC, ResourceLocation.parse("minecraft:crafting"), false)));
        boolean[] bound = {true};
        var callback = new AtomicReference<Runnable>();
        try (var recipes = mockStatic(RecipeIndex.class);
             var bindings = mockStatic(AltarBindingRegistry.class)) {
            recipes.when(() -> RecipeIndex.get(level)).thenReturn(index);
            recipes.when(() -> RecipeIndex.reusableCatalystRoutes(level)).thenReturn(Map.of());
            bindings.when(() -> AltarBindingRegistry.hasBindingForRecipe(player, smelt, furnace))
                    .thenAnswer(ignored -> bound[0]);
            var preview = CraftingResolver.startHybridPreview(List.of(root), available, level, player, null,
                    new ArrayList<>(), Map.of(), true, 4_000, null, Map.of(), PlanningPreferences.empty(),
                    (branch, done) -> {
                        assertEquals(2, branch.maxSteps());
                        callback.set(() -> done.accept(branch.solve()));
                    }, (keys, adjust) -> true);
            assertFalse(preview.advance(Long.MAX_VALUE));
            assertTrue(preview.waitingForBranch(), preview::timeoutSummary);
            assertEquals(1, preview.sliceStats().branchPauseSlices());
            assertEquals(0, preview.sliceStats().branchPauseAtBudgetSlices());
            bound[0] = keepBinding;
            callback.get().run();
            var graph = finish(preview);
            assertEquals(1, preview.submittedBranches());
            assertEquals(keepBinding ? 1 : 0, preview.admittedBranches());
            assertEquals(keepBinding, graph.unresolvedDemands().isEmpty());
            assertEquals(keepBinding, graph.nodes().stream().anyMatch(node -> node.recipeId().equals(smelt.getId())));
        }
    }

    @Test
    void lostUnusedStockRollsBackCandidateAndReplansAgainstReducedPool() {
        try (var fixture = new DeepPlanningFixture(4, 2, true)) {
            var stick = new StackKey(Items.STICK, null);
            boolean[] corrected = {false};
            var job = fixture.hybrid(new ArrayList<>(), (branch, callback) -> callback.accept(branch.solve()),
                    (keys, adjust) -> {
                        if (corrected[0] || !keys.contains(stick)) return true;
                        assertTrue(adjust.apply(stick, 2, 1));
                        corrected[0] = true;
                        return false;
                    }, fixture.joinedRoots());
            var graph = finish(job);
            assertTrue(corrected[0]);
            assertFalse(graph.unresolvedDemands().isEmpty());
            assertEquals(1, graph.allocations().stream().filter(edge -> edge.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(edge -> edge.quantity()).sum());
        }
    }

    @Test
    void dynamicCallbackFailureKeepsDraftReadOnlyAndUnsolvedInputsUnknown() {
        try (var fixture = DeepPlanningFixture.hybridTree(4, 0, 4, 1, type -> {})) {
            fixture.onAvailabilityCheck(() -> { throw new IllegalStateException("机器状态读取失败"); });
            var job = fixture.hybrid(new ArrayList<>(), (branch, callback) -> callback.accept(branch.solve()));
            var failure = assertThrows(PlanningCallbackException.class, () -> finish(job));
            var draft = PlanResponse.incomplete(failure.recipe(), fixture.target(), 1, null, null,
                    null, null, null, PlanGraphProjection.from(job.completedRootsGraph()), Map.of(),
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.UNSUPPORTED_RECIPE));
            assertEquals(PlanOutcome.UNSUPPORTED_SEMANTICS, draft.outcome());
            assertFalse(draft.canConfirmExecution());
            assertTrue(draft.missing().isEmpty());
            assertTrue(draft.materials().values().stream().noneMatch(row -> row.missingCount() > 0));
        }
    }

    @Test
    void rejectsCorruptDeltaAndReplaysOnlyThatBranch() {
        try (var fixture = new DeepPlanningFixture(4, 2, true)) {
            var missing = new ArrayList<String>();
            int[] trials = {0};
            var preview = fixture.hybrid(missing, (branch, callback) -> {
                assertTrue(branch.maxSteps() > 1);
                var candidate = branch.solve();
                assertNotNull(candidate);
                trials[0]++;
                callback.accept(new FrozenRecipeBranch.Candidate(candidate.steps(), Map.of(branch.target().alternatives().get(0), 1L)));
            });
            var graph = finish(preview);
            assertTrue(trials[0] > 0, preview::timeoutSummary);
            // 多步候选被拒绝后，按原路线逐步处理，后面两条固定单步仍可就地合并。
            assertEquals(2, preview.admittedBranches());
            assertEquals(finish(fixture.sliced(true, 4_000, new ArrayList<>())).allocations(), graph.allocations());
            assertTrue(missing.isEmpty());
            assertEquals(2L, graph.allocations().stream().filter(a -> a.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(a -> a.quantity()).sum());
            assertEquals(2, graph.rootDemands().size());
        }
    }

    @Test
    void cancelledPreviewDiscardsLateDeliveryBeforeNextGeneration() {
        try (var fixture = new DeepPlanningFixture(4, 2, true)) {
            var late = new AtomicReference<Runnable>();
            var old = fixture.hybrid(new ArrayList<>(), (branch, callback) ->
                    late.set(() -> callback.accept(branch.solve())));
            while (!old.waitingForBranch()) assertFalse(old.advance(Long.MAX_VALUE), old::timeoutSummary);
            old.cancel();
            var fresh = fixture.hybrid(new ArrayList<>(), (branch, callback) -> callback.accept(branch.solve()));
            late.get().run();
            assertEquals(0, old.admittedBranches());
            var graph = finish(fresh);
            assertTrue(fresh.admittedBranches() > 0, fresh::timeoutSummary);
            assertEquals(2, graph.rootDemands().size());
            assertTrue(graph.unresolvedDemands().isEmpty());
        }
    }
}
