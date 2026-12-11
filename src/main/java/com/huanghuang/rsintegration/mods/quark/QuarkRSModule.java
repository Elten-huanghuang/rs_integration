package com.huanghuang.rsintegration.mods.quark;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.mods.common.ModBootstrapSupport.registerHandler;

/** 夸克模组垂直切片：仅接管台阶转方块逻辑合成，不注册可绑定机器类型。 */
public final class QuarkRSModule implements IModIntegration {
    public static final QuarkRSModule INSTANCE = new QuarkRSModule();
    private QuarkRSModule() {}

    @Override public ForgeConfigSpec.BooleanValue configFlag() { return RSIntegrationConfig.ENABLE_QUARK; }
    @Override public String modId() { return ModIds.QUARK; }
    @Override public void registerModType() {}
    @Override public void registerBindingTargets() {}

    @Override
    public void registerRecipeHandler() {
        registerHandler(new QuarkSlabToBlockRecipeHandler());
        SlabToBlockDynamicTarget.register();
    }

    @Override
    public void initCommon() {
        RsiCore.LOGGER.debug("Quark slab-to-block integration initialized.");
    }
}
