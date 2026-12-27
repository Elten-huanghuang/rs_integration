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
    private static long retiredGeneration = -1;
    private static Snapshot assembly;
    // 大行的第一片已到，但尚不足以解码第一张逻辑页。
    private static long fragmentSnapshotGeneration = -1;
    private static boolean recovering;
    private static long lastProgressTime;

    private SyncHandler() {}

    /** 正常有序连接上 pending 始终为空，不保留已经解码入表的包。 */
    private static final class Snapshot {
        final int chunks;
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
            List<PanelStack> firstRows = allowPreview && preview.isEmpty()
                    ? new ArrayList<>(Math.min(PREVIEW_LIMIT, packet.items.size())) : null;
            for (int i = 0; i < packet.items.size(); i++) {
                var stack = packet.items.get(i);
                if (stack.isEmpty()) continue;
                UUID id = packet.ids.get(i);
                var row = new PanelStack(id, stack, packet.timestamps.get(i), packet.craftableFlags.get(i));
                if (later == null) entries.put(id, row);
                else later.add(row);
                if (firstRows != null && firstRows.size() < PREVIEW_LIMIT) firstRows.add(row);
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
        return assembly != null && !SidePanelState.dataModel.networkAvailable() ? assembly.preview : List.of();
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
                && SidePanelState.dataModel.networkAvailable() ? Math.max(0, retiredGeneration) : 0;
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
            RSSidePanelRequestPacket.sendRequestSync();
        } else {
            closeView();
            RSSidePanelRequestPacket.sendCloseRequest();
        }
    }

    public static void openView() {
        if (open) return;
        SidePanelFragmentInbox.clear();
        open = true;
        waitingForFirst = true;
        lastProgressTime = System.currentTimeMillis();
    }

    public static void closeView() {
        if (!open) return;
        open = false;
        pendingCloseAcks++;
        SidePanelFragmentInbox.clear();
        clearAssembly();
        clearView();
    }

    public static void clearOnLogout() {
        open = false;
        pendingCloseAcks = 0;
        retiredGeneration = -1;
        SidePanelFragmentInbox.clear();
        clearAssembly();
    }

    private static void clearView() {
        SidePanelState.dataModel.clear();
        SidePanelState.display.clear();
        SidePanelState.cancelGridDrag();
    }

    private static void clearAssembly() {
        assembly = null;
        fragmentSnapshotGeneration = -1;
        assemblingDeltas.clear();
        recovering = false;
    }

    public static void onSyncReceived(RSSidePanelSyncPacket packet) {
        if (packet.generation <= 0 || packet.generation <= retiredGeneration) return;
        if (!packet.networkAvailable && packet.totalSlotCount == RSSidePanelSyncPacket.CLOSED_SESSION) {
            // 同一可靠连接先关闭再打开：只有对应关闭确认之后的目录属于新视图。
            if (pendingCloseAcks > 0) pendingCloseAcks--;
            retiredGeneration = packet.generation;
            return;
        }
        if (!open || pendingCloseAcks != 0) return;
        if (packet.generation < fragmentSnapshotGeneration
                || (assembly != null && packet.generation < assembly.generation)) return;
        if (!packet.networkAvailable) {
            SidePanelFragmentInbox.clear();
            waitingForFirst = false;
            clearAssembly();
            retiredGeneration = packet.generation;
            clearView();
            return;
        }
        if (packet.totalChunks < 1 || packet.chunkIndex < 0 || packet.chunkIndex >= packet.totalChunks) return;
        if (assembly == null || packet.generation != assembly.generation) {
            if (packet.generation != fragmentSnapshotGeneration) {
                // 新代的普通页也可能先于旧代残留物理分片到达。
                SidePanelFragmentInbox.clear();
                clearAssembly();
            }
            // 首逻辑页与先到的物理片同代，不能擦掉期间已缓存的权威增量。
            assembly = new Snapshot(packet);
            fragmentSnapshotGeneration = -1;
        }
        if (packet.totalChunks != assembly.chunks || packet.totalSlotCount != assembly.total
                || packet.ids.size() != packet.items.size() || packet.timestamps.size() != packet.items.size()
                || packet.craftableFlags.size() != packet.items.size()) {
            requestRecovery(System.currentTimeMillis());
            return;
        }
        if (!assembly.add(packet, packet.isChunked() && !SidePanelState.dataModel.networkAvailable())) return;
        lastProgressTime = System.currentTimeMillis();
        if (assembly.next != assembly.chunks) return;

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

    /** 和逻辑页共用同一代际；物理分片拼装本身不持有会话。 */
    public static void onFragmentReceived(RSSidePanelFragmentPacket packet) {
        if (!acceptsFragment(packet.generation, packet.snapshot)) return;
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
                    packet.page, packet.pages, packet.generation));
            else onDeltaReceived(row);
        } catch (RuntimeException invalid) {
            recoverFragment(now);
        }
    }

    public static boolean acceptsFragment(long generation, boolean snapshot) {
        if (!open || pendingCloseAcks != 0 || generation <= 0) return false;
        if (!snapshot) return !recovering && generation == appliedGeneration();
        return generation > retiredGeneration && generation >= fragmentSnapshotGeneration
                && (assembly == null || generation >= assembly.generation);
    }

    public static void fragmentProgress(long generation, boolean snapshot, long now) {
        if (snapshot && generation != fragmentSnapshotGeneration
                && (assembly == null || generation > assembly.generation)) {
            clearAssembly();
            fragmentSnapshotGeneration = generation;
        }
        lastProgressTime = now;
    }

    public static void recoverFragment(long now) {
        if (open && pendingCloseAcks == 0 && !recovering) requestRecovery(now);
    }

    /** 无后续分片、超限、计数不完整：不发布错误目录；有界频率重试强制刷新。 */
    public static void checkSnapshotTimeout(long now) {
        if (SidePanelFragmentInbox.expire(now)) recoverFragment(now);
        if (open && pendingCloseAcks == 0 && (assembly != null || recovering || waitingForFirst || fragmentSnapshotGeneration > 0)
                && now - lastProgressTime >= CHUNK_EXPIRY_MS) {
            requestRecovery(now);
        }
    }

    private static void requestRecovery(long now) {
        if (assembly != null) retiredGeneration = Math.max(retiredGeneration, assembly.generation);
        retiredGeneration = Math.max(retiredGeneration, fragmentSnapshotGeneration);
        SidePanelFragmentInbox.clear();
        clearAssembly();
        clearView();
        recovering = true;
        lastProgressTime = now;
        RSSidePanelRequestPacket.sendRequestSync();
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

