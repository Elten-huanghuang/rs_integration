package com.huanghuang.rsintegration.mods.rs.monitor;

import com.refinedmods.refinedstorage.screen.BaseScreen;
import com.refinedmods.refinedstorage.screen.widget.sidebutton.SideButton;

/** RS owns the frame, hover overlay and tooltip. */
abstract class MonitorSideButton extends SideButton {
    protected MonitorSideButton(BaseScreen<?> screen) { super(screen); }
}
