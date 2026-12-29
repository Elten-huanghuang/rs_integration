package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.huanghuang.rsintegration.storage.StorageThreadGuard;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;
import java.util.function.BooleanSupplier;

/** 确认后独立原生任务的唯一入口；实际 native task 不向规划/执行图泄露。 */
final class NativePatternTaskCommands {
    private NativePatternTaskCommands() {}

    /** null 只有在未建立持久归属、未调用 start 的前置拒绝时才返回。 */
    @Nullable
    static Claim start(INetwork network, BooleanSupplier authorityCurrent,
                       ServerPlayer player, PatternLeaf leaf, OwnerKey key) {
        StorageThreadGuard.requireServerThread(player);
        Claim claim = null;
        try {
            if (!leaf.certified() || !key.owner().equals(player.getUUID())
                    || !key.owner().equals(leaf.stamp().player())
                    || !key.network().equals(leaf.stamp().reference())
                    || !key.target().equals(leaf.target()) || key.quantity() != leaf.amount()
                    || !writeIdentitySafe(network, leaf)) return null;
            var manager = network.getCraftingManager();
            if (manager == null || manager.getClass() != CraftingManager.class
                    || !(manager instanceof PatternManagerGuard)
                    || !current(network, authorityCurrent, player, leaf, key, manager)) return null;
            var target = leaf.target().toStack();
            if (target.isEmpty()) return null;
            var prepared = NativePatternPreviewReader.prepare(network, target, leaf.amount());
            var task = prepared.task();
            var evidence = prepared.preview();
            if (task == null || evidence.status() != NativePatternPreview.Status.OK || !evidence.externalVerified()
                    || !leaf.planFingerprint().equals(evidence.planFingerprint())
                    || !leaf.external().equals(evidence.external())
                    || !(task instanceof PatternTaskAccessor accessor)
                    || accessor.rsi$getPatternNetwork() != network
                    || !current(network, authorityCurrent, player, leaf, key, manager)) return null;
            // 普通路径的物料已由统一账本先实取；这里只模拟当前原生子单的准确剩余库存。
            var simulated = NativePatternPreviewReader.simulateStock(network, leaf.external());
            if (!leaf.external().equals(simulated) || !current(network, authorityCurrent, player, leaf, key, manager)) return null;
            // 从此任何结果都保留归属，不能通过返回 null 来自动重派。
            claim = OwnedPatternTasks.prepare(key, task, network);
            if (claim == null) return null;
            if (!current(network, authorityCurrent, player, leaf, key, manager)) {
                claim.abortBeforeStart();
                return claim;
            }
            if (!claim.markStartAttempted()) return claim;
            if (!current(network, authorityCurrent, player, leaf, key, manager)) {
                claim.abortBeforeEffect();
                return claim;
            }
            // 不能用 request：会扣除不属于本单的其它原生订单量。
            // 任务私盘的初始实物是独立见证；逐来源在聚合前验证真实返回。
            var fence = NativePatternExtractionFence.initial(network, accessor, leaf.external(),
                    OwnedPatternTasks::noteUnifiedDiskUse);
            if (fence == null) {
                claim.abortBeforeEffect();
                return claim;
            }
            try (fence) {
                manager.start(task);
            } catch (RuntimeException | LinkageError failure) {
                claim.startThrew(fence.evidence());
                return claim;
            }
            var actualHolding = NativePatternPreviewReader.initialHolding(accessor);
            if (fence.uncertain() || actualHolding == null || !fence.holdingMatches(actualHolding)) {
                claim.startThrew(fence.evidence());
                return claim;
            }
            boolean fullyExtracted = fence.complete() && accessor.rsi$getToExtractInitial().isEmpty()
                    && accessor.rsi$getToExtractInitialFluids().isEmpty()
                    && leaf.external().equals(actualHolding)
                    && current(network, authorityCurrent, player, leaf, key, manager);
            // 已知短取或启动期间撤权：不重派，不自动补抽，登记后只取消己有 UUID。
            finishObservedStart(claim, fence, fullyExtracted);
            return claim;
        } catch (RuntimeException | LinkageError failure) {
            if (claim != null) claim.startThrew();
            return claim;
        }
    }

    /** 私盘和来源已经核对；同步失联后最终观测仍须归入旧任务的 UNKNOWN 证据。 */
    static void finishObservedStart(Claim claim, NativePatternExtractionFence.Scope fence, boolean fullyExtracted) {
        if (claim.unknown()) claim.startThrew(fence.evidence());
        else claim.startReturned(fullyExtracted);
    }

    /** 已签发的叶也要先守住外显身份及现有目的盘，不进入不具备写回能力的重新计算。 */
    private static boolean writeIdentitySafe(INetwork network, PatternLeaf leaf) {
        if (leaf.target().tagKind() == PatternTarget.TagKind.EMPTY) return false;
        boolean needsFluid = false;
        for (FrozenKey key : leaf.external().keySet()) {
            needsFluid |= key.kind() == FrozenKey.Kind.FLUID;
            var tag = key.kind() == FrozenKey.Kind.ITEM ? key.itemStack(1).getTag() : key.fluidStack(1).getTag();
            if (tag != null && tag.isEmpty()) return false;
        }
        return NativePatternWriteFence.canWriteKnown(network, needsFluid);
    }
    private static boolean current(INetwork network, BooleanSupplier authorityCurrent, ServerPlayer player,
                                   PatternLeaf leaf, OwnerKey key,
                                   ICraftingManager manager) {
        try {
            PatternStamp stamp = leaf.stamp();
            return PatternExecutionGate.enabled(player) && stamp.mode() == PatternStamp.Mode.AUTHORIZED
                    && PatternConfigRevision.current() == stamp.configVersion()
                    && network.getCraftingManager() == manager
                    && key.network().equals(RefinedStorageReference.fromNetwork(network))
                    && authorityCurrent.getAsBoolean();
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }

    static boolean cancel(INetwork network, ServerPlayer player, Claim claim) {
        StorageThreadGuard.requireServerThread(player);
        try {
            if (!claim.key().owner().equals(player.getUUID())
                    || !claim.key().network().equals(RefinedStorageReference.fromNetwork(network))) return false;
            var manager = network.getCraftingManager();
            if (manager == null || manager.getClass() != CraftingManager.class || !(manager instanceof PatternManagerGuard)) {
                return false;
            }
            var task = manager.getTask(claim.taskId());
            if (task == null || !OwnedPatternTasks.matches(claim, task, network)) return false;
            // 撤权/关闭新功能也不剥夺已有订单的取消权。只允许本方已登记的 UUID。
            OwnedPatternTasks.requestCancel(claim);
            if (!OwnedPatternTasks.canCancel(claim) || !claim.markCancelEnqueued()) return false;
            try {
                manager.cancel(claim.taskId());
                return true;
            } catch (RuntimeException | LinkageError failure) {
                claim.cancelThrew();
                return false;
            }
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }
}