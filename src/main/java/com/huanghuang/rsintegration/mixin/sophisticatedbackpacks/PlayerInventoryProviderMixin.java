package com.huanghuang.rsintegration.mixin.sophisticatedbackpacks;


import com.huanghuang.rsintegration.util.RsOperationPlayerContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.p3pp3rf1y.sophisticatedbackpacks.util.PlayerInventoryProvider;
import net.p3pp3rf1y.sophisticatedbackpacks.util.PlayerInventoryProvider.BackpackInventorySlotConsumer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 精妙背包执行升级回调时保留所属玩家，供模拟拾取和实际存储操作使用。 */
@Mixin(value = PlayerInventoryProvider.class, remap = false)
public abstract class PlayerInventoryProviderMixin {
    @WrapOperation(
            // 新版将回调遍历移入 runUntilBackpackHandled，旧版仍在 runOnBackpacks 中执行。
            method = {
                    "runOnBackpacks(Lnet/minecraft/world/entity/player/Player;Lnet/p3pp3rf1y/sophisticatedbackpacks/util/PlayerInventoryProvider$BackpackInventorySlotConsumer;Z)V",
                    "runUntilBackpackHandled(Lnet/minecraft/world/entity/player/Player;Lnet/p3pp3rf1y/sophisticatedbackpacks/util/PlayerInventoryProvider$BackpackInventorySlotConsumer;Z)Z"
            },
            at = @At(value = "INVOKE", target = "Lnet/p3pp3rf1y/sophisticatedbackpacks/util/PlayerInventoryProvider$BackpackInventorySlotConsumer;accept(Lnet/minecraft/world/item/ItemStack;Ljava/lang/String;Ljava/lang/String;I)Z"),
            remap = false, require = 0)
    private boolean rsi$withPlayerContext(BackpackInventorySlotConsumer consumer,
                                           ItemStack backpack, String handlerName,
                                           String inventoryName, int slot,
                                           Operation<Boolean> original, Player player) {
        if (!(player instanceof ServerPlayer serverPlayer)) {
            return original.call(consumer, backpack, handlerName, inventoryName, slot);
        }
        try (RsOperationPlayerContext.Scope ignored = RsOperationPlayerContext.push(serverPlayer)) {
            return original.call(consumer, backpack, handlerName, inventoryName, slot);
        }
    }
}
