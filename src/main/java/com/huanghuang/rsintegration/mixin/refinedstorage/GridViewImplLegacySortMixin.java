package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.huanghuang.rsintegration.mods.rs.RSGridSearchCache;
import com.refinedmods.refinedstorage.screen.grid.GridScreen;
import com.refinedmods.refinedstorage.screen.grid.view.GridViewImpl;
import com.refinedmods.refinedstorage.screen.grid.view.IGridView;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GridViewImpl.class, remap = false)
public abstract class GridViewImplLegacySortMixin {
    @Shadow @Final private GridScreen screen;

    @Inject(method = "sort", at = @At("HEAD"), cancellable = true, require = 1)
    private void rsi$deferSearch(CallbackInfo ci) {
        if (!screen.canSort()) return;
        if (!RSGridSearchCache.beforeForceSort(screen, (IGridView) (Object) this)) ci.cancel();
    }
}
