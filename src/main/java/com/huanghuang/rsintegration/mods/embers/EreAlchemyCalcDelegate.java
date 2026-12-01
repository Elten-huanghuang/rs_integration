package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import java.util.List;

/** 预览和执行统一使用 Embers 的原生种子规则。 */
public final class EreAlchemyCalcDelegate {

    private EreAlchemyCalcDelegate() {}

    @SuppressWarnings("unchecked")
    public static List<Ingredient> computeCode(Recipe<?> recipe, long seed) {
        // 原生配方会就地更新缓存列表，执行任务须持有独立快照。
        return List.copyOf((List<Ingredient>) Reflect.invoke(recipe, "getCode", seed)
                .filter(List.class::isInstance).orElse(List.of()));
    }
}
