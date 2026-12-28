package com.huanghuang.rsintegration.feature.sidepanel.client;

import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelDeltaPacket;
import com.huanghuang.rsintegration.feature.sidepanel.RSSidePanelFragmentPacket;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

import java.util.BitSet;

/** 只负责同一连接单行的物理重组，校验并返回解码结果，由当前会话决定如何发布。 */
final class SidePanelFragmentInbox {
    enum State { IGNORED, PROGRESS, RETRY, COMPLETE }
    record Result(State state, RSSidePanelDeltaPacket.Entry row) {}
    private static final Result IGNORED = new Result(State.IGNORED, null);
    private static final Result RETRY = new Result(State.RETRY, null);
    private static final Result PROGRESS = new Result(State.PROGRESS, null);

    private static RSSidePanelFragmentPacket first;
    private static byte[] body;
    private static final BitSet parts = new BitSet();
    private static long lastProgress, finishedGeneration, finishedTransfer;

    private SidePanelFragmentInbox() {}

    static boolean incomplete() { return first != null; }

    static void clear() {
        drop();
        finishedGeneration = finishedTransfer = 0;
    }

    private static void drop() { first = null; body = null; parts.clear(); }

    static boolean expire(long now) {
        if (first == null || now - lastProgress <= 15_000L) return false;
        drop();
        return true;
    }

    static Result accept(RSSidePanelFragmentPacket p, long now) {
        if (p.generation == finishedGeneration && p.transfer <= finishedTransfer) return IGNORED;
        if (first != null && (p.generation != first.generation || p.transfer != first.transfer)) {
            if (p.generation < first.generation || p.generation == first.generation && p.transfer < first.transfer) return IGNORED;
            boolean lost = p.generation == first.generation;
            drop();
            if (lost) return RETRY;
        }
        if (first == null) { first = p; body = new byte[p.size]; }
        if (p.size != first.size || p.snapshot != first.snapshot || p.quickFirst != first.quickFirst || p.page != first.page
                || p.pages != first.pages || p.slots != first.slots || !p.name.equals(first.name)) {
            drop();
            return RETRY;
        }
        int index = p.offset / RSSidePanelFragmentPacket.PART;
        if (parts.get(index)) return IGNORED;
        p.copyPart(body);
        parts.set(index);
        lastProgress = now;
        if (parts.cardinality() != (body.length + RSSidePanelFragmentPacket.PART - 1) / RSSidePanelFragmentPacket.PART) return PROGRESS;
        var buffer = new FriendlyByteBuf(Unpooled.wrappedBuffer(body));
        drop();
        try {
            var row = RSSidePanelDeltaPacket.decodeRow(buffer);
            if (buffer.isReadable() || row.stack.isEmpty()) return RETRY;
            finishedGeneration = p.generation;
            finishedTransfer = p.transfer;
            return new Result(State.COMPLETE, row);
        } catch (RuntimeException invalid) {
            return RETRY;
        } finally { buffer.release(); }
    }
}
