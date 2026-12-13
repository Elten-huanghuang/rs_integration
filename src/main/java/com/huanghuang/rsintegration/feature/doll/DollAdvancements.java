package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.advancements.Advancement;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;

/** 玩偶进度沿用头衔与形态的存档记录，原版进度只负责展示。 */
final class DollAdvancements {
    private DollAdvancements() {}

    static void restore(ServerPlayer player) {
        CompoundTag data = player.getPersistentData();
        CompoundTag saved = data.getCompound(ServerPlayer.PERSISTED_NBT_TAG);
        awardStyles(player, saved.getInt(DollTitle.STYLES));
        int unlocked = saved.getInt(DollTitle.NOTIFIED);
        // 视觉觉醒早于头衔系统，这些玩家也已经佩戴过玩偶。
        if (DollVisionUnlock.isUnlocked(data)) unlocked |= DollTitle.FAMILY.bit | DollTitle.WATCH.bit;
        awardTitles(player, unlocked);
    }

    static void awardStyles(ServerPlayer player, int styles) {
        if (styles == 0) return;
        Advancement collector = player.server.getAdvancements().getAdvancement(DollTitle.COLLECTOR.advancementId());
        if (collector == null) return;
        for (DollDisplayStyle style : DollDisplayStyle.values()) {
            if ((styles & (1 << style.ordinal())) != 0) {
                player.getAdvancements().award(collector, style.getSerializedName());
            }
        }
    }

    /** 有原版进度时只弹出进度提示；数据包移除进度时仍保留原有头衔提示。 */
    static int awardTitles(ServerPlayer player, int unlocked) {
        int fallback = 0;
        for (DollTitle title : DollTitle.TIERS) {
            if (!title.available(unlocked)) continue;
            Advancement advancement = player.server.getAdvancements().getAdvancement(title.advancementId());
            if (advancement == null) {
                fallback |= title.bit;
            } else if (title != DollTitle.COLLECTOR) {
                player.getAdvancements().award(advancement, "unlocked");
            }
        }
        return fallback;
    }
}
