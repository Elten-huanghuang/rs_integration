package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.function.Function;

/**
 * 将网络级最新增量换算为单个玩家要发送的增量计划。
 *
 * <p>先选定最终槽位集合，再生成移除、更新和新增，避免淘汰本批刚加入的条目。
 * 发送量由槽位上限约束，大批新增也无需重新读取完整存储。</p>
 */
public final class SidePanelDeltaPolicy {
    private SidePanelDeltaPolicy() {}

    public record Plan(List<RSSidePanelDeltaPacket.Entry> entries,
                       Map<UUID, Long> tracked) {
        public Plan {
            entries = List.copyOf(entries);
            tracked = new LinkedHashMap<>(tracked);
        }
    }

    /** 按时间倒序、同时间戳按稳定 ID 升序排列（值越小优先级越高，越先保留）。 */
    public static int compareNewestFirst(long timestampA, UUID idA, long timestampB, UUID idB) {
        int timeCmp = Long.compare(timestampB, timestampA);
        if (timeCmp != 0) return timeCmp;
        if (idA == idB) return 0;
        if (idA == null) return 1;
        if (idB == null) return -1;
        return idA.compareTo(idB);
    }

    public static Plan plan(Map<UUID, RSSidePanelDeltaPacket.Entry> pending,
                            Map<UUID, Long> tracked,
                            int limit,
                            Function<UUID, ItemStack> removalStack) {
        int effectiveLimit = Math.max(0, limit);
        if (pending.isEmpty() && tracked.size() <= effectiveLimit) {
            return new Plan(List.of(), tracked);
        }
        Map<UUID, RSSidePanelDeltaPacket.Entry> removals = new LinkedHashMap<>();
        Map<UUID, RSSidePanelDeltaPacket.Entry> updates = new LinkedHashMap<>();
        Comparator<RSSidePanelDeltaPacket.Entry> newestFirst =
                (a, b) -> compareNewestFirst(a.timestamp, a.stackId, b.timestamp, b.stackId);
        PriorityQueue<RSSidePanelDeltaPacket.Entry> newestAdditions =
                effectiveLimit == 0 ? null
                        : new PriorityQueue<>(Math.max(1, effectiveLimit), newestFirst.reversed());

        for (RSSidePanelDeltaPacket.Entry entry : pending.values()) {
            if (entry == null || entry.stackId == null) continue;
            if (tracked.containsKey(entry.stackId)) {
                if (entry.stack.getCount() <= 0) removals.put(entry.stackId, entry);
                else updates.put(entry.stackId, entry);
            } else if (entry.stack.getCount() > 0 && newestAdditions != null) {
                if (newestAdditions.size() < effectiveLimit) {
                    newestAdditions.add(entry);
                } else if (newestFirst.compare(entry, newestAdditions.peek()) < 0) {
                    newestAdditions.poll();
                    newestAdditions.add(entry);
                }
            }
        }
        LinkedHashMap<UUID, Long> nextTracked = new LinkedHashMap<>(tracked);
        List<RSSidePanelDeltaPacket.Entry> removalEntries = new ArrayList<>();
        // 先移除归零和消失的槽位，给新增条目腾出客户端空间。
        for (RSSidePanelDeltaPacket.Entry entry : removals.values()) {
            nextTracked.remove(entry.stackId);
            removalEntries.add(entry);
        }

        List<RSSidePanelDeltaPacket.Entry> additionEntries =
                newestAdditions == null ? new ArrayList<>() : new ArrayList<>(newestAdditions);
        additionEntries.sort(newestFirst);

        if (effectiveLimit == 0) {
            for (UUID stackId : List.copyOf(nextTracked.keySet())) {
                nextTracked.remove(stackId);
                updates.remove(stackId);
                removalEntries.add(evictionEntry(stackId, removalStack));
            }
            return new Plan(removalEntries, nextTracked);
        }

        // 只在旧集合里选择淘汰对象。仅在确实超出容量时才排序，避免无淘汰时的多余分配。
        int oldCapacity = effectiveLimit - additionEntries.size();
        int evictions = Math.max(0, nextTracked.size() - oldCapacity);
        if (evictions > 0) {
            List<UUID> victims = new ArrayList<>(nextTracked.keySet());
            victims.sort(Comparator
                    .comparingInt((UUID id) -> updates.containsKey(id) ? 1 : 0)
                    .thenComparingLong(id -> updates.containsKey(id)
                            ? updates.get(id).timestamp : nextTracked.get(id))
                    .thenComparing(UUID::compareTo));
            for (int i = 0; i < evictions; i++) {
                UUID victim = victims.get(i);
                nextTracked.remove(victim);
                updates.remove(victim);
                removalEntries.add(evictionEntry(victim, removalStack));
            }
        }
        for (RSSidePanelDeltaPacket.Entry entry : additionEntries) {
            nextTracked.put(entry.stackId, entry.timestamp);
        }

        List<RSSidePanelDeltaPacket.Entry> entries = new ArrayList<>(
                removalEntries.size() + updates.size() + additionEntries.size());
        entries.addAll(removalEntries);
        List<RSSidePanelDeltaPacket.Entry> sortedUpdates = new ArrayList<>(updates.values());
        sortedUpdates.sort(Comparator.comparingLong(
                (RSSidePanelDeltaPacket.Entry e) -> e.timestamp));
        entries.addAll(sortedUpdates);
        entries.addAll(additionEntries);
        for (RSSidePanelDeltaPacket.Entry entry : updates.values()) {
            nextTracked.put(entry.stackId, entry.timestamp);
        }
        return new Plan(entries, nextTracked);
    }

    private static RSSidePanelDeltaPacket.Entry evictionEntry(
            UUID stackId, Function<UUID, ItemStack> removalStack) {
        ItemStack stack = removalStack.apply(stackId);
        if (stack == null || stack.isEmpty()) {
            return new RSSidePanelDeltaPacket.Entry(
                    stackId, new ItemStack(Items.AIR), 0, 0L, false, 0L);
        }
        return new RSSidePanelDeltaPacket.Entry(stackId, stack, 0, 0L, false, 0L);
    }
}
