package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobModelDollRendererTest extends BootstrapTest {
    @Test
    void previewConstructionIsBoundedWhenVisibleTypesExceedCacheCapacity() {
        MobModelPreviewCache<Object> cache = new MobModelPreviewCache<>(256, 4);
        AtomicInteger creations = new AtomicInteger();
        for (int tick = 0; tick < 80; tick++) {
            int before = creations.get();
            for (int frame = 0; frame < 3; frame++) {
                for (int model = 0; model < 300; model++) {
                    cache.get(ResourceLocation.fromNamespaceAndPath("test", "model_" + model), tick, () -> {
                        creations.incrementAndGet();
                        return new Object();
                    });
                }
            }
            assertTrue(creations.get() - before <= 4, "同一刻的多个渲染帧必须共享构造预算");
        }
    }

    @Test
    void previewCacheKeepsRecentEntriesAndResetsOnWorldChange() {
        MobModelPreviewCache<Object> cache = new MobModelPreviewCache<>(2, 2);
        ResourceLocation first = ResourceLocation.fromNamespaceAndPath("test", "first");
        ResourceLocation second = ResourceLocation.fromNamespaceAndPath("test", "second");
        ResourceLocation third = ResourceLocation.fromNamespaceAndPath("test", "third");
        Object model = cache.get(first, 0, Object::new);
        cache.get(second, 0, Object::new);
        assertSame(model, cache.get(first, 0, () -> { throw new AssertionError("命中缓存不应重新构造"); }));
        assertNull(cache.get(third, 0, Object::new));
        cache.get(third, 1, Object::new);
        assertSame(model, cache.get(first, 1, Object::new));
        AtomicInteger recreations = new AtomicInteger();
        cache.get(second, 1, () -> { recreations.incrementAndGet(); return new Object(); });
        assertEquals(1, recreations.get(), "最久未用的条目应被淘汰");
        cache.clear();
        assertNotNull(cache.get(third, 1, Object::new), "世界切换必须同时清空条目和预算");
    }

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

    @Test
    void pedestalModelAndTextureAlignWithRendererStageAndHaveNoCoplanarZFighting() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        try (InputStream texStream = cl.getResourceAsStream("assets/rs_integration/textures/block/mob_model_pedestal.png")) {
            assertNotNull(texStream);
            BufferedImage image = ImageIO.read(texStream);
            assertNotNull(image);
            assertEquals(64, image.getWidth());
            assertEquals(64, image.getHeight());
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                    assertEquals(255, alpha, "底座粒子贴图不应含透明像素: (" + x + "," + y + ")");
                }
            }
        }

        record EmittedFace(String dir, float plane, float a0, float a1, float b0, float b1, String element) {}
        List<EmittedFace> emitted = new ArrayList<>();
        Float stageTopY = null;
        boolean hasNorthNameplate = false;

        try (InputStream modelStream = cl.getResourceAsStream("assets/rs_integration/models/block/mob_model_doll.json")) {
            assertNotNull(modelStream);
            JsonObject model = JsonParser.parseReader(new InputStreamReader(modelStream, StandardCharsets.UTF_8))
                    .getAsJsonObject();
            assertEquals("minecraft:block/block", model.get("parent").getAsString());
            JsonArray elements = model.getAsJsonArray("elements");
            assertNotNull(elements);
            assertTrue(elements.size() >= 10, "新底座应具备多层立体结构元素");

            for (JsonElement elem : elements) {
                JsonObject obj = elem.getAsJsonObject();
                String name = obj.get("name").getAsString();
                JsonArray from = obj.getAsJsonArray("from");
                JsonArray to = obj.getAsJsonArray("to");
                float x0 = from.get(0).getAsFloat(), y0 = from.get(1).getAsFloat(), z0 = from.get(2).getAsFloat();
                float x1 = to.get(0).getAsFloat(), y1 = to.get(1).getAsFloat(), z1 = to.get(2).getAsFloat();
                assertTrue(x0 >= 0F && x0 < x1 && x1 <= 16F, "X 越界: " + name);
                assertTrue(y0 >= 0F && y0 < y1 && y1 <= 16F, "Y 越界: " + name);
                assertTrue(z0 >= 0F && z0 < z1 && z1 <= 16F, "Z 越界: " + name);

                if ("Stage".equals(name)) {
                    stageTopY = y1;
                    assertTrue((x1 - x0) >= 10.88F && (z1 - z0) >= 10.88F,
                            "丝绒展台水平跨度应容纳 MAX_WIDTH=0.68（10.88 格）满宽生物");
                }

                JsonObject faces = obj.getAsJsonObject("faces");
                assertNotNull(faces);
                if ("Nameplate".equals(name) && faces.has("north")) {
                    hasNorthNameplate = true;
                }
                for (Map.Entry<String, JsonElement> entry : faces.entrySet()) {
                    String dir = entry.getKey();
                    JsonArray uv = entry.getValue().getAsJsonObject().getAsJsonArray("uv");
                    float u0 = uv.get(0).getAsFloat(), v0 = uv.get(1).getAsFloat();
                    float u1 = uv.get(2).getAsFloat(), v1 = uv.get(3).getAsFloat();
                    assertTrue(u0 >= 0F && u0 < u1 && u1 <= 16F && v0 >= 0F && v0 < v1 && v1 <= 16F,
                            "UV 非法: " + name + "." + dir);
                    switch (dir) {
                        case "west" -> emitted.add(new EmittedFace(dir, x0, y0, y1, z0, z1, name));
                        case "east" -> emitted.add(new EmittedFace(dir, x1, y0, y1, z0, z1, name));
                        case "down" -> emitted.add(new EmittedFace(dir, y0, x0, x1, z0, z1, name));
                        case "up" -> emitted.add(new EmittedFace(dir, y1, x0, x1, z0, z1, name));
                        case "north" -> emitted.add(new EmittedFace(dir, z0, x0, x1, y0, y1, name));
                        case "south" -> emitted.add(new EmittedFace(dir, z1, x0, x1, y0, y1, name));
                        default -> throw new AssertionError("未知朝向: " + dir);
                    }
                }
            }
        }

        assertNotNull(stageTopY, "底座模型必须包含 Stage 元素");
        assertEquals(MobModelDollBlockEntityRenderer.PEDESTAL_TOP_Y * 16.0F, stageTopY, 1e-4F,
                "Stage 顶面高度必须与 BER 的 PEDESTAL_TOP_Y 完全一致");
        assertTrue(hasNorthNameplate, "底座正面（north）应配备黄铜铭牌以明确朝向");

        for (int i = 0; i < emitted.size(); i++) {
            EmittedFace f1 = emitted.get(i);
            for (int j = i + 1; j < emitted.size(); j++) {
                EmittedFace f2 = emitted.get(j);
                if (f1.dir().equals(f2.dir()) && Math.abs(f1.plane() - f2.plane()) < 1e-4F) {
                    float oa = Math.min(f1.a1(), f2.a1()) - Math.max(f1.a0(), f2.a0());
                    float ob = Math.min(f1.b1(), f2.b1()) - Math.max(f1.b0(), f2.b0());
                    assertFalse(oa > 1e-4F && ob > 1e-4F,
                            "存在同向共面重叠（Z-fighting 风险）: " + f1.element() + " vs " + f2.element() + " @" + f1.dir());
                }
            }
        }
    }

    @Test
    void measuredBoundsShrinkOversizedRendererModelIntoSlot() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector();
        VertexConsumer quads = collector.consumerForMode(VertexFormat.Mode.QUADS);
        // 模拟渲染器内部放大与偏心（如冰封蟹等 Boss：碰撞箱 1x1，真实模型 10x5x9 且腿部低于 y=0）
        Matrix4f bossTransform = new Matrix4f().translate(1.0F, 2.0F, -0.5F).scale(5.0F, 2.5F, 4.5F);
        emitQuad(quads, bossTransform, -1F, -1F, -1F, 1F, -1F, -1F, 1F, 1F, -1F, -1F, 1F, -1F, 255);
        emitQuad(quads, bossTransform, -1F, -1F, 1F, 1F, -1F, 1F, 1F, 1F, 1F, -1F, 1F, 1F, 255);

        MobModelPreview.Bounds bounds = collector.build();
        assertNotNull(bounds);
        assertEquals(-4.0, bounds.minX(), 1e-4);
        assertEquals(6.0, bounds.maxX(), 1e-4);
        assertEquals(-0.5, bounds.minY(), 1e-4);
        assertEquals(4.5, bounds.maxY(), 1e-4);
        assertEquals(-5.0, bounds.minZ(), 1e-4);
        assertEquals(4.0, bounds.maxZ(), 1e-4);

        PoseStack caller = new PoseStack();
        caller.translate(-0.5F, -0.5F, -0.5F);
        PoseStack fitted = MobModelPreview.itemPose(caller, bounds, 1.0F, 1.0F);
        Vector3f center = fitted.last().pose().transformPosition(
                new Vector3f((float) bounds.centerX(), (float) bounds.centerY(), (float) bounds.centerZ()));
        assertEquals(0.0F, center.length(), 1e-4F, "模型视觉中心应对齐物品槽位中心");

        float[] xs = {(float) bounds.minX(), (float) bounds.maxX()};
        float[] ys = {(float) bounds.minY(), (float) bounds.maxY()};
        float[] zs = {(float) bounds.minZ(), (float) bounds.maxZ()};
        for (float x : xs) {
            for (float y : ys) {
                for (float z : zs) {
                    Vector3f corner = fitted.last().pose().transformPosition(new Vector3f(x, y, z));
                    assertTrue(Math.abs(corner.x) <= 0.3401F, "X 超出槽位宽度上限: " + corner.x);
                    assertTrue(Math.abs(corner.y) <= 0.3801F, "Y 超出槽位高度上限: " + corner.y);
                    assertTrue(Math.abs(corner.z) <= 0.3401F, "Z 超出槽位纵深上限: " + corner.z);
                }
            }
        }
    }

    @Test
    void placedPoseAlignsVisualBottomAndSupportsAllDisplayStyles() {
        MobModelPreview.Bounds bounds = new MobModelPreview.Bounds(-4.0, -0.5, -5.0, 6.0, 4.5, 4.0);
        PoseStack origin = new PoseStack();

        for (DollDisplayStyle style : new DollDisplayStyle[]{DollDisplayStyle.NORMAL, DollDisplayStyle.MINI, DollDisplayStyle.BIG}) {
            PoseStack placed = MobModelPreview.placedPose(origin, bounds, 1.0F, 1.0F, style);
            Vector3f bottomCenter = placed.last().pose().transformPosition(
                    new Vector3f((float) bounds.centerX(), (float) bounds.minY(), (float) bounds.centerZ()));
            assertEquals(0.0F, bottomCenter.x, 1e-4F);
            assertEquals(0.0F, bottomCenter.y, 1e-4F, "模型最低点应紧贴底座顶面");
            assertEquals(0.0F, bottomCenter.z, 1e-4F);

            Vector3f topCorner = placed.last().pose().transformPosition(
                    new Vector3f((float) bounds.maxX(), (float) bounds.maxY(), (float) bounds.maxZ()));
            assertTrue(Math.abs(topCorner.x) <= 0.3401F * style.scale());
            assertTrue(topCorner.y <= 0.7601F * style.scale());
            assertTrue(Math.abs(topCorner.z) <= 0.3401F * style.scale());
        }

        PoseStack upsideDown = MobModelPreview.placedPose(origin, bounds, 1.0F, 1.0F, DollDisplayStyle.UPSIDE_DOWN);
        Vector3f topCenter = upsideDown.last().pose().transformPosition(
                new Vector3f((float) bounds.centerX(), (float) bounds.maxY(), (float) bounds.centerZ()));
        Vector3f bottomCenter = upsideDown.last().pose().transformPosition(
                new Vector3f((float) bounds.centerX(), (float) bounds.minY(), (float) bounds.centerZ()));
        assertEquals(0.0F, topCenter.x, 1e-4F);
        assertEquals(0.0F, topCenter.y, 1e-4F, "倒立摆放时最高点应贴合底座顶面");
        assertEquals(0.0F, topCenter.z, 1e-4F);
        assertEquals(0.0F, bottomCenter.x, 1e-4F);
        assertTrue(bottomCenter.y > 0.0F && bottomCenter.y <= 0.7601F);
    }

    @Test
    void boundsCollectorIgnoresHiddenZeroAlphaDegenerateAndOutOfRangeGeometry() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector();
        VertexConsumer quads = collector.consumerForMode(VertexFormat.Mode.QUADS);

        // 正常可见面：2x2，位于 [-1, 1] x [0, 2] x [0, 0]
        emitQuad(quads, null, -1F, 0F, 0F, 1F, 0F, 0F, 1F, 2F, 0F, -1F, 2F, 0F, 255);

        // 全透明隐藏特效面（color alpha=0）：不应撑大包围盒
        emitQuad(quads, null, -20F, -20F, 0F, 20F, -20F, 0F, 20F, 20F, 0F, -20F, 20F, 0F, 0);

        // 14 参快路径全透明面（GeckoLib / ModelPart 常用路径）：不应撑大包围盒
        quads.vertex(-30F, -30F, 0F, 1F, 1F, 1F, 0F, 0F, 0F, 0, 0, 0F, 0F, 1F);
        quads.vertex(30F, -30F, 0F, 1F, 1F, 1F, 0F, 0F, 0F, 0, 0, 0F, 0F, 1F);
        quads.vertex(30F, 30F, 0F, 1F, 1F, 1F, 0F, 0F, 0F, 0, 0, 0F, 0F, 1F);
        quads.vertex(-30F, 30F, 0F, 1F, 1F, 1F, 0F, 0F, 0F, 0, 0, 0F, 0F, 1F);

        // defaultColor alpha=0 隐藏面
        quads.defaultColor(255, 255, 255, 0);
        emitQuad(quads, null, -25F, 0F, 0F, 25F, 0F, 0F, 25F, 25F, 0F, -25F, 25F, 0F, 255);
        quads.unsetDefaultColor();

        // 缩放到 (0, 0, 0) 的隐藏特效骨骼（零面积退化面）
        emitQuad(quads, null, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 50F, 255);

        // 超界世界坐标 / NaN 脏数据
        emitQuad(quads, null, 1000F, 64F, -500F, 1002F, 64F, -500F, 1002F, 66F, -500F, 1000F, 66F, -500F, 255);
        emitQuad(quads, null, Float.NaN, 0F, 0F, 1F, 0F, 0F, 1F, 1F, 0F, 0F, 1F, 0F, 255);

        MobModelPreview.Bounds bounds = collector.build();
        assertNotNull(bounds);
        assertEquals(-1.0, bounds.minX(), 1e-4);
        assertEquals(1.0, bounds.maxX(), 1e-4);
        assertEquals(0.0, bounds.minY(), 1e-4);
        assertEquals(2.0, bounds.maxY(), 1e-4);
        assertEquals(0.0, bounds.minZ(), 1e-4);
        assertEquals(0.0, bounds.maxZ(), 1e-4);

        collector.reset();
        assertNull(collector.build());
    }

    @Test
    void boundsCollectorSupportsPolygonModesAndFiltersNonBodyRenderTypes() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector();

        // TRIANGLES
        VertexConsumer tris = collector.consumerForMode(VertexFormat.Mode.TRIANGLES);
        tris.vertex(0, 0, 0).color(255, 255, 255, 255).endVertex();
        tris.vertex(2, 0, 0).color(255, 255, 255, 255).endVertex();
        tris.vertex(0, 3, 0).color(255, 255, 255, 255).endVertex();

        // TRIANGLE_STRIP 扩展到 z = 4
        VertexConsumer strip = collector.consumerForMode(VertexFormat.Mode.TRIANGLE_STRIP);
        strip.vertex(0, 0, 0).endVertex();
        strip.vertex(1, 0, 0).endVertex();
        strip.vertex(0, 1, 2).endVertex();
        strip.vertex(1, 1, 4).endVertex();

        // TRIANGLE_FAN 扩展到 x = -3
        VertexConsumer fan = collector.consumerForMode(VertexFormat.Mode.TRIANGLE_FAN);
        fan.vertex(0, 0, 0).endVertex();
        fan.vertex(0, 1, 0).endVertex();
        fan.vertex(-2, 1, 0).endVertex();
        fan.vertex(-3, 0, 0).endVertex();

        // 线框模式应被忽略
        VertexConsumer lines = collector.consumerForMode(VertexFormat.Mode.LINES);
        lines.vertex(-50, -50, -50).endVertex();
        lines.vertex(50, 50, 50).endVertex();

        // 退化单边但面积有效的三角形-四边形（v2 == v3，常见于块状鳍/尖刺）应被保留
        VertexConsumer quads = collector.consumerForMode(VertexFormat.Mode.QUADS);
        emitQuad(quads, null, 0F, 0F, 0F, 0F, 4F, 0F, 0F, 4F, -2F, 0F, 4F, -2F, 255);

        MobModelPreview.Bounds bounds = collector.build();
        assertNotNull(bounds);
        assertEquals(-3.0, bounds.minX(), 1e-4);
        assertEquals(2.0, bounds.maxX(), 1e-4);
        assertEquals(0.0, bounds.minY(), 1e-4);
        assertEquals(4.0, bounds.maxY(), 1e-4);
        assertEquals(-2.0, bounds.minZ(), 1e-4);
        assertEquals(4.0, bounds.maxZ(), 1e-4);

        assertTrue(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[text_see_through:foo]")));
        assertTrue(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[entity_shadow:foo]")));
        assertTrue(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[beacon_beam:foo]")));
        assertTrue(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[debug_filled_box]")));
        assertFalse(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[entity_cutout_no_cull:foo]")));
        assertFalse(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[entity_translucent:foo]")));
        assertFalse(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[eyes:foo]")));
        assertFalse(MobModelBoundsCollector.isIgnoredRenderTypeName(
                MobModelBoundsCollector.extractRenderTypeName("RenderType[yuusha_ice_glow:foo]")));
    }

    @Test
    void hitboxFloorPreventsOverscalingTinyMeasuredGeometryAndFallbackHandlesCullingBox() {
        // 若实体入场渐变或只渲染出微小眼睛，不能被错误放大到超过碰撞箱上限
        MobModelPreview.Bounds tinyEye = new MobModelPreview.Bounds(-0.05, 1.5, -0.05, 0.05, 1.6, 0.05);
        assertEquals(0.34F, MobModelPreview.scaleForBounds(tinyEye, 2.0, 2.0), 1e-4F);

        // 无顶点探针结果时，合理范围内的 culling box 参与兜底缩放
        MobModelPreview.Bounds fromCulling = MobModelPreview.resolveBounds(
                null, 1.0, 1.0, new AABB(-4.0, 0.0, -4.0, 4.0, 3.0, 4.0));
        assertEquals(8.0, fromCulling.spanX(), 1e-4);
        assertEquals(3.0, fromCulling.spanY(), 1e-4);
        assertEquals(0.68F / 8.0F, MobModelPreview.scaleForBounds(fromCulling, 1.0, 1.0), 1e-4F);

        // 超大（如 inflate(64)）或非法 culling box 应安全退回碰撞箱，避免缩成不可见噪点
        MobModelPreview.Bounds hugeCulling = MobModelPreview.resolveBounds(
                null, 1.0, 1.0, new AABB(-64.0, -64.0, -64.0, 64.0, 64.0, 64.0));
        assertEquals(1.0, hugeCulling.spanX(), 1e-4);
        assertEquals(1.0, hugeCulling.spanY(), 1e-4);
    }

    @Test
    void itemDisplayContextRoutingBakesHighVolumeContextsAndKeepsHeldAndShowcaseLive() {
        // High-volume item contexts use baked static 3D mesh replay
        assertTrue(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.GUI, false));
        assertTrue(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.GROUND, false));
        assertTrue(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.FIXED, false));

        // Showcase live-preview scope overrides GUI (e.g., GooseBookScreen right-hand rotating gallery)
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.GUI, true));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.GROUND, true));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.FIXED, true));

        // Held-in-hand / worn / unknown contexts always stay live
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.FIRST_PERSON_LEFT_HAND, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.FIRST_PERSON_RIGHT_HAND, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.THIRD_PERSON_LEFT_HAND, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.HEAD, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(ItemDisplayContext.NONE, false));
        assertFalse(MobModelDollRenderer.shouldUseBakedMeshForItem(null, false));
    }

    @Test
    void liveItemPreviewScopeSupportsNestingExceptionSafetyAndClampedPop() {
        assertFalse(MobModelDollRenderer.isLiveItemPreviewActive());
        MobModelDollRenderer.popLiveItemPreview(); // extra pop must not underflow
        assertFalse(MobModelDollRenderer.isLiveItemPreviewActive());

        MobModelDollRenderer.pushLiveItemPreview();
        try {
            assertTrue(MobModelDollRenderer.isLiveItemPreviewActive());
            MobModelDollRenderer.pushLiveItemPreview();
            try {
                assertTrue(MobModelDollRenderer.isLiveItemPreviewActive());
                throw new IllegalStateException("simulated showcase exception");
            } catch (IllegalStateException ignored) {
                // expected
            } finally {
                MobModelDollRenderer.popLiveItemPreview();
            }
            assertTrue(MobModelDollRenderer.isLiveItemPreviewActive(), "外层作用域在嵌套异常后仍应有效");
        } finally {
            MobModelDollRenderer.popLiveItemPreview();
        }
        assertFalse(MobModelDollRenderer.isLiveItemPreviewActive(), "退出最外层后必须恢复为非实时模式");
    }

    @Test
    void placedPedestalDistanceRoutingKeepsNearbyLiveAndBakesDistantWithNullSafety() {
        BlockPos pedestal = new BlockPos(10, 64, 20);
        // Pedestal center is (10.5, 64.5, 20.5)
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(null, pedestal));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(10.5, 64.5, 20.5), null));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(Double.NaN, 64.5, 20.5), pedestal));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(Double.POSITIVE_INFINITY, 64.5, 20.5), pedestal));

        // <= 10.0 blocks (including exact boundary 10.0, distanceSqr == 100.0) stays live
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(10.5, 64.5, 20.5), pedestal));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(15.5, 64.5, 20.5), pedestal));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(20.5, 64.5, 20.5), pedestal));
        assertFalse(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(15.5, 69.5, 25.5), pedestal)); // 5^2*3 = 75 <= 100

        // > 10.0 blocks switches to baked static 3D mesh replay
        assertTrue(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(20.51, 64.5, 20.5), pedestal));
        assertTrue(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(16.5, 70.5, 26.5), pedestal)); // 6^2*3 = 108 > 100
        assertTrue(MobModelDollBlockEntityRenderer.shouldUseBakedMeshForDistance(new Vec3(40.5, 64.5, 20.5), pedestal));
    }

    @Test
    void bakedMeshCacheEnforcesByteAndEntryBudgetsWithoutCounterDrift() {
        record SizedItem(String tag, long bytes) {}
        MobModelDollRenderer.BakedMeshCache<SizedItem> cache =
                new MobModelDollRenderer.BakedMeshCache<>(100L, 4, SizedItem::bytes);

        ResourceLocation aId = ResourceLocation.fromNamespaceAndPath("test", "alpha");
        ResourceLocation bId = ResourceLocation.fromNamespaceAndPath("test", "beta");
        ResourceLocation cId = ResourceLocation.fromNamespaceAndPath("test", "gamma");
        MobModelDollRenderer.MeshKey aItem = new MobModelDollRenderer.MeshKey(aId, false);
        MobModelDollRenderer.MeshKey aPlaced = new MobModelDollRenderer.MeshKey(aId, true);
        MobModelDollRenderer.MeshKey bItem = new MobModelDollRenderer.MeshKey(bId, false);
        MobModelDollRenderer.MeshKey cItem = new MobModelDollRenderer.MeshKey(cId, false);

        assertTrue(cache.put(aItem, new SizedItem("a-item", 40L)));
        assertTrue(cache.put(bItem, new SizedItem("b-item", 50L)));
        assertEquals(90L, cache.totalBytes());
        assertEquals(2, cache.size());

        // Touch aItem so bItem becomes least-recently-used; inserting 60L must evict bItem only
        assertNotNull(cache.get(aItem));
        assertTrue(cache.put(cItem, new SizedItem("c-item", 60L)));
        assertNotNull(cache.get(aItem), "近期访问过的条目应保留");
        assertNull(cache.get(bItem), "最久未用的条目应按字节预算被淘汰");
        assertNotNull(cache.get(cItem));
        assertEquals(100L, cache.totalBytes());
        assertEquals(2, cache.size());

        // Overwriting an existing key adjusts totalBytes cleanly without evicting unrelated entries
        assertTrue(cache.put(cItem, new SizedItem("c-smaller", 30L)));
        assertEquals(70L, cache.totalBytes());
        assertNotNull(cache.get(aItem));

        // Oversized entry (> maxBytes) is rejected without wiping healthy cached entries, but clears stale same-key entry
        assertFalse(cache.put(bItem, new SizedItem("too-big", 120L)));
        assertEquals(70L, cache.totalBytes());
        assertNotNull(cache.get(aItem));
        assertNotNull(cache.get(cItem));

        assertFalse(cache.put(cItem, new SizedItem("c-too-big", 150L)));
        assertNull(cache.get(cItem));
        assertEquals(40L, cache.totalBytes());

        // removeEntity removes both item and placed variants and updates totalBytes accurately
        assertTrue(cache.put(aPlaced, new SizedItem("a-placed", 25L)));
        assertEquals(65L, cache.totalBytes());
        cache.removeEntity(aId);
        assertNull(cache.get(aItem));
        assertNull(cache.get(aPlaced));
        assertEquals(0L, cache.totalBytes());
        assertEquals(0, cache.size());

        // Entry cap evicts eldest even when byte budget is not reached, and negative size is clamped to 0
        MobModelDollRenderer.BakedMeshCache<SizedItem> entryCapped =
                new MobModelDollRenderer.BakedMeshCache<>(10_000L, 2, SizedItem::bytes);
        assertTrue(entryCapped.put(aItem, new SizedItem("neg", -50L)));
        assertEquals(0L, entryCapped.totalBytes());
        assertTrue(entryCapped.put(bItem, new SizedItem("b", 10L)));
        assertTrue(entryCapped.put(cItem, new SizedItem("c", 20L)));
        assertNull(entryCapped.get(aItem));
        assertEquals(2, entryCapped.size());
        assertEquals(30L, entryCapped.totalBytes());

        entryCapped.clear();
        assertEquals(0, entryCapped.size());
        assertEquals(0L, entryCapped.totalBytes());
    }

    @Test
    void failedMeshReplayClearsBadMeshMarksFailedAndAllowsCleanLiveFallback() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType body = testQuadRenderType("RenderType[entity_cutout_no_cull:fallback_test]");
        emitLitQuad(collector.getBuffer(body), 0F, 0F, 1F, 1F, MobModelBoundsCollector.PROBE_LIGHT);
        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);

        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("test", "broken_replay_mob");
        MobModelDollRenderer.MeshKey key = new MobModelDollRenderer.MeshKey(id, false);
        MobModelDollRenderer.BakedEntry entry = new MobModelDollRenderer.BakedEntry(mesh, bounds, 1.0F, 1.0F);
        MobModelDollRenderer.BakedMeshCache<MobModelDollRenderer.BakedEntry> cache =
                new MobModelDollRenderer.BakedMeshCache<>(MobModelDollRenderer.MAX_BAKED_MESH_BYTES, 16,
                        e -> e.mesh().estimatedBytes());
        Map<MobModelDollRenderer.MeshKey, Boolean> failed = new LinkedHashMap<>();

        // Happy path succeeds and keeps mesh cached
        assertTrue(cache.put(key, entry));
        assertEquals(mesh.estimatedBytes(), cache.totalBytes());
        List<ReplayedVertex> recorded = new ArrayList<>();
        MultiBufferSource okBuffers = rt -> new SimpleRecordingConsumer(recorded);
        assertTrue(MobModelDollRenderer.tryReplayMesh(
                key, mesh, new PoseStack(), okBuffers, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, cache, failed));
        assertEquals(4, recorded.size());
        assertNotNull(cache.get(key));
        assertTrue(failed.isEmpty());

        // RuntimeException during replay clears the bad mesh, resets totalBytes, records failed key, and returns false
        MultiBufferSource throwingBuffers = rt -> {
            throw new IllegalStateException("simulated broken modded RenderType replay");
        };
        assertFalse(MobModelDollRenderer.tryReplayMesh(
                key, mesh, new PoseStack(), throwingBuffers, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, cache, failed));
        assertNull(cache.get(key), "重放失败的坏网格必须立即从缓存清除");
        assertEquals(0L, cache.totalBytes(), "清除坏网格后字节计数必须精确回退");
        assertTrue(failed.containsKey(key), "重放失败后应标记该变体避免反复烘焙");

        // LinkageError during replay is also caught cleanly without leaking mesh bytes
        MobModelDollRenderer.MeshKey placedKey = new MobModelDollRenderer.MeshKey(id, true);
        assertTrue(cache.put(placedKey, entry));
        MultiBufferSource linkageErrorBuffers = rt -> {
            throw new NoSuchMethodError("simulated modded shader hook ABI mismatch");
        };
        assertFalse(MobModelDollRenderer.tryReplayMesh(
                placedKey, mesh, new PoseStack(), linkageErrorBuffers, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, cache, failed));
        assertNull(cache.get(placedKey));
        assertEquals(0L, cache.totalBytes());
        assertTrue(failed.containsKey(placedKey));

        // Guard against buggy 0 overlay (which would sample white flash) while passing valid overlays through
        assertEquals(OverlayTexture.NO_OVERLAY, MobModelDollRenderer.resolveReplayOverlay(0));
        assertEquals(OverlayTexture.NO_OVERLAY, MobModelDollRenderer.resolveReplayOverlay(OverlayTexture.NO_OVERLAY));
        int hurtOverlay = OverlayTexture.pack(0, OverlayTexture.RED_OVERLAY_V);
        assertEquals(hurtOverlay, MobModelDollRenderer.resolveReplayOverlay(hurtOverlay));

        // clearCache() is safe to call standalone on level change / resource reload
        MobModelDollRenderer.clearCache();
    }

    @Test
    void evictedBakedMeshCanRebakeWithPerTickThrottleAndMarksUnbakeableOnce() {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath("test", "evicted_boss");
        MobModelDollRenderer.MeshKey itemKey = new MobModelDollRenderer.MeshKey(id, false);
        MobModelDollRenderer.CachedPreview cached = new MobModelDollRenderer.CachedPreview(null);
        MobModelPreview.Bounds bounds = new MobModelPreview.Bounds(-1.0, 0.0, -1.0, 1.0, 2.0, 1.0);
        cached.recordProbe(false, 10L, bounds);
        Map<MobModelDollRenderer.MeshKey, Boolean> failed = new LinkedHashMap<>();

        // 静态网格被 LRU 淘汰后，在 preferBakedMesh 场景允许按需重烘，且同刻仅允许一次
        assertFalse(MobModelDollRenderer.shouldRebakeEvictedMesh(false, itemKey, cached, false, 11L, failed));
        assertTrue(MobModelDollRenderer.shouldRebakeEvictedMesh(true, itemKey, cached, false, 11L, failed));
        cached.recordRebakeAttempt(false, 11L);
        assertFalse(MobModelDollRenderer.shouldRebakeEvictedMesh(true, itemKey, cached, false, 11L, failed),
                "同一游戏刻内不得对多个槽位反复触发重烘");
        assertTrue(MobModelDollRenderer.shouldRebakeEvictedMesh(true, itemKey, cached, false, 12L, failed),
                "下一游戏刻允许再次尝试重烘");

        // 烘焙返回 null 或超出缓存上限时，写入 failedMeshes 阻止后续反复探针
        MobModelDollRenderer.BakedMeshCache<MobModelDollRenderer.BakedEntry> tinyCache =
                new MobModelDollRenderer.BakedMeshCache<>(16L, 4, e -> e.mesh().estimatedBytes());
        assertNull(MobModelDollRenderer.cacheBakedMesh(itemKey, null, bounds, 1.0F, 2.0F, tinyCache, failed));
        assertTrue(failed.containsKey(itemKey));
        assertFalse(MobModelDollRenderer.shouldRebakeEvictedMesh(true, itemKey, cached, false, 13L, failed));

        // 有效网格超出全局字节上限时同样标记为不可烘焙，不污染缓存
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = testQuadRenderType("RenderType[entity_solid:oversized]");
        emitLitQuad(collector.getBuffer(rt), 0F, 0F, 1F, 1F, MobModelBoundsCollector.PROBE_LIGHT);
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(mesh);
        MobModelDollRenderer.MeshKey placedKey = new MobModelDollRenderer.MeshKey(id, true);
        assertNull(MobModelDollRenderer.cacheBakedMesh(placedKey, mesh, bounds, 1.0F, 2.0F, tinyCache, failed));
        assertTrue(failed.containsKey(placedKey));
        assertEquals(0, tinyCache.size());

        // 预算充足时重烘入库成功并返回可回放网格
        MobModelDollRenderer.BakedMeshCache<MobModelDollRenderer.BakedEntry> normalCache =
                new MobModelDollRenderer.BakedMeshCache<>(MobModelDollRenderer.MAX_BAKED_MESH_BYTES, 16,
                        e -> e.mesh().estimatedBytes());
        Map<MobModelDollRenderer.MeshKey, Boolean> freshFailed = new LinkedHashMap<>();
        assertSame(mesh, MobModelDollRenderer.cacheBakedMesh(itemKey, mesh, bounds, 1.0F, 2.0F, normalCache, freshFailed));
        assertNotNull(normalCache.get(itemKey));
        assertTrue(freshFailed.isEmpty());
    }

    @Test
    void singlePassProbeAndReplayPreserveEmissiveLightingAndBoundsUnderItemAndUpsideDownPlacedPoses() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType body = testQuadRenderType("RenderType[entity_cutout_no_cull:boss_body]");
        RenderType eyes = testQuadRenderType("RenderType[eyes:boss_eyes]");

        // Normal body quad probed with PROBE_LIGHT = 0, oversized 4x4 model
        emitLitQuad(collector.getBuffer(body), -2F, 0F, 2F, 4F, MobModelBoundsCollector.PROBE_LIGHT);
        // Emissive eyes quad at FULL_BRIGHT
        emitLitQuad(collector.getBuffer(eyes), -0.5F, 3.0F, 0.5F, 3.5F, LightTexture.FULL_BRIGHT);

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        collector.reset();
        assertNotNull(bounds);
        assertNotNull(mesh);

        // Replay in UPSIDE_DOWN placed pose under dim world lighting
        int dimWorldLight = LightTexture.pack(3, 6);
        PoseStack upsideDown = MobModelPreview.placedPose(new PoseStack(), bounds, 1.0, 1.0, DollDisplayStyle.UPSIDE_DOWN);
        Map<RenderType, List<ReplayedVertex>> captured = new LinkedHashMap<>();
        MultiBufferSource recorder = rt -> new SimpleRecordingConsumer(
                captured.computeIfAbsent(rt, ignored -> new ArrayList<>()));

        mesh.render(upsideDown, recorder, dimWorldLight, OverlayTexture.NO_OVERLAY);

        List<ReplayedVertex> bodyVerts = captured.get(body);
        List<ReplayedVertex> eyeVerts = captured.get(eyes);
        assertNotNull(bodyVerts);
        assertNotNull(eyeVerts);
        assertEquals(4, bodyVerts.size());
        assertEquals(4, eyeVerts.size());

        // Body inherits dim world light; emissive eyes stay FULL_BRIGHT; normals remain unit length
        for (ReplayedVertex v : bodyVerts) {
            assertEquals(dimWorldLight, v.light());
            assertEquals(OverlayTexture.NO_OVERLAY, v.overlay());
            float nLen = (float) Math.sqrt(v.nx() * v.nx() + v.ny() * v.ny() + v.nz() * v.nz());
            assertEquals(1.0F, nLen, 1e-4F);
            assertTrue(v.y() >= -1e-4F && v.y() <= 0.7601F, "倒立摆放应位于底座顶面之上且不超高: y=" + v.y());
        }
        for (ReplayedVertex v : eyeVerts) {
            assertEquals(LightTexture.FULL_BRIGHT, v.light());
        }

        // Also replay in GUI item pose with FULL_BRIGHT and verify all replayed vertices fit the slot
        PoseStack caller = new PoseStack();
        caller.translate(-0.5F, -0.5F, -0.5F);
        PoseStack itemPose = MobModelPreview.itemPose(caller, bounds, 1.0, 1.0);
        Map<RenderType, List<ReplayedVertex>> itemCaptured = new LinkedHashMap<>();
        mesh.render(itemPose, rt -> new SimpleRecordingConsumer(
                itemCaptured.computeIfAbsent(rt, ignored -> new ArrayList<>())),
                LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        for (ReplayedVertex v : itemCaptured.get(body)) {
            assertEquals(LightTexture.FULL_BRIGHT, v.light());
            assertTrue(Math.abs(v.x()) <= 0.3401F && Math.abs(v.y()) <= 0.3801F && Math.abs(v.z()) <= 0.3401F);
        }
    }

    private record ReplayedVertex(float x, float y, float z, int light, int overlay, float nx, float ny, float nz) {}

    private static RenderType testQuadRenderType(String name) {
        return new RenderType(name, null, VertexFormat.Mode.QUADS, 256, false, false, () -> {}, () -> {}) {};
    }

    private static void emitLitQuad(VertexConsumer vc, float x0, float y0, float x1, float y1, int light) {
        vc.vertex(x0, y0, 0F).color(255, 255, 255, 255).uv(0F, 1F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x1, y0, 0F).color(255, 255, 255, 255).uv(1F, 1F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x1, y1, 0F).color(255, 255, 255, 255).uv(1F, 0F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x0, y1, 0F).color(255, 255, 255, 255).uv(0F, 0F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
    }

    private static final class SimpleRecordingConsumer implements VertexConsumer {
        private final List<ReplayedVertex> out;

        SimpleRecordingConsumer(List<ReplayedVertex> out) {
            this.out = out;
        }

        @Override
        public void vertex(float x, float y, float z, float r, float g, float b, float a,
                           float u, float v, int overlay, int light, float nx, float ny, float nz) {
            out.add(new ReplayedVertex(x, y, z, light, overlay, nx, ny, nz));
        }

        @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
        @Override public VertexConsumer color(int r, int g, int b, int a) { return this; }
        @Override public VertexConsumer uv(float u, float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public void endVertex() {}
        @Override public void defaultColor(int r, int g, int b, int a) {}
        @Override public void unsetDefaultColor() {}
    }

    private static void emitQuad(VertexConsumer consumer, Matrix4f matrix,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 float x2, float y2, float z2,
                                 float x3, float y3, float z3, int alpha) {
        emitVertex(consumer, matrix, x0, y0, z0, alpha);
        emitVertex(consumer, matrix, x1, y1, z1, alpha);
        emitVertex(consumer, matrix, x2, y2, z2, alpha);
        emitVertex(consumer, matrix, x3, y3, z3, alpha);
    }

    private static void emitVertex(VertexConsumer consumer, Matrix4f matrix,
                                   float x, float y, float z, int alpha) {
        if (matrix != null) consumer.vertex(matrix, x, y, z);
        else consumer.vertex(x, y, z);
        consumer.color(255, 255, 255, alpha).uv(0F, 0F).overlayCoords(0).uv2(0).normal(0F, 1F, 0F).endVertex();
    }
}
