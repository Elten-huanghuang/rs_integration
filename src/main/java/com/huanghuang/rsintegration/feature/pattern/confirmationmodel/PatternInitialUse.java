package com.huanghuang.rsintegration.feature.pattern.confirmationmodel;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;

import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;

import javax.annotation.Nullable;
import java.util.Map;
import java.util.Objects;

/** 纯值的普通初始实物证明；不持有网络、玩家、执行账户或整份求解图。 */
public record PatternInitialUse(PatternStamp stamp, MaterialSourceSelection sources,
                                Map<FrozenKey, InitialLine> lines, Detail detail) {
    public PatternInitialUse {
        Objects.requireNonNull(stamp);
        Objects.requireNonNull(sources);
        Objects.requireNonNull(detail);
        lines = Map.copyOf(lines);
    }

    /** 认证只允许真实网络支付，不要求用户关闭未使用的可选随身来源。 */
    public boolean fullyNetworkFunded(Map<FrozenKey, Long> networkShares) {
        if (detail != Detail.NONE || !sources.storageNetwork() || lines.size() != networkShares.size()) return false;
        for (var entry : lines.entrySet()) {
            if (entry.getValue().amount() <= 0
                    || !Objects.equals(networkShares.get(entry.getKey()), entry.getValue().amount())) return false;
        }
        return true;
    }

    public enum Detail {
        NONE, INCOMPLETE_PREVIEW, UNKNOWN_RSI_SOURCE, RAW_IDENTITY_UNVERIFIED, AMBIGUOUS_RAW_TAG,
        STOCK_UNAVAILABLE, CARRIED_UNVERIFIED, NETWORK_SOURCE_DISABLED, AMOUNT_LIMIT,
        AMOUNT_OVERFLOW, SIMULATION_UNVERIFIED, STOCK_CHANGED, SHORTAGE
    }

    /** 普通消费端的真实初始物料，而不是该端口计划产生的中间物或外部报价。 */
    public record InitialLine(StackKey logical, long amount, @Nullable FrozenKey emptyTagAlias) {}

}
