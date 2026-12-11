package com.huanghuang.rsintegration.mods.rs.monitor;

import com.huanghuang.rsintegration.crafting.monitor.MonitorCellStyle;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.MonitorAmountsAccessor;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.MonitorErrorAccessor;
import com.refinedmods.refinedstorage.api.autocrafting.craftingmonitor.ICraftingMonitorElement;

/** 可配置的状态底色；颜色覆盖整格，文字与数量仍保留各自含义。 */
final class MonitorGridStyle {
    private MonitorGridStyle() {}
    static MonitorCellStyle nativeElement(ICraftingMonitorElement element) {
        if (element instanceof RsiMonitorElement material) return material.style();
        if (element instanceof MonitorErrorAccessor) return MonitorCellStyle.BLOCKED;
        if (element instanceof MonitorAmountsAccessor amount) {
            if (amount.rsi$missing() > 0) return MonitorCellStyle.BLOCKED;
            if (amount.rsi$processing() > 0 || amount.rsi$crafting() > 0) return MonitorCellStyle.RUNNING;
            if (amount.rsi$scheduled() > 0) return MonitorCellStyle.SCHEDULED;
        }
        return MonitorCellStyle.STORED;
    }
}
