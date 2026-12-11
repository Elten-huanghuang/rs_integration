package com.huanghuang.rsintegration.mods.cthulhucreatures;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.*;

public final class CthulhuCreaturesRSModule implements IModIntegration {
    public static final CthulhuCreaturesRSModule INSTANCE = new CthulhuCreaturesRSModule();
    public static final String PACKAGE = FleshAltarRecipeHandler.PACKAGE;
    public static final String BLOCK_ID = "cthulhu_creatures:flesh_altar";

    private CthulhuCreaturesRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_CTHULHU_CREATURES; }
    @Override public String modId() { return ModIds.CTHULHU_CREATURES; }

    @Override
    public void registerModType() {
        typeJei(ModIds.ID_CTHULHU_FLESH_ALTAR, s(FleshAltarRecipeHandler.RECIPE_CLASS),
                s("block.cthulhu_creatures.flesh_altar"), FleshAltarBatchDelegate::new,
                singles(BLOCK_ID), singles(FleshAltarRecipeHandler.RECIPE_CLASS))
                .confirmPureProjection("血肉祭坛按槽位消耗确定数量材料，产物由机器租约隔离并回收");
    }

    @Override
    public void registerBindingTargets() {
        bind(modId(), ModIds.ID_CTHULHU_FLESH_ALTAR, configFlag(), PACKAGE + "FleshAltarBlock", true);
    }

    @Override public void registerRecipeHandler() { registerHandler(new FleshAltarRecipeHandler()); }
}
