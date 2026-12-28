package com.huanghuang.rsintegration.feature.sidepanel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** 每个活跃网络只保存一份目录和有界变更日志；读者共享不可变行。 */
final class SidePanelCatalog<T> {
    record Snapshot<T>(long sequence, List<T> rows) {}
    private final Map<UUID, T> rows = new LinkedHashMap<>();
    private final Map<Long, T> journal = new HashMap<>();
    private final int capacity;
    private long sequence;
    private long floor;
    private Snapshot<T> snapshot;

    SidePanelCatalog(int capacity) {
        if (capacity < 1) throw new IllegalArgumentException("日志容量必须大于零");
        this.capacity = capacity;
    }

    int size() { return rows.size(); }
    Iterable<UUID> firstIds() { return rows.keySet(); }
    T get(UUID id) { return rows.get(id); }
    long sequence() { return sequence; }
    int remaining() { return capacity - journal.size(); }
    boolean canReplay(long cursor) { return cursor >= floor && cursor <= sequence; }
    void seed(UUID id, T row) { rows.put(id, row); }

    void publish(UUID id, T row, boolean remove, T change) {
        if (remaining() <= 0) throw new IllegalStateException("日志未消费");
        if (remove) rows.remove(id); else rows.put(id, row);
        journal.put(++sequence, change);
    }

    Snapshot<T> snapshot() {
        if (snapshot == null || !canReplay(snapshot.sequence()))
            snapshot = new Snapshot<>(sequence, List.copyOf(rows.values()));
        return snapshot;
    }

    void releaseSnapshot() { snapshot = null; }

    void read(long cursor, int max, Consumer<T> visitor) {
        if (!canReplay(cursor)) throw new IllegalArgumentException("订阅游标失效");
        long end = cursor + Math.min(Math.max(0, max), sequence - cursor);
        while (cursor < end) visitor.accept(journal.get(++cursor));
    }

    void discardThrough(long consumed) {
        long end = Math.min(consumed, sequence);
        while (floor < end) journal.remove(++floor);
        if (snapshot != null && snapshot.sequence() < floor) snapshot = null;
    }

    List<UUID> ids() { return new ArrayList<>(rows.keySet()); }
}
