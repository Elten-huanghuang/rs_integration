package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.network.NetworkEvent;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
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
    private static final int ENTRIES_PER_TICK = 64;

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
        if (REFRESH_TASKS.containsKey(id)) return true;
        // Opening/refreshing the panel must authenticate again from a current
        // RS context. A retained last-known listener is not a credential and
        // must not resurrect RS after the wireless terminal was discarded.
        INetwork network = RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(player);
        if (network == null) {
            RSSidePanelNetworkHandler.unregisterListener(id);
            RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, false, "");
            return false;
        }
        try {
            // Publish the authenticated RS session before the listener is
            // installed. registerListener may invalidate the short-lived
            // resolver cache while replacing an old storage-cache listener.
            RSIntegrationNetwork.rememberResolvedNetwork(player, network);
            RSSidePanelNetworkHandler.registerListener(player, network);
            // Re-publish after listener replacement for the same reason: the
            // listener lifecycle must never erase the crafting context.
            RSIntegrationNetwork.rememberResolvedNetwork(player, network);
            IStorageCache<ItemStack> cache = network.getItemStorageCache();
            if (cache == null) {
                RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, true, "");
                return false;
            }
            var list = cache.getList();
            if (list == null) {
                RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, true, "");
                return false;
            }
            // Snapshot both the collection and each mutable stack before the
            // refresh is spread across later server ticks.
            var available = list.getStacks();
            int snapshotLimit = SidePanelSyncPolicy.snapshotLimit(
                    RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.get(), available.size());
            List<StackListEntry<ItemStack>> snapshot = new ArrayList<>(snapshotLimit);
            Set<UUID> included = new HashSet<>();
            var priorityTimestamps = RSSidePanelNetworkHandler.snapshotPriorities(id);
            Map<UUID, Long> acknowledgedPriorities = new LinkedHashMap<>();
            for (var priority : priorityTimestamps.entrySet()) {
                if (snapshot.size() >= snapshotLimit) break;
                UUID preferredId = priority.getKey();
                ItemStack current = list.get(preferredId);
                if (current != null && !current.isEmpty()) {
                    snapshot.add(new StackListEntry<>(preferredId, current.copy()));
                    included.add(preferredId);
                }
                acknowledgedPriorities.put(preferredId, priority.getValue());
            }
            for (UUID preferredId : RSSidePanelNetworkHandler.trackedStackIds(id)) {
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
            REFRESH_TASKS.put(id, new RefreshTask(player, network, snapshot.iterator(),
                    available.size(), acknowledgedPriorities));
            return true;
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] SidePanel refresh setup failed", e);
            RSSidePanelNetworkHandler.sendSync(player, Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), 0, true, "");
            return false;
        }
    }

    static void advanceRefreshTasks(MinecraftServer server) {
        for (RefreshTask task : List.copyOf(REFRESH_TASKS.values())) {
            ServerPlayer player = server.getPlayerList().getPlayer(task.playerId);
            if (player == null || REFRESH_TASKS.get(task.playerId) != task) {
                REFRESH_TASKS.remove(task.playerId, task);
                continue;
            }
            if (!task.advance()) REFRESH_TASKS.remove(task.playerId, task);
        }
    }

    static void cancelRefresh(UUID playerId) { REFRESH_TASKS.remove(playerId); }

    static void cancelAllRefreshTasks() { REFRESH_TASKS.clear(); }

    static boolean hasRefresh(UUID playerId) { return REFRESH_TASKS.containsKey(playerId); }

    private static final class RefreshTask {
        final UUID playerId;
        final ServerPlayer player;
        final INetwork network;
        final Iterator<StackListEntry<ItemStack>> entries;
        final List<UUID> ids = new ArrayList<>();
        final List<ItemStack> items = new ArrayList<>();
        final List<Long> timestamps = new ArrayList<>();
        final List<Boolean> craftable = new ArrayList<>();
        int total;
        final Set<String> craftableKeys = new HashSet<>();
        final Map<UUID, Long> priorityTimestamps;
        final String networkName;

        RefreshTask(ServerPlayer player, INetwork network,
                    Iterator<StackListEntry<ItemStack>> entries,
                    int totalSlotCount, Map<UUID, Long> priorityTimestamps) {
            this.player = player; this.playerId = player.getUUID(); this.network = network; this.entries = entries;
            this.total = Math.max(0, totalSlotCount);
            this.priorityTimestamps = Map.copyOf(priorityTimestamps);
            this.networkName = resolveNetworkName(network);
            try {
                var manager = network.getCraftingManager();
                if (manager != null) for (var pattern : manager.getPatterns()) {
                    for (ItemStack output : pattern.getOutputs()) {
                        if (!output.isEmpty()) {
                            var key = ForgeRegistries.ITEMS.getKey(output.getItem());
                            if (key != null) craftableKeys.add(key.toString());
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.debug("[RSI] Craftable snapshot failed", e);
            }
        }

        boolean advance() {
            int processed = 0;
            var tracker = network.getItemStorageTracker();
            while (entries.hasNext() && processed++ < ENTRIES_PER_TICK) {
                StackListEntry<ItemStack> entry = entries.next();
                try {
                    ItemStack stored = entry.getStack();
                    if (stored == null || stored.isEmpty()) continue;
                    UUID id = entry.getId();
                    ids.add(id); items.add(stored.copy());
                    var tracked = tracker != null ? tracker.get(stored) : null;
                    long trackedTime = tracked != null ? tracked.getTime() : 0L;
                    timestamps.add(trackedTime > 0L
                            ? trackedTime
                            : priorityTimestamps.getOrDefault(id, 0L));
                    var itemKey = ForgeRegistries.ITEMS.getKey(stored.getItem());
                    craftable.add(itemKey != null && craftableKeys.contains(itemKey.toString()));
                } catch (RuntimeException ignored) {
                    RsiCore.LOGGER.debug("[RSI] Invalid storage entry during refresh");
                }
            }
            if (entries.hasNext()) return true;
            RSSidePanelNetworkHandler.sendSync(player, ids, items, timestamps, craftable, total, true, networkName);
            if (RSSidePanelNetworkHandler.acknowledgeSnapshotPriorities(
                    playerId, priorityTimestamps)) {
                RSSidePanelNetworkHandler.schedulePriorityRefresh(
                        playerId, player.getServer().getTickCount());
            }
            return false;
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
                // Closing the UI must not invalidate the last validated RS
                // network. Crafting can legitimately continue after the
                // panel is hidden, and BD being installed must not change that.
                RSSidePanelNetworkHandler.unregisterListener(player.getUUID(), false);
                return;
            }
            if (SidePanelRequestRateLimiter.isRateLimited(player.getUUID())) return;
            RSSidePanelNetworkHandler.startRefresh(player, packet.forceFullSync);
        });
        context.setPacketHandled(true);
    }

}
