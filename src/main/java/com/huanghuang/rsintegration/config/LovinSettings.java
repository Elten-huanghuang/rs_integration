package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;

/** World-specific settings. The integration mode itself must be available before data packs load. */
public final class LovinSettings {
    public final ForgeConfigSpec.BooleanValue looting, luck, immunity, experience, wing, talk;
    public final ForgeConfigSpec.IntValue baseLooting, awakenedLooting, hours, books, deaths, cooldown;
    public final ForgeConfigSpec.DoubleValue baseLuck, awakenedLuck, experienceBonus;
    public final ForgeConfigSpec.ConfigValue<List<? extends String>> immuneTypes;

    LovinSettings(ForgeConfigSpec.Builder b) {
        b.comment("Lovin 玩偶，功能头饰栏有效。两档的数值互斥。").push("lovin");
        looting = b.define("enableLooting", true);
        baseLooting = b.defineInRange("looting", 2, 0, Integer.MAX_VALUE);
        awakenedLooting = b.defineInRange("awakenedLooting", 3, 0, Integer.MAX_VALUE);
        luck = b.define("enableLuck", true);
        baseLuck = b.defineInRange("luck", 3.0, 0.0, 1024.0);
        awakenedLuck = b.defineInRange("awakenedLuck", 5.0, 0.0, 1024.0);
        immunity = b.define("enableImmunity", true);
        immuneTypes = b.comment("完整伤害类型注册名。忽略格式错误的项，空表不免疫。")
                .defineListAllowEmpty("immuneTypes", List.of("minecraft:fall", "minecraft:in_wall",
                        "minecraft:cactus", "minecraft:hot_floor", "minecraft:sweet_berry_bush",
                        "minecraft:falling_stalactite", "minecraft:fly_into_wall"), v -> v instanceof String);
        experience = b.define("enableExperience", true);
        experienceBonus = b.comment("觉醒后生物击杀经验的额外比例，0.5 表示增加 50%。")
                .defineInRange("experienceBonus", 0.5, 0.0, Double.MAX_VALUE);
        wing = b.comment("仅控制觉醒单翼外观。").define("showWing", true);
        hours = b.defineInRange("wornHours", 24, 1, Integer.MAX_VALUE);
        books = b.defineInRange("questBookOpens", 100, 1, Integer.MAX_VALUE);
        deaths = b.defineInRange("deaths", 100, 1, Integer.MAX_VALUE);
        talk = b.define("enableDialogue", true);
        cooldown = b.comment("右键对话冷却，单位为游戏刻。").defineInRange("dialogueCooldownTicks", 30, 0, Integer.MAX_VALUE);
        b.pop();
    }
}
