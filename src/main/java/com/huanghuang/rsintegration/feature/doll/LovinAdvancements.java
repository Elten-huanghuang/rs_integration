package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.advancements.Advancement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;

/** Lovin 的原版进度仅展示服务端已确认的记录，领取玩偶和解锁能力由 LovinService 处理。 */
public final class LovinAdvancements {
    // 下标对应存档中的头衔位，稳定名称也用于手选头衔。清单按模型编号排序，不能直接用作位序。
    static final List<String> TITLES = List.of(
            "corpse", "steamed", "smoked", "fried", "braised", "secret",
            "frozen", "sakura", "fermented", "dried", "drunk", "chaos_fly",
            "recognition", "family", "star_craft", "patience", "quest_book",
            "reflection", "difficulty", "outdo", "ancestor");
    private static final List<ResourceLocation> TITLE_IDS = TITLES.stream().map(LovinAdvancements::id).toList();
    private static final ResourceLocation FIRST = id("first_grub");
    private static final ResourceLocation AWAKENED = id("awakened");

    private LovinAdvancements() {}

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "doll/lovin/" + path);
    }

    /** 由联动服务在记录变化、登录和重载时调用。获赠的玩偶也能独立解锁喂食、佩戴和觉醒进度。 */
    public static void restore(ServerPlayer player, boolean first, boolean awakened, int titles) {
        if (first) award(player, FIRST);
        for (int i = 0; i < TITLE_IDS.size(); i++) {
            if ((titles & (1 << i)) != 0) award(player, TITLE_IDS.get(i));
        }
        if (awakened) award(player, AWAKENED);
    }

    private static void award(ServerPlayer player, ResourceLocation id) {
        // 数据包重载会替换进度对象，也可能移除可选内容。只缓存 ID。
        Advancement node = player.server.getAdvancements().getAdvancement(id);
        if (node == null) return;
        var progress = player.getAdvancements();
        if (!progress.getOrStartProgress(node).isDone()) progress.award(node, "unlocked");
    }
}
