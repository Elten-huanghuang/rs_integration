package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.ResourceKind;
import com.huanghuang.rsintegration.crafting.planning.model.PlanningThreadContext;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.lang.ref.WeakReference;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;

/**
 * 规划库存视图：避免对 10 万级库存反复全表复制与重哈希，同时保持 100% 标准 Map 语义和不可变隔离。
 */
public final class StockViews {
    static final int SMALL_STOCK_LIMIT = 512;
    private static final long REMOVED = -1L;

    private StockViews() {}

    /** 仅用于选择读写策略，不能用估计值代替实际正库存数。 */
    static int estimatedSize(Map<MaterialRef, Long> stock) {
        if (stock instanceof FrozenStockMap frozen) return frozen.estimatedSize();
        if (stock instanceof LazyLongStockView lazy) return lazy.rawSize();
        return stock.size();
    }

    /** 标记内部不可变、所有值均为正 Long 的库存快照视图，可直接复用而无需 Map.copyOf。 */
    interface FrozenStockMap extends Map<MaterialRef, Long> {
        /** 零物化 O(1) 估算规模，用于稳定决定是否启用大库存覆盖层。 */
        default int estimatedSize() {
            return size();
        }

        /** 按 itemId 返回正库存变体列表（惰性建索引，支持 O(1) 物品族查询）。 */
        List<MaterialRef> variantsByItem(ResourceLocation itemId);

        /** 局部证明使用可中止查询，冷索引的扫描也计入调用方预算。 */
        default List<MaterialRef> variantsByItem(ResourceLocation itemId, Runnable budgetCheck) {
            List<MaterialRef> selected = new ArrayList<>();
            for (Entry<MaterialRef, Long> entry : entrySet()) {
                budgetCheck.run();
                if (entry.getValue() > 0L && entry.getKey().itemId().equals(itemId)) {
                    selected.add(entry.getKey());
                }
            }
            return List.copyOf(selected);
        }

        /** 按 (kind, resourceId) 返回正库存变体列表。 */
        default List<MaterialRef> variantsOf(ResourceKind kind, ResourceLocation resourceId) {
            List<MaterialRef> all = variantsByItem(resourceId);
            if (all.isEmpty()) return List.of();
            if (all.size() == 1) return all.get(0).kind() == kind ? all : List.of();
            List<MaterialRef> filtered = null;
            for (int i = 0, n = all.size(); i < n; i++) {
                MaterialRef m = all.get(i);
                if (m.kind() == kind) {
                    if (filtered != null) filtered.add(m);
                } else if (filtered == null) {
                    filtered = new ArrayList<>(n - 1);
                    for (int j = 0; j < i; j++) filtered.add(all.get(j));
                }
            }
            return filtered == null ? all : filtered;
        }
    }

    static boolean isJavaImmutableMap(Map<?, ?> map) {
        return map != null && map.getClass().getName().startsWith("java.util.ImmutableCollections$");
    }

    /** 不可变顺序保留的正库存映射，带惰性 byItem 索引与来源弱引用。 */
    static final class IndexedStockMap extends AbstractMap<MaterialRef, Long> implements FrozenStockMap {
        private final Map<MaterialRef, Long> delegate;
        @Nullable
        private final WeakReference<Map<?, ?>> sourceRef;
        private volatile Map<ResourceLocation, List<MaterialRef>> byItem;
        private volatile Map<MaterialRef, Integer> orderPositions;

        /** 调用方移交已过滤正数的私有 Map 所有权。 */
        IndexedStockMap(Map<MaterialRef, Long> ownedPositiveMap, @Nullable Map<?, ?> source) {
            this.delegate = Collections.unmodifiableMap(ownedPositiveMap);
            this.sourceRef = source == null ? null : new WeakReference<>(source);
        }

        /** 只交出已有只读映射，不携带按物品族惰性建立的索引。 */
        Map<MaterialRef, Long> readOnlyEntries() {
            return delegate;
        }

        boolean sameSource(@Nullable Map<?, ?> candidate) {
            return candidate != null && sourceRef != null && sourceRef.get() == candidate;
        }

        @Override
        public Long get(Object key) {
            return delegate.get(key);
        }

        @Override
        public Long getOrDefault(Object key, Long defaultValue) {
            return delegate.getOrDefault(key, defaultValue);
        }

        @Override
        public boolean containsKey(Object key) {
            return delegate.containsKey(key);
        }

        @Override
        public int size() {
            return delegate.size();
        }

        @Override
        public boolean isEmpty() {
            return delegate.isEmpty();
        }

        @Override
        public Set<Entry<MaterialRef, Long>> entrySet() {
            return delegate.entrySet();
        }

        @Override
        public Set<MaterialRef> keySet() {
            return delegate.keySet();
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId) {
            return variantsByItem(itemId, PlanningThreadContext::throwIfCancelled);
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId, Runnable budgetCheck) {
            Map<ResourceLocation, List<MaterialRef>> index = byItem;
            if (index == null) {
                index = buildByItem(delegate.keySet(), budgetCheck);
                byItem = index;
            }
            return index.getOrDefault(itemId, List.of());
        }

        /** 同一时刻冻结的键与数量配对。按底表的同一遍历顺序比较，既不查第二次哈希也不包装每个 Entry。 */
        boolean hasSameOrderedEntries(IndexedStockMap other) {
            if (this == other) return true;
            if (delegate.size() != other.delegate.size()) return false;
            var leftKeys = delegate.keySet().iterator();
            var rightKeys = other.delegate.keySet().iterator();
            var leftAmounts = delegate.values().iterator();
            var rightAmounts = other.delegate.values().iterator();
            while (leftKeys.hasNext()) {
                if (!leftKeys.next().equals(rightKeys.next()) || !leftAmounts.next().equals(rightAmounts.next())) {
                    return false;
                }
            }
            return true;
        }

        Map<MaterialRef, Integer> orderPositions() {
            Map<MaterialRef, Integer> positions = orderPositions;
            if (positions == null) {
                Map<MaterialRef, Integer> built = new HashMap<>(Math.max(4, delegate.size() * 4 / 3 + 1));
                int idx = 0;
                for (MaterialRef key : delegate.keySet()) {
                    built.put(key, idx++);
                }
                positions = built;
                orderPositions = built;
            }
            return positions;
        }

        private static Map<ResourceLocation, List<MaterialRef>> buildByItem(
                Set<MaterialRef> keys, Runnable budgetCheck) {
            Map<ResourceLocation, List<MaterialRef>> index = new HashMap<>(Math.max(4, keys.size() * 4 / 3 + 1));
            for (MaterialRef material : keys) {
                budgetCheck.run();
                index.computeIfAbsent(material.itemId(), ignored -> new ArrayList<>(1)).add(material);
            }
            return index;
        }
    }

    /**
     * 零拷贝覆盖视图：保留只读底层库存与仅含变更键的极小 delta（REMOVED 表示扣尽移除）。
     * O(|delta|) 构造与 O(1) 查找；同底座比较仅需 O(|delta|)。
     */
    static final class DeltaStockMap extends AbstractMap<MaterialRef, Long> implements FrozenStockMap {
        private final Map<MaterialRef, Long> base;
        private final Map<MaterialRef, Long> delta;
        private final Map<ResourceLocation, List<MaterialRef>> positiveDeltaByItem;
        private final int deltaSizeDiff;
        private volatile int cachedSize = -1;
        private volatile Map<ResourceLocation, List<MaterialRef>> byItem;

        private DeltaStockMap(Map<MaterialRef, Long> base, Map<MaterialRef, Long> delta, int deltaSizeDiff,
                              Map<ResourceLocation, List<MaterialRef>> positiveDeltaByItem) {
            this.base = base;
            this.delta = delta;
            this.deltaSizeDiff = deltaSizeDiff;
            this.positiveDeltaByItem = positiveDeltaByItem;
        }

        Map<MaterialRef, Long> base() {
            return base;
        }

        Set<MaterialRef> changedKeys() {
            return delta.keySet();
        }

        /** 仅在所有变更键的原始数量均已逐一核对后使用，余量和正数键数差均不变。 */
        DeltaStockMap withVerifiedBase(Map<MaterialRef, Long> verified) {
            return new DeltaStockMap(verified, delta, deltaSizeDiff, positiveDeltaByItem);
        }

        /** 根据不可变（或大只读）底座与变更集合构建不可变余料视图。 */
        static Map<MaterialRef, Long> of(Map<MaterialRef, Long> base, Map<MaterialRef, Long> edits) {
            if (edits.isEmpty()) {
                if (base instanceof FrozenStockMap) return base;
                if (StockViews.estimatedSize(base) <= SMALL_STOCK_LIMIT) return copyPositive(base);
                return new DeltaStockMap(base, Map.of(), 0, Map.of());
            }
            Map<MaterialRef, Long> clean = new HashMap<>(Math.max(4, edits.size() * 4 / 3 + 1));
            Map<ResourceLocation, List<MaterialRef>> positiveByItem = new HashMap<>();
            int diff = 0;
            for (Entry<MaterialRef, Long> entry : edits.entrySet()) {
                MaterialRef key = entry.getKey();
                Long rawAfter = entry.getValue();
                long after = rawAfter == null ? 0L : Math.max(0L, rawAfter);
                long before = positiveCount(base.get(key));
                if (after == before) continue;
                if (after == 0L) {
                    clean.put(key, REMOVED);
                    if (before > 0L) diff--;
                } else {
                    clean.put(key, after);
                    positiveByItem.computeIfAbsent(key.itemId(), ignored -> new ArrayList<>(1)).add(key);
                    if (before == 0L) diff++;
                }
            }
            if (clean.isEmpty()) {
                if (base instanceof FrozenStockMap) return base;
                if (StockViews.estimatedSize(base) <= SMALL_STOCK_LIMIT) return copyPositive(base);
                return new DeltaStockMap(base, Map.of(), 0, Map.of());
            }
            return new DeltaStockMap(base, Collections.unmodifiableMap(clean), diff, positiveByItem);
        }

        @Override
        public Long get(Object key) {
            if (!(key instanceof MaterialRef)) return null;
            Long edited = delta.get(key);
            if (edited != null) {
                return edited.longValue() == REMOVED ? null : edited;
            }
            long value = positiveCount(base.get(key));
            return value > 0L ? value : null;
        }

        @Override
        public Long getOrDefault(Object key, Long defaultValue) {
            Long value = get(key);
            return value != null ? value : defaultValue;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public int estimatedSize() {
            int s = cachedSize;
            if (s >= 0) return s;
            int baseEst = StockViews.estimatedSize(base);
            return Math.max(0, baseEst + deltaSizeDiff);
        }

        @Override
        public int size() {
            int s = cachedSize;
            if (s >= 0) return s;
            int positive = (base instanceof FrozenStockMap || isJavaImmutableMap(base))
                    ? base.size()
                    : base instanceof LazyLongStockView lazy ? lazy.countPositiveRaw()
                    : countPositive(base);
            s = positive + deltaSizeDiff;
            cachedSize = s;
            return s;
        }

        @Override
        public boolean isEmpty() {
            return size() == 0;
        }

        @Override
        public boolean equals(Object o) {
            if (o == this) return true;
            if (o instanceof DeltaStockMap other && this.base == other.base) {
                return this.delta.equals(other.delta);
            }
            if (!(o instanceof Map<?, ?> other)) return false;
            if (other.size() != this.size()) return false;
            // 若对方直接是底座，仅需核对 delta 为空。
            if (other == this.base) return this.delta.isEmpty();
            for (Entry<MaterialRef, Long> entry : entrySet()) {
                Object otherVal = other.get(entry.getKey());
                if (!entry.getValue().equals(otherVal)) return false;
            }
            return true;
        }

        @Override
        public Set<Entry<MaterialRef, Long>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<MaterialRef, Long>> iterator() {
                    return new Iterator<>() {
                        private final Iterator<Entry<MaterialRef, Long>> baseIter = base.entrySet().iterator();
                        private final Iterator<Entry<MaterialRef, Long>> deltaIter = delta.entrySet().iterator();
                        private Entry<MaterialRef, Long> next = advance();

                        private Entry<MaterialRef, Long> advance() {
                            while (baseIter.hasNext()) {
                                Entry<MaterialRef, Long> e = baseIter.next();
                                Long v = e.getValue();
                                if (v != null && v > 0L && !delta.containsKey(e.getKey())) {
                                    return Map.entry(e.getKey(), v);
                                }
                            }
                            while (deltaIter.hasNext()) {
                                Entry<MaterialRef, Long> e = deltaIter.next();
                                if (e.getValue() > 0L) return e;
                            }
                            return null;
                        }

                        @Override
                        public boolean hasNext() {
                            return next != null;
                        }

                        @Override
                        public Entry<MaterialRef, Long> next() {
                            if (next == null) throw new NoSuchElementException();
                            Entry<MaterialRef, Long> current = next;
                            next = advance();
                            return current;
                        }
                    };
                }

                @Override
                public int size() {
                    return DeltaStockMap.this.size();
                }
            };
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId) {
            if (delta.isEmpty() && base instanceof FrozenStockMap frozen) {
                return frozen.variantsByItem(itemId);
            }
            Map<ResourceLocation, List<MaterialRef>> index = byItem;
            if (index == null) {
                Map<ResourceLocation, List<MaterialRef>> built = new HashMap<>();
                for (Entry<MaterialRef, Long> e : entrySet()) {
                    built.computeIfAbsent(e.getKey().itemId(), ignored -> new ArrayList<>(1)).add(e.getKey());
                }
                index = built;
                byItem = built;
            }
            return index.getOrDefault(itemId, List.of());
        }

        @Override
        public List<MaterialRef> variantsByItem(ResourceLocation itemId, Runnable budgetCheck) {
            Map<ResourceLocation, List<MaterialRef>> ready = byItem;
            if (ready != null) return ready.getOrDefault(itemId, List.of());
            List<MaterialRef> selected = new ArrayList<>();
            // 直接查询底座，避免覆盖视图的迭代器在跳过大量删除项时隐式扫描。
            if (base instanceof FrozenStockMap frozen) {
                for (MaterialRef material : frozen.variantsByItem(itemId, budgetCheck)) {
                    budgetCheck.run();
                    if (!delta.containsKey(material)) selected.add(material);
                }
            } else {
                for (Entry<MaterialRef, Long> entry : base.entrySet()) {
                    budgetCheck.run();
                    MaterialRef material = entry.getKey();
                    if (positiveCount(entry.getValue()) > 0L && material.itemId().equals(itemId)
                            && !delta.containsKey(material)) selected.add(material);
                }
            }
            for (MaterialRef material : positiveDeltaByItem.getOrDefault(itemId, List.of())) {
                budgetCheck.run();
                selected.add(material);
            }
            return List.copyOf(selected);
        }
    }

    /** 零拷贝 Number -> Long 视图，仅在输入超大非冻结 Map 时避免 10 万条前置复制。 */
    static final class LazyLongStockView extends AbstractMap<MaterialRef, Long> {
        private final Map<MaterialRef, ? extends Number> source;

        LazyLongStockView(Map<MaterialRef, ? extends Number> source) {
            this.source = source;
        }

        int rawSize() {
            return source.size();
        }

        int countPositiveRaw() {
            int count = 0;
            for (Number n : source.values()) {
                if (n != null && n.longValue() > 0L) count++;
            }
            return count;
        }

        @Override
        public Long get(Object key) {
            Number n = source.get(key);
            if (n == null) return null;
            long v = n.longValue();
            return v > 0L ? v : null;
        }

        @Override
        public Long getOrDefault(Object key, Long defaultValue) {
            Long v = get(key);
            return v != null ? v : defaultValue;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public int size() {
            int count = 0;
            for (Number n : source.values()) {
                if (n != null && n.longValue() > 0L) count++;
            }
            return count;
        }

        @Override
        public Set<Entry<MaterialRef, Long>> entrySet() {
            return new AbstractSet<>() {
                @Override
                public Iterator<Entry<MaterialRef, Long>> iterator() {
                    return new Iterator<>() {
                        private final Iterator<? extends Entry<MaterialRef, ? extends Number>> it = source.entrySet().iterator();
                        private Entry<MaterialRef, Long> next = advance();

                        private Entry<MaterialRef, Long> advance() {
                            while (it.hasNext()) {
                                var e = it.next();
                                if (e.getKey() != null && e.getValue() != null) {
                                    long v = e.getValue().longValue();
                                    if (v > 0L) return Map.entry(e.getKey(), v);
                                }
                            }
                            return null;
                        }

                        @Override
                        public boolean hasNext() {
                            return next != null;
                        }

                        @Override
                        public Entry<MaterialRef, Long> next() {
                            if (next == null) throw new NoSuchElementException();
                            Entry<MaterialRef, Long> cur = next;
                            next = advance();
                            return cur;
                        }
                    };
                }

                @Override
                public int size() {
                    return LazyLongStockView.this.size();
                }
            };
        }
    }

    /**
     * 可变覆盖库存：只记录本次搜索中实际修改过的少量条目，不复制底层 10 万项。
     * 支持 O(|edits|) 快照生成与 O(1) 读写回滚。
     */
    static final class MutableOverlayStock extends AbstractMap<MaterialRef, Long> {
        private final Map<MaterialRef, Long> base;
        private final Map<MaterialRef, Long> edits = new HashMap<>(16);

        MutableOverlayStock(Map<MaterialRef, Long> base) {
            this.base = base;
        }

        Map<MaterialRef, Long> base() {
            return base;
        }

        Map<MaterialRef, Long> edits() {
            return edits;
        }

        Map<MaterialRef, Long> freeze() {
            return DeltaStockMap.of(base, edits);
        }

        @Override
        public Long get(Object key) {
            if (!(key instanceof MaterialRef)) return null;
            Long edited = edits.get(key);
            if (edited != null) {
                return edited.longValue() == REMOVED ? null : edited;
            }
            long value = positiveCount(base.get(key));
            return value > 0L ? value : null;
        }

        @Override
        public Long getOrDefault(Object key, Long defaultValue) {
            Long value = get(key);
            return value != null ? value : defaultValue;
        }

        @Override
        public boolean containsKey(Object key) {
            return get(key) != null;
        }

        @Override
        public Long put(MaterialRef key, Long value) {
            long before = positiveCount(get(key));
            long after = value == null ? 0L : Math.max(0L, value);
            long baseVal = positiveCount(base.get(key));
            if (after == baseVal) {
                edits.remove(key);
            } else {
                edits.put(key, after == 0L ? REMOVED : after);
            }
            return before > 0L ? before : null;
        }

        @Override
        public Long remove(Object key) {
            if (!(key instanceof MaterialRef ref)) return null;
            long before = positiveCount(get(ref));
            long baseVal = positiveCount(base.get(ref));
            if (baseVal == 0L) {
                edits.remove(ref);
            } else {
                edits.put(ref, REMOVED);
            }
            return before > 0L ? before : null;
        }

        @Override
        public int size() {
            int baseCount = base instanceof FrozenStockMap || isJavaImmutableMap(base)
                    ? base.size() : countPositive(base);
            int diff = 0;
            for (Entry<MaterialRef, Long> entry : edits.entrySet()) {
                long baseVal = positiveCount(base.get(entry.getKey()));
                long after = entry.getValue();
                if (after == REMOVED && baseVal > 0L) diff--;
                else if (after > 0L && baseVal == 0L) diff++;
            }
            return baseCount + diff;
        }

        @Override
        public Set<Entry<MaterialRef, Long>> entrySet() {
            return freeze().entrySet();
        }
    }

    static IndexedStockMap copyPositive(Map<MaterialRef, ? extends Number> available) {
        Map<MaterialRef, Long> precise = new LinkedHashMap<>(Math.max(4, available.size() * 4 / 3 + 1));
        available.forEach((material, count) -> {
            if (material != null && count != null) {
                long v = count.longValue();
                if (v > 0L) precise.put(material, v);
            }
        });
        return new IndexedStockMap(precise, null);
    }

    static long positiveCount(@Nullable Long value) {
        return value == null || value <= 0L ? 0L : value;
    }

    private static int countPositive(Map<MaterialRef, Long> map) {
        int c = 0;
        for (Long v : map.values()) {
            if (v != null && v > 0L) c++;
        }
        return c;
    }
}
