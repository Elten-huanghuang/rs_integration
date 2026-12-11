package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.DistExecutor;

import java.util.List;
import java.util.function.Supplier;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class WizardsRebornRSModule implements IModIntegration {
    public static final WizardsRebornRSModule INSTANCE = new WizardsRebornRSModule();
    private WizardsRebornRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_WIZARDS_REBORN; }
    @Override public String modId() { return "wizards_reborn"; }

    @Override
    public void registerModType() {
        String rp = "mod.maxbogomol.wizards_reborn.common.recipe.";
        typeJei("wizards_reborn", s("mod.maxbogomol.wizards_reborn."), s("wizards_reborn"), s("crystal_ritual"),
                delegateSupplier("com.huanghuang.rsintegration.mods.wizardsreborn.WRBatchDelegate"),
                pairs("wizards_reborn:wissen_crystallizer", "wissen_crystallizer",
                        "wizards_reborn:arcane_iterator", "arcane_iterator",
                        "wizards_reborn:arcane_workbench", "arcane_workbench",
                        "wizards_reborn:crystal_ritual", "crystal_ritual",
                        "wizards_reborn:crystal_infusion", "crystal_ritual"),
                pairs(rp + "CrystalInfusion", "crystal_ritual",
                        rp + "CrystalRitual", "arcane_iterator",
                        rp + "ArcaneWorkbench", "arcane_workbench",
                        rp + "ArcaneIterator", "arcane_iterator",
                        rp + "WissenCrystallizer", "wissen_crystallizer",
                        "mod.maxbogomol.wizards_reborn.", "wizards_reborn"));
        typeJei(WRAlchemyRecipeHandler.TYPE, s(WRAlchemyRecipeHandler.RECIPE_CLASS),
                s("alchemy_machine"), s("alchemy_machine"),
                delegateSupplier("com.huanghuang.rsintegration.mods.wizardsreborn.WRAlchemyBatchDelegate"),
                pairs("wizards_reborn:alchemy_machine", "alchemy_machine"),
                pairs(WRAlchemyRecipeHandler.RECIPE_CLASS, "alchemy_machine"))
                .confirmPureProjection("炼金材料通过账本投入，产物从炼金机和上方锅炉回收");
    }

    @Override
    public void registerBindingTargets() {
        var flag = RSIntegrationConfig.ENABLE_WIZARDS_REBORN;
        String bp = "mod.maxbogomol.wizards_reborn.common.block.";
        bind("wizards_reborn", WRAlchemyRecipeHandler.TYPE, flag,
                List.of(bp + "alchemy_machine.AlchemyMachineBlock"), "alchemy_machine", true);
        bind("wizards_reborn", "wizards_reborn", flag,
                List.of(bp + "wissen_crystallizer.WissenCrystallizerBlock",
                        bp + "arcane_iterator.ArcaneIteratorBlock",
                        bp + "arcane_workbench.ArcaneWorkbenchBlock"),
                "wizards_reborn", false);
        bind("wizards_reborn", "wizards_reborn", flag,
                List.of(bp + "crystal.CrystalBlock"), "crystal_ritual", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(WRBatchDelegate::getPlanWarnings, ModIds.WIZARDS_REBORN);
        registerHandler(new WRRecipeHandler());
        WRIteratorTarget.register();
        registerHandler(new WRAlchemyRecipeHandler());
    }

    @Override
    public void initCommon() {
        WRIngredientPolicy.register();
        RsiCore.LOGGER.debug("Wizards Reborn RS module common init done.");
    }

    @Override
    public Supplier<DistExecutor.SafeRunnable> clientInitSupplier() {
        return () -> () -> MinecraftForge.EVENT_BUS.register(WRGuiClientEventHandler.class);
    }
}
