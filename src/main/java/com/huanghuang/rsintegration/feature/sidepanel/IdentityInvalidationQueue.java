package com.huanghuang.rsintegration.feature.sidepanel;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** 按原生缓存身份合并失效通知的延迟队列。 */
public final class IdentityInvalidationQueue<K, V> {
    private final Map<K, V> pending = new IdentityHashMap<>();

    synchronized void offer(K key, V value) {
        pending.putIfAbsent(key, value);
    }

    synchronized List<Map.Entry<K, V>> drain() {
        List<Map.Entry<K, V>> snapshot = new ArrayList<>(pending.size());
        pending.forEach((key, value) -> snapshot.add(Map.entry(key, value)));
        pending.clear();
        return snapshot;
    }

    synchronized void clear() {
        pending.clear();
    }
}
