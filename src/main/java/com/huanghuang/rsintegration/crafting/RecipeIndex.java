package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredients;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.farmingforblockheads.MarketRecipeWrapper;
import com.huanghuang.rsintegration.mods.apotheosis.ApotheosisGemCuttingCatalog;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeCatalog;
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipeHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.external.ExternalIntegrationRuntime;
import com.huanghuang.rsintegration.crafting.fluid.FluidContainerCatalog;
import com.huanghuang.rsintegration.mods.forbidden.FaRitualWrapper;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeResolver;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeDefinition;
import com.huanghuang.rsintegration.mods.distantworlds.LithumAltarRecipeWrapper;
import com.huanghuang.rsintegration.mods.pmmo.PmmoSalvageCatalog;
import com.huanghuang.rsintegration.mods.vanilla.brewing.VanillaBrewingCatalog;
import com.huanghuang.rsintegration.mods.pmmo.PmmoRSModule;
import com.huanghuang.rsintegration.mods.farmersdelight.MinersDelightCopperPotSupport;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.PerformanceMonitor;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PlanningThreadContext;
import com.huanghuang.rsintegration.util.Diagnostics;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import javax.annotation.Nullable;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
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
import com.huanghuang.rsintegration.mods.ironsspellbooks.IronSpellBooksRecipe;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import java.util.Arrays;
import java.util.Collection;
import java.util.stream.Collectors;
import java.util.function.LongSupplier;
import net.minecraft.core.Registry;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 统一的配方索引，按产物查询原版及模组配方。
 * 有匹配的 {@link ModRecipeHandler} 时，由处理器提取配方信息。
 */
public final class RecipeIndex {

    public record Entry(Recipe<?> recipe, ModType modType, ResourceLocation recipeTypeId, boolean nbtSensitive) {
        public Entry(Recipe<?> recipe, ModType modType, ResourceLocation recipeTypeId) {
            this(recipe, modType, recipeTypeId, modType != ModType.GENERIC);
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
    static final long TICK_BUDGET_NANOS = 8_000_000L;
    private static final AtomicBoolean BUILD_IN_FLIGHT = new AtomicBoolean();
    private static volatile long lastDriftCheckTick = Long.MIN_VALUE;
    private static final ExecutorService WARMUP_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "RSI-RecipeCatalog");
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

    /** 法术配置晚于索引同步并改变墨水映射时，触发重建。 */
    public static void refreshDynamicRuntimeIfNeeded(Level level) {
        requireServerLevel(level);
        if (!ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) return;
        // 配置同步可能让正在构建的版本失效。后续 tick 重试，warmUp 保证不会并发启动。
        if (!isReady(level)) {
            if (!generationBuildFailed()) warmUp(level);
            return;
        }
        long tick = level.getGameTime();
        if (!driftCheckDue(tick, lastDriftCheckTick)) return;
        lastDriftCheckTick = tick;
        long started = System.nanoTime();
        try {
            // 指纹读取第三方法术和注册表，必须留在服务端线程。
            if (IronSpellBooksRecipeCatalog.hasRuntimeDrift()) {
                CraftPlanningRevision.bump();
                invalidate();
                warmUp(level);
            }
        } catch (RuntimeException | LinkageError failure) {
            RSIntegrationMod.LOGGER.warn(
                    "[RecipeCatalog] Iron spell drift check failed; retaining current recipe generation", failure);
        } finally {
            logSlowUnit("spell runtime drift", System.nanoTime() - started);
        }
    }

    static boolean driftCheckDue(long tick, long previousTick) {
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
            generationBuildFailed = false;
        } catch (RuntimeException | LinkageError failure) {
            BUILD_IN_FLIGHT.set(false);
            failedRevision = CraftPlanningRevision.current();
            generationBuildFailed = true;
            RSIntegrationMod.LOGGER.warn("[RecipeCatalog] could not start generation", failure);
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
            RSIntegrationMod.LOGGER.warn(
                    "[RecipeCatalog] generation build failed; planning remains unavailable", e);
        } finally {
            BUILD_IN_FLIGHT.set(false);
            RSIntegrationMod.LOGGER.warn(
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
            warmUp(level);
            session = activeBuild;
        }
        if (session == null) return;
        try {
            if (session.finalized == null) {
                if (!session.advance(System.nanoTime() + TICK_BUDGET_NANOS)) return;
                // 数据所有权交给后台后，服务端线程不再修改这些私有容器。
                BuildInput input = session.input();
                session.finalized = CompletableFuture.supplyAsync(
                        () -> PlanningThreadContext.runInBackground(() -> finalizeBuild(input)),
                        WARMUP_EXECUTOR);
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
            RSIntegrationMod.LOGGER.warn(
                    "[RecipeCatalog] generation build failed; planning remains unavailable", failure);
        }
    }

    private static void discardBuild() {
        if (activeBuild != null) activeBuild.captureOverruns.report(RSIntegrationMod.LOGGER);
        if (activeBuild != null && activeBuild.fluidIndex != null) activeBuild.fluidIndex.cancel();
        if (activeBuild != null && activeBuild.finalized != null) {
            activeBuild.finalized.cancel(false);
        }
        activeBuild = null;
        BUILD_IN_FLIGHT.set(false);
    }

    /** 只返回启动或重载时发布的完整索引。 */
    public static Map<Item, List<Entry>> get(Level level) {
        return readyGeneration(level).result.index;
    }

    private static PublishedGeneration readyGeneration(Level level) {
        PublishedGeneration ready = generation;
        if (ready != null && ready.manager == level.getRecipeManager()
                && ready.revision == CraftPlanningRevision.current()
                && ImmutableRecipeGraphProjector.isReady(level)) return ready;
        throw new ImmutableRecipeGraphProjector.RecipeGraphUnavailableException(
                "Recipe catalog is still loading; retry later");
    }

    private static Map<Item, List<Entry>> buildSynchronously(Level level) {
        requireServerLevel(level);
        BuildSession session = new BuildSession(level, buildEpoch);
        if (!session.advance(Long.MAX_VALUE)) return Map.of();
        BuildResult result = finalizeBuild(session.input());
        return publishBuildResult(session, result) ? result.index : Map.of();
    }

    private record PublishedGeneration(RecipeManager manager, long revision, BuildResult result) {}

    /** 容器由采集会话独占，交给后台后不再写入；其中的 Recipe/Item 仅作为不透明引用。 */
    record BuildInput(Map<Item, List<Entry>> index,
                      Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected,
                      Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                      Set<ResourceLocation> catalystOutputs, Set<ResourceLocation> catalystRecipes,
                      Map<IronSpellBooksRecipeCatalog.SpellScrollKey, List<Entry>> scrolls,
                      Map<ResourceLocation, Set<ResourceLocation>> producersByOutput) {}

    record BuildResult(Map<Item, List<Entry>> index,
                       Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                       Set<ResourceLocation> catalystOutputs, Set<ResourceLocation> catalystRecipes,
                       Map<IronSpellBooksRecipeCatalog.SpellScrollKey, List<Entry>> scrolls,
                       Set<ResourceLocation> incompatibleOutputs, ImmutableRecipeGraph graph,
                       ImmutableRecipeGraphProjector.PreparedProjection prepared,
                       long finalizeNanos) {}

    static BuildResult finalizeBuild(BuildInput input) {
        long started = System.nanoTime();
        Map<Item, List<Entry>> frozen = freezeIndex(input.index);
        Map<IronSpellBooksRecipeCatalog.SpellScrollKey, List<Entry>> scrolls = new HashMap<>();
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
        return new BuildResult(frozen, freezeCatalystRoutes(input.catalystRoutes),
                Set.copyOf(input.catalystOutputs), Set.copyOf(input.catalystRecipes),
                Map.copyOf(scrolls), Set.copyOf(incompatible), graph, prepared,
                System.nanoTime() - started);
    }

    static synchronized boolean publishBuildResult(BuildSession session, BuildResult result) {
        requireServerLevel(session.level);
        if (!session.isCurrent()) return false;
        if (session.fluidIndex != null && !session.fluidIndex.publish()) return false;
        ImmutableRecipeGraphProjector.publishPrepared(session.manager, session.revision,
                result.prepared, session.timing.graphNanos + result.finalizeNanos);
        generation = new PublishedGeneration(session.manager, session.revision, result);
        generationBuildFailed = false;
        PerformanceMonitor.recordRecipeCatalogBuild(
                session.captureNanos + result.finalizeNanos,
                session.timing.graphNanos + result.finalizeNanos, session.recipeCount);
        Diagnostics.stopTimer("RecipeIndex.build", session.diagTimer);
        Diagnostics.record(Diagnostics.Category.INDEX_BUILD,
                result.index.size() + " items, " + session.seen.size() + " entries");
        session.captureOverruns.report(RSIntegrationMod.LOGGER);
        RSIntegrationMod.LOGGER.info(
                "[RecipeCatalog] generation ready: {} items, {} entries, {} pure recipes, {}ms elapsed, "
                        + "{}ms capture, {}ms finalize; skipped {} unknown/{} empty/{} identity; slowest {} {}ms",
                result.index.size(), session.seen.size(), result.graph.recipesById().size(),
                (System.nanoTime() - session.started) / 1_000_000L,
                session.captureNanos / 1_000_000L, result.finalizeNanos / 1_000_000L,
                session.skippedUnknown, session.skippedEmptyResult, session.skippedIdentity,
                session.timing.slowestRecipe, session.timing.slowestRecipeNanos / 1_000_000L);
        if (session.ironTiming.nanos > 0 || session.brewingTiming.nanos > 0) {
            RSIntegrationMod.LOGGER.info(
                    "[RecipeCatalog] source timing: iron spells {}ms capture, {}ms max unit; "
                            + "vanilla brewing {}ms capture, {}ms max unit",
                    session.ironTiming.nanos / 1_000_000L, session.ironTiming.maxUnit / 1_000_000L,
                    session.brewingTiming.nanos / 1_000_000L, session.brewingTiming.maxUnit / 1_000_000L);
        }
        RecipeIndexDiagnostics.summarize("catalog_ready");
        if (!session.unknownRecipeTypes.isEmpty()) {
            RSIntegrationMod.LOGGER.debug("[RecipeCatalog] unsupported native recipe types: {}",
                    summarizeUnknownRecipeTypes(session.unknownRecipeTypes));
        }
        return true;
    }

    private static void logSlowUnit(String unit, long elapsedNanos) {
        if (elapsedNanos > TICK_BUDGET_NANOS) {
            RSIntegrationMod.LOGGER.warn(
                    "[RecipeCatalog] capture unit {} took {}ms, exceeding 8ms tick budget; "
                            + "individual third-party calls cannot be preempted",
                    unit, elapsedNanos / 1_000_000L);
        }
    }

    enum BuildPhase { RECIPES, SOURCES, SPELL_SCROLLS, OUTPUT_IDS, COMPLETE }

    private static final class SourceTiming {
        long nanos;
        long maxUnit;

        void record(long elapsed) {
            nanos += elapsed;
            maxUnit = Math.max(maxUnit, elapsed);
        }
    }

    static final class CaptureOverruns {
        private long count;
        private long slowestNanos;
        private String slowestUnit;

        void record(String unit, long elapsedNanos) {
            // 分片在操作之间检查截止时间，正常让出时允许亚毫秒超出预算。
            if (elapsedNanos < TICK_BUDGET_NANOS + 1_000_000L) return;
            count++;
            if (elapsedNanos > slowestNanos) {
                slowestNanos = elapsedNanos;
                slowestUnit = unit;
            }
        }

        void report(Logger logger) {
            if (count == 0) return;
            logger.warn("[RecipeCatalog] {} capture units exceeded the {}ms tick budget by at least 1ms; "
                            + "slowest: {} ({}ms)",
                    count, TICK_BUDGET_NANOS / 1_000_000L, slowestUnit, slowestNanos / 1_000_000L);
            count = 0;
            slowestNanos = 0;
            slowestUnit = null;
        }
    }

    static final class BuildSession {
        final Level level;
        final RecipeManager manager;
        final long revision;
        final long epoch;
        final long started = System.nanoTime();
        final long diagTimer = Diagnostics.startTimer();
        final int recipeCount;
        final Iterator<Recipe<?>> recipes;
        final Map<Item, List<Entry>> index = new HashMap<>();
        final Set<ResourceLocation> seen = new HashSet<>();
        final Map<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>> projected =
                new LinkedHashMap<>();
        final Map<Item, List<ReusableCatalystRoute>> catalystRoutes = new HashMap<>();
        final Set<ResourceLocation> catalystOutputs = new LinkedHashSet<>();
        final Set<ResourceLocation> catalystRecipes = new LinkedHashSet<>();
        final Map<IronSpellBooksRecipeCatalog.SpellScrollKey, List<Entry>> scrolls = new HashMap<>();
        final Map<ResourceLocation, Set<ResourceLocation>> producersByOutput = new HashMap<>();
        final Map<String, UnknownRecipeTypeStats> unknownRecipeTypes = new HashMap<>();
        final BuildTiming timing = new BuildTiming();
        final CaptureOverruns captureOverruns = new CaptureOverruns();
        final SourceTiming ironTiming = new SourceTiming();
        final SourceTiming brewingTiming = new SourceTiming();
        BuildPhase phase = BuildPhase.RECIPES;
        int sourceStep;
        int skippedUnknown;
        int skippedEmptyResult;
        int skippedIdentity;
        long captureNanos;
        Iterator<Entry> scrollEntries = Collections.emptyIterator();
        Iterator<Item> outputItems = Collections.emptyIterator();
        @Nullable
        IronSpellBooksRecipeCatalog.IncrementalCatalog ironCatalog;
        @Nullable
        Iterator<IronSpellBooksRecipe> ironRecipes;
        Iterator<IronSpellBooksRecipe> alchemistRecipes = Collections.emptyIterator();
        @Nullable
        VanillaBrewingCatalog.IncrementalIndex brewingIndex;
        @Nullable
        FluidContainerCatalog.IncrementalIndex fluidIndex;
        CompletableFuture<BuildResult> finalized;

        BuildSession(Level level, long epoch) {
            requireServerLevel(level);
            this.level = level;
            this.manager = level.getRecipeManager();
            this.revision = CraftPlanningRevision.current();
            this.epoch = epoch;
            RecipeIngredients.clearIngredientCache();
            Collection<Recipe<?>> captured = manager.getRecipes();
            recipeCount = captured.size();
            recipes = captured.iterator();
            captureNanos = System.nanoTime() - started;
            captureOverruns.record("recipe collection", captureNanos);
        }

        boolean isCurrent() {
            return epoch == buildEpoch && revision == CraftPlanningRevision.current()
                    && manager == level.getRecipeManager();
        }

        boolean advance(long deadline) {
            return advance(deadline, System::nanoTime);
        }

        boolean advance(long deadline, LongSupplier nanoTime) {
            requireServerLevel(level);
            if (!isCurrent()) {
                if (fluidIndex != null) fluidIndex.cancel();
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
                        unit = recipe.getId().toString();
                        IndexOutcome outcome = indexRecipe(level, index, seen, projected,
                                catalystOutputs, catalystRecipes, catalystRoutes, timing, recipe);
                        long recipeElapsed = System.nanoTime() - unitStarted;
                        timing.recordRecipe(recipe, recipeElapsed);
                        RecipeIndexDiagnostics.record("recipe_index", recipeElapsed,
                                recipe.getId(), recipe.getType(), recipe.getClass(), -1, -1);
                        if (outcome == IndexOutcome.UNKNOWN) {
                            skippedUnknown++;
                            recordUnknownRecipeType(unknownRecipeTypes, recipe);
                        } else if (outcome == IndexOutcome.EMPTY_RESULT) skippedEmptyResult++;
                        else if (outcome == IndexOutcome.IDENTITY) skippedIdentity++;
                    }
                    case SOURCES -> {
                        if (ironCatalog != null) {
                            unit = "iron spell catalog";
                            sourceTiming = ironTiming;
                            try {
                                if (ironCatalog.advance(() -> !isCurrent() || nanoTime.getAsLong() >= deadline)) {
                                    ironRecipes = ironCatalog.spellRecipes().iterator();
                                    alchemistRecipes = ironCatalog.alchemistRecipes().iterator();
                                    ironCatalog = null;
                                }
                            } catch (RuntimeException | LinkageError failure) {
                                logIronSourceFailure(failure);
                                ironCatalog = null;
                                sourceStep++;
                            }
                        } else if (ironRecipes != null) {
                            unit = "iron spell recipes";
                            sourceTiming = ironTiming;
                            if (ironRecipes.hasNext()) indexIronSpellRecipe(ironRecipes.next());
                            else if (alchemistRecipes.hasNext()) indexIronSpellRecipe(alchemistRecipes.next());
                            else {
                                ironRecipes = null;
                                sourceStep++;
                            }
                        } else if (fluidIndex != null && sourceStep == 7) {
                            unit = "fluid containers";
                            if (fluidIndex.advance(() -> nanoTime.getAsLong() >= deadline)) sourceStep++;
                        } else if (brewingIndex != null) {
                            unit = "vanilla brewing";
                            sourceTiming = brewingTiming;
                            if (brewingIndex.advance(() -> nanoTime.getAsLong() >= deadline)) {
                                brewingIndex = null;
                                sourceStep++;
                            }
                        } else if (sourceStep >= 8) {
                            if (ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) {
                                Item scroll = ForgeRegistries.ITEMS.getValue(
                                        new ResourceLocation(ModIds.IRONS_SPELLBOOKS, "scroll"));
                                scrollEntries = index.getOrDefault(scroll, List.of()).iterator();
                            }
                            phase = BuildPhase.SPELL_SCROLLS;
                        } else {
                            int activeSource = sourceStep;
                            unit = "source " + activeSource;
                            switch (activeSource) {
                                case 0 -> indexFARituals(level, index, seen);
                                case 1 -> indexMarketEntries(index, seen);
                                case 2 -> indexGemCutting(level, index, seen);
                                case 3 -> {
                                    if (ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)
                                            && RSIntegrationConfig.ENABLE_IRONS_SPELLBOOKS.get()) {
                                        unit = "iron spell setup";
                                        sourceTiming = ironTiming;
                                        try {
                                            ironCatalog = new IronSpellBooksRecipeCatalog.IncrementalCatalog(level);
                                        } catch (RuntimeException | LinkageError failure) {
                                            logIronSourceFailure(failure);
                                        }
                                    }
                                }
                                case 4 -> indexDistantWorldsFiron(index, seen);
                                case 5 -> indexPmmoSalvage(index, seen);
                                case 6 -> {
                                    unit = "vanilla brewing setup";
                                    sourceTiming = brewingTiming;
                                    brewingIndex = VanillaBrewingCatalog.incrementalIndex(level, index, seen, projected);
                                }
                                case 7 -> fluidIndex = FluidContainerCatalog.incrementalIndex(
                                        level, index, seen, projected, this::isCurrent);
                                default -> { }
                            }
                            if (ironCatalog == null && activeSource != 6 && activeSource != 7) sourceStep++;
                        }
                    }
                    case SPELL_SCROLLS -> {
                        if (!scrollEntries.hasNext()) {
                            outputItems = index.keySet().iterator();
                            phase = BuildPhase.OUTPUT_IDS;
                            continue;
                        }
                        Entry entry = scrollEntries.next();
                        ItemStack output = ModRecipeHandlers.tryGetResultItem(
                                entry.recipe(), level.registryAccess());
                        var key = IronSpellBooksRecipeCatalog.spellScrollKey(output);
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
                            for (Entry entry : index.get(output)) producers.add(entry.recipe().getId());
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

        private static void logIronSourceFailure(Throwable failure) {
            RSIntegrationMod.LOGGER.warn(
                    "[RecipeCatalog] Iron spell dynamic source unavailable; retaining other recipe sources", failure);
        }

        private void indexIronSpellRecipe(IronSpellBooksRecipe recipe) {
            long started = System.nanoTime();
            if (!seen.add(recipe.getId())) return;
            ItemStack output = recipe.getResultItem(level.registryAccess());
            if (output.isEmpty()) return;
            String machinePath = switch (recipe.machine()) {
                case SCROLL_FORGE -> "scroll_forge";
                case ARCANE_ANVIL -> "arcane_anvil";
                case ALCHEMIST_CAULDRON -> "alchemist_cauldron";
            };
            ResourceLocation typeId = new ResourceLocation("irons_spellbooks", machinePath);
            ModType type = ModType.byId("irons_spellbooks_" + machinePath);
            index.computeIfAbsent(output.getItem(), key -> new ArrayList<>())
                    .add(new Entry(recipe, type, typeId, true));
            if (recipe.isInkBottling() && type != ModType.GENERIC) {
                long graphStarted = System.nanoTime();
                // 与库存快照和执行共用严格匹配的流体凭据，数量仍按 mB 计算。
                var specs = new IronSpellBooksRecipeHandler().getIngredients(recipe);
                var node = ImmutableRecipeGraphProjector.projectRecipe(
                        recipe.getId(), output, specs, type.id(), typeId);
                timing.graphNanos += System.nanoTime() - graphStarted;
                if (node != null) {
                    projected.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
                }
            }
            RecipeIndexDiagnostics.record("iron_spell_recipe",
                    System.nanoTime() - started, recipe.getId(), recipe.machine(),
                    recipe.getClass(), recipe.getIngredients().size(), index.size());
        }

        BuildInput input() {
            if (phase != BuildPhase.COMPLETE) throw new IllegalStateException("Recipe capture incomplete");
            return new BuildInput(index, projected, catalystRoutes, catalystOutputs,
                    catalystRecipes, scrolls, producersByOutput);
        }
    }

    private static IndexOutcome indexRecipe(Level level, Map<Item, List<Entry>> target,
                                            Set<ResourceLocation> seen,
                                            Map<ImmutableRecipeGraph.MaterialRef,
                                                    List<ImmutableRecipeGraph.RecipeNode>> projected,
                                            Set<ResourceLocation> catalystOutputIds,
                                            Set<ResourceLocation> catalystRecipeIds,
                                            Map<Item, List<ReusableCatalystRoute>> catalystRoutes,
                                            BuildTiming timing, Recipe<?> recipe) {
        if (!seen.add(recipe.getId())) return IndexOutcome.DUPLICATE;
        if (RecursiveRecipePolicy.isExcluded(recipe)) return IndexOutcome.EXCLUDED;

        ModRecipeHandler handler = ModRecipeHandlers.claimFor(recipe).winner();
        List<ImmutableRecipeGraph.RecipeNode> resourceNodes =
                handler == null ? null : handler.projectImmutableRecipes(recipe);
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

        Entry entry = new Entry(recipe, type, typeId);
        if (!result.isEmpty()) {
            target.computeIfAbsent(result.getItem(), key -> new ArrayList<>()).add(entry);
        }
        if (!result.isEmpty()
                && ModList.get().isLoaded(ModIds.MINERS_DELIGHT)
                && MinersDelightCopperPotSupport.isCompatibleRecipe(recipe)) {
            ModType copperPotType = ModType.findById(ModIds.ID_MD_COPPER_POT);
            if (copperPotType != null) {
                ItemStack copperResult = MinersDelightCopperPotSupport.convertResult(result);
                if (!copperResult.isEmpty()) {
                    Entry copperEntry = new Entry(recipe, copperPotType, typeId);
                    target.computeIfAbsent(copperResult.getItem(), key -> new ArrayList<>())
                            .add(copperEntry);
                }
            }
        }
        List<IngredientSpec> craftingSpecs = null;
        if (!result.isEmpty() && recipe instanceof CraftingRecipe crafting) {
            craftingSpecs = RecipeIngredients.extractCraftingIngredientSpecs(crafting);
            if (craftingSpecs.stream().anyMatch(spec -> spec.role() == DemandRole.CATALYST)) {
                ResourceLocation outputId = ForgeRegistries.ITEMS.getKey(result.getItem());
                if (outputId != null) catalystOutputIds.add(outputId);
                catalystRecipeIds.add(recipe.getId());
                catalystRoutes.computeIfAbsent(result.getItem(), ignored -> new ArrayList<>())
                        .add(new ReusableCatalystRoute(recipe.getId(), result, craftingSpecs));
            }
        }
        if (resourceNodes != null) {
            for (ImmutableRecipeGraph.RecipeNode node : resourceNodes) {
                projected.computeIfAbsent(
                        node.output(), ignored -> new ArrayList<>()).add(node);
            }
        } else if (type == ModType.GENERIC && recipe instanceof CraftingRecipe crafting) {
            long graphStarted = System.nanoTime();
            ImmutableRecipeGraph.RecipeNode node =
                    ImmutableRecipeGraphProjector.projectCraftingRecipe(
                            crafting, result, craftingSpecs);
            timing.graphNanos += System.nanoTime() - graphStarted;
            if (node != null) {
                projected.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
            }
        } else if (isTypedPureProjectionCandidate(handler, type, recipe)) {
            long graphStarted = System.nanoTime();
            List<IngredientSpec> declaredSpecs = handler.getIngredients(recipe);
            List<IngredientSpec> typedSpecs = declaredSpecs == null ? null
                    : handler.getRecursiveScaledIngredients(recipe, declaredSpecs.stream()
                            .map(spec -> ScaledIngredientSpec.of(spec, spec.count()))
                            .toList()).stream()
                    .map(spec -> new IngredientSpec(spec.ingredient(),
                            SaturatingLongMath.clampToInt(spec.count()), spec.consumption()))
                    .toList();
            boolean runtimeNbt = handler.hasRuntimeDependentPrimaryNbt(recipe);
            ImmutableRecipeGraph.RecipeNode node = typedSpecs == null ? null
                    : ImmutableRecipeGraphProjector.projectRecipe(
                    recipe, result, typedSpecs, type.id(), typeId,
                    !runtimeNbt);
            if (runtimeNbt && "malum".equals(type.id())) {
                RSIntegrationMod.LOGGER.debug(
                        "[RecipeCatalog] runtime NBT recipe={} output={} count={} projected={} outputNbt=UNKNOWN",
                        recipe.getId(), ForgeRegistries.ITEMS.getKey(result.getItem()),
                        result.getCount(), node != null);
            }
            if (recipe instanceof SmithingTransformRecipe
                    && typedSpecs != null && typedSpecs.size() == 3) {
                RSIntegrationMod.LOGGER.debug(
                        "[RecipeCatalog] smithing transform recipe={} base={} output={} projected={}",
                        recipe.getId(), Arrays.toString(typedSpecs.get(1).ingredient().getItems()),
                        ForgeRegistries.ITEMS.getKey(result.getItem()), node != null);
            }
            timing.graphNanos += System.nanoTime() - graphStarted;
            if (node != null) {
                projected.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
            }
        }
        if (handler != null) {
            for (ItemStack secondary : handler.getSecondaryOutputs(recipe, level.registryAccess())) {
                if (!secondary.isEmpty()) {
                    target.computeIfAbsent(secondary.getItem(), key -> new ArrayList<>()).add(entry);
                }
            }
        }
        return IndexOutcome.INDEXED;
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
        if (ExternalIntegrationRuntime.isExternalType(claimedType)) {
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

    static boolean isTypedPureProjectionCandidate(ModRecipeHandler handler, ModType type,
                                                   Recipe<?> recipe) {
        return handler != null && type != null && recipe != null
                && allowsPureProjection(handler, type, recipe)
                && handler.supportsBackgroundPlanning(recipe);
    }

    /**
     * 机器类型审计与配方级声明的统一放行判定。
     *
     * <p>{@code SUPPORTED}/{@code UNAUDITED} 直接放行；{@code CONDITIONAL} 要求处理器
     * 声明该配方产物完全确定；{@code UNSUPPORTED} 只允许处理器显式点名放行。</p>
     */
    static boolean allowsPureProjection(ModRecipeHandler handler, ModType type,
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

    private static Map<Item, List<Entry>> freezeIndex(Map<Item, List<Entry>> mutable) {
        Map<Item, List<Entry>> frozen = new HashMap<>(mutable.size());
        mutable.forEach((item, entries) -> frozen.put(item, List.copyOf(entries)));
        // 私有快照的列表已冻结，只需包装 Map，避免再次复制大型索引。
        return Collections.unmodifiableMap(frozen);
    }

    /** 按法术和等级直接查找生产配方，无需遍历所有卷轴配方。 */
    public static List<Entry> spellScrollCandidates(Level level, ItemStack requested) {
        BuildResult ready = readyGeneration(level).result;
        var key = IronSpellBooksRecipeCatalog.spellScrollKey(requested);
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

        private void recordRecipe(Recipe<?> recipe, long elapsedNanos) {
            if (elapsedNanos <= slowestRecipeNanos) return;
            slowestRecipeNanos = elapsedNanos;
            slowestRecipe = recipe.getId();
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

    static String summarizeUnknownRecipeTypes(Map<String, UnknownRecipeTypeStats> types) {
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

    static final class UnknownRecipeTypeStats {
        private int count;
        private final List<ResourceLocation> samples = new ArrayList<>(3);

        void record(ResourceLocation recipeId) {
            count++;
            if (samples.size() < 3) samples.add(recipeId);
        }
    }

    private static int indexPmmoSalvage(Map<Item, List<Entry>> idx,
                                        Set<ResourceLocation> seen) {
        if (!ModList.get().isLoaded(ModIds.PMMO)
                || RSIntegrationConfig.ENABLE_PMMO == null
                || !RSIntegrationConfig.ENABLE_PMMO.get()) return 0;
        int count = 0;
        for (var recipe : PmmoSalvageCatalog.refresh()) {
            if (!seen.add(recipe.getId())) continue;
            ItemStack output = recipe.getResultItem(RegistryAccess.EMPTY);
            if (output.isEmpty()) continue;
            idx.computeIfAbsent(output.getItem(), key -> new ArrayList<>()).add(new Entry(
                    recipe, ModType.byId(PmmoRSModule.TYPE_ID),
                    new ResourceLocation(RSIntegrationMod.MOD_ID, "pmmo_salvage"), true));
            count++;
        }
        return count;
    }

    private static int indexGemCutting(Level level, Map<Item, List<Entry>> idx, Set<ResourceLocation> seen) {
        if (!ModList.get().isLoaded("apotheosis")) return 0;
        int count = 0;
        for (var recipe : ApotheosisGemCuttingCatalog.allRecipes()) {
            if (!seen.add(recipe.getId())) continue;
            ItemStack output = recipe.getResultItem(level.registryAccess());
            idx.computeIfAbsent(output.getItem(), key -> new ArrayList<>()).add(new Entry(
                    recipe, ModType.byId("apotheosis_gem_cutting"),
                    new ResourceLocation("apotheosis", "gem_cutting"), true));
            count++;
        }
        return count;
    }

    // 禁忌与奥秘仪式索引

    private static volatile boolean faClassesProbed;
    private static volatile boolean faAvailable;
    private static volatile ResourceKey<?> faRitualKey;
    private static volatile Class<?> faCreateItemResultClass;
    private static volatile Class<?> faUpgradeTierResultClass;
    private static volatile Method faSetTierOnStack;
    private static volatile Item faForgeBlockItem;

    private static void probeFaClasses() {
        if (faClassesProbed) return;
        faClassesProbed = true;
        try {
            Class<?> faRegistries = Class.forName(
                    "com.stal111.forbidden_arcanus.core.registry.FARegistries");
            Field f = faRegistries.getField("RITUAL");
            f.setAccessible(true);
            faRitualKey = (ResourceKey<?>) f.get(null);
            faCreateItemResultClass = Class.forName(
                    "com.stal111.forbidden_arcanus.common.block.entity.forge.ritual.result.CreateItemResult");
            faUpgradeTierResultClass = Class.forName(
                    "com.stal111.forbidden_arcanus.common.block.entity.forge.ritual.result.UpgradeTierResult");
            faAvailable = true;
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RecipeIndex] FA classes not available", e);
            faAvailable = false;
        }
    }

    /** 按原生 JEI 的方式，用 {@code setTierOnStack} 将升级等级写入锻炉物品。 */
    private static ItemStack rsi$makeFaUpgradeOutput(int upgradedTier) {
        try {
            if (faForgeBlockItem == null) {
                Block block = ForgeRegistries.BLOCKS.getValue(
                        new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                if (block == null) return ItemStack.EMPTY;
                faForgeBlockItem = block.asItem();
            }
            if (faSetTierOnStack == null) {
                Class<?> hfbClass = Class.forName(
                        "com.stal111.forbidden_arcanus.common.block.HephaestusForgeBlock");
                faSetTierOnStack = Reflect.findMethod(hfbClass, "setTierOnStack",
                        new Class<?>[]{ItemStack.class, int.class});
            }
            if (faSetTierOnStack == null) return ItemStack.EMPTY;
            ItemStack stack = new ItemStack(faForgeBlockItem);
            return (ItemStack) faSetTierOnStack.invoke(null, stack, upgradedTier);
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RecipeIndex] FA upgrade output failed", e);
            return ItemStack.EMPTY;
        }
    }

    /** 获取 {@code result()} 为空或产物类型未知时的仪式兜底产物。 */
    private static ItemStack rsi$faFallbackOutput(Object ritual, ResourceLocation id) {
        try {
            var m = Reflect.findMethod(ritual.getClass(), "mainIngredient", new Class<?>[0]);
            if (m == null) return ItemStack.EMPTY;
            Object main = m.invoke(ritual);
            if (main instanceof Ingredient ing && !ing.isEmpty()) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    RSIntegrationMod.LOGGER.debug("[RecipeIndex] FA fallback output for {}: {}",
                            id, ItemStackUtils.registryId(items[0]));
                    return items[0].copy();
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RecipeIndex] FA fallback output failed for {}", id, e);
        }
        return ItemStack.EMPTY;
    }

    /** 索引 {@code FARegistries.RITUAL} 中有物品产物的仪式，返回入库数量。 */
    @SuppressWarnings("unchecked")
    private static int indexFARituals(Level level, Map<Item, List<Entry>> idx,
                                      Set<ResourceLocation> seen) {
        probeFaClasses();
        if (!faAvailable || faRitualKey == null) return 0;
        int count = 0;
        try {
            Registry<Object> faRegistry =
                    (Registry<Object>)
                    level.registryAccess().registryOrThrow(
                            (ResourceKey<? extends Registry<Object>>)
                            (Object) faRitualKey);

            for (var entry : faRegistry.entrySet()) {
                ResourceLocation id = entry.getKey().location();
                Object ritual = entry.getValue();
                if (ritual == null || !seen.add(id)) continue;
                try {
                    Method getResult = Reflect.findMethod(ritual.getClass(),
                            "result", new Class<?>[0]);
                    Object result = getResult != null ? getResult.invoke(ritual) : null;

                    ItemStack output = ItemStack.EMPTY;
                    if (result != null && faCreateItemResultClass.isInstance(result)) {
                        Method getStack = Reflect.findMethod(result.getClass(),
                                "getResult", new Class<?>[0]);
                        if (getStack != null) {
                            Object s = getStack.invoke(result);
                            if (s instanceof ItemStack st && !st.isEmpty())
                                output = st;
                        }
                    } else if (result != null && faUpgradeTierResultClass != null
                            && faUpgradeTierResultClass.isInstance(result)) {
                        int from = 0, to = 0;
                        try {
                            Method getFrom = Reflect.findMethod(result.getClass(), "getRequiredTier", new Class<?>[0]);
                            Method getTo = Reflect.findMethod(result.getClass(), "getUpgradedTier", new Class<?>[0]);
                            if (getFrom != null) from = (int) getFrom.invoke(result);
                            if (getTo != null) to = (int) getTo.invoke(result);
                        } catch (Exception e) { RSIntegrationMod.LOGGER.debug("[RecipeIndex] tier read failed", e); }
                        output = rsi$makeFaUpgradeOutput(to);
                        if (output.isEmpty()) continue;
                        FaRitualWrapper wrapper = new FaRitualWrapper(id, ritual, output, from, to);
                        Entry entryObj = new Entry(wrapper, ModType.byId(ModIds.FORBIDDEN_ARCANUS),
                                new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                        idx.computeIfAbsent(output.getItem(),
                                k -> new ArrayList<>()).add(entryObj);
                        count++;
                        continue;
                    }

                    // 原地修改物品的仪式可能没有显式产物，取主材料的首个匹配物品兜底。
                    if (output.isEmpty()) {
                        output = rsi$faFallbackOutput(ritual, id);
                    }
                    if (output.isEmpty()) continue;

                    FaRitualWrapper wrapper = new FaRitualWrapper(id, ritual, output);
                    Entry entryObj = new Entry(wrapper, ModType.byId(ModIds.FORBIDDEN_ARCANUS),
                            new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                    idx.computeIfAbsent(output.getItem(),
                            k -> new ArrayList<>()).add(entryObj);
                    count++;
                } catch (Exception e) {
                    RSIntegrationMod.LOGGER.debug("[RecipeIndex] Failed to index FA ritual {}", id, e);
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RecipeIndex] FA ritual scan failed", e);
        }
        return count;
    }

    // 市场交易索引

    private static volatile boolean marketClassesProbed;
    private static volatile boolean marketAvailable;
    private static volatile Object marketRegistryInst;

    private static void probeMarket() {
        if (marketClassesProbed && marketAvailable) return;
        marketClassesProbed = true;
        try {
            Class<?> registryClass = Class.forName(
                    "net.blay09.mods.farmingforblockheads.registry.MarketRegistry");
            Field instField = registryClass.getField("INSTANCE");
            marketRegistryInst = instField.get(null);
            marketAvailable = marketRegistryInst != null;
            if (!marketAvailable) {
                RSIntegrationMod.LOGGER.warn("[RecipeIndex] MarketRegistry INSTANCE is null — market entries will be skipped");
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RecipeIndex] MarketRegistry not available — market entries will be skipped: {}", e.toString());
            marketAvailable = false;
        }
    }

    private static int indexMarketEntries(Map<Item, List<Entry>> idx,
                                           Set<ResourceLocation> seen) {
        probeMarket();
        if (!marketAvailable || marketRegistryInst == null) return 0;
        int count = 0;
        try {
            // 优先调用注册表的静态访问方法，旧版本回退到实例方法。
            Class<?> registryClass = Class.forName(
                    "net.blay09.mods.farmingforblockheads.registry.MarketRegistry");
            Method getEntries = Reflect.findMethod(registryClass,
                    "getEntries", new Class<?>[0]);
            if (getEntries == null) {
                RSIntegrationMod.LOGGER.warn("[RecipeIndex] MarketRegistry.getEntries() method not found");
                return 0;
            }
            @SuppressWarnings("unchecked")
            Object entriesValue = getEntries.invoke(
                    Modifier.isStatic(getEntries.getModifiers())
                            ? null : marketRegistryInst);
            Collection<Object> entries = (Collection<Object>) entriesValue;
            if (entries == null || entries.isEmpty()) {
                // 市场重载事件可能还没触发，重置探测状态以便下次构建重新读取。
                RSIntegrationMod.LOGGER.warn("[RecipeIndex] MarketRegistry has {} entries — will retry on next build",
                        entries == null ? "null" : "0");
                marketClassesProbed = false;
                return 0;
            }

            Class<?> entryClass = null;
            Method getOutput = null;
            Method getCost = null;
            Method getEntryId = null;

            for (Object entry : entries) {
                if (entry == null) continue;
                try {
                    if (entryClass == null) {
                        entryClass = entry.getClass();
                        getOutput = Reflect.findMethod(entryClass, "getOutputItem", new Class<?>[0]);
                        getCost = Reflect.findMethod(entryClass, "getCostItem", new Class<?>[0]);
                        getEntryId = Reflect.findMethod(entryClass, "getEntryId", new Class<?>[0]);
                        if (getOutput == null || getCost == null || getEntryId == null) {
                            RSIntegrationMod.LOGGER.warn("[RecipeIndex] Market entry methods not found");
                            return 0;
                        }
                    }

                    ItemStack output = (ItemStack) getOutput.invoke(entry);
                    ItemStack cost = (ItemStack) getCost.invoke(entry);
                    UUID uuid = (UUID) getEntryId.invoke(entry);

                    if (output.isEmpty() || cost.isEmpty()) continue;

                    // 跳过成本和产物相同的交易，避免循环依赖。
                    if (ItemStack.isSameItem(output, cost)) continue;

                    ResourceLocation rid = new ResourceLocation(ModIds.FARMINGFORBLOCKHEADS, "market/" + uuid);
                    if (!seen.add(rid)) continue;

                    MarketRecipeWrapper wrapper =
                            new MarketRecipeWrapper(uuid, output, cost);
                    ModType type = ModType.FARMINGFORBLOCKHEADS_MARKET;
                    Entry indexEntry = new Entry(wrapper, type,
                            new ResourceLocation(ModIds.FARMINGFORBLOCKHEADS, "market"));
                    idx.computeIfAbsent(output.getItem(), k -> new ArrayList<>()).add(indexEntry);
                    count++;
                } catch (Exception e) {
                    RSIntegrationMod.LOGGER.debug("[RecipeIndex] Failed to index market entry", e);
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.warn("[RecipeIndex] Market entry scan failed", e);
        }
        return count;
    }

    // Distant Worlds 祭坛配方索引

    private static int indexDistantWorldsFiron(Map<Item, List<Entry>> idx,
                                                Set<ResourceLocation> seen) {
        if (!ModList.get().isLoaded(ModIds.DISTANT_WORLDS)) return 0;
        ModType type = ModType.byId(LithumAltarRecipeResolver.TYPE_ID);
        if (type == ModType.GENERIC) return 0;
        int count = 0;
        for (LithumAltarRecipeDefinition definition : LithumAltarRecipeResolver.definitions()) {
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(
                    LithumAltarRecipeResolver.MOD_ID, definition.currentRecipe());
            if (!seen.add(id) || !LithumAltarRecipeResolver.isComplete(definition)) continue;
            LithumAltarRecipeWrapper wrapper = new LithumAltarRecipeWrapper(id, definition);
            Entry entry = new Entry(wrapper, type,
                    ResourceLocation.fromNamespaceAndPath("rs_integration", "lithum_altar_firon"));
            idx.computeIfAbsent(definition.output().getItem(), ignored -> new ArrayList<>()).add(entry);
            count++;
        }
        return count;
    }

    /**
     * 产物与所有非空输入的物品类型一致时，视为原样复制（如 CraftTweaker 的
     * {@code .copy()}）。这种配方会造成自动合成循环依赖，必须跳过。
     *
     * <p>产物只与部分输入同类时不算原样复制。例如锻造改造仍消耗模板和附加材料，
     * 即使武器类型不变，也应保留配方。</p>
     */
    static boolean isIdentityRecipe(Recipe<?> recipe, ItemStack result,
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
            boolean hasDistinctInput = false;
            boolean hasCandidate = false;
            for (ItemStack opt : ing.getItems()) {
                if (opt.isEmpty()) continue;
                hasCandidate = true;
                if (opt.getItem() != resultItem) hasDistinctInput = true;
            }
            if (!hasCandidate || hasDistinctInput) return false;
        }
        return anyNonEmpty;
    }

    /** 使缓存索引失效，例如在配方重载时调用。 */
    public static synchronized void invalidate() {
        buildEpoch++;
        generation = null;
        discardBuild();
        lastDriftCheckTick = Long.MIN_VALUE;
        generationBuildFailed = false;
        if (ModList.get().isLoaded(ModIds.IRONS_SPELLBOOKS)) {
            IronSpellBooksRecipeCatalog.invalidate();
        }
        FluidContainerCatalog.invalidate();
        VanillaBrewingCatalog.invalidate();
        RecipeIndexDiagnostics.reset();
        ImmutableRecipeGraphProjector.clearCache();
        CraftPlanningRuntime.clearPlanCache();
    }

}
