package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public interface MonitorMaterialCell {
    MonitorCellStyle style();
    List<Component> tooltip();
    void draw(GuiGraphics graphics, int x, int y, int width, int height);

    static MonitorMaterialCell from(CraftMaterialView.Row row, boolean complete) {
        var icon = row.material().toStack(1);
        var labels = new ArrayList<Component>();
        if (row.processing() > 0) labels.add(amount("processing", row.processing()));
        if (row.crafting() > 0) labels.add(amount("crafting", row.crafting()));
        if (row.scheduled() > 0) labels.add(amount("scheduled", row.scheduled()));
        if (row.toExtract() > 0) labels.add(amount("to_extract", row.toExtract()));
        if (row.available() > 0) labels.add(amount("available", row.available()));
        if (row.uncertain()) labels.add(Component.translatable("rsi.monitor.material.uncertain"));
        if (labels.isEmpty()) labels.add(Component.translatable("rsi.monitor.material.settled"));
        String unit = InkFluidSupport.isToken(icon) ? " mB" : "";
        var style = style(row);
        // 保留固定索引顺序以兼容 NativeMonitorContractTest 等既有契约（索引 2 为 available 精确量）
        var tooltip = new ArrayList<>(List.of(
                PlanTooltips.titleText(tooltipColor(style), icon.getHoverName().getString()),
                Component.translatable("rsi.monitor.material.scope").withStyle(ChatFormatting.GRAY),
                exact("available", row.available(), unit, ChatFormatting.WHITE),
                exact("processing", row.processing(), unit, ChatFormatting.AQUA),
                exact("crafting", row.crafting(), unit, ChatFormatting.AQUA),
                exact("scheduled", row.scheduled(), unit, ChatFormatting.GOLD),
                exact("to_extract", row.toExtract(), unit, ChatFormatting.GOLD),
                exact("produced", row.produced(), unit, ChatFormatting.GREEN)));
        if (row.uncertain()) tooltip.add(Component.translatable("rsi.monitor.material.uncertain_hint").withStyle(ChatFormatting.GOLD));
        if (!complete) tooltip.add(Component.translatable("rsi.monitor.material.partial").withStyle(ChatFormatting.GRAY));
        return new TextCell(style, icon.getHoverName(), (g, x, y) -> InkFluidRenderer.render(g, icon, x, y), labels, tooltip);
    }

    static MonitorCellStyle style(CraftMaterialView.Row row) {
        if (row.processing() > 0 || row.crafting() > 0) return MonitorCellStyle.RUNNING;
        if (row.scheduled() > 0 || row.toExtract() > 0 || row.uncertain()) return MonitorCellStyle.SCHEDULED;
        return MonitorCellStyle.STORED;
    }

    static Component amount(String key, long value) {
        return Component.translatable("rsi.monitor.material." + key, CompactQuantityFormat.format(value));
    }

    private static Component exact(String key, long value, String unit, ChatFormatting activeColor) {
        return Component.translatable("rsi.monitor.material." + key, value + unit)
                .withStyle(value > 0 ? activeColor : ChatFormatting.GRAY);
    }

    private static ChatFormatting tooltipColor(MonitorCellStyle style) {
        return switch (style) {
            case BLOCKED -> ChatFormatting.RED;
            case SCHEDULED -> ChatFormatting.GOLD;
            case COMPLETED -> ChatFormatting.GREEN;
            case STOPPING -> ChatFormatting.LIGHT_PURPLE;
            default -> ChatFormatting.AQUA;
        };
    }

    record TextCell(MonitorCellStyle style, @Nullable Component title, MonitorIcon icon,
                    List<Component> lines, List<Component> tooltip) implements MonitorMaterialCell {
        public TextCell(MonitorCellStyle style, MonitorIcon icon, List<Component> lines, List<Component> tooltip) {
            this(style, null, icon, lines, tooltip);
        }

        public TextCell {
            lines = List.copyOf(lines);
            tooltip = List.copyOf(tooltip);
        }

        @Override public void draw(GuiGraphics graphics, int x, int y, int width, int height) {
            var font = Minecraft.getInstance().font;
            int slotSize = height >= 26 ? 20 : 18;
            int slotX = x + width - slotSize - 4;
            int slotY = y + (height - slotSize) / 2;
            PlanUiDraw.slot(graphics, slotX, slotY, slotSize, slotSize);
            icon.draw(graphics, slotX + (slotSize - 16) / 2, slotY + (slotSize - 16) / 2);

            int textX = x + 6;
            int textW = Math.max(12, slotX - textX - 3);
            int lineH = font.lineHeight + 1;
            boolean hasTitle = title != null && !title.getString().isBlank();
            int totalSlots = Math.max(1, (height - 4) / lineH);

            if (hasTitle && totalSlots >= 2) {
                int detailSlots = Math.min(lines.size(), totalSlots - 1);
                int blockH = (1 + detailSlots) * lineH - 1;
                int topY = y + (height - blockH) / 2;
                graphics.drawString(font, PlanWorkspaceChrome.fitText(font, title.getString(), textW),
                        textX, topY, Color.TEXT.value(), false);
                for (int i = 0; i < detailSlots; i++) {
                    String lineText = lines.get(i).getString();
                    if (i == detailSlots - 1 && lines.size() > detailSlots) {
                        lineText = lineText + " · " + lines.get(i + 1).getString();
                    }
                    int lineColor = (i == 0 && style == MonitorCellStyle.BLOCKED)
                            ? Color.ERROR.value()
                            : (i == 0 && style == MonitorCellStyle.RUNNING) ? Color.ACCENT.value() : Color.MUTED.value();
                    graphics.drawString(font, PlanWorkspaceChrome.fitText(font, lineText, textW),
                            textX, topY + (i + 1) * lineH, lineColor, false);
                }
            } else {
                int shown = Math.min(lines.size(), totalSlots);
                int topY = y + (height - shown * lineH + 1) / 2;
                for (int i = 0; i < shown; i++) {
                    int lineColor = (i == 0 && style == MonitorCellStyle.BLOCKED)
                            ? Color.ERROR.value() : Color.TEXT.value();
                    graphics.drawString(font, PlanWorkspaceChrome.fitText(font, lines.get(i).getString(), textW),
                            textX, topY + i * lineH, lineColor, false);
                }
            }
        }
    }
}
