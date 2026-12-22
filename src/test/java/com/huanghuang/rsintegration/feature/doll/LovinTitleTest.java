package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.feature.doll.client.DollTitleClient;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FastColor;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LovinTitleTest {
    private static final String[] NAMES = ("尸蛆 蒸蛆 烟熏蛆 煎蛆 红烧蛆 秘制蛆 冰爽蛆 樱蛆 发酵蛆 干蛆 醉蛆 "
            + "诡异蝇蛆 寰宇星蛆 蛆中贵族 天生蛆才 沉淀蛆 任务书蛆 反思蛆 难度蛆 片翼天蛆 万蛆之祖").split(" ");

    @Test void allTitlesKeepTheTeamChatBodyAndInteractiveNameIntact() {
        var nick = Component.literal("Mika").withStyle(s -> s.withInsertion("Mika")
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/tell Mika "))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal("Info"))));
        var team = Component.literal("Team ").withStyle(s -> s.withColor(0x44aaff));
        var name = Component.empty().append(team).append(nick);
        var body = Component.literal("Hi").withStyle(s -> s.withColor(0x55ee88).withBold(true));
        var tail = Component.literal("!");
        for (int i = 0; i < NAMES.length; i++) {
            assertEquals("<[" + NAMES[i] + "] Mika>", LovinTitle.preview(i, "Mika").getString());
            Component title = LovinTitle.prefix(i, name, "Mika");
            Component sender = Component.empty().append(title);
            assertSame(sender, LovinTitle.prefix(i, sender, "Mika"));
            assertEquals(i, LovinTitle.displayedIn(sender));
            var tab = Component.Serializer.fromJson(Component.Serializer.toJson(sender));
            assertNotNull(tab);
            assertEquals(i, LovinTitle.displayedIn(tab));
            assertEquals(DollTitle.HIDDEN, DollTitle.displayedIn(sender));
            var message = Component.translatable("chat.type.text", sender, body).append(tail);
            var event = new ClientChatReceivedEvent.Player(null, message, null, UUID.randomUUID());
            DollTitleClient.onChat(event);
            var parts = event.getMessage().getSiblings();
            assertEquals("<[" + NAMES[i] + "] Team Mika> Hi!", event.getMessage().getString());
            int accent = LovinTitle.accent(i);
            assertEquals(accent, parts.get(0).getStyle().getColor().getValue());
            assertSame(sender, parts.get(1));
            assertEquals(accent, parts.get(2).getStyle().getColor().getValue());
            assertSame(body, parts.get(4));
            assertSame(tail, parts.get(5));
            var styled = title.getSiblings().get(2).getSiblings();
            assertSame(team, styled.get(0));
            var player = styled.get(1);
            assertEquals(nick.getStyle(), player.getStyle());
            assertEquals("Mika", player.getString());
            assertEquals(accent, player.getSiblings().get(0).getStyle().getColor().getValue());
            assertEquals(FastColor.ARGB32.lerp(.72f, accent, 0xfff9e6), player.getSiblings().get(3).getStyle().getColor().getValue());
        }
        assertNull(nick.getStyle().getColor());
    }

    @Test void hiddenInvalidAndLookalikeNamesDoNotLeakIntoChat() {
        var name = Component.literal("Mika");
        var title = LovinTitle.prefix(7, name, "Mika");
        for (int invalid : new int[]{-2, -1, 21, Integer.MAX_VALUE}) {
            assertEquals("<Mika>", LovinTitle.preview(invalid, "Mika").getString());
            assertSame(name, LovinTitle.prefix(invalid, name, "Mika"));
        }
        var huang = DollTitle.WATCH.prefix(name, "Mika");
        assertSame(huang, LovinTitle.prefix(7, huang, "Mika"));
        assertEquals(-1, LovinTitle.displayedIn(huang));
        for (Component original : List.of(Component.translatable("commands.message.display.incoming", title, name),
                Component.translatable("chat.type.text", name, title),
                Component.translatable("chat.type.text", Component.literal("[樱蛆]"), name),
                Component.translatable("chat.type.text", Component.literal("[樱蛆]").setStyle(LovinTitle.label(3).getStyle()), name),
                Component.translatable("chat.type.team.text", name, title, name))) {
            var event = new ClientChatReceivedEvent.Player(null, original, null, UUID.randomUUID());
            DollTitleClient.onChat(event);
            assertSame(original, event.getMessage());
        }
    }

    @Test void everyLetterAndDistinctFrameHasAContinuousFourSecondSweep() throws IOException {
        Set<String> shapes = new HashSet<>();
        Set<ResourceLocation> fonts = new HashSet<>();
        for (int i = 0; i < NAMES.length; i++) {
            Component label = LovinTitle.label(i);
            var font = label.getStyle().getFont();
            assertTrue(fonts.add(font));
            JsonObject provider;
            try (var in = asset("font/" + font.getPath() + ".json")) {
                provider = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                        .getAsJsonObject().getAsJsonArray("providers").get(0).getAsJsonObject();
            }
            var rows = provider.getAsJsonArray("chars");
            assertEquals(label.getString(), rows.get(0).getAsString());
            assertEquals(9, provider.get("height").getAsInt());
            assertEquals(7, provider.get("ascent").getAsInt());
            var file = ResourceLocation.parse(provider.get("file").getAsString());
            assertEquals(font, LovinTitle.bitmapFont(file));
            assertNull(LovinTitle.bitmapFont(ResourceLocation.fromNamespaceAndPath("other", file.getPath())));
            try (var in = asset("textures/" + file.getPath())) {
                BufferedImage image = ImageIO.read(in);
                assertEquals(16 * label.getString().length(), image.getWidth());
                assertEquals(18 * rows.size(), image.getHeight());
                var shape = new StringBuilder();
                for (int y = 0; y < 16; y += 2) for (int x = 0; x < 14; x += 2) {
                    int left = image.getRGB(x, y);
                    assertEquals(left, image.getRGB(image.getWidth() - 1 - x, y));
                    shape.append(left == 0 ? '.' : '#');
                }
                assertTrue(shapes.add(shape.toString()), label.getString());
                int previous = -1;
                for (int col = 0; col < label.getString().length(); col++) {
                    int original = label.getString().charAt(col);
                    int first = -1;
                    for (int f = 0; f < 64; f++) {
                        long time = (f * 4000L + 63) / 64;
                        int cp = LovinTitle.glyph(font, original, time);
                        assertEquals(cp, LovinTitle.glyph(font, original, time + 4000));
                        if (cp == original) continue;
                        int row = (cp - 0xe000) / 8 + 1;
                        assertEquals(cp, rows.get(row).getAsString().charAt(col));
                        if (first < 0 && shines(image, col, row)) first = f;
                    }
                    assertTrue(first > previous);
                    previous = first;
                }
                assertEquals('A', LovinTitle.glyph(font, 'A', 1000));
            }
        }
    }

    @Test void everyTitleStaysCenteredBetweenTheMirroredOrnaments() throws IOException {
        // Source pixels at twice the logical font size. Center even the odd-width ink.
        int step = Math.round(2 * LovinTitle.CELL_WIDTH);
        assertEquals(16, step);
        for (int i = 0; i < NAMES.length; i++) {
            var title = LovinTitle.label(i);
            var font = title.getStyle().getFont();
            String text = title.getString();
            float width = 0;
            for (int cp : text.codePoints().toArray()) width += LovinTitle.advance(font, cp);
            assertEquals(text.length() * LovinTitle.CELL_WIDTH, width);
            assertEquals(-1F, LovinTitle.advance(font, 'D'));
            float shift = 2 * (LovinTitle.advance(font, '[') - LovinTitle.CELL_WIDTH);
            try (var in = asset("textures/font/" + font.getPath() + ".png")) {
                var image = ImageIO.read(in);
                for (int y = 0; y < image.getHeight(); y += 18) {
                    int lo = image.getWidth(), hi = -1;
                    for (int x = step; x < image.getWidth() - step; x++) {
                        for (int dy = 0; dy < 18; dy++) {
                            if ((image.getRGB(x, y + dy) >>> 24) == 0) continue;
                            lo = Math.min(lo, x);
                            hi = Math.max(hi, x);
                            break;
                        }
                    }
                    assertTrue(lo <= hi, text);
                    assertEquals(lo + shift, image.getWidth() - 1 - hi - shift, text);
                }
            }
        }
        assertEquals(-1F, LovinTitle.advance(ResourceLocation.parse("minecraft:default"), '['));
        assertNull(LovinTitle.bitmapFont(ResourceLocation.parse("rs_integration:font/doll_title/family.png")));
    }

    private static boolean shines(BufferedImage image, int column, int row) {
        for (int y = 0; y < 18; y++) {
            for (int x = 16 * column; x < 16 * column + 16; x++) {
                if (image.getRGB(x, y + row * 18) != image.getRGB(x, y)) return true;
            }
        }
        return false;
    }

    private static InputStream asset(String path) {
        InputStream in = LovinTitleTest.class.getResourceAsStream("/assets/rs_integration/" + path);
        assertNotNull(in, path);
        return in;
    }
}
