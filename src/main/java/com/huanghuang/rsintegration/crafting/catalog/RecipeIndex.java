package com.huanghuang.rsintegration.crafting.catalog;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.matcher.CustomMatchHooks;
import com.huanghuang.rsintegration.crafting.RecipeIndexDiagnostics;
import com.huanghuang.rsintegration.crafting.RecursiveRecipePolicy;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.catalog.CatalogCacheFile;
import com.huanghuang.rsintegration.recipe.catalog.NativeRecipeCatalogCache;
import com.huanghuang.rsintegration.crafting.recipe.ops.RecipeIngredients;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import com.huanghuang.rsintegration.util.Diagnostics;
import com.huanghuang.rsintegration.util.ModIds;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import org.apache.logging.log4j.Logger;
import net.minecraftforge.registries.ForgeRegistries;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import java.util.Collection;
import java.util.stream.Collectors;
import java.util.function.LongSupplier;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.fml.ModList;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 统一的配方索引，按产物查询原版及模组配方。
 * 有匹配的 {@link ModRecipeHandler} 时，由处理器提取配方信息。
 */
public final class RecipeIndex {
    private static final List<Runnable> INVALIDATION_LISTENERS =
            new CopyOnWriteArrayList<>();

    static {
        DynamicTargetRecipeProvider.installCatalogLookup(new DynamicTargetRecipeProvider.CatalogLookup() {
            @Override
            public Map<Item, ? extends List<? extends RecipeCatalogEntry>> recipesByItem(ServerLevel level) {
                return RecipeIndex.get(level);
            }

            @Override
            public Set<ResourceLocation> pureIncompatibleOutputIds(ServerLevel level) {
                return RecipeIndex.pureIncompatibleOutputIds(level);
            }
        });
    }

    public static void addInvalidationListener(Runnable listener) {
        if (listener != null && !INVALIDATION_LISTENERS.contains(listener)) {
            INVALIDATION_LISTENERS.add(listener);
        }
    }


    public record ReusableCatalystRoute(ResourceLocation recipeId, ItemStack output,
                                        List<IngredientSpec> specs) {
        public ReusableCatalystRoute {
            output = output.copy();
            specs = List.copyOf(specs);
        }
    }

    private static volatile PublishedGeneration generation;
    private static volatile boolean generationBuildFailed;
    private static volatile long failedRevision;
    private static long buildEpoch;
    private static BuildSession activeBuild;
    public static final long TICK_BUDGET_NANOS = 8_000_000L;
    private static final long DRIFT_BUDGET_NANOS = 2_000_000L;
    private static final AtomicBoolean BUILD_IN_FLIGHT = new AtomicBoolean();
    private static long lastDriftCheckTick = Long.MIN_VALUE;
    @Nullable private static VirtualRecipeCatalogs.DriftScan driftScan;
    private static final ThreadPoolExecutor WARMUP_EXECUTOR = new ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS,
            new SynchronousQueue<>(), task -> {
                var thread = new Thread(task, "RSI-RecipeCatalog");
                thread.setDaemon(true);
                return thread;
            });

    private RecipeIndex() {}

    public static boolean isReady(Level level) {
        PublishedGeneration ready = generation;
        return ready != null
                && ready.manager == level.getRecipeManager()
                && ready.revision == CraftPlanningRevision.current()
                && ImmutableRecipeGraphProjector.isReady(level);
    }

    public static boolean generationBuildFailed() {
        return generationBuildFailed && failedRevision == CraftPlanningRevision.current();
    }

    /** 同步兼容读者不能在服务端预热期间另起一次容器扫描。 */
    public static boolean isBuildInFlight() {
        return BUILD_IN_FLIGHT.get();
    }

    /** 已有索引时才分片检查运行时变化，检查期间索引继续可用。 */
    private static void tickRuntimeDrift(Level level) {
        long started = System.nanoTime();
        if (driftScan == null) {
            long tick = level.getGameTime();
            if (!driftCheckDue(tick, lastDriftCheckTick)) return;
            lastDriftCheckTick = tick;
            driftScan = VirtualRecipeCatalogs.server().openDriftScan();
        }
        if (driftScan == null) return;

        // 读取第三方注册表和配方规则的工作留在主线程，耗尽预算后下个 tick 再继续。
        boolean completed = driftScan.advance(() -> System.nanoTime() - started >= DRIFT_BUDGET_NANOS);
        logSlowUnit("runtime drift check", System.nanoTime() - started);
        if (!completed) return;

        String changedSource = driftScan.changedSource();
        driftScan = null;
        if (changedSource == null || !isReady(level)) return;
        RsiCore.LOGGER.info("[RecipeCatalog] scheduling rebuild: runtime data changed for {}", changedSource);
        CraftPlanningRevision.bump();
        invalidate();
    }

    public static boolean driftCheckDue(long tick, long previousTick) {
        return previousTick == Long.MIN_VALUE || tick < previousTick || tick - previousTick >= 100;
    }

    private static void requireServerLevel(Level level) {
        MinecraftServer server = PlanningThreadContext.requireServerThread("recipe catalog capture");
        if (!(level instanceof ServerLevel serverLevel) || serverLevel.getServer() != server) {
            throw new IllegalArgumentException("Recipe catalog requires the current server level");
        }
    }

    /**
     * 在服务端线程启动采集会话，不在此处扫描配方；后续 tick 分片推进。
     * 采集完成后后台整理纯数据，主线程校验版本并发布完整快照。
     */
    public static synchronized void warmUp(Level level) {
        if (level == null) return;
        requireServerLevel(level);
        if (isReady(level) || generationBuildFailed()) return;
        if (!BUILD_IN_FLIGHT.compareAndSet(false, true)) return;
        try {
            activeBuild = new BuildSession(level, buildEpoch);
            activeBuild.openDiskCache();
            PublishedGeneration previous = generation;
            if (previous != null && previous.revision != activeBuild.revision) {
                RsiCore.LOGGER.info("[RecipeCatalog] rebuilding after planning revision changed: {} -> {}",
                        previous.revision, activeBuild.revision);
            }
            generationBuildFailed = false;
        } catch (RuntimeException | LinkageError failure) {
            BUILD_IN_FLIGHT.set(false);
            failedRevision = CraftPlanningRevision.current();
            generationBuildFailed = true;
            RsiCore.LOGGER.warn("[RecipeCatalog] could not start generation", failure);
        }
    }

    /**
     * 仅供明确要求同步构建的兼容调用；普通启动和合成请求必须使用分片预热。
     * 非服务端线程在访问 Level 前被拒绝，已有构建时立即返回，绝不等待后台任务。
     */
    public static void warmUpBlocking(Level level) {
        if (level == null) return;
        requireServerLevel(level);
        if (isReady(level) || !BUILD_IN_FLIGHT.compareAndSet(false, true)) return;
        long start = System.nanoTime();
        try {
            buildSynchronously(level);
        } catch (RuntimeException | LinkageError e) {
            failedRevision = CraftPlanningRevision.current();
            generationBuildFailed = true;
            RsiCore.LOGGER.warn(
                    "[RecipeCatalog] generation build failed; planning remains unavailable", e);
        } finally {
            BUILD_IN_FLIGHT.set(false);
            RsiCore.LOGGER.warn(
                    "[RecipeCatalog] explicit synchronous build used {}ms on server thread",
                    (System.nanoTime() - start) / 1_000_000L);
        }
    }

    /** 每 tick 只推进有限采集工作，后台结果就绪后才取出，绝不阻塞等待。 */
    public static synchronized void tickWarmUp(Level level) {
        requireServerLevel(level);
        BuildSession session = activeBuild;
        if (session != null && !session.isCurrent()) {
            discardBuild();
            session = null;
        }
        if (session == null) {
            if (isReady(level)) {
                tickRuntimeDrift(level);
                return;
            }
            driftScan = null;
            warmUp(level);
            session = activeBuild;
        }
        if (session == null) return;
        try {
            if (session.finalized == null) {
                if (!session.advance(System.nanoTime() + TICK_BUDGET_NANOS)) return;
                // 数据所有权交给后台后，服务端线程不再修改这些私有容器。
                BuildInput input = session.input();
                try {
                    session.finalized = CompletableFuture.supplyAsync(
                            () -> PlanningThreadContext.runInBackground(() -> finalizeBuild(input)), WARMUP_EXECUTOR);
                } catch (RejectedExecutionException busy) {
                    // 取消旧代后，它正在执行的任务可正常收尾；新代下个 tick 重试，不排队。
                    return;
                }
            }
            if (!session.finalized.isDone()) return;
            BuildResult result = session.finalized.getNow(null);
            publishBuildResult(session, result);
            discardBuild();
        } catch (RuntimeException | LinkageError failure) {
            if (session.isCurrent()) {
                failedRevision = session.revision;
                generationBuildFailed = true;
            }
            discardBuild();
            RsiCore.LOGGER.warn(
                    "[RecipeCatalog] generation build failed; planning remains unavailable", failure);
        }
    }

    private static void discardBuild() {
        if (activeBuild != null) activeBuild.captureOverruns.report(RsiCore.LOGGER);
        if (activeBuild != null && activeBuild.finalized != null) {
            activeBuild.finalized.cancel(false);
        }
        activeBuild = null;
        BUILD_IN_FLIGHT.set(false);
    }

    /** 只返回启动或重载时发布的完整索引。 */
    public static Map<Item, List<RecipeCatalogEntry>> get(Level level) {
        return readyGeneration(level).result.index;
    }

    /** 按配方 ID 的 O(1) 预建索引，避免每次预览重扫整张配方目录。 */
    public static Map<ResourceLocation, RecipeCatalogEntry> entriesById(Level level) {
        return readyGeneration(level).result.entriesById;
    }

    private static PublishedGeneration readyGeneration(Level level) {
        PublishedGeneration ready = generation;
        if (ready != null && ready.manager == level.getRecipeManager()
                && ready.revision == CraftPlanningRevision.current()
                && ImmutableRecipeGraphProjector.isReady(level)) return ready;
        throw new ImmutableRecipeGraphProjector.RecipeGraphUnavailableException(
                "Recipe catalog is still loading; retry later");
    }

    private static Map<Item, List<RecipeCatalogEntry>> buildSynchronously(Level level) {
        requireServerLevel(level);
        BuildSession session = new BuildSession(level, buildEpoch);
        if (!session.advance(Long.MAX_VALUE)) return Map.of();
        BuildResult result = finalizeBuild(session.input());
        return publishBuildResult(session, result) ? result.index : Map.of();
    }

    private record PublishedGeneration(RecipeManager manager, long revision, BuildResult result) {}

    /** 容器由采集会话独占，交给后台后不再写入；其中的 Recipe/Item 仅作为不透明引用。 */
    public record BuildInput(Map<Item, List<RecipeCatalogEntry>> index,
                      Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected,
                      Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                      Set<ResourceLocation> catalystOutputs, Set<ResourceLocation> catalystRecipes,
                      Map<Object, List<RecipeCatalogEntry>> scrolls,
                      Map<ResourceLocation, Set<ResourceLocation>> producersByOutput) {}

    public record BuildResult(Map<Item, List<RecipeCatalogEntry>> index,
                       Map<ResourceLocation, RecipeCatalogEntry> entriesById,
                       Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                       Set<ResourceLocation> catalystOutputs, Set<ResourceLocation> catalystRecipes,
                       Map<Object, List<RecipeCatalogEntry>> scrolls,
                       Set<ResourceLocation> incompatibleOutputs, ImmutableRecipeGraph graph,
                       ImmutableRecipeGraphProjector.PreparedProjection prepared,
                       long finalizeNanos) {}

    public static BuildResult finalizeBuild(BuildInput input) {
        long started = System.nanoTime();
        Map<Item, List<RecipeCatalogEntry>> frozen = freezeIndex(input.index);
        Map<Object, List<RecipeCatalogEntry>> scrolls = new HashMap<>();
        input.scrolls.forEach((key, entries) -> scrolls.put(key, List.copyOf(entries)));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(input.projected);
        // 覆盖率按“产物 + 生产配方”比较。一个物品存在普通配方，不能证明
        // 它的机器配方也已进入纯图；副产物同样必须单独核对。
        Map<ResourceLocation, Set<ResourceLocation>> projectedProducers = new HashMap<>();
        graph.recipesByOutput().forEach((output, nodes) -> {
            Set<ResourceLocation> ids = projectedProducers.computeIfAbsent(
                    output.itemId(), ignored -> new HashSet<>());
            nodes.forEach(node -> ids.add(node.recipeId()));
        });
        Set<ResourceLocation> incompatible = new HashSet<>();
        input.producersByOutput.forEach((output, producers) -> {
            if (!projectedProducers.getOrDefault(output, Set.of()).containsAll(producers)) {
                incompatible.add(output);
            }
        });
        var prepared = ImmutableRecipeGraphProjector.prepareCompiled(graph);
        return new BuildResult(frozen, Map.of(), freezeCatalystRoutes(input.catalystRoutes),
                Set.copyOf(input.catalystOutputs), Set.copyOf(input.catalystRecipes),
                Map.copyOf(scrolls), Set.copyOf(incompatible), graph, prepared,
                System.nanoTime() - started);
    }

    private static Map<ResourceLocation, RecipeCatalogEntry> indexEntriesById(
            Map<Item, List<RecipeCatalogEntry>> frozen) {
        Map<ResourceLocation, RecipeCatalogEntry> byId = new HashMap<>();
        for (List<RecipeCatalogEntry> entries : frozen.values()) {
            for (RecipeCatalogEntry entry : entries) {
                ResourceLocation id = entry.recipe() == null ? null : entry.recipe().getId();
                if (id != null) byId.putIfAbsent(id, entry);
            }
        }
        return Map.copyOf(byId);
    }

    public static synchronized boolean publishBuildResult(BuildSession session, BuildResult result) {
        requireServerLevel(session.level);
        if (!session.isCurrent()) return false;
        if (!session.catalogs.publish(session.manager, session.revision)) return false;
        ImmutableRecipeGraphProjector.publishPrepared(session.manager, session.revision,
                result.prepared, session.timing.graphNanos + result.finalizeNanos);
        BuildResult published = result.entriesById.isEmpty() && !result.index.isEmpty()
                ? new BuildResult(result.index, indexEntriesById(result.index), result.catalystRoutes,
                        result.catalystOutputs, result.catalystRecipes, result.scrolls,
                        result.incompatibleOutputs, result.graph, result.prepared, result.finalizeNanos)
                : result;
        generation = new PublishedGeneration(session.manager, session.revision, published);
        generationBuildFailed = false;
        PerformanceMonitor.recordRecipeCatalogBuild(
                session.captureNanos + result.finalizeNanos,
                session.timing.graphNanos + result.finalizeNanos, session.recipeCount);
        Diagnostics.stopTimer("RecipeIndex.build", session.diagTimer);
        Diagnostics.record(Diagnostics.Category.INDEX_BUILD,
                result.index.size() + " items, " + session.seen.size() + " entries");
        if (session.diskCache != null) {
            session.diskCache.finish();
            session.diskCache = null;
        }
        session.captureOverruns.report(RsiCore.LOGGER);
        RsiCore.LOGGER.info(
                "[RecipeCatalog] generation ready: {} items, {} entries, {} pure recipes, {}ms elapsed, "
                        + "{}ms capture, {}ms finalize; skipped {} unknown/{} empty/{} identity/{} invalid; slowest {} {}ms",
                result.index.size(), session.seen.size(), result.graph.recipesById().size(),
                (System.nanoTime() - session.started) / 1_000_000L,
                session.captureNanos / 1_000_000L, result.finalizeNanos / 1_000_000L,
                session.skippedUnknown, session.skippedEmptyResult, session.skippedIdentity, session.skippedInvalid,
                session.timing.slowestRecipe, session.timing.slowestRecipeNanos / 1_000_000L);
        session.sourceTimings.forEach((source, timing) -> RsiCore.LOGGER.info(
                "[RecipeCatalog] source timing: {} {}ms capture, {}ms max unit",
                source, timing.nanos / 1_000_000L, timing.maxUnit / 1_000_000L));
        RecipeIndexDiagnostics.summarize("catalog_ready");
        if (!session.unknownRecipeTypes.isEmpty()) {
            RsiCore.LOGGER.debug("[RecipeCatalog] unsupported native recipe types: {}",
                    summarizeUnknownRecipeTypes(session.unknownRecipeTypes));
        }
        return true;
    }

    private static void logSlowUnit(String unit, long elapsedNanos) {
        if (elapsedNanos > TICK_BUDGET_NANOS) {
            RsiCore.LOGGER.warn(
                    "[RecipeCatalog] capture unit {} took {}ms, exceeding 8ms tick budget; "
                            + "individual third-party calls cannot be preempted",
                    unit, elapsedNanos / 1_000_000L);
        }
    }

    public enum BuildPhase { RECIPES, SOURCES, SPELL_SCROLLS, OUTPUT_IDS, COMPLETE }

    private static final class SourceTiming {
        public long nanos;
        public long maxUnit;

        public void record(long elapsed) {
            nanos += elapsed;
            maxUnit = Math.max(maxUnit, elapsed);
        }
    }

    public static final class CaptureOverruns {
        private long count;
        private long slowestNanos;
        private String slowestUnit;

        public void record(String unit, long elapsedNanos) {
            // 分片在操作之间检查截止时间，正常让出时允许亚毫秒超出预算。
            if (elapsedNanos < TICK_BUDGET_NANOS + 1_000_000L) return;
            count++;
            if (elapsedNanos > slowestNanos) {
                slowestNanos = elapsedNanos;
                slowestUnit = unit;
            }
        }

        public void report(Logger logger) {
            if (count == 0) return;
            logger.warn("[RecipeCatalog] {} capture units exceeded the {}ms tick budget by at least 1ms; "
                            + "slowest: {} ({}ms)",
                    count, TICK_BUDGET_NANOS / 1_000_000L, slowestUnit, slowestNanos / 1_000_000L);
            count = 0;
            slowestNanos = 0;
            slowestUnit = null;
        }
    }

    public static final class BuildSession {
        public final Level level;
        public final RecipeManager manager;
        public final long revision;
        public final long epoch;
        public final long started = System.nanoTime();
        public final long diagTimer = Diagnostics.startTimer();
        public final int recipeCount;
        public final Iterator<Recipe<?>> recipes;
        public final Map<Item, List<RecipeCatalogEntry>> index = new HashMap<>();
        public final Set<ResourceLocation> seen = new HashSet<>();
        public final Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected =
                new LinkedHashMap<>();
        public final Map<Item, List<ReusableCatalystRoute>> catalystRoutes = new HashMap<>();
        public final Set<ResourceLocation> catalystOutputs = new LinkedHashSet<>();
        public final Set<ResourceLocation> catalystRecipes = new LinkedHashSet<>();
        public final Map<Object, List<RecipeCatalogEntry>> scrolls = new HashMap<>();
        public final Map<ResourceLocation, Set<ResourceLocation>> producersByOutput = new HashMap<>();
        public final Map<String, UnknownRecipeTypeStats> unknownRecipeTypes = new HashMap<>();
        public final BuildTiming timing = new BuildTiming();
        public final CaptureOverruns captureOverruns = new CaptureOverruns();
        public final Map<String, SourceTiming> sourceTimings = new LinkedHashMap<>();
        public final VirtualRecipeCatalogs.CollectionSession catalogs;
        public BuildPhase phase = BuildPhase.RECIPES;
        public int skippedUnknown;
        public int skippedEmptyResult;
        public int skippedIdentity;
        public int skippedInvalid;
        public long captureNanos;
        public Iterator<RecipeCatalogEntry> scrollEntries = Collections.emptyIterator();
        public Iterator<Item> outputItems = Collections.emptyIterator();
        public CompletableFuture<BuildResult> finalized;
        @Nullable NativeRecipeCatalogCache diskCache;

        public BuildSession(Level level, long epoch) {
            this(level, epoch, VirtualRecipeCatalogs.server());
        }

        public BuildSession(Level level, long epoch, VirtualRecipeCatalogs registry) {
            requireServerLevel(level);
            this.level = level;
            this.manager = level.getRecipeManager();
            this.revision = CraftPlanningRevision.current();
            this.epoch = epoch;
            this.catalogs = registry.collect(level, index, seen, projected, this::isCurrent);
            RecipeIngredients.clearIngredientCache();
            Collection<Recipe<?>> captured = manager.getRecipes();
            recipeCount = captured.size();
            recipes = captured.iterator();
            captureNanos = System.nanoTime() - started;
            captureOverruns.record("recipe collection", captureNanos);
        }

        public void openDiskCache() {
            try {
                diskCache = NativeRecipeCatalogCache.open(level.getServer());
            } catch (RuntimeException | LinkageError unavailable) {
                RsiCore.LOGGER.debug("[RecipeCatalog] 无法打开缓存", unavailable);
            }
        }

        public boolean isCurrent() {
            return epoch == buildEpoch && revision == CraftPlanningRevision.current()
                    && manager == level.getRecipeManager();
        }

        public boolean advance(long deadline) {
            return advance(deadline, System::nanoTime);
        }

        public boolean advance(long deadline, LongSupplier nanoTime) {
            requireServerLevel(level);
            if (!isCurrent()) {
                return false;
            }
            while (phase != BuildPhase.COMPLETE && nanoTime.getAsLong() < deadline) {
                long unitStarted = System.nanoTime();
                String unit = phase.name();
                SourceTiming sourceTiming = null;
                switch (phase) {
                    case RECIPES -> {
                        if (!recipes.hasNext()) {
                            phase = BuildPhase.SOURCES;
                            continue;
                        }
                        Recipe<?> recipe = recipes.next();
                        try {
                            ResourceLocation id = recipe.getId();
                            unit = String.valueOf(id);
                            var nativeType = recipe.getType();
                            var key = diskCache == null || seen.contains(id) || RecursiveRecipePolicy.isExcluded(recipe)
                                    ? null : diskCache.key(recipe, level.registryAccess());
                            if (key != null) {
                                var restored = diskCache.restore(key, recipe);
                                if (restored != null) {
                                    seen.add(id);
                                    addIndexedEntries(index, projected, restored.entries(), restored.nodes());
                                    break;
                                }
                            }
                            IndexOutcome outcome = indexRecipe(level, index, seen, projected,
                                    catalystOutputs, catalystRecipes, catalystRoutes, timing, recipe, diskCache, key);
                            long recipeElapsed = System.nanoTime() - unitStarted;
                            timing.recordRecipe(id, recipeElapsed);
                            RecipeIndexDiagnostics.record("recipe_index", recipeElapsed,
                                    id, nativeType, recipe.getClass(), -1, -1);
                            if (outcome == IndexOutcome.UNKNOWN) {
                                skippedUnknown++;
                                recordUnknownRecipeType(unknownRecipeTypes, recipe);
                            } else if (outcome == IndexOutcome.EMPTY_RESULT) skippedEmptyResult++;
                            else if (outcome == IndexOutcome.IDENTITY) skippedIdentity++;
                        } catch (RuntimeException | LinkageError invalid) {
                            skippedInvalid++;
                            RsiCore.LOGGER.warn("[RecipeCatalog] 跳过无法采集的配方 {}（累计 {}）",
                                    unit, skippedInvalid, invalid);
                            continue;
                        }
                    }
                    case SOURCES -> {
                        unit = catalogs.activeSource();
                        sourceTiming = sourceTimings.computeIfAbsent(unit, key -> new SourceTiming());
                        if (catalogs.advance(() -> !isCurrent() || nanoTime.getAsLong() >= deadline)) {
                            if (ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) {
                                Item scroll = ForgeRegistries.ITEMS.getValue(
                                        new ResourceLocation(ModIds.IRONS_SPELLBOOKS, "scroll"));
                                scrollEntries = index.getOrDefault(scroll, List.of()).iterator();
                            }
                            phase = BuildPhase.SPELL_SCROLLS;
                        }
                    }
                    case SPELL_SCROLLS -> {
                        if (!scrollEntries.hasNext()) {
                            outputItems = index.keySet().iterator();
                            phase = BuildPhase.OUTPUT_IDS;
                            continue;
                        }
                        RecipeCatalogEntry entry = scrollEntries.next();
                        ItemStack output = ModRecipeHandlers.tryGetResultItem(
                                entry.recipe(), level.registryAccess());
                        var key = CustomMatchHooks.customOutputKey(output);
                        if (key != null) scrolls.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry);
                    }
                    case OUTPUT_IDS -> {
                        if (!outputItems.hasNext()) {
                            phase = BuildPhase.COMPLETE;
                            continue;
                        }
                        Item output = outputItems.next();
                        ResourceLocation id = ForgeRegistries.ITEMS.getKey(output);
                        if (id != null) {
                            Set<ResourceLocation> producers = new HashSet<>();
                            for (RecipeCatalogEntry entry : index.get(output)) producers.add(entry.recipe().getId());
                            producersByOutput.put(id, Set.copyOf(producers));
                        }
                    }
                    case COMPLETE -> { }
                }
                long elapsed = System.nanoTime() - unitStarted;
                if (sourceTiming != null) sourceTiming.record(elapsed);
                captureNanos += elapsed;
                captureOverruns.record(unit, elapsed);
                // 第三方目录刷新可能改变 revision；下一 tick 必须重新开始采集。
                if (!isCurrent()) return false;
            }
            return phase == BuildPhase.COMPLETE;
        }

        public BuildInput input() {
            if (phase != BuildPhase.COMPLETE) throw new IllegalStateException("Recipe capture incomplete");
            return new BuildInput(index, projected, catalystRoutes, catalystOutputs,
                    catalystRecipes, scrolls, producersByOutput);
        }
    }

    private static IndexOutcome indexRecipe(Level level, Map<Item, List<RecipeCatalogEntry>> target,
                                            Set<ResourceLocation> seen,
                                            Map<ImmutableRecipeGraph.MaterialRef,
                                                    List<ImmutableRecipeGraph.RecipeNode>> projected,
                                            Set<ResourceLocation> catalystOutputIds,
                                            Set<ResourceLocation> catalystRecipeIds,
                                            Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                                            BuildTiming timing, Recipe<?> recipe, @Nullable NativeRecipeCatalogCache cache,
                                            @Nullable NativeRecipeCatalogCache.Key key) {
        if (!seen.add(recipe.getId())) return IndexOutcome.DUPLICATE;
        if (RecursiveRecipePolicy.isExcluded(recipe)) return IndexOutcome.EXCLUDED;

        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        List<ImmutableRecipeGraph.RecipeNode> resourceNodes =
                handler == null || handler.terminalMode(recipe) != null && !handler.hasStructuredOutputContract(recipe)
                        ? null : handler.projectImmutableRecipes(recipe);
        ModType type;
        ItemStack result;
        if (handler != null) {
            type = resolveIndexedModType(recipe, handler);
            if (!handler.indexPrimaryOutput(recipe)) return IndexOutcome.EMPTY_RESULT;
            result = ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());
        } else if (recipe instanceof CraftingRecipe
                && ModType.classifyRecipe(recipe) == null) {
            type = ModType.GENERIC;
            result = ModRecipeHandlers.tryGetResultItem(recipe, level.registryAccess());
        } else {
            return IndexOutcome.UNKNOWN;
        }

        if (result.isEmpty()
                && (resourceNodes == null || resourceNodes.isEmpty())) {
            return IndexOutcome.EMPTY_RESULT;
        }
        if (!result.isEmpty()
                && isIdentityRecipe(recipe, result, handler)) {
            return IndexOutcome.IDENTITY;
        }

        ResourceLocation typeId = recipe.getType() != null
                ? ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType()) : null;
        if (typeId == null && recipe.getType() != null) {
            typeId = ResourceLocation.tryParse(recipe.getType().toString());
        }
        if (typeId == null) typeId = new ResourceLocation("minecraft:crafting");

        RecipeCatalogEntry entry = new RecipeCatalogEntry(recipe, type, typeId);
        var entries = new ArrayList<Map.Entry<Item, RecipeCatalogEntry>>();
        var nodes = new ArrayList<ImmutableRecipeGraph.RecipeNode>();
        List<ItemStack> secondaries = handler == null ? List.of()
                : handler.getSecondaryOutputs(recipe, level.registryAccess()).stream()
                        .filter(stack -> stack != null && !stack.isEmpty()).toList();
        ReusableCatalystRoute catalyst = null;
        ImmutableRecipeGraph.RecipeNode copperProjection = null;
        if (!result.isEmpty()) {
            entries.add(Map.entry(result.getItem(), entry));
        }
        if (!result.isEmpty()) {
            for (RecipeAliasHooks.AliasSupport alias : RecipeAliasHooks.all()) {
                if (!alias.isCompatibleRecipe(recipe)) continue;
                ModType aliasType = ModType.findById(alias.aliasModTypeId());
                if (aliasType == null) continue;
                ItemStack aliasResult = alias.convertResult(result);
                if (!aliasResult.isEmpty()) {
                    RecipeCatalogEntry aliasEntry = new RecipeCatalogEntry(recipe, aliasType, typeId);
                    entries.add(Map.entry(aliasResult.getItem(), aliasEntry));
                    if (handler != null && handler.supportsDeterministicProjection(recipe)) {
                        List<IngredientSpec> adapted = alias.adaptIngredientSpecs(
                                aliasType, handler.getIngredients(recipe), recipe, level.registryAccess());
                        if (adapted != null) copperProjection = ImmutableRecipeGraphProjector.projectRecipe(
                                recipe, aliasResult, adapted, aliasType.id(), typeId);
                    }
                }
            }
        }
        List<IngredientSpec> craftingSpecs = null;
        if (!result.isEmpty() && recipe instanceof CraftingRecipe crafting) {
            craftingSpecs = RecipeIngredients.extractCraftingIngredientSpecs(crafting);
            // 未提供静态原料的特殊工作台配方不能进入索引和递归图，否则会被当成零消耗产线。
            if (type == ModType.GENERIC && resourceNodes == null
                    && craftingSpecs.stream().allMatch(IngredientSpec::isEmpty)) {
                return IndexOutcome.EMPTY_RESULT;
            }
            if (craftingSpecs.stream().anyMatch(spec -> spec.role() == DemandRole.CATALYST)) {
                catalyst = new ReusableCatalystRoute(recipe.getId(), result, craftingSpecs);
            }
        }
        if (resourceNodes != null) {
            nodes.addAll(resourceNodes);
        } else if (type == ModType.GENERIC && recipe instanceof CraftingRecipe crafting) {
            long graphStarted = System.nanoTime();
            ImmutableRecipeGraph.RecipeNode node =
                    ImmutableRecipeGraphProjector.projectCraftingRecipe(
                            crafting, result, craftingSpecs);
            timing.graphNanos += System.nanoTime() - graphStarted;
            if (node != null) nodes.add(node);
        } else if (isTypedPureProjectionCandidate(handler, type, recipe)) {
            long graphStarted = System.nanoTime();
            var node = projectTypedRecipe(entry, result, handler);
            if (node != null && !secondaries.isEmpty() && !handler.hasRandomizedOutputs(recipe)) {
                var guaranteed = new LinkedHashMap<ImmutableRecipeGraph.MaterialRef, Long>();
                for (ItemStack secondary : secondaries) {
                    guaranteed.merge(ImmutableRecipeGraphProjector.material(secondary, true),
                            (long) secondary.getCount(), Math::addExact);
                }
                node = node.withAdditionalGuaranteedOutputs(guaranteed);
            }
            timing.graphNanos += System.nanoTime() - graphStarted;
            if (node != null) nodes.add(node);
        }
        if (copperProjection != null) nodes.add(copperProjection);
        for (ItemStack secondary : secondaries) {
            var material = ImmutableRecipeGraphProjector.material(secondary, true);
            if (nodes.stream().anyMatch(node -> node.guaranteedOutputs().containsKey(material))
                    && !ItemStack.isSameItem(secondary, result)) {
                entries.add(Map.entry(secondary.getItem(), entry));
            }
        }
        // 在第三方处理器全部返回后一次写入，坏配方不会留下半条目录记录。
        addIndexedEntries(target, projected, entries, nodes);
        if (catalyst != null) {
            ResourceLocation outputId = ForgeRegistries.ITEMS.getKey(result.getItem());
            if (outputId != null) catalystOutputIds.add(outputId);
            catalystRecipeIds.add(recipe.getId());
            catalystRoutes.computeIfAbsent(result.getItem(), item -> new ArrayList<>()).add(catalyst);
        } else if (cache != null && key != null) {
            cache.remember(key, entries, nodes);
        }
        return IndexOutcome.INDEXED;
    }

    private static void addIndexedEntries(Map<Item, List<RecipeCatalogEntry>> target,
                                          Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected,
                                          List<Map.Entry<Item, RecipeCatalogEntry>> entries,
                                          List<ImmutableRecipeGraph.RecipeNode> nodes) {
        entries.forEach(value -> target.computeIfAbsent(value.getKey(), key -> new ArrayList<>()).add(value.getValue()));
        nodes.forEach(node -> projected.computeIfAbsent(node.output(), key -> new ArrayList<>()).add(node));
    }

    /** 目录已验证为确定性交易的虚拟配方，使用与原生配方相同的图投影及类型守卫。 */
    @Nullable
    public static ImmutableRecipeGraph.RecipeNode projectCatalogRecipe(RecipeCatalogEntry entry, ItemStack result) {
        Recipe<?> recipe = entry.recipe();
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        return !result.isEmpty() && isTypedPureProjectionCandidate(handler, entry.modType(), recipe)
                && handler.supportsDeterministicProjection(recipe)
                ? projectTypedRecipe(entry, result, handler) : null;
    }

    @Nullable
    private static ImmutableRecipeGraph.RecipeNode projectTypedRecipe(RecipeCatalogEntry entry, ItemStack result,
                                                                      ModRecipeHandler handler) {
        Recipe<?> recipe = entry.recipe();
        List<IngredientSpec> declared = handler.getIngredients(recipe);
        if (declared == null) return null;
        List<IngredientSpec> scaled = handler.getRecursiveScaledIngredients(recipe, declared.stream()
                        .map(spec -> ScaledIngredientSpec.of(spec, spec.count())).toList()).stream()
                .map(spec -> new IngredientSpec(spec.ingredient(),
                        SaturatingLongMath.clampToInt(spec.count()), spec.consumption())).toList();
        boolean runtimeNbt = handler.hasRuntimeDependentPrimaryNbt(recipe);
        var node = ImmutableRecipeGraphProjector.projectRecipe(
                recipe, result, scaled, entry.modType().id(), entry.recipeTypeId(), !runtimeNbt);
        if (node == null) return null;
        Integer copyPort = runtimeNbt ? handler.getPrimaryOutputNbtSourceInput(recipe) : null;
        if (copyPort != null && copyPort >= 0 && copyPort < node.inputs().size()) {
            node = node.withPrimaryNbtCopy(copyPort, ImmutableRecipeGraphProjector.material(result, true).nbt());
        }
        return node.withSlotBindings(handler.machineSlotBindings(recipe));
    }

    /**
     * 公共 API 已经 claim 的配方必须保持 API 执行归属。
     *
     * <p>内部模组处理器仍按配方类细分 machine type；只有公共 API
     * 使用统一的 integration_api 类型，具体机器由 process 决定。</p>
     */
    public static ModType resolveIndexedModType(
            Recipe<?> recipe,
            ModRecipeHandler handler
    ) {
        ModType claimedType = handler.modType(recipe);
        if (claimedType == ModType.EXTERNAL_INTEGRATION) {
            return claimedType;
        }
        ModType classified = ModType.classifyRecipe(recipe);
        ModType resolved = classified == null ? claimedType : classified;
        // 与执行类型解析保持一致：只能落到无绑定方块的模组级兜底类型的网格合成配方，
        // 索引时也按 generic 记录，避免纯计划把它当成需要机器的配方。
        return BindingEventHandler.isBindlessGridRecipe(recipe, resolved)
                ? ModType.GENERIC
                : resolved;
    }

    public static boolean isTypedPureProjectionCandidate(ModRecipeHandler handler, ModType type,
                                                   Recipe<?> recipe) {
        return handler != null && type != null && recipe != null
                && handler.terminalMode(recipe) == null
                && allowsPureProjection(handler, type, recipe)
                && handler.supportsBackgroundPlanning(recipe);
    }

    /**
     * 机器类型审计与配方级声明的统一放行判定。
     *
     * <p>{@code SUPPORTED}/{@code UNAUDITED} 直接放行；{@code CONDITIONAL} 要求处理器
     * 声明该配方产物完全确定；{@code UNSUPPORTED} 只允许处理器显式点名放行。</p>
     */
    public static boolean allowsPureProjection(ModRecipeHandler handler, ModType type,
                                        Recipe<?> recipe) {
        return switch (type.pureProjectionAudit()) {
            case SUPPORTED, UNAUDITED -> true;
            case CONDITIONAL -> handler.supportsDeterministicProjection(recipe);
            case UNSUPPORTED -> handler.supportsIntermediateProjection(recipe);
        };
    }

    /** 检查不可变配方图能否表示此配方的输入。 */
    public static boolean isBackgroundProjectable(Recipe<?> recipe) {
        if (recipe == null || RecursiveRecipePolicy.isExcluded(recipe)) return false;
        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        ModType type = handler == null
                ? ModType.classifyRecipe(recipe)
                : resolveIndexedModType(recipe, handler);
        return handler != null && type != null
                && allowsPureProjection(handler, type, recipe)
                && handler.supportsBackgroundPlanning(recipe)
                && handler.hasDeterministicPrimaryOutput(recipe);
    }

    private static Map<Item, List<RecipeCatalogEntry>> freezeIndex(Map<Item, List<RecipeCatalogEntry>> mutable) {
        Map<Item, List<RecipeCatalogEntry>> frozen = new HashMap<>(mutable.size());
        mutable.forEach((item, entries) -> frozen.put(item, List.copyOf(entries)));
        // 私有快照的列表已冻结，只需包装 Map，避免再次复制大型索引。
        return Collections.unmodifiableMap(frozen);
    }

    /** 按法术和等级直接查找生产配方，无需遍历所有卷轴配方。 */
    public static List<RecipeCatalogEntry> spellScrollCandidates(Level level, ItemStack requested) {
        BuildResult ready = readyGeneration(level).result;
        var key = CustomMatchHooks.customOutputKey(requested);
        return key == null ? List.of() : ready.scrolls.getOrDefault(key, List.of());
    }

    private static Map<Item, List<ReusableCatalystRoute>> freezeCatalystRoutes(
            Map<Item, List<ReusableCatalystRoute>> mutable) {
        Map<Item, List<ReusableCatalystRoute>> frozen = new HashMap<>(mutable.size());
        mutable.forEach((item, routes) -> frozen.put(item, List.copyOf(routes)));
        return Map.copyOf(frozen);
    }

    /** 至少有一条已索引配方使用可复用催化剂的产物。 */
    public static Set<ResourceLocation> reusableCatalystOutputIds(Level level) {
        return readyGeneration(level).result.catalystOutputs;
    }

    /** 含有至少一种可复用催化剂的已索引配方。 */
    public static Set<ResourceLocation> reusableCatalystRecipeIds(Level level) {
        return readyGeneration(level).result.catalystRecipes;
    }

    /** 存在未投影生产配方的产物，包含仅部分配方进入纯图的情况。 */
    public static Set<ResourceLocation> pureIncompatibleOutputIds(Level level) {
        return readyGeneration(level).result.incompatibleOutputs;
    }

    public static Map<Item, List<ReusableCatalystRoute>> reusableCatalystRoutes(Level level) {
        return readyGeneration(level).result.catalystRoutes;
    }

    private static final class BuildTiming {
        private long graphNanos;
        private long slowestRecipeNanos;
        private ResourceLocation slowestRecipe = new ResourceLocation("minecraft", "empty");

        private void recordRecipe(ResourceLocation recipeId, long elapsedNanos) {
            if (elapsedNanos <= slowestRecipeNanos) return;
            slowestRecipeNanos = elapsedNanos;
            slowestRecipe = recipeId;
        }
    }

    private enum IndexOutcome {
        INDEXED, DUPLICATE, EXCLUDED, UNKNOWN, EMPTY_RESULT, IDENTITY
    }

    private static void recordUnknownRecipeType(
            Map<String, UnknownRecipeTypeStats> target, Recipe<?> recipe) {
        String typeId = "<unregistered>";
        try {
            ResourceLocation id = recipe.getType() == null
                    ? null : ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType());
            if (id != null) typeId = id.toString();
            else if (recipe.getType() != null) typeId = recipe.getType().toString();
        } catch (RuntimeException ignored) {
            // 第三方配方类型异常时，不中断其余目录的构建。
        }
        target.computeIfAbsent(typeId, ignored -> new UnknownRecipeTypeStats())
                .record(recipe.getId());
    }

    public static String summarizeUnknownRecipeTypes(Map<String, UnknownRecipeTypeStats> types) {
        final int limit = 32;
        List<Map.Entry<String, UnknownRecipeTypeStats>> sorted = types.entrySet().stream()
                .sorted(Comparator
                        .<Map.Entry<String, UnknownRecipeTypeStats>>comparingInt(
                                entry -> entry.getValue().count)
                        .reversed()
                        .thenComparing(Map.Entry::getKey))
                .toList();
        String summary = sorted.stream().limit(limit)
                .map(entry -> entry.getKey() + "=" + entry.getValue().count
                        + " samples=" + entry.getValue().samples)
                .collect(Collectors.joining("; "));
        int omitted = Math.max(0, sorted.size() - limit);
        return omitted == 0 ? summary : summary + "; ... " + omitted + " more types";
    }

    public static final class UnknownRecipeTypeStats {
        private int count;
        private final List<ResourceLocation> samples = new ArrayList<>(3);

        public void record(ResourceLocation recipeId) {
            count++;
            if (samples.size() < 3) samples.add(recipeId);
        }
    }

    /**
     * 产物与所有非空输入的物品类型一致时，视为原样复制（如 CraftTweaker 的
     * {@code .copy()}）。这种配方会造成自动合成循环依赖，必须跳过。
     *
     * <p>产物只与部分输入同类时不算原样复制。例如锻造改造仍消耗模板和附加材料，
     * 即使武器类型不变，也应保留配方。</p>
     */
    public static boolean isIdentityRecipe(Recipe<?> recipe, ItemStack result,
                                            ModRecipeHandler handler) {
        // 带 NBT 的产物可能经过充能、修复等变换，不视为原样复制。
        if (result.hasTag()) return false;
        Item resultItem = result.getItem();
        List<Ingredient> ingredients;
        if (handler != null) {
            var specs = handler.getIngredients(recipe);
            if (specs == null) return false;
            ingredients = new ArrayList<>();
            for (var spec : specs) {
                if (!spec.isEmpty()) ingredients.add(spec.ingredient());
            }
        } else {
            ingredients = recipe.getIngredients();
        }
        boolean anyNonEmpty = false;
        for (var ing : ingredients) {
            if (ing.isEmpty()) continue;
            anyNonEmpty = true;
            boolean hasCandidate = false;
            for (ItemStack opt : ing.getItems()) {
                if (opt.isEmpty()) continue;
                if (opt.getItem() != resultItem) return false;
                hasCandidate = true;
            }
            if (!hasCandidate) return false;
        }
        return anyNonEmpty;
    }

    /** 使缓存索引失效，例如在配方重载时调用。 */
    public static synchronized void invalidate() {
        buildEpoch++;
        CatalogCacheFile.invalidate();
        generation = null;
        discardBuild();
        driftScan = null;
        lastDriftCheckTick = Long.MIN_VALUE;
        generationBuildFailed = false;
        RecipeIngredients.clearIngredientCache();
        ModRecipeHandlers.clearResultCaches();
        VirtualRecipeCatalogs.server().invalidate();
        RecipeIndexDiagnostics.reset();
        ImmutableRecipeGraphProjector.clearCache();
        for (Runnable listener : INVALIDATION_LISTENERS) {
            listener.run();
        }
    }

}
