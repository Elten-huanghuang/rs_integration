package com.huanghuang.rsintegration.client.gui;

import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CenterConfirmationTest {
    @Test void defaultIsSafeAndOnlyExplicitSelectionCommitsOnce() {
        CenterConfirmation dialog = new CenterConfirmation();
        AtomicInteger requests = new AtomicInteger();
        Component label = Component.literal("test");
        dialog.show(label, label, label, requests::incrementAndGet);
        assertTrue(dialog.key(GLFW.GLFW_KEY_ENTER));
        assertEquals(0, requests.get());
        assertFalse(dialog.open());
        dialog.show(label, label, label, requests::incrementAndGet);
        assertTrue(dialog.key(GLFW.GLFW_KEY_RIGHT));
        assertTrue(dialog.key(GLFW.GLFW_KEY_ENTER));
        assertFalse(dialog.key(GLFW.GLFW_KEY_ENTER));
        assertEquals(1, requests.get());
    }

    @Test void cancelConsumesInputAndReopeningDisarmsDestructiveAction() {
        CenterConfirmation dialog = new CenterConfirmation();
        Component label = Component.literal("test");
        Runnable denied = () -> fail("unexpected request");
        dialog.show(label, label, label, denied);
        assertTrue(dialog.key(GLFW.GLFW_KEY_1));
        assertTrue(dialog.key(GLFW.GLFW_KEY_TAB));
        assertTrue(dialog.key(GLFW.GLFW_KEY_ESCAPE));
        assertFalse(dialog.click(0, 0, 0));
        dialog.show(label, label, label, denied);
        assertTrue(dialog.key(GLFW.GLFW_KEY_SPACE));
        dialog.show(label, label, label, denied);
        assertTrue(dialog.click(20, 20, 1));
        assertFalse(dialog.open());
    }
}
