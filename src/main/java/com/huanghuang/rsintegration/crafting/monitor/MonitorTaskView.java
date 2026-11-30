package com.huanghuang.rsintegration.crafting.monitor;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.UUID;

public record MonitorTaskView(UUID id, Component title, Component progress, @Nullable MonitorDiagnostics.Kind diagnosis, float fraction,
                              MonitorIcon icon, TooltipDrawer tooltip) {
    @FunctionalInterface
    public interface TooltipDrawer {
        void draw(Font font, GuiGraphics graphics, int x, int y);
    }
}
