package com.huanghuang.rsintegration.storage.rs;

import javax.annotation.Nullable;
import java.util.UUID;

/** 仅本功能使用的真实网络序列化寿命标识；坐标不是所有权。 */
public interface PatternNetworkIdentity {
    @Nullable UUID rsi$patternAnchor();
    @Nullable UUID rsi$ensurePatternAnchor();
    @Nullable UUID rsi$patternCheckpoint();
    void rsi$setPatternCheckpoint(UUID checkpoint);
}
