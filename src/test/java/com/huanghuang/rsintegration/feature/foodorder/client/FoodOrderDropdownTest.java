package com.huanghuang.rsintegration.feature.foodorder.client;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.sounds.SoundManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class FoodOrderDropdownTest extends BootstrapTest {

    @Test
    void closingFilterReleasesScreenFocusAndKeepsSelection(@TempDir Path directory) throws ReflectiveOperationException {
        var client = mock(Minecraft.class);
        when(client.getNarrator()).thenReturn(mock(GameNarrator.class));
        when(client.getSoundManager()).thenReturn(mock(SoundManager.class));
        var font = Minecraft.class.getField("font");
        font.setAccessible(true);
        var glyphs = mock(Font.class);
        when(glyphs.plainSubstrByWidth(anyString(), anyInt())).thenReturn("");
        when(glyphs.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenReturn("");
        font.set(client, glyphs);
        try (var minecraft = mockStatic(Minecraft.class, CALLS_REAL_METHODS)) {
            minecraft.when(Minecraft::getInstance).thenReturn(client);
            var screen = new FoodOrderScreen(directory.resolve("favorites.json"));
            screen.init(client, 640, 360);
            var menu = screen.children().stream().filter(FoodOrderDropdown.class::isInstance)
                    .map(FoodOrderDropdown.class::cast).findFirst().orElseThrow();
            int x = menu.getX() + 5, y = menu.getY() + 5;
            assertTrue(screen.mouseClicked(x, y, 0));
            assertSame(menu, screen.getFocused());
            assertTrue(menu.isExpanded());
            int nutritionY = menu.getY() + menu.getHeight() + 2 + FoodOrderViewMode.NUTRITION.ordinal() * 18 + 5;
            assertTrue(screen.mouseClicked(x, nutritionY, 0));
            assertEquals(FoodOrderViewMode.NUTRITION.label(), menu.getMessage());
            assertReleased(screen, menu);
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            assertReleased(screen, menu);

            // 重选当前项不会触发模式变更回调，也应释放焦点。
            assertTrue(screen.mouseClicked(x, y, 0));
            assertTrue(screen.mouseClicked(x, nutritionY, 0));
            assertReleased(screen, menu);
            assertTrue(screen.mouseClicked(x, y, 0));
            assertTrue(screen.mouseClicked(x, y, 0));
            assertReleased(screen, menu);

            screen.setFocused(menu);
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_SPACE, 0, 0));
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_HOME, 0, 0));
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            assertEquals(FoodOrderViewMode.ALL.label(), menu.getMessage());
            assertReleased(screen, menu);
            assertTrue(screen.mouseClicked(x, y, 0));
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            assertReleased(screen, menu);

            var search = screen.children().stream().filter(EditBox.class::isInstance)
                    .map(EditBox.class::cast).findFirst().orElseThrow();
            assertTrue(screen.mouseClicked(x, y, 0));
            assertTrue(screen.mouseClicked(search.getX() + 1, search.getY() + 1, 0));
            assertSame(search, screen.getFocused());
            assertFalse(menu.isExpanded());
            assertFalse(menu.isFocused());
        }
    }

    private static void assertReleased(FoodOrderScreen screen, FoodOrderDropdown menu) {
        assertFalse(menu.isExpanded());
        assertFalse(menu.isFocused());
        assertNull(screen.getFocused());
    }

    @Test
    void outsideClickClosesDropdownAndReleasesFocusWithoutConsumingClick() {
        FoodOrderDropdown dropdown = new FoodOrderDropdown(
                null, 10, 10, 80, 16, FoodOrderViewMode.ALL, ignored -> {});
        dropdown.setFocused(true);
        dropdown.onPress();

        assertTrue(dropdown.isExpanded());
        assertFalse(dropdown.mouseClicked(200, 200, 0));
        assertFalse(dropdown.isExpanded());
        assertFalse(dropdown.isFocused());
    }
}
