package com.huanghuang.rsintegration.config;

/** Validated server-side resource limits for asynchronous craft planning. */
public record CraftingPlanningConfig(int workers, int queueCapacity,
                                     int maxSearchStates, int maxMemoizedFailures,
                                     int maxDemandTreeNodes, int pureTimeoutMs,
                                     int typedPreviewTimeoutMs, int sliceMs, int backgroundTimeoutMs) {
    /** 后台通道的调度周期；与服务器 tick 独立。 */
    public static final int PERIOD_MS = 1000 / 20;
    public static final int DEFAULT_SLICE_MS = 5;
    public static final int DEFAULT_TYPED_IDLE_SLICE_MS = 20;
    public static final int DEFAULT_BACKGROUND_SLICE_MS = PERIOD_MS;
    public static final int DEFAULT_BACKGROUND_TIMEOUT_MS = 0;

    public CraftingPlanningConfig(int workers, int queueCapacity, int maxSearchStates,
                                  int maxMemoizedFailures, int maxDemandTreeNodes,
                                  int pureTimeoutMs, int typedPreviewTimeoutMs) {
        this(workers, queueCapacity, maxSearchStates, maxMemoizedFailures,
                maxDemandTreeNodes, pureTimeoutMs, typedPreviewTimeoutMs,
                DEFAULT_BACKGROUND_SLICE_MS, DEFAULT_BACKGROUND_TIMEOUT_MS);
    }
    public static final int MIN_WORKERS = 1;
    public static final int MAX_WORKERS = 8;
    public static final int DEFAULT_WORKERS = Math.max(MIN_WORKERS, Math.min(4,
            Runtime.getRuntime().availableProcessors() / 2));
    public static final int MIN_QUEUE_CAPACITY = 8;
    public static final int MAX_QUEUE_CAPACITY = 1_024;
    public static final int DEFAULT_QUEUE_CAPACITY = 64;
    public static final int MIN_SEARCH_STATES = 256;
    public static final int MAX_SEARCH_STATES = 262_144;
    public static final int DEFAULT_SEARCH_STATES = 65_536;
    public static final int MIN_MEMOIZED_FAILURES = 0;
    public static final int MAX_MEMOIZED_FAILURES = 65_536;
    public static final int DEFAULT_MEMOIZED_FAILURES = 8_192;
    public static final int MIN_DEMAND_TREE_NODES = 64;
    public static final int MAX_DEMAND_TREE_NODES = 4_096;
    public static final int DEFAULT_DEMAND_TREE_NODES = 512;
    public static final int MIN_PURE_TIMEOUT_MS = 50;
    public static final int MAX_PURE_TIMEOUT_MS = 5_000;
    public static final int DEFAULT_PURE_TIMEOUT_MS = 1_500;
    public static final int MIN_TYPED_PREVIEW_TIMEOUT_MS = 10;
    public static final int MAX_TYPED_PREVIEW_TIMEOUT_MS = 10_000;
    public static final int DEFAULT_TYPED_PREVIEW_TIMEOUT_MS = 4_000;

    public CraftingPlanningConfig {
        requireRange("sliceMs", sliceMs, 1, PERIOD_MS);
        requireRange("backgroundTimeoutMs", backgroundTimeoutMs, 0, Integer.MAX_VALUE);
        requireRange("workers", workers, MIN_WORKERS, MAX_WORKERS);
        requireRange("queueCapacity", queueCapacity, MIN_QUEUE_CAPACITY, MAX_QUEUE_CAPACITY);
        requireRange("maxSearchStates", maxSearchStates, MIN_SEARCH_STATES, MAX_SEARCH_STATES);
        requireRange("maxMemoizedFailures", maxMemoizedFailures,
                MIN_MEMOIZED_FAILURES, MAX_MEMOIZED_FAILURES);
        requireRange("maxDemandTreeNodes", maxDemandTreeNodes,
                MIN_DEMAND_TREE_NODES, MAX_DEMAND_TREE_NODES);
        requireRange("pureTimeoutMs", pureTimeoutMs,
                MIN_PURE_TIMEOUT_MS, MAX_PURE_TIMEOUT_MS);
        requireRange("typedPreviewTimeoutMs", typedPreviewTimeoutMs,
                MIN_TYPED_PREVIEW_TIMEOUT_MS, MAX_TYPED_PREVIEW_TIMEOUT_MS);
    }

    public static CraftingPlanningConfig defaults() {
        return new CraftingPlanningConfig(DEFAULT_WORKERS, DEFAULT_QUEUE_CAPACITY,
                DEFAULT_SEARCH_STATES, DEFAULT_MEMOIZED_FAILURES,
                DEFAULT_DEMAND_TREE_NODES, DEFAULT_PURE_TIMEOUT_MS,
                DEFAULT_TYPED_PREVIEW_TIMEOUT_MS);
    }

    /** Snapshot the currently loaded Forge server config. */
    public static CraftingPlanningConfig load() {
        return new CraftingPlanningConfig(
                RSIntegrationConfig.CRAFTING_PLANNING_WORKERS.get(),
                RSIntegrationConfig.CRAFTING_PLANNING_QUEUE_CAPACITY.get(),
                RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_STATES.get(),
                RSIntegrationConfig.CRAFTING_PURE_SEARCH_MAX_MEMOIZED_FAILURES.get(),
                RSIntegrationConfig.CRAFTING_PURE_DEMAND_MAX_NODES.get(),
                RSIntegrationConfig.CRAFTING_PURE_PLANNING_TIMEOUT_MS.get(),
                RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_TIMEOUT_MS.get(),
                RSIntegrationConfig.CRAFTING_PLANNING_BACKGROUND_SLICE_MS.get(),
                RSIntegrationConfig.CRAFTING_PLANNING_BACKGROUND_TIMEOUT_MS.get());
    }

    private static void requireRange(String name, int value, int minimum, int maximum) {
        if (value < minimum || maximum < value) {
            throw new IllegalArgumentException(
                    name + " must be in [" + minimum + ", " + maximum + "]");
        }
    }
}
