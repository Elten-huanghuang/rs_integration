package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Iterator;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.Set;
import java.util.HashSet;

public final class RSSidePanelRequestPacket {

    final boolean forceFullSync;
    final boolean isClosing;

    RSSidePanelRequestPacket() {
        this(false, false);
    }

    RSSidePanelRequestPacket(boolean forceFullSync, boolean isClosing) {
        this.forceFullSync = forceFullSync;
        this.isClosing = isClosing;
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeBoolean(forceFullSync);
        buf.writeBoolean(isClosing);
    }

    static RSSidePanelRequestPacket decode(FriendlyByteBuf buf) {
        boolean forceFullSync = buf.readBoolean();
        boolean isClosing = buf.readBoolean();
        return new RSSidePanelRequestPacket(forceFullSync, isClosing);
    }

    private static final Map<UUID, RefreshTask> REFRESH_TASKS = new ConcurrentHashMap<>();
    /** 整服每 tick 允许处理的刷新条目上限，与时间预算共同防止多人同时刷新造成卡顿。 */
    private static final int MAX_REFRESH_ENTRIES_PER_TICK = 512;
    /** 单个任务单次切片上限，确保单个超大数据刷新不会饿死其余玩家。 */
    private static final int MAX_ENTRIES_PER_TASK_SLICE = 256;
    private static int nextRefreshIndex;

    public static void sendRequestSync() {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        com.huanghuang.rsintegration.network.packet.NetworkHandler.CHANNEL.sendToServer(
                new RSSidePanelRequestPacket(true, false));
    }

    public static void sendCloseRequest() {
        if (!RSSidePanelFeatureFlag.isEnabled()) return;
        com.huanghuang.rsintegration.network.packet.NetworkHandler.CHANNEL.sendToServer(
                new RSSidePanelRequestPacket(false, true));
    }

    static boolean refreshOnServerThread(ServerPlayer player, boolean forceFullSync) {
        if (!RSSidePanelFeatureFlag.isEnabled()) return false;
        UUID id = player.getUUID();
        // 打开或刷新面板必须基于当前 RS 上下文重新认证；保留的旧监听器不是凭据，
        // 不应在无线终端已被丢弃后重新激活 RS。
        INetwork network = RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(player);
        if (network == null) {
            cancelRefresh(id);
            RSSidePanelNetworkHandler.unregisterListener(id);
            RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, false, "");
            return false;
        }
        try {
            // 在安装监听器前发布已认证的 RS 会话；替换旧存储缓存监听器时，
            // registerListener 可能使短期解析缓存失效。
            RSIntegrationNetwork.rememberResolvedNetwork(player, network);
            RSSidePanelNetworkHandler.registerListener(player, network);
            // 监听器替换后再次发布，原因相同：监听器生命周期不得清除合成上下文。
            RSIntegrationNetwork.rememberResolvedNetwork(player, network);
            IStorageCache<ItemStack> cache = network.getItemStorageCache();
            if (cache == null || cache.getList() == null) {
                cancelRefresh(id);
                RSSidePanelNetworkHandler.clearPendingDeltas(id);
                RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, true, "");
                return false;
            }
            RefreshTask existing = REFRESH_TASKS.get(id);
            if (existing != null) {
                if (existing.network == network && (!existing.captured || !forceFullSync)) {
                    return true;
                }
                RSSidePanelNetworkHandler.cancelRefreshWindow(id);
                REFRESH_TASKS.remove(id, existing);
            }
            // 延迟至受每 tick 预算控制的 advanceRefreshTasks 时才捕获并拷贝快照，
            // 避免多人同 tick 刷新时同步产生大量 NBT 深拷贝尖刺。
            REFRESH_TASKS.put(id, new RefreshTask(player, network));
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] SidePanel refresh setup failed", e);
            cancelRefresh(id);
            RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, true, "");
            return false;
        }
    }

    static void advanceRefreshTasks(MinecraftServer server) {
        if (REFRESH_TASKS.isEmpty() || server == null || server.getPlayerList() == null) return;
        List<RefreshTask> tasks = new ArrayList<>(REFRESH_TASKS.values());
        if (tasks.isEmpty()) return;
        long deadlineNanos = RSSidePanelNetworkHandler.activePhaseDeadlineNanos(
                RSSidePanelNetworkHandler.REFRESH_TICK_BUDGET_NANOS);
        int budgetEntries = MAX_REFRESH_ENTRIES_PER_TICK;
        int start = Math.floorMod(nextRefreshIndex, tasks.size());
        for (int offset = 0; offset < tasks.size(); offset++) {
            if (offset > 0 && (budgetEntries <= 0 || System.nanoTime() >= deadlineNanos)) break;
            int idx = (start + offset) % tasks.size();
            nextRefreshIndex = (idx + 1) % tasks.size();
            RefreshTask task = tasks.get(idx);
            ServerPlayer player = server.getPlayerList().getPlayer(task.playerId);
            if (player == null || player.isRemoved() || player.hasDisconnected()
                    || REFRESH_TASKS.get(task.playerId) != task) {
                REFRESH_TASKS.remove(task.playerId, task);
                RSSidePanelNetworkHandler.cancelRefreshWindow(task.playerId);
                continue;
            }
            int sliceCap = Math.max(1, Math.min(MAX_ENTRIES_PER_TASK_SLICE, budgetEntries));
            int processed = task.advance(player, sliceCap, deadlineNanos);
            budgetEntries -= processed;
            if (task.done) {
                REFRESH_TASKS.remove(task.playerId, task);
            }
        }
    }

    static void cancelRefresh(UUID playerId) {
        if (playerId == null) return;
        REFRESH_TASKS.remove(playerId);
        RSSidePanelNetworkHandler.cancelRefreshWindow(playerId);
    }

    static void cancelAllRefreshTasks() {
        for (UUID id : List.copyOf(REFRESH_TASKS.keySet())) {
            RSSidePanelNetworkHandler.cancelRefreshWindow(id);
        }
        REFRESH_TASKS.clear();
        nextRefreshIndex = 0;
    }

    static boolean hasRefresh(UUID playerId) { return REFRESH_TASKS.containsKey(playerId); }

    private static final class RefreshTask {
        final UUID playerId;
        final INetwork network;
        boolean captured;
        boolean done;
        long capturedAtSeq;
        Iterator<StackListEntry<ItemStack>> entries;
        final List<UUID> ids = new ArrayList<>();
        final List<ItemStack> items = new ArrayList<>();
        final List<Long> timestamps = new ArrayList<>();
        final List<Boolean> craftable = new ArrayList<>();
        int total;
        Set<ResourceLocation> craftableKeys = Set.of();
        String networkName = "";

        RefreshTask(ServerPlayer player, INetwork network) {
            this.playerId = player.getUUID();
            this.network = network;
        }

        private boolean ensureCaptured(ServerPlayer player) {
            if (captured) return true;
            captured = true;
            try {
                IStorageCache<ItemStack> cache = network.getItemStorageCache();
                var list = cache == null ? null : cache.getList();
                if (list == null) {
                    RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(),
                            Collections.emptyList(), Collections.emptyList(), 0, true, "");
                    done = true;
                    return false;
                }
                var available = list.getStacks();
                int configuredMax = RSIntegrationConfig.serverInt(RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS);
                int snapshotLimit = SidePanelSyncPolicy.snapshotLimit(configuredMax, available.size());
                List<StackListEntry<ItemStack>> snapshot = new ArrayList<>(snapshotLimit);
                Set<UUID> included = new HashSet<>(Math.max(16, snapshotLimit * 2));
                for (UUID preferredId : RSSidePanelNetworkHandler.prepareRefresh(playerId, snapshotLimit)) {
                    if (snapshot.size() >= snapshotLimit) break;
                    if (included.contains(preferredId)) continue;
                    ItemStack current = list.get(preferredId);
                    if (current != null && !current.isEmpty()) {
                        snapshot.add(new StackListEntry<>(preferredId, current.copy()));
                        included.add(preferredId);
                    }
                }
                for (StackListEntry<ItemStack> entry : available) {
                    if (snapshot.size() >= snapshotLimit) break;
                    if (entry == null || !included.add(entry.getId())) continue;
                    ItemStack stack = entry.getStack();
                    if (stack != null && !stack.isEmpty()) {
                        snapshot.add(new StackListEntry<>(entry.getId(), stack.copy()));
                    }
                }
                this.entries = snapshot.iterator();
                this.total = Math.max(0, available.size());
                this.craftableKeys = RSSidePanelNetworkHandler.craftableKeysFor(playerId);
                this.networkName = resolveNetworkName(network);
                // 记下快照捕获瞬间的网络序列号，同时保护在途 ID 直到真正发包后再精准清理旧增量。
                this.capturedAtSeq = RSSidePanelNetworkHandler.beginRefreshWindow(playerId, included);
                return true;
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] SidePanel refresh capture failed", e);
                RSSidePanelNetworkHandler.cancelRefreshWindow(playerId);
                RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(),
                        Collections.emptyList(), Collections.emptyList(), 0, true, "");
                done = true;
                return false;
            }
        }

        int advance(ServerPlayer player, int maxEntries, long deadlineNanos) {
            if (!ensureCaptured(player)) return 1;
            int processed = 0;
            var tracker = network.getItemStorageTracker();
            while (entries.hasNext() && processed < maxEntries) {
                if (processed >= 64 && (processed & 31) == 0 && System.nanoTime() >= deadlineNanos) {
                    break;
                }
                processed++;
                StackListEntry<ItemStack> entry = entries.next();
                try {
                    ItemStack stored = entry.getStack();
                    if (stored == null || stored.isEmpty()) continue;
                    UUID id = entry.getId();
                    ids.add(id);
                    items.add(stored);
                    var tracked = tracker != null ? tracker.get(stored) : null;
                    long trackedTime = tracked != null ? tracked.getTime() : 0L;
                    timestamps.add(trackedTime > 0L ? trackedTime : 0L);
                    var itemKey = ForgeRegistries.ITEMS.getKey(stored.getItem());
                    craftable.add(itemKey != null && craftableKeys.contains(itemKey));
                } catch (RuntimeException ignored) {
                    RsiCore.LOGGER.debug("[RSI] Invalid storage entry during refresh");
                }
            }
            if (entries.hasNext()) return Math.max(1, processed);
            RSSidePanelNetworkHandler.sendSync(player, ids, items, timestamps, craftable, total, true, networkName);
            RSSidePanelNetworkHandler.completeRefreshWindow(playerId, capturedAtSeq);
            done = true;
            return Math.max(1, processed);
        }
    }

    private static String resolveNetworkName(INetwork network) {
        try {
            var level = network.getLevel();
            var pos = network.getPosition();
            if (level != null && pos != null) return level.getBlockState(pos).getBlock().getName().getString();
        } catch (Exception ignored) {}
        return "";
    }

    static void handle(RSSidePanelRequestPacket packet,
                       Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        if (!RSSidePanelFeatureFlag.isEnabled()) {
            context.setPacketHandled(true);
            return;
        }
        ServerPlayer player = context.getSender();
        if (player == null || player instanceof FakePlayer) {
            context.setPacketHandled(true);
            return;
        }
        context.enqueueWork(() -> {
            if (packet.isClosing) {
                // 关闭界面不能使最后一次校验通过的 RS 网络失效；面板隐藏后合成仍可继续，
                // 安装了 BD 也不能改变这一点。
                RSSidePanelNetworkHandler.unregisterListener(player.getUUID(), false);
                return;
            }
            if (SidePanelRequestRateLimiter.isRateLimited(player.getUUID())) return;
            RSSidePanelNetworkHandler.startRefresh(player, packet.forceFullSync);
        });
        context.setPacketHandled(true);
    }

}
