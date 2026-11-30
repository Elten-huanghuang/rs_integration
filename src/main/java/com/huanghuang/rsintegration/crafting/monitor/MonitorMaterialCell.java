package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.client.gui.CraftingUiStyle;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

public interface MonitorMaterialCell {
    int color();
    List<Component> tooltip();
    void draw(GuiGraphics graphics, int x, int y, int width, int height);

    static MonitorMaterialCell from(CraftMaterialView.Row row, boolean complete) {
        var icon = row.material().toStack(1);
        var labels = new ArrayList<Component>();
        if (row.available() > 0) labels.add(amount("available", row.available()));
        if (row.crafting() > 0) labels.add(amount("crafting", row.crafting()));
        if (row.scheduled() > 0) labels.add(amount("scheduled", row.scheduled()));
        if (row.toExtract() > 0) labels.add(amount("to_extract", row.toExtract()));
        if (row.processing() > 0) labels.add(amount("processing", row.processing()));
        if (row.uncertain()) labels.add(Component.translatable("rsi.monitor.material.uncertain"));
        if (labels.isEmpty()) labels.add(Component.translatable("rsi.monitor.material.settled"));
        String unit = InkFluidSupport.isToken(icon) ? " mB" : "";
        var tooltip = new ArrayList<>(List.of(icon.getHoverName(), Component.translatable("rsi.monitor.material.scope"),
                exact("available", row.available(), unit), exact("processing", row.processing(), unit),
                exact("crafting", row.crafting(), unit), exact("scheduled", row.scheduled(), unit),
                exact("to_extract", row.toExtract(), unit), exact("produced", row.produced(), unit)));
        if (row.uncertain()) tooltip.add(Component.translatable("rsi.monitor.material.uncertain_hint"));
        if (!complete) tooltip.add(Component.translatable("rsi.monitor.material.partial"));
        return new TextCell(style(row), (g, x, y) -> InkFluidRenderer.render(g, icon, x, y), labels, tooltip);
    }

    static MonitorCellStyle style(CraftMaterialView.Row row) {
        if (row.processing() > 0 || row.crafting() > 0) return MonitorCellStyle.RUNNING;
        if (row.scheduled() > 0 || row.toExtract() > 0 || row.uncertain()) return MonitorCellStyle.SCHEDULED;
        return MonitorCellStyle.STORED;
    }

    static Component amount(String key, long value) {
        return Component.translatable("rsi.monitor.material." + key, CompactQuantityFormat.format(value));
    }

    private static Component exact(String key, long value, String unit) {
        return Component.translatable("rsi.monitor.material." + key, value + unit);
    }

    record TextCell(MonitorCellStyle style, MonitorIcon icon, List<Component> lines,
                    List<Component> tooltip) implements MonitorMaterialCell {
        public TextCell {
            lines = List.copyOf(lines);
            tooltip = List.copyOf(tooltip);
        }

        @Override public int color() { return style.color(); }

        @Override public void draw(GuiGraphics graphics, int x, int y, int width, int height) {
            var font = Minecraft.getInstance().font;
            icon.draw(graphics, x + width - 20, y + (height - 16) / 2);
            int lineHeight = font.lineHeight + 1;
            int shown = Math.min(lines.size(), Math.max(1, (height - 4) / lineHeight));
            int textTop = y + (height - shown * lineHeight + 1) / 2;
            for (int line = 0; line < shown; line++) {
                graphics.drawString(font, CraftingUiStyle.fit(font, lines.get(line).getString(), width - 26),
                        x + 3, textTop + line * lineHeight, CraftingUiStyle.text(), false);
            }
            if (lines.size() > shown) graphics.drawString(font, "+", x + width - 8, y + height - 9, CraftingUiStyle.text(), false);
        }
    }
}
