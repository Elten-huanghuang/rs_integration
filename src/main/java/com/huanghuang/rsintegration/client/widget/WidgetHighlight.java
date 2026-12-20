package com.huanghuang.rsintegration.client.widget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;

/** Mouse clicks retain focus for input dispatch, but only keyboard navigation needs a focus highlight. */
public final class WidgetHighlight {
    private WidgetHighlight() {}

    public static boolean visible(AbstractWidget widget) {
        return widget.isHovered() || widget.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }
}
