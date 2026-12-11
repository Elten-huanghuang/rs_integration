package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.graph.DagScheduler;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.MaterialAllocation;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.farmersdelight.CuttingBoardRecipeHandler;

import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.IntegrationResourceKey.ResourceKind;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraphCompactor;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.plan.client.MissingMaterialBookmarkList;
import com.huanghuang.rsintegration.crafting.plan.PlanMaterialBill;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.FlowEvent;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.MaterialFlow;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.MaterialUse;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.PlannedStep;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.Production;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class PurePlanGraphAdapterTest extends BootstrapTest {
    @ParameterizedTest
    @ValueSource(ints = {0, 10})
    void recursiveShortageSurvivesLegacyMaterialNetting(int netDemand) {
        var iron = new ItemStack(Items.IRON_INGOT);
        var ironKey = IngredientKey.of(iron);
        var smelt = recipe("smelt", iron, 1, demand(Items.RAW_IRON, 1));
        var result = PureRecipePlanner.resolve(graph(smelt), Map.of(),
                List.of(demand(Items.IRON_INGOT, 10)), 20);
        assertEquals(List.of(demand(Items.IRON_INGOT, 10)), result.missing());
        assertNotNull(result.previewTrace());

        var target = new ItemStack(Items.DIAMOND);
        List<PlanStep> steps = new ArrayList<>(List.of(new PlanStep(id("terminal"), target, 1,
                List.of(iron.copyWithCount(10)))));
        PurePlanGraphAdapter.attachPreviewTrace(steps, result.previewTrace(), Map.of(), 0);
        var bill = PlanMaterialSummary.summarize(Map.of(Items.IRON_INGOT, netDemand), Map.of(),
                Map.of(), Map.of(), target, steps, 1, null, true,
                PurePlanGraphAdapter.previewShortages(result, Map.of()));
        var response = new PlanResponse(false, "", target, steps, bill.materials(),
                List.of("minecraft:iron_ingot"), "test:terminal");
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 42)).plan();
        assertFalse(decoded.canConfirmExecution());
        assertEquals(new PlanResponse.Availability(10, 0, 10), decoded.materials().get(ironKey));
        assertEquals(10, MissingMaterialBookmarkList.textEntries(decoded).get(0).missingCount());
        assertEquals(10, PlanTreeModel.from(decoded).findByKey(ironKey).missingCount);
    }

    @Test
    void partialStockIsNotDeductedTwiceFromATracedDraftGap() {
        var iron = new ItemStack(Items.IRON_INGOT);
        var ironKey = IngredientKey.of(iron);
        var available = Map.of(StackKey.of(iron, true), 4L);
        var smelt = recipe("smelt", iron, 1, demand(Items.RAW_IRON, 1));
        var result = PureRecipePlanner.resolve(graph(smelt),
                ImmutableRecipeGraphProjector.projectAvailability(available),
                List.of(demand(Items.IRON_INGOT, 10)), 20);
        var gaps = PurePlanGraphAdapter.previewShortages(result, available);
        assertNotNull(result.previewTrace());
        assertEquals(Map.of(ironKey, 6L), gaps);

        var target = new ItemStack(Items.DIAMOND);
        var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.IRON_INGOT, 4L),
                available, target, List.of(), 1, null, true, gaps);
        var draft = new PlanResponse(false, "", target, List.of(), bill.materials(), List.of(),
                "test:terminal", List.of(), 1, PlanOutcome.BUDGET_EXHAUSTED, List.of());
        assertEquals(gaps, PlanMaterialBill.draftGaps(draft));
        assertFalse(draft.canConfirmExecution());
        assertTrue(MissingMaterialBookmarkList.textEntries(draft).isEmpty());
    }

    @Test
    void searchLimitKeepsVerifiedBranchesVisibleWithoutInventingMissingMaterials() {
        var raw = new ItemStack(Items.RAW_IRON);
        var log = new ItemStack(Items.OAK_LOG);
        var ready = new ItemStack(Items.IRON_INGOT);
        var unfinished = new ItemStack(Items.STICK);
        var target = new ItemStack(Items.DIAMOND);
        var smelt = recipe("draft_smelt", ready, 1, demand(Items.RAW_IRON, 1));
        var cut = recipe("draft_cut", unfinished, 1, demand(Items.OAK_LOG, 1), demand(Items.PAPER, 1));
        var availability = Map.of(StackKey.of(raw, true), 1L, StackKey.of(log, true), 1L,
                StackKey.of(new ItemStack(Items.PAPER), true), 1L);
        var roots = List.of(demand(Items.IRON_INGOT, 1), demand(Items.STICK, 1));
        var result = PureRecipePlanner.resolve(graph(smelt, cut),
                ImmutableRecipeGraphProjector.projectAvailability(availability), roots, 20, 5, 0);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status());
        assertNull(result.materialFlow());
        var draft = PurePlanGraphAdapter.toDraftInputGraph(result, availability);
        assertNotNull(draft);
        var view = PlanGraphProjection.fromBoundedSearch(draft);
        assertEquals(1, view.nodes().size());
        assertEquals(smelt.recipeId(), view.nodes().get(0).recipeId());
        assertTrue(view.roots().get(1).pending());
        var response = PlanResponse.incomplete(id("terminal"), target, 1, null, null, null, null,
                null, view, availability, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 42)).plan();
        assertEquals(PlanOutcome.BUDGET_EXHAUSTED, decoded.outcome());
        assertFalse(decoded.canConfirmExecution());
        assertTrue(PlanMaterialBill.draftGaps(decoded).isEmpty());
        assertEquals(Map.of(IngredientKey.of(unfinished), 1L), PlanMaterialBill.pendingRoots(decoded));
        assertEquals(Set.of(IngredientKey.of(raw)), decoded.materials().keySet());
        var tree = PlanTreeModel.from(decoded);
        assertNotNull(tree.findByKey(IngredientKey.of(raw)));
        assertTrue(tree.findByKey(IngredientKey.of(unfinished)).pendingRoot);
    }

    @Test
    void completedIntermediateStillRendersWhenNoRootHasBeenAllocated() {
        var raw = new ItemStack(Items.RAW_IRON);
        var ready = new ItemStack(Items.IRON_INGOT);
        var target = new ItemStack(Items.DIAMOND);
        var smelt = recipe("draft_intermediate", ready, 1, demand(Items.RAW_IRON, 1));
        var availability = Map.of(StackKey.of(raw, true), 1L);
        var flow = new MaterialFlow(List.of(demand(Items.STICK, 1), demand(Items.PAPER, 1)),
                List.of(new MaterialUse(0, 0, demand(Items.RAW_IRON, 1), Map.of(material(raw), 1L)),
                        new Production(0, smelt, 1, material(ready), null)));
        var result = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.UNKNOWN, List.of(), List.of(),
                Map.of(), List.of(), PureRecipePlanner.Status.SEARCH_LIMIT, 6, 0, 0,
                PureRecipePlanner.FailureReason.NONE, null, null, null, flow);
        var view = PlanGraphProjection.fromBoundedSearch(PurePlanGraphAdapter.toDraftInputGraph(result, availability));
        assertTrue(view.roots().stream().allMatch(root -> root.pending()));
        var response = PlanResponse.incomplete(id("terminal"), target, 1, null, null, null, null,
                null, view, availability, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
        var tree = PlanTreeModel.from(response);
        assertNotNull(tree.findByKey(IngredientKey.of(ready)));
        assertNotNull(tree.findByKey(IngredientKey.of(raw)));
        assertTrue(PlanMaterialBill.draftGaps(response).isEmpty());
        assertFalse(response.canConfirmExecution());
    }

    @Test
    void missingPreviewKeepsTheActualVariantAndSharedSurplusThroughThePacket() {
        var gem = new ItemStack(Items.DIAMOND);
        gem.getOrCreateTag().putString("variant", "blue");
        var raw = new ItemStack(Items.IRON_INGOT);
        var gemRecipe = recipe("two_gems", gem, 2, demand(Items.IRON_INGOT, 1));
        var oneGem = new IngredientRef(List.of(material(gem)), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED);
        var left = recipe("left", new ItemStack(Items.STICK), 1, oneGem);
        var right = recipe("right", new ItemStack(Items.PAPER), 1, oneGem);
        var result = PureRecipePlanner.resolve(graph(gemRecipe, left, right), Map.of(),
                List.of(demand(Items.STICK, 1), demand(Items.PAPER, 1)), 20);
        assertFalse(result.feasible());
        assertNull(result.materialFlow());
        var trace = result.previewTrace();
        assertNotNull(trace);
        assertNull(result.withOutputTarget().previewTrace().roots(), "产物目标不是目标配方的输入");
        List<PlanStep> cards = new ArrayList<>();
        Map<Integer, Integer> indices = new LinkedHashMap<>();
        var outputs = Map.of(gemRecipe.recipeId(), gem, left.recipeId(), new ItemStack(Items.STICK),
                right.recipeId(), new ItemStack(Items.PAPER));
        for (var step : result.steps()) {
            indices.put(cards.size(), cards.size());
            cards.add(new PlanStep(step.recipeId(), outputs.get(step.recipeId()), step.batches(), List.of()));
        }
        var target = new ItemStack(Items.BOOK);
        int terminal = cards.size();
        cards.add(new PlanStep(id("terminal"), target, 1, List.of()));
        PurePlanGraphAdapter.attachPreviewTrace(cards, trace, indices, terminal);
        var response = new PlanResponse(false, "", target, cards, Map.of(), List.of(), "test:terminal", List.of(),
                1, PlanOutcome.MISSING_INPUTS, List.of());
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 42)).plan();
        assertNull(decoded.graph());
        assertEquals(PlanOutcome.MISSING_INPUTS, decoded.outcome());
        var roots = PlanTreeModel.from(decoded).root.children;
        assertEquals(2, roots.size());
        var first = roots.get(0).children.get(0);
        var shared = roots.get(1).children.get(0);
        assertTrue(ItemStack.isSameItemSameTags(gem, first.displayStack));
        assertEquals(gemRecipe.recipeId(), first.step.recipeId());
        assertSame(first.step, shared.step);
        assertTrue(shared.referenceOnly);
        assertTrue(ItemStack.isSameItemSameTags(raw, first.children.get(0).displayStack));
        assertNull(first.children.get(0).step);

        indices.remove(0);
        PurePlanGraphAdapter.attachPreviewTrace(cards, trace, indices, terminal);
        assertEquals(-1, cards.get(1).traceInputs().get(0).producer());
    }

    @Test
    void craftedAuxiliaryAndRouteSpecificInputsShareOneExecutionProducer() {
        RecipeNode fuel = recipe("fuel", new ItemStack(Items.COAL), 16, demand(Items.OAK_LOG, 1));
        RecipeNode upstream = recipe("upstream", new ItemStack(Items.OAK_PLANKS), 2, demand(Items.IRON_INGOT, 1));
        RecipeNode first = recipe("first", new ItemStack(Items.DIAMOND), 1,
                demand(Items.COAL, 1), demand(Items.OAK_PLANKS, 1));
        RecipeNode second = recipe("second", new ItemStack(Items.DIAMOND), 1,
                demand(Items.COAL, 1), demand(Items.EMERALD, 1));
        RecipeNode left = recipe("left", new ItemStack(Items.STICK), 1, demand(Items.DIAMOND, 1));
        RecipeNode right = recipe("right", new ItemStack(Items.PAPER), 1, demand(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.OAK_LOG), 1L, key(Items.IRON_INGOT), 1L);
        var result = plan(graph(fuel, upstream, first, second, left, right), stock,
                List.of(demand(Items.STICK, 1), demand(Items.PAPER, 1)));
        assertEquals(5, result.steps().size());
        assertEquals(Map.of(material(Items.COAL), 14L), result.remaining());
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.STICK, 1), spec(Items.PAPER, 1)));
        CraftPlanValidator.validate(replayed);
        assertEquals(5, replayed.nodes().size());
        var producer = replayed.nodes().stream().filter(node -> node.recipeId().equals(fuel.recipeId())).findFirst().orElseThrow();
        assertEquals(16L, producer.outputs().get(0).quantity());
        assertEquals(2L, replayed.allocations().stream().filter(allocation -> allocation.source().equals(
                        new MaterialSource.ProducerOutput(producer.outputs().get(0).id())))
                .mapToLong(allocation -> allocation.quantity()).sum());
    }

    @Test
    void differentYieldCommonInputLowerBoundReplaysAdditionalActualProduction() {
        RecipeNode upstream = recipe("upstream", new ItemStack(Items.OAK_PLANKS), 2, demand(Items.OAK_LOG, 1));
        RecipeNode first = recipe("a_route", new ItemStack(Items.DIAMOND), 2,
                demand(Items.OAK_PLANKS, 1), demand(Items.IRON_INGOT, 1));
        RecipeNode second = recipe("b_route", new ItemStack(Items.DIAMOND), 3,
                demand(Items.OAK_PLANKS, 1), demand(Items.GOLD_INGOT, 1));
        RecipeNode left = recipe("left", new ItemStack(Items.STICK), 1, demand(Items.DIAMOND, 3));
        RecipeNode right = recipe("right", new ItemStack(Items.PAPER), 1, demand(Items.DIAMOND, 2));
        for (var stock : List.of(Map.of(key(Items.OAK_LOG), 2L, key(Items.IRON_INGOT), 3L),
                Map.of(key(Items.OAK_LOG), 1L, key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L))) {
            var result = plan(graph(upstream, first, second, left, right), stock,
                    List.of(demand(Items.STICK, 1), demand(Items.PAPER, 1)));
            var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                    List.of(spec(Items.STICK, 1), spec(Items.PAPER, 1)));
            CraftPlanValidator.validate(replayed);
            assertEquals(result.steps().size(), replayed.nodes().size());
            long expectedInputs = stock.get(key(Items.IRON_INGOT)) == 3L ? 3L : 2L;
            assertEquals(expectedInputs, replayed.allocations().stream()
                    .filter(allocation -> allocation.material().item() == Items.OAK_PLANKS)
                    .mapToLong(allocation -> allocation.quantity()).sum());
            assertEquals(5L, replayed.allocations().stream()
                    .filter(allocation -> allocation.material().item() == Items.DIAMOND)
                    .mapToLong(allocation -> allocation.quantity()).sum());
            assertEquals(expectedInputs == 3L ? Map.of(material(Items.OAK_PLANKS), 1L, material(Items.DIAMOND), 1L)
                    : Map.of(), result.remaining());
        }
    }

    @Test
    void splitRoutesUseOneSharedUpstreamAndKeepActualExecutionPorts() {
        RecipeNode upstream = recipe("upstream", new ItemStack(Items.OAK_PLANKS), 2,
                demand(Items.OAK_LOG, 1));
        RecipeNode first = recipe("a_route", new ItemStack(Items.DIAMOND), 1,
                demand(Items.OAK_PLANKS, 1), demand(Items.IRON_INGOT, 1));
        RecipeNode second = recipe("b_route", new ItemStack(Items.DIAMOND), 1,
                demand(Items.OAK_PLANKS, 1), demand(Items.GOLD_INGOT, 1));
        RecipeNode left = recipe("left", new ItemStack(Items.STICK), 1, demand(Items.DIAMOND, 1));
        RecipeNode right = recipe("right", new ItemStack(Items.PAPER), 1, demand(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.OAK_LOG), 5L, key(Items.IRON_INGOT), 6L, key(Items.GOLD_INGOT), 4L);
        var result = plan(graph(upstream, first, second, left, right), stock,
                List.of(demand(Items.STICK, 5), demand(Items.PAPER, 5)));
        assertEquals(5, result.steps().size());
        assertEquals(5L, result.steps().get(0).batches());
        assertTrue(result.remaining().isEmpty());
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.STICK, 5), spec(Items.PAPER, 5)));
        CraftPlanValidator.validate(replayed);
        assertEquals(5, replayed.nodes().size());
        assertEquals(10L, replayed.nodes().get(0).outputs().get(0).quantity());
        long sharedAllocated = replayed.allocations().stream()
                .filter(allocation -> allocation.source().equals(new MaterialSource.ProducerOutput(
                        replayed.nodes().get(0).outputs().get(0).id())))
                .mapToLong(allocation -> allocation.quantity()).sum();
        assertEquals(10L, sharedAllocated);
        assertEquals(6L, result.steps().stream().filter(step -> step.recipeId().equals(first.recipeId()))
                .mapToLong(PlannedStep::batches).sum());
        assertEquals(4L, result.steps().stream().filter(step -> step.recipeId().equals(second.recipeId()))
                .mapToLong(PlannedStep::batches).sum());
    }

    @Test
    void manyProducerLotsKeepFifoSourcesAcrossPartialAndLaterConsumption() {
        int producers = 2_000;
        RecipeNode producer = joint("many_lots", Items.DIAMOND,
                Map.of(material(Items.DIAMOND), 3L, material(Items.EMERALD), 1L));
        List<PlannedStep> steps = new ArrayList<>();
        List<FlowEvent> events = new ArrayList<>();
        List<IngredientRef> roots = new ArrayList<>();
        // 先创建足够多的存活批次，再重复跨批次取料；每个根都必须保留准确的 FIFO 来源。
        for (int index = 0; index < producers; index++) {
            steps.add(new PlannedStep(producer.recipeId(), 1L));
            events.add(new Production(index, producer, 1L, producer.output(), null));
        }
        for (int port = 0; port < producers * 3 / 2; port++) {
            IngredientRef root = demand(Items.DIAMOND, 2);
            roots.add(root);
            events.add(new MaterialUse(-1, port, root, Map.of(material(Items.DIAMOND), 2L)));
        }
        // 消耗旧批次后再次发布，确认取料游标不会漏掉后来产生的副产物。
        steps.add(new PlannedStep(producer.recipeId(), 1L));
        events.add(new Production(producers, producer, 1L, producer.output(), null));
        IngredientRef emerald = demand(Items.EMERALD, producers + 1L);
        events.add(new MaterialUse(-1, roots.size(), emerald, Map.of(material(Items.EMERALD), producers + 1L)));
        roots.add(emerald);
        var result = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.FEASIBLE, steps, List.of(),
                Map.of(material(Items.DIAMOND), 4L), List.of(), PureRecipePlanner.Status.SUCCESS,
                0, 0, 0, PureRecipePlanner.FailureReason.NONE, new MaterialFlow(roots, events));
        var stock = Map.of(key(Items.DIAMOND), 1L);
        var replayed = PurePlanGraphAdapter.toOutputGraph(result, stock);
        CraftPlanValidator.validate(replayed);
        assertEquals(producers + 1, replayed.nodes().size());
        long offset = 0L;
        for (int port = 0; port < producers * 3 / 2; port++) {
            long total = 0L;
            for (var allocation : replayed.rootDemands().get(port).allocations()) {
                if (offset == 0L) {
                    assertInstanceOf(MaterialSource.InitialPool.class, allocation.source());
                    assertEquals(1L, allocation.quantity());
                } else {
                    int node = (int) ((offset - 1L) / 3L);
                    assertEquals(new MaterialSource.ProducerOutput(replayed.nodes().get(node).outputs().get(0).id()),
                            allocation.source());
                    assertTrue(allocation.quantity() <= 3L - (offset - 1L) % 3L);
                }
                offset += allocation.quantity();
                total += allocation.quantity();
            }
            assertEquals(2L, total);
        }
        assertEquals(producers + 1L, replayed.rootDemands().get(roots.size() - 1).allocations().stream()
                .mapToLong(allocation -> allocation.quantity()).sum());
    }

    @Test
    void realIngredientProjectionAggregatesAnyAndPreservesNbtAllocationsInExecutionGraph() {
        long amount = 50_000_000L;
        IngredientRef log = ImmutableRecipeGraphProjector.projectIngredient(spec(Items.OAK_LOG, 1));
        IngredientRef planks = ImmutableRecipeGraphProjector.projectIngredient(spec(Items.OAK_PLANKS, 1));
        assertEquals(NbtMatchMode.ANY, log.nbtMatchMode());
        RecipeNode shared = recipe("any_planks", new ItemStack(Items.OAK_PLANKS), 1, log);
        RecipeNode left = recipe("any_stick", new ItemStack(Items.STICK), 1, planks);
        RecipeNode right = recipe("any_paper", new ItemStack(Items.PAPER), 1, planks);
        ItemStack tagged = new ItemStack(Items.OAK_LOG);
        tagged.getOrCreateTag().putString("origin", "pipeline");
        MaterialKey key = MaterialKey.of(tagged);
        var stock = Map.of(new StackKey(key.item(), key.tag()), amount, key(Items.OAK_LOG), amount);
        var roots = List.of(ImmutableRecipeGraphProjector.projectIngredient(spec(Items.STICK, amount)),
                ImmutableRecipeGraphProjector.projectIngredient(spec(Items.PAPER, amount)));
        var result = plan(graph(shared, left, right), stock, roots);
        assertEquals(3, result.steps().size());
        assertEquals(amount * 2, result.steps().get(0).batches());
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.STICK, amount), spec(Items.PAPER, amount)));
        assertDoesNotThrow(() -> CraftPlanValidator.validate(replayed));
        assertEquals(3, replayed.nodes().size());
        assertEquals(amount * 2, replayed.nodes().get(0).inputs().get(0).quantity());
    }

    @Test
    void aggregatedSharedProducerReplaysLongInputQuantitiesIntoExecutionGraph() {
        long amount = 50_000_000L;
        RecipeNode shared = recipe("bulk_planks", new ItemStack(Items.OAK_PLANKS), 1,
                demand(Items.OAK_LOG, 64));
        RecipeNode left = recipe("bulk_sticks", new ItemStack(Items.STICK), 1,
                demand(Items.OAK_PLANKS, 1));
        RecipeNode right = recipe("bulk_paper", new ItemStack(Items.PAPER), 1,
                demand(Items.OAK_PLANKS, 1));
        var stock = Map.of(key(Items.OAK_LOG), amount * 128L);
        var result = plan(graph(shared, left, right), stock,
                List.of(demand(Items.STICK, amount), demand(Items.PAPER, amount)));
        assertEquals(3, result.steps().size());
        assertEquals(amount * 2L, result.steps().get(0).batches());

        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.STICK, amount), spec(Items.PAPER, amount)));
        assertDoesNotThrow(() -> CraftPlanValidator.validate(replayed));
        assertEquals(3, replayed.nodes().size());
        assertEquals(amount * 128L, replayed.nodes().get(0).inputs().get(0).quantity());
        assertEquals(amount * 2L, replayed.nodes().get(0).outputs().get(0).quantity());
    }

    @Test
    void replayKeepsThePreviewedFluidRecipeEvenWhenBucketsBecomeAvailable() {
        ItemStack fluid = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(),
                new FluidStack(Fluids.WATER, 1));
        MaterialRef water = material(fluid);
        RecipeNode melt = new RecipeNode(id("melting"), water, 90,
                List.of(demand(Items.ICE, 1)), "embers_melter", id("melting"));
        RecipeNode drain = recipe("drain_bucket", fluid, 1000, demand(Items.WATER_BUCKET, 1));
        Map<StackKey, Long> previewStock = Map.of(key(Items.ICE), 21L);
        var result = plan(graph(melt, drain), previewStock,
                List.of(new IngredientRef(List.of(water), 1890)));
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(melt.recipeId(), 21)), result.steps());
        Map<StackKey, Long> currentStock = new LinkedHashMap<>(previewStock);
        currentStock.put(key(Items.WATER_BUCKET), 2L);

        CraftPlanGraph replayed;
        try (var tokens = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS)) {
            tokens.when(() -> FluidTokenItem.tokenFor(IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1)), 1))
                    .thenReturn(fluid);
            replayed = PurePlanGraphAdapter.toInputGraph(result, currentStock,
                    List.of(new ScaledIngredientSpec(StrictNBTIngredient.of(fluid), 1890,
                            InputConsumption.consumed())));
        }

        assertEquals(1, replayed.nodes().size());
        var node = replayed.nodes().get(0);
        assertEquals(melt.recipeId(), node.recipeId());
        assertEquals("embers_melter", node.modTypeId());
        assertEquals(21, node.executions());
        assertEquals(1890, node.outputs().get(0).quantity());
        assertEquals(ResourceKind.FLUID, node.outputs().get(0).resource().kind());
        assertEquals(21, replayed.allocations().get(0).quantity());
        var accumulator = new NodeOutputAccumulator(node.outputs());
        assertEquals(1890, accumulator.add(List.of(fluid.copyWithCount(1890)))
                .get(0).stack().getCount());
        assertTrue(accumulator.isComplete());
    }

    @Test
    void replayKeepsRecordedFluidLotsInStockOrderWithUnrelatedInventory() {
        var token = InkFluidTestFixtures.tokenItem();
        var first = FluidTokenItem.token(token, new FluidStack(Fluids.WATER, 1));
        var second = first.copy();
        second.getOrCreateTag().putInt("Amount", 2);
        var firstKey = StackKey.of(first, true);
        var secondKey = StackKey.of(second, true);
        assertNotEquals(firstKey, secondKey);
        // 凭据的序列化数量不同，代表的仍是同一种流体。
        MaterialRef water = material(first);
        assertEquals(water, material(second));
        Map<StackKey, Long> stock = new LinkedHashMap<>();
        stock.put(secondKey, 5L);
        stock.put(key(Items.GRANITE), 10L);
        stock.put(firstKey, 7L);
        var result = plan(graph(), stock, List.of(new IngredientRef(List.of(water), 9)));

        var allocations = PurePlanGraphAdapter.toOutputGraph(result, stock).rootDemands().get(0).allocations();

        assertEquals(List.of(5L, 4L), allocations.stream().map(a -> a.quantity()).toList());
        assertEquals(List.of(secondKey.tag(), firstKey.tag()),
                allocations.stream().map(a -> a.material().tag()).toList());
        assertTrue(allocations.stream().allMatch(a -> a.source() instanceof MaterialSource.InitialPool));
    }

    @Test
    void failedBranchDoesNotLeaveProductionOrMaterialEventsInTheGraph() {
        RecipeNode rejected = recipe("uses_reserved_iron", new ItemStack(Items.DIAMOND), 1,
                demand(Items.IRON_INGOT, 1));
        RecipeNode selected = recipe("uses_gold", new ItemStack(Items.DIAMOND), 1,
                demand(Items.GOLD_INGOT, 1));
        var stock = Map.of(key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L);
        PlanningPreferences preferred = new PlanningPreferences(
                Map.of("minecraft:diamond", new RecipeChoice.Normal(rejected.recipeId())),
                Map.of(), Set.of());
        var result = PureRecipePlanner.resolveConfigured(graph(rejected, selected),
                ImmutableRecipeGraphProjector.projectAvailability(stock),
                List.of(demand(Items.DIAMOND, 1), demand(Items.IRON_INGOT, 1)),
                20, 20000, 8192, Long.MAX_VALUE, Map.of(), preferred);

        assertTrue(result.feasible(), result.toString());
        assertTrue(result.backtracks() > 0);
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.DIAMOND, 1), spec(Items.IRON_INGOT, 1)));

        assertEquals(List.of(selected.recipeId()),
                replayed.nodes().stream().map(node -> node.recipeId()).toList());
        assertEquals(Items.GOLD_INGOT, replayed.allocations().get(0).material().item());
        assertEquals(Items.IRON_INGOT, replayed.rootDemands().get(1).allocations().get(0).material().item());
    }

    @Test
    void mergedRootsRecoverDuplicateTerminalSlotsInTheirOriginalOrder() {
        var stock = Map.of(key(Items.DIAMOND), 5L, key(Items.IRON_INGOT), 1L);
        var result = plan(graph(), stock, List.of(demand(Items.DIAMOND, 2),
                demand(Items.IRON_INGOT, 1), demand(Items.DIAMOND, 3)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.DIAMOND, 2), spec(Items.IRON_INGOT, 1), spec(Items.DIAMOND, 3)));

        assertTrue(replayed.nodes().isEmpty());
        assertEquals(List.of(2L, 1L, 3L),
                replayed.rootDemands().stream().map(root -> root.quantity()).toList());
        assertEquals(List.of(Items.DIAMOND, Items.IRON_INGOT, Items.DIAMOND),
                replayed.rootDemands().stream().map(root -> root.displayHint().getItem()).toList());
    }

    @Test
    void restoringBroadTerminalSlotsDoesNotStealTheLaterExactMaterial() {
        IngredientRef broad = new IngredientRef(List.of(material(Items.IRON_INGOT),
                material(Items.GOLD_INGOT)), 1);
        var stock = Map.of(key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L);
        var result = plan(graph(), stock, List.of(broad, demand(Items.IRON_INGOT, 1)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT), 1,
                        InputConsumption.consumed()),
                        spec(Items.IRON_INGOT, 1)));

        assertEquals(Items.GOLD_INGOT, replayed.rootDemands().get(0).displayHint().getItem());
        assertEquals(Items.IRON_INGOT, replayed.rootDemands().get(1).displayHint().getItem());
    }

    @Test
    void nestedRecipesBorrowTheSameCatalystAfterTheirDependenciesComplete() {
        IngredientRef tool = catalyst(Items.SHEARS);
        RecipeNode inner = recipe("inner", new ItemStack(Items.DIAMOND), 1,
                tool, demand(Items.IRON_INGOT, 1));
        RecipeNode outer = recipe("outer", new ItemStack(Items.EMERALD), 1,
                tool, demand(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.IRON_INGOT), 1L);
        var result = plan(graph(inner, outer), stock, List.of(demand(Items.EMERALD, 1)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.EMERALD, 1)));

        assertEquals(2, replayed.nodes().size());
        var innerReturn = replayed.nodes().get(0).outputs().stream()
                .filter(output -> output.kind() == OutputKind.CATALYST_RETURN).findFirst().orElseThrow();
        assertTrue(replayed.allocations().stream().anyMatch(allocation ->
                allocation.source().equals(new MaterialSource.ProducerOutput(innerReturn.id()))));
        assertEquals(1, innerReturn.quantity());
        assertNotNull(innerReturn.sourceInput());
    }

    @Test
    void catalystLoansSerializeIndependentNodesOnlyWhenTheyShareThePhysicalItem() {
        var tool = catalyst(Items.SHEARS);
        var left = recipe("left_loan", new ItemStack(Items.DIAMOND), 1, tool, demand(Items.IRON_INGOT, 1));
        var right = recipe("right_loan", new ItemStack(Items.EMERALD), 1, tool, demand(Items.GOLD_INGOT, 1));
        var manufacture = recipe("make_tool", new ItemStack(Items.SHEARS), 1, demand(Items.COPPER_INGOT, 1));
        var roots = List.of(demand(Items.DIAMOND, 1), demand(Items.EMERALD, 1));
        var terminal = List.of(spec(Items.DIAMOND, 1), spec(Items.EMERALD, 1));
        for (long tools = 0; tools <= 2; tools++) {
            var stock = Map.of(key(Items.SHEARS), tools, key(Items.IRON_INGOT), 1L,
                    key(Items.GOLD_INGOT), 1L, key(Items.COPPER_INGOT), 1L);
            var planned = plan(graph(manufacture, left, right), stock, roots);
            assertTrue(planned.feasible());
            var replay = PurePlanGraphAdapter.toInputGraph(planned, stock, terminal);
            assertEquals(tools == 0 ? 3 : 2, replay.nodes().size());
            var scheduler = new DagScheduler(replay);
            assertEquals(tools == 2 ? 2 : 1, scheduler.readyCount());
            if (tools == 0) assertEquals(manufacture.recipeId(), replay.nodes().get(0).recipeId());
        }
    }

    @Test
    void overlappingCatalystPortsCannotBorrowTheSameItemInOneOperation() {
        var either = new IngredientRef(List.of(material(Items.SHEARS), material(Items.FISHING_ROD)),
                1, NbtMatchMode.EXACT, DemandRole.CATALYST);
        var producer = recipe("overlapping_tools", new ItemStack(Items.DIAMOND), 1,
                either, catalyst(Items.SHEARS));
        var roots = List.of(demand(Items.DIAMOND, 1));
        assertFalse(PureRecipePlanner.resolve(graph(producer),
                ImmutableRecipeGraphProjector.projectAvailability(Map.of(key(Items.SHEARS), 1L)),
                roots, 100).feasible());
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.FISHING_ROD), 1L);
        var result = plan(graph(producer), stock, roots);
        assertTrue(result.feasible());
        var replay = PurePlanGraphAdapter.toInputGraph(result, stock, List.of(spec(Items.DIAMOND, 1)));
        assertEquals(List.of(Items.FISHING_ROD, Items.SHEARS),
                replay.nodes().get(0).inputs().stream().map(i -> i.displayHint().getItem()).toList());
    }

    @Test
    void multipleCatalystPortsKeepTheirReturnOrigins() {
        RecipeNode producer = recipe("tools", new ItemStack(Items.DIAMOND), 1,
                catalyst(Items.SHEARS), catalyst(Items.FISHING_ROD), demand(Items.IRON_INGOT, 1));
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.FISHING_ROD), 1L,
                key(Items.IRON_INGOT), 4L);
        var result = plan(graph(producer), stock, List.of(demand(Items.DIAMOND, 4)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.DIAMOND, 4)));
        var node = replayed.nodes().get(0);
        var returns = node.outputs().stream()
                .filter(output -> output.kind() == OutputKind.CATALYST_RETURN).toList();

        assertEquals(4, node.executions());
        assertEquals(2, returns.size());
        assertEquals(List.of(1L, 1L), returns.stream().map(output -> output.quantity()).toList());
        assertNotEquals(returns.get(0).sourceInput(), returns.get(1).sourceInput());
    }

    @Test
    void hugeExecutionCountsSplitWithoutLosingInputsOrProducedRoots() {
        long count = (long) Integer.MAX_VALUE + 10L;
        RecipeNode producer = recipe("large_batch", new ItemStack(Items.DIAMOND), 1,
                demand(Items.IRON_INGOT, 1));
        var stock = Map.of(key(Items.IRON_INGOT), count);
        var result = plan(graph(producer), stock, List.of(demand(Items.DIAMOND, count)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.DIAMOND, count)));

        assertEquals(List.of(Integer.MAX_VALUE, 10),
                replayed.nodes().stream().map(node -> node.executions()).toList());
        assertEquals(count, replayed.allocations().stream().mapToLong(a -> a.quantity()).sum());
        assertEquals(count, replayed.rootDemands().get(0).allocations().stream()
                .mapToLong(a -> a.quantity()).sum());
    }

    @Test
    void replayKeepsTheFullNbtOfTheSelectedInventoryTool() {
        ItemStack ordinary = new ItemStack(Items.SHEARS);
        ItemStack selected = ordinary.copy();
        selected.getOrCreateTag().putString("owner", "chosen");
        var stock = Map.of(new StackKey(selected.getItem(), selected.getTag().toString()), 1L,
                key(Items.SHEARS), 1L);
        MaterialRef precise = material(selected);
        var result = plan(graph(), stock,
                List.of(new IngredientRef(List.of(precise), 1, NbtMatchMode.EXACT)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(new ScaledIngredientSpec(StrictNBTIngredient.of(selected), 1,
                        InputConsumption.consumed())));

        assertEquals("chosen", replayed.rootDemands().get(0).displayHint().getTag().getString("owner"));
        assertFalse(replayed.rootDemands().get(0).ingredient().test(ordinary));
        assertEquals(1, replayed.rootDemands().get(0).allocations().size());
        assertEquals(MaterialKey.of(selected), replayed.rootDemands().get(0).allocations().get(0).material());
    }

    @Test
    void machineTerminalUsesOnlyNewOutputsAndKeepsEachBufferLoadExact() {
        var coal = material(Items.COAL);
        var charcoal = material(Items.CHARCOAL);
        var input = new IngredientRef(List.of(coal, charcoal), 2, NbtMatchMode.ANY)
                .withSlotBinding(MachineSlotBinding.SHARED_BUFFER);
        var target = recipe("machine_terminal", new ItemStack(Items.DIAMOND), 1, input);
        var stock = Map.of(key(Items.COAL), 2L, key(Items.CHARCOAL), 2L, key(Items.DIAMOND), 100L);
        var result = AsyncPurePlanningService.resolveInScope(graph(target),
                ImmutableRecipeGraphProjector.projectAvailability(stock), target, 2,
                30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(result.feasible(), result.toString());
        assertTrue(PurePlanGraphAdapter.targetsOutput(result, target));
        var replayed = PurePlanGraphAdapter.toOutputGraph(result, stock);
        var compacted = CraftPlanGraphCompactor.compact(replayed);
        assertEquals(2, compacted.nodes().size());
        assertEquals(Set.of(Items.COAL, Items.CHARCOAL), compacted.nodes().stream()
                .map(node -> node.inputs().get(0).displayHint().getItem()).collect(Collectors.toSet()));
        for (var node : compacted.nodes()) {
            var planned = node.inputs().get(0);
            assertEquals(MachineSlotBinding.SHARED_BUFFER, planned.slotBinding());
            assertEquals(2L, planned.quantity());
        }
        var root = compacted.rootDemands().get(0);
        assertEquals(2L, root.quantity());
        assertTrue(root.allocations().stream().allMatch(a -> a.source() instanceof MaterialSource.ProducerOutput));
    }

    @Test
    void selfAmplificationAlreadyContainsItsTerminalProduction() {
        RecipeNode target = recipe("grow_slime", new ItemStack(Items.SLIME_BALL), 2,
                demand(Items.SLIME_BALL, 1), demand(Items.DIRT, 1));
        var stock = Map.of(key(Items.SLIME_BALL), 1L, key(Items.DIRT), 10L);
        var result = AsyncPurePlanningService.resolveInScope(graph(target),
                ImmutableRecipeGraphProjector.projectAvailability(stock), target, 5,
                30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(result.feasible(), result.toString());

        assertTrue(PurePlanGraphAdapter.targetsOutput(result, target));
        var replayed = PurePlanGraphAdapter.toOutputGraph(result, stock);
        assertEquals(result.steps().stream().mapToLong(PureRecipePlanner.PlannedStep::batches).sum(),
                replayed.nodes().stream().mapToLong(node -> node.executions()).sum());
        assertEquals(6, replayed.rootDemands().get(0).quantity());

        PlanCache cache = new PlanCache(1000);
        UUID player = UUID.randomUUID();
        var key = new PlanCache.Key(player, target.recipeId(), Map.of(), 5, "");
        var snapshot = new PlanningSnapshot(player, 1, key.recipeRevision(), target.recipeId(),
                stock, Map.of(), graph(target), "", "", false);
        var response = new PlanResponse(true, "", new ItemStack(Items.SLIME_BALL),
                List.of(), Map.of(), List.of(), "", null, null, 0, 0, 0, List.of(), 5);
        cache.put(key, response, snapshot, result, replayed, true, 1);
        assertTrue(cache.peekForExecution(key).terminalEmbedded());
    }

    @Test
    void sameItemInputAndOutputDoNotMakeAnOrdinaryTerminalEmbedded() {
        RecipeNode target = recipe("repair", new ItemStack(Items.SHEARS), 1,
                demand(Items.SHEARS, 1));
        var stock = Map.of(key(Items.SHEARS), 1L);
        var result = AsyncPurePlanningService.resolveInScope(graph(target),
                ImmutableRecipeGraphProjector.projectAvailability(stock), target, 1,
                30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

        assertTrue(result.feasible());
        assertFalse(PurePlanGraphAdapter.targetsOutput(result, target));
    }

    @Test
    void untargetedCoProductDeferralKeepsRootPortsAndBatchSources() {
        RecipeNode producer = joint("untargeted", Items.DIAMOND,
                Map.of(material(Items.DIAMOND), 1L, material(Items.EMERALD), 2L), demand(Items.COAL, 1));
        for (long count : List.of(1L, 7L, (long) Integer.MAX_VALUE + 10L)) {
            var stock = Map.of(key(Items.COAL), count);
            var result = plan(graph(producer), stock,
                    List.of(demand(Items.EMERALD, count), demand(Items.DIAMOND, count)));
            var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                    List.of(spec(Items.EMERALD, count), spec(Items.DIAMOND, count)));
            assertEquals(count, replayed.nodes().stream().mapToLong(node -> node.executions()).sum());
            assertEquals(Map.of(material(Items.EMERALD), count), result.remaining());
            for (int port = 0; port < 2; port++) {
                var root = replayed.rootDemands().get(port);
                var expected = material(port == 0 ? Items.EMERALD : Items.DIAMOND);
                assertEquals(count, root.allocations().stream().mapToLong(a -> a.quantity()).sum());
                for (var allocation : root.allocations()) {
                    assertEquals(expected, material(allocation.material().toStack(1)));
                    assertTrue(replayed.nodes().stream().flatMap(node -> node.outputs().stream()).anyMatch(output ->
                            output.material().equals(allocation.material())
                                    && new MaterialSource.ProducerOutput(output.id()).equals(allocation.source())));
                }
            }
        }
    }

    @Test
    void compactSharedProducerPublishesAllOutputsBeforeLaterConsumer() {
        var outputs = Map.of(material(Items.DIAMOND), 2L, material(Items.EMERALD), 3L);
        RecipeNode first = joint("compact_a", Items.DIAMOND, outputs, demand(Items.COAL, 1));
        RecipeNode equivalent = joint("compact_b", Items.DIAMOND, outputs, demand(Items.COAL, 1));
        RecipeNode left = recipe("compact_left", new ItemStack(Items.IRON_INGOT), 1, demand(Items.DIAMOND, 3));
        RecipeNode right = recipe("compact_right", new ItemStack(Items.GOLD_INGOT), 1, demand(Items.DIAMOND, 3));
        var stock = Map.of(key(Items.COAL), 3L);
        // 最后一项不进入确定性片段，验证已聚合的副产物能供给后续真实需求。
        var roots = List.of(demand(Items.IRON_INGOT, 1), demand(Items.GOLD_INGOT, 1),
                new IngredientRef(List.of(material(Items.EMERALD)), 7L, NbtMatchMode.PARTIAL));
        var result = plan(graph(first, equivalent, left, right), stock, roots);
        assertEquals(3, result.steps().size());
        assertEquals(3L, result.steps().get(0).batches());
        assertEquals(Map.of(material(Items.EMERALD), 2L), result.remaining());
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.IRON_INGOT, 1), spec(Items.GOLD_INGOT, 1), spec(Items.EMERALD, 7)));
        CraftPlanValidator.validate(replayed);
        assertEquals(3, replayed.nodes().size());
        var producer = replayed.nodes().stream().filter(node -> node.recipeId().equals(first.recipeId())).findFirst().orElseThrow();
        assertEquals(3, producer.executions());
        assertEquals(2, producer.outputs().size());
        var emerald = producer.outputs().stream().filter(output ->
                output.material().equals(MaterialKey.of(new ItemStack(Items.EMERALD)))).findFirst().orElseThrow();
        var diamond = producer.outputs().stream().filter(output ->
                output.material().equals(MaterialKey.of(new ItemStack(Items.DIAMOND)))).findFirst().orElseThrow();
        assertEquals(7L, replayed.rootDemands().get(2).allocations().stream().filter(allocation ->
                allocation.source().equals(new MaterialSource.ProducerOutput(emerald.id())))
                .mapToLong(allocation -> allocation.quantity()).sum());
        assertEquals(6L, replayed.allocations().stream().filter(allocation ->
                allocation.source().equals(new MaterialSource.ProducerOutput(diamond.id())))
                .mapToLong(allocation -> allocation.quantity()).sum());
    }

    @Test
    void nestedDeferredInputsWaitForLaterProductionBeforeCompletingTheirConsumer() {
        RecipeNode producer = joint("producer", Items.DIAMOND,
                Map.of(material(Items.DIAMOND), 1L, material(Items.EMERALD), 2L), demand(Items.COAL, 1));
        RecipeNode first = recipe("first_consumer", new ItemStack(Items.GOLD_INGOT), 1,
                demand(Items.EMERALD, 1));
        RecipeNode second = recipe("second_consumer", new ItemStack(Items.IRON_INGOT), 1,
                demand(Items.DIAMOND, 1));
        // 催化剂使此分支保留递归完成任务，验证跨消费者延后也不会提前完成。
        RecipeNode terminal = recipe("terminal", new ItemStack(Items.REDSTONE), 1,
                demand(Items.GOLD_INGOT, 1), demand(Items.IRON_INGOT, 1), catalyst(Items.SHEARS));
        var stock = Map.of(key(Items.COAL), 1L, key(Items.SHEARS), 1L);
        var result = plan(graph(producer, first, second, terminal), stock,
                List.of(demand(Items.EMERALD, 1), demand(Items.REDSTONE, 1)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.EMERALD, 1), spec(Items.REDSTONE, 1)));
        assertEquals(4, replayed.nodes().size());
        var producerNode = replayed.nodes().stream().filter(node -> node.recipeId().equals(producer.recipeId())).findFirst().orElseThrow();
        var firstNode = replayed.nodes().stream().filter(node -> node.recipeId().equals(first.recipeId())).findFirst().orElseThrow();
        var emeraldPort = producerNode.outputs().stream().filter(output ->
                output.material().equals(MaterialKey.of(new ItemStack(Items.EMERALD)))).findFirst().orElseThrow();
        assertEquals(1L, replayed.allocations().stream().filter(allocation ->
                allocation.consumer().nodeId().equals(firstNode.id())
                        && allocation.source().equals(new MaterialSource.ProducerOutput(emeraldPort.id())))
                .mapToLong(allocation -> allocation.quantity()).sum());
        assertEquals(Map.of(material(Items.SHEARS), 1L), result.remaining());
        assertTrue(replayed.nodes().indexOf(producerNode) < replayed.nodes().indexOf(firstNode));
    }

    @Test
    void coProductsHaveDistinctPortsOnOneProducerAndCorrectRootAllocations() {
        var outputs = Map.of(material(Items.DIAMOND), 1L, material(Items.EMERALD), 1L);
        RecipeNode diamond = joint("joint", Items.DIAMOND, outputs, demand(Items.COAL, 1));
        RecipeNode emerald = joint("joint", Items.EMERALD, outputs, demand(Items.COAL, 1));
        for (var order : List.of(List.of(Items.DIAMOND, Items.EMERALD), List.of(Items.EMERALD, Items.DIAMOND))) {
            for (long count : List.of(1L, 7L, (long) Integer.MAX_VALUE + 10L)) {
                var stock = Map.of(key(Items.COAL), count);
                var result = plan(graph(diamond, emerald), stock,
                        order.stream().map(item -> demand(item, count)).toList());
                var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                        order.stream().map(item -> spec(item, count)).toList());
                assertEquals(count, replayed.nodes().stream().mapToLong(node -> node.executions()).sum());
                assertEquals(count > Integer.MAX_VALUE ? 2 : 1, replayed.nodes().size());
                assertTrue(replayed.nodes().stream().allMatch(node -> node.outputs().size() == 2));
                for (var root : replayed.rootDemands()) {
                    assertEquals(count, root.allocations().stream().mapToLong(a -> a.quantity()).sum());
                    for (var allocation : root.allocations()) {
                        assertTrue(replayed.nodes().stream().flatMap(node -> node.outputs().stream()).anyMatch(
                                output -> output.material().equals(allocation.material())
                                        && new MaterialSource.ProducerOutput(output.id()).equals(allocation.source())));
                    }
                }
            }
        }
    }

    @Test
    void splitRoutesAndSharedCoProductsReplayAcrossMultipleConsumers() {
        var outputs = Map.of(material(Items.DIAMOND), 2L, material(Items.EMERALD), 1L);
        RecipeNode first = joint("first", Items.DIAMOND, outputs, demand(Items.COAL, 2));
        RecipeNode second = joint("second", Items.DIAMOND, outputs, demand(Items.IRON_INGOT, 1));
        RecipeNode consumer = recipe("consumer", new ItemStack(Items.GOLD_INGOT), 1,
                demand(Items.DIAMOND, 3), demand(Items.EMERALD, 1));
        var stock = Map.of(key(Items.COAL), 6L, key(Items.IRON_INGOT), 2L);
        var result = plan(graph(first, second, consumer), stock,
                List.of(demand(Items.DIAMOND, 7), demand(Items.GOLD_INGOT, 1), demand(Items.EMERALD, 3)));
        var replayed = PurePlanGraphAdapter.toInputGraph(result, stock,
                List.of(spec(Items.DIAMOND, 7), spec(Items.GOLD_INGOT, 1), spec(Items.EMERALD, 3)));
        assertEquals(Map.of(material(Items.EMERALD), 1L), result.remaining());
        assertEquals(3L, replayed.nodes().stream().filter(node -> node.recipeId().equals(first.recipeId()))
                .mapToLong(node -> node.executions()).sum());
        assertEquals(2L, replayed.nodes().stream().filter(node -> node.recipeId().equals(second.recipeId()))
                .mapToLong(node -> node.executions()).sum());
        assertEquals(3, replayed.rootDemands().size());
        assertTrue(replayed.allocations().stream().anyMatch(allocation ->
                allocation.source() instanceof MaterialSource.ProducerOutput));
    }

    @Test
    void mixedNbtPlanningAndExecutionGraphOnlyAllocateValidBranches() {
        ItemStack tagged = new ItemStack(Items.DIAMOND);
        tagged.getOrCreateTag().putInt("level", 1);
        ItemStack plain = new ItemStack(Items.DIAMOND);
        ItemStack ordinary = new ItemStack(Items.EMERALD);
        ordinary.getOrCreateTag().putInt("irrelevant", 9);
        Ingredient predicate = CompoundIngredient.of(StrictNBTIngredient.of(tagged), Ingredient.of(Items.EMERALD));
        var spec = new ScaledIngredientSpec(predicate, 1, InputConsumption.consumed());
        IngredientRef mixed = ImmutableRecipeGraphProjector.projectIngredient(spec);
        RecipeNode consumer = recipe("mixed_consumer", new ItemStack(Items.BEACON), 1, mixed);
        RecipeNode taggedSource = recipe("mixed_tagged_source", tagged, 1, demand(Items.COAL, 1));
        var target = List.of(demand(Items.BEACON, 1));

        var wrong = Map.of(StackKey.of(plain, true), 1L);
        for (var recipes : List.of(graph(consumer), graph(consumer, taggedSource))) {
            assertFalse(PureRecipePlanner.resolve(recipes, ImmutableRecipeGraphProjector.projectAvailability(wrong),
                    target, 30).feasible());
        }
        assertFalse(IngredientMatcher.test(predicate, MaterialKey.of(plain)));

        for (var selected : List.of(tagged, ordinary)) {
            var stock = Map.of(StackKey.of(selected, true), 1L);
            var result = plan(graph(consumer), stock, target);
            var execution = PurePlanGraphAdapter.toOutputGraph(result, stock);
            var input = execution.nodes().get(0).inputs().get(0);
            assertInstanceOf(CompoundIngredient.class, input.ingredient());
            assertFalse(IngredientMatcher.test(input.ingredient(), MaterialKey.of(plain)));
            assertTrue(IngredientMatcher.test(input.ingredient(), MaterialKey.of(tagged)));
            assertTrue(IngredientMatcher.test(input.ingredient(), MaterialKey.of(ordinary)));
            assertEquals(MaterialKey.of(selected), execution.allocations().get(0).material());
        }

        var stock = Map.of(key(Items.COAL), 1L, StackKey.of(plain, true), 1L);
        var result = plan(graph(consumer, taggedSource), stock, target);
        var execution = PurePlanGraphAdapter.toOutputGraph(result, stock);
        assertEquals(List.of(taggedSource.recipeId(), consumer.recipeId()),
                execution.nodes().stream().map(node -> node.recipeId()).toList());
        assertTrue(execution.allocations().stream().anyMatch(allocation ->
                allocation.source() instanceof MaterialSource.ProducerOutput
                        && allocation.material().equals(MaterialKey.of(tagged))));
        assertFalse(execution.allocations().stream().anyMatch(allocation ->
                allocation.material().equals(MaterialKey.of(plain))));
    }

    @Test
    void wornToolCannotCoverFourOperationsButAProducedToolCanFinishThem() {
        var worn = new ItemStack(Items.WOODEN_PICKAXE);
        worn.setDamageValue(worn.getMaxDamage() - 3);
        var fresh = new ItemStack(Items.WOODEN_PICKAXE);
        var tool = wear(fresh);
        var target = recipe("wear", new ItemStack(Items.DIAMOND), 1L, tool);
        var makeTool = recipe("make_tool", fresh, 1L, demand(Items.STICK, 1));
        var stock = Map.of(StackKey.of(worn, true), 1L, key(Items.STICK), 1L);
        var projected = ImmutableRecipeGraphProjector.projectAvailability(stock);
        var root = List.of(demand(Items.DIAMOND, 4));
        var rejected = PureRecipePlanner.resolve(graph(target), projected, root, 30);
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, rejected.feasibility());

        var result = plan(graph(target, makeTool), stock, root).withOutputTarget();
        var execution = PurePlanGraphAdapter.toOutputGraph(result, stock);
        CraftPlanValidator.validate(execution);
        assertEquals(List.of(target.recipeId(), target.recipeId(), target.recipeId(), makeTool.recipeId(),
                target.recipeId()), execution.nodes().stream().map(node -> node.recipeId()).toList());
        assertEquals(3L, execution.nodes().stream().flatMap(node -> node.outputs().stream())
                .filter(output -> output.kind() == OutputKind.DURABILITY_RETURN).count());
        assertEquals(1L, execution.allocations().stream().filter(allocation ->
                allocation.source() instanceof MaterialSource.InitialPool && allocation.material().item() == fresh.getItem())
                .mapToLong(allocation -> allocation.quantity()).sum());
        assertEquals(3L, execution.allocations().stream().filter(allocation ->
                allocation.source() instanceof MaterialSource.ProducerOutput && allocation.material().item() == fresh.getItem())
                .mapToLong(allocation -> allocation.quantity()).sum());
        assertEquals(1L, result.remaining().get(material(withDamage(fresh, 1))));
    }

    @Test
    void transformedToolIsReusedAcrossRecipesAndRestoredOnSearchBacktrack() {
        var fresh = withDamage(new ItemStack(Items.WOODEN_PICKAXE), 57);
        var damaged = withDamage(fresh, 58);
        var tool = wear(fresh);
        var first = recipe("wear_first", new ItemStack(Items.GOLD_INGOT), 1L, tool);
        var second = recipe("wear_second", new ItemStack(Items.IRON_INGOT), 1L,
                demand(Items.GOLD_INGOT, 1), tool);
        var failing = recipe("wear_failing", new ItemStack(Items.LAPIS_LAZULI), 1L,
                demand(Items.GOLD_INGOT, 1), demand(Items.COAL, 1));
        var fallback = recipe("wear_fallback", new ItemStack(Items.LAPIS_LAZULI), 1L,
                demand(Items.IRON_INGOT, 1));
        var stock = Map.of(StackKey.of(fresh, true), 1L);
        var result = PureRecipePlanner.resolveConfigured(graph(first, second, failing, fallback),
                ImmutableRecipeGraphProjector.projectAvailability(stock),
                List.of(demand(Items.LAPIS_LAZULI, 1)), 30, 1000, 100, Long.MAX_VALUE,
                Map.of(), PlanningPreferences.empty());
        assertTrue(result.feasible(), result.toString());
        var execution = PurePlanGraphAdapter.toInputGraph(result, stock, List.of(spec(Items.LAPIS_LAZULI, 1)));
        CraftPlanValidator.validate(execution);
        assertEquals(List.of(first.recipeId(), second.recipeId(), fallback.recipeId()),
                execution.nodes().stream().map(node -> node.recipeId()).toList());
        assertTrue(execution.allocations().stream().anyMatch(allocation ->
                allocation.material().equals(MaterialKey.of(damaged))
                        && allocation.source() instanceof MaterialSource.ProducerOutput));
        assertFalse(result.remaining().containsKey(material(fresh)));
        assertFalse(result.remaining().containsKey(material(damaged)));
    }

    private static IngredientRef wear(ItemStack tool) {
        var material = material(new ItemStack(tool.getItem()));
        return new IngredientRef(List.of(material), 1, NbtMatchMode.ANY, DemandRole.DURABILITY)
                .withTransition(new FrozenInputTransition.Wear(1, Map.of(material.itemId(), tool.getMaxDamage()), false),
                        DemandRole.DURABILITY);
    }

    private static ItemStack withDamage(ItemStack stack, int damage) {
        ItemStack copy = stack.copy();
        copy.setDamageValue(damage);
        return copy;
    }

    private static RecipeNode joint(String name, Item selected, Map<MaterialRef, Long> outputs,
                                    IngredientRef... inputs) {
        return new RecipeNode(id(name), material(selected), outputs.get(material(selected)), List.of(inputs),
                "generic", new ResourceLocation("minecraft", "crafting"), List.of(), false, false, outputs);
    }

    private static PureRecipePlanner.Result plan(ImmutableRecipeGraph graph,
                                                 Map<StackKey, Long> stock, List<IngredientRef> roots) {
        var result = PureRecipePlanner.resolve(graph,
                ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 30);
        assertTrue(result.feasible(), result.toString());
        return result;
    }

    private static ImmutableRecipeGraph graph(RecipeNode... nodes) {
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (RecipeNode node : nodes) {
            recipes.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
        }
        return new ImmutableRecipeGraph(recipes);
    }

    private static RecipeNode recipe(String name, ItemStack output, long count, IngredientRef... inputs) {
        return new RecipeNode(id(name), material(output), count, List.of(inputs));
    }

    private static ScaledIngredientSpec spec(Item item, long count) {
        return new ScaledIngredientSpec(Ingredient.of(item), count, InputConsumption.consumed());
    }

    private static IngredientRef demand(Item item, long count) {
        return new IngredientRef(List.of(material(item)), count);
    }

    private static IngredientRef catalyst(Item item) {
        return new IngredientRef(List.of(material(item)), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);
    }

    private static StackKey key(Item item) {
        MaterialKey identity = MaterialKey.of(new ItemStack(item));
        return new StackKey(identity.item(), identity.tag());
    }
    private static MaterialRef material(Item item) { return material(new ItemStack(item)); }
    private static MaterialRef material(ItemStack stack) {
        return ImmutableRecipeGraphProjector.material(stack, true);
    }
    private static ResourceLocation id(String path) { return new ResourceLocation("test", path); }

    @Nested
    class DeepGraphContracts {
        @Test
        void preservesSharedProducerAndMachineRoutesAcrossThePreviewPacket() {
            var fixture = new DeepPlanningFixture(256, 4, true, true);
            var plan = fixture.pure(true);
            assertTrue(plan.feasible(), plan.toString());
            var graph = fixture.executionGraph(plan);
            CraftPlanValidator.validate(graph);
            assertEquals(260, graph.nodes().size());
            assertEquals(4, graph.rootDemands().size());
            assertTrue(graph.unresolvedDemands().isEmpty());
            assertEquals(4, graph.allocations().stream()
                    .filter(a -> a.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(MaterialAllocation::quantity).sum());
            assertTrue(graph.nodes().stream().anyMatch(n -> n.modTypeId().equals("test_machine")));
            var response = new PlanResponse(true, "deep", new ItemStack(Items.STICK),
                    List.of(), Map.of(), List.of(), null, null, null, 0, 0, 0, List.of(), 1,
                    null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null,
                    PlanGraphProjection.from(graph));
            var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 1L)).plan();
            assertEquals(graph.nodes().size(), decoded.graph().nodes().size());
            assertEquals(graph.allocations().size(), decoded.graph().edges().size());
            assertFalse(PlanTreeModel.from(decoded).truncated());
        }

        @Test
        void deepShortageStaysSeparateFromSearchBudgetAndCannotBeExecuted() {
            var fixture = new DeepPlanningFixture(512, 1, false);
            var missing = fixture.pure(false);
            assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, missing.feasibility());
            assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, missing.failureReason());
            assertEquals(ResourceLocation.parse("minecraft:stick"), missing.missing().get(0).alternatives().get(0).itemId());
            assertThrows(IllegalArgumentException.class, () -> fixture.executionGraph(missing));
            var stepLimited = fixture.pure(true, 256, Long.MAX_VALUE);
            assertEquals(PureRecipePlanner.Status.STEP_LIMIT, stepLimited.status());
            assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, stepLimited.feasibility());
            var timedOut = fixture.pure(true, 4096, System.nanoTime() - 1);
            assertEquals(PureRecipePlanner.Status.TIME_LIMIT, timedOut.status());
            assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, timedOut.feasibility());
        }
    }

    @Nested
    class CuttingDurabilityContracts {
        @ParameterizedTest
        @CsvSource({"0,8,1", "249,8,2"})
        void reservesActualToolCapacityForTheSelectedCuttingProducer(int damage,
                int shards, long expectedTools) {
            ItemStack tool = new ItemStack(Items.IRON_PICKAXE);
            tool.setDamageValue(damage);
            var recipe = cuttingRecipe(1.0F);
            var handler = new CuttingBoardRecipeHandler();
            var output = handler.getResultItem(recipe, RegistryAccess.EMPTY);
            var inputs = handler.getIngredients(recipe);
            assertEquals(DemandRole.DURABILITY, inputs.get(1).role());
            var binding = new FrozenInputTransition.Wear(inputs.get(1).consumption().unitsPerOperation(),
                    Map.of(ResourceLocation.parse("minecraft:iron_pickaxe"), tool.getMaxDamage()), false);
            var frozenInputs = List.of(ImmutableRecipeGraphProjector.projectIngredient(inputs.get(0)),
                    ImmutableRecipeGraphProjector.projectMaterialPredicate(inputs.get(1).ingredient())
                            .withTransition(binding, DemandRole.DURABILITY));
            var cutter = new RecipeNode(recipe.getId(), material(output), output.getCount(), frozenInputs,
                    "farmersdelight_cutting_board", ResourceLocation.parse("farmersdelight:cutting"));
            var stock = Map.of(StackKey.of(tool, true), expectedTools,
                    new StackKey(Items.AMETHYST_BLOCK, null), 300L);
            var competing = recipe("other_shard", output, 8, demand(Items.AMETHYST_BLOCK, 1));
            var graph = graph(competing, cutter);
            var demand = new IngredientSpec(Ingredient.of(Items.AMETHYST_SHARD), shards);
            var plan = PureRecipePlanner.resolveConfigured(graph,
                    ImmutableRecipeGraphProjector.projectAvailability(stock),
                    List.of(ImmutableRecipeGraphProjector.projectIngredient(demand)),
                    32, 20_000, 8_192, Long.MAX_VALUE,
                    Map.of(cutter.output().itemId(), cutter.recipeId()), PlanningPreferences.empty());
            assertTrue(plan.feasible(), plan.toString());
            var execution = PurePlanGraphAdapter.toOutputGraph(plan.withOutputTarget(), stock);
            var nodes = execution.nodes();
            assertEquals((shards + 3) / 4, nodes.stream().mapToLong(CraftNode::executions).sum());
            assertTrue(nodes.stream().allMatch(node -> node.recipeId().equals(recipe.getId())));
            assertEquals(expectedTools, execution.allocations().stream()
                    .filter(a -> a.material().item() == Items.IRON_PICKAXE)
                    .filter(a -> a.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(MaterialAllocation::quantity).sum());
        }

        @Test
        void probabilisticCuttingOutputIsNotGuaranteedStockForTheNextNode() {
            var recipe = cuttingRecipe(0.35F);
            var handler = new CuttingBoardRecipeHandler();
            var output = handler.getDeclaredOutputs(recipe, RegistryAccess.EMPTY).get(0);
            assertEquals(0L, output.guaranteedMinimum());
            assertEquals(4L, output.maximumAmount());
            assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        }

        private CuttingBoardRecipe cuttingRecipe(float chance) {
            return new CuttingBoardRecipe(ResourceLocation.parse("farmersdelight:cutting/amethyst_block"), "",
                    Ingredient.of(Items.AMETHYST_BLOCK), Ingredient.of(Items.IRON_PICKAXE),
                    NonNullList.of(ChanceResult.EMPTY, new ChanceResult(new ItemStack(Items.AMETHYST_SHARD, 4), chance)), "");
        }
    }
}
