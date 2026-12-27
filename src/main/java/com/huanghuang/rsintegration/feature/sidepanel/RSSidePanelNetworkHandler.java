package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.crafting.PreviewRateLimiter;
import com.huanghuang.rsintegration.crafting.monitor.protocol.MonitorMaterialsRequest;
import com.huanghuang.rsintegration.crafting.service.CraftCancelPacket;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.crafting.service.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyLock;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.network.gui.RemoteGuiAuth;
import com.huanghuang.rsintegration.network.machine.MachineNetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.storage.rs.RefinedStoragePermissionRules;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerContainerEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.server.ServerLifecycleHooks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class RSSidePanelNetworkHandler {
    private static final Map<UUID, Subscription> players = new LinkedHashMap<>();
    private static final Map<INetwork, SidePanelNetworkView> views = new LinkedHashMap<>();
    private static final Map<UUID, Long> generations = new HashMap<>();
    private static final IdentityInvalidationQueue<IStorageCache<ItemStack>, INetwork> invalidations =
            new IdentityInvalidationQueue<>();
    static final long SIDE_PANEL_TICK_BUDGET_NANOS = 2_000_000L;
    private static final Map<UUID, Long> deferredOpens = new LinkedHashMap<>();
    private static int nextNetwork;
    private static int nextPlayer;
    private static boolean registered;

    private RSSidePanelNetworkHandler() {}

    static void registerEvents() {
        if (registered) return;
        registered = true;
        MinecraftForge.EVENT_BUS.register(RSSidePanelNetworkHandler.class);
        MinecraftForge.EVENT_BUS.addListener(RSSidePanelNetworkHandler::onServerTickEnd);
    }

    public static boolean startRefresh(ServerPlayer player, boolean force) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return false;
        try {
            INetwork network = RSIntegrationNetwork.resolveSidePanelAccess(player);
            if (network == null || !canView(player, network)
                    || network.getItemStorageCache() == null || network.getItemStorageCache().getList() == null) {
                unavailable(player);
                return false;
            }
            boolean changed = registerListener(player, network);
            RSIntegrationNetwork.rememberResolvedNetwork(player, network);
            if (changed || force) requestSnapshot(player.getUUID());
            return true;
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.warn("[RSI] Cannot refresh side-panel connection", failure);
            unavailable(player);
            return false;
        }
    }

    static boolean canView(ServerPlayer player, INetwork network) {
        if (!network.canRun()) return false;
        var security = network.getSecurityManager();
        return security == null || RefinedStoragePermissionRules.canView(
                () -> security.hasPermission(Permission.INSERT, player),
                () -> security.hasPermission(Permission.EXTRACT, player),
                () -> security.hasPermission(Permission.AUTOCRAFTING, player));
    }

    public static boolean registerListener(ServerPlayer player, INetwork network) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return false;
        var cache = network.getItemStorageCache();
        if (cache == null) return false;
        UUID id = player.getUUID();
        var old = players.get(id);
        if (old != null && old.view.network == network && old.view.cache == cache) return false;
        if (old != null) unavailable(player);
        var view = views.get(network);
        if (view != null && view.cache != cache) {
            detachAll(player.getServer(), view, true);
            view = null;
        }
        if (view == null) {
            view = new SidePanelNetworkView(network, cache, stale -> invalidations.offer(stale, network));
            views.put(network, view);
        }
        view.subscribers.add(id);
        players.put(id, new Subscription(id, view));
        RSIntegrationNetwork.rememberResolvedNetwork(player, network);
        RSIntegrationNetwork.rememberActiveSidePanelNetwork(id, network);
        return true;
    }

    static void requestSnapshot(UUID id) {
        var sub = players.get(id);
        if (sub != null) sub.requested = true;
    }

    static boolean hasRefresh(UUID id) {
        var sub = players.get(id);
        return sub != null && (sub.requested || sub.snapshot != null);
    }

    public static boolean matchesSubscription(UUID id, INetwork network, long generation) {
        var sub = players.get(id);
        return generation > 0 && sub != null && !sub.requested && sub.snapshot == null
                && sub.generation == generation && sub.view.network == network && sub.view.cache == network.getItemStorageCache();
    }

    static void deferOpen(ServerPlayer player) {
        if (player.getServer() != null) deferredOpens.putIfAbsent(player.getUUID(), player.getServer().getTickCount() + 2L);
    }

    static void disabled(ServerPlayer player) {
        unregisterListener(player.getUUID(), false);
        sendOffline(player, 0);
    }

    static void closeSession(ServerPlayer player) {
        unregisterListener(player.getUUID(), false);
        sendOffline(player, RSSidePanelSyncPacket.CLOSED_SESSION);
    }

    static void unavailable(ServerPlayer player) {
        unregisterListener(player.getUUID(), true);
        sendOffline(player, 0);
    }

    private static void sendOffline(ServerPlayer player, int reason) {
        sendChunk(player, new RSSidePanelSyncPacket(List.of(), List.of(), List.of(), List.of(),
                reason, false, "", 0, 1, nextGeneration(player.getUUID())));
    }

    private static void detachAll(MinecraftServer server, SidePanelNetworkView view, boolean invalidate) {
        for (UUID id : List.copyOf(view.subscribers)) {
            var player = server == null || server.getPlayerList() == null ? null : server.getPlayerList().getPlayer(id);
            unregisterListener(id, invalidate);
            if (player != null) sendOffline(player, 0);
        }
    }

    private static long nextGeneration(UUID id) { return generations.merge(id, 1L, Long::sum); }

    static void onServerTickEnd(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var server = event.getServer();
        long tick = server.getTickCount();
        if (tick % 20 == 0) SidePanelWireCache.expire(System.nanoTime());
        if (tick % 600 == 0) {
            RemoteGuiAuth.cleanExpired();
            EreAlchemyLock.cleanExpired();
        }
        for (var change : invalidations.drain()) {
            var view = views.get(change.getValue());
            if (view == null || view.cache != change.getKey()) continue;
            var affected = List.copyOf(view.subscribers);
            detachAll(server, view, true);
            for (var id : affected) {
                var player = server.getPlayerList().getPlayer(id);
                if (player != null) startRefresh(player, true);
            }
        }
        for (int i = 0; i < 4 && !deferredOpens.isEmpty(); i++) {
            var it = deferredOpens.entrySet().iterator();
            var e = it.next();
            if (e.getValue() > tick) break;
            var id = e.getKey(); it.remove();
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) {
                if (RSSidePanelFeatureFlag.isEnabled()) startRefresh(player, true); else disabled(player);
            }
        }
        if (players.isEmpty()) return;
        int budget = Math.max(1, RSIntegrationConfig.serverInt(RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS));
        long start = System.nanoTime();
        advanceViews(tick, budget, start + SIDE_PANEL_TICK_BUDGET_NANOS / 2);
        flushPlayers(server, budget, start + SIDE_PANEL_TICK_BUDGET_NANOS);
    }

    private static void advanceViews(long tick, int budget, long deadline) {
        var active = new ArrayList<>(views.values());
        int idle = 0;
        boolean first = true;
        while (budget > 0 && idle < active.size() && (first || System.nanoTime() < deadline)) {
            first = false;
            nextNetwork = Math.floorMod(nextNetwork, active.size());
            var view = active.get(nextNetwork++);
            if (view.lastFloorTick != tick) {
                view.lastFloorTick = tick;
                long floor = view.catalog.sequence();
                boolean loading = false;
                for (var id : view.subscribers) {
                    var sub = players.get(id);
                    if (sub == null) continue;
                    if (sub.hasCursor) floor = Math.min(floor, sub.cursor);
                    loading |= sub.requested || sub.snapshot != null;
                }
                view.catalog.discardThrough(floor);
                if (!loading) view.releasePages();
            }
            int used;
            try { used = view.advance(Math.min(budget, 32), deadline); }
            catch (RuntimeException | LinkageError error) {
                RsiCore.LOGGER.warn("[RSI] Side-panel catalog changed while reading; rebinding", error);
                view.needsReload = true;
                used = 1;
            }
            if (view.needsReload) invalidations.offer(view.cache, view.network);
            idle = used > 0 ? 0 : idle + 1;
            budget -= used;
        }
    }

    private static void flushPlayers(MinecraftServer server, int budget, long deadline) {
        var active = new ArrayList<>(players.values());
        var wire = new WireBudget();
        int start = Math.floorMod(nextPlayer, Math.max(1, active.size()));
        for (int i = 0; i < active.size() && budget > 0 && (i == 0 || System.nanoTime() < deadline); i++) {
            int index = (start + i) % active.size();
            var sub = active.get(index);
            nextPlayer = (index + 1) % active.size();
            if (players.get(sub.id) != sub) continue;
            var player = server.getPlayerList().getPlayer(sub.id);
            if (player == null || player.isRemoved() || player.hasDisconnected()) {
                unregisterListener(sub.id, false);
                continue;
            }
            if (!sub.view.ready || sub.view.needsReload) continue;
            if (sub.warned == sub.view.oversized.size() && !sub.requested && sub.snapshot == null && sub.cursor == sub.view.catalog.sequence()) continue;
            try {
                if (RSIntegrationNetwork.resolveSidePanelAccess(player) != sub.view.network
                        || !canView(player, sub.view.network) || sub.view.network.getItemStorageCache() != sub.view.cache) {
                    unavailable(player);
                    continue;
                }
                int sent = sub.flush(player, budget, wire);
                // 本轮额度不足以发送整片，下个 tick 从该玩家开始。
                if (sent < 0) { nextPlayer = index; break; }
                budget -= sent;
            } catch (RuntimeException | LinkageError error) {
                RsiCore.LOGGER.warn("[RSI] Side-panel subscriber became unavailable", error);
                unavailable(player);
            }
        }
    }

    static boolean hasPendingWork() {
        for (var view : views.values()) if (view.outstanding()) return true;
        for (var sub : players.values())
            if (sub.requested || sub.snapshot != null || sub.cursor != sub.view.catalog.sequence()) return true;
        return false;
    }

    // 仅供基准确定性排空；正式 tick 始终走全局预算。
    static void fanOutNetworkDeltas() {
        for (var view : views.values())
            while (view.outstanding() && !view.needsReload && view.catalog.remaining() > 0)
                view.advance(512, Long.MAX_VALUE);
    }

    static void sendChunk(ServerPlayer player, RSSidePanelSyncPacket packet) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
    }

    static void sendMachineState(ServerPlayer player) { MachineNetworkHandler.sendCurrentState(player, false); }

    public static void sendDeltaImmediate(ServerPlayer player, UUID id, ItemStack stack,
                                          long time, boolean craft) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        var sub = players.get(player.getUUID());
        if (sub != null && (sub.payload != null || stack != null && !stack.isEmpty())) {
            // 大行正在发时不能插队发表旧序列的归零；转为有序恢复。
            sub.view.changes.markInCache(id);
            sub.requested = true;
        } else RSSidePanelDeltaPacket.send(player, id, stack, time, craft);
    }

    public static boolean hasListener(UUID id) { return players.containsKey(id); }
    public static void unregisterListener(UUID id) { unregisterListener(id, true); }

    public static void unregisterListener(UUID id, boolean invalidate) {
        deferredOpens.remove(id);
        RSIntegrationNetwork.forgetActiveSidePanelNetwork(id);
        var old = players.remove(id);
        if (old != null) {
            old.releaseTransfer();
            old.view.subscribers.remove(id);
            if (old.view.subscribers.isEmpty()) {
                views.remove(old.view.network, old.view);
                old.view.close();
                if (views.isEmpty()) SidePanelWireCache.clear();
            }
        }
        if (invalidate) RSIntegrationNetwork.invalidateNetworkResolution(id);
    }

    public static void onSidePanelConfigReload() {
        if (RSSidePanelFeatureFlag.isEnabled()) return;
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            for (var id : List.copyOf(players.keySet())) unregisterListener(id, false);
        } else server.execute(() -> {
            if (!RSSidePanelFeatureFlag.isEnabled())
                for (var view : List.copyOf(views.values())) detachAll(server, view, false);
        });
    }

    public static void clearServerState() {
        for (var sub : players.values()) sub.releaseTransfer();
        for (var view : views.values()) view.close();
        views.clear();
        SidePanelWireCache.clear();
        players.clear();
        generations.clear();
        deferredOpens.clear();
        invalidations.clear();
        nextPlayer = nextNetwork = 0;
        RSIntegrationNetwork.clearNetworkResolutionCache();
        CraftCancelPacket.clearServerState();
        CraftStatusRequestPacket.clearServerState();
        MonitorMaterialsRequest.clearAll();
    }

    @SubscribeEvent
    public static void onPlayerLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer sp) {
            UUID pid = sp.getUUID();
            unregisterListener(pid);
            generations.remove(pid);
            RemoteGuiAuth.onPlayerLogout(pid);
            PreviewRateLimiter.onPlayerLogout(pid);
            SidePanelRequestRateLimiter.onPlayerLogout(pid);
            CraftCancelPacket.onPlayerLogout(pid);
            CraftStatusRequestPacket.onPlayerLogout(pid);
            MonitorMaterialsRequest.clear(pid);
            CraftRequestCoordinator.onPlayerLogout(pid);
        }
    }

    @SubscribeEvent
    public static void onContainerClose(PlayerContainerEvent.Close event) {
        if (event.getEntity() instanceof ServerPlayer sp)
            RemoteGuiAuth.deauthorize(sp.getUUID(), event.getContainer());
    }

    private static final class WireBudget {
        int remaining = 512 * 1024;
        boolean take(int payload) {
            int upper = 2048 + payload;
            if (upper > remaining) return false;
            remaining -= upper;
            return true;
        }
    }

    private static final class Subscription {
        final UUID id;
        final SidePanelNetworkView view;
        long cursor;
        boolean hasCursor;
        boolean requested = true;
        SidePanelCatalog.Snapshot<RSSidePanelDeltaPacket.Entry> snapshot;
        long generation;
        int chunk;
        int width, warned;
        SidePanelBytePages plan;
        SidePanelTransferPool.Payload payload;
        int offset;
        long transfer;
        String name;

        Subscription(UUID id, SidePanelNetworkView view) { this.id = id; this.view = view; }

        void releaseTransfer() {
            if (payload != null) { payload.release(); payload = null; }
            offset = 0;
        }

        int emitFragment(ServerPlayer player, RSSidePanelDeltaPacket.Entry row, WireBudget wire, boolean baseline) {
            int n = Math.min(RSSidePanelFragmentPacket.PART, row.wireSize() - offset);
            if (wire.remaining < 2048 + n) return -1;
            if (payload == null) {
                payload = SidePanelTransferPool.acquire(row);
                if (payload == null) return 0; // 继续服务其它读者，不能堵住池内正在释放容量的传输。
                transfer++;
            }
            wire.take(n);
            int len = payload.bytes.length;
            var packet = new RSSidePanelFragmentPacket(baseline, generation, transfer,
                    baseline ? chunk : 0, baseline ? plan.count() : 1,
                    baseline ? snapshot.rows().size() : 0, baseline ? name : "",
                    len, offset, payload.bytes, offset);
            RSSidePanelFragmentPacket.send(player, packet);
            offset += packet.length();
            if (offset == len) {
                releaseTransfer();
                if (baseline) finishChunk(player); else cursor++;
            }
            return 1;
        }

        void finishChunk(ServerPlayer player) {
            if (++chunk == plan.count()) {
                snapshot = null; plan = null;
                sendMachineState(player);
            }
        }

        int flush(ServerPlayer player, int budget, WireBudget wire) {
            if (warned != view.oversized.size()) {
                warned = view.oversized.size();
                if (warned > 0) RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.STORAGE,
                        "rsi.sidepanel.oversized_rows", warned);
            }
            if (payload != null && snapshot == null)
                return emitFragment(player, payload.row, wire, false);

            if (!view.catalog.canReplay(cursor) && snapshot == null) requested = true;
            int configured = Math.max(1, RSIntegrationConfig.serverInt(RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS));
            if (snapshot != null && width > configured) { releaseTransfer(); snapshot = null; plan = null; requested = true; }
            if (snapshot == null && requested) {
                snapshot = view.catalog.snapshot();
                cursor = snapshot.sequence();
                hasCursor = true;
                requested = false;
                generation = nextGeneration(id);
                chunk = 0;
                width = Math.min(RSSidePanelSyncPacket.CHUNK_SIZE, configured);
                name = view.networkName();
                plan = view.plan(snapshot, width);
            }
            if (snapshot != null) {
                if (!plan.ready()) return plan.advance(Math.min(64, budget));
                int from = plan.from(chunk), n = plan.end(chunk) - from;
                if (n > budget) return -1;
                int bytes = 0;
                for (var row : snapshot.rows().subList(from, from + n)) bytes += row.wireSize();
                if (n == 1 && bytes > SidePanelWireLimits.PAGE_BYTES)
                    return emitFragment(player, snapshot.rows().get(from), wire, true);
                if (!wire.take(bytes)) return -1;
                sendChunk(player, view.page(snapshot, chunk, plan, name, generation));
                finishChunk(player);
                return Math.max(1, n);
            }
            var batch = new ArrayList<RSSidePanelDeltaPacket.Entry>();
            view.catalog.read(cursor, Math.min(budget, RSSidePanelDeltaPacket.MAX_ENTRIES), batch::add);
            int bytes = 0, take = 0;
            for (var row : batch) {
                int n = row.wireSize();
                if (n > SidePanelWireLimits.PAGE_BYTES && take == 0)
                    return emitFragment(player, row, wire, false);
                if (bytes + n > SidePanelWireLimits.PAGE_BYTES) break;
                bytes += n; take++;
            }
            if (take > 0) {
                if (!wire.take(bytes)) return -1;
                RSSidePanelDeltaPacket.sendBatch(player, batch.subList(0, take));
                cursor += take;
            }
            return take;
        }
    }
}
