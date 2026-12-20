package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.client.ui.UiDepth;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceChrome;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** Local modal: never replace a live RS menu or reinitialize its underlying widgets. */
public final class CenterConfirmation {
    private Component title, message, action;
    private Runnable accepted;
    private int left, top, width, height, wrap;
    private List<FormattedCharSequence> lines;
    private boolean danger;

    public boolean open() { return accepted != null; }

    public void show(Component title, Component message, Component action, Runnable accepted) {
        this.title = title;
        this.message = message;
        this.action = action;
        this.accepted = accepted;
        danger = false;
        wrap = 0;
    }

    public void dismiss() { accepted = null; }

    private void resolve(boolean yes) {
        Runnable callback = accepted;
        dismiss();
        if (yes && callback != null) callback.run();
    }

    public boolean key(int key) {
        if (!open()) return false;
        switch (key) {
            case GLFW.GLFW_KEY_ESCAPE -> dismiss();
            case GLFW.GLFW_KEY_LEFT -> danger = false;
            case GLFW.GLFW_KEY_RIGHT -> danger = true;
            case GLFW.GLFW_KEY_TAB -> danger = !danger;
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER, GLFW.GLFW_KEY_SPACE -> resolve(danger);
        }
        return true;
    }

    private int start(boolean yes) { return left + (yes ? width / 2 + 3 : 12); }
    private int span() { return width / 2 - 15; }
    private int bottomRow() { return top + height - 32; }
    private boolean hit(double x, double y, boolean yes) {
        return x >= start(yes) && x < start(yes) + span() && y >= bottomRow() && y < bottomRow() + 21;
    }

    public boolean click(double x, double y, int button) {
        if (!open()) return false;
        if (button == 1 || x < left || y < top || x >= left + width || y >= top + height) dismiss();
        else if (button == 0 && wrap != 0 && (hit(x, y, true) || hit(x, y, false))) resolve(hit(x, y, true));
        return true;
    }

    public void render(GuiGraphics g, Font font, int w, int h, int mx, int my) {
        if (!open()) return;
        width = Math.min(w - 20, 264);
        if (wrap != width) {
            lines = font.split(message, width - 30);
            wrap = width;
        }
        int visibleLines = Math.min(lines.size(), Math.max(1, (h - 80) / 12));
        height = 69 + 12 * visibleLines;
        left = (w - width) / 2;
        top = (h - height) / 2;
        PlanGraphics.renderLayer(g, UiDepth.DIALOG, () -> {
            g.fill(0, 0, w, h, 0xAD000000);
            PlanSurface.frame(g, left, top, width, height, Color.PANEL.value() | 0xff000000, Color.BORDER.value());
            String t = PlanWorkspaceChrome.fitText(font, title.getString(), width - 22);
            PlanSurface.strong(g, font, t, w / 2 - font.width(t) / 2, top + 12, Color.TEXT.value());
            int y = top + 28;
            for (int i = 0; i < visibleLines; i++) {
                var line = i == visibleLines - 1 && visibleLines < lines.size()
                        ? Component.literal("...").getVisualOrderText() : lines.get(i);
                g.drawString(font, line, w / 2 - font.width(line) / 2, y, Color.MUTED.value(), false);
                y += 12;
            }
            button(g, font, false, mx, my);
            button(g, font, true, mx, my);
        });
    }

    private void button(GuiGraphics g, Font font, boolean yes, int mx, int my) {
        boolean hover = hit(mx, my, yes);
        int ink = yes ? Color.ERROR.value() : Color.TEXT.value();
        int border = hover || (danger == yes && !hit(mx, my, !yes)) ? ink : Color.BORDER.value();
        PlanSurface.button(g, start(yes), bottomRow(), span(), 21,
                yes ? Color.ERROR_SURFACE.value() : Color.BUTTON.value(), border);
        String label = PlanWorkspaceChrome.fitText(font,
                (yes ? action : Component.translatable("gui.back")).getString(), span() - 8);
        g.drawString(font, label, start(yes) + (span() - font.width(label)) / 2, bottomRow() + 6, ink, false);
    }
}
