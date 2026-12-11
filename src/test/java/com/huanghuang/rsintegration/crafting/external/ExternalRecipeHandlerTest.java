package com.huanghuang.rsintegration.crafting.external;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.ResourceMatchMode;
import com.huanghuang.rsintegration.api.recipe.*;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExternalRecipeHandlerTest extends BootstrapTest {
    private static IntegrationResourceKey itemKey(Item i) { return new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.ITEM, BuiltInRegistries.ITEM.getKey(i), new CompoundTag()); }
    private static OutputDeclaration out(String port, Item item, OutputAmount amt, OutputProbability prob, OutputKind kind) {
        return new OutputDeclaration(id(port), "output", itemKey(item), amt, kind, prob, false, false, null);
    }
    private static RecipeView baseView() {
        var mat = new MaterialRequirement(id("input"), new ItemIngredientView(List.of(new ItemAlternative(itemKey(Items.DIAMOND))), ResourceMatchMode.ANY_IDENTITY), 2, InputConsumption.consumed(), "ingredients", 0, true);
        return new RecipeView(id("recipe"), id("process"), List.of(mat), List.of(), List.of(out("output", Items.STICK, OutputAmount.exactly(1), OutputProbability.guaranteed(), OutputKind.PRIMARY)), new RecipeFlags(true, false, true, false, false, true, true));
    }
    private static Recipe<?> mockRecipe(ResourceLocation rid) { Recipe<?> r = mock(Recipe.class); when(r.getId()).thenReturn(rid); return r; }
    private static RecipeIntegration<Recipe<?>> mainThreadIntegration(String name, RecipeView v, AtomicInteger insp, Runnable extra) {
        return new RecipeIntegration<>() {
            @Override public ResourceLocation id() { return com.huanghuang.rsintegration.testutil.RsiTestKit.id(name); }
            @Override public boolean supports(Recipe<?> r) { return true; }
            @Override public RecipeInspectionResult inspect(RecipeContext c, Recipe<?> r) {
                assertFalse(PlanningThreadContext.isBackgroundPlanningThread()); insp.incrementAndGet();
                if (extra != null) extra.run(); return new RecipeInspectionResult(v, List.of());
            }
        };
    }

    @Test void handlerUsesClaimPriorityAndCachesProjectionPerRevision() {
        var insp = new AtomicInteger(); var h = new ExternalRecipeHandler(new StubIntegration(baseView(), insp), ModType.EXTERNAL_INTEGRATION, 37, r -> true);
        Recipe<?> r = mock(Recipe.class);
        assertEquals(37, h.claimPriority()); assertTrue(h.canHandle(r));
        assertSame(ModType.EXTERNAL_INTEGRATION, ModType.fromBlockKey(ModType.EXTERNAL_INTEGRATION.id() + "||block.example.machine"));
        assertEquals(1, h.getIngredients(r).size()); assertEquals(2, h.getIngredients(r).get(0).count()); assertEquals(1, insp.get());
        assertEquals(Items.STICK, h.getResultItem(r, RegistryAccess.EMPTY).getItem()); assertEquals(1, insp.get());
    }

    @Test void serverMainProjectionCanBeSearchedWithoutInspectingOrClaimingOnWorkers() {
        var srv = mock(MinecraftServer.class); when(srv.isSameThread()).thenReturn(true);
        var insp = new AtomicInteger(); var claims = new AtomicInteger(); var bump = new AtomicBoolean(); var v = baseView();
        var h = new ExternalRecipeHandler(mainThreadIntegration("server_main", v, insp, () -> { assertTrue(srv.isSameThread()); if (bump.get()) CraftPlanningRevision.bump(); }),
                ModType.EXTERNAL_INTEGRATION, 1, r -> { claims.incrementAndGet(); return true; });
        var r = mockRecipe(v.recipeId());
        try (var lc = mockStatic(ServerLifecycleHooks.class)) {
            lc.when(ServerLifecycleHooks::getCurrentServer).thenReturn(srv);
            assertNull(PlanningThreadContext.runInBackground(() -> h.recipeView(r)));
            assertFalse(PlanningThreadContext.runInBackground(() -> h.canHandle(r)));
            assertFalse(PlanningThreadContext.runInBackground(() -> h.isAvailableForPlanning(r, null)));
            when(srv.isSameThread()).thenReturn(false); assertNull(h.recipeView(r));
            assertEquals(0, insp.get()); assertEquals(0, claims.get());
            when(srv.isSameThread()).thenReturn(true); assertTrue(h.canHandle(r)); assertSame(v, h.recipeView(r, RegistryAccess.EMPTY));
            assertTrue(h.requiresFrozenPlanningRoot(r));
            var n = h.projectImmutableRecipes(r).get(0); var g = new ImmutableRecipeGraph(Map.of(n.output(), List.of(n)));
            assertTrue(h.supportsBackgroundPlanning(r)); assertSame(v, PlanningThreadContext.runInBackground(() -> h.recipeView(r)));
            assertTrue(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(g, Map.of(n.inputs().get(0).alternatives().get(0), 2), List.of(new ImmutableRecipeGraph.IngredientRef(List.of(n.output()), 1)), 20)).feasible());
            assertEquals(1, insp.get()); assertEquals(1, claims.get());
            CraftPlanningRevision.bump(); assertNull(PlanningThreadContext.runInBackground(() -> h.recipeView(r)));
            bump.set(true); assertNull(h.recipeView(r, RegistryAccess.EMPTY)); assertNull(PlanningThreadContext.runInBackground(() -> h.recipeView(r)));
            bump.set(false); assertSame(v, h.recipeView(r, RegistryAccess.EMPTY)); assertEquals(List.of(n), h.projectImmutableRecipes(r)); assertEquals(3, insp.get());
        }
    }

    @Test void freezesNonRecursiveMaterialAndIndependentGuaranteedTarget() {
        var p = baseView(); var in = p.materials().get(0);
        var direct = new MaterialRequirement(in.entryId(), in.ingredient(), in.amount(), in.consumption(), in.inputGroup(), in.inputSlot(), false);
        var bonus = new OutputDeclaration(id("bonus"), "output", IntegrationResourceKey.item(new ItemStack(Items.APPLE)), OutputAmount.exactly(3), OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
        var v = new RecipeView(p.recipeId(), id("process"), List.of(direct), List.of(), List.of(p.outputs().get(0), bonus), new RecipeFlags(true, true, true, false, false, true, true));
        var insp = new AtomicInteger(); var srv = mock(MinecraftServer.class); when(srv.isSameThread()).thenReturn(true);
        var h = new ExternalRecipeHandler(mainThreadIntegration("frozen_bonus", v, insp, null), ModType.EXTERNAL_INTEGRATION, 1, r -> true);
        var r = mockRecipe(v.recipeId());
        try (var lc = mockStatic(ServerLifecycleHooks.class)) {
            lc.when(ServerLifecycleHooks::getCurrentServer).thenReturn(srv);
            assertSame(v, h.recipeView(r, RegistryAccess.EMPTY)); assertTrue(h.requiresFrozenPlanningRoot(r));
            var nodes = h.projectImmutableRecipes(r); var sel = nodes.stream().filter(n -> n.outputCount() == 3L).findFirst().orElseThrow();
            var req = sel.inputs().get(0); assertFalse(req.recursive());
            var sup = new ImmutableRecipeGraph.RecipeNode(id("supply"), req.alternatives().get(0), 2L, List.of(new ImmutableRecipeGraph.IngredientRef(List.of(nodes.get(0).output()), 1)));
            var g = new ImmutableRecipeGraph(Map.of(sel.output(), List.of(sel), sup.output(), List.of(sup)));
            var dem = List.of(new ImmutableRecipeGraph.IngredientRef(List.of(sel.output()), 3L));
            assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(g, Map.of(nodes.get(0).output(), 1), dem, 20)).feasible());
            assertTrue(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(g, Map.of(sup.output(), 2), dem, 20)).feasible());
            assertEquals(1, insp.get());
        }
    }

    @Test void serverMainCannotPromiseUnobservedOutputIdentityOrProbability() {
        var base = baseView();
        ItemStack disp = new ItemStack(Items.STICK); disp.getOrCreateTag().putString("variant", "display");
        ItemStack req = new ItemStack(Items.STICK); req.getOrCreateTag().putString("variant", "requested");
        var strict = new ImmutableRecipeGraph.IngredientRef(List.of(ImmutableRecipeGraphProjector.material(req, true)), 1, ImmutableRecipeGraph.NbtMatchMode.EXACT, DemandRole.CONSUMED);
        var srv = mock(MinecraftServer.class); when(srv.isSameThread()).thenReturn(true);
        try (var lc = mockStatic(ServerLifecycleHooks.class)) {
            lc.when(ServerLifecycleHooks::getCurrentServer).thenReturn(srv);
            for (boolean dyn : List.of(false, true)) {
                var o = new OutputDeclaration(id("unstable"), "output", IntegrationResourceKey.item(disp), OutputAmount.exactly(1), OutputKind.PRIMARY, dyn ? OutputProbability.guaranteed() : OutputProbability.probabilistic(0.5D, 2, "bonus"), dyn, true, null);
                var b = new OutputDeclaration(id("certain_bonus"), "output", IntegrationResourceKey.item(new ItemStack(Items.APPLE)), OutputAmount.exactly(3), OutputKind.SECONDARY, OutputProbability.guaranteed(), false, true, null);
                var v = new RecipeView(base.recipeId(), base.processId(), base.materials(), base.fluids(), List.of(o, b), new RecipeFlags(true, true, dyn, dyn, false, true, true));
                var insp = new AtomicInteger(); var h = new ExternalRecipeHandler(mainThreadIntegration("unstable_output", v, insp, null), ModType.EXTERNAL_INTEGRATION, 1, r -> true);
                var r = mockRecipe(v.recipeId()); assertSame(v, h.recipeView(r, RegistryAccess.EMPTY));
                var proj = h.projectImmutableRecipes(r);
                var g = new ImmutableRecipeGraph(proj.stream().collect(Collectors.groupingBy(ImmutableRecipeGraph.RecipeNode::output)));
                assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(g, Map.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.DIAMOND), true), 2), List.of(strict), 20)).feasible());
                assertEquals(1, insp.get()); assertFalse(h.requiresFrozenPlanningRoot(r)); assertTrue(h.requiresFrozenPlanningRoot(r, new ItemStack(Items.APPLE)));
                assertTrue(proj.stream().anyMatch(n -> n.outputCount() == 3L && n.output().equals(ImmutableRecipeGraphProjector.material(new ItemStack(Items.APPLE), true))));
                assertEquals(dyn ? TerminalMode.ATTEMPTS : TerminalMode.ACTUAL_OUTPUT, h.terminalMode(r));
            }
        }
    }

    @Test void frozenTerminalRetainsNonRecursiveItemAndExactFluidAndDoesNotReadThirdPartyInBackground() {
        var base = baseView(); var item = base.materials().get(0);
        var direct = new MaterialRequirement(item.entryId(), item.ingredient(), item.amount(), item.consumption(), item.inputGroup(), item.inputSlot(), false);
        CompoundTag tag = new CompoundTag(); tag.putString("grade", "pure");
        var water = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.FLUID, ResourceLocation.parse("minecraft:water"), tag);
        var fl = new FluidRequirement(id("water_port"), new FluidIngredientView(List.of(water), ResourceMatchMode.EXACT_IDENTITY), 250, InputConsumption.consumed(), "fluid", 0, true);
        var o = new OutputDeclaration(id("roll"), "output", base.outputs().get(0).resource(), OutputAmount.exactly(1), OutputKind.PRIMARY, OutputProbability.probabilistic(0.5D, 3, "roll"), false, false, null);
        var v = new RecipeView(base.recipeId(), base.processId(), List.of(direct), List.of(fl), List.of(o), new RecipeFlags(true, false, false, false, false, true, true));
        var insp = new AtomicInteger(); var h = new ExternalRecipeHandler(mainThreadIntegration("frozen_terminal", v, insp, null), ModType.EXTERNAL_INTEGRATION, 1, r -> true);
        var r = mockRecipe(v.recipeId()); var srv = mock(MinecraftServer.class); when(srv.isSameThread()).thenReturn(true);
        try (var lc = mockStatic(ServerLifecycleHooks.class)) {
            lc.when(ServerLifecycleHooks::getCurrentServer).thenReturn(srv);
            assertSame(v, h.recipeView(r, RegistryAccess.EMPTY)); assertEquals(TerminalMode.ATTEMPTS, h.terminalMode(r));
            var items = h.getIngredients(r).stream().map(s -> ScaledIngredientSpec.of(s, 4L)).toList();
            var roots = h.freezeTerminalInputs(r, h.getScaledTerminalIngredients(r, items), 2);
            assertEquals(List.of(4L, 500L), roots.stream().map(ImmutableRecipeGraph.IngredientRef::count).toList());
            assertFalse(roots.get(0).recursive()); assertEquals(ImmutableRecipeGraph.NbtMatchMode.EXACT, roots.get(1).nbtMatchMode());
            var iv = roots.get(0).alternatives().get(0); var fv = roots.get(1).alternatives().get(0);
            assertTrue(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()), Map.of(iv, 4, fv, 500), roots, 20)).feasible());
            assertFalse(PlanningThreadContext.runInBackground(() -> PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()), Map.of(iv, 4, fv, 499), roots, 20)).feasible());
            assertEquals(1, insp.get()); CraftPlanningRevision.bump();
            assertThrows(IllegalArgumentException.class, () -> PlanningThreadContext.runInBackground(() -> h.freezeTerminalInputs(r, items, 2)));
            assertEquals(1, insp.get());
        }
    }

    @Test void declaredOutputsPreserveProbabilityAndQuantityRange() {
        var m = new MaterialRequirement(id("input"), new ItemIngredientView(List.of(new ItemAlternative(itemKey(Items.DIAMOND))), ResourceMatchMode.ANY_IDENTITY), 1, InputConsumption.consumed(), "ingredients", 0, true);
        var v = new RecipeView(id("recipe"), id("process"), List.of(m), List.of(), List.of(
                out("primary", Items.STICK, OutputAmount.exactly(1), OutputProbability.guaranteed(), OutputKind.PRIMARY),
                out("secondary", Items.APPLE, new OutputAmount(1, 3), OutputProbability.probabilistic(0.25D, 4, "bonus"), OutputKind.SECONDARY)),
                new RecipeFlags(true, false, false, false, false, true, false));
        var h = new ExternalRecipeHandler(new StubIntegration(v, new AtomicInteger()), ModType.EXTERNAL_INTEGRATION, 1, r -> true);
        var outs = h.getDeclaredOutputs(mock(Recipe.class), RegistryAccess.EMPTY);
        assertEquals(2, outs.size()); assertEquals(0, outs.get(1).minimumPerOperation()); assertEquals(3, outs.get(1).maximumPerOperation());
        assertEquals(0, outs.get(1).expectedPerOperation()); assertEquals(0.25D, outs.get(1).probability().chance());
        assertTrue(h.hasRandomizedOutputs(mock(Recipe.class))); assertTrue(h.supportsDeterministicProjection(mock(Recipe.class)));
        assertTrue(h.requiresTargetedProduction(mock(Recipe.class), IntegrationResourceKey.item(new ItemStack(Items.APPLE))));
        assertTrue(h.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.APPLE)));
        assertFalse(h.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.STICK)));
        assertFalse(h.requiresTargetedProduction(mock(Recipe.class), new ItemStack(Items.DIAMOND)));
    }

    @Test void declaredFluidOutputsUseTheSameResourceContract() {
        var water = new IntegrationResourceKey(IntegrationResourceKey.ResourceKind.FLUID, ForgeRegistries.FLUIDS.getKey(Fluids.WATER), new CompoundTag());
        var v = new RecipeView(id("fluid_recipe"), id("process"), List.of(), List.of(),
                List.of(new OutputDeclaration(id("fluid"), "fluid", water, OutputAmount.exactly(750), OutputKind.PRIMARY, OutputProbability.guaranteed(), false, false, null)),
                new RecipeFlags(true, false, true, false, false, true, true));
        var outs = new ExternalRecipeHandler(new StubIntegration(v, new AtomicInteger()), ModType.EXTERNAL_INTEGRATION, 1, r -> true).getDeclaredOutputs(mock(Recipe.class), RegistryAccess.EMPTY);
        assertEquals(1, outs.size()); assertNull(outs.get(0).material()); assertEquals(water, outs.get(0).resource()); assertEquals(750, outs.get(0).maximumPerOperation());
    }

    private record StubIntegration(RecipeView view, AtomicInteger inspections) implements RecipeIntegration<Recipe<?>> {
        @Override public RecipeProjectionThread projectionThread() { return RecipeProjectionThread.BACKGROUND_SAFE; }
        @Override public ResourceLocation id() { return com.huanghuang.rsintegration.testutil.RsiTestKit.id("integration"); }
        @Override public boolean supports(Recipe<?> r) { return true; }
        @Override public RecipeInspectionResult inspect(RecipeContext c, Recipe<?> r) { inspections.incrementAndGet(); return new RecipeInspectionResult(view, List.of()); }
    }
}
