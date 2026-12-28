package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 同一网络的所有暂离读者只记一份变动索引。按 UUID 覆盖最新序号，不持有 NBT 或占用在线读者的日志。
 * 数量变化可以合并，但读者未见过的新身份仍需发一份完整物品。
 */
final class SidePanelResumeHistory {
    private static final int MAX_IDS = 8192;
    private record Stamp(long last, long identity) {}
    private final Set<UUID> readers = new HashSet<>();
    private final Map<UUID, Stamp> changes = new LinkedHashMap<>();
    private long lostThrough;

    boolean empty() { return readers.isEmpty(); }
    List<UUID> readers() { return List.copyOf(readers); }

    void pause(UUID player, long cursor, SidePanelCatalog<RSSidePanelDeltaPacket.Entry> catalog) {
        readers.add(player);
        // 已入日志但尚未发出的行也属于此次补发范围（包括传到半途的大行）。
        if (cursor < catalog.sequence()) {
            long[] sequence = {cursor};
            catalog.read(cursor, Integer.MAX_VALUE, row -> record(++sequence[0], row));
        }
    }

    void forget(UUID player) {
        readers.remove(player);
        if (readers.isEmpty()) {
            changes.clear();
            lostThrough = 0;
        }
    }

    void record(long sequence, RSSidePanelDeltaPacket.Entry delta) {
        if (readers.isEmpty() || sequence <= lostThrough) return;
        var old = changes.get(delta.stackId);
        if (old == null && changes.size() >= MAX_IDS) {
            // 仅回退丢失过变更的读者。活跃订阅和后续关闭的读者不必重建。
            var it = changes.values().iterator();
            lostThrough = Math.max(lostThrough, it.next().last);
            it.remove();
        }
        long last = old == null ? sequence : Math.max(old.last, sequence);
        long identity = old == null ? 0 : old.identity;
        if (!delta.quantityOnly()) identity = Math.max(identity, sequence);
        changes.put(delta.stackId, new Stamp(last, identity));
    }

    boolean covers(long cursor) { return cursor >= lostThrough; }

    List<RSSidePanelDeltaPacket.Entry> replay(long cursor, SidePanelCatalog<RSSidePanelDeltaPacket.Entry> catalog) {
        var rows = new ArrayList<RSSidePanelDeltaPacket.Entry>();
        for (var item : changes.entrySet()) {
            Stamp stamp = item.getValue();
            if (stamp.last <= cursor) continue;
            UUID id = item.getKey();
            var current = catalog.get(id);
            if (current == null) rows.add(new RSSidePanelDeltaPacket.Entry(id, ItemStack.EMPTY, 0, false));
            else if (stamp.identity > cursor) rows.add(current);
            else rows.add(RSSidePanelDeltaPacket.Entry.quantity(id, current.count(), current.timestamp, current.craftable, 0));
        }
        return rows;
    }
}
