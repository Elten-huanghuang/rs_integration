package com.huanghuang.rsintegration.mixin.jei;


import com.huanghuang.rsintegration.mods.jei.SolCarrotJeiSearchRefresh;
import com.huanghuang.rsintegration.mods.tetra.client.TetraWorkbenchMaterialState;
import com.huanghuang.rsintegration.mods.jei.support.JeiIngredientFilterRefresh;
import com.huanghuang.rsintegration.mods.jei.support.TetraWorkbenchJeiFilterRefreshRegistry;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.gui.ingredients.IngredientFilter;
import mezz.jei.gui.overlay.elements.IElement;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** JEI 搜索刷新入口同时用于 SolCarrot 状态及 Tetra 工作台材料过滤，避免两个混入互相隐式依赖。 */
@Mixin(value = IngredientFilter.class, remap = false)
public abstract class IngredientFilterMixin implements JeiIngredientFilterRefresh {
    @Shadow public abstract void invalidateCache();

    @Invoker("notifyListenersOfChange")
    protected abstract void rsi$notifyListenersOfChange();

    @Unique private static List<IElement<?>> rsi$tetraSource;
    @Unique private static List<IElement<?>> rsi$tetraFiltered = List.of();
    @Unique private static long rsi$tetraCandidateVersion = Long.MIN_VALUE;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void rsi$registerFilterRefresh(CallbackInfo ci) {
        SolCarrotJeiSearchRefresh.register(this);
        TetraWorkbenchJeiFilterRefreshRegistry.register(this);
    }

    @Override
    public void rsi$refreshSolCarrotResults() {
        invalidateCache();
        rsi$notifyListenersOfChange();
    }

    @Inject(method = "getElements()Ljava/util/List;", at = @At("RETURN"), cancellable = true)
    private void rsi$filterTetraItems(CallbackInfoReturnable<List<IElement<?>>> cir) {
        if (!TetraWorkbenchMaterialState.isActive()) {
            rsi$tetraSource = null;
            rsi$tetraFiltered = List.of();
            rsi$tetraCandidateVersion = Long.MIN_VALUE;
            return;
        }
        List<IElement<?>> source = cir.getReturnValue();
        long candidateVersion = TetraWorkbenchMaterialState.getCandidateVersion();
        if (source == rsi$tetraSource && candidateVersion == rsi$tetraCandidateVersion) {
            cir.setReturnValue(rsi$tetraFiltered);
            return;
        }

        List<IElement<?>> filtered = new ArrayList<>();
        for (IElement<?> element : source) {
            ITypedIngredient<?> typed = element.getTypedIngredient();
            if (typed != null && typed.getType() == VanillaTypes.ITEM_STACK
                    && TetraWorkbenchMaterialState.matches(
                    (ItemStack) typed.getIngredient())) {
                filtered.add(element);
            }
        }
        filtered.sort(Comparator.comparing(IElement::getTypedIngredient,
                (left, right) -> TetraWorkbenchMaterialState.compareForJei(
                        (ItemStack) left.getIngredient(), (ItemStack) right.getIngredient())));
        rsi$tetraSource = source;
        rsi$tetraFiltered = List.copyOf(filtered);
        rsi$tetraCandidateVersion = candidateVersion;
        cir.setReturnValue(rsi$tetraFiltered);
    }
}
