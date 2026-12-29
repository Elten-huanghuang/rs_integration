package com.huanghuang.rsintegration.crafting.runtime;

import com.huanghuang.rsintegration.crafting.graph.ConcurrentNodeExecutor;
import com.huanghuang.rsintegration.crafting.graph.MaterialBroker;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.NodeAdmissionCoordinator;
import com.huanghuang.rsintegration.crafting.graph.OperationExecutionKernel;
import com.huanghuang.rsintegration.crafting.graph.OutputDeclaration;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageSession;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 原生任务只通过已归属的真实实物回调进入原有图 Broker。 */
final class PatternNodeWorker implements ConcurrentNodeExecutor.Worker {
    private final OwnedPatternTasks.Claim claim;
    private final RefinedStorageSession session;
    private final ServerPlayer owner;
    private final OutputDeclaration output;
    private final NodeAdmissionCoordinator.Admission admission;
    private final NodeAdmissionCoordinator admissions;
    private final OperationExecutionKernel.Session operation;
    private boolean closed;
    private int seenConfirmed;
    private boolean seenRegistered;

    PatternNodeWorker(OwnedPatternTasks.Claim claim, RefinedStorageSession session, ServerPlayer owner,
                      OutputDeclaration output, NodeAdmissionCoordinator.Admission admission,
                      NodeAdmissionCoordinator admissions, OperationExecutionKernel.Session operation) {
        this.claim = claim;
        this.session = session;
        this.owner = owner;
        this.output = output;
        this.admission = admission;
        this.admissions = admissions;
        this.operation = operation;
    }

    @Override
    public ConcurrentNodeExecutor.Observation observe() {
        if (claim.unknown() || claim.cancelled() || claim.cancelRequested()) return ConcurrentNodeExecutor.Observation.FAILED;
        if (claim.nativeCompleted()) {
            if (claim.published() == claim.quantity()) return ConcurrentNodeExecutor.Observation.SUCCEEDED;
            if (!claim.hasPending()) return ConcurrentNodeExecutor.Observation.FAILED;
        }
        return ConcurrentNodeExecutor.Observation.WORKING;
    }

    @Override
    public boolean hasPendingPublications() {
        return claim.hasPending();
    }

    void publish(MaterialBroker broker, BooleanSupplier allowed, Consumer<ItemStack> onPublished) {
        var source = new MaterialSource.ProducerOutput(output.id());
        // 预算不足时原生归属仍持有实物，不能先清空再等下一个 tick 发布。
        while (allowed.getAsBoolean() && claim.hasPending()) {
            ItemStack[] moved = new ItemStack[1];
            if (!claim.publishNext(stack -> {
                broker.publishActual(source, output.material(), stack);
                moved[0] = stack;
            })) break;
            if (moved[0] != null) onPublished.accept(moved[0]);
        }
    }

    OutputDeclaration output() { return output; }

    boolean consumeProgressSignal() {
        int confirmed = claim.confirmed();
        boolean registered = claim.isRegistered();
        boolean changed = confirmed != seenConfirmed || registered != seenRegistered;
        seenConfirmed = confirmed;
        seenRegistered = registered;
        return changed;
    }

    ConcurrentNodeExecutor.CompletionStatus complete() {
        if (closed) return ConcurrentNodeExecutor.CompletionStatus.FAILED;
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
        if (claim.nativeCompleted() && claim.published() == claim.quantity()) return;
        claim.requestCancel();
        // 尚未登记时只设置取消意图；专属原生管理器在登记后处理。
        session.cancelPatternTask(owner, claim);
    }

    @Override
    public void cleanupFailure() {
        try {
            stopDispatch();
        } finally {
            if (!closed) {
                closed = true;
                try { admissions.settleMaterialOnce(admission); } finally { operation.close(); }
            }
        }
    }

    void parentSettled() {
        claim.parentSettled();
    }

    String failureReason() {
        return claim.unknown() ? "原生样板材料或任务结果不明，停止且不重发"
                : claim.cancelled() || claim.cancelRequested() ? "原生样板任务已取消或待安全结算"
                : "原生样板未交付所需实际产物";
    }
}
