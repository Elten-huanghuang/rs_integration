package com.huanghuang.rsintegration.feature.resonance.magic;

import net.minecraft.nbt.CompoundTag;

import javax.annotation.Nullable;

/** 可绑定 RS 网络的共振魔法设施公共契约。 */
public interface ResonantNetworkBindable {
    boolean isBound();

    @Nullable
    CompoundTag binding();

    void setBinding(@Nullable CompoundTag next);

    void clearBinding();

    boolean isBoundTo(@Nullable CompoundTag next);

    boolean reachable();

    void serverTick();
}
