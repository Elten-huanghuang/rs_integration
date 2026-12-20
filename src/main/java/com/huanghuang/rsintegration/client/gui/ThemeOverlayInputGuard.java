package com.huanghuang.rsintegration.client.gui;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 在配色轮盘或自定义背景编辑器打开时，高优先级拦截鼠标与键盘事件并绘制在最顶层，防止 JEI 穿透点击或覆盖浮层。
 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID, value = Dist.CLIENT)
public final class ThemeOverlayInputGuard {
    private ThemeOverlayInputGuard() {}

    // The overlay is drawn in screen coordinates, including embedded RS plan pages.
    // Intercept before the page's own canvas scaling so a click maps exactly once.
    private static PlanGraphics overlay;

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.mouseClicked(event.getMouseX(), event.getMouseY(), event.getButton());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.wheelMouseDragged(event.getMouseX(), event.getMouseY(), event.getMouseButton());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.wheelMouseReleased(event.getButton());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onMouseScrolled(ScreenEvent.MouseScrolled.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.wheelScrolled(event.getScrollDelta());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.wheelKeyPressed(event.getKeyCode(), event.getScanCode(), event.getModifiers());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onKeyReleased(ScreenEvent.KeyReleased.Pre event) {
        Screen screen = event.getScreen();
        if (CraftingThemeButton.activeOverlay(screen) != null) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void onCharacterTyped(ScreenEvent.CharacterTyped.Pre event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        event.setCanceled(true);
        button.wheelCharTyped(event.getCodePoint(), event.getModifiers());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRenderPost(ScreenEvent.Render.Post event) {
        Screen screen = event.getScreen();
        CraftingThemeButton button = CraftingThemeButton.activeOverlay(screen);
        if (button == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        var source = event.getGuiGraphics();
        if (overlay == null || !overlay.matches(source, 1, screen.width, screen.height)) {
            overlay = new PlanGraphics(source, 1, screen.width, screen.height);
        }
        overlay.draw(source, graphics -> button.renderOverlayNow(graphics, mc.font,
                screen.width, screen.height, event.getMouseX(), event.getMouseY()));
    }
}
