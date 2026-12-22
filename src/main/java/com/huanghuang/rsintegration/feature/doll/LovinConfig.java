package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.common.ForgeConfigSpec;

import java.util.List;
import java.util.Objects;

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

    public static boolean immune(ResourceLocation type) {
        return read(LOVIN.immunity) && read(LOVIN.immuneTypes).contains(type.toString());
    }

    static List<ResourceLocation> immunities() {
        if (!read(LOVIN.immunity)) return List.of();
        return read(LOVIN.immuneTypes).stream().filter(id -> id.indexOf(':') > 0)
                .map(ResourceLocation::tryParse).filter(Objects::nonNull).distinct().toList();
    }

    public static int hours() { return read(LOVIN.hours); }
    public static int books() { return read(LOVIN.books); }
    public static int deaths() { return read(LOVIN.deaths); }
    public static boolean wingEnabled() { return read(LOVIN.wing); }
    public static boolean talkEnabled() { return read(LOVIN.talk); }
    public static int talkCooldown() { return read(LOVIN.cooldown); }
}
