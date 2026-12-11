package com.huanghuang.rsintegration.config;

/** 配置项默认值与范围边界常量叶节点，供主配置规格与各领域配置记录共享，消除双向环。 */
final class ConfigDefaults {
    private ConfigDefaults() {}

    // CraftingPlanningConfig
    static final int PERIOD_MS = 1000 / 20;
    static final int DEFAULT_SLICE_MS = 5;
    static final int DEFAULT_TYPED_IDLE_SLICE_MS = 20;
    static final int DEFAULT_BACKGROUND_SLICE_MS = PERIOD_MS;
    static final int DEFAULT_BACKGROUND_TIMEOUT_MS = 0;
    static final int MIN_WORKERS = 1;
    static final int MAX_WORKERS = 8;
    static final int DEFAULT_WORKERS = Math.max(MIN_WORKERS, Math.min(4,
            Runtime.getRuntime().availableProcessors() / 2));
    static final int MIN_QUEUE_CAPACITY = 8;
    static final int MAX_QUEUE_CAPACITY = 1_024;
    static final int DEFAULT_QUEUE_CAPACITY = 64;
    static final int MIN_SEARCH_STATES = 256;
    static final int MAX_SEARCH_STATES = 262_144;
    static final int DEFAULT_SEARCH_STATES = 65_536;
    static final int MIN_MEMOIZED_FAILURES = 0;
    static final int MAX_MEMOIZED_FAILURES = 65_536;
    static final int DEFAULT_MEMOIZED_FAILURES = 8_192;
    static final int MIN_DEMAND_TREE_NODES = 64;
    static final int MAX_DEMAND_TREE_NODES = 4_096;
    static final int DEFAULT_DEMAND_TREE_NODES = 512;
    static final int MIN_PURE_TIMEOUT_MS = 50;
    static final int MAX_PURE_TIMEOUT_MS = 5_000;
    static final int DEFAULT_PURE_TIMEOUT_MS = 1_500;
    static final int MIN_TYPED_PREVIEW_TIMEOUT_MS = 10;
    static final int MAX_TYPED_PREVIEW_TIMEOUT_MS = 10_000;
    static final int DEFAULT_TYPED_PREVIEW_TIMEOUT_MS = 4_000;

    // CraftingPreviewPolicy
    static final int MIN_RATE_LIMIT_MS = 10;
    static final int MAX_RATE_LIMIT_MS = 2_000;
    static final int DEFAULT_RATE_LIMIT_MS = 100;
    static final int MIN_CACHE_TTL_MS = 50;
    static final int MAX_CACHE_TTL_MS = 120_000;
    static final int DEFAULT_CACHE_TTL_MS = 30_000;
    static final int MIN_CACHE_MAX_ENTRIES = 8;
    static final int MAX_CACHE_MAX_ENTRIES = 1_024;
    static final int DEFAULT_CACHE_MAX_ENTRIES = 64;

    // GuiTimingConfig
    static final int MIN_OPEN_RATE_LIMIT_MS = 50;
    static final int MAX_OPEN_RATE_LIMIT_MS = 5_000;
    static final int DEFAULT_OPEN_RATE_LIMIT_MS = 500;
    static final int MIN_NAVIGATION_TIMEOUT_MS = 1_000;
    static final int MAX_NAVIGATION_TIMEOUT_MS = 30_000;
    static final int DEFAULT_NAVIGATION_TIMEOUT_MS = 5_000;

    // PurePlannerLimits
    static final int DEFAULT_AUXILIARY_MAX_DEPTH = 512;
    static final int DEFAULT_SEED_PROBE_MAX_NODES = 64;
    static final int DEFAULT_DIAGNOSTIC_MAX_OPERATIONS = 32_768;
    static final int MAX_RECURSIVE_AUXILIARY_DEPTH = DEFAULT_AUXILIARY_MAX_DEPTH;
}
