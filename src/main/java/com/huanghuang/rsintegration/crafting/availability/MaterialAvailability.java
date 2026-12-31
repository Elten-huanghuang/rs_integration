package com.huanghuang.rsintegration.crafting.availability;

import java.util.Locale;

/** Availability of the item inputs for one recipe execution, not machine readiness. */
public enum MaterialAvailability {
    UNKNOWN, MISSING, READY,
    /** 只证明存在精确样板，材料与执行条件留给正式预览核验。 */
    PATTERN;

    public String translationKey() {
        return "rsi.recipe.materials." + name().toLowerCase(Locale.ROOT);
    }
}
