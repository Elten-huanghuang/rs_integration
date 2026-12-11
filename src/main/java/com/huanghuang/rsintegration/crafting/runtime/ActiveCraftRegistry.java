package com.huanghuang.rsintegration.crafting.runtime;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Insertion-ordered active craft registry keyed by stable craft identity. */
public final class ActiveCraftRegistry<K, V> {

    private final Map<K, V> crafts = new LinkedHashMap<>();

    public synchronized boolean add(K craftId, V craft) {
        Objects.requireNonNull(craftId, "craftId");
        Objects.requireNonNull(craft, "craft");
        return crafts.putIfAbsent(craftId, craft) == null;
    }

    public synchronized V get(K craftId) {
        return crafts.get(craftId);
    }

    public synchronized boolean remove(K craftId) {
        return crafts.remove(craftId) != null;
    }

    public synchronized List<V> snapshot() {
        return List.copyOf(crafts.values());
    }

    public synchronized int size() {
        return crafts.size();
    }
}
