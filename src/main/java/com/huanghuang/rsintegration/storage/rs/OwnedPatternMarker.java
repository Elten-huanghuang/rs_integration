package com.huanghuang.rsintegration.storage.rs;

import javax.annotation.Nullable;
import java.util.UUID;

/** 原生任务自身存档保留所有权标记；仅自有标准任务使用。 */
public interface OwnedPatternMarker {
    @Nullable UUID rsi$patternNonce();
    @Nullable UUID rsi$patternOwner();
    @Nullable UUID rsi$patternParent();
    @Nullable UUID rsi$patternNetwork();
    void rsi$setPatternOwnership(UUID nonce, UUID owner, UUID parent, UUID network);
}
