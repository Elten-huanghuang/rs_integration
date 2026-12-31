package com.huanghuang.rsintegration.storage.disk.core;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

public final class UnifiedDiskCore {
    public static final int MAX_ESSENTIA_ASPECTS = 4096;
    public record Limits(int items, int fluids, int entryBytes, int payloadBytes) {
        public Limits expandEntries(int itemCapacity, int fluidCapacity) {
            return new Limits(Math.max(items, itemCapacity), Math.max(fluids, fluidCapacity),
                    entryBytes, payloadBytes);
        }

        public Limits {
            if (items < 1 || items > 262144 || fluids < 1 || fluids > 262144
                    || entryBytes < 1024 || entryBytes > FrozenKey.MAX_BYTES
                    || payloadBytes < 1048576 || payloadBytes > 536870912) {
                throw new IllegalArgumentException("统一盘容量描述非法");
            }
        }
    }
    private final Thread ownerThread = Thread.currentThread();
    public final UUID worldId, diskId, owner;
    public final Limits limits;
    public final ResourceTable items, fluids;
    private int payloadBytes;
    private final long[] magicAmounts = new long[MagicResourceKind.values().length];
    private final long[] savedMagicAmounts = new long[MagicResourceKind.values().length];
    private final Map<ResourceLocation, Long> essentiaAmounts = new LinkedHashMap<>();
    private final Map<ResourceLocation, Long> savedEssentiaAmounts = new LinkedHashMap<>();

    public UnifiedDiskCore(UUID worldId, UUID diskId, UUID owner, Limits limits) {
        this.worldId = worldId;
        this.diskId = diskId;
        this.owner = owner;
        this.limits = limits;
        long epoch = UUID.randomUUID().getMostSignificantBits();
        items = new ResourceTable(limits.items, epoch);
        fluids = new ResourceTable(limits.fluids, epoch);
    }

    public void checkThread() {
        if (Thread.currentThread() != ownerThread) throw new IllegalStateException("统一盘库存仅允许拥有线程访问");
    }

    public ResourceTable table(FrozenKey.Kind kind) { return kind == FrozenKey.Kind.ITEM ? items : fluids; }
    public boolean dirty() {
        checkThread();
        return items.dirty() || fluids.dirty()
                || !Arrays.equals(magicAmounts, savedMagicAmounts)
                || !essentiaAmounts.equals(savedEssentiaAmounts);
    }
    public int payloadBytes() { return payloadBytes; }

    /** 该魔法资源的当前库存；与物品、流体分开计量。 */
    public long magicAmount(MagicResourceKind kind) {
        checkThread();
        return magicAmounts[kind.ordinal()];
    }

    /** 单条目上界由资源自身决定；原生接口只在各自的边界显式分段。 */
    public long magicCapacity(MagicResourceKind kind) {
        checkThread();
        return kind.capacity();
    }

    public long insertMagic(MagicResourceKind kind, long amount, boolean perform) {
        checkThread();
        if (amount <= 0) return 0;
        int index = kind.ordinal();
        long accepted = Math.min(amount, magicCapacity(kind) - magicAmounts[index]);
        if (accepted <= 0) return 0;
        if (perform) magicAmounts[index] += accepted;
        return accepted;
    }

    public long extractMagic(MagicResourceKind kind, long amount, boolean perform) {
        checkThread();
        if (amount <= 0) return 0;
        int index = kind.ordinal();
        long taken = Math.min(amount, magicAmounts[index]);
        if (perform) magicAmounts[index] -= taken;
        return taken;
    }

    /** 从存档恢复；长度不符或为负都视为损坏，由调用方拒绝加载。 */
    public void restoreMagic(long[] amounts) {
        if (amounts == null || amounts.length != magicAmounts.length) {
            throw new IllegalArgumentException("统一盘魔法资源记录长度非法");
        }
        for (int index = 0; index < amounts.length; index++) {
            if (amounts[index] < 0) throw new IllegalArgumentException("统一盘魔法资源数量非法");
            magicAmounts[index] = amounts[index];
            savedMagicAmounts[index] = amounts[index];
        }
    }

    public long[] magicSnapshot() {
        checkThread();
        return magicAmounts.clone();
    }

    public void acknowledgeMagic(long[] amounts) {
        checkThread();
        if (amounts == null || amounts.length != savedMagicAmounts.length) return;
        System.arraycopy(amounts, 0, savedMagicAmounts, 0, amounts.length);
    }

    /** 当前盘内按要素键存储的源质快照；不可变且按要素键字典序排列。 */
    public Map<ResourceLocation, Long> essentiaSnapshot() {
        checkThread();
        if (essentiaAmounts.isEmpty()) return Map.of();
        return Collections.unmodifiableMap(new TreeMap<>(essentiaAmounts));
    }

    public long essentiaAmount(ResourceLocation aspectId) {
        checkThread();
        if (aspectId == null) return 0L;
        return essentiaAmounts.getOrDefault(aspectId, 0L);
    }

    public long totalEssentia() {
        checkThread();
        long total = 0L;
        for (long value : essentiaAmounts.values()) {
            long sum = total + value;
            if (sum < 0L) return Long.MAX_VALUE;
            total = sum;
        }
        return total;
    }

    /**
     * 写入指定要素的源质，返回实际接受的数量。
     *
     * @param simulate {@code true} 时仅模拟不修改库存；{@code false} 时实际写入
     */
    public long insertEssentia(ResourceLocation aspectId, long amount, long maxCapacity, boolean simulate) {
        checkThread();
        if (aspectId == null || amount <= 0L || maxCapacity <= 0L) return 0L;
        long current = essentiaAmounts.getOrDefault(aspectId, 0L);
        if (current == 0L && essentiaAmounts.size() >= MAX_ESSENTIA_ASPECTS) return 0L;
        long total = totalEssentia();
        long freeTotal = maxCapacity > total ? maxCapacity - total : 0L;
        long freeAspect = Long.MAX_VALUE - current;
        long accepted = Math.min(amount, Math.min(freeTotal, freeAspect));
        if (accepted <= 0L) return 0L;
        if (!simulate) {
            essentiaAmounts.put(aspectId, current + accepted);
        }
        return accepted;
    }

    /**
     * 取出指定要素的源质，返回实际取出的数量。
     *
     * @param simulate {@code true} 时仅模拟不修改库存；{@code false} 时实际扣减
     */
    public long extractEssentia(ResourceLocation aspectId, long amount, boolean simulate) {
        checkThread();
        if (aspectId == null || amount <= 0L) return 0L;
        long current = essentiaAmounts.getOrDefault(aspectId, 0L);
        long taken = Math.min(amount, current);
        if (taken <= 0L) return 0L;
        if (!simulate) {
            if (taken == current) {
                essentiaAmounts.remove(aspectId);
            } else {
                essentiaAmounts.put(aspectId, current - taken);
            }
        }
        return taken;
    }

    /** 从存档恢复多要素源质库存；非法键或非正数视为损坏。 */
    public void restoreEssentia(Map<ResourceLocation, Long> amounts) {
        if (amounts == null || amounts.size() > MAX_ESSENTIA_ASPECTS) {
            throw new IllegalArgumentException("统一盘源质记录非法");
        }
        essentiaAmounts.clear();
        savedEssentiaAmounts.clear();
        for (Map.Entry<ResourceLocation, Long> entry : amounts.entrySet()) {
            ResourceLocation key = entry.getKey();
            Long value = entry.getValue();
            if (key == null || value == null || value <= 0L) {
                throw new IllegalArgumentException("统一盘源质条目非法: " + key + "=" + value);
            }
            essentiaAmounts.put(key, value);
            savedEssentiaAmounts.put(key, value);
        }
    }

    public void acknowledgeEssentia(Map<ResourceLocation, Long> amounts) {
        checkThread();
        savedEssentiaAmounts.clear();
        if (amounts == null || amounts.isEmpty()) return;
        for (Map.Entry<ResourceLocation, Long> entry : amounts.entrySet()) {
            ResourceLocation key = entry.getKey();
            Long value = entry.getValue();
            if (key != null && value != null && value > 0L) {
                savedEssentiaAmounts.put(key, value);
            }
        }
    }

    public long goetySouls() { return magicAmount(MagicResourceKind.SOUL); }

    public long insertGoetySouls(long amount, boolean perform) {
        return insertMagic(MagicResourceKind.SOUL, amount, perform);
    }

    public long extractGoetySouls(long amount, boolean perform) {
        return extractMagic(MagicResourceKind.SOUL, amount, perform);
    }

    public void restoreGoetySouls(long amount) {
        if (amount < 0) throw new IllegalArgumentException("统一盘灵魂数量非法");
        magicAmounts[MagicResourceKind.SOUL.ordinal()] = amount;
        savedMagicAmounts[MagicResourceKind.SOUL.ordinal()] = amount;
    }

    public void acknowledgeGoetySouls(long amount) {
        checkThread();
        if (amount == magicAmounts[MagicResourceKind.SOUL.ordinal()]) {
            savedMagicAmounts[MagicResourceKind.SOUL.ordinal()] = amount;
        }
    }

    public long insert(FrozenKey key, long amount, boolean perform) {
        checkThread();
        if (!key.stored()) throw new IllegalArgumentException("查询身份不能作为库存模板");
        ResourceTable table = table(key.kind());
        int slot = table.exactSlot(key);
        boolean newKey = slot < 0;
        if (newKey && (key.payloadBytes() > limits.entryBytes || key.payloadBytes() > limits.payloadBytes - payloadBytes)) return 0;
        long accepted = table.insert(key, slot, amount, perform);
        if (perform && accepted > 0 && newKey) payloadBytes += key.payloadBytes();
        return accepted;
    }

    public long insertItem(ItemStack source, long amount, boolean perform) {
        checkThread();
        if (amount <= 0 || source.isEmpty()) return 0;
        source = ItemStackUtils.normalizeEmptyTag(source);
        if (FrozenKey.plainItem(source)) {
            int slot = items.plainSlot(source.getItem());
            return slot >= 0 ? items.insertExisting(slot, amount, perform)
                    : items.canCreate() ? insert(FrozenKey.item(source), amount, perform) : 0;
        }
        FrozenKey query = FrozenKey.ephemeralQueryItem(source);
        int slot = items.exactSlot(query);
        if (slot >= 0) return items.insertExisting(slot, amount, perform);
        return insert(query.freezeItem(source), amount, perform);
    }

    public long insertFluid(FluidStack source, long amount, boolean perform) {
        checkThread();
        if (amount <= 0 || source.isEmpty()) return 0;
        if (source.getTag() == null) {
            int slot = fluids.plainSlot(source.getFluid());
            return slot >= 0 ? fluids.insertExisting(slot, amount, perform)
                    : fluids.canCreate() ? insert(FrozenKey.fluid(source), amount, perform) : 0;
        }
        FrozenKey query = FrozenKey.ephemeralQueryFluid(source);
        int slot = fluids.exactSlot(query);
        if (slot >= 0) return fluids.insertExisting(slot, amount, perform);
        return insert(query.freezeFluid(source), amount, perform);
    }

    public long extract(FrozenKey.Kind kind, int slot, long amount, boolean perform) {
        checkThread();
        if (slot < 0) return 0;
        ResourceTable table = table(kind);
        FrozenKey key = table.key(slot);
        long taken = table.extract(slot, amount, perform);
        if (perform && taken > 0 && table.key(slot) == null) payloadBytes -= key.payloadBytes();
        return taken;
    }

    public void restorePayloadSize(int bytes) {
        if (bytes < 0 || bytes > limits.payloadBytes) throw new IllegalArgumentException("统一盘载荷总量非法");
        payloadBytes = bytes;
    }
}
