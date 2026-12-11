package com.huanghuang.rsintegration.mods.farmersrespite;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.mods.farmersrespite.kettle.FRKettleBatchDelegate;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class FarmersRespiteRSModule implements IModIntegration {
    public static final FarmersRespiteRSModule INSTANCE = new FarmersRespiteRSModule();
    private FarmersRespiteRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_FARMERSRESPITE; }
    @Override public String modId() { return "farmersrespite"; }

    @Override
    public void registerModType() {
        var delegate = delegateSupplier("com.huanghuang.rsintegration.mods.farmersrespite.kettle.FRKettleBatchDelegate");
        typeJei("farmersrespite_kettle", s("umpaz.farmersrespite.common.crafting.KettleRecipe"), s("kettle"), delegate,
                singles("farmersrespite:brewing"),
                pairs("umpaz.farmersrespite.common.crafting.KettleRecipe", "farmersrespite_kettle"));
        typeJei("farmersrespite", s("umpaz.farmersrespite."), s("farmersrespite"), s(), delegate,
                pairs("farmersrespite:brewing", "farmersrespite_kettle"),
                pairs("umpaz.farmersrespite.", "farmersrespite"));
    }

    @Override
    public void registerBindingTargets() {
        bind("farmersrespite", "farmersrespite_kettle", RSIntegrationConfig.ENABLE_FARMERSRESPITE,
                "umpaz.farmersrespite.common.block.KettleBlock", true);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(FRKettleBatchDelegate::getPlanWarnings, ModIds.ID_FR_KETTLE);
        registerHandler(new FarmersRespiteRecipeHandler());
    }
}
