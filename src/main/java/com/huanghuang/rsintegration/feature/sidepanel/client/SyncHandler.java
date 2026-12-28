package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFragmentPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.feature.sidepanel.SidePanelDeltaBuffer;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 客户端主线程：一代快照完整到达后一次发布，其间的权威增量随后重放。 */
public final class SyncHandler {
    private static final Logger LOGGER = LogManager.getLogger("RS Integration");
    private static final long CHUNK_EXPIRY_MS = 10_000;
    private static final int PREVIEW_LIMIT = 36;
    // 只限制拼装期间的额外增量缓冲，不限制目录大小。
    private static final int MAX_BUFFERED_DELTA_SLOTS = 1024;
    private static final SidePanelDeltaBuffer assemblingDeltas = new SidePanelDeltaBuffer();
    private static boolean open;
    private static boolean waitingForFirst;
    private static int pendingCloseAcks;
    private static long cachedGeneration;
    private static long closedAt;
    private static long retiredGeneration = -1;
    private static Snapshot assembly;
    private static long pendingDeltaGeneration = -1;
    private static long shelfGeneration = -1;
    private static List<PanelStack> shelf = List.of();
    // 最多八行；迟到的较早回执不能把同一行的绝对数量改回去。
    private static final Map<UUID, Long> shelfReceipts = new HashMap<>();
    // 大行的第一片已到，但尚不足以解码第一张逻辑页。
    private static long fragmentSnapshotGeneration = -1;
    private static boolean recovering;
    private static long lastProgressTime;

    private SyncHandler() {}

    /** 正常有序连接上 pending 始终为空，不保留已经解码入表的包。 */
    private static final class Snapshot {
        int chunks;
        final int total;
        final String name;
        final long generation;
        final Map<Integer, List<PanelStack>> pending = new HashMap<>();
        List<PanelStack> preview = List.of();
        final LinkedHashMap<UUID, PanelStack> entries = new LinkedHashMap<>();
        int next;

        Snapshot(RSSidePanelSyncPacket first) {
            chunks = first.totalChunks;
            total = first.totalSlotCount;
            name = first.networkName;
            generation = first.generation;
        }

        boolean add(RSSidePanelSyncPacket packet, boolean allowPreview) {
            int index = packet.chunkIndex;
            if (index < next || pending.containsKey(index)) return false;
            // 有序时直接入表，乱序时只保存已解码的行，不再保留另一份 ItemStack。
            List<PanelStack> later = index == next ? null : new ArrayList<>(packet.items.size());
            List<PanelStack> firstRows = packet.quickFirst || allowPreview && preview.isEmpty()
                    ? new ArrayList<>(Math.min(PREVIEW_LIMIT, packet.items.size())) : null;
            for (int i = 0; i < packet.items.size(); i++) {
                var stack = packet.items.get(i);
                if (stack.isEmpty()) continue;
                UUID id = packet.ids.get(i);
                var row = new PanelStack(id, stack, packet.timestamps.get(i), packet.craftableFlags.get(i));
                if (later == null) entries.put(id, row);
                else later.add(row);
                if (firstRows != null && firstRows.size() < (packet.quickFirst ? RSSidePanelSyncPacket.SHELF_ROWS : PREVIEW_LIMIT)) firstRows.add(row);
            }
            if (firstRows != null && !firstRows.isEmpty()) preview = Collections.unmodifiableList(firstRows);
            if (later != null) {
                pending.put(index, later);
            } else {
                next++;
                while ((later = pending.remove(next)) != null) {
                    for (var row : later) entries.put(row.getId(), row);
                    next++;
                }
            }
            return true;
        }
    }

    /** 仅供渲染。不能用于搜索、滚动或库存操作，完整代际发布后立即废弃。 */
    public static List<PanelStack> previewRows() {
        if (SidePanelState.dataModel.networkAvailable()) return List.of();
        return !shelf.isEmpty() ? shelf : assembly != null ? assembly.preview : List.of();
    }

    public static long shelfGeneration() {
        return open && pendingCloseAcks == 0 && !recovering && !shelf.isEmpty() ? shelfGeneration : 0;
    }

    public static int receivedSnapshotChunks() {
        return assembly == null ? 0 : assembly.next + assembly.pending.size();
    }

    public static int expectedSnapshotChunks() {
        return assembly == null ? 0 : assembly.chunks;
    }

    /** 仅完整提交的当前目录才可用于发起库存操作。 */
    public static long appliedGeneration() {
        return open && pendingCloseAcks == 0 && assembly == null && fragmentSnapshotGeneration < 0 && !recovering
                && pendingDeltaGeneration < 0 && shelfGeneration < 0 && SidePanelState.dataModel.networkAvailable() ? Math.max(0, retiredGeneration) : 0;
    }

    public static boolean waitingForFirstSnapshot() {
        return open && (waitingForFirst || recovering || fragmentSnapshotGeneration > 0);
    }

    static boolean isOpen() { return open; }

    /** 当前会话是唯一的开关状态，避免界面与网络各自维护一份。 */
    static void setViewActive(boolean active) {
        if (active == open) return;
        if (active) {
            openView();
            if (cachedGeneration > 0) RSSidePanelRequestPacket.sendResume(cachedGeneration);
            else RSSidePanelRequestPacket.sendRequestSync();
        } else {
            closeView();
            RSSidePanelRequestPacket.sendCloseRequest();
        }
    }

    public static void openView() {
        if (open) return;
        expireCache(System.nanoTime());
        if (cachedGeneration == 0) SidePanelFragmentInbox.clear();
        open = true;
        waitingForFirst = true;
        lastProgressTime = System.currentTimeMillis();
    }

    public static void closeView() {
        if (!open) return;
        long generation = appliedGeneration();
        open = false;
        pendingCloseAcks++;
        clearAssembly();
        if (generation > 0) {
            cachedGeneration = generation;
            closedAt = System.nanoTime();
            SidePanelState.dataModel.suspend();
            SidePanelState.cancelGridDrag();
        } else {
            SidePanelFragmentInbox.clear();
            clearView();
        }
    }

    static void discardCache() {
        if (cachedGeneration == 0) return;
        SidePanelFragmentInbox.clear();
        clearView();
    }

    static void expireCache(long now) {
        if (!open && cachedGeneration > 0 && now - closedAt >= RSSidePanelSyncPacket.CACHE_NANOS) discardCache();
    }

    public static void clearOnLogout() {
        open = false;
        pendingCloseAcks = 0;
        retiredGeneration = -1;
        if (cachedGeneration > 0) clearView();
        SidePanelFragmentInbox.clear();
        clearAssembly();
    }

    private static void clearView() {
        cachedGeneration = 0;
        SidePanelState.dataModel.clear();
        SidePanelState.display.clear();
        SidePanelState.cancelGridDrag();
    }

    private static void clearAssembly() {
        assembly = null;
        pendingDeltaGeneration = -1;
        shelfGeneration = -1;
        shelf = List.of();
        shelfReceipts.clear();
        fragmentSnapshotGeneration = -1;
        assemblingDeltas.clear();
        recovering = false;
    }

    public static void onSyncReceived(RSSidePanelSyncPacket packet) {
        if (packet.generation <= 0 || packet.generation <= retiredGeneration) return;
        if (!packet.networkAvailable && packet.totalSlotCount == RSSidePanelSyncPacket.CLOSED_SESSION) {
            // 同一可靠连接先关闭再打开：只有对应关闭确认之后的目录属于新视图。
            if (pendingCloseAcks > 0) pendingCloseAcks--;
            // 未发完的大行在新会话中会从首片重新回放。
            SidePanelFragmentInbox.clear();
            retiredGeneration = packet.generation;
            return;
        }
        if (!open || pendingCloseAcks != 0) return;
        if (packet.generation < pendingDeltaGeneration || packet.generation < shelfGeneration || packet.generation < fragmentSnapshotGeneration
                || (assembly != null && packet.generation < assembly.generation)) return;
        if (!packet.networkAvailable) {
            SidePanelFragmentInbox.clear();
            waitingForFirst = false;
            clearAssembly();
            retiredGeneration = packet.generation;
            clearView();
            return;
        }
        if (packet.totalChunks == RSSidePanelSyncPacket.RESUMED) {
            if (recovering) return;
            if (cachedGeneration == 0 || packet.cachedGeneration != cachedGeneration
                    || pendingDeltaGeneration > 0 && pendingDeltaGeneration != packet.generation
                    || SidePanelFragmentInbox.incomplete()
                    || !SidePanelState.dataModel.resume(packet.totalSlotCount, packet.networkName)) {
                requestRecovery(System.currentTimeMillis());
                return;
            }
            cachedGeneration = 0;
            waitingForFirst = false;
            retiredGeneration = packet.generation;
            clearAssembly();
            SidePanelState.clampScroll();
            return;
        }
        if (cachedGeneration > 0) clearView();
        if (packet.totalChunks == RSSidePanelSyncPacket.EARLY_SHELF) {
            if (packet.generation == shelfGeneration || packet.items.isEmpty()
                    || packet.chunkIndex != 0 || packet.items.size() > RSSidePanelSyncPacket.SHELF_ROWS
                    || packet.totalSlotCount != packet.items.size() || !columnsMatch(packet)) return;
            var visible = new ArrayList<PanelStack>(packet.items.size());
            for (int i = 0; i < packet.items.size(); i++) {
                UUID id = packet.ids.get(i);
                if (id == null || packet.items.get(i).isEmpty() || packet.ids.indexOf(id) != i) return;
                visible.add(new PanelStack(id, packet.items.get(i), packet.timestamps.get(i), packet.craftableFlags.get(i)));
            }
            // 可靠连接之外的乱序：同代普通页或物理片先到时，不抹参与拼装的内容。
            if (pendingDeltaGeneration > 0 && pendingDeltaGeneration != packet.generation
                    || assembly != null && assembly.generation != packet.generation
                    || fragmentSnapshotGeneration > 0 && fragmentSnapshotGeneration != packet.generation
                    || shelfGeneration > 0 && shelfGeneration != packet.generation) {
                SidePanelFragmentInbox.clear();
                clearAssembly();
            }
            if (SidePanelState.dataModel.networkAvailable()) clearView();
            shelf = List.copyOf(visible);
            shelfGeneration = packet.generation;
            recovering = false;
            lastProgressTime = System.currentTimeMillis();
            return;
        }
        if (!RSSidePanelSyncPacket.validPage(packet.chunkIndex, packet.totalChunks, packet.totalSlotCount)) {
            if (!recovering) requestRecovery(System.currentTimeMillis());
            return;
        }
        if (assembly == null || packet.generation != assembly.generation) {
            if (packet.generation != fragmentSnapshotGeneration && packet.generation != shelfGeneration
                    && packet.generation != pendingDeltaGeneration) {
                // 新代的普通页也可能先于旧代残留物理分片到达。
                SidePanelFragmentInbox.clear();
                clearAssembly();
            }
            // 首逻辑页与先到的物理片同代，不能擦掉期间已缓存的权威增量。
            assembly = new Snapshot(packet);
            fragmentSnapshotGeneration = -1;
        }
        if (assembly.chunks > 0 && (packet.totalChunks > 0 && packet.totalChunks != assembly.chunks
                || packet.chunkIndex >= assembly.chunks) || packet.totalSlotCount != assembly.total || !columnsMatch(packet)) {
            requestRecovery(System.currentTimeMillis());
            return;
        }
        if (packet.totalChunks > 0) {
            if (assembly.next > packet.totalChunks || assembly.pending.keySet().stream().anyMatch(n -> n >= packet.totalChunks)) {
                requestRecovery(System.currentTimeMillis());
                return;
            }
            assembly.chunks = packet.totalChunks;
        }
        if (!assembly.add(packet, packet.isChunked() && !SidePanelState.dataModel.networkAvailable())) return;
        if (packet.quickFirst) {
            if (SidePanelState.dataModel.networkAvailable()) clearView();
            shelf = assembly.preview;
            shelfGeneration = packet.generation;
            recovering = false;
        }
        lastProgressTime = System.currentTimeMillis();
        if (assembly.chunks == 0 || assembly.next != assembly.chunks) return;

        if (assembly.entries.size() != assembly.total || assemblingDeltas.takeOverflowed()) {
            requestRecovery(lastProgressTime);
            return;
        }
        SidePanelState.dataModel.installSnapshot(assembly.entries, assembly.total, true, assembly.name);
        for (var entry : assemblingDeltas.drain()) {
            if (!applyDelta(entry)) {
                requestRecovery(lastProgressTime);
                return;
            }
        }
        waitingForFirst = false;
        retiredGeneration = assembly.generation;
        clearAssembly();
        SidePanelState.clampScroll();
    }

    private static boolean columnsMatch(RSSidePanelSyncPacket packet) {
        int size = packet.items.size();
        return packet.ids.size() == size && packet.timestamps.size() == size && packet.craftableFlags.size() == size;
    }

    /** 和逻辑页共用同一代际；物理分片拼装本身不持有会话。 */
    public static void onFragmentReceived(RSSidePanelFragmentPacket packet) {
        // 仅在途旧代的大行允许在关闭确认前拼入隐藏缓存，关闭视图本身不接收任何可见分片。
        boolean inFlight = !packet.snapshot && pendingCloseAcks > 0 && acceptsCachedDelta(packet.generation);
        if (!inFlight && !acceptsFragment(packet.generation, packet.snapshot)) return;
        long now = System.currentTimeMillis();
        var result = SidePanelFragmentInbox.accept(packet, now);
        switch (result.state()) {
            case RETRY -> { recoverFragment(now); return; }
            case IGNORED -> { return; }
            case PROGRESS -> { fragmentProgress(packet.generation, packet.snapshot, now); return; }
            case COMPLETE -> fragmentProgress(packet.generation, packet.snapshot, now);
        }
        var row = result.row();
        try {
            if (packet.snapshot) onSyncReceived(new RSSidePanelSyncPacket(List.of(row.stackId), List.of(row.stack),
                    List.of(row.timestamp), List.of(row.craftable), packet.slots, true, packet.name,
                    packet.page, packet.pages, packet.generation, packet.quickFirst));
            else onWireDeltas(packet.generation, List.of(row));
        } catch (RuntimeException invalid) {
            recoverFragment(now);
        }
    }

    public static boolean acceptsFragment(long generation, boolean snapshot) {
        if (!open || pendingCloseAcks != 0 || generation <= 0) return false;
        if (!snapshot && acceptsCachedDelta(generation)) return true;
        if (!snapshot) return !recovering && (generation == appliedGeneration() || generation == shelfGeneration
                || generation == pendingDeltaGeneration || generation == fragmentSnapshotGeneration
                || assembly != null && generation == assembly.generation);
        return generation > retiredGeneration && generation >= pendingDeltaGeneration && generation >= shelfGeneration && generation >= fragmentSnapshotGeneration
                && (assembly == null || generation >= assembly.generation);
    }

    public static void fragmentProgress(long generation, boolean snapshot, long now) {
        if (snapshot && generation != fragmentSnapshotGeneration
                && (assembly == null || generation > assembly.generation)) {
            if (shelfGeneration != generation && pendingDeltaGeneration != generation) clearAssembly();
            if (cachedGeneration > 0) clearView();
            fragmentSnapshotGeneration = generation;
        }
        lastProgressTime = now;
    }

    public static void recoverFragment(long now) {
        if (open && pendingCloseAcks == 0 && !recovering) requestRecovery(now);
        else if (cachedGeneration > 0) clearView();
    }

    /** 无后续分片、超限、计数不完整：不发布错误目录；有界频率重试强制刷新。 */
    public static void checkSnapshotTimeout(long now) {
        if (SidePanelFragmentInbox.expire(now)) recoverFragment(now);
        if (open && pendingCloseAcks == 0 && (assembly != null || recovering || waitingForFirst || shelfGeneration > 0 || fragmentSnapshotGeneration > 0 || pendingDeltaGeneration > 0)
                && now - lastProgressTime >= CHUNK_EXPIRY_MS) {
            requestRecovery(now);
        }
    }

    private static void requestRecovery(long now) {
        if (assembly != null) retiredGeneration = Math.max(retiredGeneration, assembly.generation);
        retiredGeneration = Math.max(retiredGeneration, Math.max(pendingDeltaGeneration, Math.max(fragmentSnapshotGeneration, shelfGeneration)));
        SidePanelFragmentInbox.clear();
        clearAssembly();
        clearView();
        recovering = true;
        lastProgressTime = now;
        RSSidePanelRequestPacket.sendRequestSync();
    }

    private static boolean acceptsCachedDelta(long generation) {
        if (cachedGeneration == 0) return false;
        // 可靠有序连接中，关闭确认前仍可能收到服务端已推进游标的旧代增量。
        if (pendingCloseAcks > 0) return generation == cachedGeneration;
        return open && generation > retiredGeneration
                && (pendingDeltaGeneration < 0 || generation == pendingDeltaGeneration);
    }

    /** 增量可能先于逻辑首页或封尾到达；不同代始终隔离，不改旧快照或快速取物栏。 */
    public static void onWireDeltas(long generation, List<RSSidePanelDeltaPacket.Entry> entries) {
        if (acceptsCachedDelta(generation)) {
            if (pendingCloseAcks == 0) pendingDeltaGeneration = generation;
            lastProgressTime = System.currentTimeMillis();
            for (var row : entries) {
                if (!applyDelta(row)) {
                    if (pendingCloseAcks == 0) requestRecovery(lastProgressTime);
                    else clearView();
                    break;
                }
            }
            return;
        }
        if (!open || pendingCloseAcks != 0 || recovering || generation <= 0
                || generation < retiredGeneration || generation < shelfGeneration
                || generation < fragmentSnapshotGeneration || generation < pendingDeltaGeneration
                || assembly != null && generation < assembly.generation) return;
        if (generation == appliedGeneration()) {
            for (var row : entries) onDeltaReceived(row);
            return;
        }
        if (generation <= retiredGeneration) return;
        if (generation > Math.max(pendingDeltaGeneration, Math.max(shelfGeneration, Math.max(
                fragmentSnapshotGeneration, assembly == null ? -1 : assembly.generation)))) {
            SidePanelFragmentInbox.clear();
            clearAssembly();
        }
        if (pendingDeltaGeneration != generation) lastProgressTime = System.currentTimeMillis();
        pendingDeltaGeneration = generation;
        for (var row : entries) assemblingDeltas.offer(row, MAX_BUFFERED_DELTA_SLOTS);
    }

    public static void onDeltaReceived(RSSidePanelDeltaPacket.Entry entry) {
        if (!open || pendingCloseAcks != 0 || recovering) return;
        if (assembly != null || fragmentSnapshotGeneration > 0) {
            assemblingDeltas.offer(entry, MAX_BUFFERED_DELTA_SLOTS);
        } else if (SidePanelState.dataModel.networkAvailable() && !applyDelta(entry)) {
            requestRecovery(System.currentTimeMillis());
        }
    }

    private static boolean applyDelta(RSSidePanelDeltaPacket.Entry entry) {
        var model = SidePanelState.dataModel;
        long now = System.currentTimeMillis();
        if (entry.quantityOnly()) {
            return model.applyQuantity(entry.stackId, entry.count(), entry.timestamp, entry.craftable, now) != null;
        }
        model.applyDelta(entry.stackId, entry.stack, entry.timestamp, entry.craftable, now);
        return true;
    }

    public static void onOperationResult(RSSidePanelOperationResultPacket packet) {
        long opId = packet.operationId();
        var count = packet.shelfCount();
        if (count != null && shelfGeneration() == count.generation()
                && opId > shelfReceipts.getOrDefault(packet.stackId(), -1L)) {
            for (int i = 0; i < shelf.size(); i++) {
                var row = shelf.get(i);
                if (!row.getId().equals(packet.stackId())) continue;
                var next = new ArrayList<>(shelf);
                next.set(i, row.withQuantity(count.remaining(), row.timestamp, row.craftable));
                shelf = List.copyOf(next);
                shelfReceipts.put(row.getId(), opId);
                break;
            }
        }
        UUID trackedStackId = SidePanelState.dataModel.acknowledge(opId);

        if (!packet.success()) {
            LOGGER.debug("[RSI] Operation {} failed: code={}", opId, packet.errorCode());
            // 在收到权威增量或全量同步前保留预测快照；失败操作通常不会产生存储增量，
            // 此时若直接移除就会丢失回滚依据。
        } else {
            LOGGER.debug("[RSI] Operation {} succeeded: count={}", opId, packet.actualCount());
        }

        UUID packetStackId = packet.stackId();
        if (trackedStackId != null && packetStackId != null
                && !trackedStackId.equals(packetStackId)) {
            LOGGER.warn("[RSI] Operation {} stack mismatch: tracked={}, acknowledged={}",
                    opId, trackedStackId, packetStackId);
        }
    }
}

