package com.huanghuang.rsintegration.mods.embers;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import net.minecraft.server.level.ServerPlayer;
import com.huanghuang.rsintegration.crafting.service.ParallelPlanEstimator;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class EreAlchemyRSModule implements IModIntegration {

    public static final EreAlchemyRSModule INSTANCE = new EreAlchemyRSModule();

    private EreAlchemyRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY;
    }

    @Override
    public String modId() {
        return "embers";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register(ModIds.ID_EMBERS_ALCHEMY,
                new String[]{"com.rekindled.embers."},
                new String[]{"embers"},
                new String[0],
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.embers.EreAlchemyBatchDelegate"),
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.embers.EreAlchemyInferDelegate"))
                .rejectPureProjection(
                        "alchemy inference and tablet locking require serial per-operation preparation");
        ModType.configureJei(ModIds.ID_EMBERS_ALCHEMY,
                new String[][]{{"embers:alchemy", "embers"}},
                new String[][]{{"com.rekindled.embers.", "embers"}});
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "embers", ModType.byId(ModIds.ID_EMBERS_ALCHEMY),
                RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY, List.of(
                "com.rekindled.embers.block.AlchemyTabletBlock"
        ), ModIds.ID_EMBERS_ALCHEMY, false));
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(EreAlchemyBatchDelegate::getPlanWarnings, ModIds.ID_EMBERS_ALCHEMY);
        ModRecipeHandlers.register(new EreAlchemyRecipeHandler());
        ParallelPlanEstimator.registerInferencePolicy(ModIds.ID_EMBERS_ALCHEMY,
                new ParallelPlanEstimator.InferencePolicy() {
                    @Override
                    public boolean pending(ServerPlayer player, PlanStep step) {
                        if (!step.inferMode()) return false;
                        var level = player.serverLevel();
                        var codes = KnownCodeSavedData.get(level);
                        codes.setWorldSeed(level.getSeed());
                        return !codes.hasCode(step.recipeId().toString());
                    }

                    @Override
                    public boolean pending(CraftNode node) {
                        return EreAlchemyDelegateMode.shouldUseInference(node);
                    }
                });
    }

    @Override
    public void registerNetworkPackets() {}

    @Override
    public void initCommon() {
        EreAlchemyDelegateMode.register();
        EmbersMachineHints.register();
        com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.registerAlchemyProvider(
                (player, recipe, endpoint, recipeId, recipeModTypeId, tabletBound) -> {
                    if (!ModIds.ID_EMBERS_ALCHEMY.equals(recipeModTypeId)) return null;
                    EmbersPlanInfo info = EmbersPlanInfo.build(
                            player, recipe, endpoint, recipeId, recipeModTypeId, tabletBound);
                    return new com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks.AlchemyPlanView(
                            info.code(), info.aspectNames(), info.inputNames(),
                            info.canInfer(), info.codeFromCache());
                });
        RsiCore.LOGGER.debug("Embers Alchemy RS module common init done.");
    }
}
