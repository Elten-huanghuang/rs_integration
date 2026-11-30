package com.huanghuang.rsintegration.crafting.monitor;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.fluids.FluidStack;

@FunctionalInterface
public interface MonitorIcon {
    void draw(GuiGraphics graphics, int x, int y);

    @FunctionalInterface
    public interface FluidDrawer {
        void draw(GuiGraphics graphics, int x, int y, FluidStack fluid);
    }
}
