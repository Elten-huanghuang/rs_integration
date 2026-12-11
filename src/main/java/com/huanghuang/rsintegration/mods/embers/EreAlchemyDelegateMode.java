package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.graph.InferenceModeHooks;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.util.ModIds;

/** 代理必须使用执行图已承诺的材料布局。 */
public final class EreAlchemyDelegateMode {
    static {
        register();
    }

    public static void register() {
        InferenceModeHooks.register(ModIds.ID_EMBERS_ALCHEMY,
                EreAlchemyDelegateMode::shouldUseInference,
                EreAlchemyDelegateMode::seedModeEnabled);
    }

    private EreAlchemyDelegateMode() {}

    public static boolean usesSeedCalculation(boolean inferenceRequested) {
        return !inferenceRequested && seedModeEnabled();
    }

    public static boolean seedModeEnabled() {
        return RSIntegrationConfig.enabled(
                RSIntegrationConfig.COMMON_SPEC, RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE);
    }

    public static boolean shouldUseInference(CraftNode node) {
        return shouldUseInference(node, seedModeEnabled());
    }

    static boolean shouldUseInference(CraftNode node, boolean seedModeEnabled) {
        if (!ModIds.ID_EMBERS_ALCHEMY.equals(node.modTypeId())) return node.inferMode();
        if (seedModeEnabled && !node.inferMode()) return false;
        // 未知推断的图只预留固定材料；已破解布局的图已经锁定象征，无需再猜。
        return node.inputs().stream().noneMatch(input -> input.role() == DemandRole.CATALYST);
    }
}
