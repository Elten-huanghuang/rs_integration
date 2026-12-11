package com.huanghuang.rsintegration.client.storage;

import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.disk.UnifiedDiskVisibility;
import net.minecraft.client.Minecraft;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.fml.ModList;

/** 登录时更新展示，切换服务器不会沿用上一台服务器的开关。 */
@OnlyIn(Dist.CLIENT)
public final class UnifiedDiskClientVisibility {
    private static volatile Runnable jeiRefreshHook = () -> {};

    private UnifiedDiskClientVisibility() {}

    public static void registerJeiRefreshHook(Runnable hook) {
        if (hook != null) jeiRefreshHook = hook;
    }

    public static void fromServer(boolean enabled) {
        UnifiedDiskVisibility.fromServer(enabled);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null && minecraft.player != null && minecraft.getConnection() != null) {
            var parameters = new CreativeModeTab.ItemDisplayParameters(minecraft.getConnection().enabledFeatures(),
                    minecraft.player.canUseGameMasterBlocks(), minecraft.level.registryAccess());
            RsiItems.RSI_TAB.get().buildContents(parameters);
            CreativeModeTabs.searchTab().buildContents(parameters);
        }
        if (ModList.get().isLoaded("jei")) jeiRefreshHook.run();
        if (ModList.get().isLoaded("emi")) {
            // EMI 重载接口不属于稳定 API，反射隔离版本差异及可选依赖。
            try { Class.forName("dev.emi.emi.runtime.EmiReloadManager").getMethod("reload").invoke(null); }
            catch (ReflectiveOperationException exception) {
                RsiCore.LOGGER.warn("[RSI] EMI 统一盘显示刷新失败", exception);
            }
        }
    }
}
