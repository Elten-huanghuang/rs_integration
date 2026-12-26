package com.huanghuang.rsintegration.client.storage;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.mojang.datafixers.util.Either;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraftforge.client.event.RenderTooltipEvent;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class LovinTooltipPanelTest {
    private static final String KEY = "item.rs_integration.lovin_doll.";

    @Test
    void usesTheDedicatedRainyInnTextureAndFrame() throws Exception {
        var theme = DiskTooltipBackground.themeFor(ResourceLocation.fromNamespaceAndPath("rs_integration", "lovin_doll"));
        assertNotNull(theme);
        assertEquals(DiskTooltipFrame.Artwork.LOVIN_STORY, theme.artwork());
        assertEquals(0xFFEAB878, theme.borderA());
        assertEquals(0xFF427E80, theme.borderB());
        try (var in = getClass().getResourceAsStream("/assets/rs_integration/" + theme.background().getPath())) {
            assertNotNull(in);
            var image = ImageIO.read(in);
            assertEquals(384, image.getWidth());
            assertEquals(216, image.getHeight());
        }
    }

    @Test
    void preservesNameAndOtherModsComponentsInTheOriginalOrder() {
        var event = mock(RenderTooltipEvent.GatherComponents.class);
        var list = new ArrayList<Either<FormattedText, TooltipComponent>>();
        var name = Component.literal("Mini");
        var foreign = mock(TooltipComponent.class);
        list.add(Either.left(name));
        list.add(Either.left(Component.translatable(KEY + "lore.title")));
        list.add(Either.left(Component.translatable(KEY + "lore.1")));
        list.add(Either.left(Component.translatable("doll.rs_integration.title.hint")));
        list.add(Either.right(foreign));
        when(event.getTooltipElements()).thenReturn(list);
        when(event.getScreenWidth()).thenReturn(640);
        when(event.getScreenHeight()).thenReturn(360);
        LovinTooltipPanel.gather(event);
        assertEquals(3, list.size());
        assertSame(name, list.get(0).left().orElseThrow());
        assertInstanceOf(LovinTooltipPanel.class, list.get(1).right().orElseThrow());
        assertSame(foreign, list.get(2).right().orElseThrow());
    }

    @Test
    void theSpaceAfterLovinDoesNotForceAnEarlyBreakInChinese() {
        Font font = mock(Font.class);
        StringSplitter splitter = new StringSplitter((c, style) -> 1.0F);
        when(font.getSplitter()).thenReturn(splitter);
        when(font.width(any(FormattedText.class))).thenReturn(100);
        Component text = Component.literal("Lovin 一到，所有复活的人便都看着他笑。");
        List<FormattedCharSequence> lines = LovinTooltipPanel.wrapParagraph(font, text, 13);
        assertEquals(2, lines.size());
        StringBuilder actual = new StringBuilder();
        for (FormattedCharSequence line : lines) {
            line.accept((index, style, codePoint) -> {
                actual.appendCodePoint(codePoint);
                return true;
            });
        }
        assertEquals(text.getString(), actual.toString());
    }

    @Test
    void theJumpHintIndentMustNotBecomeABlankFirstLine() {
        Font font = mock(Font.class);
        when(font.getSplitter()).thenReturn(new StringSplitter((c, style) -> 1.0F));
        when(font.width(any(FormattedText.class))).thenReturn(50);
        when(font.width("  ")).thenReturn(2);
        Component text = Component.literal("  每喂一种新蛆增加一次空中跳跃，落地后恢复全部跳跃次数");
        List<FormattedCharSequence> lines = LovinTooltipPanel.wrapParagraph(font, text, 22);
        assertEquals(2, lines.size());
        for (var line : lines) {
            StringBuilder actual = new StringBuilder();
            line.accept((index, style, codePoint) -> {
                actual.appendCodePoint(codePoint);
                return true;
            });
            assertTrue(actual.toString().startsWith("  "));
            assertFalse(actual.toString().stripLeading().startsWith("，"));
        }
    }

    @Test
    void onlyWidensTheDefaultAndAbilityColumnsForShortLinesThatCanFit() {
        Font english = mock(Font.class);
        Font chinese = mock(Font.class);
        for (Font font : List.of(english, chinese)) {
            when(font.split(any(FormattedText.class), anyInt())).thenReturn(List.of(FormattedCharSequence.EMPTY));
        }
        Component hint = Component.translatable("item.rs_integration.huang_love_doll.ability.expand");
        Component progress = Component.translatable(KEY + "ability.awakening");
        Component longLine = Component.literal("long line");
        when(english.width(hint)).thenReturn(174);
        when(english.width(progress)).thenReturn(193);
        when(chinese.width(hint)).thenReturn(102);
        when(chinese.width(progress)).thenReturn(131);
        when(english.width(longLine)).thenReturn(611);
        when(chinese.width(longLine)).thenReturn(332);
        var plain = new LovinTooltipPanel(List.of(hint, longLine), 640, 360);
        var alt = new LovinTooltipPanel(List.of(Component.translatable(KEY + "ability.title"), progress, longLine),
                640, 360);
        assertEquals(224, plain.getWidth(english));
        assertEquals(174, plain.textWidth());
        assertEquals(292, alt.getWidth(english));
        assertEquals(193, alt.textWidth());
        // Pre 事件可能替换字体，重新测量后不沿用上一次较宽的分栏。
        assertEquals(224, plain.getWidth(chinese));
        assertEquals(152, plain.textWidth());
        assertEquals(292, alt.getWidth(chinese));
        assertEquals(175, alt.textWidth());
    }

    @Test
    void compactWindowsReserveSpaceBelowTheTextAndLargeWindowsUseTheRightEdge() {
        Font font = mock(Font.class);
        when(font.split(any(FormattedText.class), anyInt())).thenReturn(List.of(FormattedCharSequence.EMPTY));
        List<Component> paragraphs = new ArrayList<>();
        paragraphs.add(Component.translatable(KEY + "lore.title"));
        for (int i = 0; i < 25; i++) paragraphs.add(Component.literal("row " + i));
        var desktop = new LovinTooltipPanel(paragraphs, 640, 360);
        assertTrue(desktop.getWidth(font) > desktop.textWidth());
        assertEquals(0, desktop.bottomArt());
        var compact = new LovinTooltipPanel(paragraphs, 304, 206);
        assertEquals(304, compact.getWidth(font));
        assertEquals(304, compact.textWidth());
        assertTrue(compact.getHeight() <= 206);
        assertTrue(compact.bottomArt() > 0);
    }

    @Test
    void detectsGooseAndLovinThemeFromPanelsWhenTooltipStackIsEmpty() {
        CommentedConfig config = CommentedConfig.inMemory();
        RSIntegrationConfig.CLIENT_SPEC.correct(config);
        RSIntegrationConfig.CLIENT_SPEC.acceptConfig(config);
        try {
            var goosePanel = new GooseTooltipPanel(
                    List.of(Component.translatable("item.rs_integration.goose_doll.ability.title")), 640, 360);
            var lovinPanel = new LovinTooltipPanel(
                    List.of(Component.translatable(KEY + "lore.title")), 640, 360);

            var gooseTheme = DiskTooltipBackground.themeFor(null, List.of(goosePanel));
            assertNotNull(gooseTheme);
            assertEquals(DiskTooltipFrame.Artwork.GOOSE_STORY, gooseTheme.artwork());
            assertTrue(DiskTooltipBackground.hasCustomBackground(null, List.of(goosePanel)));

            var lovinTheme = DiskTooltipBackground.themeFor(null, List.of(lovinPanel));
            assertNotNull(lovinTheme);
            assertEquals(DiskTooltipFrame.Artwork.LOVIN_STORY, lovinTheme.artwork());
            assertTrue(DiskTooltipBackground.hasCustomBackground(null, List.of(lovinPanel)));

            assertNull(DiskTooltipBackground.themeFor(null, List.of()));
            assertFalse(DiskTooltipBackground.hasCustomBackground(null, List.of()));

            RSIntegrationConfig.TOOLTIP_CUSTOM_BACKGROUNDS.set(false);
            assertNull(DiskTooltipBackground.themeFor(null, List.of(goosePanel)));
            assertFalse(DiskTooltipBackground.hasCustomBackground(null, List.of(goosePanel)));
        } finally {
            RSIntegrationConfig.TOOLTIP_CUSTOM_BACKGROUNDS.set(true);
            RSIntegrationConfig.CLIENT_SPEC.acceptConfig(null);
        }
    }
}
