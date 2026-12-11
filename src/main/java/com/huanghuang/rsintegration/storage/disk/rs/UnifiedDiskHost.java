package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;

import javax.annotation.Nullable;
import java.util.UUID;

/** 归墟盘管理器的只读契约接口，打破 UnifiedDiskManager 与 UnifiedDiskRoot / UnifiedMountCoordinator 的环。 */
public interface UnifiedDiskHost {
    boolean enabled();

    @Nullable
    UnifiedDiskCore core(UUID id);
}
