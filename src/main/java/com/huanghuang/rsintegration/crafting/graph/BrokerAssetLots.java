package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 发布顺序及来源索引。按 (source, material) 维护 O(1) 可用总量和活跃游标，跳过已耗尽批次。 */
public final class BrokerAssetLots {
    private final List<Publication> order = new ArrayList<>();
    /** 单材料来源直接存 Bucket（省去内层 HashMap 分配与二次哈希）；仅同源出现多材料时升级为 Map。 */
    private final Map<MaterialSource, Object> bySource = new HashMap<>();
    private boolean hasRanges;

    static final class Bucket {
        final MaterialKey material;
        final List<Publication> publications = new ArrayList<>(2);
        long availableTotal;
        int firstAvailableIndex;

        Bucket(MaterialKey material) {
            this.material = material;
        }

        void add(Publication publication) {
            int idx = publications.size();
            publications.add(publication);
            long avail = publication.available();
            if (avail > 0L) {
                availableTotal = saturatingAdd(availableTotal, avail);
                if (firstAvailableIndex > idx) firstAvailableIndex = idx;
            }
        }

        void adjustAvailable(long delta) {
            if (delta == 0L) return;
            if (delta > 0L) {
                availableTotal = saturatingAdd(availableTotal, delta);
                // 释放/退回可能恢复较早批次的可用量，重置活跃游标确保 FIFO 顺序不变。
                firstAvailableIndex = 0;
            } else {
                // delta < 0：仅在总量未饱和时直接扣减，饱和时重算以保证精确。
                if (availableTotal < Long.MAX_VALUE) {
                    availableTotal = Math.max(0L, availableTotal + delta);
                } else {
                    recomputeAvailable();
                }
            }
        }

        void advanceExhausted() {
            int size = publications.size();
            while (firstAvailableIndex < size && publications.get(firstAvailableIndex).available() <= 0L) {
                firstAvailableIndex++;
            }
        }

        private void recomputeAvailable() {
            long total = 0L;
            for (int i = 0, n = publications.size(); i < n; i++) {
                total = saturatingAdd(total, publications.get(i).available());
            }
            availableTotal = total;
        }
    }

    @SuppressWarnings("unchecked")
    void add(Publication publication) {
        order.add(publication);
        MaterialSource source = publication.source();
        MaterialKey material = publication.material();
        Object slot = bySource.get(source);
        Bucket bucket;
        if (slot == null) {
            bucket = new Bucket(material);
            bySource.put(source, bucket);
        } else if (slot instanceof Bucket single) {
            if (single.material.equals(material)) {
                bucket = single;
            } else {
                Map<MaterialKey, Bucket> map = new HashMap<>(4);
                map.put(single.material, single);
                bucket = new Bucket(material);
                map.put(material, bucket);
                bySource.put(source, map);
            }
        } else {
            Map<MaterialKey, Bucket> map = (Map<MaterialKey, Bucket>) slot;
            bucket = map.get(material);
            if (bucket == null) {
                bucket = new Bucket(material);
                map.put(material, bucket);
            }
        }
        bucket.add(publication);
        if (publication instanceof Lot lot) lot.bucket = bucket;
        if (publication instanceof InitialRange range) {
            range.bucket = bucket;
            hasRanges = true;
        }
    }

    List<Publication> order() {
        return order;
    }

    @Nullable
    @SuppressWarnings("unchecked")
    Bucket bucket(MaterialSource source, MaterialKey material) {
        Object slot = bySource.get(source);
        if (slot == null) return null;
        if (slot instanceof Bucket single) {
            return single.material.equals(material) ? single : null;
        }
        return ((Map<MaterialKey, Bucket>) slot).get(material);
    }

    List<Publication> matching(MaterialSource source, MaterialKey material) {
        Bucket bucket = bucket(source, material);
        return bucket == null ? List.of() : bucket.publications;
    }

    long availableTotal(MaterialSource source, MaterialKey material) {
        Bucket bucket = bucket(source, material);
        return bucket == null ? 0L : bucket.availableTotal;
    }

    /** 直接累加各来源桶的 O(1) 可用总量，避免线性遍历历史上所有已耗尽的 Lot。 */
    @SuppressWarnings("unchecked")
    long totalAvailable() {
        long total = 0L;
        for (Object slot : bySource.values()) {
            if (slot instanceof Bucket single) {
                total = saturatingAdd(total, single.availableTotal);
            } else {
                for (Bucket bucket : ((Map<MaterialKey, Bucket>) slot).values()) {
                    total = saturatingAdd(total, bucket.availableTotal);
                }
            }
        }
        return total;
    }

    boolean hasRanges() {
        return hasRanges;
    }

    private static long saturatingAdd(long left, long right) {
        if (right <= 0L) return left;
        return right > Long.MAX_VALUE - left ? Long.MAX_VALUE : left + right;
    }

    sealed interface Publication permits Lot, InitialRange {
        MaterialSource source();
        MaterialKey material();
        long count();
        long available();
        long toExtract();
        long outstanding();

        /**
         * 读取 FIFO 前缀，首次触及时按原始栈宽登记批次。
         * 游标只能顺序进入尚未触及的部分。
         */
        Lot materialize(long index);
    }

    static final class Lot implements Publication {
        final MaterialSource source;
        final MaterialKey material;
        final ItemStack stack;
        Bucket bucket;
        long available;
        long reserved;
        long committed;
        long settled;
        long delivered;

        Lot(MaterialSource source, MaterialKey material, ItemStack stack) {
            this.source = source;
            this.material = material;
            this.stack = stack.copy();
            this.available = stack.getCount();
        }

        void changeAvailable(long delta) {
            available += delta;
            if (bucket != null) bucket.adjustAvailable(delta);
        }

        @Override public MaterialSource source() { return source; }
        @Override public MaterialKey material() { return material; }
        @Override public long count() { return 1L; }
        @Override public long available() { return available; }
        @Override public long toExtract() { return available + reserved; }
        @Override public long outstanding() { return available + reserved + committed; }

        @Override public Lot materialize(long index) {
            if (index != 0L) throw new IndexOutOfBoundsException(index);
            return this;
        }
    }

    static final class InitialRange implements Publication {
        private static final int CHUNK = Integer.MAX_VALUE;
        private final MaterialSource.InitialPool source;
        private final MaterialKey material;
        private final long count;
        private final List<Lot> prefix = new ArrayList<>();
        Bucket bucket;
        private long untouched;

        InitialRange(MaterialSource.InitialPool source, MaterialKey material, long quantity) {
            this.source = source;
            this.material = material;
            count = (quantity - 1L) / CHUNK + 1L;
            untouched = quantity;
        }

        @Override public MaterialSource source() { return source; }
        @Override public MaterialKey material() { return material; }
        @Override public long count() { return count; }

        @Override public long available() {
            long total = untouched;
            for (Lot lot : prefix) total += lot.available();
            return total;
        }

        @Override public long toExtract() {
            long total = untouched;
            for (Lot lot : prefix) total += lot.toExtract();
            return total;
        }

        @Override public long outstanding() {
            long total = untouched;
            for (Lot lot : prefix) total += lot.outstanding();
            return total;
        }

        @Override public Lot materialize(long index) {
            if (index >= 0L && index < prefix.size()) return prefix.get((int) index);
            if (index != prefix.size() || untouched <= 0L) throw new IndexOutOfBoundsException(index);
            int quantity = (int) Math.min(CHUNK, untouched);
            Lot lot = new Lot(source, material, material.toStack(quantity));
            lot.bucket = this.bucket;
            prefix.add(lot);
            untouched -= quantity;
            return lot;
        }
    }
}
