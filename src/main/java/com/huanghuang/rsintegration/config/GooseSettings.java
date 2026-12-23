package com.huanghuang.rsintegration.config;

import net.minecraftforge.common.ForgeConfigSpec;

/** Settings for the generic, registry-driven Goose doll collection loop. */
public final class GooseSettings {
    public final ForgeConfigSpec.BooleanValue enabled, drops, health, luck;
    public final ForgeConfigSpec.DoubleValue dropChance, maxDropChance, dropLuckHalfSaturation, healthPerModel, luckPerModel;
    public final ForgeConfigSpec.DoubleValue awakeningRatio;

    GooseSettings(ForgeConfigSpec.Builder builder) {
        builder.comment("大鹅玩偶。实体类型和收集分母按当前服务端已加载的生物注册表动态计算。")
                .push("gooseDoll");
        enabled = builder.define("enabled", true);
        drops = builder.define("enableModelDrops", true);
        dropChance = builder.comment("佩戴大鹅玩偶击杀生物时，掉落其模型玩偶的基础概率。")
                .defineInRange("modelDropChance", 0.10, 0.0, 1.0);
        maxDropChance = builder.comment("玩家幸运值加成后，模型玩偶掉落概率的递减上限（不低于基础概率）。")
                .defineInRange("modelMaxDropChance", 0.50, 0.0, 1.0);
        dropLuckHalfSaturation = builder.comment("幸运递减曲线的半饱和幸运值：base + (max - base) * luck / (luck + K)。")
                .defineInRange("modelDropLuckHalfSaturation", 20.0, 1.0, 1000.0);
        health = builder.define("enableHealthPerCollectedModel", true);
        healthPerModel = builder.comment("每收集一种模型增加的最大生命值，按生命值点数计算。")
                .defineInRange("healthPerModel", 0.5, 0.0, 1024.0);
        awakeningRatio = builder.comment("收集进度达到该比例时觉醒。")
                .defineInRange("awakeningRatio", 0.5, 0.0, 1.0);
        luck = builder.define("enableAwakenedLuck", true);
        luckPerModel = builder.comment("觉醒后每收集一种模型增加的幸运值。")
                .defineInRange("luckPerModel", 0.1, 0.0, 1024.0);
        builder.pop();
    }
}
