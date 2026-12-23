package com.huanghuang.rsintegration.mixin.goeticlegacy;

import com.huanghuang.rsintegration.feature.resonance.bridge.ResonanceInventoryBridge;
import com.huanghuang.rsintegration.mods.goety.GoldenBookResonance;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** 让共振盘中的黄金之书（含藏书）与诡厄遗物背包被动书籍一并生效。 */
@Pseudo
@Mixin(targets = "com.qoocies.goeticlegacy.common.goldenbook.GoldenBookPassives", remap = false)
public abstract class GoldenBookPassivesMixin {

    @Shadow(remap = false)
    private static boolean carrier(ItemStack stack) {
        throw new AssertionError();
    }

    @Inject(method = "activeCarriers", at = @At("RETURN"), cancellable = true)
    private static void rsi$includeResonanceCarriers(Player player, CallbackInfoReturnable<List<ItemStack>> cir) {
        if (!(player instanceof ServerPlayer sp) || !sp.isAlive() || sp.isSpectator()) return;
        List<ItemStack> existing = cir.getReturnValue();
        List<ItemStack> merged = GoldenBookResonance.appendCarriers(
                existing, ResonanceInventoryBridge.getViews(sp), GoldenBookPassivesMixin::carrier);
        if (merged != existing) cir.setReturnValue(merged);
    }

    @Inject(method = "collect", at = @At("RETURN"), cancellable = true)
    private static void rsi$includeResonanceBooks(Player player, Predicate<ItemStack> predicate,
                                                  CallbackInfoReturnable<Set<ItemStack>> cir) {
        if (!(player instanceof ServerPlayer sp) || !sp.isAlive() || sp.isSpectator()) return;
        Set<ItemStack> existing = cir.getReturnValue();
        Set<ItemStack> merged = GoldenBookResonance.mergeMatchingBooks(
                existing, ResonanceInventoryBridge.getViews(sp), predicate);
        if (merged != existing) cir.setReturnValue(merged);
    }

    @Inject(method = "findFirst", at = @At("RETURN"), cancellable = true)
    private static void rsi$findResonanceBook(Player player, Predicate<ItemStack> predicate,
                                              CallbackInfoReturnable<ItemStack> cir) {
        if (!cir.getReturnValue().isEmpty()) return;
        if (!(player instanceof ServerPlayer sp) || !sp.isAlive() || sp.isSpectator()) return;
        ItemStack found = GoldenBookResonance.findFirstMatching(ResonanceInventoryBridge.getViews(sp), predicate);
        if (!found.isEmpty()) cir.setReturnValue(found);
    }
}
