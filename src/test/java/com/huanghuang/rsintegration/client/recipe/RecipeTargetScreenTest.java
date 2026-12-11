package com.huanghuang.rsintegration.client.recipe;
import com.huanghuang.rsintegration.client.recipe.screen.RecipeTargetScreen;

import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider.Variant;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RecipeTargetScreenTest extends BootstrapTest {
    @Test
    void visibleCardsFitThePanelAtCompactAndWideGuiScales() {
        for (int[] size : List.of(new int[]{240, 160}, new int[]{427, 240},
                new int[]{640, 336}, new int[]{960, 520})) {
            var layout = RecipeTargetScreen.Layout.fit(size[0], size[1], 34);
            assertTrue(layout.x() >= 0 && layout.y() >= 0);
            assertTrue(layout.x() + layout.width() <= size[0] && layout.y() + layout.height() <= size[1]);
            assertEquals(size[0] >= 427 ? 2 : 1, layout.columns());
            int last = layout.capacity() - 1;
            assertTrue(layout.optionX(last) + layout.optionWidth() < layout.x() + layout.width());
            assertTrue(layout.optionY(last) + 30 < layout.footerY());
            if (layout.columns() == 2) {
                assertTrue(layout.optionX(0) + layout.optionWidth() < layout.optionX(1));
                assertEquals(layout.optionY(0), layout.optionY(1));
            }
        }
    }

    @Test
    void scrollingAndSearchingKeepTheOriginalVariantAttachedToTheCard() throws Exception {
        Minecraft client = client();
        Screen parent = mock(Screen.class);
        var base = new ItemStack(Items.IRON_HELMET);
        var output = new ItemStack(Items.DIAMOND_HELMET);
        output.setHoverName(Component.literal("尊贵骑士头盔"));
        Variant selected = new Variant(base, output);
        List<Variant> options = new ArrayList<>(IntStream.range(0, 20)
                .mapToObj(ignored -> new Variant(new ItemStack(Items.GOLDEN_BOOTS))).toList());
        options.add(selected);
        List<Variant> submitted = new ArrayList<>();
        var screen = new RecipeTargetScreen(parent, options, submitted::add);
        var layout = RecipeTargetScreen.Layout.fit(427, 240, options.size());
        try (var tooltips = mockStatic(Screen.class, CALLS_REAL_METHODS);
             var minecraft = mockStatic(Minecraft.class, CALLS_REAL_METHODS)) {
            minecraft.when(Minecraft::getInstance).thenReturn(client);
            when(client.getSoundManager()).thenReturn(mock(SoundManager.class));
            tooltips.when(() -> Screen.getTooltipFromItem(eq(client), any(ItemStack.class)))
                    .thenReturn(List.of(Component.literal("物品"), Component.literal("等级2")));
            screen.init(client, 427, 240);
            assertEquals(layout.capacity(), liveOptions(screen));
            for (int i = 0; i < (options.size() - 1) / layout.capacity(); i++) {
                assertTrue(screen.mouseScrolled(layout.x(), layout.y(), -1));
            }
            assertEquals(options.size() % layout.capacity(), liveOptions(screen));
            var search = screen.children().stream().filter(PlanFlatEditBox.class::isInstance)
                    .map(PlanFlatEditBox.class::cast).findFirst().orElseThrow();
            search.setValue("not_a_candidate");
            assertEquals(0, liveOptions(screen));
            search.setValue("zgqs diamond_helmet");
            assertEquals(1, liveOptions(screen));
            assertTrue(screen.mouseClicked(layout.optionX(0) + 10, layout.optionY(0) + 10, 0));
        }
        verify(client).setScreen(parent);
        assertEquals(1, submitted.size());
        assertSame(selected, submitted.get(0));
    }

    @Test
    void drawsBaseAndResultInSeparateSlotsAndUsesHoveredStackForTooltip() throws Exception {
        Minecraft client = client();
        var variant = new Variant(new ItemStack(Items.IRON_HELMET), new ItemStack(Items.DIAMOND_HELMET));
        var screen = new RecipeTargetScreen(null, List.of(variant), ignored -> fail("只渲染，不应提交"));
        var layout = RecipeTargetScreen.Layout.fit(240, 160, 1);
        GuiGraphics graphics = mock(GuiGraphics.class);
        try (var tooltips = mockStatic(Screen.class, CALLS_REAL_METHODS);
             var background = mockStatic(UiBackgroundRenderer.class);
             var minecraft = mockStatic(Minecraft.class, CALLS_REAL_METHODS)) {
            minecraft.when(Minecraft::getInstance).thenReturn(client);
            tooltips.when(() -> Screen.getTooltipFromItem(eq(client), any(ItemStack.class))).thenReturn(List.of());
            screen.init(client, 240, 160);
            int x = layout.optionX(0), y = layout.optionY(0);
            screen.render(graphics, x + 10, y + 10, 0);
            verify(graphics).renderItem(same(variant.base()), eq(x + 8), eq(y + 7));
            verify(graphics).renderItem(same(variant.output()), eq(x + 41), eq(y + 7));
            verify(graphics).renderTooltip(same(client.font), same(variant.base()), eq(x + 10), eq(y + 10));
        }
    }

    @Test
    void emptyPickerCanReturnWithoutSubmitting() throws Exception {
        Minecraft client = client();
        Screen parent = mock(Screen.class);
        var screen = new RecipeTargetScreen(parent, List.of(), ignored -> fail("空列表不应提交"));
        screen.init(client, 427, 240);
        assertEquals(0, liveOptions(screen));
        assertTrue(screen.children().stream().noneMatch(PlanFlatEditBox.class::isInstance));
        screen.onClose();
        verify(client).setScreen(parent);
    }

    private static long liveOptions(Screen screen) {
        return screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.visible && button.getHeight() == 30).count();
    }

    private static Minecraft client() throws ReflectiveOperationException {
        Minecraft client = mock(Minecraft.class);
        when(client.getNarrator()).thenReturn(mock(GameNarrator.class));
        var font = Minecraft.class.getField("font");
        font.setAccessible(true);
        Font glyphs = mock(Font.class);
        when(glyphs.width(anyString())).thenAnswer(call -> call.<String>getArgument(0).length());
        when(glyphs.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> {
            String text = call.getArgument(0);
            int width = call.getArgument(1);
            return text.substring(0, Math.min(text.length(), Math.max(0, width)));
        });
        when(glyphs.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> {
            String text = call.getArgument(0);
            int length = Math.min(text.length(), Math.max(0, call.getArgument(1)));
            return call.<Boolean>getArgument(2) ? text.substring(text.length() - length) : text.substring(0, length);
        });
        font.set(client, glyphs);
        return client;
    }
}
