package com.huanghuang.rsintegration.feature.resonance.magic;

import net.minecraft.resources.ResourceLocation;

import java.util.Map;

/** 跨维度共振 Vis 中继的绑定与六大初等要素 centivis 缓冲视图。 */
public interface ResonantVisStorage extends ResonantNetworkBindable {
    int visBufferCapacityPerPrimal();

    int totalBufferedCentivis();

    Map<ResourceLocation, Integer> bufferedCentivisSnapshot();
}
