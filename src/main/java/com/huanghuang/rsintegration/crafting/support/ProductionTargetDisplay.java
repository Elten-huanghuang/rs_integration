package com.huanghuang.rsintegration.crafting.support;

import com.huanghuang.rsintegration.crafting.model.ProductionTarget;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import net.minecraft.world.item.ItemStack;

public final class ProductionTargetDisplay {
    private ProductionTargetDisplay() {}

    /** 仅用于进度、失败提示和内部循环身份，不代表真实物品产物。 */
    public static ItemStack displayProductionTarget(ProductionTarget target) {
        if (target.material() != null) return target.material().toStack(1);
        return InkFluidSupport.tokenFor(target.resource(), 1);
    }
}
