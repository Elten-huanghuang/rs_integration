package com.huanghuang.rsintegration.client.widget;

import net.minecraft.client.gui.GuiGraphics;

/** Monochrome glyphs in the 16px content area of an RS SideButton. */
public enum RsSideIcon {
    BACKPACK, MACHINES, MONITOR, ALL, ITEMS, FLUID;

    private static final int INK = 0xFF373737;

    public void draw(GuiGraphics g, int x, int y) {
        g.drawManaged(() -> {
            switch (this) {
                case BACKPACK -> {
                    g.renderOutline(x + 5, y + 2, 6, 3, INK);
                    g.renderOutline(x + 3, y + 4, 10, 10, INK);
                    g.fill(x + 4, y + 5, x + 12, y + 7, INK);
                    g.renderOutline(x + 5, y + 9, 6, 4, INK);
                    g.fill(x + 2, y + 8, x + 3, y + 13, INK);
                    g.fill(x + 13, y + 8, x + 14, y + 13, INK);
                }
                case MACHINES -> {
                    for (int row = 2; row <= 8; row += 6) {
                        g.renderOutline(x + 2, y + row, 12, 5, INK);
                        g.fill(x + 4, y + row + 2, x + 6, y + row + 3, INK);
                        g.fill(x + 8, y + row + 2, x + 12, y + row + 3, INK);
                    }
                }
                case MONITOR -> {
                    g.renderOutline(x + 2, y + 2, 12, 10, INK);
                    for (int i = 0; i < 3; i++)
                        g.fill(x + 4 + 3*i, y + 8 - 2*i, x + 6 + 3*i, y + 10, INK);
                    g.fill(x + 7, y + 12, x + 9, y + 13, INK);
                    g.fill(x + 5, y + 13, x + 11, y + 14, INK);
                }
                case ALL -> {
                    for (int i = 0; i < 4; i++)
                        g.fill(x + 3 + i%2*6, y + 3 + i/2*6, x + 7 + i%2*6, y + 7 + i/2*6, INK);
                }
                case ITEMS -> {
                    g.renderOutline(x + 3, y + 3, 10, 10, INK);
                    g.fill(x + 4, y + 6, x + 12, y + 7, INK);
                    g.fill(x + 7, y + 7, x + 9, y + 9, INK);
                }
                case FLUID -> {
                    for (int i = 0; i < 4; i++)
                        g.fill(x + 7 - i, y + 2 + 2*i, x + 9 + i, y + 11, INK);
                    g.fill(x + 5, y + 11, x + 11, y + 12, INK);
                    g.fill(x + 6, y + 12, x + 10, y + 13, INK);
                }
            }
        });
    }
}
