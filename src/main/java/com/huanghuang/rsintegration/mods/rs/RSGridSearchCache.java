package com.huanghuang.rsintegration.mods.rs;

import com.huanghuang.rsintegration.client.recipe.RecipeBrowserBridge;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserJeiAdapter;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.PinyinUtil;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.stack.IGridStack;
import com.refinedmods.refinedstorage.screen.grid.view.IGridView;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * Incremental search engine for Refined Storage grid filters (#tooltip, $tag, @mod).
 * Zero-idle background executors, per-mode lane state, progressive match streaming,
 * and gzip disk tooltip caching.
 */
@OnlyIn(Dist.CLIENT)
public final class RSGridSearchCache {
    private static final int[] MODES = { GridSearchQuery.TOOLTIP, GridSearchQuery.TAG, GridSearchQuery.MOD };
    private static final int PREWARM_MODES = GridSearchQuery.TOOLTIP | GridSearchQuery.TAG | GridSearchQuery.MOD;

    private static final class Entry {
        int readyMask;
        String tooltipSeed, tooltip, tags, mod, stableKey;
        boolean diskLookupCounted;
        boolean isReady(int mode) { return (readyMask & mode) != 0; }
        @Nullable String value(int mode) {
            return switch (mode) {
                case GridSearchQuery.TOOLTIP -> tooltip;
                case GridSearchQuery.TAG -> tags;
                case GridSearchQuery.MOD -> mod;
                default -> null;
            };
        }
    }

    /** Encapsulates per-search-mode queues, candidate texts, versions, and stats. */
    private static final class ModeLane {
        final int mode;
        final ArrayDeque<UUID> pending = new ArrayDeque<>();
        final Set<UUID> queued = new HashSet<>();
        final Map<String, String> texts = new LinkedHashMap<>();
        SubstringCandidateIndex index = new SubstringCandidateIndex();
        long textVersion, publishedVersion, indexVersion, rebuildDueNanos;
        boolean buildInFlight;
        long builds, buildNanos, buildMaxNanos, candidateIndexBuilds;
        int candidateIndexEntries;

        ModeLane(int mode) { this.mode = mode; }

        void clearQueue() { pending.clear(); queued.clear(); }

        void resetCandidateIndex() {
            buildInFlight = false; rebuildDueNanos = 0L; candidateIndexEntries = 0;
            index = new SubstringCandidateIndex();
            texts.clear();
            textVersion = 0L; publishedVersion = 0L;
        }

        void resetMetrics() { builds = 0L; buildNanos = 0L; buildMaxNanos = 0L; candidateIndexBuilds = 0L; }

        void recordBuild(long elapsed) {
            builds++; buildNanos += elapsed; buildMaxNanos = Math.max(buildMaxNanos, elapsed);
        }

        long avgMicros() { return builds == 0 ? 0 : buildNanos / builds / 1_000L; }
        boolean isIndexReady() { return publishedVersion == textVersion; }
        boolean isDue(long now) { return publishedVersion != textVersion && (rebuildDueNanos == 0L || now >= rebuildDueNanos); }
    }

    private static final class Metrics {
        long matchBuilds, matchNanos, matchMaxNanos;
        long candidateLookups, candidateTotal, candidateMax;
        long candidateIndexBuilds, candidateIndexNanos, candidateIndexMaxNanos, candidateCopyNanos, candidateCopyMaxNanos;
        long snapshotSyncs, transientEmptySnapshots, deferredEmptySnapshots;
        int oldStableKeys, newStableKeys, retainedStableKeys, removedStableKeys, addedStableKeys, fallbackUuidKeys;
        long directScans, invertedScans, prefixScans;
        long tooltipCaptures, tooltipCaptureNanos, tooltipCaptureMaxNanos;
        long partialRefreshes, firstResultCount, firstResultNanos, firstResultMaxNanos;
        long diskHits, diskMisses, diskLoadNanos, diskSaveNanos, diskLoadedEntries, diskSavedEntries;
        long jeiSeedBuilds, jeiSeedNanos, jeiSeedMatches;
        long prewarmBuilds, prewarmNanos, prewarmHits;
        boolean currentQueryRendered;
    }

    private record MatchResult(Set<UUID> ids, long indexVersion, boolean complete) {}
    private record TooltipTicket(long generation, long taskId) {}
    private record TooltipCompletion(UUID id, String stableKey, long generation, long taskId, String text, long buildNanos) {}
    private record PrewarmCompletion(String stableKey, long generation, String text, long buildNanos) {}
    private record ModCompletion(long session, String key, String text, long buildNanos) {}
    private record CandidateIndexCompletion(long session, int mode, SubstringCandidateIndex index, long version,
                                            int entries, long copyNanos, long buildNanos, @Nullable RuntimeException failure) {}
    private record DiskLoadCompletion(String context, GridSearchDiskStore.LoadResult result, long elapsedNanos) {}
    private record DiskSaveCompletion(String context, int entries, long elapsedNanos, IOException failure) {}
    private enum DiskState { UNINITIALIZED, LOADING, READY, DISABLED }

    private static final class MatchJob {
        final List<GridSearchQuery.Term> terms;
        int termIndex, candidateIndex;
        GridSearchQuery.Term currentTerm;
        List<UUID> candidates = List.of();
        Set<UUID> matches = Set.of();
        long startedNanos, sourceVersion;
        String candidateSource = "none";
        SolCarrotSearchStatus.Query solCarrotQuery = SolCarrotSearchStatus.Query.NONE;
        MatchJob(List<GridSearchQuery.Term> terms) { this.terms = terms; }
        boolean isComplete() { return termIndex >= terms.size() && currentTerm == null; }
    }

    private static final ModeLane[] LANES = {
            new ModeLane(GridSearchQuery.TOOLTIP), new ModeLane(GridSearchQuery.TAG), new ModeLane(GridSearchQuery.MOD)
    };
    private static final Map<UUID, Entry> CACHE = new HashMap<>();
    private static final LinkedHashMap<String, String> STABLE_TOOLTIP_CACHE = new LinkedHashMap<>(4_096, 0.75F, true);
    private static final Map<String, String> STABLE_TAG_CACHE = new HashMap<>();
    private static final Map<String, String> MOD_TEXT_CACHE = new HashMap<>();
    private static final Map<UUID, IGridStack> PRESENT_STACKS = new LinkedHashMap<>();
    private static final StableCandidateBindings CANDIDATE_BINDINGS = new StableCandidateBindings();
    private static final TransientEmptySnapshotGuard EMPTY_SNAPSHOT_GUARD = new TransientEmptySnapshotGuard();
    private static final LinkedHashMap<GridSearchQuery.Term, MatchResult> MATCH_CACHE = new LinkedHashMap<>(32, 0.75F, true);
    private static final Set<GridSearchQuery.Term> JEI_SEEDED_TERMS = new HashSet<>();
    private static final Map<UUID, TooltipTicket> IN_FLIGHT_TOOLTIPS = new HashMap<>();
    private static final ConcurrentLinkedQueue<TooltipCompletion> TOOLTIP_COMPLETIONS = new ConcurrentLinkedQueue<>();
    private static final Set<String> PREWARM_TOOLTIPS_IN_FLIGHT = new HashSet<>();
    private static final ConcurrentLinkedQueue<PrewarmCompletion> PREWARM_COMPLETIONS = new ConcurrentLinkedQueue<>();
    private static final Map<String, List<UUID>> MOD_WAITERS = new HashMap<>();
    private static final ConcurrentLinkedQueue<ModCompletion> MOD_COMPLETIONS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<DiskLoadCompletion> DISK_LOAD_COMPLETIONS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<DiskSaveCompletion> DISK_SAVE_COMPLETIONS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<CandidateIndexCompletion> CANDIDATE_INDEX_COMPLETIONS = new ConcurrentLinkedQueue<>();

    private static final AtomicInteger TOOLTIP_WORKER_IDS = new AtomicInteger();
    private static final ThreadPoolExecutor TOOLTIP_EXECUTOR = zeroIdlePool(
            RSIntegrationConfig.DEFAULT_GRID_SEARCH_PINYIN_WORKERS, Integer.MAX_VALUE,
            () -> "RSI-Grid-Pinyin-" + TOOLTIP_WORKER_IDS.incrementAndGet());
    private static final ThreadPoolExecutor DISK_EXECUTOR = zeroIdlePool(1, 2, () -> "RSI-Grid-Search-Disk");
    private static final ThreadPoolExecutor CANDIDATE_INDEX_EXECUTOR = zeroIdlePool(1, 1, () -> "RSI-Grid-Candidate-Index");
    private static final ThreadLocal<StringBuilder> SHARED_BUILDER = ThreadLocal.withInitial(() -> new StringBuilder(512));

    private static Metrics metrics = new Metrics();
    private static long publishedMatchRevision, renderedMatchRevision, lastPartialRefreshNanos;
    private static GridScreen currentScreen, deferredEmptyScreen;
    private static IGridView currentView, deferredEmptyView;
    private static int requestedModes = PREWARM_MODES, queueCursor;
    private static long tooltipGeneration, nextTooltipTaskId, sessionGeneration, candidateIndexSession;
    private static long observedSolCarrotRevision = Long.MIN_VALUE;
    private static boolean lastAdvancedTooltipState;
    private static String lastLanguage = "", modFingerprint, diskContext;
    private static DiskState diskState = DiskState.UNINITIALIZED;
    private static boolean diskDirty, diskSaveInFlight;
    private static long diskSaveDueNanos;

    private static List<ItemStack> prewarmStacks = List.of();
    private static int prewarmCursor, prewarmTotal;
    private static long prewarmGeneration;
    private static String prewarmContext;
    private static boolean prewarmInitialized, prewarmCatalogueEnabled, prewarmEnumerated;
    private static boolean cataloguePrewarmCompletionLogged, gridIndexCompletionLogged;
    private static String deferredQueryText;
    private static GridSearchQuery deferredQuery;
    private static long deferredQueryChangedNanos;
    private static MatchJob matchJob;

    private RSGridSearchCache() {}

    private static ThreadPoolExecutor zeroIdlePool(int threads, int queueCap, Supplier<String> nameFn) {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                threads, threads, 30L, TimeUnit.SECONDS,
                queueCap == Integer.MAX_VALUE ? new LinkedBlockingQueue<>() : new LinkedBlockingQueue<>(queueCap),
                r -> { Thread t = new Thread(r, nameFn.get()); t.setDaemon(true); return t; });
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    private static ModeLane lane(int mode) {
        return switch (mode) {
            case GridSearchQuery.TOOLTIP -> LANES[0];
            case GridSearchQuery.TAG -> LANES[1];
            case GridSearchQuery.MOD -> LANES[2];
            default -> throw new IllegalArgumentException("Unknown grid search mode: " + mode);
        };
    }

    // ── Public Event & RS Mixin Entrypoints ─────────────────────

    @SubscribeEvent
    public static void onClientDisconnect(ClientPlayerNetworkEvent.LoggingOut event) { invalidateAll(); }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        ensureDiskCache(mc);
        drainDiskCompletions();
        drainCandidateIndexCompletions();
        maybeScheduleDiskSave(false);
        if (mc.player == null || mc.level == null) return;

        applyDeferredEmptyReset(mc);
        refreshTooltipState(mc);
        refreshSolCarrotState(mc);
        configureTooltipExecutor();
        drainTooltipCompletions();
        drainPrewarmCompletions();
        drainModCompletions();
        maybeScheduleCandidateIndexBuild();

        boolean gridOpen = mc.screen instanceof GridScreen;
        boolean active = gridOpen && deferredQuery != null;
        long budgetNanos = (active
                ? RSIntegrationConfig.GRID_SEARCH_ACTIVE_BUDGET_MICROS.get()
                : RSIntegrationConfig.GRID_SEARCH_IDLE_BUDGET_MICROS.get()) * 1_000L;
        long tickStart = System.nanoTime();
        long deadline = tickStart + budgetNanos;

        if (!gridOpen) {
            detachView();
            processGlobalPrewarm(mc, hasPendingIndexWork() ? tickStart + budgetNanos / 2L : deadline);
            processPending(idlePreferredModes(), deadline);
            maybeLogPrewarmCompletion();
            return;
        }

        GridScreen screen = (GridScreen) mc.screen;
        bindView(screen, screen.getView());
        int preferredModes = active ? deferredQuery.requiredModes() : idlePreferredModes();
        if (active && debounceElapsed()) {
            trySeedFromSynchronizedJei(deferredQueryText, deferredQuery);
            ensureMatchJob(deferredQuery);
            processMatchJob(tickStart + budgetNanos * 2L / 3L);
        }
        processPending(preferredModes, deadline);
        if (!active && System.nanoTime() < deadline) processGlobalPrewarm(mc, deadline);
        maybeLogPrewarmCompletion();

        if (deferredQuery != null && isQueryConverged(deferredQuery) && publishedMatchRevision == renderedMatchRevision) {
            clearDeferredRequest();
        }
        if (deferredQuery != null && hasPublishedResults(deferredQuery) && shouldRefreshPartialResults()) {
            String expectedQuery = deferredQueryText;
            IGridView view = currentView;
            if (view != null && currentScreen != null && expectedQuery.equals(currentScreen.getSearchFieldText())) {
                // 旧原版 sort 在拖拽等不可排序状态直接返回，不能提前宣布匹配结果已经渲染。
                if (RSGridSortCompat.canRefresh(currentScreen.canSort())) {
                    renderedMatchRevision = publishedMatchRevision;
                    lastPartialRefreshNanos = System.nanoTime();
                    RSGridSortCompat.refresh(view);
                }
            } else {
                clearDeferredRequest();
            }
        }
    }

    public static boolean beforeForceSort(GridScreen screen, IGridView view) {
        bindView(screen, view);
        String queryText = screen.getSearchFieldText();
        GridSearchQuery query = GridSearchQuery.parse(queryText);
        if (query.requiredModes() == 0) { clearDeferredRequest(); return true; }
        requestModes(query.requiredModes());
        if (!queryText.equals(deferredQueryText)) {
            deferredQueryChangedNanos = System.nanoTime();
            matchJob = null;
            renderedMatchRevision = publishedMatchRevision;
            metrics.currentQueryRendered = false;
        }
        deferredQueryText = queryText;
        deferredQuery = query;
        trySeedFromSynchronizedJei(queryText, query);
        if (hasPublishedResults(query)) {
            renderedMatchRevision = publishedMatchRevision;
            recordRenderedResults();
            if (isQueryConverged(query)) clearDeferredRequest();
            return true;
        }
        return false;
    }

    public static void onGridReset(GridScreen screen, IGridView view) {
        currentScreen = screen; currentView = view;
        if (deferTransientEmptyReset(screen, view)) return;
        clearDeferredEmptyReset();
        synchronizePresentStacks(view);
        scheduleCurrentQuery();
    }

    public static void onGridDelta(GridScreen screen, IGridView view, IGridStack changed) {
        bindView(screen, view);
        UUID id = changed.getId();
        if (id == null) return;
        IGridStack actual = view.get(id);
        if (deferredEmptyView == view && actual != null) {
            clearDeferredEmptyReset(); synchronizePresentStacks(view); scheduleCurrentQuery(); return;
        }
        boolean wasPresent = PRESENT_STACKS.containsKey(id);
        if (actual == null) {
            if (wasPresent) {
                PRESENT_STACKS.remove(id); CACHE.remove(id);
                removeCandidateKeyMapping(id, true); removeQueued(id);
                invalidateMatches(); scheduleCurrentQuery();
            }
            return;
        }
        PRESENT_STACKS.put(id, actual);
        String prevKey = CANDIDATE_BINDINGS.key(id), actualKey = candidateKey(actual);
        boolean identityChanged = wasPresent && !actualKey.equals(prevKey);
        if (!wasPresent || identityChanged) {
            if (identityChanged) { removeCandidateKeyMapping(id, true); CACHE.remove(id); }
            addCandidateKeyMapping(id, actualKey);
            invalidateMatches();
            enqueueMissing(actual, requestedModes);
            scheduleCurrentQuery();
        }
    }

    public static boolean matchesTooltip(UUID id, String query) { return matches(GridSearchQuery.TOOLTIP, id, query); }
    public static boolean matchesTags(UUID id, String query) { return matches(GridSearchQuery.TAG, id, query); }
    public static boolean matchesMod(UUID id, String query) { return matches(GridSearchQuery.MOD, id, query); }

    private static boolean matches(int mode, UUID id, String query) {
        if (query == null || query.isEmpty()) return true;
        MatchResult res = MATCH_CACHE.get(new GridSearchQuery.Term(mode, query.toLowerCase(Locale.ROOT)));
        return res != null && res.ids().contains(id);
    }

    public static void onJeiRuntimeAvailable() { resetGlobalPrewarm(); }
    public static void onJeiRuntimeUnavailable() { resetGlobalPrewarm(); }

    public static void invalidateAll() {
        maybeScheduleDiskSave(true);
        CACHE.clear(); MOD_TEXT_CACHE.clear(); MOD_WAITERS.clear(); MOD_COMPLETIONS.clear();
        PRESENT_STACKS.clear(); CANDIDATE_BINDINGS.clear(); MATCH_CACHE.clear();
        clearDeferredEmptyReset();
        for (ModeLane l : LANES) { l.clearQueue(); l.indexVersion = 0L; l.resetMetrics(); }
        resetCandidateIndex();
        currentScreen = null; currentView = null; requestedModes = PREWARM_MODES;
        tooltipGeneration++; sessionGeneration++;
        IN_FLIGHT_TOOLTIPS.clear(); TOOLTIP_COMPLETIONS.clear(); TOOLTIP_EXECUTOR.getQueue().clear();
        resetGlobalPrewarm(); clearDeferredRequest();
        metrics = new Metrics();
        publishedMatchRevision = 0L; renderedMatchRevision = 0L; lastPartialRefreshNanos = 0L;
        SolCarrotSearchStatus.clear(); observedSolCarrotRevision = Long.MIN_VALUE;
    }

    public static String metricsSnapshot() {
        Metrics m = metrics;
        return "entries=" + PRESENT_STACKS.size()
                + " ready=" + readyCount(GridSearchQuery.TOOLTIP) + "/" + readyCount(GridSearchQuery.TAG) + "/" + readyCount(GridSearchQuery.MOD)
                + " pending=" + LANES[0].pending.size() + "/" + LANES[1].pending.size() + "/" + LANES[2].pending.size()
                + " indexAvg=" + LANES[0].avgMicros() + "/" + LANES[1].avgMicros() + "/" + LANES[2].avgMicros() + "us"
                + " indexMax=" + LANES[0].buildMaxNanos / 1_000L + "/" + LANES[1].buildMaxNanos / 1_000L + "/" + LANES[2].buildMaxNanos / 1_000L + "us"
                + " tooltipCaptureAvg=" + (m.tooltipCaptures == 0 ? 0 : m.tooltipCaptureNanos / m.tooltipCaptures / 1_000L)
                + "us tooltipCaptureMax=" + m.tooltipCaptureMaxNanos / 1_000L + "us"
                + " matchAvg=" + (m.matchBuilds == 0 ? 0 : m.matchNanos / m.matchBuilds / 1_000L)
                + "us matchMax=" + m.matchMaxNanos / 1_000L + "us"
                + " candidates=" + m.candidateLookups + "/" + (m.candidateLookups == 0 ? 0 : m.candidateTotal / m.candidateLookups) + "/" + m.candidateMax
                + " candidateIndex=" + m.candidateIndexBuilds + "/" + (m.candidateIndexBuilds == 0 ? 0 : m.candidateIndexNanos / m.candidateIndexBuilds / 1_000L) + "/" + m.candidateIndexMaxNanos / 1_000L + "us"
                + " copy=" + (m.candidateIndexBuilds == 0 ? 0 : m.candidateCopyNanos / m.candidateIndexBuilds / 1_000L) + "/" + m.candidateCopyMaxNanos / 1_000L + "us"
                + " modeBuilds=" + LANES[0].candidateIndexBuilds + "," + LANES[1].candidateIndexBuilds + "," + LANES[2].candidateIndexBuilds
                + " entries=" + LANES[0].candidateIndexEntries + "," + LANES[1].candidateIndexEntries + "," + LANES[2].candidateIndexEntries
                + " inflight=" + LANES[0].buildInFlight + "," + LANES[1].buildInFlight + "," + LANES[2].buildInFlight
                + " queue=" + CANDIDATE_INDEX_EXECUTOR.getQueue().size() + "/" + CANDIDATE_INDEX_COMPLETIONS.size()
                + " versions=" + LANES[0].publishedVersion + "," + LANES[1].publishedVersion + "," + LANES[2].publishedVersion
                + "/" + LANES[0].textVersion + "," + LANES[1].textVersion + "," + LANES[2].textVersion
                + " candidatePath=" + m.invertedScans + "/" + m.directScans + "/" + m.prefixScans
                + " stableOverlap=" + m.oldStableKeys + "/" + m.newStableKeys + "/" + m.retainedStableKeys + "/" + m.removedStableKeys + "/" + m.addedStableKeys
                + " fallbackUuid=" + m.fallbackUuidKeys + " snapshotSyncs=" + m.snapshotSyncs
                + " emptyAfterPopulated=" + m.transientEmptySnapshots + " emptyDeferred=" + m.deferredEmptySnapshots
                + " partialRefreshes=" + m.partialRefreshes
                + " firstResultAvg=" + (m.firstResultCount == 0 ? 0 : m.firstResultNanos / m.firstResultCount / 1_000L)
                + "us firstResultMax=" + m.firstResultMaxNanos / 1_000L + "us"
                + " disk=" + diskState.name().toLowerCase(Locale.ROOT) + " hits=" + m.diskHits + " misses=" + m.diskMisses
                + " entries=" + STABLE_TOOLTIP_CACHE.size() + " load=" + m.diskLoadedEntries + "/" + m.diskLoadNanos / 1_000L + "us"
                + " save=" + m.diskSavedEntries + "/" + m.diskSaveNanos / 1_000L + "us"
                + " jeiSeed=" + m.jeiSeedBuilds + "/" + m.jeiSeedMatches + "/" + m.jeiSeedNanos / 1_000L + "us"
                + " prewarm=" + prewarmCursor + "/" + prewarmTotal + " inflight=" + PREWARM_TOOLTIPS_IN_FLIGHT.size()
                + " hits=" + m.prewarmHits + " builds=" + m.prewarmBuilds + "/" + m.prewarmNanos / 1_000L + "us syncBuilds=0";
    }

    // ── Grid Snapshot & Indexing Pipeline ───────────────────────

    private static void bindView(GridScreen screen, IGridView view) {
        if (screen == currentScreen && view == currentView) return;
        currentScreen = screen; currentView = view;
        if (deferTransientEmptyReset(screen, view)) return;
        clearDeferredEmptyReset();
        synchronizePresentStacks(view);
    }

    private static void synchronizePresentStacks(IGridView view) {
        PRESENT_STACKS.clear();
        Map<UUID, String> bindings = new HashMap<>();
        int fallbackUuids = 0;
        for (IGridStack stack : view.getAllStacks()) {
            // RS 也会创建没有网络标识的展示物品。
            if (stack == null || stack.getId() == null) continue;
            PRESENT_STACKS.put(stack.getId(), stack);
            String stableKey = stableStackKey(stack);
            if (stableKey == null) fallbackUuids++;
            bindings.put(stack.getId(), stableKey != null ? stableKey : "grid|" + stack.getId());
        }
        var rep = CANDIDATE_BINDINGS.replace(bindings);
        for (String removed : rep.removedKeys()) removeCandidateTexts(removed);
        metrics.snapshotSyncs++;
        if (rep.oldKeys() > 0 && rep.newKeys() == 0) metrics.transientEmptySnapshots++;
        metrics.oldStableKeys = rep.oldKeys(); metrics.newStableKeys = rep.newKeys();
        metrics.retainedStableKeys = rep.retainedKeys(); metrics.removedStableKeys = rep.removedKeys().size();
        metrics.addedStableKeys = rep.addedKeys().size(); metrics.fallbackUuidKeys = fallbackUuids;
        CACHE.keySet().retainAll(PRESENT_STACKS.keySet());
        for (ModeLane l : LANES) l.clearQueue();
        invalidateMatches();
        for (IGridStack stack : PRESENT_STACKS.values()) enqueueMissing(stack, requestedModes);
    }

    private static void detachView() {
        if (currentView == null && currentScreen == null) return;
        clearDeferredEmptyReset();
        currentView = null; currentScreen = null;
        clearDeferredRequest();
    }

    private static void applyDeferredEmptyReset(Minecraft mc) {
        if (deferredEmptyView == null) return;
        if (!(mc.screen instanceof GridScreen s) || s != deferredEmptyScreen || s.getView() != deferredEmptyView) {
            clearDeferredEmptyReset(); return;
        }
        if (!deferredEmptyView.getAllStacks().isEmpty() || !shouldRetainEmptySnapshot(deferredEmptyView)) {
            IGridView view = deferredEmptyView;
            clearDeferredEmptyReset();
            synchronizePresentStacks(view);
            scheduleCurrentQuery();
        }
    }

    private static boolean deferTransientEmptyReset(GridScreen screen, IGridView view) {
        if (!shouldRetainEmptySnapshot(view)) return false;
        if (deferredEmptyView != view) metrics.deferredEmptySnapshots++;
        deferredEmptyScreen = screen; deferredEmptyView = view;
        return true;
    }

    private static boolean shouldRetainEmptySnapshot(IGridView view) {
        return EMPTY_SNAPSHOT_GUARD.shouldRetain(view, view.getAllStacks().isEmpty(), !PRESENT_STACKS.isEmpty(),
                System.nanoTime(), RSIntegrationConfig.GRID_SEARCH_EMPTY_SNAPSHOT_GRACE_MS.get() * 1_000_000L);
    }

    private static void clearDeferredEmptyReset() {
        deferredEmptyScreen = null; deferredEmptyView = null; EMPTY_SNAPSHOT_GUARD.reset();
    }

    private static void refreshTooltipState(Minecraft mc) {
        boolean adv = mc.options.advancedItemTooltips;
        String lang = mc.getLanguageManager().getSelected();
        if (adv == lastAdvancedTooltipState && lang.equals(lastLanguage)) return;
        lastAdvancedTooltipState = adv; lastLanguage = lang;
        invalidateMode(GridSearchQuery.TOOLTIP);
        scheduleCurrentQuery();
    }

    private static void refreshSolCarrotState(Minecraft mc) {
        SolCarrotSearchStatus.refresh(mc.player);
        long rev = SolCarrotSearchStatus.revision();
        if (rev == observedSolCarrotRevision) return;
        observedSolCarrotRevision = rev;
        MATCH_CACHE.entrySet().removeIf(e -> isSolCarrotTerm(e.getKey()));
        if (matchJob != null && matchJob.terms.stream().anyMatch(RSGridSearchCache::isSolCarrotTerm)) matchJob = null;
        publishedMatchRevision++;
        scheduleCurrentQuery();
    }

    private static void invalidateMode(int mode) {
        ModeLane l = lane(mode);
        l.clearQueue();
        for (Entry e : CACHE.values()) {
            e.readyMask &= ~mode;
            if (mode == GridSearchQuery.TOOLTIP) { e.tooltipSeed = null; e.tooltip = null; e.diskLookupCounted = false; }
            else if (mode == GridSearchQuery.TAG) e.tags = null;
            else if (mode == GridSearchQuery.MOD) e.mod = null;
        }
        if (mode == GridSearchQuery.TOOLTIP) { tooltipGeneration++; IN_FLIGHT_TOOLTIPS.clear(); TOOLTIP_COMPLETIONS.clear(); }
        MATCH_CACHE.entrySet().removeIf(e -> e.getKey().mode() == mode);
        JEI_SEEDED_TERMS.removeIf(t -> t.mode() == mode);
        if (!l.texts.isEmpty() || !l.isIndexReady()) { l.texts.clear(); markLaneDirty(l); }
        if (matchJob != null && matchJob.terms.stream().anyMatch(t -> t.mode() == mode)) matchJob = null;
        if ((requestedModes & mode) != 0) for (IGridStack s : PRESENT_STACKS.values()) enqueueMissing(s, mode);
    }

    private static void requestModes(int modes) {
        int added = modes & ~requestedModes;
        requestedModes |= modes;
        if (added != 0) for (IGridStack s : PRESENT_STACKS.values()) enqueueMissing(s, added);
    }

    private static void enqueueMissing(IGridStack stack, int modes) {
        if (modes == 0) return;
        UUID id = stack.getId();
        if (id == null) return;
        if (CANDIDATE_BINDINGS.key(id) == null) addCandidateKeyMapping(id, candidateKey(stack));
        Entry entry = CACHE.computeIfAbsent(id, ignored -> new Entry());
        if (entry.stableKey == null) entry.stableKey = stableStackKey(stack);
        if ((modes & GridSearchQuery.TOOLTIP) != 0) {
            if (entry.tooltipSeed == null) {
                entry.tooltipSeed = normalize(stack.getName());
                String key = CANDIDATE_BINDINGS.key(id);
                if (key != null && !LANES[0].texts.containsKey(key)) updateCandidateText(id, GridSearchQuery.TOOLTIP, entry.tooltipSeed);
            }
            hydrateTooltipFromDisk(id, entry);
        }
        if ((modes & GridSearchQuery.TAG) != 0 && !entry.isReady(GridSearchQuery.TAG) && entry.stableKey != null) {
            String cached = STABLE_TAG_CACHE.get(entry.stableKey);
            if (cached != null) { entry.tags = cached; markReady(id, entry, GridSearchQuery.TAG); }
        }
        if ((modes & GridSearchQuery.MOD) != 0 && !entry.isReady(GridSearchQuery.MOD)) {
            String cached = MOD_TEXT_CACHE.get(modKey(stack.getModId(), stack.getModName()));
            if (cached != null) { entry.mod = cached; markReady(id, entry, GridSearchQuery.MOD); }
        }
        for (ModeLane l : LANES) {
            if ((modes & l.mode) != 0 && !entry.isReady(l.mode) && l.queued.add(id)) l.pending.offer(id);
        }
    }

    private static void processPending(int preferredModes, long deadline) {
        boolean any = false;
        while (!any || System.nanoTime() < deadline) {
            ModeLane l = nextPendingLane(preferredModes);
            if (l == null) return;
            UUID id = l.pending.poll();
            if (id == null) continue;
            l.queued.remove(id);
            IGridStack stack = PRESENT_STACKS.get(id);
            Entry entry = CACHE.get(id);
            if (stack != null && entry != null && !entry.isReady(l.mode)) {
                if (l.mode == GridSearchQuery.TOOLTIP) submitTooltipBuild(id, stack);
                else if (l.mode == GridSearchQuery.MOD) submitModBuild(id, entry, stack);
                else {
                    long start = System.nanoTime();
                    entry.tags = buildTags(stack);
                    markReady(id, entry, l.mode);
                    l.recordBuild(System.nanoTime() - start);
                }
            }
            any = true;
            if (System.nanoTime() >= deadline) return;
        }
    }

    @Nullable private static ModeLane nextPendingLane(int preferredModes) {
        for (int off = 0; off < LANES.length; off++) {
            int idx = (queueCursor + off) % LANES.length;
            ModeLane l = LANES[idx];
            if (l.mode == GridSearchQuery.TOOLTIP && diskState == DiskState.LOADING) continue;
            if ((preferredModes & l.mode) != 0 && !l.pending.isEmpty()) {
                queueCursor = (idx + 1) % LANES.length;
                return l;
            }
        }
        return null;
    }

    private static int idlePreferredModes() {
        if (!LANES[2].pending.isEmpty()) return GridSearchQuery.MOD;
        if (!LANES[1].pending.isEmpty()) return GridSearchQuery.TAG;
        return GridSearchQuery.TOOLTIP;
    }

    private static boolean hasPendingIndexWork() {
        for (ModeLane l : LANES) if (!l.pending.isEmpty()) return true;
        return false;
    }

    private static void submitTooltipBuild(UUID id, IGridStack stack) {
        if (IN_FLIGHT_TOOLTIPS.containsKey(id)) return;
        Entry entry = CACHE.get(id);
        if (entry != null) { hydrateTooltipFromDisk(id, entry); if (entry.isReady(GridSearchQuery.TOOLTIP)) return; }
        long gen = tooltipGeneration, taskId = ++nextTooltipTaskId, capStart = System.nanoTime();
        List<String> lines = captureTooltipLines(stack);
        long capElapsed = System.nanoTime() - capStart;
        metrics.tooltipCaptures++; metrics.tooltipCaptureNanos += capElapsed;
        metrics.tooltipCaptureMaxNanos = Math.max(metrics.tooltipCaptureMaxNanos, capElapsed);
        IN_FLIGHT_TOOLTIPS.put(id, new TooltipTicket(gen, taskId));
        String stableKey = entry == null ? null : entry.stableKey;
        try {
            TOOLTIP_EXECUTOR.execute(() -> {
                long s = System.nanoTime();
                TOOLTIP_COMPLETIONS.offer(new TooltipCompletion(id, stableKey, gen, taskId, buildTooltipText(lines), System.nanoTime() - s));
            });
        } catch (RejectedExecutionException ignored) {
            IN_FLIGHT_TOOLTIPS.remove(id); enqueueMissing(stack, GridSearchQuery.TOOLTIP);
        }
    }

    private static void drainTooltipCompletions() {
        TooltipCompletion c;
        while ((c = TOOLTIP_COMPLETIONS.poll()) != null) {
            TooltipTicket t = IN_FLIGHT_TOOLTIPS.get(c.id());
            if (t == null || t.generation() != c.generation() || t.taskId() != c.taskId() || c.generation() != tooltipGeneration) continue;
            IN_FLIGHT_TOOLTIPS.remove(c.id());
            rememberStableTooltip(c.stableKey(), c.text());
            Entry e = CACHE.get(c.id());
            if (e == null || !PRESENT_STACKS.containsKey(c.id())) continue;
            e.tooltip = c.text();
            markReady(c.id(), e, GridSearchQuery.TOOLTIP);
            LANES[0].recordBuild(c.buildNanos());
        }
    }

    private static void submitModBuild(UUID id, Entry entry, IGridStack stack) {
        String modId = stack.getModId(), modName = stack.getModName(), key = modKey(modId, modName);
        String cached = MOD_TEXT_CACHE.get(key);
        if (cached != null) { entry.mod = cached; markReady(id, entry, GridSearchQuery.MOD); return; }
        List<UUID> waiters = MOD_WAITERS.get(key);
        if (waiters != null) { waiters.add(id); return; }
        List<UUID> first = new ArrayList<>(); first.add(id);
        MOD_WAITERS.put(key, first);
        long session = sessionGeneration;
        try {
            TOOLTIP_EXECUTOR.execute(() -> {
                long s = System.nanoTime();
                MOD_COMPLETIONS.offer(new ModCompletion(session, key, buildModText(modId, modName), System.nanoTime() - s));
            });
        } catch (RejectedExecutionException ignored) {
            MOD_WAITERS.remove(key); enqueueMissing(stack, GridSearchQuery.MOD);
        }
    }

    private static void drainModCompletions() {
        ModCompletion c;
        while ((c = MOD_COMPLETIONS.poll()) != null) {
            if (c.session() != sessionGeneration) continue;
            List<UUID> waiters = MOD_WAITERS.remove(c.key());
            if (waiters == null) continue;
            MOD_TEXT_CACHE.put(c.key(), c.text());
            for (UUID id : waiters) {
                Entry e = CACHE.get(id);
                if (e != null && PRESENT_STACKS.containsKey(id)) { e.mod = c.text(); markReady(id, e, GridSearchQuery.MOD); }
            }
            LANES[2].recordBuild(c.buildNanos());
        }
    }

    private static void configureTooltipExecutor() {
        int workers = RSIntegrationConfig.GRID_SEARCH_PINYIN_WORKERS.get();
        int cur = TOOLTIP_EXECUTOR.getMaximumPoolSize();
        if (workers > cur) { TOOLTIP_EXECUTOR.setMaximumPoolSize(workers); TOOLTIP_EXECUTOR.setCorePoolSize(workers); }
        else if (workers < cur) { TOOLTIP_EXECUTOR.setCorePoolSize(workers); TOOLTIP_EXECUTOR.setMaximumPoolSize(workers); }
    }

    // ── Global Prewarm ──────────────────────────────────────────

    private static void ensureGlobalPrewarm(Minecraft mc) {
        if (diskState != DiskState.READY && diskState != DiskState.DISABLED) return;
        var runtime = RecipeBrowserBridge.getJeiRuntime() == null ? null : RecipeBrowserJeiAdapter.runtime();
        if (runtime == null || diskContext == null) return;
        boolean catEnabled = RSIntegrationConfig.GRID_SEARCH_JEI_CATALOGUE_PREWARM.get();
        if (prewarmInitialized && diskContext.equals(prewarmContext) && prewarmCatalogueEnabled == catEnabled) return;
        resetGlobalPrewarm();
        prewarmContext = diskContext; prewarmCatalogueEnabled = catEnabled;
        if (!catEnabled) { prewarmInitialized = true; prewarmEnumerated = true; prewarmModTexts(); return; }
        try { prewarmStacks = List.copyOf(runtime.getIngredientManager().getAllItemStacks()); }
        catch (RuntimeException e) { return; }
        prewarmTotal = prewarmStacks.size(); prewarmInitialized = true;
        prewarmModTexts();
        if (prewarmTotal == 0) prewarmEnumerated = true;
    }

    private static void processGlobalPrewarm(Minecraft mc, long deadline) {
        ensureGlobalPrewarm(mc);
        if (!prewarmInitialized || prewarmEnumerated) return;
        boolean any = false;
        while (prewarmCursor < prewarmTotal && (!any || System.nanoTime() < deadline)) {
            ItemStack stack = prewarmStacks.get(prewarmCursor);
            String key = stableIngredientKey(stack);
            if (key == null || PREWARM_TOOLTIPS_IN_FLIGHT.contains(key)) { prewarmCursor++; any = true; continue; }
            if (!STABLE_TAG_CACHE.containsKey(key)) { String tags = buildJeiTags(stack); if (tags != null) STABLE_TAG_CACHE.put(key, tags); }
            if (STABLE_TOOLTIP_CACHE.containsKey(key)) { metrics.prewarmHits++; prewarmCursor++; any = true; continue; }
            if (PREWARM_TOOLTIPS_IN_FLIGHT.size() >= Math.max(16, RSIntegrationConfig.GRID_SEARCH_PINYIN_WORKERS.get() * 8)) return;
            List<String> lines = captureTooltipLines(stack);
            long gen = prewarmGeneration;
            PREWARM_TOOLTIPS_IN_FLIGHT.add(key);
            prewarmCursor++; any = true;
            try {
                TOOLTIP_EXECUTOR.execute(() -> {
                    long s = System.nanoTime();
                    PREWARM_COMPLETIONS.offer(new PrewarmCompletion(key, gen, buildTooltipText(lines), System.nanoTime() - s));
                });
            } catch (RejectedExecutionException ignored) { PREWARM_TOOLTIPS_IN_FLIGHT.remove(key); }
            if (System.nanoTime() >= deadline) return;
        }
        if (prewarmCursor >= prewarmTotal) { prewarmEnumerated = true; prewarmStacks = List.of(); }
    }

    private static void drainPrewarmCompletions() {
        PrewarmCompletion c;
        while ((c = PREWARM_COMPLETIONS.poll()) != null) {
            if (c.generation() != prewarmGeneration) continue;
            PREWARM_TOOLTIPS_IN_FLIGHT.remove(c.stableKey());
            rememberStableTooltip(c.stableKey(), c.text());
            metrics.prewarmBuilds++; metrics.prewarmNanos += c.buildNanos();
        }
    }

    private static void prewarmModTexts() {
        long session = sessionGeneration;
        for (var mod : ModList.get().getMods()) {
            String key = modKey(mod.getModId(), mod.getDisplayName());
            if (MOD_TEXT_CACHE.containsKey(key) || MOD_WAITERS.containsKey(key)) continue;
            MOD_WAITERS.put(key, new ArrayList<>());
            try {
                TOOLTIP_EXECUTOR.execute(() -> {
                    long s = System.nanoTime();
                    MOD_COMPLETIONS.offer(new ModCompletion(session, key, buildModText(mod.getModId(), mod.getDisplayName()), System.nanoTime() - s));
                });
            } catch (RejectedExecutionException ignored) { MOD_WAITERS.remove(key); }
        }
    }

    private static void maybeLogPrewarmCompletion() {
        if (!cataloguePrewarmCompletionLogged && prewarmEnumerated && PREWARM_TOOLTIPS_IN_FLIGHT.isEmpty()
                && PREWARM_COMPLETIONS.isEmpty() && MOD_WAITERS.isEmpty()) {
            cataloguePrewarmCompletionLogged = true;
        }
        if (!gridIndexCompletionLogged && currentView != null && !PRESENT_STACKS.isEmpty()
                && isSearchDataReady(PREWARM_MODES) && isCandidateIndexSettled(PREWARM_MODES)) {
            gridIndexCompletionLogged = true;
            RsiCore.LOGGER.debug("[RSI Grid Search] RS grid index ready: {}", metricsSnapshot());
        }
    }

    private static void resetGlobalPrewarm() {
        sessionGeneration++; prewarmGeneration++;
        MOD_TEXT_CACHE.clear(); MOD_WAITERS.clear(); MOD_COMPLETIONS.clear();
        prewarmStacks = List.of(); prewarmCursor = 0; prewarmTotal = 0; prewarmContext = null;
        prewarmInitialized = false; prewarmEnumerated = false; cataloguePrewarmCompletionLogged = false;
        metrics.prewarmBuilds = 0; metrics.prewarmNanos = 0; metrics.prewarmHits = 0;
        PREWARM_TOOLTIPS_IN_FLIGHT.clear(); PREWARM_COMPLETIONS.clear(); STABLE_TAG_CACHE.clear();
    }

    // ── Matching & Progressive Candidate Index ──────────────────

    private static void markReady(UUID id, Entry entry, int mode) {
        if (entry.isReady(mode)) return;
        entry.readyMask |= mode;
        String indexed = entry.value(mode);
        if (indexed != null) updateCandidateText(id, mode, indexed);
    }

    private static boolean isSearchDataReady(int modes) {
        for (UUID id : PRESENT_STACKS.keySet()) {
            Entry e = CACHE.get(id);
            if (e == null || (e.readyMask & modes) != modes) return false;
        }
        return true;
    }

    private static boolean isCandidateIndexReady(int modes) {
        for (ModeLane l : LANES) if ((modes & l.mode) != 0 && !l.isIndexReady()) return false;
        return true;
    }

    private static boolean isCandidateIndexSettled(int modes) {
        if (!isCandidateIndexReady(modes) || !CANDIDATE_INDEX_COMPLETIONS.isEmpty()) return false;
        for (ModeLane l : LANES) if ((modes & l.mode) != 0 && l.buildInFlight) return false;
        return true;
    }

    private static boolean hasPublishedResults(GridSearchQuery query) {
        for (GridSearchQuery.Term t : query.terms()) if (!t.text().isEmpty() && !MATCH_CACHE.containsKey(t)) return false;
        return true;
    }

    private static boolean isQueryConverged(GridSearchQuery query) {
        for (GridSearchQuery.Term t : query.terms()) {
            if (t.text().isEmpty()) continue;
            if (!isSolCarrotTerm(t) && !isSearchDataReady(t.mode())) return false;
            MatchResult r = MATCH_CACHE.get(t);
            if (r == null || !r.complete() || r.indexVersion() != versionForTerm(t)) return false;
        }
        return true;
    }

    private static boolean shouldRefreshPartialResults() {
        if (publishedMatchRevision == renderedMatchRevision) return false;
        long min = RSIntegrationConfig.GRID_SEARCH_PARTIAL_REFRESH_MS.get() * 1_000_000L;
        return lastPartialRefreshNanos == 0L || System.nanoTime() - lastPartialRefreshNanos >= min;
    }

    private static void recordRenderedResults() {
        metrics.partialRefreshes++;
        if (metrics.currentQueryRendered) return;
        metrics.currentQueryRendered = true;
        long elapsed = Math.max(0L, System.nanoTime() - deferredQueryChangedNanos);
        metrics.firstResultCount++; metrics.firstResultNanos += elapsed;
        metrics.firstResultMaxNanos = Math.max(metrics.firstResultMaxNanos, elapsed);
    }

    private static boolean debounceElapsed() {
        return System.nanoTime() - deferredQueryChangedNanos >= RSIntegrationConfig.GRID_SEARCH_DEBOUNCE_MS.get() * 1_000_000L;
    }

    private static void ensureMatchJob(GridSearchQuery query) {
        List<GridSearchQuery.Term> missing = new ArrayList<>();
        for (GridSearchQuery.Term t : query.terms()) {
            if (t.text().isEmpty()) continue;
            MatchResult r = MATCH_CACHE.get(t);
            if (r == null || !r.complete() || r.indexVersion() != versionForTerm(t)) missing.add(t);
        }
        if (missing.isEmpty()) { matchJob = null; return; }
        if (matchJob == null || !matchJob.terms.equals(missing)) matchJob = new MatchJob(missing);
    }

    private static void processMatchJob(long deadline) {
        if (matchJob == null) return;
        boolean any = false;
        while (!any || System.nanoTime() < deadline) {
            if (matchJob.currentTerm == null) {
                if (matchJob.termIndex >= matchJob.terms.size()) { matchJob = null; return; }
                beginCurrentTerm(matchJob);
            }
            if (matchJob.candidateIndex >= matchJob.candidates.size()) {
                completeCurrentTerm(matchJob);
                if (matchJob.isComplete()) { matchJob = null; return; }
                continue;
            }
            UUID id = matchJob.candidates.get(matchJob.candidateIndex++);
            boolean matched;
            if (matchJob.solCarrotQuery != SolCarrotSearchStatus.Query.NONE) {
                IGridStack s = PRESENT_STACKS.get(id);
                matched = s != null && SolCarrotSearchStatus.matches(matchJob.solCarrotQuery, s.getIngredient());
            } else {
                String indexed = valueForMatch(CACHE.get(id), matchJob.currentTerm.mode());
                matched = indexed != null && indexed.contains(matchJob.currentTerm.text());
            }
            if (matched) matchJob.matches.add(id);
            any = true;
            if (System.nanoTime() >= deadline) { publishCurrentTerm(matchJob, false); return; }
        }
    }

    private static void beginCurrentTerm(MatchJob job) {
        GridSearchQuery.Term term = job.terms.get(job.termIndex);
        SolCarrotSearchStatus.Query scq = solCarrotQuery(term);
        long ver = versionForTerm(term);
        job.currentTerm = term; job.candidateIndex = 0; job.matches = new HashSet<>();
        job.startedNanos = System.nanoTime(); job.sourceVersion = ver; job.solCarrotQuery = scq;
        if (scq != SolCarrotSearchStatus.Query.NONE) {
            job.candidates = List.copyOf(PRESENT_STACKS.keySet()); job.candidateSource = "sol_carrot"; return;
        }
        MatchResult bestPrefix = null;
        int bestLen = -1;
        for (var e : MATCH_CACHE.entrySet()) {
            GridSearchQuery.Term ct = e.getKey();
            if (ct.mode() == term.mode() && e.getValue().indexVersion() == ver && e.getValue().complete()
                    && term.text().startsWith(ct.text()) && ct.text().length() > bestLen) {
                bestPrefix = e.getValue(); bestLen = ct.text().length();
            }
        }
        ModeLane l = lane(term.mode());
        List<String> keys = l.index.candidates(term.mode(), term.text());
        metrics.candidateLookups++; metrics.candidateTotal += keys.size();
        metrics.candidateMax = Math.max(metrics.candidateMax, keys.size());
        if (bestPrefix != null) {
            job.candidates = readyCandidates(term.mode(), bestPrefix.ids());
            job.candidateSource = "prefix"; metrics.prefixScans++;
        } else {
            boolean ready = l.isIndexReady();
            int searchable = ready ? l.texts.size() : matchableCount(term.mode());
            if (SubstringCandidateIndex.shouldUseIndex(ready, keys.size(), searchable,
                    RSIntegrationConfig.GRID_SEARCH_CANDIDATE_INDEX_MAX_PERCENT.get())) {
                List<UUID> ids = new ArrayList<>();
                for (String k : keys) CANDIDATE_BINDINGS.appendIds(k, ids);
                job.candidates = readyCandidates(term.mode(), ids);
                job.candidateSource = "inverted"; metrics.invertedScans++;
            } else {
                job.candidates = readyCandidates(term.mode(), PRESENT_STACKS.keySet());
                job.candidateSource = ready ? "direct_dense" : "direct_warming"; metrics.directScans++;
            }
        }
    }

    private static void completeCurrentTerm(MatchJob job) {
        long elapsed = System.nanoTime() - job.startedNanos;
        metrics.matchBuilds++; metrics.matchNanos += elapsed;
        metrics.matchMaxNanos = Math.max(metrics.matchMaxNanos, elapsed);
        publishCurrentTerm(job, true);
        job.termIndex++; job.currentTerm = null; job.candidates = List.of(); job.matches = Set.of();
        job.candidateSource = "none"; job.solCarrotQuery = SolCarrotSearchStatus.Query.NONE;
    }

    private static void publishCurrentTerm(MatchJob job, boolean complete) {
        MatchResult prev = MATCH_CACHE.get(job.currentTerm);
        Set<UUID> merged = ProgressiveSearchResults.merge(prev == null ? null : prev.ids(),
                prev == null ? Long.MIN_VALUE : prev.indexVersion(), job.matches, job.sourceVersion, complete);
        if (!complete && prev != null && !prev.complete() && prev.indexVersion() == job.sourceVersion && prev.ids().equals(merged)) return;
        MATCH_CACHE.put(job.currentTerm, new MatchResult(merged, job.sourceVersion, complete));
        trimMatchCache();
        if (prev == null || !prev.ids().equals(merged)) publishedMatchRevision++;
    }

    private static List<UUID> readyCandidates(int mode, Iterable<UUID> candidates) {
        List<UUID> ready = new ArrayList<>();
        for (UUID id : candidates) {
            Entry e = CACHE.get(id);
            if (e != null && (e.isReady(mode) || (mode == GridSearchQuery.TOOLTIP && e.tooltipSeed != null))) ready.add(id);
        }
        return ready;
    }

    private static int matchableCount(int mode) {
        int c = 0;
        for (UUID id : PRESENT_STACKS.keySet()) {
            Entry e = CACHE.get(id);
            if (e != null && (e.isReady(mode) || (mode == GridSearchQuery.TOOLTIP && e.tooltipSeed != null))) c++;
        }
        return c;
    }

    private static long versionForTerm(GridSearchQuery.Term t) {
        return isSolCarrotTerm(t) ? SolCarrotSearchStatus.revision() : lane(t.mode()).indexVersion;
    }

    private static boolean isSolCarrotTerm(GridSearchQuery.Term t) { return solCarrotQuery(t) != SolCarrotSearchStatus.Query.NONE; }
    private static SolCarrotSearchStatus.Query solCarrotQuery(GridSearchQuery.Term t) {
        return t.mode() == GridSearchQuery.TOOLTIP ? SolCarrotSearchStatus.classify(t.text()) : SolCarrotSearchStatus.Query.NONE;
    }

    @Nullable private static String valueForMatch(@Nullable Entry e, int mode) {
        if (e == null) return null;
        String v = e.value(mode);
        return (v != null || mode != GridSearchQuery.TOOLTIP) ? v : e.tooltipSeed;
    }

    private static void trimMatchCache() {
        int max = RSIntegrationConfig.GRID_SEARCH_QUERY_CACHE_ENTRIES.get();
        while (MATCH_CACHE.size() > max) {
            GridSearchQuery.Term eldest = MATCH_CACHE.keySet().iterator().next();
            MATCH_CACHE.remove(eldest); JEI_SEEDED_TERMS.remove(eldest);
        }
    }

    private static void scheduleCurrentQuery() { updateQueryState(true); }
    private static void wakeCurrentQueryAfterIndexUpdate() { updateQueryState(false); }

    private static void updateQueryState(boolean forceResetJob) {
        if (currentScreen == null) return;
        String text = currentScreen.getSearchFieldText();
        GridSearchQuery query = GridSearchQuery.parse(text);
        if (query.requiredModes() == 0) return;
        requestModes(query.requiredModes());
        if (forceResetJob ? !text.equals(deferredQueryText) : (deferredQueryText != null && !text.equals(deferredQueryText))) {
            deferredQueryChangedNanos = System.nanoTime();
            metrics.currentQueryRendered = false;
            matchJob = null;
        } else if (forceResetJob) {
            matchJob = null;
        }
        deferredQueryText = text; deferredQuery = query;
    }

    private static void clearDeferredRequest() { deferredQueryText = null; deferredQuery = null; matchJob = null; }
    private static void invalidateMatches() { MATCH_CACHE.clear(); matchJob = null; }

    private static void updateCandidateText(UUID id, int mode, String text) {
        String key = CANDIDATE_BINDINGS.key(id);
        if (key == null) return;
        ModeLane l = lane(mode);
        if (!text.equals(l.texts.put(key, text))) markLaneDirty(l);
    }

    private static void removeCandidateTexts(String key) {
        for (ModeLane l : LANES) if (l.texts.remove(key) != null) markLaneDirty(l);
    }

    private static void addCandidateKeyMapping(UUID id, String key) {
        String orphaned = CANDIDATE_BINDINGS.put(id, key);
        if (orphaned != null) removeCandidateTexts(orphaned);
    }

    private static void removeCandidateKeyMapping(UUID id, boolean removeOrphan) {
        String orphaned = CANDIDATE_BINDINGS.remove(id);
        if (removeOrphan && orphaned != null) removeCandidateTexts(orphaned);
    }

    private static void markLaneDirty(ModeLane l) {
        l.textVersion++;
        l.rebuildDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_CANDIDATE_REBUILD_DELAY_MS.get() * 1_000_000L;
        gridIndexCompletionLogged = false;
    }

    private static void resetCandidateIndex() {
        candidateIndexSession++; gridIndexCompletionLogged = false;
        CANDIDATE_INDEX_COMPLETIONS.clear(); CANDIDATE_INDEX_EXECUTOR.getQueue().clear(); JEI_SEEDED_TERMS.clear();
        for (ModeLane l : LANES) l.resetCandidateIndex();
    }

    private static void maybeScheduleCandidateIndexBuild() {
        for (ModeLane l : LANES) if (l.buildInFlight) return;
        if (isCandidateIndexReady(PREWARM_MODES)) return;
        long now = System.nanoTime();
        ModeLane chosen = nextCandidateIndexLane(now);
        if (chosen == null) return;
        Map<String, String> snap = new LinkedHashMap<>(chosen.texts);
        long copyNanos = System.nanoTime() - now, session = candidateIndexSession, ver = chosen.textVersion;
        int mode = chosen.mode;
        chosen.buildInFlight = true; chosen.rebuildDueNanos = 0L;
        try {
            CANDIDATE_INDEX_EXECUTOR.execute(() -> {
                long s = System.nanoTime();
                SubstringCandidateIndex built = null; RuntimeException fail = null;
                try { built = SubstringCandidateIndex.build(mode, snap); } catch (RuntimeException e) { fail = e; }
                CANDIDATE_INDEX_COMPLETIONS.offer(new CandidateIndexCompletion(session, mode, built, ver, snap.size(), copyNanos, System.nanoTime() - s, fail));
            });
        } catch (RejectedExecutionException e) {
            chosen.buildInFlight = false;
            chosen.rebuildDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_CANDIDATE_REBUILD_DELAY_MS.get() * 1_000_000L;
        }
    }

    @Nullable private static ModeLane nextCandidateIndexLane(long now) {
        boolean[] seen = new boolean[LANES.length];
        boolean prefDirty = false;
        if (deferredQuery != null) {
            for (GridSearchQuery.Term t : deferredQuery.terms()) {
                ModeLane l = lane(t.mode());
                int i = l.mode == GridSearchQuery.TOOLTIP ? 0 : l.mode == GridSearchQuery.TAG ? 1 : 2;
                seen[i] = true;
                prefDirty |= !l.isIndexReady();
                if (l.isDue(now)) return l;
            }
        }
        if (prefDirty) return null;
        for (int i = 0; i < LANES.length; i++) if (!seen[i] && LANES[i].isDue(now)) return LANES[i];
        return null;
    }

    private static void drainCandidateIndexCompletions() {
        CandidateIndexCompletion c;
        while ((c = CANDIDATE_INDEX_COMPLETIONS.poll()) != null) {
            if (c.session() != candidateIndexSession) continue;
            ModeLane l = lane(c.mode());
            l.buildInFlight = false;
            metrics.candidateCopyNanos += c.copyNanos();
            metrics.candidateCopyMaxNanos = Math.max(metrics.candidateCopyMaxNanos, c.copyNanos());
            if (c.failure() != null || c.index() == null) {
                l.rebuildDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_CANDIDATE_REBUILD_DELAY_MS.get() * 1_000_000L;
                RsiCore.LOGGER.warn("[RSI Grid Search] Failed to build candidate index for mode {}",
                        c.mode(), c.failure());
                continue;
            }
            l.index = c.index(); l.candidateIndexEntries = c.entries(); l.candidateIndexBuilds++;
            metrics.candidateIndexBuilds++; metrics.candidateIndexNanos += c.buildNanos();
            metrics.candidateIndexMaxNanos = Math.max(metrics.candidateIndexMaxNanos, c.buildNanos());
            boolean changed = l.publishedVersion != c.version();
            if (changed) { l.publishedVersion = c.version(); l.indexVersion++; }
            if (!l.isIndexReady() && l.rebuildDueNanos == 0L) {
                l.rebuildDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_CANDIDATE_REBUILD_DELAY_MS.get() * 1_000_000L;
            }
            if (changed) {
                int cm = c.mode();
                if (matchJob != null && matchJob.terms.stream().anyMatch(t -> t.mode() == cm)) matchJob = null;
                if (deferredQuery != null && deferredQuery.terms().stream().anyMatch(t -> t.mode() == cm)) wakeCurrentQueryAfterIndexUpdate();
            }
        }
    }

    private static void removeQueued(UUID id) {
        IN_FLIGHT_TOOLTIPS.remove(id);
        for (ModeLane l : LANES) if (l.queued.remove(id)) l.pending.remove(id);
    }

    private static int readyCount(int mode) {
        int c = 0;
        for (UUID id : PRESENT_STACKS.keySet()) { Entry e = CACHE.get(id); if (e != null && e.isReady(mode)) c++; }
        return c;
    }

    private static void trySeedFromSynchronizedJei(String queryText, GridSearchQuery query) {
        if (query.terms().size() != 1) return;
        GridSearchQuery.Term term = query.terms().get(0);
        if (term.mode() != GridSearchQuery.TOOLTIP || isSolCarrotTerm(term)) return;
        String norm = queryText.trim().toLowerCase(Locale.ROOT);
        if (!norm.equals("#" + term.text()) || MATCH_CACHE.containsKey(term) || JEI_SEEDED_TERMS.contains(term)) return;
        var runtime = RecipeBrowserBridge.getJeiRuntime() == null ? null : RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return;
        var filter = runtime.getIngredientFilter();
        if (!norm.equals(filter.getFilterText().trim().toLowerCase(Locale.ROOT))) return;
        JEI_SEEDED_TERMS.add(term);

        long start = System.nanoTime();
        Map<String, List<UUID>> byKey = new HashMap<>();
        for (var e : CACHE.entrySet()) {
            String k = e.getValue().stableKey;
            if (k != null && PRESENT_STACKS.containsKey(e.getKey())) byKey.computeIfAbsent(k, ignored -> new ArrayList<>()).add(e.getKey());
        }
        Set<UUID> hits = new HashSet<>();
        for (ItemStack s : filter.getFilteredItemStacks()) {
            String k = stableIngredientKey(s);
            List<UUID> ids = k == null ? null : byKey.get(k);
            if (ids != null) hits.addAll(ids);
        }
        MATCH_CACHE.put(term, new MatchResult(Set.copyOf(hits), LANES[0].indexVersion, false));
        trimMatchCache();
        publishedMatchRevision++;
        metrics.jeiSeedBuilds++; metrics.jeiSeedMatches += hits.size(); metrics.jeiSeedNanos += System.nanoTime() - start;
    }

    // ── Disk Cache ──────────────────────────────────────────────

    private static void ensureDiskCache(Minecraft mc) {
        String desired = diskContext(mc);
        if (!RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_ENABLED.get()) {
            if (diskState != DiskState.DISABLED || !desired.equals(diskContext)) {
                if (diskState == DiskState.READY && diskDirty) maybeScheduleDiskSave(true);
                diskState = DiskState.DISABLED; diskContext = desired; diskDirty = false;
                STABLE_TOOLTIP_CACHE.clear(); resetGlobalPrewarm();
            }
            return;
        }
        if (desired.equals(diskContext) && diskState != DiskState.UNINITIALIZED && diskState != DiskState.DISABLED) return;
        if (diskState == DiskState.READY && diskDirty) maybeScheduleDiskSave(true);
        diskContext = desired; diskState = DiskState.LOADING; diskDirty = false;
        STABLE_TOOLTIP_CACHE.clear(); resetGlobalPrewarm();
        for (Entry e : CACHE.values()) e.diskLookupCounted = false;
        Path path = diskPath(desired), legacy = legacyDiskPath(desired);
        int maxEntries = RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_ENTRIES.get();
        long maxBytes = RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_MAX_MIB.get() * 1_048_576L;
        try {
            DISK_EXECUTOR.execute(() -> {
                long s = System.nanoTime();
                try {
                    GridSearchDiskStore.migrate(legacy, path);
                } catch (IOException exception) {
                    RsiCore.LOGGER.debug("[RSI Grid Search] Failed to migrate the legacy disk cache from {} to {}",
                            legacy, path, exception);
                }
                DISK_LOAD_COMPLETIONS.offer(new DiskLoadCompletion(desired, GridSearchDiskStore.load(path, desired, maxEntries, maxBytes), System.nanoTime() - s));
            });
        } catch (RejectedExecutionException e) { diskState = DiskState.READY; }
    }

    private static void drainDiskCompletions() {
        DiskLoadCompletion load;
        while ((load = DISK_LOAD_COMPLETIONS.poll()) != null) {
            if (!load.context().equals(diskContext)) continue;
            metrics.diskLoadNanos = load.elapsedNanos();
            metrics.diskLoadedEntries = load.result().entries().size();
            STABLE_TOOLTIP_CACHE.clear(); STABLE_TOOLTIP_CACHE.putAll(load.result().entries()); trimStableCache();
            diskState = DiskState.READY;
            if (load.result().corrupt()) {
                RsiCore.LOGGER.warn("[RSI Grid Search] Ignored a damaged tooltip search cache at {}",
                        diskPath(load.context()));
            }
            for (var e : CACHE.entrySet()) { e.getValue().diskLookupCounted = false; hydrateTooltipFromDisk(e.getKey(), e.getValue()); }
            scheduleCurrentQuery();
        }
        DiskSaveCompletion save;
        while ((save = DISK_SAVE_COMPLETIONS.poll()) != null) {
            diskSaveInFlight = false;
            if (!save.context().equals(diskContext)) continue;
            metrics.diskSaveNanos = save.elapsedNanos(); metrics.diskSavedEntries = save.entries();
            if (save.failure() != null) {
                diskDirty = true;
                diskSaveDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_SAVE_DELAY_MS.get() * 1_000_000L;
                RsiCore.LOGGER.warn("[RSI Grid Search] Failed to save tooltip search cache at {}",
                        diskPath(save.context()), save.failure());
            }
        }
    }

    private static void hydrateTooltipFromDisk(UUID id, Entry entry) {
        if (entry.isReady(GridSearchQuery.TOOLTIP) || (diskState != DiskState.READY && diskState != DiskState.DISABLED)) return;
        String cached = entry.stableKey == null ? null : STABLE_TOOLTIP_CACHE.get(entry.stableKey);
        if (cached == null) { if (!entry.diskLookupCounted) { entry.diskLookupCounted = true; metrics.diskMisses++; } return; }
        if (!entry.diskLookupCounted) metrics.diskHits++;
        entry.diskLookupCounted = true; entry.tooltip = cached;
        markReady(id, entry, GridSearchQuery.TOOLTIP);
    }

    private static void rememberStableTooltip(@Nullable String stableKey, String text) {
        if (stableKey == null || (diskState != DiskState.READY && diskState != DiskState.DISABLED)) return;
        String prev = STABLE_TOOLTIP_CACHE.put(stableKey, text);
        trimStableCache();
        if (text.equals(prev) || diskState == DiskState.DISABLED) return;
        diskDirty = true;
        diskSaveDueNanos = System.nanoTime() + RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_SAVE_DELAY_MS.get() * 1_000_000L;
    }

    private static void trimStableCache() {
        int max = RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_ENTRIES.get();
        while (STABLE_TOOLTIP_CACHE.size() > max) STABLE_TOOLTIP_CACHE.remove(STABLE_TOOLTIP_CACHE.keySet().iterator().next());
    }

    private static void maybeScheduleDiskSave(boolean force) {
        if (diskState != DiskState.READY || !diskDirty || diskSaveInFlight) return;
        if (!force && System.nanoTime() < diskSaveDueNanos) return;
        String ctx = diskContext; Path path = diskPath(ctx);
        Map<String, String> snap = new LinkedHashMap<>(STABLE_TOOLTIP_CACHE);
        int maxEntries = RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_ENTRIES.get();
        long maxBytes = RSIntegrationConfig.GRID_SEARCH_DISK_CACHE_MAX_MIB.get() * 1_048_576L;
        diskDirty = false; diskSaveInFlight = true;
        try {
            DISK_EXECUTOR.execute(() -> {
                long s = System.nanoTime(); int count = 0; IOException fail = null;
                try { count = GridSearchDiskStore.save(path, ctx, snap, maxEntries, maxBytes); } catch (IOException e) { fail = e; }
                DISK_SAVE_COMPLETIONS.offer(new DiskSaveCompletion(ctx, count, System.nanoTime() - s, fail));
            });
        } catch (RejectedExecutionException e) { diskSaveInFlight = false; diskDirty = true; }
    }

    // ── Text, Keys, Tooltip Capture & Pinyin ────────────────────

    @Nullable private static String stableStackKey(IGridStack gs) { return stableIngredientKey(gs.getIngredient()); }
    private static String candidateKey(IGridStack gs) { String k = stableStackKey(gs); return k != null ? k : "grid|" + gs.getId(); }

    @Nullable private static String stableIngredientKey(Object ing) {
        if (ing instanceof ItemStack s && !s.isEmpty()) {
            ResourceLocation id = ForgeRegistries.ITEMS.getKey(s.getItem());
            return id == null ? null : "item|" + id + "|" + (s.getTag() == null ? "-" : sha256(s.getTag().toString()));
        }
        if (ing instanceof FluidStack f && !f.isEmpty()) {
            ResourceLocation id = ForgeRegistries.FLUIDS.getKey(f.getFluid());
            return id == null ? null : "fluid|" + id + "|" + (f.getTag() == null ? "-" : sha256(f.getTag().toString()));
        }
        return null;
    }

    private static String diskContext(Minecraft mc) {
        if (modFingerprint == null) {
            StringBuilder sb = new StringBuilder();
            ModList.get().getMods().stream().map(i -> i.getModId() + "=" + i.getVersion()).sorted(Comparator.naturalOrder())
                    .forEach(line -> sb.append('\n').append(line));
            modFingerprint = sha256(sb.toString());
        }
        return "schema=" + GridSearchDiskStore.SCHEMA + "|language=" + mc.getLanguageManager().getSelected()
                + "|advanced=" + mc.options.advancedItemTooltips
                + "|packs=" + sha256(String.join("\n", mc.options.resourcePacks)) + "|mods=" + modFingerprint;
    }

    private static Path diskPath(String ctx) {
        return FMLPaths.GAMEDIR.get().resolve("rs_integration").resolve("cache").resolve("grid_search").resolve(sha256(ctx).substring(0, 24) + ".bin.gz");
    }

    private static Path legacyDiskPath(String ctx) {
        return FMLPaths.CONFIGDIR.get().resolve("rs_integration").resolve("grid_search_cache").resolve(sha256(ctx).substring(0, 24) + ".bin.gz");
    }

    private static String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable", e); }
    }

    private static StringBuilder clearBuilder() { StringBuilder b = SHARED_BUILDER.get(); b.setLength(0); return b; }
    private static String normalize(@Nullable String text) { return text == null ? "" : text.toLowerCase(Locale.ROOT); }
    private static void appendNormalized(StringBuilder b, @Nullable String text) {
        if (text != null && !text.isEmpty()) b.append(text.toLowerCase(Locale.ROOT)).append('\n');
    }

    private static void appendPinyinForms(StringBuilder b, String text) {
        boolean hasHan = false;
        for (int off = 0; off < text.length(); ) {
            int cp = text.codePointAt(off);
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) { hasHan = true; break; }
            off += Character.charCount(cp);
        }
        if (!hasHan) return;
        try {
            String py = PinyinUtil.toPinyin(text);
            if (py != null && !py.isEmpty() && !py.equalsIgnoreCase(text)) b.append(py.toLowerCase(Locale.ROOT)).append('\n');
            String init = PinyinUtil.toPinyinInitials(text);
            if (init != null && !init.isEmpty() && !init.equalsIgnoreCase(py)) b.append(init.toLowerCase(Locale.ROOT)).append('\n');
        } catch (Throwable ignored) {}
    }

    private static List<String> captureTooltipLines(IGridStack stack) {
        List<String> lines = new ArrayList<>();
        try {
            for (Component c : stack.getTooltip(Minecraft.getInstance().options.advancedItemTooltips)) {
                if (!SolCarrotSearchStatus.isDynamicTooltip(c)) lines.add(c.getString());
            }
        } catch (RuntimeException | LinkageError e) { lines.add(stack.getName()); }
        appendJeiAliases(lines, stack.getIngredient());
        return List.copyOf(lines);
    }

    private static List<String> captureTooltipLines(ItemStack stack) {
        List<String> lines = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        TooltipFlag flag = mc.options.advancedItemTooltips ? TooltipFlag.Default.ADVANCED : TooltipFlag.Default.NORMAL;
        try {
            for (Component c : stack.getTooltipLines(mc.player, flag)) {
                if (!SolCarrotSearchStatus.isDynamicTooltip(c)) lines.add(c.getString());
            }
        } catch (RuntimeException | LinkageError e) { lines.add(stack.getHoverName().getString()); }
        appendJeiAliases(lines, stack);
        return List.copyOf(lines);
    }

    private static void appendJeiAliases(List<String> lines, Object ingredient) {
        var runtime = RecipeBrowserBridge.getJeiRuntime() == null ? null : RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return;
        var mgr = runtime.getIngredientManager();
        mgr.createTypedIngredient(ingredient).ifPresent(typed -> lines.addAll(mgr.getIngredientAliases(typed)));
    }

    private static String buildTooltipText(List<String> lines) {
        StringBuilder b = clearBuilder();
        for (String line : lines) appendNormalized(b, line);
        appendPinyinForms(b, b.toString());
        return b.toString();
    }

    private static String buildTags(IGridStack stack) {
        StringBuilder b = clearBuilder();
        for (String tag : stack.getTags()) appendNormalized(b, tag);
        return b.toString();
    }

    @Nullable private static String buildJeiTags(ItemStack stack) {
        var runtime = RecipeBrowserBridge.getJeiRuntime() == null ? null : RecipeBrowserJeiAdapter.runtime();
        if (runtime == null) return null;
        StringBuilder b = clearBuilder();
        try {
            runtime.getIngredientManager().getIngredientHelper(stack).getTagStream(stack)
                    .forEach(t -> appendNormalized(b, t.toString()));
            return b.toString();
        } catch (RuntimeException ignored) { return null; }
    }

    private static String modKey(@Nullable String modId, @Nullable String modName) {
        return modId == null || modId.isEmpty() ? "<unknown>\n" + modName : modId;
    }

    private static String buildModText(String modId, @Nullable String modName) {
        StringBuilder b = clearBuilder();
        appendNormalized(b, modId);
        if (modName != null) {
            String compact = modName.replace(" ", "");
            appendNormalized(b, compact);
            appendPinyinForms(b, compact);
        }
        return b.toString();
    }
}
