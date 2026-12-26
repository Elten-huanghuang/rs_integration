package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.google.common.collect.ImmutableMap;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vertex.VertexMultiConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobModelMeshTest extends BootstrapTest {
    private static final int OVERLAY_HURT = OverlayTexture.pack(0, OverlayTexture.RED_OVERLAY_V);

    private record RecordedVertex(
            float x, float y, float z,
            float r, float g, float b, float a,
            float u, float v,
            int overlay, int light,
            float nx, float ny, float nz
    ) {}

    private static final class RecordingBufferSource implements MultiBufferSource {
        final List<RenderType> requestedOrder = new ArrayList<>();
        final Map<RenderType, List<RecordedVertex>> verticesByType = new LinkedHashMap<>();

        @Override
        public VertexConsumer getBuffer(RenderType renderType) {
            requestedOrder.add(renderType);
            List<RecordedVertex> list = verticesByType.computeIfAbsent(renderType, k -> new ArrayList<>());
            return new RecordingConsumer(list);
        }
    }

    private static final class RecordingConsumer implements VertexConsumer {
        private final List<RecordedVertex> out;
        private float px, py, pz;
        private float r = 1F, g = 1F, b = 1F, a = 1F;
        private float u, v;
        private int overlay = OverlayTexture.NO_OVERLAY;
        private int light;
        private float nx, ny = 1F, nz;

        RecordingConsumer(List<RecordedVertex> out) {
            this.out = out;
        }

        @Override
        public void vertex(float x, float y, float z, float red, float green, float blue, float alpha,
                           float texU, float texV, int overlayUV, int lightmapUV,
                           float normalX, float normalY, float normalZ) {
            out.add(new RecordedVertex(x, y, z, red, green, blue, alpha, texU, texV,
                    overlayUV, lightmapUV, normalX, normalY, normalZ));
        }

        @Override public VertexConsumer vertex(double x, double y, double z) { px = (float) x; py = (float) y; pz = (float) z; return this; }
        @Override public VertexConsumer color(int red, int green, int blue, int alpha) { r = red / 255F; g = green / 255F; b = blue / 255F; a = alpha / 255F; return this; }
        @Override public VertexConsumer uv(float u, float v) { this.u = u; this.v = v; return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { this.overlay = (u & 0xFFFF) | ((v & 0xFFFF) << 16); return this; }
        @Override public VertexConsumer uv2(int u, int v) { this.light = (u & 0xFFFF) | ((v & 0xFFFF) << 16); return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { nx = x; ny = y; nz = z; return this; }
        @Override public void endVertex() { out.add(new RecordedVertex(px, py, pz, r, g, b, a, u, v, overlay, light, nx, ny, nz)); }
        @Override public void defaultColor(int red, int green, int blue, int alpha) {}
        @Override public void unsetDefaultColor() {}
    }

    private static RenderType stubRenderType(String name, VertexFormat.Mode mode, boolean outline) {
        return stubRenderType(name, null, mode, outline);
    }

    private static RenderType stubRenderType(String name, VertexFormat format, VertexFormat.Mode mode, boolean outline) {
        return new RenderType(name, format, mode, 256, false, false, () -> {}, () -> {}) {
            @Override
            public boolean isOutline() {
                return outline;
            }
        };
    }

    private static RenderType quadType(String name) {
        return stubRenderType(name, VertexFormat.Mode.QUADS, false);
    }

    private static RenderType triType(String name) {
        return stubRenderType(name, VertexFormat.Mode.TRIANGLES, false);
    }

    @Test
    void fluentAndFastPathsCaptureAndReplayFullVertexAttributesIncludingColorBeforeVertex() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType body = quadType("RenderType[entity_cutout_no_cull:body]");
        VertexConsumer vc = collector.getBuffer(body);

        // Quad 1: fluent path with Matrix4f, Matrix3f, all color overloads, uv2(u,v) & uv2(packed), and color-before-vertex ordering
        Matrix4f poseMat = new Matrix4f().translate(1.0F, 2.0F, 3.0F);
        Matrix3f rot90Y = new Matrix3f().rotationY((float) (Math.PI * 0.5));
        // v0: color BEFORE vertex + uv2(u, v)
        vc.color(12, 34, 56, 200).uv(0.1F, 0.2F).uv2(0, 0).normal(rot90Y, 0F, 0F, 1F).vertex(poseMat, 0F, 0F, 0F).endVertex();
        // v1: float color + uv2(packed)
        vc.vertex(poseMat, 1F, 0F, 0F).color(0.5F, 0.25F, 0.75F, 1.0F).uv(0.9F, 0.2F).uv2(MobModelBoundsCollector.PROBE_LIGHT).normal(rot90Y, 0F, 0F, 1F).endVertex();
        // v2: packed ARGB color
        vc.vertex(poseMat, 1F, 1F, 0F).color(0x80AABBCC).uv(0.9F, 0.8F).uv2(0).normal(0F, 1F, 0F).endVertex();
        // v3: default white color (no color call!) + non-unit normal (0, 3, 4)
        vc.vertex(poseMat, 0F, 1F, 0F).uv(0.1F, 0.8F).normal(0F, 3F, 4F).endVertex();

        // Quad 2: 14-arg fast path (standard GeckoLib / ModelPart hot path)
        vc.vertex(-1F, 0F, 0F, 0.2F, 0.4F, 0.6F, 0.8F, 0.25F, 0.75F, OVERLAY_HURT, LightTexture.FULL_BRIGHT, 0F, 0F, -2F);
        vc.vertex(0F, 0F, 0F, 0.2F, 0.4F, 0.6F, 0.8F, 0.5F, 0.75F, OVERLAY_HURT, LightTexture.FULL_BRIGHT, 0F, 0F, -2F);
        vc.vertex(0F, 1F, 0F, 0.2F, 0.4F, 0.6F, 0.8F, 0.5F, 0.25F, OVERLAY_HURT, LightTexture.FULL_BRIGHT, 0F, 0F, -2F);
        vc.vertex(-1F, 1F, 0F, 0.2F, 0.4F, 0.6F, 0.8F, 0.25F, 0.25F, OVERLAY_HURT, LightTexture.FULL_BRIGHT, 0F, 0F, -2F);

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);
        assertEquals(1, mesh.sectionCount());
        assertEquals(8, mesh.vertexCount());
        assertTrue(mesh.estimatedBytes() > 0);
        assertFalse(collector.isMeshAborted());

        // Resetting collector after buildMesh must not mutate the already-built immutable mesh
        collector.reset();
        assertNull(collector.build());
        assertNull(collector.buildMesh());

        RecordingBufferSource out = new RecordingBufferSource();
        int callerLight = LightTexture.pack(4, 7);
        mesh.render(new PoseStack(), out, callerLight, OverlayTexture.NO_OVERLAY);

        List<RecordedVertex> verts = out.verticesByType.get(body);
        assertNotNull(verts);
        assertEquals(8, verts.size());

        // Check v0 (color before vertex, Matrix4f translation, Matrix3f 90 deg Y rotation of (0,0,1) -> (1,0,0))
        RecordedVertex v0 = verts.get(0);
        assertEquals(1.0F, v0.x(), 1e-4F);
        assertEquals(2.0F, v0.y(), 1e-4F);
        assertEquals(3.0F, v0.z(), 1e-4F);
        assertEquals(12, (int) (v0.r() * 255.0F));
        assertEquals(34, (int) (v0.g() * 255.0F));
        assertEquals(56, (int) (v0.b() * 255.0F));
        assertEquals(200, (int) (v0.a() * 255.0F));
        assertEquals(0.1F, v0.u(), 1e-5F);
        assertEquals(0.2F, v0.v(), 1e-5F);
        assertEquals(OverlayTexture.NO_OVERLAY, v0.overlay());
        assertEquals(callerLight, v0.light());
        assertEquals(1.0F, v0.nx(), 1e-4F);
        assertEquals(0.0F, v0.ny(), 1e-4F);
        assertEquals(0.0F, v0.nz(), 1e-4F);

        // Check v2 (packed ARGB 0x80AABBCC)
        RecordedVertex v2 = verts.get(2);
        assertEquals(0xAA, (int) (v2.r() * 255.0F));
        assertEquals(0xBB, (int) (v2.g() * 255.0F));
        assertEquals(0xCC, (int) (v2.b() * 255.0F));
        assertEquals(0x80, (int) (v2.a() * 255.0F));

        // Check v3 (omitted color defaults to white, non-unit normal (0,3,4) normalized to (0,0.6,0.8))
        RecordedVertex v3 = verts.get(3);
        assertEquals(255, (int) (v3.r() * 255.0F));
        assertEquals(255, (int) (v3.a() * 255.0F));
        assertEquals(0.0F, v3.nx(), 1e-4F);
        assertEquals(0.6F, v3.ny(), 1e-4F);
        assertEquals(0.8F, v3.nz(), 1e-4F);

        // Check v4 (14-arg fast path, emissive FULL_BRIGHT preserved, caller overlay applied instead of recorded OVERLAY_HURT)
        RecordedVertex v4 = verts.get(4);
        assertEquals(-1.0F, v4.x(), 1e-4F);
        assertEquals((int) (0.2F * 255.0F), (int) (v4.r() * 255.0F));
        assertEquals((int) (0.4F * 255.0F), (int) (v4.g() * 255.0F));
        assertEquals((int) (0.6F * 255.0F), (int) (v4.b() * 255.0F));
        assertEquals((int) (0.8F * 255.0F), (int) (v4.a() * 255.0F));
        assertEquals(0.25F, v4.u(), 1e-5F);
        assertEquals(0.75F, v4.v(), 1e-5F);
        assertEquals(OverlayTexture.NO_OVERLAY, v4.overlay());
        assertEquals(LightTexture.FULL_BRIGHT, v4.light());
        assertEquals(0.0F, v4.nx(), 1e-4F);
        assertEquals(0.0F, v4.ny(), 1e-4F);
        assertEquals(-1.0F, v4.nz(), 1e-4F);
    }

    @Test
    void all256ColorByteValuesRoundTripExactlyWithoutTruncationDrift() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = quadType("RenderType[entity_solid:colors]");
        VertexConsumer vc = collector.getBuffer(rt);

        for (int c = 0; c < 256; c += 4) {
            vc.vertex(0, 0, 0).color(c, c + 1, c + 2, Math.max(1, c + 3)).endVertex();
            vc.vertex(1, 0, 0).color(c + 1, c + 2, c + 3, 255).endVertex();
            vc.vertex(1, 1, 0).color(c + 2, c + 3, c, 255).endVertex();
            vc.vertex(0, 1, 0).color(c + 3, c, c + 1, 255).endVertex();
        }

        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(mesh);

        RecordingBufferSource out = new RecordingBufferSource();
        mesh.render(new PoseStack(), out, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        List<RecordedVertex> verts = out.verticesByType.get(rt);
        assertEquals(256, verts.size());

        for (int q = 0; q < 64; q++) {
            int base = q * 4;
            RecordedVertex v0 = verts.get(base);
            assertEquals(base, (int) (v0.r() * 255.0F), "R byte drifted at " + base);
            assertEquals(base + 1, (int) (v0.g() * 255.0F), "G byte drifted at " + (base + 1));
            assertEquals(base + 2, (int) (v0.b() * 255.0F), "B byte drifted at " + (base + 2));
            assertEquals(Math.max(1, base + 3), (int) (v0.a() * 255.0F), "A byte drifted at " + (base + 3));
        }
    }

    @Test
    void probeLightingPreservesEmissiveLayersAndCombinesPerChannelMax() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType body = quadType("RenderType[entity_cutout_no_cull:mob]");
        RenderType eyes = quadType("RenderType[eyes:mob_eyes]");

        // Normal body probed with PROBE_LIGHT = 0
        emitSimpleQuad(collector.getBuffer(body), 0F, 0F, 1F, 1F, MobModelBoundsCollector.PROBE_LIGHT);
        // EyesLayer uses 15728640 = LightTexture.pack(0, 15)
        emitSimpleQuad(collector.getBuffer(eyes), 0F, 0F, 1F, 1F, 15728640);
        // Partial emissive block=10, sky=0
        emitSimpleQuad(collector.getBuffer(eyes), 0F, 0F, 1F, 1F, LightTexture.pack(10, 0));
        // Full-bright emissive
        emitSimpleQuad(collector.getBuffer(eyes), 0F, 0F, 1F, 1F, LightTexture.FULL_BRIGHT);

        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(mesh);

        // World dim ambient: block=3, sky=5
        int dimWorld = LightTexture.pack(3, 5);
        RecordingBufferSource dimOut = new RecordingBufferSource();
        mesh.render(new PoseStack(), dimOut, dimWorld, OverlayTexture.NO_OVERLAY);
        assertEquals(dimWorld, dimOut.verticesByType.get(body).get(0).light());
        assertEquals(LightTexture.pack(3, 15), dimOut.verticesByType.get(eyes).get(0).light());
        assertEquals(LightTexture.pack(10, 5), dimOut.verticesByType.get(eyes).get(4).light());
        assertEquals(LightTexture.FULL_BRIGHT, dimOut.verticesByType.get(eyes).get(8).light());

        // GUI full bright
        RecordingBufferSource guiOut = new RecordingBufferSource();
        mesh.render(new PoseStack(), guiOut, LightTexture.FULL_BRIGHT, OVERLAY_HURT);
        assertEquals(LightTexture.FULL_BRIGHT, guiOut.verticesByType.get(body).get(0).light());
        assertEquals(LightTexture.FULL_BRIGHT, guiOut.verticesByType.get(eyes).get(0).light());
        assertEquals(OVERLAY_HURT, guiOut.verticesByType.get(body).get(0).overlay());

        // Direct combineLight boundary & malformed negative value safety
        assertEquals(dimWorld, MobModelMesh.combineLight(0, dimWorld));
        assertEquals(LightTexture.FULL_BRIGHT, MobModelMesh.combineLight(-1, dimWorld));
        assertEquals(LightTexture.pack(12, 9), MobModelMesh.combineLight(LightTexture.pack(12, 2), LightTexture.pack(4, 9)));
    }

    @Test
    void defaultColorAppliesToBothPathsAndUnsetRestoresNormalColors() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = quadType("RenderType[entity_translucent:tint]");
        VertexConsumer vc = collector.getBuffer(rt);

        // defaultColor with alpha=0 hides quad from both bounds and mesh
        vc.defaultColor(255, 0, 0, 0);
        emitSimpleQuad(vc, -20F, -20F, 20F, 20F, 0);

        // defaultColor with custom RGBA overrides both fluent and 14-arg vertex colors
        vc.defaultColor(10, 20, 30, 128);
        vc.vertex(0F, 0F, 0F).color(255, 255, 255, 255).endVertex();
        vc.vertex(1F, 0F, 0F).color(255, 255, 255, 255).endVertex();
        vc.vertex(1F, 1F, 0F, 1F, 1F, 1F, 1F, 0F, 0F, 0, 0, 0F, 0F, 1F);
        vc.vertex(0F, 1F, 0F, 1F, 1F, 1F, 1F, 0F, 0F, 0, 0, 0F, 0F, 1F);
        vc.unsetDefaultColor();

        // After unsetDefaultColor, normal per-vertex color applies again
        vc.vertex(0F, 0F, 1F).color(200, 150, 100, 255).endVertex();
        vc.vertex(1F, 0F, 1F).color(200, 150, 100, 255).endVertex();
        vc.vertex(1F, 1F, 1F).color(200, 150, 100, 255).endVertex();
        vc.vertex(0F, 1F, 1F).color(200, 150, 100, 255).endVertex();

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);
        assertEquals(0.0, bounds.minX(), 1e-4);
        assertEquals(1.0, bounds.maxX(), 1e-4);
        assertEquals(8, mesh.vertexCount());

        RecordingBufferSource out = new RecordingBufferSource();
        mesh.render(new PoseStack(), out, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        List<RecordedVertex> verts = out.verticesByType.get(rt);

        for (int i = 0; i < 4; i++) {
            assertEquals(10, (int) (verts.get(i).r() * 255.0F));
            assertEquals(20, (int) (verts.get(i).g() * 255.0F));
            assertEquals(30, (int) (verts.get(i).b() * 255.0F));
            assertEquals(128, (int) (verts.get(i).a() * 255.0F));
        }
        for (int i = 4; i < 8; i++) {
            assertEquals(200, (int) (verts.get(i).r() * 255.0F));
            assertEquals(150, (int) (verts.get(i).g() * 255.0F));
            assertEquals(100, (int) (verts.get(i).b() * 255.0F));
            assertEquals(255, (int) (verts.get(i).a() * 255.0F));
        }
    }

    @Test
    void putBulkDataCapturesBakedQuadGeometryLightingAndNormals() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = quadType("RenderType[cutout:held_item]");
        VertexConsumer vc = collector.getBuffer(rt);

        // Build a valid 4-vertex BakedQuad (8 ints per vertex: x, y, z, colorABGR, u, v, light, normal)
        int[] data = new int[32];
        float[][] pos = {{0F, 0F, 0F}, {1F, 0F, 0F}, {1F, 2F, 0F}, {0F, 2F, 0F}};
        float[][] uv = {{0F, 1F}, {1F, 1F}, {1F, 0F}, {0F, 0F}};
        int bakedLight = LightTexture.pack(12, 0);
        int bakedNormal = (0 & 0xFF) | ((0 & 0xFF) << 8) | ((127 & 0xFF) << 16); // +Z
        for (int i = 0; i < 4; i++) {
            int off = i * 8;
            data[off] = Float.floatToRawIntBits(pos[i][0]);
            data[off + 1] = Float.floatToRawIntBits(pos[i][1]);
            data[off + 2] = Float.floatToRawIntBits(pos[i][2]);
            data[off + 3] = 0xFFFFFFFF;
            data[off + 4] = Float.floatToRawIntBits(uv[i][0]);
            data[off + 5] = Float.floatToRawIntBits(uv[i][1]);
            data[off + 6] = bakedLight;
            data[off + 7] = bakedNormal;
        }
        BakedQuad quad = new BakedQuad(data, -1, Direction.SOUTH, null, true);

        PoseStack pose = new PoseStack();
        pose.translate(2.0F, 0.0F, 0.0F);
        vc.putBulkData(pose.last(), quad, 0.5F, 1.0F, 0.25F, MobModelBoundsCollector.PROBE_LIGHT, OverlayTexture.NO_OVERLAY);

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);
        assertEquals(2.0, bounds.minX(), 1e-4);
        assertEquals(3.0, bounds.maxX(), 1e-4);
        assertEquals(2.0, bounds.maxY(), 1e-4);
        assertEquals(4, mesh.vertexCount());

        RecordingBufferSource out = new RecordingBufferSource();
        mesh.render(new PoseStack(), out, LightTexture.pack(2, 6), OverlayTexture.NO_OVERLAY);
        RecordedVertex v = out.verticesByType.get(rt).get(2);
        assertEquals(3.0F, v.x(), 1e-4F);
        assertEquals(2.0F, v.y(), 1e-4F);
        assertEquals((int) (0.5F * 255.0F), (int) (v.r() * 255.0F));
        assertEquals(255, (int) (v.g() * 255.0F));
        assertEquals((int) (0.25F * 255.0F), (int) (v.b() * 255.0F));
        assertEquals(LightTexture.pack(12, 6), v.light());
        assertEquals(1.0F, v.nz(), 1e-3F);
    }

    @Test
    void replayNormalizesNormalsUnderTinyScaleNonUniformScaleUpsideDownAndDegenerateMatrices() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = quadType("RenderType[entity_solid:normals]");
        VertexConsumer vc = collector.getBuffer(rt);

        // v0: +Y normal, v1: diagonal normal, v2: zero normal (falls back to +Y), v3: NaN normal (falls back to +Y)
        vc.vertex(0F, 0F, 0F).normal(0F, 1F, 0F).endVertex();
        vc.vertex(1F, 0F, 0F).normal(1F, 1F, 0F).endVertex();
        vc.vertex(1F, 1F, 0F).normal(0F, 0F, 0F).endVertex();
        vc.vertex(0F, 1F, 0F).normal(Float.NaN, 1F, 0F).endVertex();

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);

        // 1. Tiny scale + directly-scaled Matrix3f (0.05) -> normals stay unit length
        PoseStack tinyScaled = new PoseStack();
        tinyScaled.scale(0.05F, 0.05F, 0.05F);
        tinyScaled.last().normal().scale(0.05F);
        RecordingBufferSource tinyOut = new RecordingBufferSource();
        mesh.render(tinyScaled, tinyOut, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        for (RecordedVertex v : tinyOut.verticesByType.get(rt)) {
            assertUnitNormal(v);
        }
        assertEquals(1.0F, tinyOut.verticesByType.get(rt).get(0).ny(), 1e-4F);

        // 2. Non-uniform scale -> normals stay unit length
        PoseStack nonUniform = new PoseStack();
        nonUniform.scale(0.5F, 3.0F, 1.0F);
        RecordingBufferSource nonUniformOut = new RecordingBufferSource();
        mesh.render(nonUniform, nonUniformOut, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        for (RecordedVertex v : nonUniformOut.verticesByType.get(rt)) {
            assertUnitNormal(v);
        }

        // 3. UPSIDE_DOWN placedPose (180 deg Z rotation + scale) -> +Y normal becomes -Y unit normal
        PoseStack upsideDown = MobModelPreview.placedPose(new PoseStack(), bounds, 1.0, 1.0, DollDisplayStyle.UPSIDE_DOWN);
        RecordingBufferSource upsideOut = new RecordingBufferSource();
        mesh.render(upsideDown, upsideOut, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        RecordedVertex topFlipped = upsideOut.verticesByType.get(rt).get(0);
        assertUnitNormal(topFlipped);
        assertEquals(0.0F, topFlipped.nx(), 1e-4F);
        assertEquals(-1.0F, topFlipped.ny(), 1e-4F);
        assertEquals(0.0F, topFlipped.nz(), 1e-4F);

        // Verify position transform matches PoseStack.last().pose()
        Vector3f expectedPos = upsideDown.last().pose().transformPosition(new Vector3f(1F, 1F, 0F));
        RecordedVertex replayedPos = upsideOut.verticesByType.get(rt).get(2);
        assertEquals(expectedPos.x, replayedPos.x(), 1e-4F);
        assertEquals(expectedPos.y, replayedPos.y(), 1e-4F);
        assertEquals(expectedPos.z, replayedPos.z(), 1e-4F);

        // 4. Degenerate zero normal matrix -> safe fallback (0, 1, 0), never NaN
        PoseStack degenerate = new PoseStack();
        degenerate.mulPose(Axis.YP.rotationDegrees(45F));
        degenerate.last().normal().zero();
        RecordingBufferSource degOut = new RecordingBufferSource();
        mesh.render(degenerate, degOut, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        for (RecordedVertex v : degOut.verticesByType.get(rt)) {
            assertEquals(0.0F, v.nx(), 1e-5F);
            assertEquals(1.0F, v.ny(), 1e-5F);
            assertEquals(0.0F, v.nz(), 1e-5F);
        }
    }

    @Test
    void multiRenderTypeInterleavingPreservesOrderPrunesEmptyAndSkipsIgnored() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType glint = quadType("RenderType[entity_glint:glint]");
        RenderType body = quadType("RenderType[entity_cutout_no_cull:body]");
        RenderType triangles = triType("RenderType[entity_translucent:wings]");
        RenderType emptyLayer = quadType("RenderType[entity_translucent:hidden]");
        RenderType ignoredText = quadType("RenderType[text_see_through:nameplate]");
        RenderType ignoredShadow = quadType("RenderType[entity_shadow:shadow]");
        RenderType ignoredOutline = stubRenderType("RenderType[entity_solid:outline]", VertexFormat.Mode.QUADS, true);
        RenderType ignoredLines = stubRenderType("RenderType[lines:wire]", VertexFormat.Mode.LINES, false);

        // Interleaved VertexMultiConsumer calls across glint + body
        VertexConsumer multi = VertexMultiConsumer.create(collector.getBuffer(glint), collector.getBuffer(body));
        emitSimpleQuad(multi, 0F, 0F, 1F, 1F, 0);

        // TRIANGLES section
        VertexConsumer triVc = collector.getBuffer(triangles);
        triVc.vertex(0, 0, 0).endVertex();
        triVc.vertex(2, 0, 0).endVertex();
        triVc.vertex(0, 2, 0).endVertex();
        // Incomplete trailing triangle (2 vertices) should be ignored
        triVc.vertex(9, 9, 9).endVertex();
        triVc.vertex(9, 8, 9).endVertex();

        // Empty section receiving only alpha=0 quad -> must not appear in baked mesh
        VertexConsumer emptyVc = collector.getBuffer(emptyLayer);
        emptyVc.vertex(-10, -10, 0).color(255, 255, 255, 0).endVertex();
        emptyVc.vertex(10, -10, 0).color(255, 255, 255, 0).endVertex();
        emptyVc.vertex(10, 10, 0).color(255, 255, 255, 0).endVertex();
        emptyVc.vertex(-10, 10, 0).color(255, 255, 255, 0).endVertex();

        // Ignored RenderTypes must not pollute bounds or abort baking
        emitSimpleQuad(collector.getBuffer(ignoredText), -50F, -50F, 50F, 50F, 0);
        emitSimpleQuad(collector.getBuffer(ignoredShadow), -50F, -50F, 50F, 50F, 0);
        emitSimpleQuad(collector.getBuffer(ignoredOutline), -50F, -50F, 50F, 50F, 0);
        collector.getBuffer(ignoredLines).vertex(-50, -50, 0).endVertex();
        collector.getBuffer(ignoredLines).vertex(50, 50, 0).endVertex();

        // Second lookup of same RenderType appends to existing section
        emitSimpleQuad(collector.getBuffer(body), 0F, 0F, 1F, 1F, 0);

        MobModelPreview.Bounds bounds = collector.build();
        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(bounds);
        assertNotNull(mesh);
        assertEquals(0.0, bounds.minX(), 1e-4);
        assertEquals(2.0, bounds.maxX(), 1e-4);
        assertEquals(3, mesh.sectionCount());
        assertEquals(4 + 8 + 3, mesh.vertexCount());

        RecordingBufferSource out = new RecordingBufferSource();
        mesh.render(new PoseStack(), out, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        assertEquals(List.of(glint, body, triangles), out.requestedOrder);
        assertEquals(4, out.verticesByType.get(glint).size());
        assertEquals(8, out.verticesByType.get(body).size());
        assertEquals(3, out.verticesByType.get(triangles).size());
        assertFalse(out.verticesByType.containsKey(emptyLayer));
    }

    @Test
    void connectedPrimitivesAbortMeshBakeWhilePreservingBounds() {
        for (VertexFormat.Mode connected : new VertexFormat.Mode[]{
                VertexFormat.Mode.TRIANGLE_STRIP, VertexFormat.Mode.TRIANGLE_FAN}) {
            MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
            RenderType quads = quadType("RenderType[entity_solid:body]");
            RenderType strip = stubRenderType("RenderType[custom_strip:ribbon]", connected, false);

            emitSimpleQuad(collector.getBuffer(quads), 0F, 0F, 1F, 1F, 0);
            VertexConsumer connVc = collector.getBuffer(strip);
            connVc.vertex(0, 0, 0).endVertex();
            connVc.vertex(4, 0, 0).endVertex();
            connVc.vertex(0, 3, 2).endVertex();
            connVc.vertex(4, 3, 5).endVertex();

            MobModelPreview.Bounds bounds = collector.build();
            assertNotNull(bounds, "连接图元仍必须完整计入包围盒");
            assertEquals(4.0, bounds.maxX(), 1e-4);
            assertEquals(3.0, bounds.maxY(), 1e-4);
            assertEquals(5.0, bounds.maxZ(), 1e-4);
            assertTrue(collector.isMeshAborted());
            assertNull(collector.buildMesh(), "连接图元必须中止网格烘焙并回退实时渲染");
        }
    }

    @Test
    void vertexCapAbortsBakingCleanlyWhileFinishingBoundsMeasurement() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector();
        RenderType rt = quadType("RenderType[entity_solid:capped]");

        // Exact cap (8 vertices = 2 quads) succeeds
        collector.reset(true, 8);
        VertexConsumer vc = collector.getBuffer(rt);
        emitSimpleQuad(vc, 0F, 0F, 1F, 1F, 0);
        emitSimpleQuad(vc, 1F, 0F, 2F, 1F, 0);
        assertFalse(collector.isMeshAborted());
        MobModelMesh exact = collector.buildMesh();
        assertNotNull(exact);
        assertEquals(8, exact.vertexCount());

        // Exceeding cap (3rd quad) aborts mesh capture but continues expanding bounds
        collector.reset(true, 8);
        vc = collector.getBuffer(rt);
        emitSimpleQuad(vc, 0F, 0F, 1F, 1F, 0);
        emitSimpleQuad(vc, 1F, 0F, 2F, 1F, 0);
        emitSimpleQuad(vc, 2F, 0F, 7F, 4F, 0);
        MobModelPreview.Bounds bounds = collector.build();
        assertNotNull(bounds);
        assertEquals(7.0, bounds.maxX(), 1e-4);
        assertEquals(4.0, bounds.maxY(), 1e-4);
        assertTrue(collector.isMeshAborted());
        assertNull(collector.buildMesh());

        // Subsequent reset(true) recovers cleanly
        collector.reset(true);
        emitSimpleQuad(collector.getBuffer(rt), 0F, 0F, 1F, 1F, 0);
        assertFalse(collector.isMeshAborted());
        assertNotNull(collector.buildMesh());
    }

    @Test
    void filteringParitySkipsDegenerateZeroAlphaAndOutOfRangePrimitivesInMesh() {
        MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
        RenderType rt = quadType("RenderType[entity_cutout_no_cull:filtered]");
        VertexConsumer vc = collector.getBuffer(rt);

        // Valid single-edge degenerate triangle-quad (v2 == v3, positive area) -> kept
        vc.vertex(0F, 0F, 0F).endVertex();
        vc.vertex(0F, 2F, 0F).endVertex();
        vc.vertex(0F, 2F, 1F).endVertex();
        vc.vertex(0F, 2F, 1F).endVertex();

        // Zero-area scale(0,0,0) hidden bone -> skipped
        emitSimpleQuad(vc, 5F, 5F, 5F, 5F, 0);

        // Out-of-range coordinate (> 256) -> skipped
        emitSimpleQuad(vc, 300F, 0F, 302F, 2F, 0);

        // NaN coordinate -> skipped
        vc.vertex(Float.NaN, 0F, 0F).endVertex();
        vc.vertex(1F, 0F, 0F).endVertex();
        vc.vertex(1F, 1F, 0F).endVertex();
        vc.vertex(0F, 1F, 0F).endVertex();

        MobModelMesh mesh = collector.buildMesh();
        assertNotNull(mesh);
        assertEquals(4, mesh.vertexCount());
        assertEquals(1, mesh.sectionCount());

        // Default bounds-only reset() returns null mesh even with valid geometry
        collector.reset();
        emitSimpleQuad(collector.getBuffer(rt), 0F, 0F, 1F, 1F, 0);
        assertNotNull(collector.build());
        assertNull(collector.buildMesh());
    }

    @Test
    void replaySucceedsAgainstRealBufferBuilderForStandardAndReorderedFormatsAndAbortsGenericFormat() {
        VertexFormat[] supportedFormats = {
                DefaultVertexFormat.NEW_ENTITY,
                DefaultVertexFormat.BLOCK,
                DefaultVertexFormat.POSITION_TEX,
                DefaultVertexFormat.POSITION_TEX_COLOR,
                DefaultVertexFormat.PARTICLE,
                DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL
        };
        for (VertexFormat format : supportedFormats) {
            MobModelBoundsCollector collector = new MobModelBoundsCollector(true);
            RenderType rt = stubRenderType("RenderType[entity_solid:fmt]", format, VertexFormat.Mode.QUADS, false);
            emitSimpleQuad(collector.getBuffer(rt), 0F, 0F, 1F, 1F, MobModelBoundsCollector.PROBE_LIGHT);

            MobModelMesh mesh = collector.buildMesh();
            assertNotNull(mesh, "Supported format should bake cleanly: " + format);

            BufferBuilder buffer = new BufferBuilder(256);
            buffer.begin(VertexFormat.Mode.QUADS, format);
            mesh.render(new PoseStack(), requested -> buffer, LightTexture.pack(7, 11), OverlayTexture.NO_OVERLAY);
            BufferBuilder.RenderedBuffer built = buffer.end();
            try {
                assertEquals(4, built.drawState().vertexCount(), "Expected 4 vertices for format: " + format);
            } finally {
                built.release();
            }
        }

        // Custom VertexFormat containing Usage.GENERIC cannot be safely baked -> abort mesh, preserve bounds
        VertexFormat genericFormat = new VertexFormat(ImmutableMap.of(
                "Position", DefaultVertexFormat.ELEMENT_POSITION,
                "CustomAttr", new VertexFormatElement(0, VertexFormatElement.Type.FLOAT, VertexFormatElement.Usage.GENERIC, 2)
        ));
        MobModelBoundsCollector genericCollector = new MobModelBoundsCollector(true);
        RenderType genericRt = stubRenderType("RenderType[custom_shader:generic]", genericFormat, VertexFormat.Mode.QUADS, false);
        emitSimpleQuad(genericCollector.getBuffer(genericRt), 0F, 0F, 3F, 4F, 0);
        MobModelPreview.Bounds genericBounds = genericCollector.build();
        assertNotNull(genericBounds);
        assertEquals(3.0, genericBounds.maxX(), 1e-4);
        assertEquals(4.0, genericBounds.maxY(), 1e-4);
        assertTrue(genericCollector.isMeshAborted());
        assertNull(genericCollector.buildMesh());

        // 仅完整 6 项 NEW_ENTITY 走 14 参快路径；子集格式严格按格式元素提交，重复元素拒绝烘焙
        assertNull(MobModelMesh.resolveElementOrder(DefaultVertexFormat.NEW_ENTITY));
        byte[] posTexOrder = MobModelMesh.resolveElementOrder(DefaultVertexFormat.POSITION_TEX);
        assertNotNull(posTexOrder);
        assertEquals(2, posTexOrder.length);
        assertEquals(MobModelMesh.ELEM_POSITION, posTexOrder[0]);
        assertEquals(MobModelMesh.ELEM_UV0, posTexOrder[1]);

        byte[] blockOrder = MobModelMesh.resolveElementOrder(DefaultVertexFormat.BLOCK);
        assertNotNull(blockOrder);
        assertEquals(5, blockOrder.length);

        VertexFormat duplicateUsageFormat = new VertexFormat(ImmutableMap.of(
                "Position", DefaultVertexFormat.ELEMENT_POSITION,
                "Position2", DefaultVertexFormat.ELEMENT_POSITION
        ));
        assertTrue(MobModelMesh.resolveElementOrder(duplicateUsageFormat) == MobModelMesh.UNSUPPORTED_FORMAT);

        // 验证 POSITION_TEX 重放不会向 VertexConsumer 写入该格式不存在的 color/overlay/uv2/normal
        MobModelBoundsCollector posTexCollector = new MobModelBoundsCollector(true);
        RenderType posTexRt = stubRenderType("RenderType[position_tex:strict]",
                DefaultVertexFormat.POSITION_TEX, VertexFormat.Mode.QUADS, false);
        emitSimpleQuad(posTexCollector.getBuffer(posTexRt), 0F, 0F, 1F, 1F, MobModelBoundsCollector.PROBE_LIGHT);
        MobModelMesh posTexMesh = posTexCollector.buildMesh();
        assertNotNull(posTexMesh);
        List<String> strictCalls = new ArrayList<>();
        VertexConsumer strictConsumer = new VertexConsumer() {
            @Override public VertexConsumer vertex(double x, double y, double z) { strictCalls.add("pos"); return this; }
            @Override public VertexConsumer color(int r, int g, int b, int a) { throw new AssertionError("不应调用 color"); }
            @Override public VertexConsumer uv(float u, float v) { strictCalls.add("uv0"); return this; }
            @Override public VertexConsumer overlayCoords(int u, int v) { throw new AssertionError("不应调用 overlayCoords"); }
            @Override public VertexConsumer uv2(int u, int v) { throw new AssertionError("不应调用 uv2"); }
            @Override public VertexConsumer normal(float x, float y, float z) { throw new AssertionError("不应调用 normal"); }
            @Override public void endVertex() { strictCalls.add("end"); }
            @Override public void defaultColor(int r, int g, int b, int a) {}
            @Override public void unsetDefaultColor() {}
        };
        posTexMesh.render(new PoseStack(), requested -> strictConsumer, LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
        assertEquals(12, strictCalls.size());
        assertEquals(List.of("pos", "uv0", "end"), strictCalls.subList(0, 3));
    }

    private static void emitSimpleQuad(VertexConsumer vc, float x0, float y0, float x1, float y1, int light) {
        vc.vertex(x0, y0, 0F).color(255, 255, 255, 255).uv(0F, 1F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x1, y0, 0F).color(255, 255, 255, 255).uv(1F, 1F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x1, y1, 0F).color(255, 255, 255, 255).uv(1F, 0F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
        vc.vertex(x0, y1, 0F).color(255, 255, 255, 255).uv(0F, 0F).overlayCoords(OverlayTexture.NO_OVERLAY).uv2(light).normal(0F, 0F, 1F).endVertex();
    }

    private static void assertUnitNormal(RecordedVertex v) {
        assertTrue(Float.isFinite(v.nx()) && Float.isFinite(v.ny()) && Float.isFinite(v.nz()));
        float len = (float) Math.sqrt(v.nx() * v.nx() + v.ny() * v.ny() + v.nz() * v.nz());
        assertEquals(1.0F, len, 1e-4F, "Normal should be unit length");
    }
}
