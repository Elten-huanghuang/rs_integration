package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.DemandRole;
import com.huanghuang.rsintegration.util.ModIds;

/** 代理必须使用执行图已承诺的材料布局。 */
public final class EreAlchemyDelegateMode {

    private EreAlchemyDelegateMode() {}

    public static boolean shouldUseInference(CraftNode node) {
        if (!ModIds.ID_EMBERS_ALCHEMY.equals(node.modTypeId())) return node.inferMode();
        // 无象征的图只预留固定材料，即使开工前已有缓存，也不能改用要求图内象征的代理。
        return node.inputs().stream().noneMatch(input -> input.role() == DemandRole.CATALYST);
    }
}
