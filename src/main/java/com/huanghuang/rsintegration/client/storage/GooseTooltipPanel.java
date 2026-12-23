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
import java.util.ArrayList;
import java.util.List;

/**
 * Combines the Goose Doll's body text into a single measured Forge tooltip component so the left text column
 * stays crisp and never collides with the moonlit lakeside window and goose illustration on the right.
 */
@OnlyIn(Dist.CLIENT)
public final class GooseTooltipPanel implements TooltipComponent, ClientTooltipComponent {
    private static final String KEY = "item.rs_integration.goose_doll.";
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

    GooseTooltipPanel(List<Component> paragraphs, int maxWidth, int maxHeight) {
        this.paragraphs = List.copyOf(paragraphs);
        story = paragraphs.stream().anyMatch(c -> key(c).equals(KEY + "lore.title"));
        alt = paragraphs.stream().anyMatch(c -> key(c).equals(KEY + "ability.title"));
        int preferred = (story && alt) ? 440 : story ? 430 : alt ? 350 : 228;
        this.width = Math.max(1, Math.min(maxWidth, preferred));
        this.maxHeight = Math.max(1, maxHeight);
    }

    private static String key(Component text) {
        return text.getContents() instanceof TranslatableContents tr ? tr.getKey() : "";
    }

    private static boolean isBody(Component text) {
        String key = key(text);
        return key.startsWith(KEY)
                || key.equals("doll.rs_integration.title.hint")
                || key.equals(HUANG + "ability.slots")
                || key.equals(HUANG + "ability.unique")
                || key.equals(HUANG + "ability.requires_curios");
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
        elements.add(first, Either.right(new GooseTooltipPanel(body, width, event.getScreenHeight() - 28)));
    }

    @Nullable
    static GooseTooltipPanel find(List<ClientTooltipComponent> components) {
        for (var component : components) {
            if (component instanceof GooseTooltipPanel panel) return panel;
        }
        return null;
    }

    static void reserveFrameSpace(RenderTooltipEvent.Pre event) {
        GooseTooltipPanel panel = find(event.getComponents());
        if (panel == null) return;
        int available = event.getScreenHeight() - MARGIN * 2 - 2;
        for (var other : event.getComponents()) {
            if (other != panel) available -= other.getHeight();
        }
        panel.maxHeight = Math.max(1, available);
        panel.measure(event.getFont());
        DiskTooltipFrame.reserveFrameSpace(event, MARGIN, MARGIN, MARGIN, MARGIN);
    }

    private int columnWidth(Font font) {
        if (width < (story ? 280 : alt ? 248 : 190)) return width;
        // Keep the right ~40% clear for the moonlit window, lantern, goose plush and mini figurines.
        int base = Math.round(width * (story ? 0.58F : alt ? 0.56F : 0.58F));
        int limit = Math.round(width * (story ? 0.63F : alt ? 0.62F : 0.66F));
        int result = base;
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
                scale = (float) Math.sqrt(room / (double) unscaled);
                unscaled = arrange(font, (int) (column / scale), true);
                if (unscaled * scale > room) {
                    scale = room / (float) unscaled;
                    unscaled = arrange(font, (int) (column / scale), true);
                }
            }
        }
        scale = Math.min(scale, room / (float) unscaled);
        int minHeight = (alt || story) ? Math.min(room, 134) : Math.min(room, 54);
        height = bottomArt + Math.max(minHeight, Math.min(room, (int) Math.ceil(unscaled * scale)));
    }

    private int arrange(Font font, int wrapWidth, boolean compact) {
        List<Row> result = new ArrayList<>();
        int y = 0;
        int leading = compact ? 10 : story ? 12 : 11;
        boolean previousLore = false;
        boolean previousFooter = false;
        for (int i = 0; i < paragraphs.size(); i++) {
            Component paragraph = paragraphs.get(i);
            String key = key(paragraph);
            boolean heading = key.endsWith(".title");
            boolean lore = key.startsWith(KEY + "lore.") && !heading;
            boolean section = key.equals(KEY + "ability.talent")
                    || key.equals(KEY + "ability.feast")
                    || key.equals(KEY + "ability.awakening");
            boolean footer = key.equals(KEY + "lore.expand")
                    || key.equals(KEY + "ability.expand")
                    || key.equals("doll.rs_integration.title.hint");

            if (!compact && i > 0) {
                if (heading || section) {
                    y += 4;
                } else if (lore || previousLore) {
                    y += 4;
                } else if (footer && !previousFooter) {
                    y += 6;
                }
            }

            List<FormattedCharSequence> wrapped = lore
                    ? LovinTooltipPanel.wrapParagraph(font, paragraph, wrapWidth)
                    : font.split(paragraph, wrapWidth);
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
