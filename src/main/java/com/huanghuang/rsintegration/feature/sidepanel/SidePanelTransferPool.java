package com.huanghuang.rsintegration.feature.sidepanel;

import java.util.IdentityHashMap;
import java.util.Map;

/** 全服所有大行传输共享一个有界缓存。最后一个读者退出时立即释放。 */
final class SidePanelTransferPool {
    private static final Map<RSSidePanelDeltaPacket.Entry, Payload> active = new IdentityHashMap<>();
    private static int used;
    static final class Payload {
        final RSSidePanelDeltaPacket.Entry row;
        final byte[] bytes;
        int readers;
        Payload(RSSidePanelDeltaPacket.Entry row) { this.row = row; bytes = row.uncachedBytes(); }
        void release() {
            if (--readers == 0 && active.remove(row) == this) used -= bytes.length;
        }
    }

    static Payload acquire(RSSidePanelDeltaPacket.Entry row) {
        var existing = active.get(row);
        if (existing == null) {
            if (used + row.wireSize() > SidePanelWireLimits.MAX_ROW_BYTES) return null;
            existing = new Payload(row);
            if (used + existing.bytes.length > SidePanelWireLimits.MAX_ROW_BYTES) return null;
            used += existing.bytes.length;
            active.put(row, existing);
        }
        existing.readers++;
        return existing;
    }
    private SidePanelTransferPool() {}
}
