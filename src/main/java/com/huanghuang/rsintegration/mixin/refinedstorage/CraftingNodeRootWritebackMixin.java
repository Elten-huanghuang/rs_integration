package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.storage.rs.NativePatternHookMarker;
import com.huanghuang.rsintegration.storage.rs.NativePatternWriteFence;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternMarker;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.CraftingNode;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeListener;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 普通原生合成的唯一根物品写回点；非根及副产仍由原生私盘处理。 */
@Mixin(value = CraftingNode.class, remap = false)
public abstract class CraftingNodeRootWritebackMixin implements NativePatternHookMarker {
    @WrapOperation(method = "update", at = @At(value = "INVOKE",
            target = "Lcom/refinedmods/refinedstorage/api/network/INetwork;insertItem(Lnet/minecraft/world/item/ItemStack;ILcom/refinedmods/refinedstorage/api/util/Action;)Lnet/minecraft/world/item/ItemStack;"), require = 1)
    private ItemStack rsi$captureRoot(INetwork network, ItemStack stack, int amount, Action action,
                                     Operation<ItemStack> original, @Local(argsOnly = true) NodeListener listener) {
        if (!(listener instanceof CraftingTask task) || !(task instanceof OwnedPatternMarker marker)
                || marker.rsi$patternNonce() == null) return original.call(network, stack, amount, action);
        if (!OwnedPatternTasks.canWriteOwned(task, network)) return stack.copyWithCount(amount);
        int accepted = OwnedPatternTasks.captureRoot(task, network, stack, amount, action);
        int left = amount - accepted;
        if (left == 0) return ItemStack.EMPTY;
        ItemStack offered = accepted == 0 ? stack : stack.copyWithCount(left);
        return NativePatternWriteFence.item(network, offered, left, action,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> original.call(network, offered, left, action));
    }
}
