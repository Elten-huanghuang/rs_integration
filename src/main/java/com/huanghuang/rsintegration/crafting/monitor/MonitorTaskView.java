package com.huanghuang.rsintegration.crafting.monitor;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.UUID;
import java.util.function.Supplier;

public record MonitorTaskView(UUID id, Component title, Component progress, @Nullable MonitorDiagnostics.Kind diagnosis, float fraction,
                              MonitorIcon icon, TooltipDrawer tooltip, @Nullable Supplier<Component> elapsedLabel) {
    @FunctionalInterface
    public interface TooltipDrawer {
        void draw(Font font, GuiGraphics graphics, int x, int y);
    }
}
