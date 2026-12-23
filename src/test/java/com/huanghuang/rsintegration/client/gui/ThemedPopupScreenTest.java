package com.huanghuang.rsintegration.client.gui;

import com.electronwill.nightconfig.toml.TomlParser;
import com.huanghuang.rsintegration.client.gui.style.ListScrollBar;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundStore;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.feature.autoeat.client.AutoEatScreen;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatMode;
import com.huanghuang.rsintegration.mods.aetherworks.client.AnvilConfigScreen;
import com.huanghuang.rsintegration.mods.aetherworks.client.LeverBinder;
import com.huanghuang.rsintegration.mods.apotheosis.client.ApothSpawnerUpgradeScreen;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerModels.Entry;
import com.huanghuang.rsintegration.mods.apotheosis.model.ApothSpawnerStatePacket;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.glfw.GLFW;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ThemedPopupScreenTest extends BootstrapTest {
    private Minecraft client;
    private MockedStatic<Minecraft> games;

    @BeforeEach
    void setup() throws ReflectiveOperationException {
        client = mock(Minecraft.class);
        when(client.getNarrator()).thenReturn(mock(GameNarrator.class));
        when(client.getSoundManager()).thenReturn(mock(SoundManager.class));
        Font font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        var field = Minecraft.class.getField("font");
        field.setAccessible(true);
        field.set(client, font);
        games = mockStatic(Minecraft.class, CALLS_REAL_METHODS);
        games.when(Minecraft::getInstance).thenReturn(client);
        RSIntegrationConfig.CLIENT_SPEC.setConfig(new TomlParser().parse("[craftingUi]\n"));
    }

    @AfterEach
    void tearDown() {
        RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        games.close();
    }

    @Test
    void enterHonorsCancelAndOnlySavesValidTemperatureDrafts() {
        try (var settings = mockStatic(LeverBinder.class)) {
            var screen = new AnvilConfigScreen();
            screen.init(client, 320, 240);
            var min = firstInput(screen);
            assertTrue(screen.mouseClicked(min.getX() - 4, min.getY() - 3, 0));
            assertTrue(min.isFocused());
            min.setValue("123");
            screen.mouseClicked(1, 1, 0);
            assertFalse(min.isFocused());
            screen.resize(client, 480, 270);
            assertEquals("123", firstInput(screen).getValue());
            screen.setFocused(button(screen, "gui.cancel"));
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            verify(client).popGuiLayer();
            settings.verify(() -> LeverBinder.setTempRange(anyInt(), anyInt()), never());

            screen.setFocused(firstInput(screen));
            firstInput(screen).setValue("bad");
            assertFalse(button(screen, "gui.done").active);
            screen.keyPressed(GLFW.GLFW_KEY_KP_ENTER, 0, 0);
            verify(client, times(1)).popGuiLayer();
            settings.verify(() -> LeverBinder.setAutoRefill(anyBoolean()), never());
            firstInput(screen).setValue(" 12 ");
            assertTrue(button(screen, "gui.done").active);
            screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
            settings.verify(() -> LeverBinder.setTempRange(12, 0));
            verify(client, times(2)).popGuiLayer();
        }
    }

    @Test
    void backgroundEditorSurvivesResizeAndReleasesPreviewOnRemoval(@TempDir Path dir) {
        var store = spy(new UiBackgroundStore(dir.resolve("templates"), dir.resolve("images")));
        var target = UiBackgroundTarget.AETHERWORKS_ANVIL;
        var original = store.createTemplate(target, "天华砧");
        // 只替换客户端单例，实际执行模板文件命名与读写。
        try (var stores = mockStatic(UiBackgroundStore.class, call ->
                call.getMethod().getName().equals("instance") ? store : call.callRealMethod())) {
            var screen = new AnvilConfigScreen();
            screen.init(client, 320, 240);
            screen.themeButton.onPress();
            var edit = CraftingThemeWheel.Layout.forViewport(320, 240).customBackgroundButton(320, 240);
            assertTrue(screen.mouseClicked(edit.x() + 2, edit.y() + 2, 0));
            GuiGraphics graphics = mock(GuiGraphics.class);
            when(graphics.pose()).thenReturn(new PoseStack());
            screen.themeButton.renderOverlayNow(graphics, client.font, 320, 240, 0, 0);
            // 在紧凑编辑器中修改缩放，不点保存就调整窗口。
            screen.mouseClicked(160, 133, 0);
            screen.mouseReleased(160, 133, 0);
            var preview = store.activeTemplate(target);
            assertNotEquals(original.scale(), preview.scale());
            assertEquals(original, store.savedActiveTemplate(target));
            screen.resize(client, 480, 270);
            assertSame(screen.themeButton, CraftingThemeButton.activeOverlay(screen));
            assertEquals(preview, store.activeTemplate(target));
            assertNull(screen.themeButton.getTooltip());
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            verify(client, never()).popGuiLayer();
            screen.removed();
            assertNull(CraftingThemeButton.activeOverlay(screen));
            verify(store).clearPreview();
            assertEquals(preview, store.savedActiveTemplate(target));
        }
        var reloaded = new UiBackgroundStore(dir.resolve("templates"), dir.resolve("images"));
        assertEquals(store.savedActiveTemplate(target), reloaded.savedActiveTemplate(target));
    }

    @Test
    void compactSpawnerRejectsGapsAndClampsScrollAfterRefresh() {
        ApothSpawnerUpgradeScreen.accept(packet(12));
        var capture = ArgumentCaptor.forClass(ApothSpawnerUpgradeScreen.class);
        verify(client).setScreen(capture.capture());
        var screen = capture.getValue();
        client.screen = screen;
        screen.init(client, 320, 240);
        assertWidgetsInside(screen);
        Button done = button(screen, "gui.done");
        assertFalse(done.active);
        assertFalse(screen.mouseClicked(40, 87, 0));
        for (int i = 0; i < 12; i++) screen.mouseScrolled(40, 70, -1);
        ApothSpawnerUpgradeScreen.accept(packet(1));
        assertTrue(screen.mouseClicked(40, 70, 0));
        assertTrue(done.active);
        ApothSpawnerUpgradeScreen.accept(packet(0));
        assertFalse(done.active);
    }

    @Test
    void spawnerScrollbarSharesRowsWithWheelAndStopsOutsideTrack() {
        var state = packet(12);
        // 仅末行可勾选，用它验证拖动和滚轮命中了同一组可见行。
        var entries = state.entries().stream().map(e -> e == state.entries().get(11) ? e :
                new Entry(e.recipeId(), e.statId(), e.material(), 1, 1, 0, 0, true, true)).toList();
        ApothSpawnerUpgradeScreen.accept(new ApothSpawnerStatePacket(state.dimension(), state.pos(), entries, ""));
        var capture = ArgumentCaptor.forClass(ApothSpawnerUpgradeScreen.class);
        verify(client).setScreen(capture.capture());
        var screen = capture.getValue();
        client.screen = screen;
        screen.init(client, 376, 264);
        var bar = screen.children().stream().filter(ListScrollBar.class::isInstance)
                .map(ListScrollBar.class::cast).findFirst().orElseThrow();
        assertTrue(bar.visible && bar.active);
        int x = bar.getX() + 2, top = bar.getY() + 2, bottom = bar.getY() + bar.getHeight() - 1;
        assertTrue(screen.mouseClicked(x, top, 0));
        assertTrue(screen.mouseDragged(x, bottom, 0, 0, bottom - top));
        assertTrue(screen.mouseReleased(10, bottom, 0));
        assertFalse(screen.mouseDragged(x, top, 0, 0, top - bottom));
        assertFalse(button(screen, "gui.done").active);
        assertTrue(screen.mouseClicked(40, bottom - 10, 0));
        screen.mouseScrolled(40, bottom - 10, 1);
        assertFalse(screen.mouseClicked(40, bottom - 10, 0));
        button(screen, "rsi.apotheosis.spawner.materials").onPress();
        assertTrue(screen.mouseClicked(x, bottom, 0));
        screen.mouseReleased(x, bottom, 0);
        ApothSpawnerUpgradeScreen.accept(packet(2));
        assertFalse(bar.active);
        assertFalse(screen.mouseClicked(x, top, 0));
    }

    @Test
    void spawnerMaterialSummaryCanBeDraggedWithoutChangingTheSelection() {
        ApothSpawnerUpgradeScreen.accept(packet(30));
        var capture = ArgumentCaptor.forClass(ApothSpawnerUpgradeScreen.class);
        verify(client).setScreen(capture.capture());
        var screen = capture.getValue();
        client.screen = screen;
        screen.init(client, 640, 480);
        button(screen, "rsi.apotheosis.spawner.select_all").onPress();
        var bar = screen.children().stream().filter(ListScrollBar.class::isInstance)
                .map(ListScrollBar.class::cast).findFirst().orElseThrow();
        int x = button(screen, "rsi.bg.btn.clear").getX() + 118;
        int y = bar.getY() + 32;
        assertTrue(screen.mouseClicked(x, y, 0));
        assertTrue(screen.mouseDragged(0, 1000, 0, 0, 1000 - y));
        assertTrue(screen.mouseReleased(0, 1000, 0));
        assertFalse(screen.mouseDragged(x, y, 0, 0, y - 1000));
        assertTrue(button(screen, "rsi.apotheosis.spawner.apply").active);
        // 刷新后只有两项材料，旧抓取与超出范围的偏移都不能继续生效。
        ApothSpawnerUpgradeScreen.accept(packet(2));
        screen.mouseClicked(x, y, 0);
        assertFalse(screen.mouseDragged(0, 1000, 0, 0, 1000 - y));
    }

    @Test
    void wheelPagesFoodAndEffectsWithoutCrossingOverlayOrContinuingDrag() {
        for (var mode : AutoEatMode.values()) {
            var screen = new AutoEatScreen(mode);
            screen.init(client, 320, 160);
            assertWheelPaging(screen);
            if (mode == AutoEatMode.STACK) continue;
            button(screen, "rsi.autoeat.tab.effects").onPress();
            assertWheelPaging(screen);
            assertTrue(screen.mouseClicked(80, 100, 0));
            assertTrue(screen.mouseScrolled(80, 100, -1));
            assertFalse(screen.mouseDragged(190, 100, 0, 110, 0));
        }
    }

    private static void assertWheelPaging(AutoEatScreen screen) {
        var prev = button(screen, "rsi.autoeat.btn.prev_page");
        var next = button(screen, "rsi.autoeat.btn.next_page");
        assertFalse(prev.active);
        assertTrue(next.active);
        screen.themeButton.onPress();
        assertTrue(screen.mouseScrolled(160, 100, -1));
        assertFalse(prev.active);
        screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
        screen.mouseScrolled(0, 0, -1);
        assertFalse(prev.active);
        assertTrue(screen.mouseScrolled(160, 100, -1));
        assertTrue(prev.active);
        assertTrue(screen.mouseScrolled(160, 100, 1));
        assertFalse(prev.active);
        screen.mouseScrolled(160, 100, 1);
        assertFalse(prev.active);
    }

    @Test
    void compactFoodAndEffectPagesKeepFooterClickable() {
        for (var mode : AutoEatMode.values()) {
            var screen = new AutoEatScreen(mode);
            screen.init(client, 320, 200);
            assertWidgetsInside(screen);
            if (mode != AutoEatMode.STACK) {
                button(screen, "rsi.autoeat.tab.effects").onPress();
                // 前三行可选；底栏上方不应再有被截断的第四行。
                for (int y : new int[]{95, 120, 145}) {
                    assertTrue(screen.mouseClicked(75, y, 0));
                    screen.mouseReleased(75, y, 0);
                    assertTrue(screen.mouseClicked(75, y, 0));
                    screen.mouseReleased(75, y, 0);
                }
                assertFalse(screen.mouseClicked(75, 165, 0));
            }
            var done = button(screen, "gui.done");
            assertTrue(screen.mouseClicked(done.getX() + 3, done.getY() + 1, 0));
            assertSame(done, screen.getFocused());
        }
    }

    private static ApothSpawnerStatePacket packet(int count) {
        var entries = IntStream.range(0, count).mapToObj(i -> new Entry(ResourceLocation.tryParse("test:stat_" + i),
                "stat", ItemStack.EMPTY, 0, 1, 1, 1, false, true)).toList();
        return new ApothSpawnerStatePacket(ResourceLocation.tryParse("minecraft:overworld"), BlockPos.ZERO, entries, "");
    }

    private static PlanFlatEditBox firstInput(Screen screen) {
        return screen.children().stream().filter(PlanFlatEditBox.class::isInstance)
                .map(PlanFlatEditBox.class::cast).findFirst().orElseThrow();
    }

    private static Button button(Screen screen, String key) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.getMessage().equals(Component.translatable(key))).findFirst().orElseThrow();
    }

    private static void assertWidgetsInside(Screen screen) {
        for (var child : screen.children()) {
            if (child instanceof AbstractWidget w) {
                assertTrue(w.getX() >= 0 && w.getX() + w.getWidth() <= screen.width);
                assertTrue(w.getY() >= 0 && w.getY() + w.getHeight() <= screen.height);
            }
        }
    }
}
