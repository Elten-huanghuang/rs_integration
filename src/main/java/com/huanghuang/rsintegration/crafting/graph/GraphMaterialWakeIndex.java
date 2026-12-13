package com.huanghuang.rsintegration.crafting.graph;

import javax.annotation.Nullable;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Map;

/** 按材料来源索引仍处于 BLOCKED 状态的消费者位置。 */
public final class GraphMaterialWakeIndex {
    private final Map<MaterialSource, ConsumerPositions> consumersBySource = new HashMap<>();
    private final Map<NodeId, Integer> positionsByNode = new HashMap<>();
    private final BitSet activePositions = new BitSet();
    private long subscriptionRevision;

    public void subscribe(MaterialSource source, NodeId nodeId, int position) {
        subscribe(source, nodeId, position, null);
    }

    public void subscribe(MaterialBroker.Request request, NodeId nodeId, int position) {
        subscribe(request.source(), nodeId, position, request);
    }

    private void subscribe(MaterialSource source, NodeId nodeId, int position,
                           @Nullable MaterialBroker.Request request) {
        Integer existingPosition = positionsByNode.putIfAbsent(nodeId, position);
        if (existingPosition != null && existingPosition != position) {
            throw new IllegalArgumentException("node has multiple topological positions");
        }
        activePositions.set(position);
        consumersBySource.computeIfAbsent(
                source, ignored -> new ConsumerPositions(subscriptionRevision)).add(position, request);
    }

    public void unsubscribe(NodeId nodeId) {
        Integer position = positionsByNode.remove(nodeId);
        if (position != null) {
            activePositions.clear(position);
            subscriptionRevision++;
        }
    }

    public void include(MaterialSource source, BitSet candidates) {
        include(source, candidates, null);
    }

    public void include(MaterialSource source, BitSet candidates, @Nullable MaterialBroker broker) {
        ConsumerPositions positions = consumersBySource.get(source);
        if (positions == null) return;
        positions.includeActive(activePositions, candidates, subscriptionRevision, broker);
        if (positions.isEmpty()) consumersBySource.remove(source, positions);
    }

    private static final class ConsumerPositions {
        private int[] values = new int[4];
        private int size;
        private long compactedRevision;
        @Nullable private MaterialBroker.Request minimum;

        private ConsumerPositions(long revision) {
            compactedRevision = revision;
        }

        private void add(int position, @Nullable MaterialBroker.Request request) {
            // 同源同材料的单项最小需求是必要条件。重复端口也要参与，退订后旧下界仍然保守。
            if (size == 0) minimum = request;
            else if (request == null || minimum == null || !minimum.material().equals(request.material())) {
                minimum = null;
            } else if (request.quantity() < minimum.quantity()) {
                minimum = request;
            }
            if (size > 0 && values[size - 1] == position) return;
            if (size == values.length) {
                int[] expanded = new int[values.length << 1];
                System.arraycopy(values, 0, expanded, 0, size);
                values = expanded;
            }
            values[size++] = position;
        }

        private void includeActive(BitSet activePositions, BitSet candidates, long revision,
                                   @Nullable MaterialBroker broker) {
            if (compactedRevision != revision) {
                compactActive(activePositions);
                compactedRevision = revision;
            }
            // 单消费者直接复查即可。达到下界只表示有机会，仍由调度器逐项验证完整请求。
            if (size > 1 && minimum != null && broker != null
                    && broker.available(minimum.source(), minimum.material()) < minimum.quantity()) return;
            for (int index = 0; index < size; index++) candidates.set(values[index]);
        }

        private void compactActive(BitSet activePositions) {
            int retained = 0;
            for (int read = 0; read < size; read++) {
                int position = values[read];
                if (!activePositions.get(position)) {
                    continue;
                }
                values[retained++] = position;
            }
            size = retained;
        }

        private boolean isEmpty() {
            return size == 0;
        }
    }
}
