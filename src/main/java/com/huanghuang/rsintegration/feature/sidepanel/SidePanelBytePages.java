package com.huanghuang.rsintegration.feature.sidepanel;

import java.util.ArrayList;
import java.util.List;

/** 同一冻结目录共享一次按真实编码长度规划的稳定页表。 */
final class SidePanelBytePages {
    final List<RSSidePanelDeltaPacket.Entry> rows;
    final int width;
    private final List<Integer> starts = new ArrayList<>();
    private int offset, bytes;

    SidePanelBytePages(List<RSSidePanelDeltaPacket.Entry> rows, int width) {
        this.rows = rows;
        this.width = width;
        starts.add(0);
    }

    boolean ready() { return offset == rows.size(); }

    int advance(int limit) {
        int start = offset;
        while (!ready() && offset - start < limit) {
            int n = rows.get(offset).wireSize();
            int used = offset - starts.get(starts.size() - 1);
            if (used != 0 && (used >= width || bytes + n > SidePanelWireLimits.PAGE_BYTES)) {
                starts.add(offset);
                bytes = 0;
            }
            bytes += n;
            offset++;
        }
        return offset - start;
    }

    // 只需确认本页边界；尚未到达末尾时不猜总页数，也不预扫其余库存。
    void prepare(int page) {
        if (page < 0 || page >= starts.size()) throw new IllegalArgumentException("无效的侧栏页");
        while (!ready() && starts.size() == page + 1) advance(1);
    }

    int declaredCount(int page) {
        return ready() && page == count() - 1 ? count() : 0;
    }

    int count() { return starts.size(); }
    int from(int page) { return starts.get(page); }
    int end(int page) { return page + 1 == count() ? rows.size() : from(page + 1); }
}
