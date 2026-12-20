package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.client.widget.WidgetHighlight;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;

/** 和递归树主题共用颜色的三态立体工业按钮，保留原版焦点、提示和无障碍行为。 */
public final class PlanUiButton extends Button {
    public enum Tone { DEFAULT, READY, AMBER, BLOCKED }

    private Tone tone = Tone.DEFAULT;

    public PlanUiButton primary() {
        tone = Tone.READY;
        return this;
    }

    public PlanUiButton tone(Tone tone) {
        this.tone = tone == null ? Tone.DEFAULT : tone;
        return this;
    }

    public PlanUiButton(int x, int y, int width, int height, Component message, OnPress press) {
        super(x, y, width, height, message, press, DEFAULT_NARRATION);
    }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int x = getX(), y = getY(), width = getWidth(), height = getHeight();
        boolean hovered = WidgetHighlight.visible(this) && active;
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            boolean enabled = active && tone != Tone.BLOCKED;
            PlanSurface.nativeButton(graphics, x, y, width, height, hovered && enabled, enabled);
            Font font = Minecraft.getInstance().font;
            String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(), width - 6);
            graphics.drawString(font, label, x + (width - font.width(label)) / 2,
                    PlanUiDraw.textCenterY(font, y, height), enabled ? 0xFFFFFFFF : 0xFFA0A0A0, true);
            return;
        }
        int fill;
        int border;
        int textColor;

        if (!active || tone == Tone.BLOCKED) {
            fill = PlanUiDraw.darken(Color.BUTTON.value(), 0.14f);
            border = Color.BORDER.value();
            textColor = Color.DISABLED.value();
        } else if (tone == Tone.READY) {
            int base = Color.PRIMARY.value();
            fill = hovered ? PlanUiDraw.lighten(base, 0.10f) : base;
            border = hovered ? Color.ACCENT.value() : Color.PRIMARY_BORDER.value();
            textColor = PlanUiDraw.isLight(fill) ? 0xFF152019 : 0xFFFFFFFF;
        } else if (tone == Tone.AMBER) {
            int base = PlanUiDraw.blend(Color.WARNING_SURFACE.value(), Color.WARNING.value(), 0.52f);
            fill = hovered ? PlanUiDraw.lighten(base, 0.10f) : base;
            border = hovered ? Color.WARNING.value() : Color.WARNING_BORDER.value();
            textColor = PlanUiDraw.isLight(fill) ? 0xFF1F1608 : 0xFFFFFFFF;
        } else {
            fill = hovered ? Color.HOVER.value() : Color.BUTTON.value();
            border = hovered ? Color.ACTIVE_BORDER.value() : Color.BORDER.value();
            textColor = Color.TEXT.value();
        }

        if (graphics instanceof PlanGraphics) {
            boolean ready = tone == Tone.READY && active;
            PlanSurface.button(graphics, x, y, width, height, fill, border);
            Font font = Minecraft.getInstance().font;
            String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(), width - 6);
            int start = x + (width - font.width(label)) / 2;
            int top = PlanUiDraw.textCenterY(font, y, height);
            if (ready && start >= x + 12) {
                com.huanghuang.rsintegration.crafting.ui.PlanControlIcon.PLAY.paint(
                        graphics, start - 6, y + height / 2, 10, textColor);
                start += 7;
            }
            if (tone == Tone.DEFAULT) graphics.drawString(font, label, start, top, textColor, false);
            else PlanSurface.strong(graphics, font, label, start, top, textColor);
            return;
        }
        PlanUiDraw.bevelButton(graphics, x, y, width, height, fill, border, !active);
        Font font = Minecraft.getInstance().font;
        String label = PlanWorkspaceChrome.fitText(font, getMessage().getString(), width - 6);
        boolean shadow = active && (tone == Tone.READY || tone == Tone.AMBER) && !PlanUiDraw.isLight(fill);
        graphics.drawString(font, label,
                x + (width - font.width(label)) / 2,
                PlanUiDraw.textCenterY(font, y, height),
                textColor, shadow);
    }
}
