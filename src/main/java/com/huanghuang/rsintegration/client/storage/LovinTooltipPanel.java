package com.huanghuang.rsintegration.client.storage;

import com.mojang.datafixers.util.Either;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderTooltipEvent;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 仅把 Lovin 本人的提示正文合为一个 Forge 组件。物品名、铁砧改名、调试信息和其他模组的组件
 * 留在原版列表中。由正文自行测宽，避免 Forge 按鼠标左/右侧的剩余宽度把故事截成窄栏。
 */
@OnlyIn(Dist.CLIENT)
public final class LovinTooltipPanel implements TooltipComponent, ClientTooltipComponent {
    private static final String KEY = "item.rs_integration.lovin_doll.";
    private static final String HUANG = "item.rs_integration.huang_love_doll.";
    private static final int MARGIN = 8;

    private final List<Component> paragraphs;
    private final boolean story;
    private final boolean alt;
    private final int width;
    private int column;
    private int maxHeight;
    private Font measuredFont;
    private List<Row> rows = List.of();
    private int height;
    private int bottomArt;
    private float scale = 1.0F;

    private record Row(ClientTooltipComponent line, int y) {}

    LovinTooltipPanel(List<Component> paragraphs, int maxWidth, int maxHeight) {
        this.paragraphs = List.copyOf(paragraphs);
        story = paragraphs.stream().anyMatch(c -> key(c).equals(KEY + "lore.title"));
        alt = paragraphs.stream().anyMatch(c -> key(c).equals(KEY + "ability.title"));
        this.width = Math.max(1, Math.min(maxWidth, story ? 590 : alt ? 292 : 224));
        this.maxHeight = Math.max(1, maxHeight);
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents tr ? tr.getKey() : "";
    }

    private static boolean isBody(Component text) {
        String key = key(text);
        return key.startsWith(KEY) || key.equals("doll.rs_integration.title.hint")
                || key.equals(HUANG + "lore.expand") || key.equals(HUANG + "ability.expand")
                || key.equals(HUANG + "ability.slots") || key.equals(HUANG + "ability.unique");
    }

    static void gather(RenderTooltipEvent.GatherComponents event) {
        int width = Math.max(1, event.getScreenWidth() - MARGIN * 2);
        if (event.getMaxWidth() > 0) width = Math.min(width, event.getMaxWidth());
        var elements = event.getTooltipElements();
        List<Component> body = new ArrayList<>();
        int first = -1;
        for (var it = elements.listIterator(); it.hasNext();) {
            if (it.next().left().orElse(null) instanceof Component c && isBody(c)) {
                if (first < 0) first = it.previousIndex();
                body.add(c);
                it.remove();
            }
        }
        if (first < 0) return;
        event.setMaxWidth(width);
        elements.add(first, Either.right(new LovinTooltipPanel(body, width, event.getScreenHeight() - 28)));
    }

    @Nullable
    static LovinTooltipPanel find(List<ClientTooltipComponent> components) {
        for (var component : components) {
            if (component instanceof LovinTooltipPanel panel) return panel;
        }
        return null;
    }

    static void reserveFrameSpace(RenderTooltipEvent.Pre event) {
        LovinTooltipPanel panel = find(event.getComponents());
        if (panel == null) return;
        int available = event.getScreenHeight() - MARGIN * 2 - 2;
        for (var other : event.getComponents()) {
            if (other != panel) available -= other.getHeight();
        }
        // 此时已经得到其他模组的实际高度和 Pre 事件最终字体。
        panel.maxHeight = Math.max(1, available);
        panel.measure(event.getFont());
        DiskTooltipFrame.reserveFrameSpace(event, MARGIN, MARGIN, MARGIN, MARGIN);
    }

    private int columnWidth(Font font) {
        // 小窗口把插画挪到下方。故事和双键共用完整的正文宽度。
        if (width < (story ? 360 : alt ? 248 : 190)) return width;
        if (story) return Math.round(width * .80F);
        int result = Math.round(width * (alt ? .60F : .68F));
        int limit = Math.round(width * (alt ? .70F : .79F));
        // 在不盖住人物的范围内，让只差几个字就能放下的提示或进度保持一行。
        // 整段免疫列表等长文本仍然换行，不让它们挤占插画。
        for (Component paragraph : paragraphs) {
            int actual = font.width(paragraph);
            if (actual > result && actual <= limit) result = actual;
        }
        return result;
    }

    private void measure(Font font) {
        measuredFont = font;
        column = columnWidth(font);
        bottomArt = column == width ? Math.min(story ? 86 : 54, maxHeight / 4) : 0;
        int room = maxHeight - bottomArt;
        // 先收紧段距和行高。仅在双键或极小窗口仍放不下时按比例缩小，并用新宽度重新折行。
        int unscaled = arrange(font, column, false);
        scale = 1.0F;
        if (unscaled > room) {
            unscaled = arrange(font, column, true);
            if (unscaled > room) {
                // 缩小字体同时会减少折行数，先按面积估算，避免窄窗中把整段文字缩得过小。
                scale = (float) Math.sqrt(room / (double) unscaled);
                unscaled = arrange(font, (int) (column / scale), true);
                if (unscaled * scale > room) {
                    scale = room / (float) unscaled;
                    unscaled = arrange(font, (int) (column / scale), true);
                }
            }
        }
        scale = Math.min(scale, room / (float) unscaled);
        height = bottomArt + Math.min(room, (int) Math.ceil(unscaled * scale));
    }

    private int arrange(Font font, int wrapWidth, boolean compact) {
        List<Row> result = new ArrayList<>();
        int y = 0;
        int leading = compact ? 10 : story ? 12 : 11;
        boolean previousLore = false;
        for (Component paragraph : paragraphs) {
            String key = key(paragraph);
            boolean heading = key.endsWith(".title");
            boolean lore = key.startsWith(KEY + "lore.") && !heading;
            if (!compact && (heading || lore || previousLore)) y += 4;
            List<FormattedCharSequence> wrapped = lore || key.equals(KEY + "ability.immune")
                    ? wrapParagraph(font, paragraph, wrapWidth) : font.split(paragraph, wrapWidth);
            for (FormattedCharSequence line : wrapped) {
                result.add(new Row(ClientTooltipComponent.create(line), y));
                y += leading;
            }
            if (heading && !compact) y += 3;
            previousLore = lore;
        }
        rows = result;
        return Math.max(1, y);
    }

    static List<FormattedCharSequence> wrapParagraph(Font font, Component paragraph, int width) {
        if (font.width(paragraph) <= width) return List.of(paragraph.getVisualOrderText());
        String text = paragraph.getString();
        if (text.codePoints().noneMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN)) {
            return font.split(paragraph, width);
        }
        // 原版优先回退到空格，会在 “Lovin ” 后浪费整行，也会把免疫列表的缩进拆成空白行。
        BreakIterator breaks = BreakIterator.getLineInstance(Locale.CHINESE);
        breaks.setText(text);
        String continuation = text.startsWith("  ") ? "  " : "";
        int indent = font.width(continuation);
        List<FormattedCharSequence> lines = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int available = Math.max(1, start == 0 ? width : width - indent);
            int end = start + font.getSplitter().plainIndexAtWidth(text.substring(start), available, paragraph.getStyle());
            if (end == start) end = text.offsetByCodePoints(start, 1);
            if (!breaks.isBoundary(end)) {
                int before = breaks.preceding(end);
                if (before > start) end = before;
            }
            String line = (start == 0 ? "" : continuation) + text.substring(start, end);
            lines.add(Component.literal(line).setStyle(paragraph.getStyle()).getVisualOrderText());
            start = end;
        }
        return lines;
    }

    int bottomArt() {
        return bottomArt;
    }

    int textWidth() {
        return column;
    }

    @Override
    public int getHeight() {
        if (measuredFont == null) measure(Minecraft.getInstance().font);
        return height;
    }

    @Override
    public int getWidth(Font font) {
        if (measuredFont != font) measure(font);
        return width;
    }

    @Override
    public void renderText(Font font, int x, int y, Matrix4f pose, MultiBufferSource.BufferSource buffers) {
        if (measuredFont != font) measure(font);
        Matrix4f transform = new Matrix4f(pose).translate(x, y, 0).scale(scale, scale, 1.0F);
        for (Row row : rows) row.line().renderText(font, 0, row.y(), transform, buffers);
    }
}
