package com.huanghuang.rsintegration.mods.enigmaticlegacy;

import com.huanghuang.rsintegration.crafting.planning.CustomNbtMatcher;
import net.minecraft.resources.ResourceLocation;

public final class EnigmaticLegacyPlanning {
    private EnigmaticLegacyPlanning() {}

    public static void register() {
        // 脚本的 IntTag 与实际产物的 ByteTag 都表示已污染，只允许这一个物品使用该语义。
        CustomNbtMatcher.registerEquivalence(new ResourceLocation("enigmaticlegacy", "earth_heart"),
                (expected, actual) -> expected != null && actual != null
                        && expected.getBoolean("isTainted") && actual.getBoolean("isTainted"));
    }
}
