package com.huanghuang.rsintegration.feature.doll;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;

class GooseTitleTest {
    @Test
    void allTwentyTwoTitleAdvancementsHaveStableIds() {
        assertEquals(22, GooseTitle.COUNT);
        assertEquals(ResourceLocation.parse("rs_integration:doll/goose/first"), GooseTitle.advancementId(0));
        assertEquals(ResourceLocation.parse("rs_integration:doll/goose/self_feed"), GooseTitle.advancementId(16));
        assertEquals(ResourceLocation.parse("rs_integration:doll/goose/models_all"), GooseTitle.advancementId(21));
        assertNull(GooseTitle.advancementId(-1));
        assertNull(GooseTitle.advancementId(22));
    }

    @Test
    void selectionRequiresUnlockAndAutoUsesTheHighestUnlockedTitle() {
        int unlocked = GooseTitle.bit(0) | GooseTitle.bit(3) | GooseTitle.bit(17);
        assertEquals(17, GooseTitle.shown(unlocked, GooseState.AUTO));
        assertEquals(3, GooseTitle.shown(unlocked, 3));
        assertEquals(17, GooseTitle.shown(unlocked, 5));
        assertEquals(-1, GooseTitle.shown(unlocked, GooseState.HIDDEN));
        assertEquals(-1, GooseTitle.shown(0, GooseState.AUTO));
    }

    @Test
    void prefixRespectsMutualExclusionWithLovinAndSelf() {
        Component base = Component.literal("Alice");
        Component withGoose = GooseTitle.prefix(0, base, "Alice");
        assertEquals(0, GooseTitle.displayedIn(withGoose));
        assertSame(withGoose, GooseTitle.prefix(1, withGoose, "Alice"));

        Component withLovin = LovinTitle.prefix(0, base, "Alice");
        assertEquals(0, LovinTitle.displayedIn(withLovin));
        assertSame(withLovin, GooseTitle.prefix(0, withLovin, "Alice"));
    }

    @Test
    void everyTitleFontMatchesItsBitmapDimensionsAndCanonicalText() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        for (int i = 0; i < GooseTitle.COUNT; i++) {
            String expected = GooseTitle.text(i);
            assertEquals(expected, GooseTitle.label(i).getString());
            assertTrue(expected.length() >= 4);

            String fontRes = "assets/rs_integration/font/doll_title/goose/title_" + i + ".json";
            try (InputStream stream = cl.getResourceAsStream(fontRes)) {
                assertNotNull(stream, "Missing " + fontRes);
                JsonObject json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                        .getAsJsonObject();
                var chars = json.getAsJsonArray("providers").get(0).getAsJsonObject().getAsJsonArray("chars");
                assertEquals(1, chars.size(), "Static bitmap font should have 1 row: " + fontRes);
                assertEquals(expected, chars.get(0).getAsString(), "Font row mismatch: " + fontRes);
            }

            String pngRes = "assets/rs_integration/textures/font/doll_title/goose/title_" + i + ".png";
            try (InputStream stream = cl.getResourceAsStream(pngRes)) {
                assertNotNull(stream, "Missing " + pngRes);
                BufferedImage img = ImageIO.read(stream);
                assertEquals(expected.length() * 16, img.getWidth(), "Width mismatch for " + pngRes);
                assertEquals(18, img.getHeight(), "Height mismatch for " + pngRes);
            }
        }
    }

    @Test
    void gooseItemModelDefinesAllTwentyTwoAdvancementIconOverrides() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        Map<Integer, String> overrides = new HashMap<>();
        try (var reader = new InputStreamReader(Objects.requireNonNull(
                cl.getResourceAsStream("assets/rs_integration/models/item/goose_doll.json")),
                StandardCharsets.UTF_8)) {
            var arr = JsonParser.parseReader(reader).getAsJsonObject().getAsJsonArray("overrides");
            assertNotNull(arr);
            for (var el : arr) {
                var obj = el.getAsJsonObject();
                int cmd = obj.getAsJsonObject("predicate").get("custom_model_data").getAsInt();
                overrides.put(cmd, obj.get("model").getAsString());
            }
        }

        for (int i = 0; i < GooseTitle.COUNT; i++) {
            int cmd = 72000 + i;
            String modelId = overrides.get(cmd);
            assertNotNull(modelId, "Missing override for CustomModelData " + cmd);
            String modelPath = "assets/rs_integration/models/" + modelId.substring("rs_integration:".length()) + ".json";
            assertNotNull(cl.getResourceAsStream(modelPath), "Missing advancement icon model: " + modelPath);
            String texPath = "assets/rs_integration/textures/item/goose_title_" + i + ".png";
            assertNotNull(cl.getResourceAsStream(texPath), "Missing advancement icon texture: " + texPath);
        }
    }

    @Test
    void gooseStoryTooltipBackgroundExistsAtExpectedResolution() throws Exception {
        String path = "assets/rs_integration/textures/gui/disk_tooltip/goose_doll_story.png";
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(stream, "Missing " + path);
            BufferedImage img = ImageIO.read(stream);
            assertEquals(384, img.getWidth());
            assertEquals(216, img.getHeight());
        }
    }

    @Test
    void gooseTitleBannerExistsAtExpectedResolution() throws Exception {
        String path = "assets/rs_integration/textures/gui/goose_doll_title.png";
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(stream, "Missing " + path);
            BufferedImage img = ImageIO.read(stream);
            assertEquals(534, img.getWidth());
            assertEquals(46, img.getHeight());
        }
    }
}
