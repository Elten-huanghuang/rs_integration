package com.huanghuang.rsintegration.mods.eidolon;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.crafting.batch.BatchDelegateRegistry.delegateSupplier;
import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class EidolonRSModule implements IModIntegration {
    public static final EidolonRSModule INSTANCE = new EidolonRSModule();
    private EidolonRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_EIDOLON; }
    @Override public String modId() { return "eidolon"; }

    @Override
    public void registerModType() {
        var delegate = delegateSupplier("com.huanghuang.rsintegration.mods.eidolon.EidolonBatchDelegate");
        typeJei("eidolon_worktable", s("elucent.eidolon.recipe.WorktableRecipe"), s("worktable"), s("worktable"),
                delegate, pairs("eidolon:worktable", "worktable"),
                pairs("elucent.eidolon.recipe.WorktableRecipe", "worktable"));
        typeJei("eidolon", s("elucent.eidolon."), s("eidolon"), s(), delegate,
                pairs("eidolon:crucible", "crucible", "eidolon:rituals", "ritual"),
                pairs("elucent.eidolon.recipe.ItemRitualRecipe", "ritual",
                        "elucent.eidolon.recipe.GenericRitualRecipe", "ritual",
                        "elucent.eidolon.", "crucible"));
    }

    @Override
    public void registerBindingTargets() {
        bind("eidolon", "eidolon_worktable", RSIntegrationConfig.ENABLE_EIDOLON,
                "elucent.eidolon.common.block.WorktableBlock", true);
        bind("eidolon", "eidolon", RSIntegrationConfig.ENABLE_EIDOLON,
                List.of("elucent.eidolon.common.block.CrucibleBlock", "elucent.eidolon.common.block.BrazierBlock"),
                "eidolon_ritual", false);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory(EidolonBatchDelegate::getPlanWarnings, ModIds.EIDOLON);
        registerHandler(new EidolonRecipeHandler());
    }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Eidolon RS module common init done.");
    }
}
