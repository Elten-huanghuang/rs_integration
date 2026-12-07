package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.crafting.DirectMaterialAllocator;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import java.util.Map;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
    void dynamicTargetBudgetExhaustionNeverBecomesMissingOrTypedFallback() {
        for (var status : List.of(PureRecipePlanner.Status.SEARCH_LIMIT, PureRecipePlanner.Status.TIME_LIMIT)) {
            var result = new PureRecipePlanner.Result(PureRecipePlanner.Feasibility.UNKNOWN, List.of(),
                    List.of(), Map.of(), status, 0, 0, 0);
            var route = CraftPlanDecisionRules.dynamicTargetRoute(result);
            assertEquals(CraftPlanDecisionRules.PlannerAction.REPORT_FAILURE, route.action());
            assertEquals(CraftPlanDecisionRules.RouteReason.BUDGET_EXHAUSTED, route.reason());
            assertEquals("rsi.plan.failure.complexity_limit", CraftPlanDecisionRules.purePlanningFailureKey(result, Map.of()));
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
