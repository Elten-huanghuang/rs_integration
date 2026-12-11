package com.huanghuang.rsintegration.client.ui;

/** Reusable vertical scroll & virtual-list viewport state (pure Java, zero MC dependency). */
public final class UiScroll {
    private int offset;
    private int maxOffset;

    public int offset() { return offset; }
    public int maxOffset() { return maxOffset; }
    public boolean canScroll() { return maxOffset > 0; }

    public void reset() { offset = 0; }

    public int setExtent(int contentSize, int viewportSize) {
        maxOffset = Math.max(0, contentSize - Math.max(0, viewportSize));
        offset = clamp(offset);
        return maxOffset;
    }

    public void setMaxOffset(int max) {
        maxOffset = Math.max(0, max);
        offset = clamp(offset);
    }

    public void setOffset(int value) {
        offset = clamp(value);
    }

    public boolean wheel(double delta, int step) {
        if (maxOffset <= 0 || delta == 0.0) return false;
        int before = offset;
        int shift = (int) Math.round(delta * Math.max(1, step));
        if (shift == 0) shift = delta > 0 ? 1 : -1;
        offset = clamp(offset - shift);
        return offset != before;
    }

    public void ensureVisible(int itemTop, int itemHeight, int viewportHeight) {
        if (itemTop < offset) offset = clamp(itemTop);
        else if (itemTop + itemHeight > offset + viewportHeight) {
            offset = clamp(itemTop + itemHeight - viewportHeight);
        }
    }

    /** First visible row index for fixed-height virtualized lists. */
    public int firstVisibleRow(int rowStride) {
        return rowStride <= 0 ? 0 : Math.max(0, offset / rowStride);
    }

    /** Exclusive last visible row index for fixed-height virtualized lists. */
    public int lastVisibleRow(int rowStride, int viewportHeight, int totalRows) {
        if (rowStride <= 0 || totalRows <= 0) return 0;
        return Math.min(totalRows, (offset + Math.max(0, viewportHeight) + rowStride - 1) / rowStride);
    }

    /** Scrollbar thumb [y, height] for track [trackTop, trackHeight]. */
    public int thumbHeight(int trackHeight, int minThumb) {
        if (maxOffset <= 0 || trackHeight <= minThumb) return trackHeight;
        return Math.min(trackHeight, Math.max(minThumb, trackHeight * trackHeight / (trackHeight + maxOffset)));
    }

    public int thumbY(int trackTop, int trackHeight, int thumbHeight) {
        if (maxOffset <= 0) return trackTop;
        return trackTop + (trackHeight - thumbHeight) * offset / maxOffset;
    }

    private int clamp(int value) {
        return Math.max(0, Math.min(maxOffset, value));
    }
}
