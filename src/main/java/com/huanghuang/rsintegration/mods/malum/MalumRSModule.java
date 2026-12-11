package com.huanghuang.rsintegration.mods.malum;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry;
import com.huanghuang.rsintegration.crafting.batch.HandlerVirtualExchangeBatchDelegate;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class MalumRSModule implements IModIntegration {
    public static final MalumRSModule INSTANCE = new MalumRSModule();
    public static final String VOID_FAVOR_TYPE_ID = MalumVoidFavorVirtualRecipeHandler.VOID_FAVOR_TYPE_ID;

    private MalumRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_MALUM; }
    @Override public String modId() { return "malum"; }

    @Override
    public void registerModType() {
        String rp = "com.sammy.malum.common.recipe.";
        type("malum_spirit_crucible", s(rp + "SpiritFocusingRecipe"), s("spirit_crucible"),
                delegateSupplier("com.huanghuang.rsintegration.mods.malum.MalumSpiritCrucibleBatchDelegate"));
        typeJei("malum_runic_workbench", s(rp + "RunicWorkbenchRecipe"), s("runic_workbench"), s(),
                MalumRunicWorkbenchBatchDelegate::new,
                pairs("malum:runeworking", "runic_workbench", "malum:runic_workbench", "runic_workbench"),
                pairs(rp + "RunicWorkbenchRecipe", "malum_runic_workbench"));
        typeJei("malum", s("com.sammy.malum."), s("malum"),
                delegateSupplier("com.huanghuang.rsintegration.mods.malum.MalumBatchDelegate"),
                pairs("malum:spirit_infusion", "spirit_altar",
                        "malum:spirit_focusing", "spirit_crucible",
                        "malum:spirit_crucible", "spirit_crucible"),
                pairs(rp + "SpiritFocusingRecipe", "spirit_crucible",
                        rp + "SpiritInfusionRecipe", "spirit_altar",
                        "com.sammy.malum.", "malum"));
        BatchDelegateRegistry.registerVirtual(VOID_FAVOR_TYPE_ID, s(rp + "FavorOfTheVoidRecipe"),
                HandlerVirtualExchangeBatchDelegate::new);
        ModType.configureJei(VOID_FAVOR_TYPE_ID,
                pairs("malum:weeping_well", VOID_FAVOR_TYPE_ID),
                pairs(rp + "FavorOfTheVoidRecipe", VOID_FAVOR_TYPE_ID),
                "gui.rs_integration.jei.malum_void_favor_virtual_craft");
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_MALUM;
        String bp = "com.sammy.malum.common.block.curiosities.";
        bind("malum", "malum", flag, bp + "spirit_altar.SpiritAltarBlock", false);
        bind("malum", "malum_spirit_crucible", flag, bp + "spirit_crucible.SpiritCrucibleCoreBlock", false);
        bind("malum", "malum_spirit_crucible", flag,
                List.of(bp + "spirit_crucible.SpiritCrucibleComponentBlock"), "malum_spirit_crucible_component", false);
        bind("malum", "malum_runic_workbench", flag, bp + "runic_workbench.RunicWorkbenchBlock", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(MalumBatchDelegate::getPlanWarnings, ModIds.MALUM);
        registerHandler(new MalumRecipeHandler());
        registerHandler(new MalumVoidFavorVirtualRecipeHandler());
    }

    @Override
    public void initCommon() {
        LodestoneRecipeInputs.register();
        RsiCore.LOGGER.debug("Malum RS module common init done.");
    }
}
