package com.huanghuang.rsintegration.mods.lightmanscurrency;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.ftbquests.QuestWallet;
import com.huanghuang.rsintegration.mods.IModIntegration;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.common.MinecraftForge;

/**
 * Lightman's Currency 可选集成。
 *
 * <p>提供钱包与存储网络之间的自动搬运，以及 FTB 任务的可用材料扩展。</p>
 */
public final class LightmansCurrencyRSModule implements IModIntegration {
    public static final LightmansCurrencyRSModule INSTANCE = new LightmansCurrencyRSModule();

    private LightmansCurrencyRSModule() {}

    @Override
    public ForgeConfigSpec.BooleanValue configFlag() {
        return RSIntegrationConfig.ENABLE_LIGHTMANS_CURRENCY;
    }

    @Override
    public String modId() {
        return ModIds.LIGHTMANS_CURRENCY;
    }

    @Override
    public void registerModType() {}

    @Override
    public void registerBindingTargets() {}

    @Override
    public void registerRecipeHandler() {}

    @Override
    public void initCommon() {
        if (!LightmansCurrencyBridge.isAvailable()) return;
        if (RSIntegrationConfig.LC_WALLET_COURIER.get()) {
            MinecraftForge.EVENT_BUS.addListener(LightmansCurrencyWalletCourier::onServerTick);
        }
        QuestWallet.register(player -> {
            if (!RSIntegrationConfig.LC_QUEST_WALLET.get()) return null;
            var wallet = LightmansCurrencyBridge.open(player);
            return wallet == null ? null : new QuestWallet(wallet.inventory(),
                    LightmansCurrencyBridge::isCoin, wallet::save);
        });
    }
}
