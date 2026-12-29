package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.PatternManagerGuard;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.storage.rs.NativePatternHookMarker;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

import java.util.Map;

/** 只给已标记本方归属的原生任务施加冻结与登记门；普通原生订单完全原样。 */
@Mixin(value = CraftingManager.class, remap = false)
public abstract class PatternCraftingManagerMixin implements PatternManagerGuard, NativePatternHookMarker {
    @Shadow @Final private INetwork network;

    @WrapOperation(method = "updateTasks", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/autocrafting/task/ICraftingTask;update()Z"), require = 1)
    private boolean rsi$ownedUpdate(ICraftingTask task, Operation<Boolean> original) {
        if (!OwnedPatternTasks.beforeNativeUpdate(task, network)) return false;
        return original.call(task);
    }

    @WrapOperation(method = "processTasksToCancel", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;containsKey(Ljava/lang/Object;)Z"), require = 1)
    private boolean rsi$ownedCanCancel(Map<?, ?> tasks, Object id, Operation<Boolean> original) {
        if (!original.call(tasks, id)) return false;
        Object task = tasks.get(id);
        return !(task instanceof ICraftingTask nativeTask) || OwnedPatternTasks.mayNativeCancel(nativeTask, network);
    }

    @WrapOperation(method = "processTasksToCancel", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;remove(Ljava/lang/Object;)Ljava/lang/Object;"), require = 1)
    private Object rsi$ownedCanRemove(Map<?, ?> tasks, Object id, Operation<Object> original) {
        Object task = tasks.get(id);
        if (task instanceof ICraftingTask nativeTask && !OwnedPatternTasks.mayRemoveCancelled(nativeTask)) return task;
        return original.call(tasks, id);
    }
}