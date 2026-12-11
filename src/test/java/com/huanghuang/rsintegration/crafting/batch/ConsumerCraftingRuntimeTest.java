package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.ConsumerCraftingRuntime;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.ResolutionStep;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputDestination;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputResult;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanningPreferences;
import com.huanghuang.rsintegration.api.consumer.ConsumerRecipeKey;
import com.huanghuang.rsintegration.api.consumer.ConsumerRequestAmount;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotRecipeHandler;
import com.huanghuang.rsintegration.mods.crockpot.CrockPotTestFixtures;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConsumerCraftingRuntimeTest extends BootstrapTest {
    @Test
    void plannerPoolRecreatesWorkersAfterIdleTimeout() throws Exception {
        var pool = newPlannerPool();
        try {
            assertEquals(0, pool.getPoolSize());
            assertTrue(pool.allowsCoreThreadTimeOut());
            assertEquals(30L, pool.getKeepAliveTime(TimeUnit.SECONDS));
            assertTrue(pool.submit(() -> Thread.currentThread().isDaemon()).get(5, TimeUnit.SECONDS));
            pool.setKeepAliveTime(10, TimeUnit.MILLISECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (pool.getPoolSize() > 0 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(0, pool.getPoolSize(), "空闲核心线程应全部回收");
            assertEquals(42, pool.submit(() -> 42).get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    @Test
    void plannerShutdownRaceEitherRunsOrRejectsEachSubmission() throws Exception {
        var pool = newPlannerPool();
        var start = new CountDownLatch(1);
        var completed = new AtomicInteger();
        var accepted = new AtomicInteger();
        var rejected = new AtomicInteger();
        var submitter = CompletableFuture.runAsync(() -> {
            try {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 100; i++) {
                    try {
                        pool.execute(completed::incrementAndGet);
                        accepted.incrementAndGet();
                    } catch (RejectedExecutionException expected) {
                        rejected.incrementAndGet();
                    }
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
        });
        try {
            start.countDown();
            pool.shutdown();
            submitter.get(5, TimeUnit.SECONDS);
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
            assertEquals(100, accepted.get() + rejected.get());
            assertEquals(accepted.get(), completed.get(), "关闭前接受的任务应全部执行");
            assertThrows(RejectedExecutionException.class,
                    () -> pool.execute(completed::incrementAndGet));
        } finally {
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS));
        }
    }

    private static ThreadPoolExecutor newPlannerPool() throws Exception {
        var factory = ConsumerCraftingRuntime.class.getDeclaredMethod("createPlannerExecutor");
        factory.setAccessible(true);
        return (ThreadPoolExecutor) factory.invoke(null);
    }

    @Test
    void categoryOnlyCrockPotPreflightIncludesAllFourInputsDespiteNoFixedIngredients() {
        try (CrockPotTestFixtures fixture = new CrockPotTestFixtures()) {
            ServerPlayer player = mock(ServerPlayer.class);
            ServerLevel level = mock(ServerLevel.class);
            when(player.serverLevel()).thenReturn(level);
            var recipe = CrockPotTestFixtures.fishRecipe();
            CrockPotRecipeHandler handler = new CrockPotRecipeHandler();
            assertNull(handler.getIngredients(recipe));

            List<IngredientSpec> specs = ConsumerCraftingRuntime.typedPlanningIngredients(
                    recipe, handler, player, new ItemStack(Items.COOKED_COD), Map.of(
                            new StackKey(Items.COD, null), 1L,
                            new StackKey(Items.STICK, null), 3L));

            assertNotNull(specs);
            assertEquals(1, CrockPotTestFixtures.count(specs, Items.COD));
            assertEquals(3, CrockPotTestFixtures.count(specs, Items.STICK));
            assertTrue(CrockPotTestFixtures.matches(recipe, specs, level));
        }
    }

    @Test
    void mixedCrockPotPreflightIncludesAttributeFoodAndValidFiller() {
        try (CrockPotTestFixtures fixture = new CrockPotTestFixtures()) {
            ServerPlayer player = mock(ServerPlayer.class);
            ServerLevel level = mock(ServerLevel.class);
            when(player.serverLevel()).thenReturn(level);
            var recipe = CrockPotTestFixtures.fishSticksRecipe();

            List<IngredientSpec> specs = ConsumerCraftingRuntime.typedPlanningIngredients(
                    recipe, new CrockPotRecipeHandler(), player, new ItemStack(Items.COOKED_COD), Map.of(
                            new StackKey(Items.STICK, null), 64L,
                            new StackKey(Items.COD, null), 1L,
                            new StackKey(Items.CARROT, null), 2L));

            assertNotNull(specs);
            assertEquals(1, CrockPotTestFixtures.count(specs, Items.STICK));
            assertEquals(1, CrockPotTestFixtures.count(specs, Items.COD));
            assertEquals(2, CrockPotTestFixtures.count(specs, Items.CARROT));
            assertTrue(CrockPotTestFixtures.matches(recipe, specs, level));
        }
    }

    @Test
    void crockPotPreflightRejectsEnoughFixedIngredientsButInsufficientDynamicInputs() {
        try (CrockPotTestFixtures fixture = new CrockPotTestFixtures()) {
            ServerPlayer player = mock(ServerPlayer.class);
            when(player.serverLevel()).thenReturn(mock(ServerLevel.class));

            assertNull(ConsumerCraftingRuntime.typedPlanningIngredients(
                    CrockPotTestFixtures.fishSticksRecipe(), new CrockPotRecipeHandler(), player, new ItemStack(Items.COOKED_COD),
                    Map.of(new StackKey(Items.STICK, null), 64L)));
        }
    }

    @Test
    void otherRecipesStillUseTheirHandlersPlanningContext() {
        Recipe<?> recipe = mock(Recipe.class);
        ModRecipeHandler handler = mock(ModRecipeHandler.class);
        ServerPlayer player = mock(ServerPlayer.class);
        List<IngredientSpec> declared = List.of(new IngredientSpec(Ingredient.of(Items.WHEAT), 3));
        List<IngredientSpec> contextual = List.of(new IngredientSpec(Ingredient.of(Items.WHEAT), 2));
        when(handler.getIngredients(recipe)).thenReturn(declared);
        when(handler.getPlanningIngredients(recipe, player, declared)).thenReturn(contextual);

        assertEquals(contextual, ConsumerCraftingRuntime.typedPlanningIngredients(
                recipe, handler, player, ItemStack.EMPTY, Map.of()));
    }

    @Test
    void stockOnlyPreferenceSurvivesConsumerConversionWithoutForcingAFakeRecipe() throws Exception {
        var preferences = new ConsumerPlanningPreferences(
                Map.of("minecraft:diamond", RecipeChoice.NO_RECIPE_ID), Map.of(), Set.of());
        var typed = ConsumerCraftingRuntime.class.getDeclaredMethod(
                "planningPreferences", ConsumerPlanningPreferences.class);
        typed.setAccessible(true);
        var result = (PlanningPreferences) typed.invoke(null, preferences);
        assertTrue(result.isNoRecipe(new ItemStack(Items.DIAMOND)));
        var forced = ConsumerCraftingRuntime.class.getDeclaredMethod(
                "forcedRecipes", ConsumerPlanningPreferences.class);
        forced.setAccessible(true);
        assertEquals(Map.of(), forced.invoke(null, preferences));
    }

    @Test
    void configuredPlannerHonorsForcedAndExcludedRecipes() {
        MaterialRef input = material("input");
        MaterialRef output = material("output");
        RecipeNode recipe = new RecipeNode(
                resource("recipes/consumer"),
                output,
                1,
                List.of(new IngredientRef(List.of(input), 1))
        );
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(output, List.of(recipe)));

        PureRecipePlanner.Result ready = PureRecipePlanner.resolveConfigured(
                graph,
                Map.of(input, 1L),
                List.of(new IngredientRef(List.of(output), 1)),
                32,
                1024,
                256,
                System.nanoTime() + 5_000_000_000L,
                Map.of(output.itemId(), recipe.recipeId()),
                PlanningPreferences.empty()
        );
        PureRecipePlanner.Result excluded =
                PureRecipePlanner.resolveConfigured(
                        graph,
                        Map.of(input, 1L),
                        List.of(new IngredientRef(List.of(output), 1)),
                        32,
                        1024,
                        256,
                        System.nanoTime() + 5_000_000_000L,
                        Map.of(output.itemId(), recipe.recipeId()),
                        new PlanningPreferences(
                                Map.of(),
                                Map.of(),
                                Set.of(recipe.recipeId())
                        )
                );

        assertTrue(ready.feasible());
        assertFalse(excluded.feasible());
        assertEquals(
                PureRecipePlanner.Feasibility.INFEASIBLE,
                excluded.feasibility()
        );
    }

    @Test
    void observedOutputsMergeOnlyRealRuntimeStacks() {
        List<ConsumerOutputResult> outputs =
                ConsumerCraftingRuntime.observedOutputs(
                List.of(
                        new ItemStack(Items.DIAMOND, 2),
                        new ItemStack(Items.DIAMOND, 3),
                        ItemStack.EMPTY
                ),
                ConsumerOutputDestination.RS_NETWORK,
                true
        );

        assertEquals(1, outputs.size());
        assertEquals(5L, outputs.get(0).amount());
        assertTrue(outputs.get(0).delivered());
    }

    @Test
    void observedInkTokensAreProjectedAsFluidOutputs() {
        ItemStack ink = FluidTokenItem.token(
                InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 250)
        );

        List<ConsumerOutputResult> outputs =
                ConsumerCraftingRuntime.observedOutputs(
                        List.of(ink),
                        ConsumerOutputDestination.RS_NETWORK,
                        true
                );

        assertEquals(1, outputs.size());
        assertEquals(
                IntegrationResourceKey.ResourceKind.FLUID,
                outputs.get(0).resource().kind());
        assertEquals(250L, outputs.get(0).amount());
    }

    @Test
    void reportedFluidOutputsRemainFluidResourcesInOrderStatus() {
        IntegrationResourceKey water = IntegrationResourceKey.fluid(
                new FluidStack(Fluids.WATER, 1));
        List<ConsumerOutputResult> outputs =
                ConsumerCraftingRuntime.observedReportedOutputs(
                        List.of(
                                new CollectedOutput(
                                        water,
                                        750L,
                                        OutputKind.PRIMARY,
                                        resource("water")
                                ),
                                new CollectedOutput(
                                        water,
                                        250L,
                                        OutputKind.SECONDARY,
                                        resource("water")
                                )
                        ),
                        ConsumerOutputDestination.RS_NETWORK
                );

        assertEquals(1, outputs.size());
        assertEquals(IntegrationResourceKey.ResourceKind.FLUID,
                outputs.get(0).resource().kind());
        assertEquals(1_000L, outputs.get(0).amount());
        assertTrue(outputs.get(0).delivered());
    }

    @Test
    void typedTerminalTargetsRealOutputQuantityWithoutPrefillingAttempts() {
        Recipe<?> recipe = mock(Recipe.class);
        ResolutionStep step =
                ConsumerCraftingRuntime.typedTerminalStep(
                        resource("typed_terminal"),
                        recipe,
                        ModType.EXTERNAL_INTEGRATION,
                        1,
                        new ItemStack(Items.DIAMOND),
                        17L,
                        true
                );

        assertEquals(1, step.executions());
        assertEquals(17L, step.productionTarget().quantity());
        assertEquals(Items.DIAMOND, step.syntheticOutput().getItem());
    }

    @Test
    void typedTerminalCanRepresentAProbabilisticFluidTarget() {
        IntegrationResourceKey water =
                IntegrationResourceKey.fluid(
                        new FluidStack(Fluids.WATER, 1));
        Recipe<?> recipe = mock(Recipe.class);
        ResolutionStep step =
                ConsumerCraftingRuntime.typedTerminalStep(
                        resource("fluid_terminal"),
                        recipe,
                        ModType.EXTERNAL_INTEGRATION,
                        1,
                        water,
                        new ItemStack(Items.PAPER),
                        750L,
                        true
                );

        assertNull(step.syntheticOutput());
        assertEquals(
                IntegrationResourceKey.ResourceKind.FLUID,
                step.productionTarget().resource().kind());
        assertEquals(750L,
                step.productionTarget().quantity());
    }

    @Test
    void executionsUseDeclaredOutputUnitsPerOperation() {
        ConsumerRecipeKey executions = new ConsumerRecipeKey(
                resource("ink_recycling"),
                null,
                new ConsumerRequestAmount.Executions(3),
                ConsumerPlanningPreferences.empty()
        );
        ConsumerRecipeKey units = new ConsumerRecipeKey(
                resource("ink_recycling"),
                null,
                new ConsumerRequestAmount.OutputUnits(750L),
                ConsumerPlanningPreferences.empty()
        );

        assertEquals(750L,
                ConsumerCraftingRuntime.outputsRequestedCount(
                        executions, 250));
        assertEquals(750L,
                ConsumerCraftingRuntime.outputsRequestedCount(
                        units, 250));
    }

    private static MaterialRef material(String path) {
        return new MaterialRef(new ResourceLocation("test", path), "");
    }

    private static ResourceLocation resource(String path) {
        return new ResourceLocation("test", path);
    }
}
