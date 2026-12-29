package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;

import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.concurrent.ConcurrentHashMap;

public final class PlanningLookupCache {
    private static final int COMPACT_INDEX_THRESHOLD = 4_096;
    // 单次请求可能遇到数千种 NBT；按变体数和字符量限制缓存，避免重复解析拖慢匹配。
    static final Limits DEFAULT_LIMITS = new Limits(8_192, 4 * 1024 * 1024, 4, 65_536);
    private static volatile SharedNbtCache sharedNbtCache;
    // 未发布的派生图最多四张，按访问顺序排列；用 == 匹配，不能调用图的值相等比较。
    // 大图输出索引按 graph 身份跨请求复用；弱引用避免目录重载后长期保留旧图。
    private static final int MAX_SHARED_COMPACT_OUTPUTS = 8;
    private static final List<SharedCompactOutput> SHARED_COMPACT_OUTPUTS = new ArrayList<>();
    private record SharedCompactOutput(WeakReference<ImmutableRecipeGraph> graph, CompactOutputIndex index) {}
    private static final List<SharedProducer> SHARED_PRODUCERS = new ArrayList<>();
    private record SharedProducer(ImmutableRecipeGraph graph, RecipeProducerIndex index) {}
    private static long producerGeneration;
    private static final ThreadLocal<PlanningLookupCache> CURRENT = new ThreadLocal<>();
    private static final ParsedNbt EMPTY_NBT = new ParsedNbt(null, true);
    private static final ParsedNbt INVALID_NBT = new ParsedNbt(null, false);

    private final Limits limits;
    private final Map<String, ParsedNbt> parsedTags = new HashMap<>();
    private final Map<ImmutableRecipeGraph, Map<ResourceLocation, List<MaterialRef>>> outputIndexes =
            new IdentityHashMap<>();
    private final Map<ImmutableRecipeGraph, CompactOutputIndex> compactOutputIndexes =
            new IdentityHashMap<>();
    private final Map<ImmutableRecipeGraph, RecipeProducerIndex>
            producerIndexes = new IdentityHashMap<>();
    // 数量、消费角色与递归权限不参与 matchesIngredient；withCount 不应丢掉相同匹配语义。
    record MatchKey(List<MaterialRef> alternatives, NbtMatchMode mode, List<NbtMatchMode> branchModes) {
        static MatchKey of(IngredientRef ingredient) {
            return new MatchKey(ingredient.alternatives(), ingredient.nbtMatchMode(), ingredient.branchModes());
        }
    }
    private final Map<MatchKey, Map<MaterialRef, Boolean>> ingredientMatches = new HashMap<>();
    private final List<PreparedGraph> preparedGraphs = new ArrayList<>();
    private final Map<PreparationStage, PreparationCounters> preparationCounters =
            new EnumMap<>(PreparationStage.class);
    private int retainedPreparationUnits;
    private int cachedNbtCharacters;
    private int indexedVariants;
    private long compactIndexBytes;
    private int cachedIngredientMatches;
    private long nbtParses;
    private long nbtCacheHits;
    private long outputIndexBuilds;
    private long outputScans;
    private long candidateVariants;
    private long reachabilityBuilds;
    private long reachabilitySeedCandidates;
    private long reachabilitySeeds;
    private long reachabilityIndexedEdges;
    private long reachabilityMatchedEdges;
    private long reachabilityReachedRecipes;
    private long reachabilityStateAllocations;
    private long reachabilityNanos;
    private long reachabilityMaxNanos;
    private long producerIndexBuilds;
    private long localProbeWork;
    private long localProbeExhaustions;

    private PlanningLookupCache(Limits limits) {
        this.limits = Objects.requireNonNull(limits);
    }

    static <T> T run(Supplier<T> work) {
        return run(DEFAULT_LIMITS, work);
    }

    static <T> T run(Limits limits, Supplier<T> work) {
        if (CURRENT.get() != null) return work.get();
        PlanningLookupCache cache = new PlanningLookupCache(limits);
        CURRENT.set(cache);
        try {
            return work.get();
        } finally {
            CURRENT.remove();
            PerformanceMonitor.recordPlanningLookups(cache.nbtParses, cache.nbtCacheHits,
                    cache.outputIndexBuilds, cache.outputScans, cache.candidateVariants);
            cache.preparationCounters.forEach((stage, counters) ->
                    PerformanceMonitor.recordPlanningPreparation(stage == PreparationStage.INVENTORY,
                            counters.builds, counters.hits, counters.elapsedNanos, counters.maxNanos));
        }
    }

    static boolean isActive() {
        return CURRENT.get() != null;
    }

    static Stats currentStats() {
        PlanningLookupCache cache = Objects.requireNonNull(CURRENT.get(), "no planning lookup scope");
        return new Stats(cache.nbtParses, cache.nbtCacheHits, cache.outputIndexBuilds,
                cache.outputScans, cache.candidateVariants, cache.parsedTags.size(),
                cache.cachedNbtCharacters,
                cache.outputIndexes.size() + cache.compactOutputIndexes.size(), cache.indexedVariants,
                cache.compactIndexBytes, cache.reachabilityBuilds,
                cache.reachabilitySeedCandidates, cache.reachabilitySeeds,
                cache.reachabilityIndexedEdges, cache.reachabilityMatchedEdges,
                cache.reachabilityReachedRecipes, cache.reachabilityStateAllocations,
                cache.reachabilityNanos, cache.reachabilityMaxNanos,
                cache.producerIndexBuilds, cache.localProbeWork, cache.localProbeExhaustions);
    }

    static void recordProducerIndexBuild(long edges) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache != null) {
            cache.producerIndexBuilds++;
            cache.reachabilityIndexedEdges += edges;
        }
    }

    static void recordLocalProbe(long work, boolean exhausted, long nanos) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache == null) return;
        cache.localProbeWork += work;
        if (exhausted) cache.localProbeExhaustions++;
        cache.reachabilityNanos += nanos;
        cache.reachabilityMaxNanos = Math.max(cache.reachabilityMaxNanos, nanos);
    }

    static void recordPropagation(long edges, long recipes, long allocations) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache == null) return;
        cache.reachabilityMatchedEdges += edges;
        cache.reachabilityReachedRecipes += recipes;
        cache.reachabilityStateAllocations += allocations;
    }

    static void recordReachability(long seedCandidates, long seeds, long indexedEdges,
                                   long matchedEdges, long reachedRecipes,
                                   long stateAllocations, long elapsedNanos) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache == null) return;
        long elapsed = Math.max(0L, elapsedNanos);
        cache.reachabilityBuilds++;
        cache.reachabilitySeedCandidates += Math.max(0L, seedCandidates);
        cache.reachabilitySeeds += Math.max(0L, seeds);
        cache.reachabilityIndexedEdges += Math.max(0L, indexedEdges);
        cache.reachabilityMatchedEdges += Math.max(0L, matchedEdges);
        cache.reachabilityReachedRecipes += Math.max(0L, reachedRecipes);
        cache.reachabilityStateAllocations += Math.max(0L, stateAllocations);
        cache.reachabilityNanos += elapsed;
        cache.reachabilityMaxNanos = Math.max(cache.reachabilityMaxNanos, elapsed);
    }

    static PreparationStats preparationStats(PreparationStage stage) {
        PlanningLookupCache cache = Objects.requireNonNull(CURRENT.get(), "no planning lookup scope");
        PreparationCounters counters = cache.preparationCounters.get(stage);
        return new PreparationStats(counters == null ? 0 : counters.builds,
                counters == null ? 0 : counters.hits,
                counters == null ? 0 : counters.elapsedNanos,
                counters == null ? 0 : counters.maxNanos,
                cache.preparedGraphs.size(), cache.retainedPreparationUnits);
    }

    static ImmutableRecipeGraph reusePreparation(PreparationStage stage,
                                                 ImmutableRecipeGraph graph,
                                                 Map<MaterialRef, ? extends Number> supplied,
                                                 Supplier<ImmutableRecipeGraph> work) {
        return reusePreparation(stage, graph, supplied, null, work);
    }

    static ImmutableRecipeGraph reusePreparation(PreparationStage stage,
                                                 ImmutableRecipeGraph graph,
                                                 Map<MaterialRef, ? extends Number> supplied,
                                                 Object discriminator,
                                                 Supplier<ImmutableRecipeGraph> work) {
        PlanningLookupCache cache = CURRENT.get();
        return cache == null ? work.get()
                : cache.prepare(stage, graph, supplied, discriminator, work);
    }

    private ImmutableRecipeGraph prepare(PreparationStage stage, ImmutableRecipeGraph graph,
                                          Map<MaterialRef, ? extends Number> available,
                                          Object discriminator,
                                          Supplier<ImmutableRecipeGraph> work) {
        PlanningThreadContext.throwIfCancelled();
        PreparationCounters counters = preparationCounters.computeIfAbsent(
                stage, ignored -> new PreparationCounters());
        long started = System.nanoTime();
        try {
            List<AvailableEntry> current = snapshotAvailability(available);
            for (PreparedGraph prepared : preparedGraphs) {
                if (prepared.stage() == stage && prepared.source() == graph
                        && Objects.equals(prepared.discriminator(), discriminator)
                        && prepared.available().equals(current)) {
                    counters.hits++;
                    return prepared.result();
                }
            }
            counters.builds++;
            List<AvailableEntry> captured = null;
            if (preparedGraphs.size() < limits.maxGraphs()
                    && current.size() <= limits.maxOutputVariants() - retainedPreparationUnits) {
                captured = current;
            }
            ImmutableRecipeGraph result = work.get();
            long retainedUnits = (long) current.size() + result.recipesByOutput().size();
            if (captured != null && preparedGraphs.size() < limits.maxGraphs()
                    && retainedUnits <= limits.maxOutputVariants() - retainedPreparationUnits
                    && captured.equals(snapshotAvailability(available))) {
                preparedGraphs.add(new PreparedGraph(
                        stage, graph, captured, discriminator, result));
                retainedPreparationUnits += (int) retainedUnits;
            }
            return result;
        } finally {
            long elapsed = System.nanoTime() - started;
            counters.elapsedNanos += elapsed;
            counters.maxNanos = Math.max(counters.maxNanos, elapsed);
        }
    }

    private static List<AvailableEntry> snapshotAvailability(
            Map<MaterialRef, ? extends Number> available) {
        return available.entrySet().stream()
                .filter(entry -> entry.getKey() != null && entry.getValue() != null
                        && entry.getValue().longValue() > 0L)
                .map(entry -> new AvailableEntry(entry.getKey(), entry.getValue().longValue()))
                .toList();
    }

    static boolean matchesNbt(String expectedSnbt, String actualSnbt, boolean partial) {
        if (!partial && Objects.equals(expectedSnbt, actualSnbt)) return true;
        PlanningLookupCache cache = CURRENT.get();
        ParsedNbt expected = cache == null ? parseUncached(expectedSnbt) : cache.parse(expectedSnbt);
        ParsedNbt actual = cache == null ? parseUncached(actualSnbt) : cache.parse(actualSnbt);
        return expected.valid() && actual.valid()
                && IngredientMatcher.nbtMatches(expected.tag(), actual.tag(), partial);
    }

    /** 返回共享只读值；任何调用方需要修改时必须先 copy。 */
    static CompoundTag readOnlyTag(String snbt) {
        PlanningLookupCache cache = CURRENT.get();
        ParsedNbt parsed = cache == null ? parseUncached(snbt) : cache.parse(snbt);
        return parsed.valid() ? parsed.tag() : null;
    }

    static Boolean lookupIngredientMatch(MaterialRef actual,
                                         ImmutableRecipeGraph.IngredientRef ingredient) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache == null) return null;
        Map<MaterialRef, Boolean> matches = cache.ingredientMatches.get(MatchKey.of(ingredient));
        return matches == null ? null : matches.get(actual);
    }

    static void recordIngredientMatch(MaterialRef actual,
                                      ImmutableRecipeGraph.IngredientRef ingredient,
                                      boolean result) {
        PlanningLookupCache cache = CURRENT.get();
        if (cache == null || cache.cachedIngredientMatches >= cache.limits.maxOutputVariants()) return;
        Map<MaterialRef, Boolean> matches = cache.ingredientMatches.computeIfAbsent(
                MatchKey.of(ingredient), ignored -> new HashMap<>());
        if (matches.putIfAbsent(actual, result) == null) cache.cachedIngredientMatches++;
    }

    private ParsedNbt parse(String snbt) {
        if (snbt == null || snbt.isBlank()) return EMPTY_NBT;
        ParsedNbt cached = parsedTags.get(snbt);
        if (cached != null) {
            nbtCacheHits++;
            return cached;
        }
        SharedNbtCache shared = sharedNbtCache;
        if (shared != null) {
            cached = shared.get(snbt);
            if (cached != null) {
                nbtCacheHits++;
                retainLocally(snbt, cached);
                return cached;
            }
        }
        nbtParses++;
        ParsedNbt parsed = parseUncached(snbt);
        if (shared != null) parsed = shared.retain(snbt, parsed);
        retainLocally(snbt, parsed);
        return parsed;
    }

    private void retainLocally(String snbt, ParsedNbt parsed) {
        if (parsedTags.size() < limits.maxTags()
                && snbt.length() <= limits.maxNbtCharacters() - cachedNbtCharacters
                && parsedTags.putIfAbsent(snbt, parsed) == null) {
            cachedNbtCharacters += snbt.length();
        }
    }

    /** 配方重建后替换当代 NBT 解析缓存。 */
    static void replaceSharedNbtCache(ImmutableRecipeGraph graph) {
        publishSharedNbtCache(prepareSharedNbtCache(graph));
    }

    static SharedNbtCache prepareSharedNbtCache(ImmutableRecipeGraph graph) {
        SharedNbtCache replacement = new SharedNbtCache();
        if (graph != null) {
            for (ImmutableRecipeGraph.RecipeNode recipe : graph.recipesById().values()) {
                retainSharedTag(replacement, recipe.output().nbt());
                for (ImmutableRecipeGraph.IngredientRef ingredient : recipe.inputs()) {
                    for (MaterialRef alternative : ingredient.alternatives()) {
                        retainSharedTag(replacement, alternative.nbt());
                    }
                }
            }
        }
        return replacement;
    }

    static void publishSharedNbtCache(SharedNbtCache prepared) {
        clearProducerIndexes();
        sharedNbtCache = prepared;
    }

    static void clearSharedNbtCache() {
        clearProducerIndexes();
        sharedNbtCache = null;
    }

    private static synchronized void clearProducerIndexes() {
        producerGeneration++;
        SHARED_PRODUCERS.clear();
        synchronized (SHARED_COMPACT_OUTPUTS) {
            SHARED_COMPACT_OUTPUTS.clear();
        }
    }

    /** 调用者持有类锁；容量固定很小，按身份查找并移到最近使用端。 */
    private static RecipeProducerIndex sharedProducer(ImmutableRecipeGraph graph) {
        for (int i = 0; i < SHARED_PRODUCERS.size(); i++) {
            SharedProducer entry = SHARED_PRODUCERS.get(i);
            if (entry.graph() != graph) continue;
            SHARED_PRODUCERS.remove(i);
            SHARED_PRODUCERS.add(entry);
            return entry.index();
        }
        return null;
    }

    private static void retainSharedTag(SharedNbtCache cache, String snbt) {
        if (snbt == null || snbt.isBlank() || cache.get(snbt) != null) return;
        cache.retain(snbt, parseUncached(snbt));
    }

    private static ParsedNbt parseUncached(String snbt) {
        if (snbt == null || snbt.isBlank()) return EMPTY_NBT;
        try {
            return new ParsedNbt(TagParser.parseTag(snbt), true);
        } catch (Exception ignored) {
            return INVALID_NBT;
        }
    }

    static List<MaterialRef> outputVariants(ImmutableRecipeGraph graph, ResourceLocation itemId) {
        return outputVariants(graph, itemId, null);
    }

    static List<MaterialRef> outputVariants(ImmutableRecipeGraph graph, ResourceLocation itemId,
                                          Runnable budgetCheck) {
        ImmutableRecipeGraph keySource = graph.outputKeySource();
        List<MaterialRef> published = PublishedProjectionStore.publishedOutputVariants(keySource, itemId);
        if (published != null) return published;
        PlanningLookupCache cache = CURRENT.get();
        return cache == null ? scanOutputs(keySource, itemId, budgetCheck)
                : cache.findOutputs(keySource, itemId, budgetCheck);
    }

    static List<ImmutableRecipeGraph.RecipeNode> producers(
            ImmutableRecipeGraph graph, ResourceLocation itemId) {
        return producers(graph, itemId, PlanningThreadContext::throwIfCancelled);
    }

    static List<ImmutableRecipeGraph.RecipeNode> producers(
            ImmutableRecipeGraph graph, ResourceLocation itemId, Runnable budgetCheck) {
        List<ImmutableRecipeGraph.RecipeNode> published =
                PublishedProjectionStore.publishedProducers(graph, itemId, budgetCheck);
        if (published != null) return published;
        if (CURRENT.get() == null) {
            List<ImmutableRecipeGraph.RecipeNode> selected = new ArrayList<>();
            for (List<ImmutableRecipeGraph.RecipeNode> nodes : graph.recipesByOutput().values()) {
                if (nodes.isEmpty()) budgetCheck.run();
                for (ImmutableRecipeGraph.RecipeNode node : nodes) {
                    budgetCheck.run();
                    if (node.output().itemId().equals(itemId)) selected.add(node);
                }
            }
            return List.copyOf(selected);
        }
        return producerIndex(graph, budgetCheck).producers(itemId);
    }

    static List<MaterialRef> recipeOutputs(ImmutableRecipeGraph graph, ResourceLocation recipeId) {
        List<MaterialRef> published = PublishedProjectionStore.publishedRecipeOutputs(graph, recipeId);
        return published != null ? published : producerIndex(graph).outputs(graph, recipeId);
    }

    static RecipeProducerIndex producerIndex(ImmutableRecipeGraph graph) {
        return producerIndex(graph, PlanningThreadContext::throwIfCancelled);
    }

    static RecipeProducerIndex producerIndex(ImmutableRecipeGraph graph, Runnable budgetCheck) {
        RecipeProducerIndex published = PublishedProjectionStore.publishedProducerIndex(graph, budgetCheck);
        if (published != null) return published;
        PlanningLookupCache cache = CURRENT.get();
        RecipeProducerIndex result;
        long generation;
        synchronized (PlanningLookupCache.class) {
            result = graph.requestLocal() ? null : sharedProducer(graph);
            generation = producerGeneration;
        }
        // 请求内命中也先触碰共享 LRU；重载后旧请求的局部索引可继续使用，但不重新发布。
        if (result == null && cache != null && cache.producerIndexes.containsKey(graph)) {
            return cache.producerIndexes.get(graph);
        }
        if (result == null) {
            // 构建会检查取消并可能协作让出线程，不能持锁阻塞目录失效或其他请求。
            result = RecipeProducerIndex.build(graph, budgetCheck);
            recordProducerIndexBuild(result.indexedEdges());
            synchronized (PlanningLookupCache.class) {
                if (!graph.requestLocal() && generation == producerGeneration) {
                    RecipeProducerIndex concurrent = sharedProducer(graph);
                    if (concurrent != null) result = concurrent;
                    else if (graph.recipesByOutput().size() <= DEFAULT_LIMITS.maxOutputVariants()) {
                        if (SHARED_PRODUCERS.size() >= DEFAULT_LIMITS.maxGraphs()) SHARED_PRODUCERS.remove(0);
                        SHARED_PRODUCERS.add(new SharedProducer(graph, result));
                    }
                }
            }
        }
        if (cache != null && cache.producerIndexes.size() < cache.limits.maxGraphs()) {
            cache.producerIndexes.put(graph, result);
        }
        return result;
    }

    private static CompactOutputIndex sharedCompactOutput(ImmutableRecipeGraph graph) {
        synchronized (SHARED_COMPACT_OUTPUTS) {
            for (int i = SHARED_COMPACT_OUTPUTS.size() - 1; i >= 0; i--) {
                SharedCompactOutput entry = SHARED_COMPACT_OUTPUTS.get(i);
                ImmutableRecipeGraph retained = entry.graph().get();
                if (retained == null) {
                    SHARED_COMPACT_OUTPUTS.remove(i);
                } else if (retained == graph) {
                    return entry.index();
                }
            }
            return null;
        }
    }

    private static void retainSharedCompactOutput(ImmutableRecipeGraph graph, CompactOutputIndex index) {
        synchronized (SHARED_COMPACT_OUTPUTS) {
            if (SHARED_COMPACT_OUTPUTS.size() >= MAX_SHARED_COMPACT_OUTPUTS) {
                SHARED_COMPACT_OUTPUTS.remove(0);
            }
            SHARED_COMPACT_OUTPUTS.add(new SharedCompactOutput(new WeakReference<>(graph), index));
        }
    }

    private List<MaterialRef> findOutputs(ImmutableRecipeGraph graph, ResourceLocation itemId,
                                        Runnable budgetCheck) {
        PlanningThreadContext.throwIfCancelled();
        Map<ResourceLocation, List<MaterialRef>> indexed = outputIndexes.get(graph);
        CompactOutputIndex compact = compactOutputIndexes.get(graph);
        int outputCount = graph.recipesByOutput().size();
        // 大图索引重建成本高，按 graph 身份跨 PlanningLookupCache 作用域复用。
        if (compact == null && outputCount >= COMPACT_INDEX_THRESHOLD
                && limits.maxGraphs() > 0
                && CompactOutputIndex.estimatedBytes(outputCount) <= limits.maxCompactIndexBytes()) {
            compact = sharedCompactOutput(graph);
            if (compact != null) compactOutputIndexes.put(graph, compact);
        }
        boolean canRetainGraph = outputIndexes.size() + compactOutputIndexes.size() < limits.maxGraphs();
        // 大图优先用数组，避免刚好低于旧阈值时反而分配数万个桶对象。
        if (indexed == null && compact == null && canRetainGraph
                && (outputCount >= COMPACT_INDEX_THRESHOLD
                || outputCount > limits.maxOutputVariants() - indexedVariants)) {
            long bytes = CompactOutputIndex.estimatedBytes(outputCount);
            if (bytes <= limits.maxCompactIndexBytes() - compactIndexBytes) {
                compact = new CompactOutputIndex(graph.recipesByOutput().keySet(), budgetCheck);
                compactOutputIndexes.put(graph, compact);
                compactIndexBytes += bytes;
                outputScans += outputCount;
                outputIndexBuilds++;
                retainSharedCompactOutput(graph, compact);
            }
        }
        if (indexed == null && compact == null && canRetainGraph
                && outputCount <= limits.maxOutputVariants() - indexedVariants) {
            Map<ResourceLocation, List<MaterialRef>> building = new HashMap<>();
            for (MaterialRef output : graph.recipesByOutput().keySet()) {
                if (budgetCheck != null) budgetCheck.run();
                PlanningThreadContext.throwIfCancelled();
                outputScans++;
                building.computeIfAbsent(output.itemId(), ignored -> new ArrayList<>()).add(output);
            }
            building.replaceAll((ignored, variants) -> List.copyOf(variants));
            indexed = Map.copyOf(building);
            outputIndexes.put(graph, indexed);
            indexedVariants += graph.recipesByOutput().size();
            outputIndexBuilds++;
        }
        List<MaterialRef> selected;
        if (compact != null) {
            selected = compact.find(itemId, budgetCheck);
        } else if (indexed == null) {
            outputScans += graph.recipesByOutput().size();
            selected = scanOutputs(graph, itemId, budgetCheck);
        } else {
            selected = indexed.getOrDefault(itemId, List.of());
        }
        candidateVariants += selected.size();
        return selected;
    }

    private static List<MaterialRef> scanOutputs(ImmutableRecipeGraph graph, ResourceLocation itemId,
                                                Runnable budgetCheck) {
        List<MaterialRef> selected = new ArrayList<>();
        int inspected = 0;
        for (MaterialRef output : graph.recipesByOutput().keySet()) {
            if (budgetCheck != null) budgetCheck.run();
            if ((inspected++ & 1023) == 0) PlanningThreadContext.throwIfCancelled();
            if (output.itemId().equals(itemId)) selected.add(output);
        }
        return List.copyOf(selected);
    }

    record Limits(int maxTags, int maxNbtCharacters, int maxGraphs, int maxOutputVariants) {
        // 默认额外使用最多 2MiB 数组索引；多张派生图共用额度，关闭缓存时额度也为零。
        long maxCompactIndexBytes() {
            return Math.min(8L * 1024 * 1024, 32L * maxOutputVariants);
        }

        Limits {
            if (maxTags < 0 || maxNbtCharacters < 0 || maxGraphs < 0 || maxOutputVariants < 0) {
                throw new IllegalArgumentException("negative lookup cache capacity");
            }
        }
    }

    record Stats(long nbtParses, long nbtCacheHits, long outputIndexBuilds,
                 long outputScans, long candidateVariants, int cachedTags,
                 int cachedNbtCharacters, int indexedGraphs, int indexedVariants,
                 long compactIndexBytes, long reachabilityBuilds,
                 long reachabilitySeedCandidates, long reachabilitySeeds,
                 long reachabilityIndexedEdges, long reachabilityMatchedEdges,
                 long reachabilityReachedRecipes, long reachabilityStateAllocations,
                 long reachabilityNanos, long reachabilityMaxNanos,
                 long producerIndexBuilds, long localProbeWork, long localProbeExhaustions) {}

    private record ParsedNbt(CompoundTag tag, boolean valid) {}

    /** 重载时原子替换；已开始的请求可继续持有旧实例。 */
    static final class SharedNbtCache {
        private final Map<String, ParsedNbt> tags = new ConcurrentHashMap<>();
        private int retainedCharacters;

        private ParsedNbt get(String snbt) {
            return tags.get(snbt);
        }

        private synchronized ParsedNbt retain(String snbt, ParsedNbt parsed) {
            ParsedNbt existing = tags.get(snbt);
            if (existing != null) return existing;
            if (tags.size() >= DEFAULT_LIMITS.maxTags()
                    || snbt.length() > DEFAULT_LIMITS.maxNbtCharacters() - retainedCharacters) {
                return parsed;
            }
            tags.put(snbt, parsed);
            retainedCharacters += snbt.length();
            return parsed;
        }
    }

    enum PreparationStage { INVENTORY, SMITHING }

    record PreparationStats(long builds, long hits, long elapsedNanos, long maxNanos,
                            int retainedGraphs, int retainedUnits) {}

    private record AvailableEntry(MaterialRef material, Long count) {}

    private record PreparedGraph(PreparationStage stage, ImmutableRecipeGraph source,
                                  List<AvailableEntry> available, Object discriminator,
                                  ImmutableRecipeGraph result) {}

    private static final class PreparationCounters {
        private long builds;
        private long hits;
        private long elapsedNanos;
        private long maxNanos;
    }
}
