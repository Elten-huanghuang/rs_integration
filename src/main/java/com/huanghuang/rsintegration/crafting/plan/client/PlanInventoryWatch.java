package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryWatchPacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PreviewInventoryModel;
import javax.annotation.Nullable;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 管理当前窗口的服务端库存订阅；重同步时用新订阅编号替换旧订阅。 */
public final class PlanInventoryWatch {
    private final LongSupplier nextWatchId;
    private final Consumer<PlanInventoryWatchPacket> send;
    private PlanInventoryClientState state;

    PlanInventoryWatch(LongSupplier nextWatchId, Consumer<PlanInventoryWatchPacket> send) {
        this.nextWatchId = nextWatchId;
        this.send = send;
    }

    void tick(PlanResponse plan, long requestId, boolean enabled) {
        if (!enabled || !plan.supportsLiveInventory()) return;
        if (state != null && state.needsResync()) close();
        if (state != null) return;
        state = new PlanInventoryClientState(requestId, nextWatchId.getAsLong(), plan);
        send.accept(new PlanInventoryWatchPacket(state.requestId, state.watchId, true));
    }

    @Nullable PlanInventoryClientState accept(PlanInventoryUpdatePacket packet) {
        return state != null && state.accept(packet) ? state : null;
    }

    @Nullable PreviewInventoryModel.Status status() {
        return state == null ? null : state.status();
    }

    void close() {
        if (state == null) return;
        var previous = state;
        state = null;
        send.accept(new PlanInventoryWatchPacket(previous.requestId, previous.watchId, false));
    }
}
