package com.huanghuang.rsintegration.crafting.batch;



import com.huanghuang.rsintegration.network.packet.NetworkHandler;import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public final class CraftProgressPublisher {
    private final UUID craftId;
    private CraftProgressSnapshot lastSent;
    private boolean terminalSent;

    public CraftProgressPublisher(UUID craftId) {
        this.craftId = craftId;
    }

    public void publish(ServerPlayer player, CraftProgressSnapshot snapshot, int tickCounter) {
        if (player == null || player.connection == null) return;
        boolean terminal = snapshot.isTerminal();
        if (terminal) {
            if (terminalSent) return;
            terminalSent = true;
        } else if (samePayload(lastSent, snapshot)) {
            return;
        }
        RsiCore.LOGGER.debug("[RSI-progress] craft={} sequence={} result={} reason={} nodes={}/{} running={}",
                craftId, snapshot.sequence(), snapshot.result(), snapshot.reason(),
                snapshot.completedNodes(), snapshot.totalNodes(), snapshot.runningNodes());
        if (shouldSendDelta(lastSent, snapshot, tickCounter)) {
            NetworkHandler.CHANNEL.sendTo(
                    new CraftProgressDeltaPacket(craftId, lastSent.sequence(), snapshot,
                            changedNodes(lastSent, snapshot)),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        } else {
            NetworkHandler.CHANNEL.sendTo(new CraftProgressPacket(snapshot),
                    player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
        }
        if (!terminal) lastSent = snapshot;
    }

    /** 主动响应 CraftStatusRequestPacket 下发全量快照后同步基线，防止后续增量包 baseSequence 失步。 */
    public void recordSent(CraftProgressSnapshot snapshot) {
        if (snapshot != null && !snapshot.isTerminal()) {
            lastSent = snapshot;
        }
    }

    static boolean shouldSendDelta(CraftProgressSnapshot previous,
                                   CraftProgressSnapshot current,
                                   int tickCounter) {
        // 结束后服务端会移除任务，客户端若丢失基线，已无法再拉取最终状态。
        if (previous == null || current.isTerminal() || tickCounter % 100 == 0) return false;
        // 客户端只能原位更新或在末尾追加。明细窗口淘汰节点或重排时必须整表替换。
        var before = previous.nodes();
        var after = current.nodes();
        if (before.size() > after.size()) return false;
        for (int i = 0; i < before.size(); i++) {
            if (before.get(i).nodeId() != after.get(i).nodeId()) return false;
        }
        return true;
    }

    static List<CraftProgressSnapshot.NodeProgress> changedNodes(
            CraftProgressSnapshot previous, CraftProgressSnapshot current) {
        Map<Integer, CraftProgressSnapshot.NodeProgress> old = new HashMap<>();
        for (CraftProgressSnapshot.NodeProgress node : previous.nodes()) old.put(node.nodeId(), node);
        List<CraftProgressSnapshot.NodeProgress> changed = new ArrayList<>();
        for (CraftProgressSnapshot.NodeProgress node : current.nodes()) {
            if (!Objects.equals(old.get(node.nodeId()), node)) changed.add(node);
        }
        return CraftProgressSnapshot.selectNodeDetails(
                changed, CraftProgressSnapshot.MAX_NODE_DETAILS);
    }

    static boolean samePayload(CraftProgressSnapshot previous, CraftProgressSnapshot current) {
        if (previous == null) return false;
        return previous.result() == current.result()
                && previous.reason() == current.reason()
                && previous.completedNodes() == current.completedNodes()
                && previous.totalNodes() == current.totalNodes()
                && previous.runningNodes() == current.runningNodes()
                && Objects.equals(previous.technicalDetail(), current.technicalDetail())
                && Objects.equals(previous.outputProgress(), current.outputProgress())
                && Objects.equals(previous.timing(), current.timing())
                && Objects.equals(previous.nodes(), current.nodes());
    }
}
