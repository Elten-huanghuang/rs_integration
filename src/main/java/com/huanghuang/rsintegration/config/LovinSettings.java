package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

/** 按世界保存的设置。联动模式需要在数据包加载前确定。 */
public final class LovinSettings {
    public final ForgeConfigSpec.BooleanValue looting, luck, airJump, experience, wing, talk;
    public final ForgeConfigSpec.IntValue baseLooting, awakenedLooting, hours, books, deaths, cooldown;
    public final ForgeConfigSpec.IntValue jumpsPerFood, maxAirJumps;
    public final ForgeConfigSpec.DoubleValue baseLuck, awakenedLuck, experienceBonus, airJumpPower, reflectionChance;

    LovinSettings(ForgeConfigSpec.Builder b) {
        b.comment("Lovin 玩偶。佩戴在功能头饰栏时生效，喂齐 13 种蛆后觉醒，觉醒前后的加成不叠加。").push("lovin");
        looting = b.comment("启用抢夺加成。").define("enableLooting", true);
        baseLooting = b.comment("觉醒前额外抢夺等级。").defineInRange("looting", 2, 0, Integer.MAX_VALUE);
        awakenedLooting = b.comment("觉醒后额外抢夺等级。").defineInRange("awakenedLooting", 3, 0, Integer.MAX_VALUE);
        luck = b.comment("启用幸运加成。").define("enableLuck", true);
        baseLuck = b.comment("觉醒前额外幸运值。").defineInRange("luck", 3.0, 0.0, 1024.0);
        awakenedLuck = b.comment("觉醒后额外幸运值。").defineInRange("awakenedLuck", 5.0, 0.0, 1024.0);
        airJump = b.comment("启用多段跳。离地后松开再按跳跃键，落地恢复次数。").define("enableAirJump", true);
        jumpsPerFood = b.comment("每喂食一种新蛆增加的空中跳跃次数，重复喂食不叠加。")
                .defineInRange("airJumpsPerFood", 1, 1, 64);
        maxAirJumps = b.comment("每次离地可用的空中跳跃次数上限，不含地面起跳。")
                .defineInRange("maxAirJumps", 13, 1, 64);
        airJumpPower = b.comment("空中起跳的基础竖直速度（格/刻），原版普通跳跃为 0.42，另加跳跃提升效果。")
                .defineInRange("airJumpPower", 0.42, 0.1, 2.0);
        experience = b.comment("启用觉醒后的击杀经验加成。").define("enableExperience", true);
        experienceBonus = b.comment("觉醒后生物击杀经验的额外比例，0.5 表示增加 50%。")
                .defineInRange("experienceBonus", 0.5, 0.0, Double.MAX_VALUE);
        wing = b.comment("仅控制觉醒单翼外观。").define("showWing", true);
        hours = b.comment("解锁头衔所需的累计佩戴小时数。").defineInRange("wornHours", 24, 1, Integer.MAX_VALUE);
        books = b.comment("解锁头衔所需的佩戴期间打开任务书次数。").defineInRange("questBookOpens", 100, 1, Integer.MAX_VALUE);
        deaths = b.comment("解锁头衔所需的佩戴期间死亡次数。").defineInRange("deaths", 100, 1, Integer.MAX_VALUE);
        talk = b.comment("启用玩偶对话、赠礼和复活台词。").define("enableDialogue", true);
        reflectionChance = b.comment("解锁「找找自己原因」后，佩戴时死亡触发复活台词的概率。0 为关闭，1 为必定触发。")
                .defineInRange("reflectionChance", 1.0 / 6, 0.0, 1.0);
        cooldown = b.comment("右键对话冷却，单位为游戏刻。").defineInRange("dialogueCooldownTicks", 30, 0, Integer.MAX_VALUE);
        b.pop();
    }
}
