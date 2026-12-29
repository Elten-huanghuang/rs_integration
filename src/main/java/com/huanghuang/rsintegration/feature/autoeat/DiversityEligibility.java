package com.huanghuang.rsintegration.feature.autoeat;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.world.item.Item;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;

/** 自动进食和点餐共用 Sol Carrot 的实时判定，不缓存配置计算结果。 */
public final class DiversityEligibility {
    private static final Method SHOULD_COUNT = resolve();

    private DiversityEligibility() {}

    private static Method resolve() {
        if (ModList.get() == null || !ModList.get().isLoaded("solcarrot")) return null;
        try {
            return Class.forName("com.cazsius.solcarrot.SOLCarrotConfig").getMethod("shouldCount", Item.class);
        } catch (ReflectiveOperationException | LinkageError failure) {
            RsiCore.LOGGER.warn("无法读取 Sol Carrot 食物规则，保留普通点餐功能", failure);
            return null;
        }
    }

    static boolean available() {
        return SHOULD_COUNT != null;
    }

    public static boolean counts(Item item) {
        if (SHOULD_COUNT == null) return true;
        try {
            return Boolean.TRUE.equals(SHOULD_COUNT.invoke(null, item));
        } catch (ReflectiveOperationException | LinkageError failure) {
            RsiCore.LOGGER.debug("无法判断食物是否计入多样饮食 {}", item, failure);
            return false;
        }
    }
}
