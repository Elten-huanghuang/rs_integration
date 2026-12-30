package com.huanghuang.rsintegration.crafting.service;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPlanningRevision;
import com.huanghuang.rsintegration.crafting.MaterialSources;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanRequestService;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressServer;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningRequestKey;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.crafting.planning.PlanningStateValidator;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.crafting.planning.TypedPreviewAdmissionQueue;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternExecutionProof;
import com.huanghuang.rsintegration.feature.pattern.PatternDemandGroups;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.graph.PatternGraphBudget;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** 样板只读预览复用现有服务端准入队列；不新增线程、不持有原生任务、不派单。 */
public final class PatternPreviewRuntime {
    static final int MAX_GROUPS = PatternGraphBudget.MAX_PATTERN_GROUPS;
    static final int MAX_EXTERNAL_ENTRIES = 4096;
    static final long MAX_BATCH_WEIGHT = 4L * 1024 * 1024;
    static final long MAX_GLOBAL_WEIGHT = 16L * 1024 * 1024;
    private static final long SERVER_TICK_NANOS = 50_000_000L;
    private static final Jobs JOBS = new Jobs();

    private PatternPreviewRuntime() {}

    public static void submit(Supplier<PlanRequestService> requestService, PlanCache cache,
                              TypedPreviewAdmissionQueue queue, ServerPlayer player, PlanningSnapshot snapshot,
                              PatternDemandGroups.Grouping grouping,
                              @Nullable PureRecipePlanner.Result materialPlan, PlanResponse presentation,
                              @Nullable CraftPlanGraph candidate,
                              Consumer<PatternPreviewBatch> completed,
                              Consumer<IntegrationDiagnostic> failed) {
        var stamp = snapshot.patternStamp();
        if (snapshot.requestGeneration() <= 0 || !stamp.equals(grouping.stamp())
                || stamp.mode() != PatternStamp.Mode.AUTHORIZED || !player.getUUID().equals(stamp.player())
                || stamp.reference() == null || grouping.overflowed() || grouping.groups().isEmpty()) {
            failed.accept(IntegrationDiagnostic.patternUnsupported());
            return;
        }
        if (grouping.groups().size() > MAX_GROUPS) {
            failed.accept(IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
            return;
        }
        var requests = requestService.get();
        long generation = snapshot.requestGeneration();
        UUID playerId = player.getUUID();
        long requestId = requests.requestIdForGeneration(playerId, generation);
        if (requestId <= 0L || !requests.isCurrent(playerId, generation)) {
            failed.accept(stale());
            return;
        }
        if (cache.isPatternReadOnlyRequest(playerId, requestId)) {
            failed.accept(stale());
            return;
        }
        // 只在此刻提取普通消费端的材料流。队列里无整图、库存或求解器 Result。
        PatternInitialUse ordinary = materialPlan == null
                ? new PatternInitialUse(stamp, snapshot.preferences().materialSources(),
                        Map.of(), PatternInitialUse.Detail.UNKNOWN_RSI_SOURCE)
                : PatternBatchStock.capture(snapshot, materialPlan);
        if (ordinary.lines().size() > MAX_EXTERNAL_ENTRIES || initialWeight(ordinary) > MAX_BATCH_WEIGHT) {
            ordinary = new PatternInitialUse(stamp, ordinary.sources(), Map.of(),
                    PatternInitialUse.Detail.AMOUNT_LIMIT);
        }
        var probes = grouping.groups().stream().map(group -> new Probe(group.target(), group.amount())).toList();
        var seen = new HashSet<PatternTarget>();
        for (var probe : probes) {
            if (probe.amount() <= 0L || !seen.add(probe.target())) {
                failed.accept(IntegrationDiagnostic.patternUnsupported());
                return;
            }
        }
        long revision = snapshot.recipeRevision();
        var anchor = snapshot.bindingAnchor();
        String binding = snapshot.bindingFingerprint();
        var ticket = new Ticket(new PlanningRequestKey(playerId, generation), requestId, revision,
                stamp, snapshot.recipeId(), snapshot.preferences(), snapshot.forcedRecipes(), binding, probes,
                ordinary, !grouping.unverified().isEmpty(),
                addWeight(presentationWeight(presentation), PatternGraphBudget.estimatedBytes(candidate)));

        // Lambda 只握小凭据和此次在线玩家；绝不捕获完整快照或原生网络。
        BooleanSupplier current = () -> !player.hasDisconnected() && !player.isRemoved()
                && requestService.get() == requests && requests.isCurrent(playerId, generation);
        Supplier<PatternRequest> authority = () -> {
            if (!current.getAsBoolean() || !CraftPlanningRevision.isCurrent(revision)
                    || anchor == null || !binding.equals(PlanningStateValidator.bindingFingerprint(
                            player, anchor.dimension(), anchor.position()))) return null;
            var endpoint = CraftStorageEndpoints.resolve(stamp.reference(), player).orElse(null);
            if (endpoint == null) return null;
            var fresh = PatternRequest.open(player, endpoint.session());
            return stamp.equals(fresh.stamp()) ? fresh : null;
        };
        var sources = ordinary.sources();
        PatternBatchStock.InventoryReader carried = types -> {
            try (var ignored = sources.enter()) {
                return MaterialSources.countInventoryForTypes(player, types);
            }
        };
        long maxAge = Math.max(1, RSIntegrationConfig.serverInt(
                RSIntegrationConfig.CRAFTING_TYPED_PREVIEW_QUEUE_TIMEOUT_MS)) * 1_000_000L;
        JOBS.submit(queue, ticket, current, authority, carried,
                completed, failed, System.nanoTime(), maxAge, System::nanoTime);
    }

    public static boolean hasRequest(UUID player, long requestId) {
        return requestId > 0 && JOBS.hasRequest(player, requestId);
    }

    public static void remove(UUID player, long generation) { JOBS.remove(player, generation); }
    public static void removePlayer(UUID player) { JOBS.removePlayer(player); }
    public static void clear() { JOBS.clear(); }

    /** 确认消耗租约后，候选图、冻结证明及重算结果仍占用同一个原生批次全局额度。 */
    @Nullable
    static Reservation reserveConfirmation(UUID player, long generation, PlanCache.Entry entry) {
        long bytes = confirmationWeight(entry.plan(), entry.resolvedGraph(), entry.patternProof(), entry.snapshot());
        return JOBS.reserveConfirmation(new PlanningRequestKey(player, generation), bytes);
    }

    static boolean fitsConfirmation(PlanResponse plan, CraftPlanGraph graph, PatternExecutionProof proof,
                                    PlanningSnapshot snapshot, PatternPreviewBatch batch) {
        long bytes = confirmationWeight(plan, graph, proof, snapshot);
        for (var entry : batch.entries()) bytes = addWeight(bytes, resultWeight(entry.preview()));
        return bytes <= MAX_BATCH_WEIGHT;
    }

    private static long confirmationWeight(PlanResponse plan, CraftPlanGraph graph, PatternExecutionProof proof,
                                           PlanningSnapshot snapshot) {
        long bytes = addWeight(4096L, presentationWeight(plan));
        // 公开投影和执行图是独立对象，发布前也必须为两者及重验结果留出额度。
        long graphBytes = PatternGraphBudget.estimatedBytes(graph);
        bytes = addWeight(addWeight(bytes, graphBytes), graphBytes);
        bytes = addWeight(bytes, proof.estimatedBytes());
        bytes = addWeight(bytes, stringWeight(snapshot.bindingFingerprint()));
        return addWeight(bytes, stringWeight(snapshot.networkFingerprint()));
    }

    static final class Reservation {
        private final Jobs owner;
        private final PlanningRequestKey key;
        private long weight;

        private Reservation(Jobs owner, PlanningRequestKey key, long weight) {
            this.owner = owner;
            this.key = key;
            this.weight = weight;
        }

        boolean active() { return owner.contains(this); }
        boolean retain(NativePatternPreview result) { return owner.reserve(this, resultWeight(result)); }
        void release() { owner.remove(this); }
    }

    private static IntegrationDiagnostic stale() {
        return IntegrationDiagnostic.error(IntegrationDiagnosticCode.STALE_PLAN);
    }

    private static IntegrationDiagnostic busy() {
        return IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNER_BUSY);
    }

    record Probe(PatternTarget target, long amount) {}
    record Ticket(PlanningRequestKey key, long requestId, long revision, PatternStamp stamp,
                  ResourceLocation recipe, PlanningPreferences preferences,
                  Map<ResourceLocation, ResourceLocation> forced, String binding, List<Probe> probes,
                  PatternInitialUse ordinary, boolean unverified, long presentationWeight) {
        Ticket {
            forced = Map.copyOf(forced);
            probes = List.copyOf(probes);
        }
    }

    private record ClientKey(UUID player, long requestId) {}

    /** 权重按完整序列化身份及行数收费；DTO内冻结载荷不只占 payload 本身。 */
    private static long keyWeight(FrozenKey key) { return 128L + 3L * key.payloadBytes(); }

    private static long stringWeight(String string) { return 64L + 2L * string.length(); }

    private static long addWeight(long weight, long extra) {
        if (weight < 0 || extra < 0 || weight > MAX_BATCH_WEIGHT || extra > MAX_BATCH_WEIGHT - weight) {
            return MAX_BATCH_WEIGHT + 1;
        }
        return weight + extra;
    }

    private static long stackWeight(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 128;
        try {
            if (!stack.areCapsCompatible((CapabilityDispatcher) null)) return MAX_BATCH_WEIGHT + 1;
            int size = stack.getTag() == null ? 0 : stack.getTag().sizeInBytes();
            return size < 0 ? MAX_BATCH_WEIGHT + 1 : 128L + 2L * size;
        } catch (RuntimeException | LinkageError unsupported) {
            return MAX_BATCH_WEIGHT + 1;
        }
    }

    /** 回调保留的是当前有界只读摘要，不是整图。目标卡可能另持一个输出栈副本。 */
    private static long presentationWeight(PlanResponse plan) {
        long bytes = addWeight(512, stackWeight(plan.targetResult()));
        bytes = addWeight(bytes, stackWeight(plan.targetResult()));
        bytes = addWeight(bytes, stackWeight(plan.baseItem()));
        bytes = addWeight(bytes, stackWeight(plan.clickedOutput()));
        for (var diagnostic : plan.diagnostics()) {
            bytes = addWeight(bytes, 128);
            for (String arg : diagnostic.arguments()) bytes = addWeight(bytes, stringWeight(arg));
            if (bytes > MAX_BATCH_WEIGHT) break;
        }
        return bytes;
    }

    private static long ticketWeight(Ticket ticket) {
        long bytes = addWeight(1024, ticket.presentationWeight());
        bytes = addWeight(bytes, stringWeight(ticket.binding()));
        bytes = addWeight(bytes, stringWeight(ticket.recipe().toString()));
        bytes = addWeight(bytes, stringWeight(ticket.stamp().reference().networkId()));
        bytes = addWeight(bytes, initialWeight(ticket.ordinary()));
        for (var probe : ticket.probes()) {
            bytes = addWeight(bytes, 64);
            bytes = addWeight(bytes, probe.target().estimatedBytes());
            if (bytes > MAX_BATCH_WEIGHT) return bytes;
        }
        for (var entry : ticket.forced().entrySet()) {
            bytes = addWeight(bytes, stringWeight(entry.getKey().toString()));
            bytes = addWeight(bytes, stringWeight(entry.getValue().toString()));
            if (bytes > MAX_BATCH_WEIGHT) return bytes;
        }
        for (var entry : ticket.preferences().recipeChoices().entrySet()) {
            bytes = addWeight(bytes, stringWeight(entry.getKey()));
            bytes = addWeight(bytes, stringWeight(entry.getValue().serialize()));
            if (bytes > MAX_BATCH_WEIGHT) return bytes;
        }
        for (var entry : ticket.preferences().ingredientChoices().entrySet()) {
            bytes = addWeight(bytes, stringWeight(entry.getKey()));
            bytes = addWeight(bytes, stackWeight(entry.getValue()));
            if (bytes > MAX_BATCH_WEIGHT) return bytes;
        }
        for (var excluded : ticket.preferences().excludedRecipes()) {
            bytes = addWeight(bytes, stringWeight(excluded.toString()));
            if (bytes > MAX_BATCH_WEIGHT) return bytes;
        }
        return bytes;
    }

    private static long initialWeight(PatternInitialUse initial) {
        long weight = 0;
        for (var entry : initial.lines().entrySet()) {
            weight += keyWeight(entry.getKey());
            if (entry.getValue().emptyTagAlias() != null) weight += keyWeight(entry.getValue().emptyTagAlias());
            if (weight > MAX_BATCH_WEIGHT) break;
        }
        return weight;
    }

    private static long resultWeight(NativePatternPreview preview) {
        long weight = 256;
        if (preview.routeScope() != null) weight = addWeight(weight, preview.routeScope().estimatedBytes());
        for (var row : preview.rows()) {
            weight = addWeight(weight, 128L + 2L * row.variant().length());
            if (row.gapKey() != null) weight = addWeight(weight, NativePatternPreview.GAP_WEIGHT);
            if (weight > MAX_BATCH_WEIGHT) return weight;
        }
        for (var key : preview.external().keySet()) {
            weight = addWeight(weight, keyWeight(key));
            if (weight > MAX_BATCH_WEIGHT) break;
        }
        return weight;
    }

    /** 状态与内存计费统一；配置重载/关服/关闭窗口与真正完成共享同一释放路径。 */
    static final class Jobs {
        private final Map<PlanningRequestKey, Work> active = new HashMap<>();
        private final Map<ClientKey, Work> byRequest = new HashMap<>();
        private final Map<PlanningRequestKey, Reservation> confirmations = new HashMap<>();
        private long weight;

        @Nullable synchronized Reservation reserveConfirmation(PlanningRequestKey key, long bytes) {
            if (bytes <= 0L || bytes > MAX_BATCH_WEIGHT || weight > MAX_GLOBAL_WEIGHT - bytes
                    || active.containsKey(key) || confirmations.containsKey(key)) return null;
            var reservation = new Reservation(this, key, bytes);
            confirmations.put(key, reservation);
            weight += bytes;
            return reservation;
        }

        private synchronized boolean contains(Reservation reservation) {
            return confirmations.get(reservation.key) == reservation;
        }

        private synchronized boolean reserve(Reservation reservation, long extra) {
            if (!contains(reservation) || extra < 0L || extra > MAX_BATCH_WEIGHT - reservation.weight
                    || extra > MAX_GLOBAL_WEIGHT - weight) return false;
            reservation.weight += extra;
            weight += extra;
            return true;
        }

        private synchronized void remove(Reservation reservation) {
            if (confirmations.remove(reservation.key, reservation)) weight -= reservation.weight;
        }

        synchronized long retainedWeight() { return weight; }

        void submit(TypedPreviewAdmissionQueue queue, Ticket ticket, BooleanSupplier current,
                    Supplier<PatternRequest> authority, PatternBatchStock.InventoryReader carried,
                    Consumer<PatternPreviewBatch> completed, Consumer<IntegrationDiagnostic> failed,
                    long queuedNanos, long maxAgeNanos, LongSupplier now) {
            Work work;
            IntegrationDiagnostic rejection = null;
            synchronized (this) {
                var existing = active.get(ticket.key());
                if (existing != null && existing.ticket.equals(ticket)) return;
                if (existing != null || confirmations.containsKey(ticket.key()) || byRequest.containsKey(clientKey(ticket))) {
                    rejection = stale();
                    work = null;
                } else {
                    long initial = ticketWeight(ticket);
                    if (ticket.probes().isEmpty() || ticket.probes().size() > MAX_GROUPS
                            || initial > MAX_BATCH_WEIGHT || weight > MAX_GLOBAL_WEIGHT - initial) {
                        rejection = busy();
                        work = null;
                    } else {
                        work = new Work(this, queue, ticket, current, authority, carried, completed, failed,
                                queuedNanos, maxAgeNanos, now);
                        work.weight = initial;
                        weight += initial;
                        active.put(ticket.key(), work);
                        byRequest.put(clientKey(ticket), work);
                    }
                }
            }
            if (rejection != null) failed.accept(rejection);
            else if (work != null) work.enqueue();
        }

        private static ClientKey clientKey(Ticket ticket) {
            return new ClientKey(ticket.key().playerId(), ticket.requestId());
        }

        synchronized boolean hasRequest(UUID player, long request) {
            return byRequest.containsKey(new ClientKey(player, request));
        }

        synchronized boolean contains(Work work) { return active.get(work.ticket.key()) == work; }

        synchronized boolean reserve(Work work, long extra) {
            if (!contains(work) || extra < 0L || extra > MAX_BATCH_WEIGHT - work.weight
                    || extra > MAX_GLOBAL_WEIGHT - weight) return false;
            work.weight += extra;
            weight += extra;
            return true;
        }

        synchronized boolean remove(Work work) {
            if (!active.remove(work.ticket.key(), work)) return false;
            byRequest.remove(clientKey(work.ticket), work);
            weight -= work.weight;
            return true;
        }

        synchronized void remove(UUID player, long generation) {
            var work = active.get(new PlanningRequestKey(player, generation));
            if (work != null) remove(work);
            var reservation = confirmations.get(new PlanningRequestKey(player, generation));
            if (reservation != null) remove(reservation);
        }

        synchronized void removePlayer(UUID player) {
            for (var work : List.copyOf(active.values())) {
                if (work.ticket.key().playerId().equals(player)) remove(work);
            }
            for (var reservation : List.copyOf(confirmations.values())) {
                if (reservation.key.playerId().equals(player)) remove(reservation);
            }
        }

        synchronized void clear() {
            active.clear();
            byRequest.clear();
            confirmations.clear();
            weight = 0;
        }

        synchronized int size() { return active.size(); }
    }

    private static final class Work implements Runnable {
        private final Jobs owner;
        private final TypedPreviewAdmissionQueue queue;
        private final Ticket ticket;
        private final BooleanSupplier current;
        private final Supplier<PatternRequest> authority;
        private final PatternBatchStock.InventoryReader carried;
        private final Consumer<PatternPreviewBatch> completed;
        private final Consumer<IntegrationDiagnostic> failed;
        private final long queuedNanos;
        private final long maxAgeNanos;
        private final LongSupplier now;
        private final List<PatternPreviewBatch.Entry> entries = new ArrayList<>();
        // 仅在 owner 锁内更新内存权重；其余状态只在服务器线程触碰。
        private long weight;
        private int externalEntries;
        private long nativeNanos;
        private boolean warnedOverrun;

        private Work(Jobs owner, TypedPreviewAdmissionQueue queue, Ticket ticket, BooleanSupplier current,
                     Supplier<PatternRequest> authority, PatternBatchStock.InventoryReader carried,
                     Consumer<PatternPreviewBatch> completed, Consumer<IntegrationDiagnostic> failed,
                     long queuedNanos, long maxAgeNanos, LongSupplier now) {
            this.owner = owner;
            this.queue = queue;
            this.ticket = ticket;
            this.current = current;
            this.authority = authority;
            this.carried = carried;
            this.completed = completed;
            this.failed = failed;
            this.queuedNanos = queuedNanos;
            this.maxAgeNanos = maxAgeNanos;
            this.now = now;
        }

        private boolean active() {
            if (!owner.contains(this)) return false;
            if (current.getAsBoolean()) return true;
            owner.remove(this);
            return false;
        }

        private void enqueue() {
            if (!active()) return;
            var key = ticket.key();
            PlanningProgressServer.queued(key.playerId(), key.generation(), PlanningProgressSnapshot.Phase.SPECIAL_RECIPE);
            var offered = queue.offer(new TypedPreviewAdmissionQueue.Request(key.playerId(), key.generation(),
                    queuedNanos, this, () -> fail(busy()), failure -> fail(
                    IntegrationDiagnostic.error(IntegrationDiagnosticCode.INTERNAL_ERROR)), true,
                    () -> owner.remove(this)));
            if (offered == TypedPreviewAdmissionQueue.OfferResult.FULL) fail(busy());
        }

        private void fail(IntegrationDiagnostic diagnostic) {
            if (owner.remove(this) && current.getAsBoolean()) failed.accept(diagnostic);
        }

        @Nullable
        private PatternRequest fresh() {
            if (!active()) return null;
            if (now.getAsLong() - queuedNanos > maxAgeNanos) {
                fail(busy());
                return null;
            }
            var access = authority.get();
            if (access != null && ticket.stamp().equals(access.stamp())) return access;
            fail(stale());
            return null;
        }

        @Override public void run() {
            var request = fresh();
            if (request == null) return;
            var key = ticket.key();
            PlanningProgressServer.running(key.playerId(), key.generation(), PlanningProgressSnapshot.Phase.SPECIAL_RECIPE);
            var probe = ticket.probes().get(entries.size());
            long before = now.getAsLong();
            long availableBudget = queue.remainingTickNanos();
            NativePatternPreview preview = ticket.preferences().hasRoutePreferences()
                    ? request.preview(probe.target(), probe.amount(), true)
                    : request.preview(probe.target(), probe.amount());
            long elapsed = Math.max(0L, now.getAsLong() - before);
            nativeNanos += Math.max(0L, preview.calculationNanos());
            // 同步 create 无法被 tick 预算抢占：记录实际超时，不假装异步或继续在本 tick 计算。
            if (!warnedOverrun && elapsed > Math.max(5_000_000L, availableBudget)) {
                warnedOverrun = true;
                RsiCore.LOGGER.warn("[RSI-pattern-preview] native preview exceeded tick budget generation={} elapsedMs={} remainingBudgetMs={}",
                        key.generation(), elapsed / 1_000_000L, availableBudget / 1_000_000L);
            }
            // 双向核验：取消/换网在调用期间发生时，只读结果也不可发布。
            if (preview.status() == NativePatternPreview.Status.STALE) {
                fail(stale());
                return;
            }
            request = fresh();
            if (request == null) return;
            if (preview.external().size() > MAX_EXTERNAL_ENTRIES - externalEntries
                    || !owner.reserve(this, resultWeight(preview))) {
                finish(request, true);
                return;
            }
            externalEntries += preview.external().size();
            entries.add(new PatternPreviewBatch.Entry(probe.target(), probe.amount(), preview));
            boolean remaining = entries.size() < ticket.probes().size();
            // 单次已占完整服务器 tick 时不继续阵发后续组，已得到的汇总仍为明确不完整的只读数据。
            if (remaining && elapsed > SERVER_TICK_NANOS) {
                finish(request, true);
            } else if (remaining) {
                enqueue();
            } else {
                finish(request, ticket.unverified());
            }
        }

        private void finish(PatternRequest request, boolean incomplete) {
            if (!active()) return;
            PatternBatchStock.Check stock = incomplete ? PatternBatchStock.unknown()
                    : PatternBatchStock.verify(ticket.ordinary(),
                    entries.stream().map(PatternPreviewBatch.Entry::preview).toList(),
                    request::readStock, carried, request::simulateStock);
            if (fresh() == null) return;
            var result = new PatternPreviewBatch(entries, stock, incomplete, ticket.ordinary());
            RsiCore.debug("[RSI-pattern-preview] generation={} requestedGroups={} completedGroups={} nativeMs={} incomplete={}",
                    ticket.key().generation(), ticket.probes().size(), entries.size(),
                    nativeNanos / 1_000_000L, incomplete);
            // 生命周期先关闭内部工作，再回调；旧回调无资格覆盖新代数。
            if (owner.remove(this) && current.getAsBoolean()) completed.accept(result);
        }
    }
}
