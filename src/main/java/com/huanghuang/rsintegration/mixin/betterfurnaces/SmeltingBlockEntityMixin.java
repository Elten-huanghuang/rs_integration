package com.huanghuang.rsintegration.mixin.betterfurnaces;

import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceBinding;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceHook;
import com.huanghuang.rsintegration.mods.betterfurnaces.BetterFurnaceOperation;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.AbstractCookingRecipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import javax.annotation.Nullable;
import java.util.Optional;

@Pseudo
@Mixin(targets = "wily.betterfurnaces.blockentity.SmeltingBlockEntity", remap = false)
public abstract class SmeltingBlockEntityMixin implements BetterFurnaceHook {
    @Unique private int rsi$lastMode = -1;
    @Unique @Nullable private BetterFurnaceOperation rsi$active;

    @Override @Accessor("recipeType") public abstract RecipeType<?> rsi$recipeType();
    @Override @Accessor("furnaceBurnTime") public abstract int rsi$burnTime();
    @Override @Accessor("cookTime") public abstract int rsi$cookTime();
    @Override @Accessor("cookTime") public abstract void rsi$resetProgress(int ticks);
    @Override @Invoker("grabRecipe") public abstract Optional<AbstractCookingRecipe> rsi$recipe(ItemStack input);
    @Override @Invoker("getResult") public abstract ItemStack rsi$result(AbstractCookingRecipe recipe, ItemStack input);
    @Override public BetterFurnaceOperation rsi$operation() { return rsi$active; }
    @Override public void rsi$operation(@Nullable BetterFurnaceOperation operation) { rsi$active = operation; }

    // 原生 tick 在这里决定是否弹出发电机模式下的输入，必须赶在弹出前收回剩料。
    @Inject(method = "getUpdatedType", at = @At("RETURN"))
    private void rsi$checkMode(CallbackInfoReturnable<Integer> ci) {
        int mode = ci.getReturnValueI();
        if (mode == rsi$lastMode) return;
        rsi$lastMode = mode;
        if (rsi$active != null) rsi$active.modeChanged(mode);
        BetterFurnaceBinding.refresh((BlockEntity) (Object) this, mode);
    }

    // 工厂升级在同一 tick 搬运物品。只隔离任务的原料槽，燃料输入和容器输出照常运行。
    @ModifyExpressionValue(method = "handleAutoIO", at = @At(value = "INVOKE",
            target = "Lwily/betterfurnaces/blockentity/SmeltingBlockEntity;getInputs()[I"), require = 1)
    private int[] rsi$reserveInputs(int[] inputs) {
        return rsi$active == null ? inputs : new int[0];
    }

    @Inject(method = "smeltItem", at = @At("HEAD"), cancellable = true)
    private void rsi$beforeSmelt(AbstractCookingRecipe recipe, int input, int output, CallbackInfo ci) {
        if (rsi$active != null && !rsi$active.beforeSmelt(recipe, input, output)) ci.cancel();
    }

    @Inject(method = "smeltItem", at = @At("RETURN"))
    private void rsi$afterSmelt(AbstractCookingRecipe recipe, int input, int output, CallbackInfo ci) {
        if (rsi$active != null) rsi$active.afterSmelt(input, output);
    }
}
