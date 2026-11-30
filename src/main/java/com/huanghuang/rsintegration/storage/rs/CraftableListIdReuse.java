package com.huanghuang.rsintegration.storage.rs;

import javax.annotation.Nullable;
import java.util.UUID;

/** 只在原生合成列表重建时，为新建条目沿用上次的编号。 */
public interface CraftableListIdReuse {
    void rsi$setCraftableId(@Nullable UUID id);
}
