package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AsyncPurePlanningServiceTest extends BootstrapTest {
    @Test
    void lazyProjectedStockHonorsBudgetAndCanRetryAfterInterruptedProjection() {
        Map<StackKey, Long> items = new LinkedHashMap<>();
        for (int i = 0; i < 128; i++) {
            items.put(StackKey.fromCanonical(Items.STONE, "{variant:" + i + "}"), 1L);
        }
        var routing = AsyncPurePlanningService.RouteInputs.fromItems(
                Map.copyOf(items), 100, Set.of(), Set.of(), Set.of());
        var stock = (StockViews.FrozenStockMap) routing.available();
        ResourceLocation stone = new ResourceLocation("minecraft", "stone");
        AtomicInteger work = new AtomicInteger();
        assertThrows(CancellationException.class, () -> stock.variantsByItem(stone, () -> {
            if (work.incrementAndGet() > 16) throw new CancellationException();
        }));
        assertEquals(17, work.get());
        work.set(0);
        assertEquals(128, stock.variantsByItem(stone, work::incrementAndGet).size());
        assertEquals(256, work.get(), "重试须完成库存投影和变体索引的两次扫描");
        work.set(0);
        assertEquals(128, stock.variantsByItem(stone, work::incrementAndGet).size());
        assertEquals(0, work.get());
        var empty = (StockViews.FrozenStockMap) AsyncPurePlanningService.RouteInputs.fromItems(
                Map.of(), 100, Set.of(), Set.of(), Set.of()).available();
        assertTrue(empty.variantsByItem(stone, work::incrementAndGet).isEmpty());
    }

    @Test
    void stockedInputCannotHideAnUnprojectableSelectedProducer() {
        MaterialRef pearl = new MaterialRef(id("divine_pearl"), "");
        MaterialRef shard = new MaterialRef(
                new ResourceLocation("minecraft", "amethyst_shard"), "");
        RecipeNode target = new RecipeNode(id("divine_pearl_recipe"), pearl, 1,
                List.of(new IngredientRef(List.of(shard), 1)));
        PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1,
                target.recipeId(), Map.of(new StackKey(Items.AMETHYST_SHARD, null), 24L),
                Map.of(shard.itemId(), new ResourceLocation("farmersdelight", "cutting/amethyst_block")),
                new ImmutableRecipeGraph(Map.of(pearl, List.of(target))),
                "network", "binding", false);
        var routing = new AsyncPurePlanningService.RouteInputs(
                Map.of(shard, 24L), 100, Set.of(), Set.of(), Set.of());

        var result = AsyncPurePlanningService.computeRouted(
                snapshot, routing, 1, 100, 1000, 1000, 10_000);

        assertFalse(result.forcedRecipesProjected());
        assertNull(result.plan());
    }

    @Test
    void computesFromSnapshotAndReturnsOnServerExecutor() throws Exception {
        MaterialRef log = new MaterialRef(id("log"), "");
        MaterialRef plank = new MaterialRef(id("plank"), "");
        RecipeNode target = new RecipeNode(id("planks"), plank, 4,
                List.of(new IngredientRef(List.of(log), 1)));
        PlanningSnapshot snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, id("planks"),
                Map.of(), Map.of(), new ImmutableRecipeGraph(Map.of(plank, List.of(target))),
                "network", "binding", false);
        try (AsyncPlanningCoordinator coordinator = new AsyncPlanningCoordinator(1)) {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<AsyncPurePlanningService.CompletedPlan> result = new AtomicReference<>();
            new AsyncPurePlanningService(coordinator).submit(snapshot, Runnable::run, 20,
                    value -> { result.set(value); done.countDown(); }, failure -> done.countDown());
            assertTrue(done.await(2, TimeUnit.SECONDS));
            assertTrue(result.get() != null && result.get().snapshot() == snapshot);
            assertTrue(result.get() != null && result.get().result().feasible() == false);
        }
    }

    @Test
    void terminalAmplificationUsesOneSeedAcrossRepeatedExecutions() throws Exception {
        MaterialRef template = new MaterialRef(id("template"), "");
        MaterialRef diamond = new MaterialRef(id("diamond"), "");
        MaterialRef stone = new MaterialRef(id("stone"), "");
        RecipeNode duplicate = new RecipeNode(id("duplicate"), template, 2, List.of(
                new IngredientRef(List.of(template), 1),
                new IngredientRef(List.of(diamond), 7),
                new IngredientRef(List.of(stone), 1)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(template, List.of(duplicate)));
        Map<MaterialRef, Integer> projectedStock = Map.of(template, 1, diamond, 42, stone, 6);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                projectedStock,
                com.huanghuang.rsintegration.crafting.planning.SelfAmplifyingRecipePolicy
                        .planningRoots(duplicate, 6, 1L), 20);

        assertTrue(result.feasible());
        assertTrue(!result.steps().isEmpty());
    }

    @Test
    void selfAmplifyingTargetIsNotBlockedByTheCycleGuard() {
        MaterialRef template = new MaterialRef(id("guard_template"), "");
        RecipeNode duplicate = new RecipeNode(id("guard_duplicate"),
                template, 2, List.of(new IngredientRef(List.of(template), 1)));
        RecipeNode ordinary = new RecipeNode(id("guard_ordinary"),
                new MaterialRef(id("guard_output"), ""), 1,
                List.of(new IngredientRef(List.of(template), 1)));

        assertEquals(Set.of(), AsyncPurePlanningService.planningRootGuard(duplicate));
        assertEquals(Set.of(ordinary.output()),
                AsyncPurePlanningService.planningRootGuard(ordinary));
    }

    @Test
    void repeatedPhysicalTerminalPlansEveryIntermediateInput() {
        MaterialRef commonInk = new MaterialRef(id("common_ink"), "");
        MaterialRef uncommonInk = new MaterialRef(id("uncommon_ink"), "");
        MaterialRef rareInk = new MaterialRef(id("rare_ink"), "");
        RecipeNode makeUncommon = new RecipeNode(id("make_uncommon"), uncommonInk, 1,
                List.of(new IngredientRef(List.of(commonInk), 1)));
        RecipeNode makeRare = new RecipeNode(id("make_rare"), rareInk, 1,
                List.of(new IngredientRef(List.of(uncommonInk), 1)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                uncommonInk, List.of(makeUncommon), rareInk, List.of(makeRare)));

        List<IngredientRef> roots = SelfAmplifyingRecipePolicy.scaleTargetInputs(makeRare, 3);
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(commonInk, 3), roots, 20);

        assertTrue(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("make_uncommon"), 3)),
                result.steps());
    }

    @Test
    void neutralTerminalConversionCannotConsumeItsOwnOutputFromBroadInput() {
        MaterialRef chest = new MaterialRef(id("chest"), "");
        MaterialRef trappedChest = new MaterialRef(id("trapped_chest"), "");
        MaterialRef hook = new MaterialRef(id("tripwire_hook"), "");
        RecipeNode target = new RecipeNode(id("make_trapped_chest"), trappedChest, 1,
                List.of(new IngredientRef(List.of(chest, trappedChest), 1),
                        new IngredientRef(List.of(hook), 1)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(trappedChest, List.of(target)));
        List<IngredientRef> roots = SelfAmplifyingRecipePolicy.scaleTargetInputs(target, 21);

        assertEquals(List.of(chest), roots.get(0).alternatives());
        assertEquals(21, roots.get(0).count());
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(chest, 15, trappedChest, 6, hook, 21), roots, 20);
        assertTrue(!result.feasible());
    }

    @Test
    void sharedBufferTerminalUsesInputsEvenWhenOutputIsAlreadyStocked() {
        MaterialRef ash = new MaterialRef(id("hex_ash"), "");
        MaterialRef gunpowder = new MaterialRef(id("gunpowder"), "");
        RecipeNode target = new RecipeNode(id("hex_ash_recipe"), ash, 16,
                List.of(new IngredientRef(List.of(gunpowder), 1)
                        .withSlotBinding(MachineSlotBinding.SHARED_BUFFER)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(ash, List.of(target)));

        var result = AsyncPurePlanningService.resolveInScope(
                graph, Map.of(gunpowder, 64L, ash, 132L), target, 4,
                20, 1000, 1000, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(target.recipeId(), 4)),
                result.steps());
    }

    private static ResourceLocation id(String path) { return new ResourceLocation("test", path); }
}
