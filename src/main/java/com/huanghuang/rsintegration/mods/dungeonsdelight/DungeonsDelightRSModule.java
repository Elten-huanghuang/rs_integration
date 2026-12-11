package com.huanghuang.rsintegration.mods.dungeonsdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class DungeonsDelightRSModule implements IModIntegration {
    public static final DungeonsDelightRSModule INSTANCE = new DungeonsDelightRSModule();
    private DungeonsDelightRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_DUNGEONS_DELIGHT; }
    @Override public String modId() { return ModIds.DUNGEONS_DELIGHT; }

    @Override
    public void registerModType() {
        typeJei(ModIds.ID_DD_MONSTER_POT, s(DungeonsDelightRecipeHandler.RECIPE_CLASS), s("monster_pot"),
                MonsterPotBatchDelegate::new,
                pairs("dungeonsdelight:monster_cooking", ModIds.ID_DD_MONSTER_POT),
                pairs(DungeonsDelightRecipeHandler.RECIPE_CLASS, ModIds.ID_DD_MONSTER_POT))
                .confirmPureProjection("怪物锅食材及容器由共享账本预留，成品在独占机器槽内结算");
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.DUNGEONS_DELIGHT, ModIds.ID_DD_MONSTER_POT, configFlag(),
                List.of("net.yirmiri.dungeonsdelight.common.block.MonsterPotBlock"),
                List.of("dungeonsdelight:monster_pot"), ModIds.ID_DD_MONSTER_POT, true);
    }

    @Override
    public void registerRecipeHandler() {
        CraftPrerequisiteChecks.SERVER.registerAdvisory((player, recipe, dim, pos) ->
                MonsterPotBatchDelegate.getPlanWarnings(player, recipe), ModIds.ID_DD_MONSTER_POT);
        registerHandler(new DungeonsDelightRecipeHandler());
    }
}
