package com.huanghuang.rsintegration.crafting.recovery;

import java.util.function.BooleanSupplier;
import java.util.function.BiPredicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nullable;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 玩家离线或背包满时暂存退款；只有领取物品时才读取该玩家的记录。 */
public final class FluidRecoveryStore extends SavedData {
    private static final int MAX_CLAIM_PER_ACTION = 32;
    private static final int MAX_VISITS_PER_ACTION = 64;
    /** 按玩家和原网络索引，领取时无需扫描其他玩家的退款。 */
    private final Map<UUID, Map<String, Bucket>> pending = new LinkedHashMap<>();
    private final ListTag unowned = new ListTag();
    private final Set<UUID> processedRefundIds = new LinkedHashSet<>();
    private RefundDecisionStore refundJournal = new RefundDecisionStore();

    private static final class Bucket {
        public final Deque<CompoundTag> entries = new ArrayDeque<>();        public final Map<CompoundTag, CompoundTag> latest = new HashMap<>();
        public void add(CompoundTag entry) {            entries.addLast(entry);
            latest.put(identity(entry.getCompound("fluid")), entry);
        }

        public void removeIndex(CompoundTag entry) {            CompoundTag key = identity(entry.getCompound("fluid"));
            if (latest.get(key) == entry) latest.remove(key);
        }

        public boolean isEmpty() { return entries.isEmpty(); }    }

    public FluidRecoveryStore() { }    public FluidRecoveryStore(CompoundTag tag) {        refundJournal = new RefundDecisionStore(tag);
        for (Tag value : tag.getList("pending", Tag.TAG_COMPOUND)) {
            CompoundTag entry = ((CompoundTag) value).copy();
            if (!entry.hasUUID("owner")) {
                unowned.add(entry);
                continue;
            }
            String networkId = entry.contains("network", Tag.TAG_STRING)
                    ? entry.getString("network") : null;
            queue(entry.getUUID("owner"), networkId).add(entry);
        }
        for (Tag value : tag.getList("processedRefundIds", Tag.TAG_INT_ARRAY)) {
            int[] parts = ((IntArrayTag) value).getAsIntArray();
            if (parts.length != 4) continue;
            processedRefundIds.add(new UUID(
                    ((long) parts[0] << 32) | (parts[1] & 0xffffffffL),
                    ((long) parts[2] << 32) | (parts[3] & 0xffffffffL)));
        }
    }

    public static FluidRecoveryStore get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FluidRecoveryStore::new,
                FluidRecoveryStore::new, "rs_integration_unified_grid_fluid_recovery");
    }

    public void retain(UUID player, FluidStack fluid) {        if (fluid.isEmpty()) return;
        retainRaw(player, fluid.writeToNBT(new CompoundTag()), null);
    }

    /** 原始 NBT 也能暂存；流体模组暂时缺失时不丢掉注册名和标签。 */
    public boolean retainRaw(UUID player, CompoundTag fluid, @Nullable String networkId) {
        if (!fluid.contains("FluidName", Tag.TAG_STRING) || fluid.getInt("Amount") <= 0) {
            throw new IllegalArgumentException("无法暂存没有有效身份或数量的流体");
        }
        boolean firstForNetwork = !pending.containsKey(player)
                || !pending.get(player).containsKey(networkId);
        Bucket bucket = queue(player, networkId);
        CompoundTag identity = identity(fluid);
        int remaining = fluid.getInt("Amount");
        // 相同流体身份直接定位；大量不同 NBT 的退款也无需遍历整个队列。
        CompoundTag previous = bucket.latest.get(identity);
        if (previous != null) {
            CompoundTag stored = previous.getCompound("fluid");
            int capacity = Integer.MAX_VALUE - stored.getInt("Amount");
            if (capacity > 0) {
                int merged = Math.min(capacity, remaining);
                stored.putInt("Amount", stored.getInt("Amount") + merged);
                remaining -= merged;
            }
        }
        if (remaining > 0) {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("owner", player);
            CompoundTag remainder = fluid.copy();
            remainder.putInt("Amount", remaining);
            entry.put("fluid", remainder);
            if (networkId != null) entry.putString("network", networkId);
            bucket.add(entry);
        }
        setDirty();
        return firstForNetwork;
    }

    /** 以稳定退款 ID 入队；重放同一核对命令不会重复生成退款凭证。 */
    public boolean retainRawOnce(UUID player, CompoundTag fluid, @Nullable String networkId,
                                 UUID refundId) {
        if (refundId == null || processedRefundIds.contains(refundId)) return false;
        retainRaw(player, fluid, networkId);
        processedRefundIds.add(refundId);
        setDirty();
        return true;
    }

    @Nullable public CompoundTag refundDecisionTag(UUID attemptId) { return refundJournal.decisionTag(attemptId); }    public List<CompoundTag> refundDecisionTags() { return refundJournal.decisionTags(); }
    public boolean hasLegacyRefund(UUID attemptId) {
        return refundJournal.hasLegacyRefund(attemptId, processedRefundIds);
    }

    public boolean lockRefundDecisionTag(UUID attemptId, CompoundTag serializedDecision) {        if (!refundJournal.lock(attemptId, serializedDecision, processedRefundIds)) return false;
        setDirty();
        return true;
    }

    /** 登录或执行领取命令时最多发放 32 个物品；未发出的记录保留在世界存档。 */
    public int deliver(UUID owner, BooleanSupplier hasRoom, BiPredicate<CompoundTag, String> deliver) {        Map<String, Bucket> byNetwork = pending.get(owner);
        if (byNetwork == null) return 0;
        int claimed = 0;
        int visited = 0;
        Iterator<Map.Entry<String, Bucket>> networks = byNetwork.entrySet().iterator();
        while (networks.hasNext() && claimed < MAX_CLAIM_PER_ACTION
                && visited < MAX_VISITS_PER_ACTION
                && hasRoom.getAsBoolean()) {
            Map.Entry<String, Bucket> group = networks.next();
            Bucket bucket = group.getValue();
            int visits = Math.min(bucket.entries.size(), MAX_VISITS_PER_ACTION - visited);
            for (int index = 0; index < visits && claimed < MAX_CLAIM_PER_ACTION
                    && hasRoom.getAsBoolean(); index++) {
                visited++;
                CompoundTag entry = bucket.entries.peekFirst();
                try {
                    if (!deliver.test(entry.getCompound("fluid").copy(), group.getKey())) {
                        break;
                    }
                } catch (IllegalArgumentException invalid) {
                    bucket.entries.removeFirst();
                    bucket.entries.addLast(entry);
                    continue;
                }
                bucket.entries.removeFirst();
                bucket.removeIndex(entry);
                claimed++;
                setDirty();
            }
            if (bucket.isEmpty()) networks.remove();
        }
        if (byNetwork.isEmpty()) pending.remove(owner);
        return claimed;
    }

    private Bucket queue(UUID player, @Nullable String networkId) {
        return pending.computeIfAbsent(player, ignored -> new LinkedHashMap<>())
                .computeIfAbsent(networkId, ignored -> new Bucket());
    }

    private static CompoundTag identity(CompoundTag fluid) {
        CompoundTag identity = fluid.copy();
        identity.remove("Amount");
        return identity;
    }

    @Override public CompoundTag save(CompoundTag tag) {
        refundJournal.save(tag);
        ListTag serialized = unowned.copy();
        for (Map<String, Bucket> byNetwork : pending.values()) {
            for (Bucket bucket : byNetwork.values()) {
                for (CompoundTag entry : bucket.entries) serialized.add(entry.copy());
            }
        }
        tag.put("pending", serialized);
        ListTag refundIds = new ListTag();
        for (UUID id : processedRefundIds) {
            refundIds.add(new IntArrayTag(new int[]{
                    (int) (id.getMostSignificantBits() >>> 32),
                    (int) id.getMostSignificantBits(),
                    (int) (id.getLeastSignificantBits() >>> 32),
                    (int) id.getLeastSignificantBits()}));
        }
        tag.put("processedRefundIds", refundIds);
        return tag;
    }
}
