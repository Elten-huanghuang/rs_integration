package com.huanghuang.rsintegration.feature.pattern.model;

import com.huanghuang.rsintegration.storage.StorageReference;

import javax.annotation.Nullable;
import java.util.UUID;

/** 不含原生网络、任务或玩家对象的不可变代次凭据，可安全进入规划线程。 */
public record PatternStamp(@Nullable StorageReference reference, @Nullable UUID player,
                           Mode mode, long version, long configVersion) {
    public enum Mode { DISABLED, UNAVAILABLE, INDETERMINATE, AUTHORIZED }

    public static final PatternStamp DISABLED = new PatternStamp(null, null, Mode.DISABLED, 0, 0);

    public boolean enabled() { return mode != Mode.DISABLED; }
}
