package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.Util;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import javax.annotation.Nullable;

/**
 * 无阴影、无加粗的扁平工业终端输入框。
 * 替代原版 {@link EditBox} 强制带字影与下划线光标的绘制方式，
 * 在浅色/深色主题下都保持清晰锐利的字形与细竖线光标。
 */
@OnlyIn(Dist.CLIENT)
public final class PlanFlatEditBox extends EditBox {
    private final Font flatFont;
    private int flatTextColor = 0xFFE0E0E0;
    private int flatUneditableColor = 0xFF707070;
    private boolean flatEditable = true;
    private long flatFocusTime = System.currentTimeMillis();
    private int flatDisplayPos;
    private int flatHighlightPos;
    @Nullable
    private Component flatHint;

    public PlanFlatEditBox(Font font, int x, int y, int width, int height, Component message) {
        super(font, x, y, width, height, message);
        this.flatFont = font;
        setBordered(false);
    }

    @Override
    public void setTextColor(int color) {
        this.flatTextColor = color;
        super.setTextColor(color);
    }

    @Override
    public void setTextColorUneditable(int color) {
        this.flatUneditableColor = color;
        super.setTextColorUneditable(color);
    }

    @Override
    public void setEditable(boolean editable) {
        this.flatEditable = editable;
        super.setEditable(editable);
    }

    @Override
    public void setHint(Component hint) {
        this.flatHint = hint;
        super.setHint(hint);
    }

    @Override
    public void setFocused(boolean focused) {
        if (focused && !isFocused()) flatFocusTime = System.currentTimeMillis();
        super.setFocused(focused);
    }

    @Override
    public void setValue(String text) {
        flatDisplayPos = 0;
        super.setValue(text);
    }

    @Override
    public void setCursorPosition(int pos) {
        flatFocusTime = System.currentTimeMillis();
        super.setCursorPosition(pos);
    }

    @Override
    public void setHighlightPos(int pos) {
        super.setHighlightPos(pos);
        flatHighlightPos = Mth.clamp(pos, 0, getValue().length());
    }

    @Override
    public void onClick(double mouseX, double mouseY) {
        String text = visibleText();
        int relativeX = Math.max(0, Mth.floor(mouseX) - getX());
        moveCursorTo(flatDisplayPos + flatFont.plainSubstrByWidth(text, relativeX).length());
    }

    private boolean caretVisible() {
        return ((System.currentTimeMillis() - flatFocusTime) / 530L) % 2L == 0L;
    }

    private String visibleText() {
        String value = getValue();
        int innerW = Math.max(1, getInnerWidth());
        int cursor = getCursorPosition();
        if (flatFont.width(value) <= innerW) flatDisplayPos = 0;
        if (cursor < flatDisplayPos) flatDisplayPos = cursor;
        while (flatDisplayPos < cursor
                && flatFont.width(value.substring(flatDisplayPos, cursor)) > innerW) {
            flatDisplayPos = Util.offsetByCodepoints(value, flatDisplayPos, 1);
        }
        return flatFont.plainSubstrByWidth(value.substring(flatDisplayPos), innerW);
    }

    @Override
    public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (!isVisible()) return;
        String value = getValue();
        String visible = visibleText();
        int cursor = getCursorPosition();
        int textX = getX();
        int textY = getY();
        int textColor = flatEditable ? flatTextColor : flatUneditableColor;

        if (value.isEmpty()) {
            if (!isFocused() && flatHint != null) {
                String hintStr = flatFont.plainSubstrByWidth(flatHint.getString(), getInnerWidth());
                g.drawString(flatFont, hintStr, textX, textY, Color.MUTED.value(), false);
            }
            if (isFocused() && caretVisible()) {
                g.fill(textX, textY - 1, textX + 1, textY + 9, textColor);
            }
            return;
        }

        int visibleEnd = flatDisplayPos + visible.length();

        // 选中高亮（无反色重影，柔和强调色半透衬底）
        if (isFocused() && cursor != flatHighlightPos) {
            int drawStart = Math.max(flatDisplayPos, Math.min(cursor, flatHighlightPos));
            int drawEnd = Math.min(visibleEnd, Math.max(cursor, flatHighlightPos));
            if (drawEnd > drawStart) {
                int sx0 = textX + flatFont.width(value.substring(flatDisplayPos, drawStart));
                int sx1 = textX + flatFont.width(value.substring(flatDisplayPos, drawEnd));
                g.fill(sx0, textY - 1, sx1, textY + 9,
                        PlanUiDraw.withAlpha(Color.ACCENT.value(), 0x44));
            }
        }

        g.drawString(flatFont, visible, textX, textY, textColor, false);

        if (isFocused() && caretVisible()
                && cursor >= flatDisplayPos && cursor <= visibleEnd) {
            int cx = textX + flatFont.width(value.substring(flatDisplayPos, cursor));
            g.fill(cx, textY - 1, cx + 1, textY + 9, textColor);
        }
    }
}
