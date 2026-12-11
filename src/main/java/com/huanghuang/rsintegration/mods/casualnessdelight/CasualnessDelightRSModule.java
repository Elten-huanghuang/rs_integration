package com.huanghuang.rsintegration.mods.casualnessdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** 随意乐事炸锅接入。 */
public final class CasualnessDelightRSModule implements IModIntegration {
    public static final CasualnessDelightRSModule INSTANCE = new CasualnessDelightRSModule();
    private CasualnessDelightRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_CASUALNESS_DELIGHT; }
    @Override public String modId() { return ModIds.CASUALNESS_DELIGHT; }

    @Override
    public void registerModType() {
        typeJei(ModIds.ID_CD_DEEP_FRYING_PAN, s(DeepFryingRecipeHandler.RECIPE_CLASS), s("deep_frying_pan"),
                delegateSupplier("com.huanghuang.rsintegration.mods.casualnessdelight.DeepFryingPanBatchDelegate"),
                pairs("casualness_delight:deep_frying", ModIds.ID_CD_DEEP_FRYING_PAN),
                pairs(DeepFryingRecipeHandler.RECIPE_CLASS, ModIds.ID_CD_DEEP_FRYING_PAN))
                .confirmPureProjection("炸锅由共享账本预留整叠输入，结果通过锅位附近的世界掉落捕获结算");
        ModType.registerClassClassifier("casualness_delight_deep_frying", className ->
                className.startsWith(DeepFryingRecipeHandler.RECIPE_CLASS)
                        ? ModType.findById(ModIds.ID_CD_DEEP_FRYING_PAN) : null);
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.CASUALNESS_DELIGHT, ModIds.ID_CD_DEEP_FRYING_PAN, configFlag(),
                List.of("com.va11halla.casualness_delight.block.DeepFryingPan"),
                List.of("deep_frying_pan"), ModIds.ID_CD_DEEP_FRYING_PAN, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new DeepFryingRecipeHandler()); }
}
