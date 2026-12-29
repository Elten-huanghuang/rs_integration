package com.huanghuang.rsintegration.storage.rs;

import com.refinedmods.refinedstorage.api.network.INetwork;

import java.util.UUID;

/** 自有操作向原网恢复账本登记真实归墟盘；仅由当前归属入口显式提供。 */
@FunctionalInterface
public interface NativePatternDiskUse {
    boolean record(INetwork network, UUID worldId, UUID diskId);
}
