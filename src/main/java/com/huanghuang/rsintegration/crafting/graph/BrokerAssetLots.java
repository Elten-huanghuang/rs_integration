package com.huanghuang.rsintegration.crafting.graph;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 发布顺序及来源索引。初始计划份额只为已触及的旧批次保留可变状态。 */
final class BrokerAssetLots {
    private final List<Publication> order = new ArrayList<>();
    private final Map<MaterialSource, Map<MaterialKey, List<Publication>>> bySource = new HashMap<>();
    private boolean hasRanges;

    void add(Publication publication) {
        order.add(publication);
        bySource.computeIfAbsent(publication.source(), ignored -> new HashMap<>())
                .computeIfAbsent(publication.material(), ignored -> new ArrayList<>())
                .add(publication);
        if (publication instanceof InitialRange) hasRanges = true;
    }

    List<Publication> order() {
        return order;
    }

    List<Publication> matching(MaterialSource source, MaterialKey material) {
        var materials = bySource.get(source);
        return materials == null ? List.of() : materials.getOrDefault(material, List.of());
    }

    boolean hasRanges() {
        return hasRanges;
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
            prefix.add(lot);
            untouched -= quantity;
            return lot;
        }
    }
}
