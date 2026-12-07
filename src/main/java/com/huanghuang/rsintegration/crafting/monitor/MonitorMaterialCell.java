package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.plan.client.PlanTooltips;
import com.huanghuang.rsintegration.crafting.plan.client.PlanUiDraw;
import com.huanghuang.rsintegration.crafting.plan.client.PlanWorkspaceChrome;
import com.huanghuang.rsintegration.crafting.progress.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.quantity.CompactQuantityFormat;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.mods.ironsspellbooks.client.InkFluidRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.ArrayList;
import java.util.List;

public interface MonitorMaterialCell {
    MonitorCellStyle style();
    List<Component> tooltip();
    void draw(GuiGraphics graphics, int x, int y, int width, int height);

    static MonitorMaterialCell from(CraftMaterialView.Row row, boolean complete) {
        var icon = row.material().toStack(1);
        var labels = new ArrayList<Component>();
        if (row.available() > 0) labels.add(amount("available", row.available()));
        if (row.toExtract() > 0) labels.add(amount("to_extract", row.toExtract()));
        if (row.processing() > 0) labels.add(amount("processing", row.processing()));
        if (row.crafting() > 0) labels.add(amount("crafting", row.crafting()));
        if (row.scheduled() > 0) labels.add(amount("scheduled", row.scheduled()));
        if (row.produced() > 0) labels.add(amount("produced", row.produced()));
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
        return new TextCell(style, (g, x, y) -> InkFluidRenderer.render(g, icon, x, y), labels, tooltip);
    }

    static MonitorCellStyle style(CraftMaterialView.Row row) {
        if (row.processing() > 0 || row.crafting() > 0) return MonitorCellStyle.RUNNING;
        if (row.scheduled() > 0 || row.toExtract() > 0 || row.uncertain()) return MonitorCellStyle.SCHEDULED;
        return MonitorCellStyle.STORED;
    }

    static Component amount(String key, long value) {
        return amount(key, value, "");
    }

    static Component amount(String key, long value, String unit) {
        return Component.translatable("rsi.monitor.material.short." + key, CompactQuantityFormat.format(value) + unit);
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

    record TextCell(MonitorCellStyle style, MonitorIcon icon, List<Component> lines,
                    List<Component> tooltip) implements MonitorMaterialCell {
        public TextCell {
            lines = List.copyOf(lines);
            tooltip = List.copyOf(tooltip);
        }

        @Override public void draw(GuiGraphics graphics, int x, int y, int width, int height) {
            var font = Minecraft.getInstance().font;
            int slotSize = height >= 26 ? 20 : 18;
            int iconInset = (slotSize - 16) / 2;
            int iconX = x + width - 20;
            int slotX = iconX - iconInset;
            int slotY = y + (height - slotSize) / 2;
            PlanUiDraw.slot(graphics, slotX, slotY, slotSize, slotSize);
            icon.draw(graphics, iconX, slotY + iconInset);

            int textX = x + 4;
            int textW = slotX - textX - 2;
            int lineH = font.lineHeight + 1;
            int details = Math.min(lines.size(), Math.max(1, (height - 1) / lineH));
            int topY = PlanUiDraw.textCenterY(font, y, height - Math.max(0, details - 1) * lineH);
            int moreWidth = details < lines.size() ? font.width("+") + 2 : 0;
            for (int i = 0; i < details; i++) {
                int lineColor = style == MonitorCellStyle.BLOCKED && i == 0 ? Color.ERROR.value() : Color.TEXT.value();
                graphics.drawString(font, fitDetail(font, lines.get(i), textW - (i == details - 1 ? moreWidth : 0)),
                        textX, topY + i * lineH, lineColor, false);
            }
            if (moreWidth > 0) {
                graphics.drawString(font, "+", textX + textW - moreWidth + 2, topY + (details - 1) * lineH,
                        Color.MUTED.value(), false);
            }
        }

        static String fitDetail(Font font, Component detail, int width) {
            String label = detail.getString();
            if (detail.getContents() instanceof TranslatableContents text
                    && text.getKey().startsWith("rsi.monitor.material.short.")
                    && text.getArgs().length == 1 && text.getArgs()[0] instanceof String amount) {
                String full = Component.translatable(text.getKey().replace(".short.", "."), amount).getString();
                if (font.width(full) <= width) return full;
                if (font.width(label) <= width) return label;
                return PlanWorkspaceChrome.fitText(font, amount, width);
            }
            return PlanWorkspaceChrome.fitText(font, label, width);
        }
    }
}
