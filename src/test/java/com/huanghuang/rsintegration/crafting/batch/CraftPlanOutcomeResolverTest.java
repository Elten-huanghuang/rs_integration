package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftIngredientPlanMath;
import com.huanghuang.rsintegration.crafting.service.CraftPlanDecisionRules;
import com.huanghuang.rsintegration.crafting.service.CraftPlanOutcomeResolver;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.crafting.service.CraftTerminalSteps;
import com.huanghuang.rsintegration.crafting.service.PreviewBindingCapture;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.recipe.ops.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshotFactory;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

class CraftPlanOutcomeResolverTest extends BootstrapTest {
    @Test
    void confirmedDynamicTerminalUsesTheBoundOutputAndExactMaterialAllocation() {
        ItemStack input = new ItemStack(Items.ENCHANTED_BOOK);
        input.getOrCreateTag().putInt("level", 2);
        ItemStack output = input.copy();
        output.getOrCreateTag().putInt("level", 3);
        ItemStack wrong = input.copy();
        wrong.getOrCreateTag().putInt("level", 1);
        var spec = new IngredientSpec(StrictNBTIngredient.of(input), 1);
        var specs = List.of(ScaledIngredientSpec.of(spec, 1));
        var stock = Map.of(StackKey.of(input, true), 1L, StackKey.of(wrong, true), 9L);
        var allocation = DirectMaterialAllocator.allocateScaledSingleVariant(specs, stock);
        var confirmed = CraftIngredientPlanMath.directTerminalInputGraph(specs, allocation);
        var id = new ResourceLocation("test", "dynamic_terminal");
        var step = CraftTerminalSteps.backgroundPhysicalTerminalStep(id, ModType.GENERIC, false, 1);
        var launched = CraftTerminalSteps.composeBoundTerminal(confirmed, step, output, mock(Recipe.class));
        var node = launched.nodes().get(0);
        assertTrue(ItemStack.isSameItemSameTags(output, node.syntheticOutput()));
        assertEquals(MaterialKey.of(output), node.outputs().get(0).material());
        assertEquals(MaterialKey.of(input), launched.allocations().get(0).material());
    }

    @Test
    void frozenTargetBudgetExhaustionNeverBecomesMissingOrTypedFallback() {
        for (var status : List.of(PureRecipePlanner.Status.SEARCH_LIMIT, PureRecipePlanner.Status.TIME_LIMIT)) {
            var result = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.UNKNOWN, List.of(),
                    List.of(), Map.of(), status, 0, 0, 0);
            assertEquals(CraftPlanDecisionRules.FrozenPlanAssessment.BUDGET_EXHAUSTED,
                    CraftPlanDecisionRules.assessSearchResult(result, Set.of()));
            assertEquals("rsi.plan.failure.complexity_limit", CraftPlanDecisionRules.purePlanningFailureKey(result, Map.of()));
        }
    }

    @Test
    void boundSlotPreviewCannotPublishAfterCancellationOrRecipeRevision() throws InterruptedException {
        var input = new MaterialRef(ResourceLocation.parse("minecraft:raw_iron"), "");
        var output = new MaterialRef(ResourceLocation.parse("minecraft:iron_ingot"), "");
        var root = new RecipeNode(ResourceLocation.parse("test:bound_furnace"), output, 1,
                List.of(new IngredientRef(List.of(input), 1).withSlotBinding(MachineSlotBinding.SHARED_BUFFER)));
        var graph = new ImmutableRecipeGraph(Map.of(output, List.of(root)));
        var player = RsiTestKit.mockEnv().player();
        var playerId = player.getUUID();
        var requests = CraftPlanningRuntime.planRequests();
        var accepted = new AtomicInteger();
        try {
            for (boolean cancel : List.of(false, true)) {
                var callbacks = new LinkedBlockingQueue<Runnable>();
                long generation = requests.begin(playerId);
                var snapshot = PlanningSnapshotFactory.capture(playerId, generation, root.recipeId(),
                        Map.of(new StackKey(Items.RAW_IRON, null), 1L), Map.of(), graph, "", "", false)
                        .withPatternStamp(PatternRequest.open(player, null).stamp());
                requests.submit(snapshot, 1, callbacks::add, 10, completed -> {
                    assertTrue(completed.result().feasible());
                    if (CraftPlanningApplicationService.isSnapshotActive(player, completed.snapshot(), generation)) {
                        accepted.incrementAndGet();
                    }
                }, failure -> {});
                var handoff = callbacks.poll(5, TimeUnit.SECONDS);
                assertNotNull(handoff);
                assertTrue(CraftPlanningApplicationService.isSnapshotActive(player, snapshot, generation));
                if (cancel) assertTrue(requests.cancel(playerId, generation));
                else CraftPlanningRevision.bump();
                handoff.run();
                assertFalse(CraftPlanningApplicationService.isSnapshotActive(player, snapshot, generation));
                requests.complete(playerId, generation);
            }
            assertEquals(0, accepted.get());
        } finally {
            requests.forget(playerId);
        }
    }

    @Test
    void previewUsesTheChosenBindingAndSeparatesAdviceFromBlocking() {
        var registry = new CraftPrerequisiteChecks();
        var dim = ResourceLocation.tryParse("minecraft:the_nether");
        var pos = new BlockPos(1, 64, 2);
        var endpoint = mock(CraftStorageEndpoint.class);
        var binding = new CraftPrerequisiteChecks.Binding(null, null, dim, pos, endpoint);
        var warning = Component.literal("test");
        registry.registerAdvisory((player, recipe, dimension, position) -> {
            assertEquals(dim, dimension);
            assertEquals(pos, position);
            return List.of(warning);
        }, "advisory");
        registry.registerPreview((selected, steps) -> {
            assertSame(endpoint, selected.endpoint());
            return CraftPrerequisiteChecks.Preview.of(List.of(warning), true);
        }, true, "blocking");

        assertEquals(List.of(warning), registry.preview("advisory", binding, List.of()).warnings());
        assertFalse(registry.preview("advisory", binding, List.of()).blocked());
        assertEquals(List.of(warning), registry.preview("blocking", binding, List.of()).warnings());
        assertTrue(registry.preview("blocking", binding, List.of()).blocked());
        assertTrue(registry.checksIntermediate("blocking"));
        assertFalse(registry.checksIntermediate("advisory"));
        assertTrue(registry.preview("unregistered", binding, List.of()).warnings().isEmpty());
    }

    @Test
    void aTemporaryCandidateDoesNotMakeThePreviewPermanentlyBlocked() {
        var binding = new CraftPrerequisiteChecks.Binding(null, null, null, null, null);
        var warning = Component.literal("test");
        var registry = new CraftPrerequisiteChecks();
        registry.registerCandidates("retryable", selected -> new CraftPrerequisiteChecks.CandidateResult(
                List.of(new MachineCandidateView("", 0, 0, 0, ItemStack.EMPTY,
                        MachineCandidateView.State.TEMPORARY, warning)), List.of(warning)));
        registry.registerCandidates("unavailable", selected -> new CraftPrerequisiteChecks.CandidateResult(
                List.of(new MachineCandidateView("", 0, 0, 0, ItemStack.EMPTY,
                        MachineCandidateView.State.INCOMPATIBLE, warning)), List.of(warning)));
        assertTrue(registry.candidates("retryable", binding).noReadyMachine());
        assertFalse(registry.candidates("retryable", binding).blocksPreview());
        assertTrue(registry.candidates("unavailable", binding).blocksPreview());
        assertFalse(registry.candidates("unregistered", binding).noReadyMachine());
    }
    @Test
    void unboundCuttingBoardShortageIsReportedAsABindingBlockedDependency() {
        var strippedLog = new MaterialRef(
                ResourceLocation.parse("minecraft:stripped_oak_log"), "");
        var strippedWood = new MaterialRef(
                ResourceLocation.parse("minecraft:stripped_oak_wood"), "");
        var oakLog = new MaterialRef(ResourceLocation.parse("minecraft:oak_log"), "");
        var cuttingBoard = new RecipeNode(
                ResourceLocation.parse("farmersdelight:cutting/oak_log"),
                strippedLog, 1, List.of(new IngredientRef(List.of(oakLog), 1)),
                "farmersdelight_cutting_board",
                ResourceLocation.parse("farmersdelight:cutting"));
        var unavailable = new RecipeNode(
                ResourceLocation.parse("test:unavailable_cutting"),
                strippedLog, 1, cuttingBoard.inputs(),
                "unavailable_machine", ResourceLocation.parse("test:cutting"));
        var vanillaCrafting = new RecipeNode(
                ResourceLocation.parse("minecraft:stripped_oak_wood"),
                strippedWood, 1, List.of(new IngredientRef(List.of(strippedLog), 1)),
                "generic", ResourceLocation.parse("minecraft:crafting"));
        var graph = new ImmutableRecipeGraph(Map.of(
                strippedLog, List.of(unavailable, cuttingBoard),
                strippedWood, List.of(vanillaCrafting)));

        // 没有绑定砧板时，去皮原木这唯一来源会被过滤并记为 blocked。
        var capture = new PreviewBindingCapture(graph, node -> !node.equals(unavailable),
                node -> node.equals(vanillaCrafting));
        assertTrue(capture.advance(() -> true));
        var filtered = capture.result();
        assertTrue(filtered.blockedOutputIds().contains(strippedLog.itemId()));

        var result = PureRecipePlanner.resolve(filtered.graph(), Map.of(),
                List.of(new IngredientRef(List.of(strippedWood), 1)), 1);

        assertFalse(result.feasible());
        assertTrue(CraftPlanDecisionRules.isBindingBlockedShortage(
                result, filtered.blockedOutputIds()));
        var diagnostics = CraftPlanDecisionRules.blockedDependencyDiagnostics(
                result.missing(), filtered.blockedMachines());
        assertEquals(List.of(IntegrationDiagnostic.bindingBlockedDependency(
                strippedLog.itemId(), "farmersdelight_cutting_board")), diagnostics);
    }

    @Test
    void missingFurnaceMarksOnlyCrackedBricksAndRestockingStillRequiresReplanning() {
        var recipe = ResourceLocation.parse("explorerscompass:explorers_compass");
        var bricks = new ItemStack(Items.CRACKED_STONE_BRICKS, 4);
        var web = new ItemStack(Items.COBWEB, 4);
        var compass = new ItemStack(Items.COMPASS);
        var material = new MaterialRef(ResourceLocation.parse("minecraft:cracked_stone_bricks"), "");
        var demand = new IngredientRef(List.of(material), 1);
        var diagnostics = CraftPlanDecisionRules.blockedDependencyDiagnostics(
                List.of(demand, demand, demand, demand), Map.of(material, "vanilla_furnace"));
        assertEquals(List.of(IntegrationDiagnostic.bindingBlockedDependency(
                material.itemId(), "vanilla_furnace")), diagnostics);
        var step = new PlanStep(recipe, new ItemStack(Items.RECOVERY_COMPASS), 1, List.of(bricks, web, compass));
        var plan = new PlanResponse(false, "", step.output(), List.of(step),
                Map.of(IngredientKey.of(bricks), new PlanResponse.Availability(4, 0, 4),
                        IngredientKey.of(web), new PlanResponse.Availability(4, 4, 0),
                        IngredientKey.of(compass), new PlanResponse.Availability(1, 1, 0)),
                List.of(material.itemId().toString()), recipe.toString(), List.of(), 1,
                PlanOutcome.MISSING_INPUTS, diagnostics);
        var tree = PlanTreeModel.from(plan);
        assertEquals(3, tree.root.children.size());
        var leaf = tree.findByKey(IngredientKey.of(bricks));
        assertNotNull(leaf);
        assertEquals(4, leaf.missingCount);
        assertTrue(leaf.prerequisiteBlocked);
        assertEquals(List.of(diagnostics.get(0).clientMessage()), leaf.warnings);
        assertTrue(tree.findByKey(IngredientKey.of(web)).warnings.isEmpty());
        assertFalse(tree.root.prerequisiteBlocked);
        assertFalse(plan.canConfirmExecution());
        leaf.missingCount = 0;
        assertTrue(tree.updateBindingWarning(leaf));
        assertFalse(leaf.prerequisiteBlocked);
        assertTrue(leaf.warnings.isEmpty());
        assertTrue(plan.requiresMaterialReplan());
        assertFalse(CraftPlanDecisionRules.canExecuteCachedPlan(plan, null));
        leaf.missingCount = 1;
        assertTrue(tree.updateBindingWarning(leaf));
        assertTrue(leaf.prerequisiteBlocked);
    }

    @Test
    void bindingBlockedDependencyDiagnosticKeepsMaterialAndMachineAsStructuredArgs() {
        var diagnostic = IntegrationDiagnostic.bindingBlockedDependency(
                ResourceLocation.parse("minecraft:stripped_oak_log"),
                "farmersdelight_cutting_board");

        assertEquals(IntegrationDiagnosticCode.NO_BOUND_MACHINE, diagnostic.code());
        var contents = assertInstanceOf(TranslatableContents.class,
                diagnostic.clientMessage().getContents());
        assertEquals("rsi.plan.failure.binding_blocked_dependency", contents.getKey());
        assertEquals(2, contents.getArgs().length);
    }

    @Test
    void readyRequiresEveryExecutionPrerequisite() {
        CraftPlanOutcomeResolver.Resolution ready = resolve(
                true, false, false, false, false, false, false, false, false, false);

        assertEquals(PlanOutcome.READY, ready.outcome());
        assertNull(ready.diagnostic());

        assertEquals(PlanOutcome.MISSING_INPUTS,
                resolve(false, false, false, false, false, false, false, false, true, false)
                        .outcome());
        assertEquals(PlanOutcome.RUNTIME_UNAVAILABLE,
                resolve(false, false, false, false, false, false, false, false, false, true)
                        .outcome());
    }

    @Test
    void timeoutPrecedesCycleAndMaterialClassification() {
        CraftPlanOutcomeResolver.Resolution resolution = resolve(
                false, true, true, true, true, true, true, true, true, true);

        assertEquals(PlanOutcome.BUDGET_EXHAUSTED, resolution.outcome());
        assertEquals(IntegrationDiagnosticCode.COMPLEXITY_LIMIT,
                resolution.diagnostic());
    }

    @Test
    void cycleIsReportedInsteadOfHidingItAsMissingInputs() {
        CraftPlanOutcomeResolver.Resolution resolution = resolve(
                false, false, false, false, false, false, true, false, true, false);

        assertEquals(PlanOutcome.CYCLE, resolution.outcome());
        assertEquals(IntegrationDiagnosticCode.CYCLIC_DEPENDENCY,
                resolution.diagnostic());
    }

    @Test
    void bindingAndMachineReadinessKeepTheirOwnDiagnostics() {
        CraftPlanOutcomeResolver.Resolution binding = resolve(
                false, false, false, false, true, true, true, true, true, true);
        assertEquals(IntegrationDiagnosticCode.NO_BOUND_MACHINE, binding.diagnostic());

        CraftPlanOutcomeResolver.Resolution readiness = resolve(
                false, false, false, false, false, true, true, true, true, true);
        assertEquals(IntegrationDiagnosticCode.NO_READY_MACHINE,
                readiness.diagnostic());
    }

    @Test
    void ordinaryShortageAndNbtShortageRemainDistinct() {
        assertEquals(IntegrationDiagnosticCode.NBT_MISMATCH,
                resolve(false, false, false, false, false, false, false, true, true, false)
                        .diagnostic());
        assertEquals(IntegrationDiagnosticCode.MISSING_MATERIALS,
                resolve(false, false, false, false, false, false, false, false, true, false)
                        .diagnostic());
    }

    private static CraftPlanOutcomeResolver.Resolution resolve(
            boolean feasible, boolean timedOutMissingRoute,
            boolean allExecutionMachinesLeased, boolean missingExecutionBinding,
            boolean missingExecutionMachineType, boolean noReadyMachine,
            boolean cyclicFailure, boolean nbtMismatch, boolean materialShortage,
            boolean blockingPrerequisiteFailure) {
        return CraftPlanOutcomeResolver.resolve(
                feasible, timedOutMissingRoute, allExecutionMachinesLeased,
                missingExecutionBinding, missingExecutionMachineType, noReadyMachine,
                cyclicFailure, nbtMismatch, materialShortage,
                blockingPrerequisiteFailure);
    }
}
