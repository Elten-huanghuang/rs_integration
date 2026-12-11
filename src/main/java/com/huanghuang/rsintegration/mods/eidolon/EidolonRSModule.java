package com.huanghuang.rsintegration.mods.eidolon;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;

import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

public final class EidolonRSModule implements IModIntegration {

    public static final EidolonRSModule INSTANCE = new EidolonRSModule();

    private EidolonRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_EIDOLON;
    }

    @Override
    public String modId() {
        return "eidolon";
    }

    @Override
    public void registerModType() {
        BatchDelegateRegistry.register("eidolon_worktable",
                new String[]{"elucent.eidolon.recipe.WorktableRecipe"},
                new String[]{"worktable"},
                new String[]{"worktable"},
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.eidolon.EidolonBatchDelegate"));
        BatchDelegateRegistry.register("eidolon",
                new String[]{"elucent.eidolon."},
                new String[]{"eidolon"},
                new String[0],
                BatchDelegateRegistry.delegateSupplier("com.huanghuang.rsintegration.mods.eidolon.EidolonBatchDelegate"));
        ModType.configureJei("eidolon_worktable",
                new String[][]{{"eidolon:worktable", "worktable"}},
                new String[][]{{"elucent.eidolon.recipe.WorktableRecipe", "worktable"}});
        ModType.configureJei("eidolon",
                new String[][]{{"eidolon:crucible", "crucible"}, {"eidolon:rituals", "ritual"}},
                new String[][]{{"elucent.eidolon.recipe.ItemRitualRecipe", "ritual"}, {"elucent.eidolon.recipe.GenericRitualRecipe", "ritual"}, {"elucent.eidolon.", "crucible"}});
    }

    @Override
    public void registerBindingTargets() {
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "eidolon", ModType.byId("eidolon_worktable"), RSIntegrationConfig.ENABLE_EIDOLON, List.of(
                "elucent.eidolon.common.block.WorktableBlock"
        ), "eidolon_worktable"));
        // Crucible and Brazier are in-world ritual blocks, no container GUI.
        BindingEventHandler.registerTarget(new BindingEventHandler.MachineBindingTarget(
                "eidolon", ModType.byId("eidolon"), RSIntegrationConfig.ENABLE_EIDOLON, List.of(
                "elucent.eidolon.common.block.CrucibleBlock",
                "elucent.eidolon.common.block.BrazierBlock"
        ), "eidolon_ritual", false));
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(EidolonBatchDelegate::getPlanWarnings, ModIds.EIDOLON);
        ModRecipeHandlers.register(new EidolonRecipeHandler());
    }

    @Override
    public void registerNetworkPackets() {}

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Eidolon RS module common init done.");
    }
}
