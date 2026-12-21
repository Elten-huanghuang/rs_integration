package com.huanghuang.rsintegration.crafting.ui;

import net.minecraft.client.gui.GuiGraphics;

public final class ClassicCheckbox {
    private ClassicCheckbox() {}

    public static void draw(GuiGraphics g, int cx, int cy, boolean checked, boolean active, boolean hovered) {
        int edge = !active ? 0xFF777777 : hovered ? 0xFFFFFFFF : 0xFFA0A0A0;
        g.fill(cx - 7, cy - 7, cx + 7, cy + 7, 0xFF000000);
        g.renderOutline(cx - 6, cy - 6, 12, 12, edge);
        if (checked) PlanControlIcon.CHECK.paint(g, cx, cy, 10, active ? 0xFFFFFFFF : 0xFF888888);
    }
}
