package com.huanghuang.rsintegration.feature.sidepanel.client;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelOperationResultPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelSyncPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelRequestPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.SidePanelDeltaBuffer;
import com.huanghuang.rsintegration.feature.sidepanel.model.PanelStack;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.world.item.ItemStack;

import java.util.*;

/** 侧栏全量同步与增量包处理。 */
public final class SyncHandler {

    private static final Logger LOGGER = LogManager.getLogger("RS Integration");
    private SyncHandler() {}

    // ── 分片同步累积器 ─────────────────────────
    private static final Map<Integer, RSSidePanelSyncPacket> chunkAccum = new HashMap<>();
    private static int expectedChunks = 0;
    private static long lastChunkTime = 0;
    private static final long CHUNK_EXPIRY_MS = 5_000;
    private static long appliedGeneration = -1L;
    private static long assemblingGeneration = -1L;
    private static final int MAX_BUFFERED_DELTA_SLOTS = 1024;
    private static final SidePanelDeltaBuffer assemblingDeltas = new SidePanelDeltaBuffer();

    public static void onSyncReceived(RSSidePanelSyncPacket packet) {
        if (packet.generation > 0 && packet.generation < Math.max(appliedGeneration, assemblingGeneration)) return;
        if (packet.isChunked()) {
            handleChunked(packet);
            return;
        }
        clearAssembly();
        applySync(packet.ids, packet.items, packet.timestamps, packet.craftableFlags,
                packet.totalSlotCount, packet.networkAvailable, packet.networkName);
        if (packet.generation > 0) appliedGeneration = packet.generation;
    }

    /** 客户端登出时清空分片同步累积器，避免上一个服务器的残留分片影响下一次连接。 */
    public static void clearOnLogout() {
        clearAssembly();
        appliedGeneration = -1L;
    }

    private static void clearAssembly() {
        chunkAccum.clear();
        expectedChunks = 0;
        assemblingGeneration = -1L;
        lastChunkTime = 0;
        assemblingDeltas.clear();
    }

    private static void handleChunked(RSSidePanelSyncPacket packet) {
        long now = System.currentTimeMillis();
        // 后续分片到达时保持正在拼装的代际；只有拼装过期或新的分片 0 才重新开始。
        if (lastChunkTime > 0 && now - lastChunkTime > CHUNK_EXPIRY_MS) {
            chunkAccum.clear();
            expectedChunks = 0;
            assemblingGeneration = -1L;
            assemblingDeltas.clear();
        }
        lastChunkTime = now;

        if (packet.chunkIndex < 0 || packet.chunkIndex >= packet.totalChunks) return;
        if (assemblingGeneration != packet.generation || expectedChunks == 0) {
            if (packet.generation > 0 && packet.generation < appliedGeneration) return;
            chunkAccum.clear();
            assemblingDeltas.clear();
            expectedChunks = packet.totalChunks;
            assemblingGeneration = packet.generation;
        }
        if (packet.generation != assemblingGeneration) return;
        if (packet.totalChunks != expectedChunks) return;

        chunkAccum.put(packet.chunkIndex, packet);
        LOGGER.trace("[RSI] Chunk {}/{} received", packet.chunkIndex + 1, expectedChunks);

        if (chunkAccum.size() == expectedChunks) {
            List<UUID> allIds = new ArrayList<>();
            List<ItemStack> allItems = new ArrayList<>();
            List<Long> allTimestamps = new ArrayList<>();
            List<Boolean> allFlags = new ArrayList<>();
            for (int i = 0; i < expectedChunks; i++) {
                RSSidePanelSyncPacket chunk = chunkAccum.get(i);
                if (chunk == null) return;
                allIds.addAll(chunk.ids);
                allItems.addAll(chunk.items);
                allTimestamps.addAll(chunk.timestamps);
                allFlags.addAll(chunk.craftableFlags);
            }

            LOGGER.debug("[RSI] All {} chunks received — applying merged sync ({} items)",
                    expectedChunks, allItems.size());

            applySync(allIds, allItems, allTimestamps, allFlags,
                    chunkAccum.get(0).totalSlotCount,
                    chunkAccum.get(0).networkAvailable,
                    chunkAccum.get(0).networkName);
            for (RSSidePanelDeltaPacket.Entry delta : assemblingDeltas.drain()) applyDelta(delta);
            boolean refreshAfterOverflow = assemblingDeltas.takeOverflowed();
            if (assemblingGeneration > 0) appliedGeneration = assemblingGeneration;

            clearAssembly();
            if (refreshAfterOverflow) RSSidePanelRequestPacket.sendRequestSync();
        }
    }

    private static void applySync(List<UUID> ids, List<ItemStack> items,
                                  List<Long> timestamps, List<Boolean> flags,
                                  int totalSlotCount, boolean networkAvailable,
                                  String networkName) {
        List<PanelStack> newPanels = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            ItemStack s = items.get(i);
            if (s.isEmpty()) continue;
            UUID id = i < ids.size() ? ids.get(i) : UUID.randomUUID();
            long ts = i < timestamps.size() ? timestamps.get(i) : 0L;
            boolean cf = i < flags.size() ? flags.get(i) : false;
            newPanels.add(new PanelStack(id, s, ts, cf));
        }

        SidePanelState.dataModel.fullSync(newPanels, totalSlotCount, networkAvailable, networkName);
        SidePanelState.clampScroll();

    }

    public static void onDeltaReceived(RSSidePanelDeltaPacket.Entry entry) {
        if (expectedChunks > 0) {
            assemblingDeltas.offer(entry, MAX_BUFFERED_DELTA_SLOTS);
        } else {
            applyDelta(entry);
        }
    }

    private static void applyDelta(RSSidePanelDeltaPacket.Entry entry) {
        SidePanelState.dataModel.applyDelta(entry.stackId, entry.stack, entry.timestamp, entry.craftable,
                RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.get(), System.currentTimeMillis());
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

