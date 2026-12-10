package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 「直面坚守者」觉醒判定：戴着玩偶、视线可达且正对坚守者时，一次性写入玩家持久 NBT。
 *
 * <p>觉醒是永久的，之后只要戴着玩偶就一直生效，不需要再看坚守者。
 * 标记放在 {@link ServerPlayer#PERSISTED_NBT_TAG} 里，与「跳过人生」送玩偶
 * 用的是同一套持久化位置，死亡不掉。</p>
 */
@Mod.EventBusSubscriber(modid = RSIntegrationMod.MOD_ID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class DollVisionUnlock {

    /** 觉醒标记。 */
    static final String UNLOCKED_KEY = RSIntegrationMod.MOD_ID + ":doll_vision_unlocked";

    /** 视线判定每 10 tick 做一次就够了，不必逐 tick 扫实体。 */
    private static final int CHECK_INTERVAL_TICKS = 10;

    private DollVisionUnlock() {}

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) return;
        if (player.tickCount % CHECK_INTERVAL_TICKS != 0) return;
        CompoundTag data = player.getPersistentData();
        if (isUnlocked(data)) return;
        if (!player.isAlive() || !CuriosAccess.isPresent() || !DollCurioItem.isWearingDoll(player)) return;
        if (!DollWardenVision.seesWarden(player)) return;
        unlock(player, data);
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DollVisionSync.send(player, isUnlocked(player.getPersistentData()));
        }
    }

    public static boolean isUnlocked(CompoundTag playerData) {
        return playerData.getCompound(ServerPlayer.PERSISTED_NBT_TAG).getBoolean(UNLOCKED_KEY);
    }

    /** 写入觉醒标记；抽出成纯 NBT 操作便于单测。 */
    static void markUnlocked(CompoundTag playerData) {
        CompoundTag persisted = playerData.getCompound(ServerPlayer.PERSISTED_NBT_TAG);
        persisted.putBoolean(UNLOCKED_KEY, true);
        playerData.put(ServerPlayer.PERSISTED_NBT_TAG, persisted);
    }

    private static void unlock(ServerPlayer player, CompoundTag data) {
        markUnlocked(data);
        DollVisionSync.send(player, true);
        // 玩偶在头顶笑一声，作为「睁眼了」的反馈。
        player.level().playSound(null, player.blockPosition(), DollRegistry.HUANG_LOVE_LAUGH.get(),
                SoundSource.PLAYERS, 1.0F, 0.7F);
    }
}
