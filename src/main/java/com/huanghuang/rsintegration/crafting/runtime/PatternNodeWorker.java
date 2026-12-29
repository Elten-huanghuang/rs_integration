package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternNativeAdmission;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageSession;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import javax.annotation.Nullable;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 先等待统一原生计算准入；只有已归属真实任务的实物才进入原有图 Broker。 */
final class PatternNodeWorker implements ConcurrentNodeExecutor.Worker {
    private final Supplier<OwnedPatternTasks.Claim> startClaim;
    private final RefinedStorageSession session;
    private final ServerPlayer owner;
    private final PatternLeaf leaf;
    private final OutputDeclaration output;
    private final NodeAdmissionCoordinator.Admission admission;
    private final NodeAdmissionCoordinator admissions;
    private final OperationExecutionKernel.Session operation;
    private final UUID nonce;
    private final BooleanSupplier stillCurrent;
    @Nullable private OwnedPatternTasks.Claim claim;
    @Nullable private PatternNativeAdmission.Handle queued;
    private boolean waiting = true;
    private boolean committed;
    private boolean closed;
    @Nullable private String failure;
    private int seenConfirmed;
    private boolean seenRegistered;
    private boolean seenWaiting = true;

    PatternNodeWorker(Supplier<OwnedPatternTasks.Claim> startClaim, RefinedStorageSession session, ServerPlayer owner,
                      PatternLeaf leaf, OutputDeclaration output, NodeAdmissionCoordinator.Admission admission,
                      NodeAdmissionCoordinator admissions, OperationExecutionKernel.Session operation,
                      UUID nonce, BooleanSupplier stillCurrent) {
        this.startClaim = startClaim;
        this.session = session;
        this.owner = owner;
        this.leaf = leaf;
        this.output = output;
        this.admission = admission;
        this.admissions = admissions;
        this.operation = operation;
        this.nonce = nonce;
        this.stillCurrent = stillCurrent;
    }

    void waiting(PatternNativeAdmission.Handle handle) {
        if (waiting && !closed) queued = handle;
        else handle.cancel();
    }

    /** 只从共享队列真正准入的服务端回调中调用，避免跨 tick 预借计算额度。 */
    void admitted() {
        if (!waiting || closed) return;
        waiting = false;
        queued = null;
        try {
            if (!stillCurrent.getAsBoolean() || !operation.commit(() -> true)) {
                failure = "原生委托准入期间父任务已过期，未启动";
                closeResources();
                return;
            }
            admissions.commit(admission); // 原生叶没有普通初料。
            committed = true;
            if (!operation.tryStart(() -> {
                claim = startClaim.get();
                return claim != null;
            })) {
                failure = "同网联合原料或原生证书复验不通过，未启动且不重发";
                closeResources();
            }
        } catch (RuntimeException | LinkageError failureThrown) {
            failure = "原生委托准入或启动结果不明，不自动重派";
            RsiCore.LOGGER.error("[RSI-Pattern] 原生委托准入异常: {}", nonce, failureThrown);
            try { stopDispatch(); } finally { closeResources(); }
        }
    }

    /** 队列过期或撤销仅终止本次尚未发生的启动，不转为普通重试。 */
    void discarded() {
        if (!waiting || closed) return;
        waiting = false;
        queued = null;
        failure = "等待原生合成计算额度已取消或超时，未启动";
        closeResources();
    }

    @Override
    public ConcurrentNodeExecutor.Observation observe() {
        if (waiting && !closed) return ConcurrentNodeExecutor.Observation.WORKING;
        var active = claim;
        if (failure != null || active == null || active.unknown() || active.cancelled() || active.cancelRequested()) {
            return ConcurrentNodeExecutor.Observation.FAILED;
        }
        if (active.nativeCompleted()) {
            if (active.published() == active.quantity()) return ConcurrentNodeExecutor.Observation.SUCCEEDED;
            if (!active.hasPending()) return ConcurrentNodeExecutor.Observation.FAILED;
        }
        return ConcurrentNodeExecutor.Observation.WORKING;
    }

    @Override
    public boolean hasPendingPublications() {
        return !closed && claim != null && claim.hasPending();
    }

    void publish(MaterialBroker broker, BooleanSupplier allowed, Consumer<ItemStack> onPublished) {
        var active = claim;
        if (active == null || closed) return;
        var source = new MaterialSource.ProducerOutput(output.id());
        // 预算不足时原生归属仍持有实物，不能先清空再等下一个 tick 发布。
        while (allowed.getAsBoolean() && active.hasPending()) {
            ItemStack[] moved = new ItemStack[1];
            if (!active.publishNext(stack -> {
                broker.publishActual(source, output.material(), stack);
                moved[0] = stack;
            })) break;
            if (moved[0] != null) onPublished.accept(moved[0]);
        }
    }

    OutputDeclaration output() { return output; }

    boolean consumeProgressSignal() {
        int confirmed = claim == null ? 0 : claim.confirmed();
        boolean registered = claim != null && claim.isRegistered();
        boolean changed = confirmed != seenConfirmed || registered != seenRegistered || waiting != seenWaiting;
        seenConfirmed = confirmed;
        seenRegistered = registered;
        seenWaiting = waiting;
        return changed;
    }

    Component monitorDetail() {
        var active = claim;
        String key;
        if (active == null) key = waiting ? "rsi.monitor.native.wait_budget" : "rsi.monitor.native.not_started";
        else if (active.unknown()) key = "rsi.monitor.native.unknown";
        else if (active.cancelRequested() || active.cancelled()) key = "rsi.monitor.native.cancel_pending";
        else if (!active.isRegistered()) key = "rsi.monitor.native.wait_registration";
        else if (active.nativeCompleted()) {
            key = active.published() == active.quantity() ? "rsi.monitor.native.received"
                    : "rsi.monitor.native.wait_delivery";
        } else key = "rsi.monitor.native.crafting";
        return Component.translatable(key, active == null ? 0 : active.published(), leaf.amount());
    }

    ConcurrentNodeExecutor.CompletionStatus complete() {
        if (closed || claim == null) return ConcurrentNodeExecutor.CompletionStatus.FAILED;
        try {
            var result = operation.complete(() -> claim.nativeCompleted() && !claim.unknown()
                    && !claim.cancelRequested() && claim.published() == claim.quantity(),
                    () -> admissions.settleMaterialOnce(admission));
            return result == OperationExecutionKernel.CompletionResult.SUCCEEDED
                    ? ConcurrentNodeExecutor.CompletionStatus.SUCCEEDED : ConcurrentNodeExecutor.CompletionStatus.FAILED;
        } finally {
            closed = true;
            operation.close();
        }
    }

    @Override
    public void stopDispatch() {
        if (waiting) {
            var handle = queued;
            try {
                if (handle != null) handle.cancel();
            } finally {
                // 防御队列已移除但没有回调的撤销；此刻还没有原生 Claim。
                discarded();
            }
        }
        var active = claim;
        if (active == null || active.nativeCompleted() && active.published() == active.quantity()) return;
        active.requestCancel();
        // 尚未登记时只设置取消意图；专属原生管理器在登记后处理。
        session.cancelPatternTask(owner, active);
    }

    @Override
    public void cleanupFailure() {
        try {
            stopDispatch();
        } finally {
            closeResources();
        }
    }

    private void closeResources() {
        if (closed) return;
        closed = true;
        try {
            if (committed) admissions.settleMaterialOnce(admission);
            else admissions.releaseMaterial(admission);
        } finally {
            operation.close();
        }
    }

    void parentSettled() {
        if (claim != null) claim.parentSettled();
    }

    String failureReason() {
        if (failure != null) return failure;
        if (claim == null) return "原生委托未启动";
        return claim.unknown() ? "原生样板材料或任务结果不明，停止且不重发"
                : claim.cancelled() || claim.cancelRequested() ? "原生样板任务已取消或待安全结算"
                : "原生样板未交付所需实际产物";
    }
}
