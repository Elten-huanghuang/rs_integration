package com.huanghuang.rsintegration.mods.vanilla;

import javax.annotation.Nullable;

public interface FurnaceOutputHook {
    void rsi$setAfterCooking(@Nullable Runnable listener);
}
