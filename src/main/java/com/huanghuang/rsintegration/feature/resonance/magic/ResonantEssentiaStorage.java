package com.huanghuang.rsintegration.feature.resonance.magic;

import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.Map;

/** 多要素共振源质容器的统一 RS 绑定与库存视图。 */
public interface ResonantEssentiaStorage extends ResonantNetworkBindable {
    long essentiaCapacity();

    long totalStoredEssentia();

    int storedAspectCount();

    @Nullable
    ResourceLocation filterAspect();

    long storedAmount(ResourceLocation aspectId);

    Map<ResourceLocation, Long> storedAspectsSnapshot();

    long insertEssentia(ResourceLocation aspectId, long amount, boolean simulate);

    long extractEssentia(ResourceLocation aspectId, long amount, boolean simulate);
}
