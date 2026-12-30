package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;

import com.huanghuang.rsintegration.config.CraftingPreviewPolicy;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import net.minecraft.world.item.ItemStack;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/** Bounded, short-lived preview cache independent from packet transport code. */
public final class PlanCache {
    public static final long DEFAULT_TTL_NANOS =
            CraftingPreviewPolicy.DEFAULT_CACHE_TTL_MS * 1_000_000L;
    static final int DEFAULT_MAX_ENTRIES = CraftingPreviewPolicy.DEFAULT_CACHE_MAX_ENTRIES;
    private final LongSupplier ttlNanos;
    private final IntSupplier maxEntries;
    private final IntSupplier maxNodes;
    private final ConcurrentHashMap<Key, Entry> entries = new ConcurrentHashMap<>();
    /** Latest plan actually shown to each player, retained until confirmation or replacement. */
    private final ConcurrentHashMap<UUID, ExecutionLease> executionLeases =
            new ConcurrentHashMap<>();
    /** 已发布预览按请求保存，后台完成另一个任务不能替换玩家正在确认的路线。 */
    private final ConcurrentHashMap<PreviewKey, ExecutionLease> requestLeases = new ConcurrentHashMap<>();
    /** 原生认证凭据（包括最新及历史）共用全局预算；避免重复遍历已完成的认证图计算权重。
     * 仅由同步的发布、回收、消费方法访问，按发布顺序尝试回收旧凭据。 */
    private final Map<PreviewKey, Long> certifiedWeights = new LinkedHashMap<>();
    /** 每位玩家最新发布的普通计划不参与历史缓存淘汰，原生认证另受全局预算和 TTL 限制。 */
    private final ConcurrentHashMap<UUID, PreviewKey> latestPublished = new ConcurrentHashMap<>();
    /** 只记最近几个只读请求的身份，不永久保留原生预览数据，也不允许迟到包重新计算。 */
    private static final int PATTERN_TOMBSTONES_PER_PLAYER = 64;
    private record PatternTombstone(long requestId, long generation) {}
    private final ConcurrentHashMap<UUID, List<PatternTombstone>> patternTombstones = new ConcurrentHashMap<>();

    public PlanCache() {
        this(PlanCache::configuredTtlNanos, PlanCache::configuredMaxEntries,
                PlanCache::configuredMaxNodes);
    }

    public PlanCache(long ttlNanos) {
        this(ttlNanos, DEFAULT_MAX_ENTRIES, Integer.MAX_VALUE);
    }

    PlanCache(long ttlNanos, int maxEntries) {
        this(ttlNanos, maxEntries, Integer.MAX_VALUE);
    }

    PlanCache(long ttlNanos, int maxEntries, int maxNodes) {
        this(() -> ttlNanos, () -> maxEntries, () -> maxNodes);
    }

    private PlanCache(LongSupplier ttlNanos, IntSupplier maxEntries, IntSupplier maxNodes) {
        if (ttlNanos.getAsLong() <= 0) throw new IllegalArgumentException("ttlNanos");
        if (maxEntries.getAsInt() <= 0) throw new IllegalArgumentException("maxEntries");
        if (maxNodes.getAsInt() <= 0) throw new IllegalArgumentException("maxNodes");
        this.ttlNanos = ttlNanos;
        this.maxEntries = maxEntries;
        this.maxNodes = maxNodes;
    }

    public record PublishedPlan(PlanResponse plan, long generation, MaterialSourceSelection materialSources) {}

    public Entry get(Key key, long now) {
        Entry entry = entries.get(key);
        if (entry == null) return null;
        if (now - entry.createdNanos() >= ttlNanos.getAsLong()) {
            entries.remove(key, entry);
            return null;
        }
        return entry;
    }

    public void put(Key key, PlanResponse plan, PlanningSnapshot snapshot, long now) {
        put(key, plan, snapshot, null, now);
    }

    public void put(Key key, PlanResponse plan, PlanningSnapshot snapshot,
                    PureRecipePlanner.Result purePlan, long now) {
        put(key, plan, snapshot, purePlan, null, now);
    }

    /**
     * 保存与客户端响应同源的权威终端输入图，包括 typed 解析结果和直接材料分配图。
     * 确认预览后可在状态复验通过时复用它，避免重新搜索并选择另一条生产路线。
     */
    public void put(Key key, PlanResponse plan, PlanningSnapshot snapshot,
                    PureRecipePlanner.Result purePlan, CraftPlanGraph resolvedGraph, long now) {
        put(key, plan, snapshot, purePlan, resolvedGraph, false, now);
    }

    public void put(Key key, PlanResponse plan, PlanningSnapshot snapshot,
                    PureRecipePlanner.Result purePlan, CraftPlanGraph resolvedGraph,
                    boolean terminalEmbedded, long now) {
        Entry entry = new Entry(plan, snapshot, purePlan, resolvedGraph, terminalEmbedded, now);
        entries.put(key, entry);
        Key executionKey = key.withoutPreferences();
        if (entry.hasPendingPatterns()) executionLeases.remove(key.playerId());
        else executionLeases.put(key.playerId(), new ExecutionLease(executionKey, entry));
        prune(now);
    }

    /** 只在认证图、证据和公开预览一起保存成功时授予显式确认资格。普通执行租约永不含原生叶。 */
    public synchronized boolean putCertifiedPattern(Key key, PlanResponse plan, PlanningSnapshot snapshot,
                                       CraftPlanGraph graph, PatternExecutionProof proof, long requestId, long now) {
        if (requestId <= 0 || !plan.canConfirmExecution() || !isPatternPresentation(plan)
                || !proof.stamp().equals(snapshot.patternStamp()) || !PatternGraphBudget.supports(graph)
                || !proof.initial().sources().equals(snapshot.preferences().materialSources())
                || !key.playerId().equals(snapshot.playerId()) || !key.recipeId().equals(snapshot.recipeId())
                || !snapshot.playerId().equals(proof.stamp().player())
                || graph.planningRevision() != snapshot.recipeRevision()) return false;
        int leaves = 0;
        for (var node : graph.nodes()) {
            var leaf = node.patternLeaf();
            if (leaf == null) continue;
            if (++leaves > PatternGraphBudget.MAX_PATTERN_GROUPS || !leaf.certified() || !leaf.stamp().equals(proof.stamp())) return false;
        }
        if (leaves == 0) return false;
        Entry entry = new Entry(plan, snapshot, null, graph, false, now, proof);
        long weight = entryWeight(entry);
        if (weight > maxNodes.getAsInt()) return false;
        // 认证记录直接按显式请求发布，避免普通预览缓存淘汰或同快照的其它请求抢占。
        PreviewKey id = new PreviewKey(key.playerId(), requestId);
        long generation = snapshot.requestGeneration();
        var lease = new ExecutionLease(key.withoutPreferences(), entry, generation);
        expireCertifiedPatterns(now);
        if (requestLeases.containsKey(id) || isPatternReadOnlyRequest(key.playerId(), requestId)
                || !reserveCertifiedSpace(key.playerId(), weight)) return false;
        // 所有已发布请求的写入共用同一锁，保留空间和安装凭据必须原子完成。
        requestLeases.put(id, lease);
        certifiedWeights.put(id, weight);
        executionLeases.remove(key.playerId());
        rememberPatternRequest(key.playerId(), requestId, generation);
        latestPublished.put(key.playerId(), id);
        prunePublishedHistory();
        return true;
    }

    /** 新认证优先回收历史或当前玩家即将替换的凭据。其它玩家的最新凭据仍有效时，不以其为代价强行发布。 */
    private boolean reserveCertifiedSpace(UUID playerId, long weight) {
        int maximum = maxEntries.getAsInt();
        long budget = maxNodes.getAsInt();
        int count = certifiedWeights.size() + 1;
        long total = weight + certifiedWeights.values().stream().mapToLong(Long::longValue).sum();
        if (count <= maximum && total <= budget) return true;
        var reclaim = new ArrayList<PreviewKey>();
        for (var existing : certifiedWeights.entrySet()) {
            var id = existing.getKey();
            if (!id.playerId().equals(playerId) && id.equals(latestPublished.get(id.playerId()))) continue;
            reclaim.add(id);
            count--;
            total -= existing.getValue();
            if (count <= maximum && total <= budget) break;
        }
        if (count > maximum || total > budget) return false;
        for (var id : reclaim) discardPreview(id.playerId(), id.requestId());
        return true;
    }

    /** 服务端 tick 清理闲置玩家的过期认证凭据，只访问有界原生索引。
     * 短小重放标记继续保留，旧请求不能因图被回收而重新解释为普通合成。 */
    public synchronized void expireCertifiedPatterns(long now) {
        if (certifiedWeights.isEmpty()) return;
        long ttl = ttlNanos.getAsLong();
        var iterator = certifiedWeights.keySet().iterator();
        while (iterator.hasNext()) {
            var id = iterator.next();
            var lease = requestLeases.get(id);
            if (lease != null && now - lease.entry().createdNanos() < ttl
                    && CraftPlanningRevision.isCurrent(lease.entry().snapshot().recipeRevision())) continue;
            // 认证图只存于发布凭据，不进入普通复用缓存或执行租约。
            requestLeases.remove(id);
            latestPublished.remove(id.playerId(), id);
            iterator.remove();
        }
    }

    /** 专属显式确认，过期或已消费后不得借普通执行租约重派。 */
    @Nullable
    public synchronized Entry peekCertifiedPattern(UUID playerId, long requestId, long now) {
        var key = new PreviewKey(playerId, requestId);
        var lease = requestLeases.get(key);
        if (lease == null || lease.entry().patternProof() == null) return null;
        Entry entry = lease.entry();
        if (now - entry.createdNanos() >= ttlNanos.getAsLong()
                || !CraftPlanningRevision.isCurrent(entry.snapshot().recipeRevision())) {
            discardPreview(playerId, requestId);
            return null;
        }
        return entry;
    }

    public synchronized boolean consumeCertifiedPattern(UUID playerId, long requestId, Entry expected, long now) {
        if (expected == null || expected.patternProof() == null
                || peekCertifiedPattern(playerId, requestId, now) != expected) return false;
        var key = new PreviewKey(playerId, requestId);
        var lease = requestLeases.get(key);
        if (lease == null || lease.entry() != expected || !removePublishedLease(key, lease)) return false;
        rememberPatternRequest(playerId, requestId, lease.generation());
        return true;
    }

    /**
     * Consumes the plan currently displayed by this player, independently of
     * the short preview deduplication TTL. The caller must still revalidate the
     * snapshot before executing it.
     */
    public Entry takeForExecution(Key key) {
        Entry entry = peekForExecution(key);
        if (entry == null) return null;
        return consumeForExecution(key, entry) ? entry : null;
    }

    /**
     * 查看当前执行租约但不消费。调用方必须先复验返回条目携带的完整快照，
     * 再调用 {@link #consumeForExecution(Key, Entry)}。
     */
    public Entry peekForExecution(Key key) {
        Key executionKey = key.withoutPreferences();
        ExecutionLease lease = executionLeases.get(executionKey.playerId());
        if (lease == null || !lease.key().equals(executionKey)) return null;
        return lease.entry();
    }

    /** 查看玩家当前展示的租约，调用方必须按业务字段和完整快照自行复验。 */
    @Nullable
    public Entry peekLatestForExecution(UUID playerId) {
        ExecutionLease lease = executionLeases.get(playerId);
        return lease == null ? null : lease.entry();
    }

    /** 从有界的已发布预览中寻找重算路线提示；不延长、授予或消费执行租约。 */
    @Nullable
    public Entry findForReplan(Key expected) {
        Key identity = expected.withoutPreferences();
        return requestLeases.values().stream()
                .filter(lease -> !lease.entry().hasPendingPatterns() && lease.key().equals(identity)
                        && lease.entry().snapshot().preferences().equals(expected.preferences()))
                .map(ExecutionLease::entry)
                .max(Comparator.comparingLong(Entry::createdNanos)).orElse(null);
    }

    /** 在发布响应时关联客户端请求；保留完整服务端图，不接受客户端上传的计划。 */
    public void retainForRequest(UUID playerId, long requestId, PlanningSnapshot snapshot) {
        retainForRequest(playerId, requestId, snapshot, snapshot.requestGeneration());
    }

    public synchronized void retainForRequest(UUID playerId, long requestId, PlanningSnapshot snapshot, long generation,
                                 PlanResponse displayed) {
        // 即使摘要超过缓存预算已经被淘汰，实际发布过的只读 ID 也应拒绝立即重放。
        if (playerId.equals(snapshot.playerId()) && requestId > 0 && isPatternPresentation(displayed)) {
            if (displayed.canConfirmExecution()) return;
            rememberPatternRequest(playerId, requestId, generation);
        }
        retainForRequest(playerId, requestId, snapshot, generation);
    }

    private void rememberPatternRequest(UUID playerId, long requestId, long generation) {
        patternTombstones.compute(playerId, (ignored, previous) -> {
            var markers = new ArrayList<PatternTombstone>(PATTERN_TOMBSTONES_PER_PLAYER + 1);
            var marker = new PatternTombstone(requestId, generation);
            if (previous != null) {
                for (var existing : previous) {
                    if (existing.requestId() != requestId) markers.add(existing);
                    else if (existing.generation() > generation) marker = existing;
                }
            }
            markers.add(marker);
            markers.sort(Comparator.comparingLong(PatternTombstone::generation).reversed());
            return List.copyOf(markers.subList(0, Math.min(markers.size(), PATTERN_TOMBSTONES_PER_PLAYER)));
        });
    }

    public synchronized void retainForRequest(UUID playerId, long requestId, PlanningSnapshot snapshot, long generation) {
        if (requestId <= 0L || !playerId.equals(snapshot.playerId())) return;
        ExecutionLease lease = executionLeases.get(playerId);
        if (lease == null || !lease.entry().snapshot().equals(snapshot)) {
            lease = entries.entrySet().stream()
                    .filter(entry -> entry.getKey().playerId().equals(playerId)
                            && entry.getValue().snapshot().equals(snapshot))
                    .map(entry -> new ExecutionLease(entry.getKey().withoutPreferences(), entry.getValue()))
                    .findFirst().orElse(null);
        }
        if (lease == null) return;
        if (lease.entry().hasPendingPatterns()) rememberPatternRequest(playerId, requestId, generation);
        PreviewKey key = new PreviewKey(playerId, requestId);
        if (requestLeases.putIfAbsent(key, new ExecutionLease(lease.key(), lease.entry(), generation)) != null) return;
        latestPublished.put(playerId, key);
        prunePublishedHistory();
    }

    private void prunePublishedHistory() {
        int maximum = maxEntries.getAsInt();
        long nodeBudget = maxNodes.getAsInt();
        var history = requestLeases.entrySet().stream()
                .filter(entry -> entry.getValue().entry().hasPendingPatterns()
                        && entry.getValue().entry().patternProof() == null
                        || !entry.getKey().equals(latestPublished.get(entry.getKey().playerId())))
                .toList();
        int count = history.size();
        long weight = history.stream().mapToLong(entry -> publishedWeight(entry.getKey(), entry.getValue())).sum();
        if (count <= maximum && weight <= nodeBudget) return;
        for (var oldest : history.stream()
                .sorted(Comparator.comparingLong(entry -> entry.getValue().entry().createdNanos())).toList()) {
            if (count <= maximum && weight <= nodeBudget) break;
            long removedWeight = publishedWeight(oldest.getKey(), oldest.getValue());
            if (removePublishedLease(oldest.getKey(), oldest.getValue())) {
                count--;
                weight -= removedWeight;
            }
        }
    }

    private long publishedWeight(PreviewKey id, ExecutionLease lease) {
        Long weight = certifiedWeights.get(id);
        return weight == null ? entryWeight(lease.entry()) : weight;
    }

    private boolean removePublishedLease(PreviewKey id, ExecutionLease lease) {
        if (!requestLeases.remove(id, lease)) return false;
        latestPublished.remove(id.playerId(), id);
        certifiedWeights.remove(id);
        return true;
    }

    /** 仅用于恢复库存提示；不授予执行权限，也不消费任务凭据。 */
    @Nullable
    public PublishedPlan publishedPlan(UUID playerId, long requestId) {
        ExecutionLease lease = requestLeases.get(new PreviewKey(playerId, requestId));
        return lease != null && CraftPlanningRevision.isCurrent(lease.key().recipeRevision())
                ? new PublishedPlan(lease.entry().plan(), lease.generation(),
                        lease.entry().snapshot().preferences().materialSources()) : null;
    }

    /** 仍需由调用方校验产物、路线、网络、机器及当前材料；此处仅检查请求与锁定选材身份。 */
    @Nullable
    public PlanningSnapshot publishedSnapshot(UUID playerId, long requestId) {
        ExecutionLease lease = requestLeases.get(new PreviewKey(playerId, requestId));
        return lease == null ? null : lease.entry().snapshot();
    }

    public boolean isPatternReadOnlyRequest(UUID playerId, long requestId) {
        ExecutionLease lease = requestLeases.get(new PreviewKey(playerId, requestId));
        if (lease != null && lease.entry().hasPendingPatterns()) return true;
        var markers = patternTombstones.get(playerId);
        return markers != null && markers.stream().anyMatch(marker -> marker.requestId() == requestId);
    }

    public Entry peekForRequest(Key expected, long requestId) {
        ExecutionLease lease = requestLeases.get(new PreviewKey(expected.playerId(), requestId));
        if (lease == null || !lease.key().recipeId().equals(expected.recipeId())
                || lease.key().repeatCount() != expected.repeatCount()
                || lease.key().recipeRevision() != expected.recipeRevision()
                || lease.key().embersInference() != expected.embersInference()
                || !lease.key().materialLocks().equals(expected.materialLocks())) return null;
        return lease.entry();
    }

    public synchronized boolean consumeForRequest(UUID playerId, long requestId, Entry expected) {
        PreviewKey key = new PreviewKey(playerId, requestId);
        ExecutionLease lease = requestLeases.get(key);
        if (expected == null || expected.hasPendingPatterns() || lease == null
                || lease.entry() != expected || !removePublishedLease(key, lease)) return false;
        executionLeases.computeIfPresent(playerId,
                (ignored, current) -> current.entry() == expected ? null : current);
        return true;
    }

    public synchronized void discardPreview(UUID playerId, long requestId) {
        PreviewKey key = new PreviewKey(playerId, requestId);
        ExecutionLease lease = requestLeases.get(key);
        if (lease == null || !removePublishedLease(key, lease)) return;
        if (lease.entry().patternProof() != null) return; // 认证凭据从不进入普通缓存或执行租约。
        if (requestLeases.values().stream().noneMatch(other -> other.entry() == lease.entry())) {
            executionLeases.computeIfPresent(playerId,
                    (ignored, current) -> current.entry() == lease.entry() ? null : current);
        }
    }

    /** 仅消费调用方已经复验过的同一个缓存条目。 */
    public boolean consumeForExecution(Key key, Entry expectedEntry) {
        if (expectedEntry == null || expectedEntry.hasPendingPatterns()) return false;
        Key executionKey = key.withoutPreferences();
        ExecutionLease lease = executionLeases.get(executionKey.playerId());
        if (lease == null || !lease.key().equals(executionKey)
                || lease.entry() != expectedEntry) {
            return false;
        }
        return executionLeases.remove(key.playerId(), lease);
    }

    /** 消费已经按业务字段和完整快照复验过的玩家当前租约。 */
    public boolean consumeLatestForExecution(UUID playerId, Entry expectedEntry) {
        if (expectedEntry == null || expectedEntry.hasPendingPatterns()) return false;
        ExecutionLease lease = executionLeases.get(playerId);
        if (lease == null || lease.entry() != expectedEntry) return false;
        return executionLeases.remove(playerId, lease);
    }

    /**
     * 为一次新的预览响应重新授予一次性执行租约。该方法只允许在服务端
     * 已完成状态复验、准备把缓存方案再次展示给客户端时调用。
     */
    public boolean grantExecutionLease(Key key, long now) {
        Entry entry = get(key, now);
        if (entry == null || entry.hasPendingPatterns()) return false;
        Key executionKey = key.withoutPreferences();
        executionLeases.put(key.playerId(), new ExecutionLease(executionKey, entry));
        return true;
    }

    public synchronized void clear() {
        entries.clear();
        executionLeases.clear();
        requestLeases.clear();
        certifiedWeights.clear();
        latestPublished.clear();
        patternTombstones.clear();
    }

    public synchronized void removePlayer(UUID playerId) {
        entries.keySet().removeIf(key -> key.playerId().equals(playerId));
        executionLeases.remove(playerId);
        requestLeases.keySet().removeIf(key -> key.playerId().equals(playerId));
        certifiedWeights.keySet().removeIf(key -> key.playerId().equals(playerId));
        latestPublished.remove(playerId);
        patternTombstones.remove(playerId);
    }

    /** 重算前清理复用缓存；已发布的确认凭据仍由执行侧按真实库存复验。 */
    public void invalidateSnapshot(PlanningSnapshot snapshot) {
        entries.entrySet().removeIf(entry -> entry.getValue().snapshot().equals(snapshot));
        ExecutionLease lease = executionLeases.get(snapshot.playerId());
        if (lease != null && lease.entry().snapshot().equals(snapshot)) {
            executionLeases.remove(snapshot.playerId(), lease);
        }
    }

    public int size() {
        return entries.size();
    }

    private void prune(long now) {
        long cutoff = now - ttlNanos.getAsLong();
        entries.entrySet().removeIf(entry -> entry.getValue().createdNanos() < cutoff);
        int maximum = maxEntries.getAsInt();
        long nodeBudget = maxNodes.getAsInt();
        long totalNodes = entries.values().stream().mapToLong(PlanCache::entryWeight).sum();
        if (entries.size() <= maximum && totalNodes <= nodeBudget) return;
        for (Map.Entry<Key, Entry> oldest : entries.entrySet().stream()
                .sorted(Map.Entry.comparingByValue(Comparator.comparingLong(Entry::createdNanos)))
                .toList()) {
            if (entries.size() <= maximum && totalNodes <= nodeBudget) break;
            Entry removed = entries.remove(oldest.getKey());
            if (removed != null) totalNodes -= entryWeight(removed);
        }
    }

    static long entryWeight(Entry entry) {
        if (entry == null) return 0L;
        long planNodes = entry.plan().graph() == null
                ? 0L : entry.plan().graph().nodes().size();
        long resolvedNodes = entry.resolvedGraph() == null
                ? 0L : entry.resolvedGraph().nodes().size();
        long pattern = entry.hasPendingPatterns() ? readOnlyWeight(entry.plan()) : 0;
        if (entry.patternProof() != null) {
            long graphBytes = PatternGraphBudget.estimatedBytes(entry.resolvedGraph());
            long proofBytes = entry.patternProof().estimatedBytes();
            if (graphBytes > (long) Integer.MAX_VALUE * 128L
                    || proofBytes > (long) Integer.MAX_VALUE * 128L) return Integer.MAX_VALUE;
            pattern += (graphBytes + 127L) / 128L + (proofBytes + 127L) / 128L;
        }
        return Math.max(1L, planNodes + resolvedNodes + pattern);
    }

    private static boolean isPatternPresentation(PlanResponse plan) {
        return (plan.outcome() == PlanOutcome.UNSUPPORTED_SEMANTICS || plan.outcome().ready())
                && plan.diagnostics().stream().anyMatch(IntegrationDiagnostic::patternReadOnly);
    }

    /** 只读摘要按有界字符串和显示栈大小计费；普通计划仍用既有图节点权重。 */
    private static long readOnlyWeight(PlanResponse plan) {
        long bytes = 512L + displayBytes(plan.targetResult()) * 2L
                + displayBytes(plan.clickedOutput()) + displayBytes(plan.baseItem())
                + plan.materials().size() * NativePatternPreview.GAP_WEIGHT;
        for (var diagnostic : plan.diagnostics()) {
            bytes += 128L + 2L * diagnostic.code().name().length();
            for (String arg : diagnostic.arguments()) bytes += 64L + arg.length() * 2L;
        }
        return Math.min(Integer.MAX_VALUE, (bytes + 127L) / 128L);
    }

    private static long displayBytes(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 128;
        int size = stack.getTag() == null ? 0 : stack.getTag().sizeInBytes();
        return size < 0 ? (long) Integer.MAX_VALUE * 128L : 128L + 2L * size;
    }

    private static long configuredTtlNanos() {
        try {
            return CraftingPreviewPolicy.load().cacheTtlMs() * 1_000_000L;
        } catch (Exception ignored) {
            return DEFAULT_TTL_NANOS;
        }
    }

    private static int configuredMaxEntries() {
        try {
            return CraftingPreviewPolicy.load().cacheMaxEntries();
        } catch (Exception ignored) {
            return DEFAULT_MAX_ENTRIES;
        }
    }

    private static int configuredMaxNodes() {
        try {
            return RSIntegrationConfig.CRAFTING_PLAN_CACHE_MAX_NODES.get();
        } catch (Exception ignored) {
            return RSIntegrationConfig.DEFAULT_CRAFTING_PLAN_CACHE_MAX_NODES;
        }
    }

    private record PreviewKey(UUID playerId, long requestId) {}

    public record Key(UUID playerId, ResourceLocation recipeId,
                      Map<String, String> forcedRecipes, int repeatCount,
                      String clickedOutputToken, Map<String, String> materialLocks,
                      PlanningPreferences preferences, long recipeRevision, boolean embersInference) {
        public Key(UUID playerId, ResourceLocation recipeId,
                   Map<String, String> forcedRecipes, int repeatCount,
                   String clickedOutputToken, Map<String, String> materialLocks,
                   PlanningPreferences preferences, long recipeRevision) {
            this(playerId, recipeId, forcedRecipes, repeatCount, clickedOutputToken,
                    materialLocks, preferences, recipeRevision, false);
        }

        public Key(UUID playerId, ResourceLocation recipeId,
                   Map<String, String> forcedRecipes, int repeatCount,
                   String clickedOutputToken) {
            this(playerId, recipeId, forcedRecipes, repeatCount, clickedOutputToken,
                    Map.of(), PlanningPreferences.empty(), CraftPlanningRevision.current());
        }

        public Key(UUID playerId, ResourceLocation recipeId,
                   Map<String, String> forcedRecipes, int repeatCount,
                   String clickedOutputToken, Map<String, String> materialLocks) {
            this(playerId, recipeId, forcedRecipes, repeatCount, clickedOutputToken,
                    materialLocks, PlanningPreferences.empty(), CraftPlanningRevision.current());
        }

        public Key(UUID playerId, ResourceLocation recipeId,
                   Map<String, String> forcedRecipes, int repeatCount,
                   String clickedOutputToken, Map<String, String> materialLocks,
                   PlanningPreferences preferences) {
            this(playerId, recipeId, forcedRecipes, repeatCount, clickedOutputToken,
                    materialLocks, preferences, CraftPlanningRevision.current());
        }

        public Key {
            forcedRecipes = Map.copyOf(forcedRecipes);
            materialLocks = Map.copyOf(materialLocks);
            preferences = preferences == null
                    ? PlanningPreferences.empty() : preferences;
            if (recipeRevision <= 0L) {
                throw new IllegalArgumentException("recipe revision must be positive");
            }
        }

        private Key withoutPreferences() {
            if (preferences.isEmpty()) return this;
            return new Key(playerId, recipeId, forcedRecipes, repeatCount,
                    clickedOutputToken, materialLocks, PlanningPreferences.empty(),
                    recipeRevision, embersInference);
        }
    }

    public record Entry(PlanResponse plan, PlanningSnapshot snapshot,
                        PureRecipePlanner.Result purePlan,
                        CraftPlanGraph resolvedGraph, boolean terminalEmbedded, long createdNanos,
                        @Nullable PatternExecutionProof patternProof) {
        public Entry(PlanResponse plan, PlanningSnapshot snapshot, PureRecipePlanner.Result purePlan,
                     CraftPlanGraph resolvedGraph, boolean terminalEmbedded, long createdNanos) {
            this(plan, snapshot, purePlan, resolvedGraph, terminalEmbedded, createdNanos, null);
        }

        public boolean hasPendingPatterns() {
            return patternProof != null || purePlan != null && purePlan.hasPendingPatterns()
                    || isPatternPresentation(plan);
        }
        public Entry(PlanResponse plan, PlanningSnapshot snapshot,
                     PureRecipePlanner.Result purePlan,
                     CraftPlanGraph resolvedGraph, long createdNanos) {
            this(plan, snapshot, purePlan, resolvedGraph, false, createdNanos);
        }
    }

    /**
     * 租约直接持有完整 PlanningSnapshot，不能由调用方用部分 key 重新构造。
     */
    private record ExecutionLease(Key key, Entry entry, long generation) {
        private ExecutionLease(Key key, Entry entry) {
            this(key, entry, entry.snapshot().requestGeneration());
        }

        private ExecutionLease {
            if (entry == null || entry.snapshot() == null) {
                throw new IllegalArgumentException("execution lease requires a full snapshot");
            }
        }
    }
}
