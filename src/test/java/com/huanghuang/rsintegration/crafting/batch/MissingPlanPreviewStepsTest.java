package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.MissingPlanPreviewSteps;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.registries.ForgeRegistries;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MissingPlanPreviewStepsTest extends BootstrapTest {
    @Test
    void missingPreviewSurvivesTheWireAndBuildsANonExecutableDependencyTree() {
        var gold = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
        var compass = new MaterialRef(ResourceLocation.parse("minecraft:compass"), "");
        var redstone = new MaterialRef(ResourceLocation.parse("minecraft:redstone"), "");
        var coal = new MaterialRef(ResourceLocation.parse("minecraft:coal"), "");
        var assemble = new RecipeNode(id("preview_assemble"), compass, 2,
                List.of(new IngredientRef(List.of(gold), 1), new IngredientRef(List.of(coal), 1)));
        var graph = new ImmutableRecipeGraph(Map.of(compass, List.of(assemble)));
        var result = PureRecipePlanner.resolve(graph, Map.of(redstone, 1L, coal, 1L),
                List.of(new IngredientRef(List.of(compass), 1), new IngredientRef(List.of(redstone), 1)), 64);

        var draft = PlanGraphProjection.fromPureDraft(result, graph);
        assertNotNull(draft);
        assertEquals(1, draft.nodes().size());
        assertEquals(2, draft.nodes().get(0).primaryOutput().getCount());
        assertEquals(1, draft.unresolved().size());
        assertEquals(1, draft.roots().get(0).allocations().size());
        assertEquals(1, draft.edges().size());
        assertThrows(IllegalArgumentException.class, () -> PurePlanGraphAdapter.toOutputGraph(result, Map.of()));

        var target = new ItemStack(Items.DIAMOND);
        var terminal = new PlanStep(id("preview_target"), target, 1, List.of());
        var response = new PlanResponse(false, "", target, List.of(terminal), Map.of(), List.of("gold_ingot"),
                terminal.recipeId().toString(), null, null, 0, 0, 0, List.of(), 1, null, null, null,
                0L, false, false, false, null, Set.of(), Map.of(), null, draft, false, List.of(), Map.of(),
                null, List.of(), PlanOutcome.MISSING_INPUTS, List.of());
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 1)).plan();
        assertFalse(decoded.success());
        assertFalse(decoded.canConfirmExecution());
        assertEquals(PlanOutcome.MISSING_INPUTS, decoded.outcome());
        assertEquals(1, decoded.standaloneSteps().size());
        assertEquals(2, decoded.steps().size());
        var tree = PlanTreeModel.from(decoded);
        var producer = tree.findByKey(IngredientKey.of(new ItemStack(Items.COMPASS)));
        var shortage = tree.findByKey(IngredientKey.of(new ItemStack(Items.GOLD_INGOT)));
        assertNotNull(producer);
        assertNotNull(shortage);
        assertTrue(producer.children.contains(shortage));
        assertEquals(1L, shortage.unresolved);
    }

    @Test
    void keepsThePlannedUnbreakableStateForThePhysicalSmithingDelegate() {
        MaterialRef output = new MaterialRef(new ResourceLocation("minecraft:stone_sword"), "");
        MaterialRef demanded = new MaterialRef(output.itemId(), "{Unbreakable:1}");
        RecipeNode recipe = new RecipeNode(id("smithing"), output, 1, List.of(), "smithing",
                new ResourceLocation("minecraft:smithing"));
        var result = new PureRecipePlanner.Result(true,
                List.of(new PureRecipePlanner.PlannedStep(recipe.recipeId(), 1, demanded)), List.of(), Map.of());

        var steps = MissingPlanPreviewSteps.project(result,
                new ImmutableRecipeGraph(Map.of(output, List.of(recipe))));

        org.junit.jupiter.api.Assertions.assertNotNull(steps.get(0).syntheticOutput());
        org.junit.jupiter.api.Assertions.assertTrue(steps.get(0).syntheticOutput().getTag()
                .getBoolean("Unbreakable"));
        org.junit.jupiter.api.Assertions.assertNull(steps.get(0).syntheticInput());
    }
    @Test
    void preservesTypedIntermediateExecutionRoute() {
        MaterialRef cost = material("cost");
        MaterialRef output = material("output");
        ResourceLocation recipeId = id("typed_intermediate");
        ResourceLocation recipeTypeId = id("typed_recipe_type");
        RecipeNode typed = new RecipeNode(recipeId, output, 1,
                List.of(new IngredientRef(List.of(cost), 1)),
                ModType.FARMINGFORBLOCKHEADS_MARKET.id(), recipeTypeId);
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(output, List.of(typed)));
        PureRecipePlanner.Result plan = new PureRecipePlanner.Result(true,
                List.of(new PureRecipePlanner.PlannedStep(recipeId, 3)), List.of(), Map.of());

        var steps = MissingPlanPreviewSteps.project(plan, graph);

        assertEquals(1, steps.size());
        assertEquals(ModType.FARMINGFORBLOCKHEADS_MARKET, steps.get(0).modType());
        assertEquals(recipeTypeId, steps.get(0).recipeTypeId());
        assertEquals(3, steps.get(0).executions());
    }

    @Test
    void findsPlannedRecipeByOutputWhenByIdIndexIsIncomplete() {
        MaterialRef output = material("indexed_after_binding");
        ResourceLocation recipeId = id("indexed_after_binding_recipe");
        RecipeNode recipe = new RecipeNode(recipeId, output, 2, List.of());
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(output, List.of(recipe)), Map.of());
        PureRecipePlanner.Result plan = new PureRecipePlanner.Result(true,
                List.of(new PureRecipePlanner.PlannedStep(recipeId, 6)),
                List.of(), Map.of());

        var steps = MissingPlanPreviewSteps.project(plan, graph);

        assertEquals(1, steps.size());
        assertEquals(6, steps.get(0).executions());
    }

    @Test
    void splitsLongPlannedBatchesIntoWireSizedExecutionSegments() {
        MaterialRef output = material("large_batch_output");
        ResourceLocation recipeId = id("large_batch_recipe");
        RecipeNode recipe = new RecipeNode(recipeId, output, 1, List.of());
        long batches = (long) Integer.MAX_VALUE + 5L;
        PureRecipePlanner.Result plan = new PureRecipePlanner.Result(
                true, List.of(new PureRecipePlanner.PlannedStep(recipeId, batches)),
                List.of(), Map.of());

        var steps = MissingPlanPreviewSteps.project(plan,
                new ImmutableRecipeGraph(Map.of(output, List.of(recipe))));

        assertEquals(2, steps.size());
        assertEquals(Integer.MAX_VALUE, steps.get(0).executions());
        assertEquals(5, steps.get(1).executions());
    }

    @Test
    void fluidOutputKeepsItsResourceTargetInsteadOfAnEmptyItem() {
        MaterialRef water = MaterialRef.fluid(
                new ResourceLocation("minecraft", "water"));
        ResourceLocation recipeId = id("fluid_recipe");
        RecipeNode recipe = new RecipeNode(
                recipeId, water, 250L, List.of());
        PureRecipePlanner.Result plan =
                new PureRecipePlanner.Result(
                        true,
                        List.of(new PureRecipePlanner.PlannedStep(
                                recipeId, 3L)),
                        List.of(),
                        Map.of()
                );

        var steps = MissingPlanPreviewSteps.project(
                plan,
                new ImmutableRecipeGraph(
                        Map.of(water, List.of(recipe)))
        );

        assertEquals(1, steps.size());
        assertNull(steps.get(0).syntheticOutput());
        assertEquals(
                IntegrationResourceKey.ResourceKind.FLUID,
                steps.get(0).productionTarget()
                        .resource().kind());
        assertEquals(
                Fluids.WATER,
                ForgeRegistries.FLUIDS
                        .getValue(steps.get(0).productionTarget()
                                .resource().id()));
        assertEquals(750L, steps.get(0).productionTarget()
                .quantity());
    }

    private static MaterialRef material(String path) {
        return new MaterialRef(id(path), "");
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }
}
