package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.PoseStack;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobModelDollRendererTest {
    @Test
    void previewScaleFitsBothDimensionsAndHandlesBadBounds() {
        assertEquals(0.5F, MobModelPreview.scaleForBounds(1.36, 0.5), 0.0001F);
        assertEquals(0.38F, MobModelPreview.scaleForBounds(0.5, 2.0), 0.0001F);
        assertEquals(3.4F, MobModelPreview.scaleForBounds(0.0, 0.0), 0.0001F);
        assertEquals(3.4F, MobModelPreview.scaleForBounds(Double.NaN, Double.POSITIVE_INFINITY), 0.0001F);
    }

    @Test
    void previewIsCenteredAndIsolatedFromCaller() {
        PoseStack caller = new PoseStack();
        caller.translate(-.5F, -.5F, -.5F);
        for (float height : new float[]{0.3F, 1.8F, 8F}) {
            PoseStack model = MobModelPreview.pose(caller, 1.4F, height);
            Vector3f center = model.last().pose().transformPosition(new Vector3f(0, height * .5F, 0));
            assertEquals(0F, center.length(), .00001F);
            model.pushPose();
            model.translate(10F, 10F, 10F);
            model.scale(2F, 1F, .5F);
            assertTrue(caller.clear());
            assertEquals(-.5F, caller.last().pose().m30());
            assertEquals(1F, caller.last().normal().m00());
        }
    }

    @Test
    void itemModelUsesBuiltinEntityAndDefinesSpriteAndDisplayTransforms() throws Exception {
        try (InputStream stream = getClass().getClassLoader().getResourceAsStream(
                "assets/rs_integration/models/item/mob_model_doll.json")) {
            assertNotNull(stream, "model resource should be on the test classpath");
            JsonObject model = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("minecraft:builtin/entity", model.get("parent").getAsString());
            assertEquals("rs_integration:item/mob_model_doll",
                    model.getAsJsonObject("textures").get("particle").getAsString());
            JsonObject display = model.getAsJsonObject("display");
            assertNotNull(display);
            assertTrue(display.has("gui"));
            assertEquals(0, display.getAsJsonObject("gui").getAsJsonArray("rotation").get(2).getAsInt());
            assertTrue(display.has("ground"));
            assertTrue(display.has("fixed"));
            assertTrue(display.has("firstperson_righthand"));
            assertTrue(display.has("firstperson_lefthand"));
            assertTrue(display.has("thirdperson_righthand"));
            assertTrue(display.has("thirdperson_lefthand"));
        }
    }

    @Test
    void placeableMobModelBlockAssetsAndLootCopyEntityIdAndCustomName() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        assertNotNull(cl.getResourceAsStream("assets/rs_integration/blockstates/mob_model_doll.json"));
        assertNotNull(cl.getResourceAsStream("assets/rs_integration/models/block/mob_model_doll.json"));
        assertNotNull(cl.getResourceAsStream("assets/rs_integration/textures/block/mob_model_pedestal.png"));
        try (InputStream stream = cl.getResourceAsStream("data/rs_integration/loot_tables/blocks/mob_model_doll.json")) {
            assertNotNull(stream);
            JsonObject loot = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            var functions = loot.getAsJsonArray("pools").get(0).getAsJsonObject()
                    .getAsJsonArray("entries").get(0).getAsJsonObject().getAsJsonArray("functions");
            assertEquals("minecraft:copy_name", functions.get(0).getAsJsonObject().get("function").getAsString());
            assertEquals("minecraft:copy_nbt", functions.get(1).getAsJsonObject().get("function").getAsString());
            assertEquals("EntityId", functions.get(1).getAsJsonObject().getAsJsonArray("ops")
                    .get(0).getAsJsonObject().get("source").getAsString());
        }
    }
}
