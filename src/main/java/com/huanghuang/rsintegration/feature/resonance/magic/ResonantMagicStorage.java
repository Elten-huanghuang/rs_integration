package com.huanghuang.rsintegration.feature.resonance.magic;

import com.huanghuang.rsintegration.magic.model.MagicResourceKind;

/** 共振魔法容器的统一 RS 绑定与库存视图。 */
public interface ResonantMagicStorage extends ResonantNetworkBindable {
    MagicResourceKind resourceKind();
    long resourceCapacity();
    long currentAmount();
    int insert(int amount);
    int extract(int amount);
}
