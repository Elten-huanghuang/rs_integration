package com.huanghuang.rsintegration.crafting.endpoint;

import java.util.function.Supplier;

/** 区分任务产物入网与 RSI 已持有资源的内部写回。 */
public final class InternalStorageWrite {
    private static final ThreadLocal<Integer> INTERNAL = new ThreadLocal<>();

    private InternalStorageWrite() {}

    public static boolean active() {
        return INTERNAL.get() != null;
    }

    /** RSI 已持有资源的退款、恢复和最终写回；嵌套调用、异常返回都恢复原来的隔离层数。 */
    public static <T> T run(Supplier<T> writeback) {
        Integer previous = INTERNAL.get();
        INTERNAL.set(previous == null ? 1 : previous + 1);
        try {
            return writeback.get();
        } finally {
            if (previous == null) INTERNAL.remove();
            else INTERNAL.set(previous);
        }
    }
}
