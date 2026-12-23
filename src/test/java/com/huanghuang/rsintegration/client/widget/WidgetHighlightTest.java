package com.huanghuang.rsintegration.client.widget;

import net.minecraft.client.InputType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WidgetHighlightTest {
    @Test void pointerExitClearsClickHighlightWithoutLosingKeyboardNavigation() {
        AbstractWidget button = mock(AbstractWidget.class);
        Minecraft game = mock(Minecraft.class);
        try (var client = mockStatic(Minecraft.class)) {
            client.when(Minecraft::getInstance).thenReturn(game);
            when(game.getLastInputType()).thenReturn(InputType.MOUSE);
            when(button.isHovered()).thenReturn(true);
            assertTrue(WidgetHighlight.visible(button));
            when(button.isFocused()).thenReturn(true);
            when(button.isHovered()).thenReturn(false);
            assertFalse(WidgetHighlight.visible(button));
            when(game.getLastInputType()).thenReturn(InputType.KEYBOARD_TAB);
            assertTrue(WidgetHighlight.visible(button));
            when(game.getLastInputType()).thenReturn(InputType.KEYBOARD_ARROW);
            assertTrue(WidgetHighlight.visible(button));
            when(button.isFocused()).thenReturn(false);
            assertFalse(WidgetHighlight.visible(button));
        }
    }
}
