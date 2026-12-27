package com.huanghuang.rsintegration.feature.sidepanel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Last authoritative delta for each stable slot, held while a chunked snapshot is assembled. */
public final class SidePanelDeltaBuffer {
    private final Map<UUID, RSSidePanelDeltaPacket.Entry> entries = new LinkedHashMap<>();
    private boolean overflowed;

    public boolean offer(RSSidePanelDeltaPacket.Entry entry, int limit) {
        if (overflowed) return false;
        if (!entries.containsKey(entry.stackId) && entries.size() >= limit) {
            entries.clear();
            overflowed = true;
            return false;
        }
        var previous = entries.get(entry.stackId);
        if (entry.quantityOnly() && previous != null && !previous.stack.isEmpty()) {
            // 组装中收到的新增身份不能被同 UUID 的轻量数量包覆盖。
            entry = new RSSidePanelDeltaPacket.Entry(entry.stackId, previous.stack, entry.count(),
                    entry.timestamp, entry.craftable, entry.operationId);
        }
        entries.put(entry.stackId, entry);
        return true;
    }

    public List<RSSidePanelDeltaPacket.Entry> drain() {
        List<RSSidePanelDeltaPacket.Entry> result = new ArrayList<>(entries.values());
        entries.clear();
        return result;
    }

    public boolean takeOverflowed() {
        boolean result = overflowed;
        overflowed = false;
        return result;
    }

    public void clear() {
        entries.clear();
        overflowed = false;
    }
}

