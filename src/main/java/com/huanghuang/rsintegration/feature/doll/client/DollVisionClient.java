package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.doll.DollCurioItem;
import com.huanghuang.rsintegration.feature.doll.DollVisionSync.Update;
import com.huanghuang.rsintegration.feature.doll.DollWardenVision;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * 晃晃玩偶「直视坚守者」觉醒后的客户端表现。
 *
 * <p>觉醒一次即永久：服务端判定并持久化，这里只接收标记；之后只要戴着玩偶
 * 就一直把亮度拉满，不需要继续盯着坚守者。摘下玩偶或关闭配置会平滑退回。</p>
 */
@OnlyIn(Dist.CLIENT)
public final class DollVisionClient {

    private static float alpha;
    private static boolean unlocked;

    private DollVisionClient() {}

    static void accept(Update update) {
        unlocked = update.unlocked();
    }

    @SubscribeEvent
    public static void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        boolean wants = player != null
                && minecraft.level != null
                && player.isAlive()
                && unlocked
                && RSIntegrationConfig.enabled(
                        RSIntegrationConfig.CLIENT_SPEC, RSIntegrationConfig.DOLL_WARDEN_VISION)
                && CuriosAccess.isPresent()
                && DollCurioItem.isWearingDoll(player);
        alpha = DollWardenVision.approach(alpha, wants);
    }

    /** 供光贴图注入读取的提亮比例；0 表示保留原光照。 */
    public static float lightBoost() {
        return alpha;
    }

    /** 供能力面板显示「已觉醒 / 未觉醒」。 */
    public static boolean isUnlocked() {
        return unlocked;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        alpha = 0.0F;
        unlocked = false;
    }
}
