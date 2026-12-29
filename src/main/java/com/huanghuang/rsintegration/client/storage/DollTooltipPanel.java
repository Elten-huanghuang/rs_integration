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

/** 两款玩偶共用正文测量与排版；保留各自的画幅、段距、提示键与最小高度。 */
@OnlyIn(Dist.CLIENT)
abstract class DollTooltipPanel implements TooltipComponent, ClientTooltipComponent {
    enum Skin {
        GOOSE("item.rs_integration.goose_doll."),
        LOVIN("item.rs_integration.lovin_doll.");

        final String key, lore, loreTitle, abilityTitle, talent, feast, awakening, loreExpand, abilityExpand, jumpHint;
        Skin(String key) {
            this.key = key;
            lore = key + "lore.";
            loreTitle = lore + "title";
            abilityTitle = key + "ability.title";
            talent = key + "ability.talent";
            feast = key + "ability.feast";
            awakening = key + "ability.awakening";
            loreExpand = lore + "expand";
            abilityExpand = key + "ability.expand";
            jumpHint = key + "ability.jump_hint";
        }
    }

    private static final String HUANG = "item.rs_integration.huang_love_doll.";
    private static final int MARGIN = 8;
    private final Skin skin;
    private final List<Component> paragraphs;
    private final boolean story, alt;
    private final int width;
    private int column, maxHeight;
    private Font measuredFont;
    private List<Row> rows = List.of();
    private int height, bottomArt;
    private float scale = 1.0F;

    private record Row(ClientTooltipComponent line, int y) {}

    DollTooltipPanel(Skin skin, List<Component> paragraphs, int maxWidth, int maxHeight) {
        this.skin = skin;
        this.paragraphs = List.copyOf(paragraphs);
        story = paragraphs.stream().anyMatch(c -> key(c).equals(skin.loreTitle));
        alt = paragraphs.stream().anyMatch(c -> key(c).equals(skin.abilityTitle));
        int preferred = skin == Skin.GOOSE ? (story && alt ? 440 : story ? 430 : alt ? 350 : 228)
                : (story ? 590 : alt ? 292 : 224);
        width = Math.max(1, Math.min(maxWidth, preferred));
        this.maxHeight = Math.max(1, maxHeight);
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents tr ? tr.getKey() : "";
    }

    private static boolean isBody(Skin skin, Component text) {
        String key = key(text);
        return key.startsWith(skin.key) || key.equals("doll.rs_integration.title.hint")
                || key.equals(HUANG + "ability.slots") || key.equals(HUANG + "ability.unique")
                || (skin == Skin.GOOSE ? key.equals(HUANG + "ability.requires_curios")
                : key.equals(HUANG + "lore.expand") || key.equals(HUANG + "ability.expand"));
    }

    @FunctionalInterface
    interface Factory {
        DollTooltipPanel create(List<Component> paragraphs, int width, int height);
    }

    static void gather(RenderTooltipEvent.GatherComponents event, Skin skin, Factory factory) {
        int width = Math.max(1, event.getScreenWidth() - MARGIN * 2);
        if (event.getMaxWidth() > 0) width = Math.min(width, event.getMaxWidth());
        var elements = event.getTooltipElements();
        List<Component> body = new ArrayList<>();
        int first = -1;
        for (var it = elements.listIterator(); it.hasNext();) {
            if (it.next().left().orElse(null) instanceof Component c && isBody(skin, c)) {
                if (first < 0) first = it.previousIndex();
                body.add(c);
                it.remove();
            }
        }
        if (first < 0) return;
        event.setMaxWidth(width);
        elements.add(first, Either.right(factory.create(body, width, event.getScreenHeight() - 28)));
    }

    @Nullable
    static <P extends DollTooltipPanel> P find(List<ClientTooltipComponent> components, Class<P> type) {
        for (var component : components) if (type.isInstance(component)) return type.cast(component);
        return null;
    }

    static void reserveFrameSpace(RenderTooltipEvent.Pre event, Class<? extends DollTooltipPanel> type) {
        DollTooltipPanel panel = find(event.getComponents(), type);
        if (panel == null) return;
        int available = event.getScreenHeight() - MARGIN * 2 - 2;
        for (var other : event.getComponents()) if (other != panel) available -= other.getHeight();
        // 此时其他模组组件高度和 Pre 事件最终字体已经确定。
        panel.maxHeight = Math.max(1, available);
        panel.measure(event.getFont());
        DiskTooltipFrame.reserveFrameSpace(event, MARGIN, MARGIN, MARGIN, MARGIN);
    }

    private int columnWidth(Font font) {
        boolean goose = skin == Skin.GOOSE;
        if (width < (story ? (goose ? 280 : 360) : alt ? 248 : 190)) return width;
        if (!goose && story) return Math.round(width * .80F);
        int result = Math.round(width * (goose ? story ? .58F : alt ? .56F : .58F : alt ? .60F : .68F));
        int limit = Math.round(width * (goose ? story ? .63F : alt ? .62F : .66F : alt ? .70F : .79F));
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
        int unscaled = arrange(font, column, false);
        scale = 1.0F;
        if (unscaled > room) {
            unscaled = arrange(font, column, true);
            if (unscaled > room) {
                // 按面积估算缩放，之后按真实换行数再钳制。
                scale = (float) Math.sqrt(room / (double) unscaled);
                unscaled = arrange(font, (int) (column / scale), true);
                if (unscaled * scale > room) {
                    scale = room / (float) unscaled;
                    unscaled = arrange(font, (int) (column / scale), true);
                }
            }
        }
        scale = Math.min(scale, room / (float) unscaled);
        int contentHeight = Math.min(room, (int) Math.ceil(unscaled * scale));
        if (skin == Skin.GOOSE) contentHeight = Math.max(Math.min(room, alt || story ? 134 : 54), contentHeight);
        height = bottomArt + contentHeight;
    }

    private int arrange(Font font, int wrapWidth, boolean compact) {
        List<Row> result = new ArrayList<>();
        int y = 0, leading = compact ? 10 : story ? 12 : 11;
        boolean goose = skin == Skin.GOOSE, previousLore = false, previousFooter = false;
        for (int i = 0; i < paragraphs.size(); i++) {
            Component paragraph = paragraphs.get(i);
            String key = key(paragraph);
            boolean heading = key.endsWith(".title");
            boolean lore = key.startsWith(skin.lore) && !heading;
            boolean footer = goose && (key.equals(skin.loreExpand) || key.equals(skin.abilityExpand)
                    || key.equals("doll.rs_integration.title.hint"));
            if (!compact) {
                if (goose && i > 0) {
                    boolean section = key.equals(skin.talent) || key.equals(skin.feast)
                            || key.equals(skin.awakening);
                    if (heading || section || lore || previousLore) y += 4;
                    else if (footer && !previousFooter) y += 6;
                } else if (!goose && (heading || lore || previousLore)) y += 4;
            }
            List<FormattedCharSequence> wrapped = lore || !goose && key.equals(skin.jumpHint)
                    ? wrapParagraph(font, paragraph, wrapWidth) : font.split(paragraph, wrapWidth);
            for (FormattedCharSequence line : wrapped) {
                result.add(new Row(ClientTooltipComponent.create(line), y));
                y += leading;
            }
            if (heading && !compact) y += 3;
            previousLore = lore;
            previousFooter = footer;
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
        // 原版优先回退到空格，会在 “Lovin ” 后浪费整行，也会把段首缩进拆成空白行。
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

    int bottomArt() { return bottomArt; }
    int textWidth() { return column; }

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
