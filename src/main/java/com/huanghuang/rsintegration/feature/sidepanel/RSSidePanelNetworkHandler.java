package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.gui.RemoteGuiAuth;
import com.huanghuang.rsintegration.network.machine.MachineNetworkHandler;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.IStackList;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import com.huanghuang.rsintegration.crafting.service.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.service.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.crafting.PreviewRateLimiter;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyLock;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.registries.ForgeRegistries;

import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.PacketDistributor;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.ArrayList;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class RSSidePanelNetworkHandler {

    /** 玩家订阅；同一网络的多个玩家共享一个 NetworkView 和一个存储监听器。 */
    private static final Map<UUID, PlayerSubscription> playerListeners = new ConcurrentHashMap<>();
    private static final Map<INetwork, NetworkView> networkViews = new ConcurrentHashMap<>();
    /** 每个原生缓存最多延迟一个 tick 重绑一次，即使多个玩家共享该缓存。 */
    private static final IdentityInvalidationQueue<IStorageCache<ItemStack>, INetwork>
            pendingInvalidatedCaches = new IdentityInvalidationQueue<>();

    /** 已同步到客户端的槽位及最后变化时间（毫秒时间戳）。 */
    private static final Map<UUID, Map<UUID, Long>> synchronizedStacks = new ConcurrentHashMap<>();
    private static final Map<UUID, Long> syncGenerations = new ConcurrentHashMap<>();
    private static boolean registered;
    private static int nextFlushIndex;

    /** 同一玩家的增量最多每 2 tick 合并发送一次。 */
    private static final int DELTA_FLUSH_INTERVAL_TICKS = 2;
    /** 整服每 tick 分配给侧栏刷新的主线程总时间预算。 */
    static final long SIDE_PANEL_TICK_BUDGET_NANOS = 2_000_000L;
    /** 单 tick 内留给增量扇出（解析+筛选）的时间上限，确保为发包留出余量。 */
    private static final long DELTA_FANOUT_BUDGET_NANOS = 1_400_000L;
    /** 单 tick 内至少保证的发包预算，避免大批量解析持续进行时饿死增量下发。 */
    private static final long DELTA_FLUSH_MIN_BUDGET_NANOS = 600_000L;
    /** 刷新阶段单 tick 默认时间预算。 */
    static final long REFRESH_TICK_BUDGET_NANOS = 1_500_000L;
    /** 拖拽阶段单 tick 默认时间预算。 */
    static final long DRAG_TICK_BUDGET_NANOS = 1_000_000L;
    /** 增量缓冲每次从脏队列取出的切片大小。 */
    private static final int BUFFER_DRAIN_SLICE = 512;
    /** 主动刷新前从脏队列至少排空的最小条数，保证常规小批测试与刷新即时可见。 */
    private static final int PREPARE_REFRESH_MIN_DRAIN = 512;
    /** 新增候选跨 tick 攒批的最长等待 tick 数，防止持续零星写入时饿死新增推送。 */
    private static final int MAX_ADDITION_ACCUMULATE_TICKS = 20;
    /** 可合成物品键的共享刷新间隔。 */
    private static final int CRAFTABLE_REFRESH_INTERVAL_TICKS = 20;

    private static final Comparator<Candidate> CANDIDATE_OLDEST_FIRST =
            (a, b) -> SidePanelDeltaPolicy.compareNewestFirst(
                    b.timestamp, b.stackId, a.timestamp, a.stackId);

    private static volatile long activePhaseDeadlineNanos;

    private RSSidePanelNetworkHandler() {}

    private static volatile Consumer<MinecraftServer> refreshAdvancer = s -> {};
    private static volatile BiFunction<ServerPlayer, Boolean, Boolean> refreshStarter = (p, f) -> false;
    private static volatile Consumer<UUID> refreshCanceler = id -> {};
    private static volatile Runnable refreshCancelAll = () -> {};
    private static volatile Predicate<UUID> refreshActive = id -> false;
    private static volatile Consumer<MinecraftServer> dragAdvancer = s -> {};
    private static volatile Consumer<UUID> dragLogoutCleanup = id -> {};
    private static volatile Runnable dragCancelAll = () -> {};

    static void registerRefreshHooks(Consumer<MinecraftServer> advancer,
                                     BiFunction<ServerPlayer, Boolean, Boolean> starter,
                                     Consumer<UUID> canceler,
                                     Runnable cancelAll,
                                     Predicate<UUID> active) {
        if (advancer != null) refreshAdvancer = advancer;
        if (starter != null) refreshStarter = starter;
        if (canceler != null) refreshCanceler = canceler;
        if (cancelAll != null) refreshCancelAll = cancelAll;
        if (active != null) refreshActive = active;
    }

    static void registerDragHooks(Consumer<MinecraftServer> advancer,
                                  Consumer<UUID> logoutCleanup, Runnable cancelAll) {
        if (advancer != null) dragAdvancer = advancer;
        if (logoutCleanup != null) dragLogoutCleanup = logoutCleanup;
        if (cancelAll != null) dragCancelAll = cancelAll;
    }

    static void registerEvents() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.register(RSSidePanelNetworkHandler.class);
        MinecraftForge.EVENT_BUS.addListener(RSSidePanelNetworkHandler::onServerTickEnd);
    }

    static long activePhaseDeadlineNanos(long defaultBudgetNanos) {
        long deadline = activePhaseDeadlineNanos;
        return deadline > 0L ? deadline : System.nanoTime() + defaultBudgetNanos;
    }

    // ── tick 末尾刷新增量 ──────────────────────────────────────

    private static volatile boolean tickFiringConfirmed;

    static void onServerTickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;

        // 定期清理过期的 RemoteGuiAuth 条目（每 30 秒）
        long currentTick = event.getServer().getTickCount();
        if (currentTick % 600 == 0) {
            RemoteGuiAuth.cleanExpired();
            EreAlchemyLock.cleanExpired();
        }

        if (!tickFiringConfirmed) {
            tickFiringConfirmed = true;
            RsiCore.LOGGER.debug("[RSI-Delta] onServerTickEnd is firing (listener registered OK)");
        }

        // 不要在 onInvalidated() 中直接移除 RS 缓存监听器。RS 1.12.4 会直接遍历
        // LinkedList，此时移除监听器会抛 ConcurrentModificationException。
        // tick 边界是第一个保证已离开原生回调栈的时机。
        for (var invalidation : pendingInvalidatedCaches.drain()) {
            rebindInvalidatedCache(event.getServer(), invalidation.getValue(),
                    invalidation.getKey());
        }

        long tickStart = System.nanoTime();
        long tickDeadline = tickStart + SIDE_PANEL_TICK_BUDGET_NANOS;

        // 定期在网络级刷新可合成物品集合，变化后仅标脏已追踪条目。
        refreshCraftableKeysForActiveViews(currentTick, tickStart + 500_000L);

        runWithPhaseDeadline(Math.min(tickDeadline, System.nanoTime() + REFRESH_TICK_BUDGET_NANOS),
                () -> refreshAdvancer.accept(event.getServer()));

        // 拖拽分发按玩家每 tick 限量推进；产生的库存增量仍在本 tick 末尾统一刷新。
        long dragBudget = Math.max(400_000L, Math.min(DRAG_TICK_BUDGET_NANOS, tickDeadline - System.nanoTime()));
        runWithPhaseDeadline(System.nanoTime() + dragBudget,
                () -> dragAdvancer.accept(event.getServer()));

        // 同一网络的存储变化先在网络级分片解析并按 Top-K 预筛选，再分发给各玩家。
        long fanoutDeadline = Math.min(
                Math.max(System.nanoTime() + 400_000L, tickDeadline - DELTA_FLUSH_MIN_BUDGET_NANOS),
                System.nanoTime() + DELTA_FANOUT_BUDGET_NANOS);
        fanOutNetworkDeltas(fanoutDeadline, BUFFER_DRAIN_SLICE);

        long flushDeadline = Math.max(tickDeadline, System.nanoTime() + DELTA_FLUSH_MIN_BUDGET_NANOS);
        flushPlayerDeltas(event.getServer(), flushDeadline);
    }

    private static void runWithPhaseDeadline(long deadlineNanos, Runnable action) {
        activePhaseDeadlineNanos = deadlineNanos;
        try {
            action.run();
        } finally {
            activePhaseDeadlineNanos = 0L;
        }
    }

    private static void refreshCraftableKeysForActiveViews(long currentTick, long deadlineNanos) {
        if (networkViews.isEmpty()) return;
        for (NetworkView view : networkViews.values()) {
            if (view.subscribers.isEmpty()) continue;
            if (System.nanoTime() > deadlineNanos) break;
            Set<ResourceLocation> oldKeys = view.craftableKeys;
            if (!view.refreshCraftableKeysIfDue(currentTick)) continue;
            Set<ResourceLocation> newKeys = view.craftableKeys;
            if (oldKeys.equals(newKeys) || view.activeRefCounts.isEmpty()) continue;
            try {
                var list = view.cache.getList();
                if (list == null) continue;
                for (UUID activeId : List.copyOf(view.activeRefCounts.keySet())) {
                    ItemStack stored = list.get(activeId);
                    if (stored == null || stored.isEmpty()) continue;
                    var itemKey = ForgeRegistries.ITEMS.getKey(stored.getItem());
                    if (itemKey != null && (oldKeys.contains(itemKey) != newKeys.contains(itemKey))) {
                        view.changes.markInCache(activeId);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static ServerPlayer findPlayer(MinecraftServer server, UUID playerId) {
        if (server == null || server.getPlayerList() == null) return null;
        return server.getPlayerList().getPlayer(playerId);
    }

    /** 兼容无参调用方（如测试与基准探针）：排空当前网络积压。 */
    static void fanOutNetworkDeltas() {
        fanOutNetworkDeltas(Long.MAX_VALUE, Integer.MAX_VALUE);
    }

    /** 将网络级最新增量分片解析，按槽位上限预筛选后分发给订阅者（保持每玩家待发队列有界）。 */
    static void fanOutNetworkDeltas(long deadlineNanos, int minEntriesBeforeDeadline) {
        if (networkViews.isEmpty()) return;
        int limit = Math.max(0, RSIntegrationConfig.serverInt(RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS));
        for (NetworkView view : networkViews.values()) {
            fanOutView(view, limit, deadlineNanos, minEntriesBeforeDeadline);
        }
    }

    private static void fanOutView(NetworkView view, int limit,
                                   long deadlineNanos, int minEntriesBeforeDeadline) {
        if (view.subscribers.isEmpty()) {
            view.changes.clear();
            view.clearPendingAdditions();
            return;
        }
        if (view.changes.consumeOverflowed()) {
            view.changes.clear();
            view.clearPendingAdditions();
            RsiCore.LOGGER.warn("[RSI] Side-panel change buffer overflowed; scheduling subscriber refresh");
            for (UUID playerId : List.copyOf(view.subscribers)) {
                PlayerSubscription sub = playerListeners.get(playerId);
                if (sub == null || sub.view != view) continue;
                sub.clearPendingDeltas();
                sub.needsRefresh = true;
            }
            return;
        }
        if (!view.changes.hasPending() && !view.hasPendingAdditions()) return;

        var list = view.cache.getList();
        var tracker = view.network.getItemStorageTracker();
        long fallbackNow = System.currentTimeMillis();
        Set<ResourceLocation> craftableKeys = view.craftableKeys;
        view.trimPendingAdditions(limit);

        List<RSSidePanelDeltaPacket.Entry> trackedEntries = new ArrayList<>();
        int processed = 0;

        while (view.changes.hasPending()) {
            int drained = view.changes.drainSlice(BUFFER_DRAIN_SLICE, (stackId, template) -> {
                try {
                    ItemStack stored = list == null ? null : list.get(stackId);
                    boolean activeForAny = view.isTrackedOrPending(stackId);
                    if (stored == null || stored.isEmpty()) {
                        view.removePendingAddition(stackId);
                        if (!activeForAny) return;
                        ItemStack identity = template != null ? template : new ItemStack(Items.AIR);
                        var key = ForgeRegistries.ITEMS.getKey(identity.getItem());
                        trackedEntries.add(new RSSidePanelDeltaPacket.Entry(
                                stackId, identity, 0, fallbackNow,
                                key != null && craftableKeys.contains(key), 0L));
                        return;
                    }
                    long timestamp = fallbackNow;
                    var tracked = tracker == null ? null : tracker.get(stored);
                    if (tracked != null && tracked.getTime() > 0L) timestamp = tracked.getTime();
                    if (activeForAny) {
                        view.removePendingAddition(stackId);
                        var key = ForgeRegistries.ITEMS.getKey(stored.getItem());
                        trackedEntries.add(new RSSidePanelDeltaPacket.Entry(
                                stackId, stored, stored.getCount(), timestamp,
                                key != null && craftableKeys.contains(key), 0L));
                    } else if (limit > 0) {
                        view.offerPendingAddition(stackId, stored, timestamp, limit);
                    }
                } catch (RuntimeException failure) {
                    RsiCore.LOGGER.debug("[RSI] Side-panel delta resolution deferred", failure);
                    view.changes.mark(stackId, template != null ? template : new ItemStack(Items.AIR));
                }
            });
            if (drained == 0) break;
            processed += drained;
            if (processed >= minEntriesBeforeDeadline && System.nanoTime() >= deadlineNanos) break;
        }

        boolean waveDone = !view.changes.hasPending();
        if (!waveDone && view.hasPendingAdditions()) {
            view.additionAccumulationTicks++;
        }
        boolean emitAdditions = view.hasPendingAdditions()
                && (waveDone || view.additionAccumulationTicks >= MAX_ADDITION_ACCUMULATE_TICKS);
        List<RSSidePanelDeltaPacket.Entry> additionEntries = emitAdditions
                ? view.drainAdditionEntries(list, craftableKeys)
                : List.of();

        if (trackedEntries.isEmpty() && additionEntries.isEmpty()) return;

        long batchSeq = ++view.seq;
        int pruneThreshold = Math.max(limit * 2, 64);
        for (UUID playerId : view.subscribers) {
            PlayerSubscription subscription = playerListeners.get(playerId);
            if (subscription == null || subscription.view != view) continue;
            for (int i = 0; i < trackedEntries.size(); i++) {
                subscription.setPendingDelta(trackedEntries.get(i), batchSeq);
            }
            for (int i = 0; i < additionEntries.size(); i++) {
                subscription.setPendingDelta(additionEntries.get(i), batchSeq);
            }
            if (subscription.pendingDeltas.size() > pruneThreshold) {
                subscription.pruneUntrackedPending(synchronizedStacks.get(playerId), limit);
            }
        }
    }

    /** 按玩家合并发送增量，并限制每 tick 实际用于编码发包的时间。 */
    private static void flushPlayerDeltas(MinecraftServer server, long deadlineNanos) {
        if (playerListeners.isEmpty()) return;
        List<PlayerSubscription> subscriptions = new ArrayList<>(playerListeners.values());
        if (subscriptions.isEmpty()) return;
        long currentTick = server.getTickCount();
        int limit = Math.max(0, RSIntegrationConfig.serverInt(RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS));
        int start = Math.floorMod(nextFlushIndex, subscriptions.size());
        for (int offset = 0; offset < subscriptions.size(); offset++) {
            if (System.nanoTime() > deadlineNanos) break;
            nextFlushIndex = (start + offset + 1) % subscriptions.size();
            PlayerSubscription subscription = subscriptions.get(
                    (start + offset) % subscriptions.size());
            ServerPlayer player = findPlayer(server, subscription.playerId);
            if (player != null && (player.isRemoved() || player.hasDisconnected())) {
                unregisterListener(subscription.playerId, false);
                continue;
            }
            if (subscription.needsRefresh) {
                if (player == null) continue;
                subscription.needsRefresh = false;
                startRefresh(player, true);
                continue;
            }
            if (subscription.pendingDeltas.isEmpty()) continue;
            // 全量快照跨 tick 发送期间先积压增量，避免旧快照覆盖刚应用的更新。
            if (refreshActive.test(subscription.playerId)) continue;
            if (subscription.lastDeltaSentTick >= 0
                    && currentTick - subscription.lastDeltaSentTick < DELTA_FLUSH_INTERVAL_TICKS) {
                continue;
            }
            if (player == null) continue;
            flushPlayer(player, subscription, currentTick, limit);
        }
    }

    private static void flushPlayer(ServerPlayer player, PlayerSubscription subscription,
                                    long currentTick, int limit) {
        UUID playerId = subscription.playerId;
        Map<UUID, PendingDelta> pending = subscription.pendingDeltas;
        if (pending.isEmpty()) return;
        Map<UUID, Long> tracked = synchronizedStacks.get(playerId);
        if (tracked == null) {
            // 尚未完成首次全量同步时，仅按槽位上限剪枝待新增条目，防止未同步玩家的队列无限膨胀。
            subscription.pruneUntrackedPending(null, limit);
            return;
        }
        Map<UUID, RSSidePanelDeltaPacket.Entry> snapshot = new LinkedHashMap<>(pending.size());
        Map<UUID, PendingDelta> consumedTokens = new LinkedHashMap<>(pending.size());
        pending.forEach((id, token) -> {
            snapshot.put(id, token.entry);
            consumedTokens.put(id, token);
        });
        SidePanelDeltaPolicy.Plan plan = SidePanelDeltaPolicy.plan(snapshot, tracked, limit,
                subscription.view::evictionStack);
        synchronizedStacks.put(playerId, plan.tracked());
        subscription.updateTrackedIds(plan.tracked().keySet());
        if (!plan.entries().isEmpty()) {
            RSSidePanelDeltaPacket.sendBatch(player, plan.entries());
            subscription.lastDeltaSentTick = currentTick;
        }
        subscription.clearConsumed(consumedTokens);
    }

    /** 在服务端线程启动刷新。调度入口保留在这里，
     *  确保收包处理在入队前不会执行无界扫描。 */
    public static boolean startRefresh(ServerPlayer player, boolean forceFullSync) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return false;
        return refreshStarter.apply(player, forceFullSync);
    }

    public static void sendSync(ServerPlayer player, List<UUID> ids, List<ItemStack> items,
                                List<Long> timestamps,
                                List<Boolean> craftableFlags,
                                int totalSlotCount, boolean networkAvailable,
                                String networkName) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        LinkedHashMap<UUID, Long> tracked = new LinkedHashMap<>(ids.size());
        for (int i = 0; i < ids.size(); i++) {
            Long timestamp = timestamps != null && i < timestamps.size() ? timestamps.get(i) : null;
            tracked.put(ids.get(i), timestamp != null ? timestamp : 0L);
        }
        UUID playerId = player.getUUID();
        synchronizedStacks.put(playerId, tracked);
        PlayerSubscription sub = playerListeners.get(playerId);
        if (sub != null) {
            sub.setInFlightIds(Set.of());
            sub.updateTrackedIds(tracked.keySet());
        }
        dispatchSyncPackets(player, ids, items, timestamps, craftableFlags,
                totalSlotCount, networkAvailable, networkName);
    }

    static void dispatchSyncPackets(ServerPlayer player, List<UUID> ids, List<ItemStack> items,
                                    List<Long> timestamps, List<Boolean> craftableFlags,
                                    int totalSlotCount, boolean networkAvailable,
                                    String networkName) {
        int total = ids.size();
        if (total <= RSSidePanelSyncPacket.CHUNK_SIZE) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new RSSidePanelSyncPacket(ids, items, timestamps, craftableFlags,
                            totalSlotCount, networkAvailable, networkName,
                            0, 1, nextSyncGeneration(player)));
        } else {
            int totalChunks = (int) Math.ceil((double) total / RSSidePanelSyncPacket.CHUNK_SIZE);
            RsiCore.LOGGER.debug("[RSI] Splitting sync into {} chunks ({} items > {})",
                    totalChunks, total, RSSidePanelSyncPacket.CHUNK_SIZE);
            long generation = nextSyncGeneration(player);
            for (int i = 0; i < totalChunks; i++) {
                int from = i * RSSidePanelSyncPacket.CHUNK_SIZE;
                int to = Math.min(from + RSSidePanelSyncPacket.CHUNK_SIZE, total);
                List<UUID> cIds = new ArrayList<>(ids.subList(from, to));
                List<ItemStack> cItems = new ArrayList<>(items.subList(from, to));
                List<Long> cTimestamps = new ArrayList<>(timestamps.subList(from, to));
                List<Boolean> cFlags = new ArrayList<>(craftableFlags.subList(from, to));
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new RSSidePanelSyncPacket(cIds, cItems, cTimestamps, cFlags,
                                totalSlotCount, networkAvailable, networkName,
                                i, totalChunks, generation));
            }
        }
        MachineNetworkHandler.sendCurrentState(player, false);
    }

    // 客户端发送辅助方法已移至 RSSidePanelClickPacket / RSSidePanelRequestPacket / RSSidePanelOperationResultPacket。

    // ── 手动增量（sendDeltaForItem 的兜底路径） ─────────────

    /** 立即发送单条增量，绕过批处理。
     *  用作 {@code RSSidePanelClickPacket} 的兜底。 */
    public static void sendDeltaImmediate(ServerPlayer player, UUID stackId,
                                          ItemStack stack, long timestamp, boolean craftable) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        if (stackId != null && (stack == null || stack.isEmpty())) {
            UUID pid = player.getUUID();
            Map<UUID, Long> tracked = synchronizedStacks.get(pid);
            if (tracked != null) tracked.remove(stackId);
            PlayerSubscription sub = playerListeners.get(pid);
            if (sub != null) {
                if (sub.trackedIds.remove(stackId)) sub.view.decrementActiveRef(stackId);
                if (sub.pendingDeltas.remove(stackId) != null) sub.view.decrementActiveRef(stackId);
            }
        }
        RSSidePanelDeltaPacket.send(player, stackId, stack, timestamp, craftable);
    }

    // ── 存储缓存监听器管理 ──────────────────────────

    public static boolean registerListener(ServerPlayer player, INetwork network) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return false;
        IStorageCache<ItemStack> cache = network.getItemStorageCache();
        if (cache == null) return false;

        UUID pid = player.getUUID();
        PlayerSubscription existing = playerListeners.get(pid);
        if (existing != null && existing.view.network == network && existing.view.cache == cache) {
            existing.view.refreshCraftableKeysIfDue(currentTick(player));
            return false;
        }
        boolean isNew = existing == null;
        unregisterListener(pid);

        NetworkView view = networkViews.get(network);
        if (view == null || view.cache != cache) {
            List<UUID> affected = view == null ? List.of() : List.copyOf(view.subscribers);
            if (view != null) removeView(view);
            view = new NetworkView(network, cache);
            networkViews.put(network, view);
            for (UUID affectedId : affected) {
                refreshCanceler.accept(affectedId);
                view.subscribers.add(affectedId);
                PlayerSubscription affectedSub = new PlayerSubscription(affectedId, view);
                playerListeners.put(affectedId, affectedSub);
                Map<UUID, Long> prevTracked = synchronizedStacks.get(affectedId);
                if (prevTracked != null) affectedSub.updateTrackedIds(prevTracked.keySet());
                ServerPlayer affectedPlayer = findPlayer(player.getServer(), affectedId);
                if (affectedPlayer != null) startRefresh(affectedPlayer, true);
            }
        }
        view.refreshCraftableKeysIfDue(currentTick(player));
        PlayerSubscription subscription = new PlayerSubscription(pid, view);
        view.subscribers.add(pid);
        playerListeners.put(pid, subscription);
        // 保持通用 RS 解析器与 UI 监听器同步。递归合成在面板关闭后仍须可用，
        // 不能依赖客户端面板状态。
        RSIntegrationNetwork.rememberResolvedNetwork(player, network);
        RSIntegrationNetwork.rememberActiveSidePanelNetwork(pid, network);
        return isNew;
    }

    private static long currentTick(ServerPlayer player) {
        MinecraftServer server = player.getServer();
        return server == null ? 0L : server.getTickCount();
    }

    private static void rebindInvalidatedCache(MinecraftServer server, INetwork network,
                                               IStorageCache<ItemStack> invalidatedCache) {
        NetworkView view = networkViews.get(network);
        if (view == null || view.cache != invalidatedCache) return;
        List<UUID> affected = List.copyOf(view.subscribers);
        if (!affected.isEmpty()) {
            RsiCore.LOGGER.warn(
                    "[RSI] Storage cache invalidated; rebinding {} players as one batch",
                    affected.size());
        }
        IStorageCache<ItemStack> freshCache;
        try {
            freshCache = network.getItemStorageCache();
        } catch (RuntimeException | LinkageError failure) {
            freshCache = null;
        }
        // 先移除共享监听器，再清理玩家订阅，避免每个玩家重复解绑同一监听器。
        removeView(view);
        for (UUID playerId : affected) unregisterListener(playerId);
        for (UUID playerId : affected) {
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) continue;
            if (freshCache != null && freshCache != invalidatedCache) {
                registerListener(player, network);
                startRefresh(player, true);
            } else {
                sendSync(player,
                        Collections.emptyList(), Collections.emptyList(),
                        Collections.emptyList(), Collections.emptyList(),
                        0, false, "");
            }
        }
    }

    public static void unregisterListener(UUID playerId) {
        unregisterListener(playerId, true);
    }

    /**
     * 解绑当前侧栏缓存监听器，并可选择保留最后一次校验通过的 RS 网络供合成请求使用。
     * 关闭面板只是 UI 生命周期事件，不代表网络失效；此前在这里清空解析缓存，
     * 导致装有 BD 时，本来可用的 RS 网络会被错误隐藏，直到再次打开终端才恢复。
     */
    public static void unregisterListener(UUID playerId, boolean invalidateResolution) {
        RSIntegrationNetwork.forgetActiveSidePanelNetwork(playerId);
        PlayerSubscription old = playerListeners.remove(playerId);
        if (old != null) {
            old.clearPendingDeltas();
            old.updateTrackedIds(Set.of());
            old.setInFlightIds(Set.of());
            old.view.subscribers.remove(playerId);
            if (old.view.subscribers.isEmpty()) removeView(old.view);
        }
        refreshCanceler.accept(playerId);
        synchronizedStacks.remove(playerId);
        if (invalidateResolution) {
            RSIntegrationNetwork.invalidateNetworkResolution(playerId);
        }
    }

    private static void removeView(NetworkView view) {
        if (!networkViews.remove(view.network, view)) return;
        try {
            view.cache.removeListener(view.listener);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] Listener removal failed", e);
        }
        view.subscribers.clear();
        view.changes.clear();
        view.clearPendingAdditions();
        view.activeRefCounts.clear();
    }

    private static long nextSyncGeneration(ServerPlayer player) {
        return syncGenerations.merge(player.getUUID(), 1L, Long::sum);
    }

    public static void clearServerState() {
        refreshCancelAll.run();
        dragCancelAll.run();
        for (NetworkView view : List.copyOf(networkViews.values())) removeView(view);
        networkViews.clear();
        playerListeners.clear();
        synchronizedStacks.clear();
        syncGenerations.clear();
        pendingInvalidatedCaches.clear();
        activePhaseDeadlineNanos = 0L;
        tickFiringConfirmed = false;
        nextFlushIndex = 0;
        RSIntegrationNetwork.clearNetworkResolutionCache();
        CraftCancelPacket.clearServerState();
        CraftStatusRequestPacket.clearServerState();
        MonitorMaterialsRequest.clearAll();
    }

    /** @return 玩家是否还有活跃的存储缓存监听器 */
    public static boolean hasListener(UUID playerId) {
        return playerListeners.containsKey(playerId);
    }

    /** 通用配置重载后解绑仅属于侧栏的存储监听器。 */
    public static void onSidePanelConfigReload() {
        if (RSSidePanelFeatureFlag.isEnabled()) return;
        for (UUID playerId : List.copyOf(playerListeners.keySet())) {
            unregisterListener(playerId, false);
        }
        refreshCancelAll.run();
        dragCancelAll.run();
    }

    static Set<UUID> trackedStackIds(UUID playerId) {
        Map<UUID, Long> tracked = synchronizedStacks.get(playerId);
        return tracked == null ? Set.of() : new LinkedHashSet<>(tracked.keySet());
    }

    static Set<ResourceLocation> craftableKeysFor(UUID playerId) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        return subscription == null ? Set.of() : subscription.view.craftableKeys;
    }

    /** 在快照边界合并回调，优先保留待新增条目，避免满槽刷新饿死新增。 */
    static Set<UUID> prepareRefresh(UUID playerId, int limit) {
        fanOutNetworkDeltas(System.nanoTime() + DELTA_FANOUT_BUDGET_NANOS, PREPARE_REFRESH_MIN_DRAIN);
        PlayerSubscription subscription = playerListeners.get(playerId);
        Map<UUID, Long> tracked = synchronizedStacks.getOrDefault(playerId, Map.of());
        if (subscription == null) return Set.of();
        Map<UUID, RSSidePanelDeltaPacket.Entry> entries = new LinkedHashMap<>(subscription.pendingDeltas.size());
        subscription.pendingDeltas.forEach((id, token) -> entries.put(id, token.entry));
        return SidePanelDeltaPolicy.plan(entries, tracked, limit,
                ignored -> ItemStack.EMPTY).tracked().keySet();
    }

    /** 记录快照捕获时刻的变更序列号并保护在途快照 ID，防止跨 tick 期间归零丢更新。 */
    static long beginRefreshWindow(UUID playerId, Set<UUID> inFlightIds) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        if (subscription == null) return 0L;
        subscription.setInFlightIds(inFlightIds);
        return subscription.view.seq;
    }

    /** 快照真正发送后，仅清理捕获序列号之前已被快照覆盖的旧增量，保留之后的新增量。 */
    static void completeRefreshWindow(UUID playerId, long capturedAtSeq) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        if (subscription == null) return;
        subscription.setInFlightIds(Set.of());
        Iterator<Map.Entry<UUID, PendingDelta>> it = subscription.pendingDeltas.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PendingDelta> entry = it.next();
            if (entry.getValue().seq <= capturedAtSeq) {
                it.remove();
                subscription.view.decrementActiveRef(entry.getKey());
            }
        }
    }

    static void cancelRefreshWindow(UUID playerId) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        if (subscription != null) subscription.setInFlightIds(Set.of());
    }

    static void clearPendingDeltas(UUID playerId) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        if (subscription != null) subscription.clearPendingDeltas();
    }

    static boolean hasPendingWork() {
        for (NetworkView view : networkViews.values()) {
            if (view.changes.hasPending() || view.hasPendingAdditions()) return true;
        }
        for (PlayerSubscription sub : playerListeners.values()) {
            if (!sub.pendingDeltas.isEmpty()) return true;
        }
        return false;
    }

    static int pendingDeltaCount(UUID playerId) {
        PlayerSubscription subscription = playerListeners.get(playerId);
        return subscription == null ? 0 : subscription.pendingDeltas.size();
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            UUID pid = sp.getUUID();
            unregisterListener(pid);
            syncGenerations.remove(pid);
            RemoteGuiAuth.onPlayerLogout(pid);
            PreviewRateLimiter.onPlayerLogout(pid);
            SidePanelRequestRateLimiter.onPlayerLogout(pid);
            dragLogoutCleanup.accept(pid);
            CraftCancelPacket.onPlayerLogout(pid);
            CraftStatusRequestPacket.onPlayerLogout(pid);
            MonitorMaterialsRequest.clear(pid);
            CraftRequestCoordinator.onPlayerLogout(pid);
        }
    }

    @SubscribeEvent
    public static void onContainerClose(PlayerContainerEvent.Close event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            RemoteGuiAuth.deauthorize(sp.getUUID(), event.getContainer());
            // 关闭容器只是 UI 生命周期事件，保留最后一次校验通过的 RS 网络，
            // 供终端关闭后立即提交的合成请求使用；实际网络变化仍由显式缓存失效处理。
        }
    }

    // ── 内部类型 ────────────────────────────────────────────────

    private record PendingDelta(RSSidePanelDeltaPacket.Entry entry, long seq) {}

    private record Candidate(UUID stackId, ItemStack stackRef, long timestamp) {}

    private static final class PlayerSubscription {
        final UUID playerId;
        final NetworkView view;
        final Map<UUID, PendingDelta> pendingDeltas = new LinkedHashMap<>();
        final Set<UUID> trackedIds = new HashSet<>();
        final Set<UUID> inFlightIds = new HashSet<>();
        long lastDeltaSentTick = -1L;
        boolean needsRefresh;

        PlayerSubscription(UUID playerId, NetworkView view) {
            this.playerId = playerId;
            this.view = view;
        }

        void setPendingDelta(RSSidePanelDeltaPacket.Entry entry, long seq) {
            if (entry == null || entry.stackId == null) return;
            PendingDelta prev = pendingDeltas.put(entry.stackId, new PendingDelta(entry, seq));
            if (prev == null) {
                view.incrementActiveRef(entry.stackId);
            }
        }

        void clearPendingDeltas() {
            if (pendingDeltas.isEmpty()) return;
            for (UUID id : pendingDeltas.keySet()) {
                view.decrementActiveRef(id);
            }
            pendingDeltas.clear();
        }

        void clearConsumed(Map<UUID, PendingDelta> consumed) {
            consumed.forEach((stackId, token) -> {
                if (pendingDeltas.remove(stackId, token)) {
                    view.decrementActiveRef(stackId);
                }
            });
        }

        void updateTrackedIds(Set<UUID> nextIds) {
            if (!trackedIds.isEmpty()) {
                Iterator<UUID> it = trackedIds.iterator();
                while (it.hasNext()) {
                    UUID existingId = it.next();
                    if (!nextIds.contains(existingId)) {
                        it.remove();
                        view.decrementActiveRef(existingId);
                    }
                }
            }
            for (UUID id : nextIds) {
                if (trackedIds.add(id)) {
                    view.incrementActiveRef(id);
                }
            }
        }

        void setInFlightIds(Set<UUID> nextIds) {
            if (!inFlightIds.isEmpty()) {
                for (UUID oldId : inFlightIds) {
                    view.decrementActiveRef(oldId);
                }
                inFlightIds.clear();
            }
            if (nextIds != null && !nextIds.isEmpty()) {
                for (UUID id : nextIds) {
                    if (inFlightIds.add(id)) {
                        view.incrementActiveRef(id);
                    }
                }
            }
        }

        /** 将单个玩家待发队列中的未追踪新增裁至 {@code limit} 条，并丢弃未追踪的归零条目。 */
        void pruneUntrackedPending(Map<UUID, Long> tracked, int limit) {
            if (pendingDeltas.isEmpty()) return;
            int effectiveLimit = Math.max(0, limit);
            List<UUID> untrackedAdditions = null;
            Iterator<Map.Entry<UUID, PendingDelta>> it = pendingDeltas.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<UUID, PendingDelta> e = it.next();
                UUID id = e.getKey();
                RSSidePanelDeltaPacket.Entry entry = e.getValue().entry;
                if (tracked != null && tracked.containsKey(id)) continue;
                if (entry.stack.getCount() <= 0 || effectiveLimit == 0) {
                    it.remove();
                    view.decrementActiveRef(id);
                    continue;
                }
                if (untrackedAdditions == null) untrackedAdditions = new ArrayList<>();
                untrackedAdditions.add(id);
            }
            if (untrackedAdditions == null || untrackedAdditions.size() <= effectiveLimit) return;
            untrackedAdditions.sort((a, b) -> {
                RSSidePanelDeltaPacket.Entry ea = pendingDeltas.get(a).entry;
                RSSidePanelDeltaPacket.Entry eb = pendingDeltas.get(b).entry;
                return SidePanelDeltaPolicy.compareNewestFirst(ea.timestamp, ea.stackId, eb.timestamp, eb.stackId);
            });
            for (int i = effectiveLimit; i < untrackedAdditions.size(); i++) {
                UUID dropId = untrackedAdditions.get(i);
                if (pendingDeltas.remove(dropId) != null) {
                    view.decrementActiveRef(dropId);
                }
            }
        }
    }

    private static final class NetworkView {
        final INetwork network;
        final IStorageCache<ItemStack> cache;
        final IStorageCacheListener<ItemStack> listener;
        final Set<UUID> subscribers = ConcurrentHashMap.newKeySet();
        final SidePanelChangeBuffer changes = new SidePanelChangeBuffer();
        final Map<UUID, Integer> activeRefCounts = new ConcurrentHashMap<>();
        final PriorityQueue<Candidate> pendingAdditionsHeap = new PriorityQueue<>(CANDIDATE_OLDEST_FIRST);
        final Map<UUID, Candidate> pendingAdditionsMap = new HashMap<>();
        int additionAccumulationTicks;
        long seq;
        volatile Set<ResourceLocation> craftableKeys = Set.of();
        volatile long craftableRefreshedTick = Long.MIN_VALUE;

        NetworkView(INetwork network, IStorageCache<ItemStack> cache) {
            this.network = network;
            this.cache = cache;
            this.listener = new IStorageCacheListener<>() {
                @Override
                public void onAttached() {}

                @Override
                public void onInvalidated() {
                    if (networkViews.get(network) != NetworkView.this) return;
                    // RS 会为每个已挂载的监听器调用一次该回调。这里只入队：
                    // 在服务端线程调用 MinecraftServer.execute() 可能立即执行，
                    // 因此它不能作为移除监听器的安全延迟边界。
                    pendingInvalidatedCaches.offer(cache, network);
                }

                private void queue(ItemStack stack, UUID entryId, int changeAmount,
                                   IStackList<ItemStack> list) {
                    if (networkViews.get(network) != NetworkView.this) return;
                    if (stack == null || stack.getItem() == null) return;

                    UUID stackId = entryId;
                    if (stackId == null) {
                        var entry = list == null ? null : list.getEntry(stack, IComparer.COMPARE_NBT);
                        if (entry != null) stackId = entry.getId();
                    }
                    if (stackId == null) return;
                    if (changeAmount > 0 || (list != null && list.get(stackId) != null)) {
                        changes.markInCache(stackId);
                        return;
                    }
                    if (!isTrackedOrPending(stackId)) {
                        changes.unmarkIfInCache(stackId);
                        return;
                    }
                    changes.mark(stackId, stack);
                }

                @Override
                public void onChanged(StackListResult<ItemStack> delta) {
                    if (delta == null) return;
                    queue(delta.getStack(), delta.getId(), delta.getChange(), cache.getList());
                }

                @Override
                public void onChangedBulk(List<StackListResult<ItemStack>> deltas) {
                    if (deltas == null || deltas.isEmpty()) return;
                    IStackList<ItemStack> list = cache.getList();
                    List<UUID> inCacheBatch = new ArrayList<>(Math.min(deltas.size(), 256));
                    for (var d : deltas) {
                        if (d == null) continue;
                        ItemStack stack = d.getStack();
                        if (stack == null || stack.getItem() == null) continue;
                        UUID stackId = d.getId();
                        if (stackId == null) {
                            var entry = list == null ? null : list.getEntry(stack, IComparer.COMPARE_NBT);
                            if (entry != null) stackId = entry.getId();
                        }
                        if (stackId == null) continue;
                        if (d.getChange() > 0 || (list != null && list.get(stackId) != null)) {
                            inCacheBatch.add(stackId);
                        } else if (!isTrackedOrPending(stackId)) {
                            changes.unmarkIfInCache(stackId);
                        } else {
                            changes.mark(stackId, stack);
                        }
                    }
                    if (!inCacheBatch.isEmpty()) {
                        changes.markBulkInCache(inCacheBatch);
                    }
                }
            };
            cache.addListener(listener);
        }

        boolean isTrackedOrPending(UUID stackId) {
            return activeRefCounts.containsKey(stackId);
        }

        boolean hasPendingAdditions() {
            return !pendingAdditionsMap.isEmpty();
        }

        void clearPendingAdditions() {
            pendingAdditionsHeap.clear();
            pendingAdditionsMap.clear();
            additionAccumulationTicks = 0;
        }

        void removePendingAddition(UUID stackId) {
            Candidate old = pendingAdditionsMap.remove(stackId);
            if (old != null) pendingAdditionsHeap.remove(old);
        }

        void trimPendingAdditions(int limit) {
            if (limit <= 0) {
                clearPendingAdditions();
                return;
            }
            while (pendingAdditionsMap.size() > limit && !pendingAdditionsHeap.isEmpty()) {
                Candidate dropped = pendingAdditionsHeap.poll();
                if (dropped != null) pendingAdditionsMap.remove(dropped.stackId, dropped);
            }
        }

        void offerPendingAddition(UUID stackId, ItemStack stored, long timestamp, int limit) {
            Candidate existing = pendingAdditionsMap.get(stackId);
            if (existing != null) {
                pendingAdditionsHeap.remove(existing);
                Candidate updated = new Candidate(stackId, stored, timestamp);
                pendingAdditionsHeap.add(updated);
                pendingAdditionsMap.put(stackId, updated);
                return;
            }
            if (pendingAdditionsMap.size() < limit) {
                Candidate next = new Candidate(stackId, stored, timestamp);
                pendingAdditionsHeap.add(next);
                pendingAdditionsMap.put(stackId, next);
                return;
            }
            Candidate worst = pendingAdditionsHeap.peek();
            if (worst != null && SidePanelDeltaPolicy.compareNewestFirst(
                    timestamp, stackId, worst.timestamp, worst.stackId) < 0) {
                pendingAdditionsHeap.poll();
                pendingAdditionsMap.remove(worst.stackId, worst);
                Candidate next = new Candidate(stackId, stored, timestamp);
                pendingAdditionsHeap.add(next);
                pendingAdditionsMap.put(stackId, next);
            }
        }

        List<RSSidePanelDeltaPacket.Entry> drainAdditionEntries(IStackList<ItemStack> list,
                                                                 Set<ResourceLocation> craftableKeys) {
            if (pendingAdditionsMap.isEmpty()) {
                additionAccumulationTicks = 0;
                return List.of();
            }
            List<Candidate> winners = new ArrayList<>(pendingAdditionsMap.values());
            clearPendingAdditions();
            winners.sort((a, b) -> SidePanelDeltaPolicy.compareNewestFirst(
                    a.timestamp, a.stackId, b.timestamp, b.stackId));
            List<RSSidePanelDeltaPacket.Entry> result = new ArrayList<>(winners.size());
            for (Candidate c : winners) {
                ItemStack live = list == null ? c.stackRef : list.get(c.stackId);
                if (live == null || live.isEmpty()) continue;
                var key = ForgeRegistries.ITEMS.getKey(live.getItem());
                result.add(new RSSidePanelDeltaPacket.Entry(
                        c.stackId, live, live.getCount(), c.timestamp,
                        key != null && craftableKeys.contains(key), 0L));
            }
            return result;
        }

        /** 淘汰已跟踪条目时只需要一个可编码的物品身份；客户端按 stackId 移除，不复制巨型 NBT。 */
        ItemStack evictionStack(UUID stackId) {
            try {
                var list = cache.getList();
                if (list != null) {
                    ItemStack current = list.get(stackId);
                    if (current != null && !current.isEmpty()) return new ItemStack(current.getItem(), 1);
                }
            } catch (RuntimeException ignored) {
            }
            return new ItemStack(Items.AIR, 0);
        }

        void incrementActiveRef(UUID stackId) {
            activeRefCounts.merge(stackId, 1, Integer::sum);
        }

        void decrementActiveRef(UUID stackId) {
            activeRefCounts.computeIfPresent(stackId, (id, count) -> count <= 1 ? null : count - 1);
        }

        boolean refreshCraftableKeysIfDue(long currentTick) {
            if (craftableRefreshedTick != Long.MIN_VALUE
                    && currentTick >= craftableRefreshedTick
                    && currentTick - craftableRefreshedTick
                            < CRAFTABLE_REFRESH_INTERVAL_TICKS) {
                return false;
            }
            craftableRefreshedTick = currentTick;
            Set<ResourceLocation> keys = new HashSet<>();
            try {
                var manager = network.getCraftingManager();
                if (manager != null) {
                    for (var pattern : manager.getPatterns()) {
                        for (ItemStack output : pattern.getOutputs()) {
                            if (!output.isEmpty()) {
                                var key = ForgeRegistries.ITEMS.getKey(output.getItem());
                                if (key != null) keys.add(key);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI] Craftable probe failed", e);
            }
            craftableKeys = Set.copyOf(keys);
            return true;
        }
    }
}
