package com.huanghuang.rsintegration.mods.summoningrituals;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.batch.ModPlanningHooks;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.common.RitualCandidateWarnings;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** Better Summoning Rituals 的手动祭坛准备联动。 */
public final class SummoningRitualsRSModule implements IModIntegration {
    public static final SummoningRitualsRSModule INSTANCE = new SummoningRitualsRSModule();
    private SummoningRitualsRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_SRFIX; }
    @Override public String modId() { return ModIds.SRFIX; }

    @Override
    public void registerModType() {
        // 此联动依赖 Better Summoning Rituals 的补丁行为；未安装 srfix 时完全不注册。
        if (!isLoaded(ModIds.SRFIX)) return;
        typeJei(ModIds.ID_SUMMONING_RITUALS, s(SummoningRitualRecipeHandler.RECIPE_CLASS), s("summoningrituals"),
                SummoningRitualAltarBatchDelegate::new,
                pairs("summoningrituals:altar", ModIds.ID_SUMMONING_RITUALS),
                pairs(SummoningRitualRecipeHandler.RECIPE_CLASS, ModIds.ID_SUMMONING_RITUALS))
                .rejectPureProjection("manual altar preparation does not publish a craft output");
    }

    @Override
    public void registerBindingTargets() {
        if (!isLoaded(ModIds.SRFIX)) return;
        bindIds(ModIds.SRFIX, ModIds.ID_SUMMONING_RITUALS, RSIntegrationConfig.ENABLE_SRFIX,
                List.of("com.almostreliable.summoningrituals.altar.AltarBlock"),
                List.of("summoningrituals:altar", "summoningrituals:indestructible_altar"),
                ModIds.ID_SUMMONING_RITUALS, false);
    }

    @Override
    public void registerRecipeHandler() {
        if (!isLoaded(ModIds.SRFIX)) return;
        CraftPrerequisiteChecks.SERVER.registerCandidates(ModIds.ID_SUMMONING_RITUALS,
                binding -> RitualCandidateWarnings.describe(SummoningRitualAltarBatchDelegate
                        .getPlanMachineCandidates(binding.player(), binding.recipe())));
        registerHandler(new SummoningRitualRecipeHandler());
    }

    @Override
    public void initCommon() {
        ModPlanningHooks.registerMachineHook(ModIds.ID_SUMMONING_RITUALS, new ModPlanningHooks.MachinePlanningHook() {
            @Override
            public List<ScaledIngredientSpec> adjustScaledMaterials(ServerPlayer player, Recipe<?> recipe,
                                                                    ResourceLocation dim, BlockPos pos,
                                                                    List<ScaledIngredientSpec> inputs) {
                return SummoningRitualAltarBatchDelegate.planningScaledMaterials(player, recipe, dim, pos, inputs);
            }

            @Override
            public MachineCandidateView firstReadyMachine(ServerPlayer player, Recipe<?> recipe,
                                                          CraftStorageEndpoint endpoint) {
                return SummoningRitualAltarBatchDelegate.getPlanMachineCandidates(player, recipe).stream()
                        .filter(c -> c.state() == MachineCandidateView.State.READY)
                        .findFirst().orElse(null);
            }
        });
        RsiCore.LOGGER.debug("Better Summoning Rituals RS module common init done.");
    }
}
