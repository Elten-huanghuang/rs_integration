package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.recipe.InputConsumption;
import com.huanghuang.rsintegration.api.recipe.FluidIngredientView;
import com.huanghuang.rsintegration.api.recipe.FluidRequirement;
import com.huanghuang.rsintegration.api.recipe.ItemAlternative;
import com.huanghuang.rsintegration.api.recipe.ItemIngredientView;
import com.huanghuang.rsintegration.api.recipe.MaterialRequirement;
import com.huanghuang.rsintegration.api.recipe.OutputAmount;
import com.huanghuang.rsintegration.api.recipe.OutputDeclaration;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.api.recipe.OutputProbability;
import com.huanghuang.rsintegration.api.recipe.RecipeContext;
import com.huanghuang.rsintegration.api.recipe.RecipeFlags;
import com.huanghuang.rsintegration.api.recipe.RecipeInspectionResult;
import com.huanghuang.rsintegration.api.recipe.RecipeIntegration;
import com.huanghuang.rsintegration.api.recipe.RecipeView;
import com.huanghuang.rsintegration.api.recipe.RecipeProjectionThread;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.registries.ForgeRegistries;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class ExternalRecipeHandlerTest extends BootstrapTest {
    @Test
    void handlerUsesClaimPriorityAndCachesProjectionPerRevision() {
        AtomicInteger inspections = new AtomicInteger();
        RecipeView view = view();
        StubIntegration integration = new StubIntegration(view, inspections);
        ExternalRecipeHandler handler = new ExternalRecipeHandler(
                integration,
                ModType.EXTERNAL_INTEGRATION,
                37,
                recipe -> true
        );
        Recipe<?> recipe = mock(Recipe.class);

        assertEquals(37, handler.claimPriority());
        assertTrue(handler.canHandle(recipe));
        assertSame(ModType.EXTERNAL_INTEGRATION,
                ModType.fromBlockKey(
                        ModType.EXTERNAL_INTEGRATION.id()
                                + "||block.example.machine"));
        List<IngredientSpec> first = handler.getIngredients(recipe);
        List<IngredientSpec> second = handler.getIngredients(recipe);

        assertEquals(1, first.size());
        assertEquals(2, second.get(0).count());
        assertEquals(1, inspections.get());
        assertEquals(Items.STICK,
                handler.getResultItem(recipe, RegistryAccess.EMPTY).getItem());
        assertEquals(1, inspections.get());
    }

    @Test
    void serverMainProjectionCanBeSearchedWithoutInspectingOrClaimingOnWorkers() {
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        var inspections = new AtomicInteger();
        var claims = new AtomicInteger();
        var invalidateDuringInspection = new AtomicBoolean();
        var view = view();
        var integration = new RecipeIntegration<Recipe<?>>() {
            @Override public ResourceLocation id() { return ExternalRecipeHandlerTest.id("server_main"); }
            @Override public boolean supports(Recipe<?> recipe) { return true; }
            @Override public RecipeInspectionResult inspect(RecipeContext context, Recipe<?> recipe) {
                assertTrue(server.isSameThread());
                assertFalse(PlanningThreadContext.isBackgroundPlanningThread());
                inspections.incrementAndGet();
                if (invalidateDuringInspection.get()) CraftPlanningRevision.bump();
                return new RecipeInspectionResult(view, List.of());
            }
        };
        var handler = new ExternalRecipeHandler(integration, ModType.EXTERNAL_INTEGRATION, 1,
                recipe -> { claims.incrementAndGet(); return true; });
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            assertNull(PlanningThreadContext.runInBackground(() -> handler.recipeView(recipe)));
            assertFalse(PlanningThreadContext.runInBackground(() -> handler.canHandle(recipe)));
            assertFalse(PlanningThreadContext.runInBackground(() -> handler.isAvailableForPlanning(recipe, null)));
            when(server.isSameThread()).thenReturn(false);
            assertNull(handler.recipeView(recipe));
            assertEquals(0, inspections.get());
            assertEquals(0, claims.get());
            when(server.isSameThread()).thenReturn(true);
            assertTrue(handler.canHandle(recipe));
            assertSame(view, handler.recipeView(recipe, RegistryAccess.EMPTY));
            assertTrue(handler.requiresFrozenPlanningRoot(recipe));
            var node = handler.projectImmutableRecipes(recipe).get(0);
            var graph = new ImmutableRecipeGraph(Map.of(node.output(), List.of(node)));
            assertTrue(handler.supportsBackgroundPlanning(recipe));
            assertSame(view, PlanningThreadContext.runInBackground(() -> handler.recipeView(recipe)));
            var result = PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                    graph, Map.of(node.inputs().get(0).alternatives().get(0), 2),
                    List.of(new ImmutableRecipeGraph.IngredientRef(List.of(node.output()), 1)), 20));
            assertTrue(result.feasible(), result.toString());
            assertEquals(1, inspections.get());
            assertEquals(1, claims.get());

            CraftPlanningRevision.bump();
            assertNull(PlanningThreadContext.runInBackground(() -> handler.recipeView(recipe)));
            invalidateDuringInspection.set(true);
            assertNull(handler.recipeView(recipe, RegistryAccess.EMPTY));
            assertNull(PlanningThreadContext.runInBackground(() -> handler.recipeView(recipe)));
            invalidateDuringInspection.set(false);
            assertSame(view, handler.recipeView(recipe, RegistryAccess.EMPTY));
            assertEquals(List.of(node), handler.projectImmutableRecipes(recipe));
            assertEquals(3, inspections.get());
        }
    }

    @Test
    void freezesNonRecursiveMaterialAndIndependentGuaranteedTarget() {
        var primary = view();
        var input = primary.materials().get(0);
        var direct = new MaterialRequirement(input.entryId(), input.ingredient(), input.amount(),
                input.consumption(), input.inputGroup(), input.inputSlot(), false);
        var bonus = new OutputDeclaration(id("bonus"), "output", IntegrationResourceKey.item(new ItemStack(Items.APPLE)),
                OutputAmount.exactly(3L), OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        var view = new RecipeView(primary.recipeId(), id("process"), List.of(direct), List.of(),
                List.of(primary.outputs().get(0), bonus), new RecipeFlags(true, true, true, false, false, true, true));
        var inspections = new AtomicInteger();
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        var handler = new ExternalRecipeHandler(new RecipeIntegration<Recipe<?>>() {
            @Override public ResourceLocation id() { return ExternalRecipeHandlerTest.id("frozen_bonus"); }
            @Override public boolean supports(Recipe<?> recipe) { return true; }
            @Override public RecipeInspectionResult inspect(RecipeContext context, Recipe<?> recipe) {
                assertFalse(PlanningThreadContext.isBackgroundPlanningThread());
                inspections.incrementAndGet();
                return new RecipeInspectionResult(view, List.of());
            }
        }, ModType.EXTERNAL_INTEGRATION, 1, recipe -> true);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            assertSame(view, handler.recipeView(recipe, RegistryAccess.EMPTY));
            assertTrue(handler.requiresFrozenPlanningRoot(recipe));
            var nodes = handler.projectImmutableRecipes(recipe);
            var selected = nodes.stream().filter(node -> node.outputCount() == 3L).findFirst().orElseThrow();
            var required = selected.inputs().get(0);
            assertFalse(required.recursive());
            var supply = new ImmutableRecipeGraph.RecipeNode(id("supply"), required.alternatives().get(0), 2L,
                    List.of(new ImmutableRecipeGraph.IngredientRef(List.of(nodes.get(0).output()), 1)));
            var graph = new ImmutableRecipeGraph(Map.of(selected.output(), List.of(selected),
                    supply.output(), List.of(supply)));
            var demand = List.of(new ImmutableRecipeGraph.IngredientRef(List.of(selected.output()), 3L));
            assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                    graph, Map.of(nodes.get(0).output(), 1), demand, 20)).feasible());
            assertTrue(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                    graph, Map.of(supply.output(), 2), demand, 20)).feasible());
            assertEquals(1, inspections.get());
        }
    }

    @Test
    void serverMainCannotPromiseUnobservedOutputIdentityOrProbability() {
        var base = view();
        ItemStack displayed = new ItemStack(Items.STICK);
        displayed.getOrCreateTag().putString("variant", "display");
        ItemStack requested = new ItemStack(Items.STICK);
        requested.getOrCreateTag().putString("variant", "requested");
        var strict = new ImmutableRecipeGraph.IngredientRef(
                List.of(ImmutableRecipeGraphProjector.material(requested, true)), 1,
                ImmutableRecipeGraph.NbtMatchMode.EXACT, DemandRole.CONSUMED);
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            for (boolean dynamic : List.of(false, true)) {
                var output = new OutputDeclaration(id("unstable"), "output", IntegrationResourceKey.item(displayed),
                        OutputAmount.exactly(1L), OutputKind.PRIMARY, dynamic ? OutputProbability.guaranteed()
                                : OutputProbability.probabilistic(0.5D, 2, "bonus"), dynamic, true, null);
                var bonus = new OutputDeclaration(id("certain_bonus"), "output",
                        IntegrationResourceKey.item(new ItemStack(Items.APPLE)), OutputAmount.exactly(3L),
                        OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
                var view = new RecipeView(base.recipeId(), base.processId(), base.materials(), base.fluids(),
                        List.of(output, bonus), new RecipeFlags(true, true, dynamic, dynamic, false, true, true));
                var inspections = new AtomicInteger();
                var handler = new ExternalRecipeHandler(new RecipeIntegration<Recipe<?>>() {
                    @Override public ResourceLocation id() { return ExternalRecipeHandlerTest.id("unstable_output"); }
                    @Override public boolean supports(Recipe<?> recipe) { return true; }
                    @Override public RecipeInspectionResult inspect(RecipeContext context, Recipe<?> recipe) {
                        assertFalse(PlanningThreadContext.isBackgroundPlanningThread());
                        inspections.incrementAndGet();
                        return new RecipeInspectionResult(view, List.of());
                    }
                }, ModType.EXTERNAL_INTEGRATION, 1, recipe -> true);
                Recipe<?> recipe = mock(Recipe.class);
                when(recipe.getId()).thenReturn(view.recipeId());
                assertSame(view, handler.recipeView(recipe, RegistryAccess.EMPTY));
                var projected = handler.projectImmutableRecipes(recipe);
                var graph = new ImmutableRecipeGraph(projected.stream().collect(
                        Collectors.groupingBy(ImmutableRecipeGraph.RecipeNode::output)));
                var stock = Map.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.DIAMOND), true), 2);
                assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                        graph, stock, List.of(strict), 20)).feasible());
                assertEquals(1, inspections.get());
                assertFalse(handler.requiresFrozenPlanningRoot(recipe));
                assertTrue(handler.requiresFrozenPlanningRoot(recipe, new ItemStack(Items.APPLE)));
                assertTrue(projected.stream().anyMatch(node -> node.outputCount() == 3L
                        && node.output().equals(ImmutableRecipeGraphProjector.material(new ItemStack(Items.APPLE), true))));
                assertEquals(dynamic ? TerminalMode.ATTEMPTS : TerminalMode.ACTUAL_OUTPUT,
                        handler.terminalMode(recipe));
            }
        }
    }

    @Test
    void frozenTerminalRetainsNonRecursiveItemAndExactFluidAndDoesNotReadThirdPartyInBackground() {
        var base = view();
        var item = base.materials().get(0);
        var direct = new MaterialRequirement(item.entryId(), item.ingredient(), item.amount(),
                item.consumption(), item.inputGroup(), item.inputSlot(), false);
        var tag = new CompoundTag();
        tag.putString("grade", "pure");
        var water = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.FLUID,
                new ResourceLocation("minecraft", "water"), tag);
        var fluid = new FluidRequirement(id("water_port"),
                new FluidIngredientView(List.of(water), ResourceMatchMode.EXACT_IDENTITY), 250L,
                InputConsumption.consumed(), "fluid", 0, true);
        var output = new OutputDeclaration(id("roll"), "output", base.outputs().get(0).resource(),
                OutputAmount.exactly(1L), OutputKind.PRIMARY,
                OutputProbability.probabilistic(0.5D, 3, "roll"), false, false, null);
        var view = new RecipeView(base.recipeId(), base.processId(), List.of(direct), List.of(fluid),
                List.of(output), new RecipeFlags(true, false, false, false, false, true, true));
        var inspections = new AtomicInteger();
        var handler = new ExternalRecipeHandler(new RecipeIntegration<Recipe<?>>() {
            @Override public ResourceLocation id() { return ExternalRecipeHandlerTest.id("frozen_terminal"); }
            @Override public boolean supports(Recipe<?> recipe) { return true; }
            @Override public RecipeInspectionResult inspect(RecipeContext context, Recipe<?> recipe) {
                assertFalse(PlanningThreadContext.isBackgroundPlanningThread());
                inspections.incrementAndGet();
                return new RecipeInspectionResult(view, List.of());
            }
        },
                ModType.EXTERNAL_INTEGRATION, 1, recipe -> true);
        Recipe<?> recipe = mock(Recipe.class);
        when(recipe.getId()).thenReturn(view.recipeId());
        var server = mock(MinecraftServer.class);
        when(server.isSameThread()).thenReturn(true);
        try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
            lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
            assertSame(view, handler.recipeView(recipe, RegistryAccess.EMPTY));
            assertEquals(TerminalMode.ATTEMPTS, handler.terminalMode(recipe));
            var items = handler.getIngredients(recipe).stream()
                    .map(spec -> ScaledIngredientSpec.of(spec, 4L)).toList();
            var roots = handler.freezeTerminalInputs(recipe, handler.getScaledTerminalIngredients(recipe, items), 2);
            assertEquals(List.of(4L, 500L), roots.stream().map(ImmutableRecipeGraph.IngredientRef::count).toList());
            assertFalse(roots.get(0).recursive());
            assertEquals(ImmutableRecipeGraph.NbtMatchMode.EXACT, roots.get(1).nbtMatchMode());
            var itemVariant = roots.get(0).alternatives().get(0);
            var fluidVariant = roots.get(1).alternatives().get(0);
            assertTrue(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                    new ImmutableRecipeGraph(Map.of()), Map.of(itemVariant, 4, fluidVariant, 500), roots, 20)).feasible());
            assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(
                    new ImmutableRecipeGraph(Map.of()), Map.of(itemVariant, 4, fluidVariant, 499), roots, 20)).feasible());
            assertEquals(1, inspections.get());
            CraftPlanningRevision.bump();
            assertThrows(IllegalArgumentException.class, () -> PlanningThreadContext.runInBackground(
                    () -> handler.freezeTerminalInputs(recipe, items, 2)));
            assertEquals(1, inspections.get());
        }
    }

    @Test
    void declaredOutputsPreserveProbabilityAndQuantityRange() {
        IntegrationResourceKey input = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.ITEM,
                BuiltInRegistries.ITEM.getKey(Items.DIAMOND),
                new CompoundTag()
        );
        MaterialRequirement material = new MaterialRequirement(
                id("input"),
                new ItemIngredientView(
                        List.of(new ItemAlternative(input)),
                        ResourceMatchMode.ANY_IDENTITY
                ),
                1L,
                InputConsumption.consumed(),
                "ingredients",
                0,
                true
        );
        OutputDeclaration primary = output(
                "primary", Items.STICK, OutputAmount.exactly(1L),
                OutputProbability.guaranteed(), OutputKind.PRIMARY
        );
        OutputDeclaration secondary = output(
                "secondary", Items.APPLE, new OutputAmount(1L, 3L),
                OutputProbability.probabilistic(
                        0.25D, 4, "bonus"), OutputKind.SECONDARY
        );
        RecipeView view = new RecipeView(
                id("recipe"),
                id("process"),
                List.of(material),
                List.of(),
                List.of(primary, secondary),
                new RecipeFlags(
                        true, false, false, false,
                        false, true, false)
        );
        ExternalRecipeHandler handler = new ExternalRecipeHandler(
                new StubIntegration(view, new AtomicInteger()),
                ModType.EXTERNAL_INTEGRATION,
                1,
                recipe -> true
        );

        var outputs = handler.getDeclaredOutputs(
                mock(Recipe.class), RegistryAccess.EMPTY);

        assertEquals(2, outputs.size());
        assertEquals(0, outputs.get(1).minimumPerOperation());
        assertEquals(3, outputs.get(1).maximumPerOperation());
        assertEquals(0, outputs.get(1).expectedPerOperation());
        assertEquals(0.25D, outputs.get(1).probability().chance());
        // 概率副产物仍然保留，但不阻止必出主产物的递归投影。
        assertTrue(handler.hasRandomizedOutputs(mock(Recipe.class)));
        assertTrue(handler.supportsDeterministicProjection(mock(Recipe.class)));
        assertTrue(handler.requiresTargetedProduction(mock(Recipe.class),
                IntegrationResourceKey.item(new ItemStack(Items.APPLE))));
        assertTrue(handler.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.APPLE)));
        assertFalse(handler.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.STICK)));
        assertFalse(handler.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.DIAMOND)));
    }

    @Test
    void declaredFluidOutputsUseTheSameResourceContract() {
        IntegrationResourceKey water = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.FLUID,
                ForgeRegistries.FLUIDS.getKey(Fluids.WATER),
                new CompoundTag()
        );
        OutputDeclaration fluid = new OutputDeclaration(
                id("fluid"),
                "fluid",
                water,
                OutputAmount.exactly(750L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                false,
                null
        );
        RecipeView view = new RecipeView(
                id("fluid_recipe"),
                id("process"),
                List.of(),
                List.of(),
                List.of(fluid),
                new RecipeFlags(
                        true, false, true, false,
                        false, true, true)
        );
        ExternalRecipeHandler handler = new ExternalRecipeHandler(
                new StubIntegration(view, new AtomicInteger()),
                ModType.EXTERNAL_INTEGRATION,
                1,
                recipe -> true
        );

        var outputs = handler.getDeclaredOutputs(
                mock(Recipe.class), RegistryAccess.EMPTY);

        assertEquals(1, outputs.size());
        assertNull(outputs.get(0).material());
        assertEquals(water, outputs.get(0).resource());
        assertEquals(750, outputs.get(0).maximumPerOperation());
    }

    private static RecipeView view() {
        IntegrationResourceKey input = new IntegrationResourceKey(
                IntegrationResourceKey.ResourceKind.ITEM,
                BuiltInRegistries.ITEM.getKey(Items.DIAMOND),
                new CompoundTag()
        );
        MaterialRequirement material = new MaterialRequirement(
                id("input"),
                new ItemIngredientView(
                        List.of(new ItemAlternative(input)),
                        ResourceMatchMode.ANY_IDENTITY
                ),
                2L,
                InputConsumption.consumed(),
                "ingredients",
                0,
                true
        );
        OutputDeclaration output = new OutputDeclaration(
                id("output"),
                "output",
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.ITEM,
                        BuiltInRegistries.ITEM.getKey(Items.STICK),
                        new CompoundTag()
                ),
                OutputAmount.exactly(1L),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                false,
                null
        );
        return new RecipeView(
                id("recipe"),
                id("process"),
                List.of(material),
                List.of(),
                List.of(output),
                new RecipeFlags(
                        true, false, true, false,
                        false, true, true)
        );
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }

    private static OutputDeclaration output(
            String port,
            Item item,
            OutputAmount amount,
            OutputProbability probability,
            OutputKind kind
    ) {
        return new OutputDeclaration(
                id(port),
                "output",
                new IntegrationResourceKey(
                        IntegrationResourceKey.ResourceKind.ITEM,
                        BuiltInRegistries.ITEM.getKey(item),
                        new CompoundTag()
                ),
                amount,
                kind,
                probability,
                false,
                false,
                null
        );
    }

    private record StubIntegration(
            RecipeView view,
            AtomicInteger inspections
    ) implements RecipeIntegration<Recipe<?>> {
        @Override
        public RecipeProjectionThread projectionThread() {
            return RecipeProjectionThread.BACKGROUND_SAFE;
        }

        @Override
        public ResourceLocation id() {
            return new ResourceLocation("test", "integration");
        }

        @Override
        public boolean supports(Recipe<?> recipe) {
            return true;
        }

        @Override
        public RecipeInspectionResult inspect(
                RecipeContext context,
                Recipe<?> recipe
        ) {
            inspections.incrementAndGet();
            return new RecipeInspectionResult(view, List.of());
        }
    }
}
