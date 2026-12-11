package com.huanghuang.rsintegration.crafting.simulation;

import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.runtime.TerminationCoordinator;
import com.huanghuang.rsintegration.crafting.runtime.TerminationService;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Deterministic end-to-end fault simulations for the asynchronous craft primitives. */
class AsyncCraftFailureSimulationTest extends BootstrapTest {
    private enum Outcome { SUCCEEDED, CANCELLED, FAILED, OFFLINE, TIMED_OUT }

    private record Scenario(int workTicks, boolean failOnStart, boolean outputOccupied, long deadlineTick) {
        static Scenario normal(int workTicks) { return new Scenario(workTicks, false, false, Long.MAX_VALUE); }
        static Scenario failingAtStart() { return new Scenario(1, true, false, Long.MAX_VALUE); }
        static Scenario withOccupiedOutput() { return new Scenario(1, false, true, Long.MAX_VALUE); }
        Scenario withDeadline(long d) { return new Scenario(workTicks, failOnStart, outputOccupied, d); }
    }

    @Test void cancellationBeforeStartReleasesReservationAndRollsBackStartBudget() {
        var sim = new Simulation(Scenario.normal(4));
        sim.cancel("cancelled before delegate start");
        sim.assertTerminal(Outcome.CANCELLED);
        assertEquals(List.of(FakeDelegate.State.STARTING, FakeDelegate.State.FAILED), sim.delegate.history());
        assertEquals(0, sim.craftBudget.starts()); assertEquals(1, sim.report.preStartOperations());
    }

    @Test void failureAfterMaterialCommitButBeforeMachineWorkingRefundsOnce() {
        var sim = new Simulation(Scenario.failingAtStart()); sim.runner.runNextTick();
        sim.assertTerminal(Outcome.FAILED);
        assertEquals(List.of(FakeDelegate.State.STARTING, FakeDelegate.State.FAILED), sim.delegate.history());
        assertEquals(1, sim.refundCount); assertEquals(1, sim.report.inFlightOperations());
    }

    @Test void destroyingMachineWhileWorkingStopsTheNodeAndRefundsOnce() {
        var sim = new Simulation(Scenario.normal(10)); sim.runner.runNextTick();
        assertEquals(FakeDelegate.State.WORKING, sim.delegate.state);
        sim.delegate.machineAlive = false; sim.runner.runNextTick();
        sim.assertTerminal(Outcome.FAILED);
        assertEquals(List.of(FakeDelegate.State.STARTING, FakeDelegate.State.WORKING, FakeDelegate.State.FAILED), sim.delegate.history());
        assertEquals(1, sim.refundCount);
    }

    @Test void playerGoingOfflineStopsWorkingWithoutAnotherDelegateTick() {
        var sim = new Simulation(Scenario.normal(10)); sim.runner.runNextTick(); int before = sim.delegate.workTicks;
        sim.playerOnline = false; sim.runner.runNextTick();
        sim.assertTerminal(Outcome.OFFLINE); assertEquals(before, sim.delegate.workTicks);
        assertEquals(TerminationCoordinator.Cause.OFFLINE, sim.report.cause());
    }

    @Test void timeoutUsesVirtualTicksAndNeverWaitsOnWallClock() {
        var sim = new Simulation(Scenario.normal(100).withDeadline(3)); sim.runner.runTicks(3);
        sim.assertTerminal(Outcome.TIMED_OUT); assertEquals(1, sim.delegate.workTicks); assertEquals("timeout", sim.report.reason());
    }

    @Test void occupiedOutputSlotRejectsStartAndRefundsCommittedMaterial() {
        var sim = new Simulation(Scenario.withOccupiedOutput()); sim.runner.runNextTick();
        sim.assertTerminal(Outcome.FAILED);
        assertEquals(List.of(FakeDelegate.State.STARTING, FakeDelegate.State.FAILED), sim.delegate.history());
        assertEquals(1, sim.refundCount);
    }

    @Test void completionAndCancellationInTheSameTickPublishOnlyTheFirstTerminal() {
        var s1 = new Simulation(Scenario.normal(100)); s1.runner.runNextTick();
        long t1 = s1.runner.tick + 1;
        s1.runner.scheduleAt(t1, s1.delegate::completeNow); s1.runner.scheduleAt(t1, () -> s1.cancel("same tick"));
        s1.runner.runNextTick(); s1.assertTerminal(Outcome.SUCCEEDED);
        assertEquals(MaterialBroker.ReservationState.SETTLED, s1.reservationState());

        var s2 = new Simulation(Scenario.normal(100)); s2.runner.runNextTick();
        long t2 = s2.runner.tick + 1;
        s2.runner.scheduleAt(t2, () -> s2.cancel("same tick")); s2.runner.scheduleAt(t2, s2.delegate::completeNow);
        s2.runner.runNextTick(); s2.assertTerminal(Outcome.CANCELLED);
        assertEquals(MaterialBroker.ReservationState.REFUNDED, s2.reservationState());
    }

    @Test void duplicateAndConflictingTerminalCallbacksAreIdempotent() {
        var sim = new Simulation(Scenario.failingAtStart()); sim.runner.runNextTick();
        sim.delegate.replayTerminal(FakeDelegate.State.FAILED); sim.delegate.replayTerminal(FakeDelegate.State.DONE);
        sim.cancel("late cancellation"); sim.assertTerminal(Outcome.FAILED);
        assertEquals(1, sim.refundCount); assertEquals(1, sim.terminalPublications);
    }

    private static final class Simulation {
        private static final NodeId NODE = new NodeId(0);
        private static final UUID CRAFT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
        final DeterministicTickRunner runner = new DeterministicTickRunner();
        final AssetLedger assets = new AssetLedger(1);
        final MachineLeaseRegistry machines = new MachineLeaseRegistry();
        final CaptureLeaseRegistry captures = new CaptureLeaseRegistry();
        final OperationBudget globalBudget = new OperationBudget(1, 8), craftBudget = new OperationBudget(1, 8);
        final MaterialBroker broker = new MaterialBroker();
        final DagScheduler scheduler = new DagScheduler(singleNodeGraph());
        final NodeAdmissionCoordinator admissions = new NodeAdmissionCoordinator(scheduler, broker);
        final OperationExecutionKernel kernel = new OperationExecutionKernel(new OperationResourceCoordinator(machines, captures, globalBudget));
        final MaterialKey input = MaterialKey.of(new ItemStack(Items.IRON_INGOT)), output = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
        final MaterialSource.InitialPool inputSource = new MaterialSource.InitialPool(input);
        final MaterialSource.ProducerOutput outputSource = new MaterialSource.ProducerOutput(new OutputPortId(NODE, 0));
        final Scenario scenario; final FakeDelegate delegate;
        NodeAdmissionCoordinator.Admission admission; OperationExecutionKernel.Session session;
        Outcome outcome; TerminationCoordinator.Report report;
        boolean playerOnline = true; int refundCount, terminalPublications;

        Simulation(Scenario scenario) {
            this.scenario = scenario;
            this.delegate = new FakeDelegate(scenario.workTicks(), scenario.failOnStart(), scenario.outputOccupied(), this::onDelegateTerminal);
            broker.publish(inputSource, input, 1);
            scheduler.claim(NODE);
            admission = admissions.tryAdmitClaimed(new NodeAdmissionCoordinator.Candidate(NODE, List.of(new MaterialBroker.Request(inputSource, input, 1))));
            assertNotNull(admission);
            ResourceLocation ow = ResourceLocation.parse("minecraft:overworld");
            session = kernel.tryPrepare(CRAFT_ID, NODE, 0, craftBudget,
                    new MachineLeaseRegistry.MachineKey(ow, new BlockPos(0, 64, 0), "simulation_machine"),
                    new OperationResourceCoordinator.CaptureRequest(ow, new AABB(0, 64, 0, 1, 65, 1), output.toStack(1)));
            assertNotNull(session); runner.scheduleNext(this::attemptStart);
        }

        private void attemptStart() {
            if (outcome != null) return;
            assertTrue(session.commit(() -> { admissions.commit(admission); assets.moveInventoryToMachine(); return true; }));
            session.tryStart(delegate::start);
            if (outcome == null && delegate.state == FakeDelegate.State.WORKING) runner.scheduleNext(this::pumpWorkingDelegate);
        }

        private void pumpWorkingDelegate() {
            if (outcome != null) return;
            if (!playerOnline) { terminate(Outcome.OFFLINE, TerminationCoordinator.Cause.OFFLINE, "player offline"); return; }
            if (runner.tick >= scenario.deadlineTick()) { terminate(Outcome.TIMED_OUT, TerminationCoordinator.Cause.FAILURE, "timeout"); return; }
            delegate.tick();
            if (outcome == null && delegate.state == FakeDelegate.State.WORKING) runner.scheduleNext(this::pumpWorkingDelegate);
        }

        void cancel(String reason) { terminate(Outcome.CANCELLED, TerminationCoordinator.Cause.CANCELLED, reason); }

        private void onDelegateTerminal(FakeDelegate.State state) {
            if (outcome != null) return;
            if (state == FakeDelegate.State.DONE) {
                assertEquals(OperationExecutionKernel.CompletionResult.SUCCEEDED, session.complete(() -> true, () -> admissions.settleMaterial(admission)));
                broker.publish(outputSource, output, 1);
                assertEquals(1, broker.drainAvailable(outputSource, output, 1).stream().mapToInt(ItemStack::getCount).sum());
                assets.moveMachineToDelivered(); scheduler.succeed(NODE);
                outcome = Outcome.SUCCEEDED; terminalPublications++; session.close(); scheduler.stopScheduling(); runner.stop();
            } else if (state == FakeDelegate.State.FAILED) {
                terminate(Outcome.FAILED, TerminationCoordinator.Cause.FAILURE, delegate.failureReason);
            }
        }

        private void terminate(Outcome term, TerminationCoordinator.Cause cause, String reason) {
            if (outcome != null) return;
            outcome = term; terminalPublications++; delegate.abortWithoutCallback();
            report = new TerminationService().terminate(CRAFT_ID, cause, reason, TerminationService.Policy.REFUND_AND_DELIVER, new TerminationService.Actions() {
                @Override public void classify(TerminationService.Session t) {
                    t.classify(switch (session.terminalClass()) {
                        case PRE_START -> TerminationCoordinator.OperationState.PRE_START;
                        case IN_FLIGHT -> TerminationCoordinator.OperationState.IN_FLIGHT;
                        case SETTLED -> TerminationCoordinator.OperationState.SETTLED;
                    });
                }
                @Override public void cleanupGraph() {
                    session.drainCapture(); session.close(); scheduler.stopScheduling();
                    for (NodeId r : List.copyOf(scheduler.runningNodes())) {
                        if (term == Outcome.FAILED || term == Outcome.TIMED_OUT) scheduler.fail(r); else scheduler.releaseClaim(r);
                    }
                }
                @Override public void recoverGraphSurplus() {}
                @Override public void refundLedger() {
                    var st = reservationState();
                    if (st == MaterialBroker.ReservationState.RESERVED) admissions.releaseMaterial(admission);
                    else if (st == MaterialBroker.ReservationState.COMMITTED) { admissions.refundCommittedMaterial(admission); assets.moveMachineToInventory(); refundCount++; }
                }
                @Override public void deliverSettledAssets() {}
                @Override public void closeLedger() {}
                @Override public void notifyOwner() {}
            });
            runner.stop();
        }

        MaterialBroker.ReservationState reservationState() { return broker.state(admission.materialToken()); }

        void assertTerminal(Outcome exp) {
            assertEquals(exp, outcome); assertEquals(1, assets.total()); assertTrue(refundCount <= 1);
            assertEquals(0, machines.size()); assertEquals(0, captures.size()); assertEquals(0, CraftOutputInterceptor.activeZoneCount());
            assertEquals(0, craftBudget.active()); assertEquals(0, globalBudget.active()); assertEquals(1, terminalPublications);
            assertEquals(0, broker.heldBy(NODE)); assertTrue(scheduler.isStopping()); assertTrue(scheduler.isDrained());
            assertEquals(0, scheduler.readyCount()); assertEquals(0, runner.pendingTasks());
            if (exp == Outcome.SUCCEEDED) { assertEquals(0, assets.inventory); assertEquals(1, assets.delivered); assertEquals(0, broker.available(inputSource, input)); }
            else { assertEquals(1, assets.inventory); assertEquals(0, assets.delivered); assertEquals(1, broker.available(inputSource, input)); assertNotNull(report); assertTrue(report.clean(), report.toString()); }
            int wt = delegate.workTicks; runner.runTicks(3); assertEquals(wt, delegate.workTicks); assertEquals(0, runner.pendingTasks());
        }

        private static CraftPlanGraph singleNodeGraph() {
            MaterialKey in = MaterialKey.of(new ItemStack(Items.IRON_INGOT)), out = MaterialKey.of(new ItemStack(Items.GOLD_INGOT));
            InputPortId ip = new InputPortId(NODE, 0); OutputPortId op = new OutputPortId(NODE, 0);
            ResourceLocation sim = ResourceLocation.parse("test:simulation");
            CraftNode n = new CraftNode(NODE, sim, "generic", sim, 1, List.of(), List.of(), false, null, null,
                    List.of(new InputDemand(ip, Ingredient.of(in.toStack(1)), 1, DemandRole.CONSUMED, in.toStack(1))),
                    List.of(OutputDeclaration.item(op, out, 1, OutputKind.PRIMARY)));
            return new CraftPlanGraph(1, List.of(n), List.of(new MaterialAllocation(new AllocationId(0), ip, new MaterialSource.InitialPool(in), in, 1)),
                    List.of(new RootDemand(Ingredient.of(out.toStack(1)), 1, 0, out.toStack(1), List.of(new RootAllocation(new MaterialSource.ProducerOutput(op), out, 1)))),
                    List.of(), List.of(NODE));
        }
    }

    private static final class DeterministicTickRunner {
        final Map<Long, List<Runnable>> tasks = new TreeMap<>(); long tick; boolean stopped;
        void scheduleNext(Runnable r) { scheduleAt(tick + 1, r); }
        void scheduleAt(long t, Runnable r) {
            if (stopped) return;
            if (t <= tick) throw new IllegalArgumentException("must target future tick");
            tasks.computeIfAbsent(t, k -> new ArrayList<>()).add(r);
        }
        void runNextTick() { tick++; List<Runnable> cur = tasks.remove(tick); if (cur != null) for (Runnable r : List.copyOf(cur)) r.run(); }
        void runTicks(int n) { for (int i = 0; i < n; i++) runNextTick(); }
        int pendingTasks() { return tasks.values().stream().mapToInt(List::size).sum(); }
        void stop() { stopped = true; tasks.clear(); }
    }

    private static final class AssetLedger {
        int inventory, machine, delivered;
        AssetLedger(int inv) { inventory = inv; }
        void moveInventoryToMachine() { assertEquals(1, inventory); inventory--; machine++; }
        void moveMachineToInventory() { assertEquals(1, machine); machine--; inventory++; }
        void moveMachineToDelivered() { assertEquals(1, machine); machine--; delivered++; }
        int total() { return inventory + machine + delivered; }
    }

    private static final class FakeDelegate {
        enum State { STARTING, WORKING, DONE, FAILED }
        final int requiredWorkTicks; final boolean failOnStart, outputOccupied; final java.util.function.Consumer<State> listener;
        final List<State> history = new ArrayList<>(); State state = State.STARTING; boolean machineAlive = true; int workTicks; String failureReason = "delegate failed";
        FakeDelegate(int req, boolean failStart, boolean occ, java.util.function.Consumer<State> l) {
            requiredWorkTicks = req; failOnStart = failStart; outputOccupied = occ; listener = l; history.add(State.STARTING);
        }
        boolean start() {
            if (failOnStart) { fail("machine rejected start"); return false; }
            if (outputOccupied) { fail("output slot occupied"); return false; }
            transition(State.WORKING); return true;
        }
        void tick() { if (state != State.WORKING) return; if (!machineAlive) { fail("machine destroyed"); return; } if (++workTicks >= requiredWorkTicks) completeNow(); }
        void completeNow() { if (state != State.WORKING) { replayTerminal(State.DONE); return; } transition(State.DONE); listener.accept(State.DONE); }
        void replayTerminal(State t) { if (t != State.DONE && t != State.FAILED) throw new IllegalArgumentException(); listener.accept(t); }
        void abortWithoutCallback() { if (state == State.STARTING || state == State.WORKING) transition(State.FAILED); }
        private void fail(String r) { failureReason = r; transition(State.FAILED); listener.accept(State.FAILED); }
        private void transition(State n) { state = n; history.add(n); }
        List<State> history() { return List.copyOf(history); }
    }
}
