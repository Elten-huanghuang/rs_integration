package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.CollectedOutput;
import com.huanghuang.rsintegration.api.recipe.OutputKind;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.batch.*;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.*;
import com.huanghuang.rsintegration.crafting.runtime.*;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftChain.RetryPreparation;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler.TerminalMode;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.crafting.model.OutputKind.PRIMARY;
import static com.huanghuang.rsintegration.crafting.model.OutputKind.SECONDARY;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AsyncProbabilitySettlementTest extends BootstrapTest {
    @BeforeAll static void config() { RsiTestKit.initModConfigs(); }

    private static OutputDeclaration eggTarget(NodeId n, int qty, double p, boolean targeted) {
        var d = OutputDeclaration.item(new OutputPortId(n, 0), MaterialKey.of(new ItemStack(Items.EGG)), qty, PRIMARY, 0, qty,
                OutputProbability.probabilistic(p, 16, "egg"), false, null);
        return targeted ? d.withTargetProducing(true) : d;
    }

    private static CraftPlanGraph singleNodeGraph(NodeId id, OutputDeclaration out) {
        CraftNode node = new CraftNode(id, id("random"), ModType.GENERIC.id(), id("random"), 3, List.of(), List.of(), false, null, null, List.of(), List.of(out));
        return new CraftPlanGraph(1, List.of(node), List.of(),
                List.of(new RootDemand(Ingredient.of(out.material().toStack(1)), 3L, 0L, out.material().toStack(1),
                        List.of(new RootAllocation(new MaterialSource.ProducerOutput(out.id()), out.material(), 3L)))), List.of(), List.of(id));
    }

    private static RsiTestKit.MockEnv envWithPlayers() {
        var e = RsiTestKit.mockEnv(); when(e.server().getPlayerList()).thenReturn(mock(PlayerList.class)); return e;
    }

    private static ConcurrentNodeExecutor.CompletionStatus attempt(AsyncCraftChain chain, ServerPlayer player,
            NodeAdmissionCoordinator adm, NodeId id, List<MaterialBroker.Request> reqs, List<ItemStack> outputs) {
        var admitted = adm.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(id, reqs)); assertNotNull(admitted); adm.commit(admitted);
        var del = mock(IBatchDelegate.class); var m = mock(MachineOperation.class);
        when(del.machineOperation()).thenReturn(m);
        when(del.outputSource()).thenReturn(p -> OperationOutputSource.Handoff.physical(outputs, null));
        when(m.observe(any())).thenReturn(new MachineOperation.CraftObservation(MachineOperation.CraftPhase.DONE));
        when(del.publishesDeclaredGraphOutputs()).thenReturn(true); when(del.validateExecutionContext(player)).thenReturn(true);
        var rt = new CraftNodeRuntime(id, "target", del, null, admitted, null); rt.setChainContext(chain.virtualInventory(), player);
        var prod = chain.attachGraphAttempt(rt, id); if (prod != null) prod.started();
        assertEquals(ConcurrentNodeExecutor.Observation.SUCCEEDED, rt.observe(), rt::failureReason);
        return chain.completeGraphNode(id, rt);
    }

    @Test void probabilityGraphUsesAdaptiveInputsAndFixedAttemptsKeepTheirOwnCompletionRule() {
        NodeId n = new NodeId(0);
        CraftPlanGraph fixed = singleNodeGraph(n, eggTarget(n, 3, 0.35, false)), targeted = singleNodeGraph(n, eggTarget(n, 3, 0.35, true));
        assertNull(ExecutionEquivalence.projectFlatSteps(fixed).get(0).productionTarget());
        assertTrue(new AsyncCraftChain(UUID.randomUUID(), mock(MinecraftServer.class), null, targeted).isGraphExecution());
        assertEquals(3L, ExecutionEquivalence.projectFlatSteps(targeted).get(0).productionTarget().quantity());
    }

    @Test void randomMissSettlesOperationWhileTheIntermediateTargetStillWaits() {
        NodeId n = new NodeId(0); OutputPortId port = new OutputPortId(n, 0);
        IBatchDelegate del = mock(IBatchDelegate.class); when(del.machineOperation()).thenReturn(mock(MachineOperation.class));
        when(del.publishesDeclaredGraphOutputs()).thenReturn(true);
        CraftNodeRuntime rt = new CraftNodeRuntime(n, "test:random", del, null, null);
        rt.attachOutputs(new NodeOutputAccumulator(List.of(eggTarget(n, 2, 0.35, false))));
        rt.targetCompletion(port, new ProbabilisticProduction(ProductionTarget.of(new ItemStack(Items.EGG), 2), 16), Map.of());
        assertTrue(rt.operationOutputsComplete()); assertFalse(rt.productionTargetComplete()); assertFalse(rt.outputsComplete());
        assertEquals(OperationExecutionKernel.CompletionResult.SUCCEEDED, rt.completeOperation(rt::operationOutputsComplete, () -> {}));
    }

    @Test void retryConsumesItsSupplementalProducerNotAnotherInitialAllocation() {
        NodeId id = new NodeId(0); OutputPortId port = new OutputPortId(id, 0); InputPortId in = new InputPortId(id, 0);
        MaterialKey paper = MaterialKey.of(new ItemStack(Items.PAPER)), egg = MaterialKey.of(new ItemStack(Items.EGG));
        var init = new MaterialSource.InitialPool(paper);
        var node = new CraftNode(id, id("eggs"), ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null,
                List.of(new InputDemand(in, Ingredient.of(Items.PAPER), 1, DemandRole.CONSUMED, paper.toStack(1))), List.of(eggTarget(id, 2, 0.35, true)));
        var graph = new CraftPlanGraph(1, List.of(node), List.of(new MaterialAllocation(new AllocationId(0), in, init, paper, 1)),
                List.of(new RootDemand(Ingredient.of(Items.EGG), 2, 0, egg.toStack(1), List.of(new RootAllocation(new MaterialSource.ProducerOutput(port), egg, 2))),
                        new RootDemand(Ingredient.of(Items.PAPER), 1, 0, paper.toStack(1), List.of(new RootAllocation(init, paper, 1)))), List.of(), List.of(id));
        var env = envWithPlayers(); var chain = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, graph);
        DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler"); MaterialBroker broker = RsiTestKit.getField(chain, "graphMaterials");
        NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        var acc = mock(RuntimeMaterialAccount.class); RsiTestKit.setField(chain, "materialAccount", acc);
        when(acc.heldMaterials()).thenReturn(Map.of(StackKey.of(paper.toStack(1), true), 1L));
        when(acc.ensureSupplement(anyMap(), anyList(), anyMap(), eq(StockSnapshot.EMPTY), eq(env.player()), any(), any())).thenReturn(true);
        sched.claim(id);
        assertEquals(ConcurrentNodeExecutor.CompletionStatus.RETRY, attempt(chain, env.player(), adm, id, List.of(new MaterialBroker.Request(init, paper, 1)), List.of()));
        assertEquals(0L, broker.available(init, paper)); sched.releaseClaim(id); sched.claim(id);
        var sup = new CraftPlanGraph(1, List.of(new CraftNode(id, id("paper"), ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null, List.of(), List.of(OutputDeclaration.item(port, paper, 1, PRIMARY)))),
                List.of(), List.of(new RootDemand(Ingredient.of(Items.PAPER), 1, 0, paper.toStack(1), List.of(new RootAllocation(new MaterialSource.ProducerOutput(port), paper, 1)))), List.of(), List.of(id));
        var replies = new LinkedHashMap<NodeId, Consumer<SupplementalPlanningPort.Result>>(); var allowed = new AtomicBoolean(true);
        RsiTestKit.setField(chain, "dispatchAllowed", (BooleanSupplier) allowed::get);
        chain.setSupplementalPlanning((a, req, rep) -> { assertEquals(req.held(), req.protectedHeld()); assertTrue(req.excluded().contains(node.recipeId())); replies.put(req.nodeId(), rep); return () -> {}; });
        for (int t = 0; t < 2; t++) {
            assertEquals(RetryPreparation.PLANNING, chain.prepareRetryRound(id, env.player())); sched.releaseClaim(id);
            assertEquals(List.of(id), sched.nodeOrder()); assertEquals(DagScheduler.NodeState.READY, sched.state(id));
            verify(acc, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any()); sched.claim(id);
        }
        allowed.set(false); replies.remove(id).accept(new SupplementalPlanningPort.Result(SupplementalPlanningPort.Status.READY, sup, StockSnapshot.EMPTY, () -> true));
        assertEquals(RetryPreparation.PLANNING, chain.prepareRetryRound(id, env.player()));
        verify(acc, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any()); assertEquals(List.of(id), sched.nodeOrder());
        sched.releaseClaim(id); allowed.set(true); sched.claim(id);
        assertEquals(RetryPreparation.WAITING_DEPENDENCIES, chain.prepareRetryRound(id, env.player())); sched.releaseClaim(id);
        assertEquals(DagScheduler.NodeState.BLOCKED, sched.state(id));
        var extra = sched.claimReady(1).get(0); assertNotEquals(id, extra);
        var produced = new MaterialSource.ProducerOutput(new OutputPortId(extra, 0));
        broker.publishActual(produced, paper, paper.toStack(1)); sched.succeed(extra); sched.claim(id);
        assertEquals(RetryPreparation.READY, chain.prepareRetryRound(id, env.player()));
        verify(acc, times(1)).ensureSupplement(anyMap(), anyList(), anyMap(), any(), eq(env.player()), any(), any());
        Map<NodeId, List<MaterialBroker.Request>> reqs = RsiTestKit.getField(chain, "graphRequests");
        assertEquals(List.of(new MaterialBroker.Request(produced, paper, 1)), reqs.get(id));
        assertEquals(ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED, attempt(chain, env.player(), adm, id, reqs.get(id), List.of(egg.toStack(2))));
        sched.succeed(id); assertTrue(sched.allSucceeded()); assertEquals(2L, chain.outputProgress().completed());
        assertEquals(0L, broker.outstanding(produced, paper));
        assertEquals(2, broker.drainAvailableProducerAssets().stream().mapToInt(ItemStack::getCount).sum());
        assertTrue(broker.drainAvailableProducerAssets().isEmpty());
    }

    @ParameterizedTest @EnumSource(TerminalMode.class)
    void terminalCompletionUsesItsOwnContractAndCancellationStopsFurtherDispatch(TerminalMode mode) {
        NodeId id = new NodeId(0);
        var graph = mode == TerminalMode.SIDE_EFFECT
                ? new CraftPlanGraph(1, List.of(new CraftNode(id, ResourceLocation.parse("test:effect"), ModType.GENERIC.id(), null, 3, List.of(), List.of(), false, null, null, List.of(), List.of())), List.of(), List.of(), List.of(), List.of(id))
                : singleNodeGraph(id, eggTarget(id, 3, 0.35, mode == TerminalMode.ACTUAL_OUTPUT));
        var env = envWithPlayers(); var chain = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, graph);
        DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler"); NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        sched.claim(id); var st = attempt(chain, env.player(), adm, id, List.of(), List.of());
        if (mode == TerminalMode.ACTUAL_OUTPUT) {
            assertEquals(ConcurrentNodeExecutor.CompletionStatus.RETRY, st); sched.releaseClaim(id);
            chain.cancel("test", Component.translatable("rsi.plan.failure.planning_cancelled"));
            assertEquals(RetryPreparation.FAILED, chain.prepareRetryRound(id, env.player()));
        } else {
            assertEquals(ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED, st);
            var pend = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, graph);
            assertEquals(1, ((DagScheduler) RsiTestKit.getField(pend, "graphScheduler")).readyCount());
            pend.cancel("test", Component.translatable("rsi.plan.failure.planning_cancelled")); assertTrue(pend.isDone());
            clearInvocations(env.server()); assertTrue(pend.tick()); verifyNoInteractions(env.server());
        }
        assertTrue(chain.virtualInventory().isEmpty());
    }

    private final class CompetingRetries {
        final ServerPlayer player; final RuntimeMaterialAccount account = mock(RuntimeMaterialAccount.class);
        final MaterialKey paper = MaterialKey.of(new ItemStack(Items.PAPER)); final MaterialSource.InitialPool pool = new MaterialSource.InitialPool(paper);
        final AsyncCraftChain chain; final DagScheduler scheduler; final MaterialBroker broker;
        final NodeId first = new NodeId(0), second = new NodeId(1);
        final Map<NodeId, Consumer<SupplementalPlanningPort.Result>> replies = new LinkedHashMap<>();

        CompetingRetries() {
            var env = envWithPlayers(); player = env.player();
            List<CraftNode> nodes = new ArrayList<>(); List<RootDemand> roots = new ArrayList<>(); List<MaterialAllocation> allocs = new ArrayList<>();
            for (var n : List.of(first, second)) {
                var egg = MaterialKey.of(new ItemStack(Items.EGG)); var port = new OutputPortId(n, 0); var slot = new InputPortId(n, 0);
                nodes.add(new CraftNode(n, ResourceLocation.parse("test:target_" + n.value()), ModType.GENERIC.id(), null, 1, List.of(), List.of(), false, null, null,
                        List.of(new InputDemand(slot, Ingredient.of(Items.PAPER), 1, DemandRole.CONSUMED, paper.toStack(1))), List.of(eggTarget(n, 2, 0.35, true))));
                allocs.add(new MaterialAllocation(new AllocationId(n.value()), slot, pool, paper, 1));
                roots.add(new RootDemand(Ingredient.of(Items.EGG), 2, 0, egg.toStack(1), List.of(new RootAllocation(new MaterialSource.ProducerOutput(port), egg, 2))));
            }
            chain = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, new CraftPlanGraph(1, nodes, allocs, roots, List.of(), List.of(first, second)));
            chain.setSupplementalPlanning((a, req, rep) -> { replies.put(req.nodeId(), rep); return () -> {}; });
            scheduler = RsiTestKit.getField(chain, "graphScheduler"); broker = RsiTestKit.getField(chain, "graphMaterials");
            NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
            RsiTestKit.setField(chain, "materialAccount", account);
            for (var n : List.of(first, second)) {
                scheduler.claim(n); assertEquals(ConcurrentNodeExecutor.CompletionStatus.RETRY, attempt(chain, player, adm, n, List.of(new MaterialBroker.Request(pool, paper, 1)), List.of()));
                scheduler.releaseClaim(n);
            }
            assertEquals(0, broker.outstanding(pool, paper));
        }
        RetryPreparation slice(NodeId n, int checks) {
            var rem = new AtomicInteger(checks); RsiTestKit.setField(chain, "dispatchAllowed", (BooleanSupplier) () -> rem.getAndDecrement() > 0);
            scheduler.claim(n); try { return chain.prepareRetryRound(n, player); } finally { scheduler.releaseClaim(n); }
        }
        void complete(NodeId n) {
            var root = new RootDemand(Ingredient.of(Items.PAPER), 1, 0, paper.toStack(1), List.of(new RootAllocation(pool, paper, 1)));
            replies.remove(n).accept(new SupplementalPlanningPort.Result(SupplementalPlanningPort.Status.READY, new CraftPlanGraph(1, List.of(), List.of(), List.of(root), List.of(), List.of()), StockSnapshot.EMPTY, () -> true));
        }
        RetryPreparation finishSearch(NodeId n) {
            for (int t = 0; t < 100; t++) { var r = slice(n, 10000); if (r != RetryPreparation.PLANNING) return r; }
            throw new AssertionError("did not finish");
        }
    }

    @Test void competingSearchesRecheckTheSingleSurplusAndDoNotChargeTwice() {
        var f = new CompetingRetries(); f.chain.virtualInventory().add(f.paper.toStack(1)); var held = new AtomicInteger();
        when(f.account.heldMaterials()).thenAnswer(c -> held.get() == 0 ? Map.of() : Map.of(StackKey.of(f.paper.toStack(1), true), (long) held.get()));
        doAnswer(c -> { held.addAndGet(c.getArgument(0, ItemStack.class).getCount()); return null; }).when(f.account).add(any(ItemStack.class));
        when(f.account.ensureSupplement(anyMap(), anyList(), anyMap(), any(), eq(f.player), any(), any())).thenAnswer(c -> c.<Map<MaterialKey, Long>>getArgument(0).getOrDefault(f.paper, 0L) <= held.get());
        try (var idx = mockStatic(RecipeIndex.class); var src = mockStatic(MaterialSources.class)) {
            for (int t = 0; t < 2; t++) for (var id : List.of(f.first, f.second)) assertEquals(RetryPreparation.PLANNING, f.slice(id, 2));
            assertEquals(1, f.chain.virtualInventory().get(0).getCount());
            verify(f.account, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any());
            f.complete(f.first); f.complete(f.second);
            assertEquals(RetryPreparation.READY, f.finishSearch(f.first)); assertEquals(RetryPreparation.READY, f.slice(f.first, 10000));
            assertEquals(1, held.get()); assertTrue(f.chain.virtualInventory().isEmpty());
            assertEquals(RetryPreparation.WAITING_MATERIALS, f.finishSearch(f.second));
            verify(f.account).ensureSupplement(eq(Map.of(f.paper, 0L)), anyList(), anyMap(), any(), eq(f.player), any(), any());
            verify(f.account).ensureSupplement(eq(Map.of(f.paper, 2L)), anyList(), anyMap(), any(), eq(f.player), any(), any());
            verify(f.account, times(1)).add(any(ItemStack.class)); assertEquals(1, f.broker.outstanding(f.pool, f.paper));
            assertEquals(List.of(f.first, f.second), f.scheduler.nodeOrder());
        }
    }

    @Test void cancellingSuspendedSearchDropsContinuationWithoutMaterialAdmission() {
        var f = new CompetingRetries();
        try (var idx = mockStatic(RecipeIndex.class); var src = mockStatic(MaterialSources.class)) {
            assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 2)); f.chain.cancel("test", Component.literal("test")); f.complete(f.first);
            assertTrue(f.chain.isDone()); assertEquals(RetryPreparation.FAILED, f.chain.prepareRetryRound(f.first, f.player));
            assertTrue(((Map<?, ?>) RsiTestKit.getField(f.chain, "supplementalSearches")).isEmpty());
            verify(f.account, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any());
            verify(f.account, never()).add(any(ItemStack.class)); assertEquals(0, f.broker.outstanding(f.pool, f.paper));
            assertEquals(List.of(f.first, f.second), f.scheduler.nodeOrder());
        }
    }

    @Test void previousRoundAndPreviousRevisionCannotPublishMaterialLots() {
        var f = new CompetingRetries(); assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 10000));
        var old = f.replies.remove(f.first);
        ((Map<NodeId, TargetNodeProduction>) RsiTestKit.getField(f.chain, "productionAttempts")).get(f.first).next();
        assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 10000));
        old.accept(SupplementalPlanningPort.Result.of(SupplementalPlanningPort.Status.MISSING));
        assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 10000));
        try (var rev = mockStatic(CraftPlanningRevision.class, CALLS_REAL_METHODS)) {
            rev.when(() -> CraftPlanningRevision.isCurrent(anyLong())).thenReturn(false); f.complete(f.first);
            assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 10000));
        }
        verify(f.account, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any());
        assertEquals(0L, f.broker.outstanding(f.pool, f.paper)); assertEquals(List.of(f.first, f.second), f.scheduler.nodeOrder());
    }

    @Test void retryReportsSearchLimitSeparatelyFromConfirmedShortage() {
        var f = new CompetingRetries();
        assertEquals(RetryPreparation.PLANNING, f.slice(f.first, 10000)); assertEquals(RetryPreparation.PLANNING, f.slice(f.second, 10000));
        f.replies.get(f.first).accept(SupplementalPlanningPort.Result.of(SupplementalPlanningPort.Status.BUDGET));
        f.replies.get(f.second).accept(SupplementalPlanningPort.Result.of(SupplementalPlanningPort.Status.MISSING));
        assertEquals(RetryPreparation.FAILED, f.slice(f.first, 10000)); assertEquals(RetryPreparation.FAILED, f.slice(f.second, 10000));
        assertEquals(Map.of(f.first, CraftFailureCode.TIMEOUT, f.second, CraftFailureCode.PRODUCTION_TARGET_UNMET), RsiTestKit.getField(f.chain, "graphFailureCodes"));
        verify(f.account, never()).ensureSupplement(anyMap(), anyList(), anyMap(), any(), any(), any(), any());
    }

    @Test void machineReceivesTheDeclaredFluidIdentityNotItsDisplayItem() {
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1)); NodeId id = new NodeId(0);
        var decl = new OutputDeclaration(new OutputPortId(id, 0), MaterialKey.of(new ItemStack(Items.PAPER)), 3, PRIMARY, 0, 3, OutputProbability.probabilistic(0.5, 16, "water"), false, null, water, true);
        var del = mock(AbstractBatchDelegate.class);
        new AsyncCraftChain(UUID.randomUUID(), mock(MinecraftServer.class), null, singleNodeGraph(id, decl)).configureNodeTarget(id, del);
        verify(del).setTargetResource(water);
    }

    @Test void observedAndDeliveredFluidCountTowardsTargetWithoutMintingPhysicalTokens() {
        var water = IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1));
        var prog = new ProbabilisticProduction(ProductionTarget.of(water, 750), 2);
        IBatchDelegate del = mock(IBatchDelegate.class, withSettings().extraInterfaces(ProductionEvidence.class));
        when(del.machineOperation()).thenReturn(mock(MachineOperation.class));
        var ev = ProductionEvidence.from(del);
        when(ev.takeDelivered()).thenReturn(List.of(new CollectedOutput(water, 500, OutputKind.PRIMARY, id("water"))), List.of());
        when(ev.takeObserved()).thenReturn(List.of(), List.of(new CollectedOutput(water, 250, OutputKind.PRIMARY, id("water"))));
        var rt = new CraftNodeRuntime(new NodeId(0), "fluid", del, null, null);
        rt.targetCompletion(new OutputPortId(new NodeId(0), 0), prog, Map.of());
        prog.started(); assertTrue(rt.drainIncrementalOutputs().isEmpty()); assertEquals(500, prog.produced()); assertFalse(rt.productionTargetComplete());
        prog.started(); assertTrue(rt.drainIncrementalOutputs().isEmpty()); assertTrue(rt.productionTargetComplete());
        assertEquals(1, rt.drainDeliveredReports().size()); assertFalse(prog.hasAttemptBudget());
    }

    @Test void earlyHitStillOwesGuaranteedByproductsAndAMissingRoundFails() {
        NodeId id = new NodeId(0); MaterialKey egg = MaterialKey.of(new ItemStack(Items.EGG)), paper = MaterialKey.of(new ItemStack(Items.PAPER));
        var tgt = eggTarget(id, 2, 0.5, true); var side = OutputDeclaration.item(new OutputPortId(id, 1), paper, 2, SECONDARY);
        var graph = new CraftPlanGraph(1, List.of(new CraftNode(id, id("side"), ModType.GENERIC.id(), null, 2, List.of(), List.of(), false, null, null, List.of(), List.of(tgt, side))),
                List.of(), List.of(new RootDemand(Ingredient.of(Items.EGG), 2, 0, egg.toStack(1), List.of(new RootAllocation(new MaterialSource.ProducerOutput(tgt.id()), egg, 2)))), List.of(), List.of(id));
        var env = envWithPlayers();
        for (boolean ok : List.of(true, false)) {
            var chain = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, graph);
            DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler"); NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
            sched.claim(id); assertEquals(ConcurrentNodeExecutor.CompletionStatus.RETRY, attempt(chain, env.player(), adm, id, List.of(), List.of(egg.toStack(2), paper.toStack(1))));
            sched.releaseClaim(id); sched.claim(id); assertEquals(RetryPreparation.READY, chain.prepareRetryRound(id, env.player()));
            assertEquals(ok ? ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED : ConcurrentNodeExecutor.CompletionStatus.FAILED,
                    attempt(chain, env.player(), adm, id, List.of(), ok ? List.of(paper.toStack(1)) : List.of()));
        }
    }

    @Test void repeatedMissesFailAtTheAttemptLimitWithoutPublishingNominalOutput() {
        NodeId id = new NodeId(0); var tgt = eggTarget(id, 3, 0.35, true); var graph = singleNodeGraph(id, tgt);
        var env = envWithPlayers(); var chain = new AsyncCraftChain(UUID.randomUUID(), env.server(), null, graph);
        DagScheduler sched = RsiTestKit.getField(chain, "graphScheduler"); NodeAdmissionCoordinator adm = RsiTestKit.getField(chain, "graphAdmissions");
        int limit = CraftExecutionPolicy.probabilityAttemptLimit(ExecutionEquivalence.projectStep(graph.nodes().get(0)));
        for (int n = 1; n <= limit; n++) {
            sched.claim(id); assertEquals(RetryPreparation.READY, chain.prepareRetryRound(id, env.player()));
            var res = attempt(chain, env.player(), adm, id, List.of(), n == 1 ? List.of(new ItemStack(Items.EGG)) : List.of());
            if (n < limit) { assertEquals(ConcurrentNodeExecutor.CompletionStatus.RETRY, res); sched.releaseClaim(id); }
            else { assertEquals(ConcurrentNodeExecutor.CompletionStatus.FAILED, res); sched.fail(id); }
        }
        assertTrue(sched.isStopping()); assertEquals(1L, chain.outputProgress().completed());
    }
}
