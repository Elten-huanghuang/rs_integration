package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.network.FriendlyByteBuf;
import java.util.LinkedHashMap;
import java.util.function.Consumer;

/** 所有网络的多读者快照页和新身份共用字节总额；计数/移除直接写，不进缓存。 */
final class SidePanelWireCache {
    static final int MAX_BYTES = 512 * 1024;
    static final int MAX_KEYS = 256;
    private static final long IDLE_NANOS = 1_000_000_000L;
    private static final LinkedHashMap<Object, byte[]> recent = new LinkedHashMap<>(32, .75f, true);
    private static long lastWrite;
    private static int bytes;

    private SidePanelWireCache() {}

    static synchronized void write(Object body, FriendlyByteBuf out, Consumer<FriendlyByteBuf> encoder) {
        byte[] hit = recent.get(body);
        lastWrite = System.nanoTime();
        if (hit != null) { out.writeBytes(hit); return; }
        int start = out.writerIndex();
        encoder.accept(out);
        int size = out.writerIndex() - start;
        if (size > SidePanelWireLimits.PAGE_BYTES + 2048) return;
        while (bytes + size > MAX_BYTES || recent.size() >= MAX_KEYS) {
            var it = recent.entrySet().iterator();
            bytes -= it.next().getValue().length;
            it.remove();
        }
        byte[] data = new byte[size];
        out.getBytes(start, data);
        recent.put(body, data);
        bytes += size;
    }

    static synchronized boolean contains(Object page) { return recent.containsKey(page); }

    static synchronized void expire(long now) {
        if (!recent.isEmpty() && now - lastWrite >= IDLE_NANOS) clear();
    }

    static synchronized void clear() {
        recent.clear();
        bytes = 0;
    }
}
