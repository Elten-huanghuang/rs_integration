package com.huanghuang.rsintegration.mixin.minecraft;

import com.huanghuang.rsintegration.mods.vanilla.FurnaceOutputHook;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;

@Mixin(AbstractFurnaceBlockEntity.class)
public abstract class VanillaFurnaceOutputMixin implements FurnaceOutputHook {
    @Unique @Nullable private Runnable rsi$afterCooking;

    @Override
    public void rsi$setAfterCooking(@Nullable Runnable listener) {
        rsi$afterCooking = listener;
    }

    @Inject(method = "serverTick", at = @At("TAIL"))
    private static void rsi$collectBeforeOtherBlockEntitiesTick(Level level, BlockPos pos, BlockState state,
                                                                AbstractFurnaceBlockEntity furnace, CallbackInfo ci) {
        if (!furnace.isRemoved()) ((VanillaFurnaceOutputMixin) (Object) furnace).rsi$notifyCooking();
    }

    @Unique
    private void rsi$notifyCooking() {
        if (rsi$afterCooking != null) rsi$afterCooking.run();
    }
}
