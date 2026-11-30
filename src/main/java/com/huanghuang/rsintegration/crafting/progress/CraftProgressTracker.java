package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.batch.BatchCraftNetworkHandler;
import com.huanghuang.rsintegration.crafting.batch.CraftProgressDeltaPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStatusRequestPacket;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 客户端合成进度按序列去重，已结束的实时条目在五秒后过期。 */
@OnlyIn(Dist.CLIENT)
public final class CraftProgressTracker {

    private static final Map<UUID, CraftProgressSnapshot> ACTIVE = new LinkedHashMap<>();
    private static final Map<UUID, ItemStack> TARGETS = new LinkedHashMap<>();
    private static final Map<UUID, StorageReference> NETWORKS = new LinkedHashMap<>();
    private static final Map<UUID, Long> TERMINAL_SINCE = new LinkedHashMap<>();
    private static final Map<UUID, Long> LAST_UPDATED = new LinkedHashMap<>();
    private static final CraftFailureHistory FAILURES = new CraftFailureHistory();
    private static final Map<UUID, Boolean> GRAPH_MODES = new LinkedHashMap<>();
    private static long sessionGeneration;
    private static final long TERMINAL_TIMEOUT_MS = 5_000;
    private static final long STALE_STATUS_MS = 5_000;
    private static long nextStatusRequest;
    private static boolean statusSyncPending;
    private static boolean visible = true;

    private CraftProgressTracker() {}

    public static void onStarted(CraftStartedPacket packet) {
        if (FAILURES.seen(packet.craftId())) return;
        GRAPH_MODES.putIfAbsent(packet.craftId(), packet.graphMode());
        ACTIVE.putIfAbsent(packet.craftId(),
                new CraftProgressSnapshot(packet.craftId(), 0,
                        CraftProgressSnapshot.Result.RUNNING, CraftProgressSnapshot.Reason.NONE,
                        0, packet.totalNodes(), 0, null, List.of(), packet.outputProgress()));
        TARGETS.put(packet.craftId(), packet.target());
        if (packet.network() != null) NETWORKS.put(packet.craftId(), packet.network());
        LAST_UPDATED.putIfAbsent(packet.craftId(), Util.getMillis());
    }

    public static boolean onProgress(CraftProgressSnapshot snapshot) {
        if (FAILURES.seen(snapshot.craftId())) return false;
        CraftProgressSnapshot existing = ACTIVE.get(snapshot.craftId());
        if (existing != null && (existing.isTerminal()
                || snapshot.sequence() <= existing.sequence() && !snapshot.isTerminal())) return false;
        ACTIVE.put(snapshot.craftId(), snapshot);
        long now = Util.getMillis();
        LAST_UPDATED.put(snapshot.craftId(), now);
        if (snapshot.isTerminal()) {
            TERMINAL_SINCE.putIfAbsent(snapshot.craftId(), now);
            if (snapshot.result() == CraftProgressSnapshot.Result.FAILED) {
                ItemStack target = target(snapshot.craftId());
                return FAILURES.record(snapshot, target,
                        CraftFailureContext.capture(snapshot, target, GRAPH_MODES.get(snapshot.craftId())),
                        NETWORKS.get(snapshot.craftId()));
            }
        }
        return false;
    }

    public static boolean onDelta(CraftProgressDeltaPacket delta) {
        if (FAILURES.seen(delta.craftId())) return false;
        CraftProgressSnapshot existing = ACTIVE.get(delta.craftId());
        if (existing != null && (existing.isTerminal() || delta.sequence() <= existing.sequence())) return false;
        if (existing == null || existing.sequence() != delta.baseSequence()) {
            requestStatusSync();
            return false;
        }
        Map<Integer, CraftProgressSnapshot.NodeProgress> nodes = new LinkedHashMap<>();
        for (CraftProgressSnapshot.NodeProgress node : existing.nodes()) nodes.put(node.nodeId(), node);
        for (CraftProgressSnapshot.NodeProgress node : delta.changedNodes()) nodes.put(node.nodeId(), node);
        return onProgress(new CraftProgressSnapshot(delta.craftId(), delta.sequence(), delta.result(),
                delta.reason(), delta.completedNodes(), delta.totalNodes(), delta.runningNodes(),
                delta.technicalDetail(), List.copyOf(nodes.values()), delta.outputProgress(), delta.timing()));
    }

    public static void requestStatusSync() {
        statusSyncPending = true;
    }

    static void tickStatusSync() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getConnection() == null) return;
        expireTerminal();
        tickStatusSync(Util.getMillis(),
                () -> BatchCraftNetworkHandler.CHANNEL.sendToServer(new CraftStatusRequestPacket()));
    }

    /** 界面、重连和丢失增量均走同一处全量同步，避免和服务端的玩家限流互相挤占。 */
    static void tickStatusSync(long now, Runnable send) {
        if (now < nextStatusRequest) return;
        if (!statusSyncPending && ACTIVE.values().stream().noneMatch(snapshot -> !snapshot.isTerminal()
                && now - LAST_UPDATED.getOrDefault(snapshot.craftId(), now) >= STALE_STATUS_MS)) return;
        send.run();
        statusSyncPending = false;
        nextStatusRequest = now + STALE_STATUS_MS;
    }

    private static void expireTerminal() {
        long now = Util.getMillis();
        TERMINAL_SINCE.entrySet().removeIf(entry -> {
            if (now - entry.getValue() > TERMINAL_TIMEOUT_MS) {
                ACTIVE.remove(entry.getKey());
                TARGETS.remove(entry.getKey());
                NETWORKS.remove(entry.getKey());
                GRAPH_MODES.remove(entry.getKey());
                LAST_UPDATED.remove(entry.getKey());
                return true;
            }
            return false;
        });
    }

    @Nullable
    public static CraftProgressSnapshot get(UUID craftId) {
        return ACTIVE.get(craftId);
    }

    @Nullable
    public static CraftProgressSnapshot first() {
        expireTerminal();
        return ACTIVE.values().stream().findFirst().orElse(null);
    }

    public static ItemStack target(UUID craftId) {
        ItemStack target = TARGETS.get(craftId);
        return target == null ? FAILURES.target(craftId) : target.copy();
    }

    @Nullable public static StorageReference network(UUID craftId) {
        var network = NETWORKS.get(craftId);
        var failure = network == null ? FAILURES.get(craftId) : null;
        return failure == null ? network : failure.network();
    }

    public static Collection<CraftProgressSnapshot> taskSnapshots() {
        expireTerminal();
        Map<UUID, CraftProgressSnapshot> tasks = new LinkedHashMap<>(ACTIVE);
        for (var failure : FAILURES.snapshots()) tasks.putIfAbsent(failure.craftId(), failure);
        return List.copyOf(tasks.values());
    }

    public static void dismissFailure(UUID craftId) {
        CraftProgressSnapshot active = ACTIVE.get(craftId);
        if (active != null && !active.isTerminal()) return;
        FAILURES.remove(craftId);
        remove(craftId);
    }

    public static Collection<CraftProgressSnapshot> snapshots() {
        expireTerminal();
        return List.copyOf(ACTIVE.values());
    }

    public static void remove(UUID craftId) {
        GRAPH_MODES.remove(craftId);
        ACTIVE.remove(craftId);
        TARGETS.remove(craftId);
        NETWORKS.remove(craftId);
        TERMINAL_SINCE.remove(craftId);
        LAST_UPDATED.remove(craftId);
    }

    /** 清理服务端已不存在的运行任务，保留短暂的完成提示和独立失败历史。 */
    public static void retainOnly(Collection<UUID> craftIds) {
        expireTerminal();
        HashSet<UUID> reported = new HashSet<>(craftIds);
        for (CraftProgressSnapshot snapshot : List.copyOf(ACTIVE.values())) {
            if (!reported.contains(snapshot.craftId())
                    && (!snapshot.isTerminal() || snapshot.result() == CraftProgressSnapshot.Result.FAILED)) {
                remove(snapshot.craftId());
            }
        }
    }

    public static void clear() {
        ACTIVE.clear();
        TARGETS.clear();
        NETWORKS.clear();
        TERMINAL_SINCE.clear();
        LAST_UPDATED.clear();
        nextStatusRequest = 0L;
        statusSyncPending = false;
        FAILURES.clear();
        GRAPH_MODES.clear();
        sessionGeneration++;
        visible = true;
    }

    public static boolean hasActive() {
        expireTerminal();
        return !ACTIVE.isEmpty();
    }

    public static boolean isVisible() { return visible; }

    static CraftFailureHistory.Entry failure(UUID id) { return FAILURES.get(id); }

    public static boolean hasFailure(@Nullable UUID id) {
        return id != null && FAILURES.get(id) != null;
    }

    @Nullable
    public static Screen createFailureScreen(@Nullable Screen parent, @Nullable UUID id, @Nullable Runnable onCloseAction) {
        if (id == null) return null;
        CraftFailureHistory.Entry entry = FAILURES.get(id);
        return entry == null ? null : new CraftFailureScreen(parent, entry, onCloseAction);
    }

    static long sessionGeneration() { return sessionGeneration; }

    public static void toggleVisible() { visible = !visible; }
}
