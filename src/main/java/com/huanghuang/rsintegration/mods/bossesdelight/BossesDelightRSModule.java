package com.huanghuang.rsintegration.mods.bossesdelight;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

/** BOMD 乐事（bosses_delight）灵魂锅接入。 */
public final class BossesDelightRSModule implements IModIntegration {
    public static final BossesDelightRSModule INSTANCE = new BossesDelightRSModule();
    private BossesDelightRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_BOSSES_DELIGHT; }
    @Override public String modId() { return ModIds.BOSSES_DELIGHT; }

    @Override
    public void registerModType() {
        typeJei(ModIds.ID_BD_SOUL_COOKING_POT, s(BossesDelightRecipeHandler.RECIPE_CLASS), s("soul_cooking_pot"),
                SoulCookingPotBatchDelegate::new,
                pairs("bosses_delight:soul_cooking", ModIds.ID_BD_SOUL_COOKING_POT),
                pairs(BossesDelightRecipeHandler.RECIPE_CLASS, ModIds.ID_BD_SOUL_COOKING_POT))
                .confirmPureProjection("灵魂锅食材与装盛容器由共享账本预留，成品在机器输出槽结算");
    }

    @Override
    public void registerBindingTargets() {
        bindIds(ModIds.BOSSES_DELIGHT, ModIds.ID_BD_SOUL_COOKING_POT, configFlag(),
                List.of("io.github.rcneg.bossesdelight.blocks.SoulCookingPotBlock"),
                List.of("bosses_delight:soul_cooking_pot"), ModIds.ID_BD_SOUL_COOKING_POT, true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new BossesDelightRecipeHandler()); }
}
