package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

/** 旅途馈赠与头衔里程碑。比例以百分数填写，零上限表示不封顶。 */
public final class PhoebeSettings {
    public final ForgeConfigSpec.BooleanValue speed, luck, looting, slots;
    public final ForgeConfigSpec.DoubleValue speedPerBiome, speedCap, luckPerStructure, luckCap;
    public final ForgeConfigSpec.IntValue biomeThreshold, structureThreshold, lootingBonus, slotBonus;
    public final List<ForgeConfigSpec.IntValue> milestones;

    PhoebeSettings(ForgeConfigSpec.Builder b) {
        b.comment("Phoebe 玩偶与苦旅旅行日记联动").push("phoebe");
        speed = b.comment("启用移速加成").define("enableSpeed", true);
        speedPerBiome = b.comment("每种群系增加的移速百分数").defineInRange("speedPerBiome", 1D, 0D, 1000D);
        speedCap = b.comment("移速加成百分数上限，0 不限").defineInRange("speedCap", 20D, 0D, 10000D);
        luck = b.comment("启用幸运加成").define("enableLuck", true);
        luckPerStructure = b.comment("每种结构增加的幸运值").defineInRange("luckPerStructure", .25D, 0D, 1024D);
        luckCap = b.comment("幸运加成上限，0 不限").defineInRange("luckCap", 5D, 0D, 1024D);
        looting = b.comment("启用抢夺加成").define("enableLooting", true);
        biomeThreshold = b.comment("群系种数严格超过此值获得抢夺").defineInRange("biomeThreshold", 10, 0, Integer.MAX_VALUE);
        lootingBonus = b.comment("额外抢夺等级").defineInRange("lootingBonus", 2, 0, 255);
        slots = b.comment("启用通用饰品槽奖励").define("enableSlots", true);
        structureThreshold = b.comment("结构种数严格超过此值获得通用槽").defineInRange("structureThreshold", 10, 0, Integer.MAX_VALUE);
        slotBonus = b.comment("额外通用饰品槽数").defineInRange("slotBonus", 1, 0, 64);
        b.comment("头衔所需种数，双类头衔要求群系和结构分别达标").push("titles");
        milestones = List.of(
                milestone(b, "spring", 5), milestone(b, "passerby", 10), milestone(b, "mountains", 20),
                milestone(b, "visitor", 5), milestone(b, "seeker", 10), milestone(b, "miracle", 20),
                milestone(b, "wanderer", 15), milestone(b, "relics", 25));
        b.pop(2);
    }

    private static ForgeConfigSpec.IntValue milestone(ForgeConfigSpec.Builder b, String key, int value) {
        return b.defineInRange(key, value, 1, Integer.MAX_VALUE);
    }
}
