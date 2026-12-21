package com.huanghuang.rsintegration.client.widget;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;

/** 点击后保留输入焦点，仅在键盘导航时显示焦点高亮。 */
public final class WidgetHighlight {
    private WidgetHighlight() {}

    public static boolean visible(AbstractWidget widget) {
        return widget.isHovered() || widget.isFocused() && Minecraft.getInstance().getLastInputType().isKeyboard();
    }
}
