package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class PlanFlatEditBoxTest extends BootstrapTest {
    @Test
    void clickingHorizontallyScrolledTextUsesTheDrawnSubstring() {
        Font font = monospaceFont();
        var box = new PlanFlatEditBox(font, 10, 20, 15, 10, Component.empty());
        var graphics = mock(GuiGraphics.class);
        box.setValue("abcdefghijk");
        box.renderWidget(graphics, 0, 0, 0);
        verify(graphics).drawString(eq(font), eq("ijk"), eq(10), eq(20), anyInt(), eq(false));

        box.onClick(15, 20);
        assertEquals(9, box.getCursorPosition());
        box.insertText("X");
        assertEquals("abcdefghiXjk", box.getValue());
    }

    @Test
    void repeatedLettersHighlightTheSelectedOccurrenceToTheRightOfTheCursor() {
        Font font = monospaceFont();
        var box = new PlanFlatEditBox(font, 10, 20, 30, 10, Component.empty());
        var graphics = mock(GuiGraphics.class);
        box.setValue("aaaa");
        box.setCursorPosition(2);
        box.setHighlightPos(4);
        box.setFocused(true);
        box.renderWidget(graphics, 0, 0, 0);
        verify(graphics).fill(eq(20), eq(19), eq(30), eq(29), anyInt());
    }

    private static Font monospaceFont() {
        Font font = mock(Font.class);
        when(font.width(anyString())).thenAnswer(call -> call.<String>getArgument(0).length() * 5);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> {
            String text = call.getArgument(0);
            return text.substring(0, Math.min(text.length(), call.<Integer>getArgument(1) / 5));
        });
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> {
            String text = call.getArgument(0);
            int length = Math.min(text.length(), call.<Integer>getArgument(1) / 5);
            return call.<Boolean>getArgument(2) ? text.substring(text.length() - length) : text.substring(0, length);
        });
        return font;
    }
}
