package com.huanghuang.rsintegration.mods.rs.monitor;

import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.widget.sidebutton.SideButton;

/** 外框、悬停效果和提示框由 RS 绘制。 */
abstract class MonitorSideButton extends SideButton {
    protected MonitorSideButton(BaseScreen<?> screen) { super(screen); }
}
