package com.huanghuang.rsintegration.feature.pattern.guard;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.UUID;

/** 所有原生 create 共享一条服务端准入队列。许可只在同步准入回调本线程内消费一次。 */
public final class PatternNativeAdmission {
    @FunctionalInterface
    public interface Handle { void cancel(); }
    @FunctionalInterface
    public interface Dispatcher {
        @Nullable Handle enqueue(UUID player, UUID nodeNonce, Runnable admitted, Runnable discarded);
    }

    private static volatile Dispatcher dispatcher = (player, nonce, admitted, discarded) -> null;
    private static final ThreadLocal<Slot> CURRENT = new ThreadLocal<>();
    private PatternNativeAdmission() {}

    public static void install(Dispatcher installed) { dispatcher = Objects.requireNonNull(installed); }

    /** 只排入原队列；尚未入队时返回 null，不代表原生启动失败。 */
    @Nullable
    public static Handle enqueue(UUID player, UUID nodeNonce, Runnable admitted, Runnable discarded) {
        return dispatcher.enqueue(player, nodeNonce, admitted, discarded);
    }

    public static Slot openSlot() {
        if (CURRENT.get() != null) throw new IllegalStateException("nested native admission");
        var slot = new Slot();
        CURRENT.set(slot);
        return slot;
    }

    public static boolean consume() {
        var slot = CURRENT.get();
        if (slot == null || slot.consumed) return false;
        slot.consumed = true;
        return true;
    }

    public static void recordCalculation(long elapsedNanos) {
        var slot = CURRENT.get();
        if (slot != null && slot.consumed) slot.calculationNanos = Math.max(0L, elapsedNanos);
    }

    public static final class Slot implements AutoCloseable {
        private Slot() {}
        private boolean consumed;
        private long calculationNanos = -1L;
        public boolean consumed() { return consumed; }
        public long calculationNanos() { return calculationNanos; }

        @Override public void close() {
            if (CURRENT.get() != this) throw new IllegalStateException("misplaced native admission");
            CURRENT.remove();
        }
    }
}
