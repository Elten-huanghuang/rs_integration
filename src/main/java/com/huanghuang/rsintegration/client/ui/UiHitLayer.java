package com.huanghuang.rsintegration.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Immediate-mode hit-box and deferred tooltip collector for custom GuiGraphics panels.
 * Eliminates repeated Action/HoverTip record boilerplate across plan/control-center screens.
 */
@OnlyIn(Dist.CLIENT)
public final class UiHitLayer {
    private record Hit(UiRect bounds, @Nullable Runnable left, @Nullable Runnable right) {}
    private record Tip(UiRect bounds, List<Component> lines, @Nullable ItemStack item) {}

    private final List<Hit> hits = new ArrayList<>();
    private final List<Tip> tips = new ArrayList<>();

    public void clear() {
        hits.clear();
        tips.clear();
    }

    public void addClick(UiRect bounds, @Nullable Runnable leftClick) {
        addAction(bounds, leftClick, null);
    }

    public void addClick(int x, int y, int w, int h, @Nullable Runnable leftClick) {
        addAction(new UiRect(x, y, w, h), leftClick, null);
    }

    public void addAction(UiRect bounds, @Nullable Runnable leftClick, @Nullable Runnable rightClick) {
        if (!bounds.isEmpty() && (leftClick != null || rightClick != null)) {
            hits.add(new Hit(bounds, leftClick, rightClick));
        }
    }

    public void addClippedAction(int x, int y, int w, int h, int clipTop, int clipBottom,
                                 @Nullable Runnable leftClick, @Nullable Runnable rightClick) {
        int top = Math.max(y, clipTop), bottom = Math.min(y + h, clipBottom);
        if (bottom > top) addAction(new UiRect(x, top, w, bottom - top), leftClick, rightClick);
    }

    public void addTip(UiRect bounds, List<Component> lines) {
        if (!bounds.isEmpty() && lines != null && !lines.isEmpty()) tips.add(new Tip(bounds, lines, null));
    }

    public void addClippedTip(int x, int y, int w, int h, int clipTop, int clipBottom, List<Component> lines) {
        int top = Math.max(y, clipTop), bottom = Math.min(y + h, clipBottom);
        if (bottom > top) addTip(new UiRect(x, top, w, bottom - top), lines);
    }

    public void addItemTip(UiRect bounds, ItemStack item, List<Component> lines) {
        if (!bounds.isEmpty()) tips.add(new Tip(bounds, lines == null ? List.of() : lines, item));
    }

    public void addClippedItemTip(int x, int y, int w, int h, int clipTop, int clipBottom,
                                  ItemStack item, List<Component> lines) {
        int top = Math.max(y, clipTop), bottom = Math.min(y + h, clipBottom);
        if (bottom > top) addItemTip(new UiRect(x, top, w, bottom - top), item, lines);
    }

    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            if (!h.bounds.contains(mouseX, mouseY)) continue;
            Runnable r = button == 0 ? h.left : (button == 1 || button == 2) ? h.right : null;
            if (r != null) { r.run(); return true; }
        }
        return false;
    }

    public boolean renderTooltip(GuiGraphics g, Font font, int mouseX, int mouseY) {
        for (int i = tips.size() - 1; i >= 0; i--) {
            Tip t = tips.get(i);
            if (!t.bounds.contains(mouseX, mouseY)) continue;
            if (t.item != null && !t.item.isEmpty() && t.lines.isEmpty()) {
                g.renderTooltip(font, t.item, mouseX, mouseY);
            } else if (!t.lines.isEmpty()) {
                g.renderComponentTooltip(font, t.lines, mouseX, mouseY);
            }
            return true;
        }
        return false;
    }
}
