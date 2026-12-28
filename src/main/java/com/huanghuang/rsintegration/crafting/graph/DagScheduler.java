package com.huanghuang.rsintegration.crafting.graph;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.Arrays;

/** 服务端执行器使用的 DAG 节点状态。 */
public final class DagScheduler {

    public enum NodeState {
        BLOCKED,
        READY,
        RUNNING,
        SUCCEEDED,
        FAILED,
        CANCELLED
    }

    private final List<NodeId> order = new ArrayList<>();
    private final Map<NodeId, Integer> orderPositions = new HashMap<>();
    private NodeState[] stateByPos = new NodeState[0];
    private final Map<NodeId, Set<NodeId>> retryDependencies = new HashMap<>();
    private final Consumer<NodeId> nodeBecameReady;
    private final Map<NodeId, NodeState> states = new HashMap<>();
    private final Map<NodeId, Set<NodeId>> pendingMaterialProducers = new HashMap<>();
    private final Map<NodeId, NodeId> previousPhysicalRun = new HashMap<>();
    private final Predicate<NodeId> publishedMaterialsReady;
    private final Map<NodeId, List<NodeId>> dependents = new HashMap<>();
    private final LinkedHashSet<NodeId> ready = new LinkedHashSet<>();
    private long succeededCount;
    private boolean stopping;
    private int epoch;

    public int epoch() { return epoch; }
    private NodeId failedNode;

    public long countSucceeded() {
        return succeededCount;
    }

    public DagScheduler(CraftPlanGraph graph) {
        this(graph, ignored -> {});
    }

    /** 节点首次从 BLOCKED 转为 READY 时调用监听器。 */
    public DagScheduler(CraftPlanGraph graph, Consumer<NodeId> nodeBecameReady) {
        this(graph, nodeBecameReady, ignored -> false);
    }

    /** 硬前驱完成时可复查已发布的材料，无须等待下一次库存变化。 */
    public DagScheduler(CraftPlanGraph graph, Consumer<NodeId> nodeBecameReady,
                        Predicate<NodeId> publishedMaterialsReady) {
        this.nodeBecameReady = Objects.requireNonNull(nodeBecameReady, "nodeBecameReady");
        this.publishedMaterialsReady = Objects.requireNonNull(publishedMaterialsReady, "publishedMaterialsReady");
        CraftPlanValidator.validate(graph);
        register(graph);
    }

    /** 追加节点享有与初始节点相同的调度和停服语义；既有节点的位置和在途操作不变。 */
    public void appendForRetry(NodeId consumer, CraftPlanGraph graph) {
        prepareRetryAppend(consumer, graph).run();
    }

    /** 扣料前完成所有图校验；发布操作不再触发配方匹配等外部逻辑。 */
    public Runnable prepareRetryAppend(NodeId consumer, CraftPlanGraph graph) {
        requireState(consumer, NodeState.RUNNING);
        if (stopping) throw new IllegalStateException("停止后不能追加补料");
        CraftPlanValidator.validate(graph);
        if (graph.topologicalOrder().stream().anyMatch(states::containsKey)) {
            throw new IllegalArgumentException("补料节点号与任务冲突");
        }
        Set<NodeId> producers = new LinkedHashSet<>();
        for (RootDemand root : graph.rootDemands()) {
            for (RootAllocation allocation : root.allocations()) {
                if (allocation.source() instanceof MaterialSource.ProducerOutput source) {
                    producers.add(source.outputPort().nodeId());
                }
            }
        }
        return () -> {
            register(graph);
            if (!producers.isEmpty()) {
                retryDependencies.put(consumer, producers);
                for (NodeId producer : producers) {
                    dependents.computeIfAbsent(producer, ignored -> new ArrayList<>(1)).add(consumer);
                }
            }
        };
    }

    public List<NodeId> nodeOrder() { return Collections.unmodifiableList(order); }

    private void register(CraftPlanGraph graph) {
        // 校验已经确认所有端口均有效。先按消费者归并重复的材料边，再按拓扑顺序登记反向边。
        for (MaterialAllocation allocation : graph.allocations()) {
            if (allocation.source() instanceof MaterialSource.ProducerOutput source) {
                pendingMaterialProducers.computeIfAbsent(allocation.consumer().nodeId(), ignored -> new LinkedHashSet<>())
                        .add(source.outputPort().nodeId());
            }
        }
        for (CraftNode node : graph.nodes()) {
            if (node.physicalRun() != null && node.physicalRun().previous() != null) {
                previousPhysicalRun.put(node.id(), node.physicalRun().previous());
            }
        }
        int basePos = order.size();
        order.addAll(graph.topologicalOrder());
        if (stateByPos.length < order.size()) {
            stateByPos = Arrays.copyOf(stateByPos, order.size());
        }
        int pos = basePos;
        for (NodeId nodeId : graph.topologicalOrder()) {
            Set<NodeId> producers = pendingMaterialProducers.getOrDefault(nodeId, Set.of());
            NodeId previous = previousPhysicalRun.get(nodeId);
            NodeState initial = producers.isEmpty() && previous == null ? NodeState.READY : NodeState.BLOCKED;
            orderPositions.put(nodeId, pos);
            stateByPos[pos++] = initial;
            states.put(nodeId, initial);
            if (initial == NodeState.READY) ready.add(nodeId);
            if (previous != null) {
                dependents.computeIfAbsent(previous, ignored -> new ArrayList<>(1)).add(nodeId);
            }
            for (NodeId dependency : producers) {
                // 同一生产者若也是前炉，只登记一次反向通知。
                if (!dependency.equals(previous)) {
                    dependents.computeIfAbsent(dependency, ignored -> new ArrayList<>(1)).add(nodeId);
                }
            }
        }
    }

    private void setState(NodeId nodeId, NodeState state) {
        states.put(nodeId, state);
        Integer pos = orderPositions.get(nodeId);
        if (pos != null) stateByPos[pos] = state;
    }

    public List<NodeId> claimReady(int limit) {
        if (stopping || limit <= 0) return List.of();
        List<NodeId> claimed = new ArrayList<>(Math.min(limit, ready.size()));
        var iterator = ready.iterator();
        while (iterator.hasNext() && claimed.size() < limit) {
            NodeId nodeId = iterator.next();
            iterator.remove();
            requireState(nodeId, NodeState.READY);
            setState(nodeId, NodeState.RUNNING);
            claimed.add(nodeId);
        }
        return List.copyOf(claimed);
    }

    /** 按领取顺序查看就绪节点，不改变节点状态。 */
    public List<NodeId> peekReady(int limit) {
        if (stopping || limit <= 0) return List.of();
        List<NodeId> peeked = new ArrayList<>(Math.min(limit, ready.size()));
        var iterator = ready.iterator();
        while (iterator.hasNext() && peeked.size() < limit) {
            peeked.add(iterator.next());
        }
        return List.copyOf(peeked);
    }

    /** 未探测的候选轮转到队尾，避免有界扫描一直停在同一批节点上。 */
    public void deferReady(NodeId nodeId) {
        if (ready.remove(nodeId)) ready.add(nodeId);
    }

    public void claim(NodeId nodeId) {
        if (stopping) throw new IllegalStateException("cannot claim while stopping: " + nodeId);
        requireState(nodeId, NodeState.READY);
        ready.remove(nodeId);
        setState(nodeId, NodeState.RUNNING);
    }

    /** Claim the first ready node accepted by {@code predicate}, preserving ready order. */
    public NodeId claimFirstReady(Predicate<NodeId> predicate) {
        Objects.requireNonNull(predicate, "predicate");
        if (stopping) return null;
        for (NodeId nodeId : ready) {
            if (!predicate.test(nodeId)) continue;
            claim(nodeId);
            return nodeId;
        }
        return null;
    }

    public void releaseClaim(NodeId nodeId) {
        requireState(nodeId, NodeState.RUNNING);
        if (stopping) {
            setState(nodeId, NodeState.CANCELLED);
            return;
        }
        if (!retryDependenciesMet(nodeId)) {
            setState(nodeId, NodeState.BLOCKED);
            return;
        }
        setState(nodeId, NodeState.READY);
        ready.add(nodeId);
    }

    public void succeed(NodeId nodeId) {
        complete(nodeId, ignored -> true, publishedMaterialsReady);
    }

    /** Complete a node and unlock only dependents whose material gate is ready. */
    public void succeed(NodeId nodeId, Predicate<NodeId> readiness) {
        Objects.requireNonNull(readiness, "readiness");
        complete(nodeId, readiness, readiness);
    }

    private void complete(NodeId nodeId, Predicate<NodeId> completionGate, Predicate<NodeId> streamingGate) {
        requireState(nodeId, NodeState.RUNNING);
        setState(nodeId, NodeState.SUCCEEDED);
        succeededCount++;
        if (stopping) return;
        List<NodeId> deps = dependents.get(nodeId);
        if (deps == null || deps.isEmpty()) return;
        for (NodeId dependent : deps) {
            if (states.get(dependent) != NodeState.BLOCKED) continue;
            if (!hardDependenciesMet(dependent)) continue;
            Predicate<NodeId> materialGate = completionGate;
            if (!materialProducersSucceeded(dependent)) {
                // 补料或前炉结束可能是最后一次通知：已发布的材料不需要等普通生产者收尾。
                if (!nodeId.equals(previousPhysicalRun.get(dependent)) && !retryDependencies.containsKey(dependent)) {
                    continue;
                }
                materialGate = streamingGate;
            }
            if (materialGate.test(dependent)) markReady(dependent);
        }
    }

    /** Re-evaluate material-gated nodes after incremental publications. */
    public void refreshBlocked(Predicate<NodeId> readiness) {
        Objects.requireNonNull(readiness, "readiness");
        if (stopping) return;
        int n = order.size();
        for (int i = 0; i < n; i++) {
            if (stateByPos[i] != NodeState.BLOCKED) continue;
            NodeId nodeId = order.get(i);
            if (hardDependenciesMet(nodeId) && readiness.test(nodeId)) {
                markReady(nodeId);
            }
        }
    }

    /** 候选位对应拓扑位置，确保多个来源的通知去重后仍沿用原就绪顺序。 */
    public void refreshBlocked(BitSet candidates, Predicate<NodeId> readiness) {
        Objects.requireNonNull(candidates, "candidates");
        Objects.requireNonNull(readiness, "readiness");
        if (stopping) return;
        if (candidates.length() > order.size()) {
            throw new IllegalArgumentException("candidate position exceeds graph order");
        }
        for (int index = candidates.nextSetBit(0); index >= 0;
             index = candidates.nextSetBit(index + 1)) {
            if (stateByPos[index] != NodeState.BLOCKED) continue;
            NodeId nodeId = order.get(index);
            if (hardDependenciesMet(nodeId) && readiness.test(nodeId)) {
                markReady(nodeId);
            }
        }
    }

    private void markReady(NodeId nodeId) {
        if (!retryDependencies.isEmpty()) retryDependencies.remove(nodeId);
        setState(nodeId, NodeState.READY);
        ready.add(nodeId);
        nodeBecameReady.accept(nodeId);
    }

    private boolean materialProducersSucceeded(NodeId nodeId) {
        var pending = pendingMaterialProducers.get(nodeId);
        if (pending == null || pending.isEmpty()) return true;
        // 成功状态不会回退。按链表顺序消费已成功的前缀，每个前驱至多从集合中移除一次。
        // 这里按需读取真实状态，不依赖完成通知的先后顺序，也不影响材料提前发布或补料。
        for (var it = pending.iterator(); it.hasNext();) {
            if (states.get(it.next()) != NodeState.SUCCEEDED) return false;
            it.remove();
        }
        return true;
    }

    private boolean hardDependenciesMet(NodeId nodeId) {
        NodeId previous = previousPhysicalRun.get(nodeId);
        return (previous == null || states.get(previous) == NodeState.SUCCEEDED)
                && retryDependenciesMet(nodeId);
    }

    private boolean retryDependenciesMet(NodeId nodeId) {
        if (retryDependencies.isEmpty()) return true;
        Set<NodeId> retries = retryDependencies.get(nodeId);
        if (retries == null || retries.isEmpty()) return true;
        for (NodeId id : retries) {
            if (states.get(id) != NodeState.SUCCEEDED) return false;
        }
        return true;
    }

    public void fail(NodeId nodeId) {
        requireState(nodeId, NodeState.RUNNING);
        setState(nodeId, NodeState.FAILED);
        failedNode = nodeId;
        stopScheduling();
    }

    void failRunningDuringStop(NodeId nodeId) {
        requireState(nodeId, NodeState.RUNNING);
        setState(nodeId, NodeState.FAILED);
        if (failedNode == null) failedNode = nodeId;
    }

    void cancelRunningDuringStop(NodeId nodeId) {
        requireState(nodeId, NodeState.RUNNING);
        setState(nodeId, NodeState.CANCELLED);
    }

    public void stopScheduling() {
        if (stopping) return;
        stopping = true;
        epoch++;
        ready.clear();
        for (Map.Entry<NodeId, NodeState> entry : states.entrySet()) {
            if (entry.getValue() == NodeState.READY || entry.getValue() == NodeState.BLOCKED) {
                entry.setValue(NodeState.CANCELLED);
            }
        }
        for (int i = 0, n = order.size(); i < n; i++) {
            NodeState s = stateByPos[i];
            if (s == NodeState.READY || s == NodeState.BLOCKED) {
                stateByPos[i] = NodeState.CANCELLED;
            }
        }
    }

    public NodeState state(NodeId nodeId) {
        return states.get(nodeId);
    }

    public Map<NodeId, NodeState> stateSnapshot() {
        return Map.copyOf(states);
    }

    public boolean isStopping() {
        return stopping;
    }

    public NodeId failedNode() {
        return failedNode;
    }

    public boolean allSucceeded() {
        return !states.isEmpty() && succeededCount == states.size();
    }

    public boolean isDrained() {
        return states.values().stream().noneMatch(state -> state == NodeState.RUNNING);
    }

    public Collection<NodeId> runningNodes() {
        return states.entrySet().stream()
                .filter(entry -> entry.getValue() == NodeState.RUNNING)
                .map(Map.Entry::getKey)
                .toList();
    }

    public int readyCount() {
        return ready.size();
    }

    private void requireState(NodeId nodeId, NodeState expected) {
        NodeState actual = states.get(nodeId);
        if (actual == null) throw new IllegalArgumentException("unknown node " + nodeId);
        if (actual != expected) {
            throw new IllegalStateException("node " + nodeId + " is " + actual + ", expected " + expected);
        }
    }
}
