package com.huanghuang.rsintegration.crafting;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.sun.management.ThreadMXBean;

import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Supplier;

/** 测量生产规划入口，不计入配方目录、世界替身和库存夹具初始化。 */
public final class DeepPlanningBenchmark extends BootstrapTest {
    private static final int WARMUP = 12;
    private static final int SAMPLES = 21;
    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    public static void main(String[] args) {
        bootstrapMinecraft();
        DeepPlanningFixture.initializeMod();
        var config = CommentedConfig.inMemory();
        RSIntegrationConfig.SERVER_SPEC.correct(config);
        RSIntegrationConfig.SERVER_SPEC.setConfig(config);
        THREADS.setThreadAllocatedMemoryEnabled(true);
        THREADS.setThreadCpuTimeEnabled(true);
        System.out.println("case,planner,depth,branches,status,nodes,missing,median_ms,p95_ms,median_kib");
        for (int depth : new int[]{16, 64, 128, 256, 512, 1024}) run("chain", depth, 1, false, false);
        run("wide", 8, 16, false, false);
        run("shared", 48, 16, true, false);
        run("shared_deep", 256, 4, true, false);
        run("mixed", 512, 1, false, true);
    }

    private static void run(String name, int depth, int branches, boolean shared, boolean mixed) {
        var fixture = new DeepPlanningFixture(depth, branches, shared, mixed);
        measure(name, "pure", depth, branches, () -> {
            var result = fixture.pure(true);
            return new Run(result.status().name(), result.steps().size(), result.missing().size());
        });
        var result = fixture.pure(true);
        if (result.feasible()) {
            measure(name, "graph", depth, branches, () ->
                    new Run("SUCCESS", fixture.executionGraph(result).nodes().size(), 0));
        }
    }

    private static void measure(String name, String planner, int depth, int branches, Supplier<Run> action) {
        for (int i = 0; i < WARMUP; i++) action.get();
        long[] times = new long[SAMPLES];
        long[] allocations = new long[SAMPLES];
        Run run = null;
        long threadId = Thread.currentThread().getId();
        for (int i = 0; i < SAMPLES; i++) {
            long before = THREADS.getThreadAllocatedBytes(threadId);
            long start = System.nanoTime();
            Run next = action.get();
            times[i] = System.nanoTime() - start;
            allocations[i] = THREADS.getThreadAllocatedBytes(threadId) - before;
            if (run != null && (!run.status().equals(next.status()) || run.nodes() != next.nodes()
                    || run.missing() != next.missing())) throw new IllegalStateException("基准结果不一致：" + run + " / " + next);
            run = next;
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        int p95 = (int) Math.ceil(times.length * 0.95) - 1;
        System.out.printf(Locale.ROOT, "%s,%s,%d,%d,%s,%d,%d,%.3f,%.3f,%.1f%n",
                name, planner, depth, branches, run.status(), run.nodes(), run.missing(),
                times[SAMPLES / 2] / 1e6, times[p95] / 1e6, allocations[SAMPLES / 2] / 1024.0);
    }

    private record Run(String status, int nodes, int missing) {}
}
