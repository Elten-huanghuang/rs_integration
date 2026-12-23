package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraftforge.common.ForgeConfigSpec;

import static com.huanghuang.rsintegration.config.RSIntegrationConfig.LOVIN;

public final class LovinConfig {
    private LovinConfig() {}

    public static boolean enabled() {
        return !RSIntegrationConfig.COMMON_SPEC.isLoaded() || "auto".equals(RSIntegrationConfig.LOVIN_MODE.get());
    }

    private static <T> T read(ForgeConfigSpec.ConfigValue<T> value) {
        return RSIntegrationConfig.SERVER_SPEC.isLoaded() ? value.get() : value.getDefault();
    }

    public static int looting(boolean awake) {
        return read(LOVIN.looting) ? read(awake ? LOVIN.awakenedLooting : LOVIN.baseLooting) : 0;
    }

    public static double luck(boolean awake) {
        return read(LOVIN.luck) ? read(awake ? LOVIN.awakenedLuck : LOVIN.baseLuck) : 0;
    }

    public static double experienceBonus() {
        return read(LOVIN.experience) ? read(LOVIN.experienceBonus) : 0;
    }

    static int jumpsPerFood() { return read(LOVIN.airJump) ? read(LOVIN.jumpsPerFood) : 0; }
    static int maxAirJumps() { return read(LOVIN.maxAirJumps); }
    static double airJumpPower() { return read(LOVIN.airJumpPower); }
    static double reflectionChance() { return read(LOVIN.reflectionChance); }

    public static int hours() { return read(LOVIN.hours); }
    public static int books() { return read(LOVIN.books); }
    public static int deaths() { return read(LOVIN.deaths); }
    public static boolean wingEnabled() { return read(LOVIN.wing); }
    public static boolean talkEnabled() { return read(LOVIN.talk); }
    public static int talkCooldown() { return read(LOVIN.cooldown); }
}
