package com.huanghuang.rsintegration.mods.apprenticecodex;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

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
        BatchDelegateRegistry.register(ESSENCE_SMOKER_TYPE, new String[]{ESSENCE_RECIPE},
                new String[]{"essence_smoker"}, new String[]{ESSENCE_SMOKER_TYPE},
                BatchDelegateRegistry.delegateSupplier(ApprenticeCodexEssenceSmokerBatchDelegate.class.getName()))
                .rejectPureProjection("每炉最多八份，按炉次消耗催化剂；使用局部终端材料前缀");
        ModType.configureJei(ESSENCE_SMOKER_TYPE,
                new String[][]{{"apprenticecodex:essence_smoker", ESSENCE_SMOKER_TYPE}},
                new String[][]{{ESSENCE_RECIPE, ESSENCE_SMOKER_TYPE}});

        BatchDelegateRegistry.register(SPELLCASTER_WORKBENCH_TYPE, new String[]{WORKBENCH_RECIPE},
                new String[]{"spellcaster_workbench"}, new String[]{SPELLCASTER_WORKBENCH_TYPE},
                BatchDelegateRegistry.delegateSupplier(ApprenticeCodexWorkbenchBatchDelegate.class.getName()));
        ModType.configureJei(SPELLCASTER_WORKBENCH_TYPE,
                new String[][]{{"apprenticecodex:spellcaster_workbench", SPELLCASTER_WORKBENCH_TYPE}},
                new String[][]{{WORKBENCH_RECIPE, SPELLCASTER_WORKBENCH_TYPE}});
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.APPRENTICE_CODEX, ModType.byId(ESSENCE_SMOKER_TYPE),
                RSIntegrationConfig.ENABLE_APPRENTICE_CODEX,
                List.of("jp.aquafactory.apprenticecodex.block.essencesmoker.EssenceSmoker"),
                List.of("apprenticecodex:essence_smoker"), ESSENCE_SMOKER_TYPE, true));
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                ModIds.APPRENTICE_CODEX, ModType.byId(SPELLCASTER_WORKBENCH_TYPE),
                RSIntegrationConfig.ENABLE_APPRENTICE_CODEX,
                List.of("jp.aquafactory.apprenticecodex.block.spellcasterworkbench.SpellcasterWorkbench"),
                List.of("apprenticecodex:spellcaster_workbench"), SPELLCASTER_WORKBENCH_TYPE, true));
    }

    @Override public void registerRecipeHandler() {
        ModRecipeHandlers.register(ApprenticeCodexRecipeHandler.essenceSmoker());
        ModRecipeHandlers.register(ApprenticeCodexRecipeHandler.spellcasterWorkbench());
    }
    @Override public void registerNetworkPackets() {}
    @Override public void initCommon() {}
}
