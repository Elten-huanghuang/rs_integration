package com.huanghuang.rsintegration.feature.pattern.lookup;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;

import javax.annotation.Nullable;

/** 无法证明已冻结全部依赖边的旧入口；有授权样板时不可用未验证的普通路线代替。 */
public final class PatternLegacyGate {
    private PatternLegacyGate() {}

    /** null 表示可能存在尚未核查的样板。禁用、不获准访问样板或确认空目录都保留旧入口。 */
    @Nullable
    public static PatternStamp capture(ServerPlayer player, @Nullable CraftStorageEndpoint endpoint) {
        if (!PatternRequest.enabled()) return PatternStamp.DISABLED;
        var request = PatternRequest.open(player, endpoint == null ? null : endpoint.session());
        return switch (request.stamp().mode()) {
            case DISABLED, UNAVAILABLE -> request.stamp();
            case INDETERMINATE -> null;
            case AUTHORIZED -> request.isKnownEmpty() ? request.stamp() : null;
        };
    }
}
