package com.huanghuang.rsintegration.mods.apprenticecodex;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class ApprenticeCodexRSModule implements IModIntegration {
    public static final ApprenticeCodexRSModule INSTANCE = new ApprenticeCodexRSModule();
    public static final String ESSENCE_SMOKER_TYPE = ApprenticeCodexRecipeHandler.ESSENCE_SMOKER_TYPE;
    public static final String SPELLCASTER_WORKBENCH_TYPE = ApprenticeCodexRecipeHandler.SPELLCASTER_WORKBENCH_TYPE;
    static final String ESSENCE_RECIPE = ApprenticeCodexRecipeHandler.ESSENCE_RECIPE;
    static final String WORKBENCH_RECIPE = ApprenticeCodexRecipeHandler.WORKBENCH_RECIPE;

    private ApprenticeCodexRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_APPRENTICE_CODEX; }
    @Override public String modId() { return ModIds.APPRENTICE_CODEX; }

    @Override
    public void registerModType() {
        typeJei(ESSENCE_SMOKER_TYPE, s(ESSENCE_RECIPE), s("essence_smoker"),
                delegateSupplier(ApprenticeCodexEssenceSmokerBatchDelegate.class.getName()),
                pairs("apprenticecodex:essence_smoker", ESSENCE_SMOKER_TYPE),
                pairs(ESSENCE_RECIPE, ESSENCE_SMOKER_TYPE))
                .rejectPureProjection("每炉最多八份，按炉次消耗催化剂；使用局部终端材料前缀");
        typeJei(SPELLCASTER_WORKBENCH_TYPE, s(WORKBENCH_RECIPE), s("spellcaster_workbench"),
                delegateSupplier(ApprenticeCodexWorkbenchBatchDelegate.class.getName()),
                pairs("apprenticecodex:spellcaster_workbench", SPELLCASTER_WORKBENCH_TYPE),
                pairs(WORKBENCH_RECIPE, SPELLCASTER_WORKBENCH_TYPE));
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.APPRENTICE_CODEX, ESSENCE_SMOKER_TYPE, RSIntegrationConfig.ENABLE_APPRENTICE_CODEX,
                List.of("jp.aquafactory.apprenticecodex.block.essencesmoker.EssenceSmoker"),
                List.of("apprenticecodex:essence_smoker"), ESSENCE_SMOKER_TYPE, true);
        bindIds(ModIds.APPRENTICE_CODEX, SPELLCASTER_WORKBENCH_TYPE, RSIntegrationConfig.ENABLE_APPRENTICE_CODEX,
                List.of("jp.aquafactory.apprenticecodex.block.spellcasterworkbench.SpellcasterWorkbench"),
                List.of("apprenticecodex:spellcaster_workbench"), SPELLCASTER_WORKBENCH_TYPE, true);
    }

    @Override
    public void registerRecipeHandler() {
        registerHandler(ApprenticeCodexRecipeHandler.essenceSmoker());
        registerHandler(ApprenticeCodexRecipeHandler.spellcasterWorkbench());
    }
}
