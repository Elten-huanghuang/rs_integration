package com.huanghuang.rsintegration.crafting.runtime;
import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OperationResourceCoordinator;

import com.huanghuang.rsintegration.crafting.graph.CaptureLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.MachineLeaseRegistry;
import com.huanghuang.rsintegration.crafting.graph.OperationBudget;

import javax.annotation.Nullable;
import java.util.concurrent.ConcurrentLinkedQueue;

/** Operation ownership services scoped to one logical server generation. */
public final class OperationServices {
    private static volatile OperationServices current = new OperationServices();
    private static final ConcurrentLinkedQueue<Runnable> COMPLETION_QUEUE = new ConcurrentLinkedQueue<>();

    public static OperationServices current() { return current; }

    public static OperationServices rotate() {
        OperationServices retired = current;
        current = new OperationServices();
        return retired;
    }

    public static void enqueueCompletion(Runnable callback) {
        if (callback != null) COMPLETION_QUEUE.add(callback);
    }

    @Nullable
    public static Runnable pollCompletion() {
        return COMPLETION_QUEUE.poll();
    }

    private final GlobalMaterialCoordinator materials = new GlobalMaterialCoordinator();
    public GlobalMaterialCoordinator materials() { return materials; }

    private final MachineLeaseRegistry machines = new MachineLeaseRegistry();
    private final CaptureLeaseRegistry captures = new CaptureLeaseRegistry();
    private final OperationBudget globalBudget = new OperationBudget(
            Integer.MAX_VALUE, Integer.MAX_VALUE);
    private final OperationResourceCoordinator resources = new OperationResourceCoordinator(
            machines, captures, globalBudget);
    private final OperationExecutionKernel kernel = new OperationExecutionKernel(resources);

    public MachineLeaseRegistry machines() { return machines; }
    public CaptureLeaseRegistry captures() { return captures; }
    public OperationBudget globalBudget() { return globalBudget; }
    public OperationResourceCoordinator resources() { return resources; }
    public OperationExecutionKernel kernel() { return kernel; }

    public Audit audit(int activeCrafts) {
        return new Audit(activeCrafts, globalBudget.active(), machines.size(),
                captures.size(), CraftOutputInterceptor.activeZoneCount(), materials.size());
    }

    public record Audit(int activeCrafts, int activeOperations, int machineLeases,
                 int captureLeases, int captureZones, int materialAccounts) {
        public boolean clean() {
            return activeCrafts == 0 && activeOperations == 0 && machineLeases == 0
                    && captureLeases == 0 && captureZones == 0 && materialAccounts == 0;
        }
    }
}
