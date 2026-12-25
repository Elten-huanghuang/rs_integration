package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯 CPU 顶点包围盒与静态网格单遍收集器：在实体模型玩偶首次渲染前，通过轻量 {@link MultiBufferSource}
 * 测量真实输出的可见三维几何范围，并可选在同一次探测中将可见几何烘焙为按 {@link RenderType} 分组的
 * {@link MobModelMesh}。
 *
 * <p>探测光照约定：启用网格捕获时，调用方应向实体渲染器传入 {@link #PROBE_LIGHT}（{@code LightTexture.pack(0, 0)}），
 * 以便将普通受光顶点（记录 {@code uv2 == 0}）与自发光层顶点（如眼睛、发光特效写死 {@code FULL_BRIGHT}）区分开来。
 */
final class MobModelBoundsCollector implements MultiBufferSource {
    static final double MAX_COORD = 256.0;
    /** 单个烘焙静态网格允许的最大顶点数；超出时继续准确计算包围盒，但放弃烘焙并回退实时渲染。 */
    static final int MAX_BAKED_VERTICES = 24_000;
    /** 探测期光照常量：使普通几何记录 0 并在重放时继承调用方环境光，自发光层则保留非零高亮。 */
    static final int PROBE_LIGHT = LightTexture.pack(0, 0);

    private static final double MIN_DOUBLE_AREA_SQ = 1.0E-10;
    private static final double MIN_SPAN = 1.0E-4;
    private static final int INITIAL_SECTION_VERTICES = 64;

    private static final VertexConsumer NOOP_CONSUMER = new NoopVertexConsumer();

    /** 使用 LinkedHashMap 保持首次出现的 RenderType 绘制顺序（不透明主体先于半透明/发光层）。 */
    private final Map<RenderType, PrimitiveConsumer> consumers = new LinkedHashMap<>(8);

    private double minX = Double.POSITIVE_INFINITY;
    private double minY = Double.POSITIVE_INFINITY;
    private double minZ = Double.POSITIVE_INFINITY;
    private double maxX = Double.NEGATIVE_INFINITY;
    private double maxY = Double.NEGATIVE_INFINITY;
    private double maxZ = Double.NEGATIVE_INFINITY;
    private boolean hasGeometry;

    private boolean captureMesh;
    private int maxBakedVertices = MAX_BAKED_VERTICES;
    private int totalBakedVertices;
    private boolean meshAborted;

    MobModelBoundsCollector() {
        this(false);
    }

    MobModelBoundsCollector(boolean captureMesh) {
        reset(captureMesh, MAX_BAKED_VERTICES);
    }

    /** 重置收集器为仅测量包围盒模式，并释放之前持有的全部 {@link RenderType} 与临时数组引用。 */
    void reset() {
        reset(false, MAX_BAKED_VERTICES);
    }

    /** 重置收集器并选择是否同步捕获 {@link MobModelMesh}（默认顶点数上限 {@link #MAX_BAKED_VERTICES}）。 */
    void reset(boolean captureMesh) {
        reset(captureMesh, MAX_BAKED_VERTICES);
    }

    /** 重置收集器并指定捕获开关与最大烘焙顶点数上限。 */
    void reset(boolean captureMesh, int maxBakedVertices) {
        consumers.clear();
        minX = Double.POSITIVE_INFINITY;
        minY = Double.POSITIVE_INFINITY;
        minZ = Double.POSITIVE_INFINITY;
        maxX = Double.NEGATIVE_INFINITY;
        maxY = Double.NEGATIVE_INFINITY;
        maxZ = Double.NEGATIVE_INFINITY;
        hasGeometry = false;
        this.captureMesh = captureMesh && maxBakedVertices > 0;
        this.maxBakedVertices = Math.max(0, maxBakedVertices);
        this.totalBakedVertices = 0;
        this.meshAborted = false;
    }

    @Override
    public VertexConsumer getBuffer(@Nullable RenderType renderType) {
        if (isIgnoredRenderType(renderType)) {
            return NOOP_CONSUMER;
        }
        VertexFormat.Mode mode = renderType.mode();
        if (mode.connectedPrimitives || (mode != VertexFormat.Mode.QUADS && mode != VertexFormat.Mode.TRIANGLES)) {
            // 连接图元（TRIANGLE_STRIP / TRIANGLE_FAN）无法直接并入独立图元烘焙段；
            // 仍保持准确包围盒测量，仅中止网格烘焙以安全回退实时渲染。
            abortMeshCapture();
            return new PrimitiveConsumer(mode, null);
        }
        PrimitiveConsumer existing = consumers.get(renderType);
        if (existing != null) {
            return existing;
        }
        SectionRecorder recorder = null;
        if (captureMesh && !meshAborted) {
            byte[] elementOrder = MobModelMesh.resolveElementOrder(renderType.format());
            if (elementOrder == MobModelMesh.UNSUPPORTED_FORMAT) {
                abortMeshCapture();
            } else {
                recorder = new SectionRecorder(renderType, elementOrder);
            }
        }
        PrimitiveConsumer created = new PrimitiveConsumer(mode, recorder);
        consumers.put(renderType, created);
        return created;
    }

    /** 直接按图元模式获取收集器，便于无渲染上下文的单元测试直接喂入顶点。 */
    VertexConsumer consumerForMode(VertexFormat.Mode mode) {
        if (!isSupportedMode(mode)) {
            return NOOP_CONSUMER;
        }
        if (mode.connectedPrimitives) {
            abortMeshCapture();
        }
        return new PrimitiveConsumer(mode, null);
    }

    @Nullable
    MobModelPreview.Bounds build() {
        if (!hasValidBounds()) {
            return null;
        }
        return new MobModelPreview.Bounds(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * 构建本次探测捕获的不可变 {@link MobModelMesh}。
     * 若未开启网格捕获、遇到不可烘焙的连接图元、超出顶点数上限或无有效可见几何，返回 {@code null}。
     */
    @Nullable
    MobModelMesh buildMesh() {
        if (!captureMesh || meshAborted || totalBakedVertices <= 0 || !hasValidBounds()) {
            return null;
        }
        List<MobModelMesh.Section> sections = new ArrayList<>(consumers.size());
        for (PrimitiveConsumer consumer : consumers.values()) {
            SectionRecorder recorder = consumer.recorder;
            if (recorder != null && recorder.vertexCount > 0) {
                sections.add(recorder.toImmutableSection());
            }
        }
        return sections.isEmpty() ? null : MobModelMesh.fromSections(sections);
    }

    /** 返回本次捕获是否因连接图元或顶点数超限而中止（便于诊断与测试）。 */
    boolean isMeshAborted() {
        return meshAborted;
    }

    static boolean isIgnoredRenderType(@Nullable RenderType renderType) {
        if (renderType == null || renderType.isOutline()) return true;
        if (!isSupportedMode(renderType.mode())) return true;
        return isIgnoredRenderTypeName(extractRenderTypeName(renderType.toString()));
    }

    static boolean isSupportedMode(@Nullable VertexFormat.Mode mode) {
        return mode == VertexFormat.Mode.QUADS
                || mode == VertexFormat.Mode.TRIANGLES
                || mode == VertexFormat.Mode.TRIANGLE_STRIP
                || mode == VertexFormat.Mode.TRIANGLE_FAN;
    }

    static String extractRenderTypeName(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int start = raw.startsWith("RenderType[") ? "RenderType[".length() : 0;
        int end = raw.length();
        int colon = raw.indexOf(':', start);
        if (colon >= 0 && colon < end) end = colon;
        int bracket = raw.indexOf(']', start);
        if (bracket >= 0 && bracket < end) end = bracket;
        return raw.substring(start, end);
    }

    static boolean isIgnoredRenderTypeName(String name) {
        if (name.isEmpty()) return false;
        return name.equals("text")
                || name.startsWith("text_")
                || name.equals("entity_shadow")
                || name.equals("leash")
                || name.equals("water_mask")
                || name.equals("beacon_beam")
                || name.equals("lightning")
                || name.equals("lines")
                || name.equals("line_strip")
                || name.startsWith("debug_");
    }

    private boolean hasValidBounds() {
        if (!hasGeometry) return false;
        double spanX = maxX - minX;
        double spanY = maxY - minY;
        double spanZ = maxZ - minZ;
        if (!Double.isFinite(spanX) || !Double.isFinite(spanY) || !Double.isFinite(spanZ)) {
            return false;
        }
        return Math.max(Math.max(spanX, spanY), spanZ) > MIN_SPAN;
    }

    private void abortMeshCapture() {
        if (!captureMesh || meshAborted) {
            return;
        }
        meshAborted = true;
        totalBakedVertices = 0;
        for (PrimitiveConsumer consumer : consumers.values()) {
            consumer.detachRecorder();
        }
    }

    private void include(double x, double y, double z) {
        if (x < minX) minX = x;
        if (y < minY) minY = y;
        if (z < minZ) minZ = z;
        if (x > maxX) maxX = x;
        if (y > maxY) maxY = y;
        if (z > maxZ) maxZ = z;
        hasGeometry = true;
    }

    private static boolean isValidCoord(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
                && Math.abs(x) <= MAX_COORD
                && Math.abs(y) <= MAX_COORD
                && Math.abs(z) <= MAX_COORD;
    }

    private static double doubleAreaSquared(double x0, double y0, double z0,
                                            double x1, double y1, double z1,
                                            double x2, double y2, double z2) {
        double e1x = x1 - x0;
        double e1y = y1 - y0;
        double e1z = z1 - z0;
        double e2x = x2 - x0;
        double e2y = y2 - y0;
        double e2z = z2 - z0;
        double cx = e1y * e2z - e1z * e2y;
        double cy = e1z * e2x - e1x * e2z;
        double cz = e1x * e2y - e1y * e2x;
        return cx * cx + cy * cy + cz * cz;
    }

    private static int clampColorByte(int value) {
        return value <= 0 ? 0 : Math.min(255, value);
    }

    private static int floatColorToByte(float value) {
        if (!(value > 0.0F)) return 0;
        if (value >= 1.0F) return 255;
        return Math.min(255, (int) (value * 255.0F));
    }

    private static int packArgb(int r, int g, int b, int a) {
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int alphaOf(int argb) {
        return (argb >>> 24) & 0xFF;
    }

    private void acceptTriangle(double x0, double y0, double z0, int a0,
                                double x1, double y1, double z1, int a1,
                                double x2, double y2, double z2, int a2) {
        if (a0 <= 0 && a1 <= 0 && a2 <= 0) return;
        if (!isValidCoord(x0, y0, z0) || !isValidCoord(x1, y1, z1) || !isValidCoord(x2, y2, z2)) return;
        if (!(doubleAreaSquared(x0, y0, z0, x1, y1, z1, x2, y2, z2) > MIN_DOUBLE_AREA_SQ)) return;
        include(x0, y0, z0);
        include(x1, y1, z1);
        include(x2, y2, z2);
    }

    private void acceptStandaloneTriangle(PrimitiveConsumer consumer) {
        double[] vx = consumer.vx, vy = consumer.vy, vz = consumer.vz;
        int[] vargb = consumer.vargb;
        if (alphaOf(vargb[0]) <= 0 && alphaOf(vargb[1]) <= 0 && alphaOf(vargb[2]) <= 0) return;
        if (!isValidCoord(vx[0], vy[0], vz[0])
                || !isValidCoord(vx[1], vy[1], vz[1])
                || !isValidCoord(vx[2], vy[2], vz[2])) {
            return;
        }
        if (!(doubleAreaSquared(vx[0], vy[0], vz[0], vx[1], vy[1], vz[1], vx[2], vy[2], vz[2]) > MIN_DOUBLE_AREA_SQ)) {
            return;
        }
        include(vx[0], vy[0], vz[0]);
        include(vx[1], vy[1], vz[1]);
        include(vx[2], vy[2], vz[2]);
        recordPrimitive(consumer, 3);
    }

    private void acceptQuad(PrimitiveConsumer consumer) {
        double[] vx = consumer.vx, vy = consumer.vy, vz = consumer.vz;
        int[] vargb = consumer.vargb;
        if (alphaOf(vargb[0]) <= 0 && alphaOf(vargb[1]) <= 0
                && alphaOf(vargb[2]) <= 0 && alphaOf(vargb[3]) <= 0) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            if (!isValidCoord(vx[i], vy[i], vz[i])) return;
        }
        double areaSq = doubleAreaSquared(vx[0], vy[0], vz[0], vx[1], vy[1], vz[1], vx[2], vy[2], vz[2])
                + doubleAreaSquared(vx[0], vy[0], vz[0], vx[2], vy[2], vz[2], vx[3], vy[3], vz[3]);
        if (!(areaSq > MIN_DOUBLE_AREA_SQ)) return;
        for (int i = 0; i < 4; i++) {
            include(vx[i], vy[i], vz[i]);
        }
        recordPrimitive(consumer, 4);
    }

    private void recordPrimitive(PrimitiveConsumer consumer, int primitiveVertices) {
        SectionRecorder recorder = consumer.recorder;
        if (recorder == null || !captureMesh || meshAborted) {
            return;
        }
        if (primitiveVertices > maxBakedVertices - totalBakedVertices) {
            abortMeshCapture();
            return;
        }
        recorder.ensureCapacity(recorder.vertexCount + primitiveVertices, maxBakedVertices);
        double[] vx = consumer.vx, vy = consumer.vy, vz = consumer.vz;
        float[] vu = consumer.vu, vv = consumer.vv;
        float[] vnx = consumer.vnx, vny = consumer.vny, vnz = consumer.vnz;
        int[] vargb = consumer.vargb, vlight = consumer.vlight;
        for (int i = 0; i < primitiveVertices; i++) {
            recorder.appendVertex((float) vx[i], (float) vy[i], (float) vz[i],
                    vu[i], vv[i], vnx[i], vny[i], vnz[i], vargb[i], vlight[i]);
        }
        totalBakedVertices += primitiveVertices;
    }

    private static final class SectionRecorder {
        final RenderType renderType;
        @Nullable final byte[] elementOrder;
        @Nullable float[] geometry;
        @Nullable int[] attributes;
        int vertexCount;

        SectionRecorder(RenderType renderType, @Nullable byte[] elementOrder) {
            this.renderType = renderType;
            this.elementOrder = elementOrder;
        }

        void ensureCapacity(int neededVertices, int maxVertices) {
            int currentCapacity = attributes == null ? 0 : attributes.length / MobModelMesh.INTS_PER_VERTEX;
            if (currentCapacity >= neededVertices) {
                return;
            }
            int doubled = currentCapacity == 0 ? INITIAL_SECTION_VERTICES : currentCapacity * 2;
            int targetCapacity = Math.min(maxVertices, Math.max(neededVertices, doubled));
            geometry = geometry == null
                    ? new float[targetCapacity * MobModelMesh.FLOATS_PER_VERTEX]
                    : Arrays.copyOf(geometry, targetCapacity * MobModelMesh.FLOATS_PER_VERTEX);
            attributes = attributes == null
                    ? new int[targetCapacity * MobModelMesh.INTS_PER_VERTEX]
                    : Arrays.copyOf(attributes, targetCapacity * MobModelMesh.INTS_PER_VERTEX);
        }

        void appendVertex(float x, float y, float z, float u, float v,
                          float nx, float ny, float nz, int argb, int light) {
            double lenSq = (double) nx * nx + (double) ny * ny + (double) nz * nz;
            if (lenSq > MobModelMesh.NORMAL_EPSILON_SQ && Double.isFinite(lenSq)) {
                if (Math.abs(lenSq - 1.0) > MobModelMesh.NORMAL_UNIT_TOLERANCE) {
                    double invLen = 1.0 / Math.sqrt(lenSq);
                    nx = (float) (nx * invLen);
                    ny = (float) (ny * invLen);
                    nz = (float) (nz * invLen);
                }
            } else {
                nx = 0.0F;
                ny = 1.0F;
                nz = 0.0F;
            }
            float safeU = Float.isFinite(u) ? u : 0.0F;
            float safeV = Float.isFinite(v) ? v : 0.0F;

            int fi = vertexCount * MobModelMesh.FLOATS_PER_VERTEX;
            int ai = vertexCount * MobModelMesh.INTS_PER_VERTEX;
            float[] geo = geometry;
            int[] attr = attributes;
            geo[fi] = x;
            geo[fi + 1] = y;
            geo[fi + 2] = z;
            geo[fi + 3] = safeU;
            geo[fi + 4] = safeV;
            geo[fi + 5] = nx;
            geo[fi + 6] = ny;
            geo[fi + 7] = nz;
            attr[ai] = argb;
            attr[ai + 1] = light;
            vertexCount++;
        }

        MobModelMesh.Section toImmutableSection() {
            float[] trimmedGeo = Arrays.copyOf(geometry, vertexCount * MobModelMesh.FLOATS_PER_VERTEX);
            int[] trimmedAttr = Arrays.copyOf(attributes, vertexCount * MobModelMesh.INTS_PER_VERTEX);
            return new MobModelMesh.Section(renderType, trimmedGeo, trimmedAttr, vertexCount, elementOrder);
        }

        void clear() {
            geometry = null;
            attributes = null;
            vertexCount = 0;
        }
    }

    private final class PrimitiveConsumer implements VertexConsumer {
        private final VertexFormat.Mode mode;
        @Nullable private SectionRecorder recorder;

        private final double[] vx = new double[4];
        private final double[] vy = new double[4];
        private final double[] vz = new double[4];
        private final int[] vargb = new int[4];
        private final float[] vu = new float[4];
        private final float[] vv = new float[4];
        private final int[] vlight = new int[4];
        private final float[] vnx = new float[4];
        private final float[] vny = new float[4];
        private final float[] vnz = new float[4];
        private int count;

        private double pendingX;
        private double pendingY;
        private double pendingZ;
        private boolean hasPendingPos;
        private int pendingR = 255;
        private int pendingG = 255;
        private int pendingB = 255;
        private int pendingA = 255;
        private float pendingU;
        private float pendingV;
        private int pendingLight;
        private float pendingNx;
        private float pendingNy = 1.0F;
        private float pendingNz;

        private boolean defaultColorSet;
        private int defaultR = 255;
        private int defaultG = 255;
        private int defaultB = 255;
        private int defaultA = 255;

        PrimitiveConsumer(VertexFormat.Mode mode, @Nullable SectionRecorder recorder) {
            this.mode = mode;
            this.recorder = recorder;
        }

        void detachRecorder() {
            if (recorder != null) {
                recorder.clear();
                recorder = null;
            }
        }

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            pendingX = x;
            pendingY = y;
            pendingZ = z;
            hasPendingPos = true;
            return this;
        }

        @Override
        public VertexConsumer vertex(Matrix4f matrix, float x, float y, float z) {
            double tx = (double) matrix.m00() * x + (double) matrix.m10() * y + (double) matrix.m20() * z + (double) matrix.m30();
            double ty = (double) matrix.m01() * x + (double) matrix.m11() * y + (double) matrix.m21() * z + (double) matrix.m31();
            double tz = (double) matrix.m02() * x + (double) matrix.m12() * y + (double) matrix.m22() * z + (double) matrix.m32();
            return vertex(tx, ty, tz);
        }

        @Override
        public void vertex(float x, float y, float z, float red, float green, float blue, float alpha,
                           float texU, float texV, int overlayUV, int lightmapUV,
                           float normalX, float normalY, float normalZ) {
            int r = defaultColorSet ? defaultR : floatColorToByte(red);
            int g = defaultColorSet ? defaultG : floatColorToByte(green);
            int b = defaultColorSet ? defaultB : floatColorToByte(blue);
            int a = defaultColorSet ? defaultA : floatColorToByte(alpha);
            recordVertex(x, y, z, packArgb(r, g, b, a), texU, texV, lightmapUV, normalX, normalY, normalZ);
            resetPendingVertex();
        }

        @Override
        public VertexConsumer color(int red, int green, int blue, int alpha) {
            pendingR = clampColorByte(red);
            pendingG = clampColorByte(green);
            pendingB = clampColorByte(blue);
            pendingA = clampColorByte(alpha);
            return this;
        }

        @Override
        public VertexConsumer color(float red, float green, float blue, float alpha) {
            pendingR = floatColorToByte(red);
            pendingG = floatColorToByte(green);
            pendingB = floatColorToByte(blue);
            pendingA = floatColorToByte(alpha);
            return this;
        }

        @Override
        public VertexConsumer color(int argb) {
            pendingA = (argb >>> 24) & 0xFF;
            pendingR = (argb >>> 16) & 0xFF;
            pendingG = (argb >>> 8) & 0xFF;
            pendingB = argb & 0xFF;
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            pendingU = u;
            pendingV = v;
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int packed) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            pendingLight = (u & 0xFFFF) | ((v & 0xFFFF) << 16);
            return this;
        }

        @Override
        public VertexConsumer uv2(int packed) {
            pendingLight = packed;
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            pendingNx = x;
            pendingNy = y;
            pendingNz = z;
            return this;
        }

        @Override
        public VertexConsumer normal(Matrix3f matrix, float x, float y, float z) {
            pendingNx = matrix.m00() * x + matrix.m10() * y + matrix.m20() * z;
            pendingNy = matrix.m01() * x + matrix.m11() * y + matrix.m21() * z;
            pendingNz = matrix.m02() * x + matrix.m12() * y + matrix.m22() * z;
            return this;
        }

        @Override
        public void endVertex() {
            if (hasPendingPos) {
                int r = defaultColorSet ? defaultR : pendingR;
                int g = defaultColorSet ? defaultG : pendingG;
                int b = defaultColorSet ? defaultB : pendingB;
                int a = defaultColorSet ? defaultA : pendingA;
                recordVertex(pendingX, pendingY, pendingZ, packArgb(r, g, b, a),
                        pendingU, pendingV, pendingLight, pendingNx, pendingNy, pendingNz);
            }
            resetPendingVertex();
        }

        @Override
        public void defaultColor(int red, int green, int blue, int alpha) {
            defaultColorSet = true;
            defaultR = clampColorByte(red);
            defaultG = clampColorByte(green);
            defaultB = clampColorByte(blue);
            defaultA = clampColorByte(alpha);
        }

        @Override
        public void unsetDefaultColor() {
            defaultColorSet = false;
            defaultR = 255;
            defaultG = 255;
            defaultB = 255;
            defaultA = 255;
        }

        private void resetPendingVertex() {
            hasPendingPos = false;
            pendingR = 255;
            pendingG = 255;
            pendingB = 255;
            pendingA = 255;
            pendingU = 0.0F;
            pendingV = 0.0F;
            pendingLight = 0;
            pendingNx = 0.0F;
            pendingNy = 1.0F;
            pendingNz = 0.0F;
        }

        private void storeSlot(int idx, double x, double y, double z, int argb,
                               float u, float v, int light, float nx, float ny, float nz) {
            vx[idx] = x;
            vy[idx] = y;
            vz[idx] = z;
            vargb[idx] = argb;
            if (recorder != null) {
                vu[idx] = u;
                vv[idx] = v;
                vlight[idx] = light;
                vnx[idx] = nx;
                vny[idx] = ny;
                vnz[idx] = nz;
            }
        }

        private void recordVertex(double x, double y, double z, int argb,
                                  float u, float v, int light, float nx, float ny, float nz) {
            switch (mode) {
                case QUADS -> {
                    storeSlot(count, x, y, z, argb, u, v, light, nx, ny, nz);
                    if (++count == 4) {
                        acceptQuad(this);
                        count = 0;
                    }
                }
                case TRIANGLES -> {
                    storeSlot(count, x, y, z, argb, u, v, light, nx, ny, nz);
                    if (++count == 3) {
                        acceptStandaloneTriangle(this);
                        count = 0;
                    }
                }
                case TRIANGLE_STRIP -> {
                    if (count < 3) {
                        vx[count] = x;
                        vy[count] = y;
                        vz[count] = z;
                        vargb[count] = argb;
                        count++;
                    } else {
                        vx[0] = vx[1]; vy[0] = vy[1]; vz[0] = vz[1]; vargb[0] = vargb[1];
                        vx[1] = vx[2]; vy[1] = vy[2]; vz[1] = vz[2]; vargb[1] = vargb[2];
                        vx[2] = x; vy[2] = y; vz[2] = z; vargb[2] = argb;
                    }
                    if (count == 3) {
                        acceptTriangle(vx[0], vy[0], vz[0], alphaOf(vargb[0]),
                                vx[1], vy[1], vz[1], alphaOf(vargb[1]),
                                vx[2], vy[2], vz[2], alphaOf(vargb[2]));
                    }
                }
                case TRIANGLE_FAN -> {
                    if (count < 3) {
                        vx[count] = x;
                        vy[count] = y;
                        vz[count] = z;
                        vargb[count] = argb;
                        count++;
                    } else {
                        vx[1] = vx[2]; vy[1] = vy[2]; vz[1] = vz[2]; vargb[1] = vargb[2];
                        vx[2] = x; vy[2] = y; vz[2] = z; vargb[2] = argb;
                    }
                    if (count == 3) {
                        acceptTriangle(vx[0], vy[0], vz[0], alphaOf(vargb[0]),
                                vx[1], vy[1], vz[1], alphaOf(vargb[1]),
                                vx[2], vy[2], vz[2], alphaOf(vargb[2]));
                    }
                }
                default -> {}
            }
        }
    }

    private static final class NoopVertexConsumer implements VertexConsumer {
        @Override public VertexConsumer vertex(double x, double y, double z) { return this; }
        @Override public VertexConsumer vertex(Matrix4f matrix, float x, float y, float z) { return this; }
        @Override public void vertex(float x, float y, float z, float red, float green, float blue, float alpha,
                                     float texU, float texV, int overlayUV, int lightmapUV,
                                     float normalX, float normalY, float normalZ) {}
        @Override public VertexConsumer color(int red, int green, int blue, int alpha) { return this; }
        @Override public VertexConsumer color(float red, float green, float blue, float alpha) { return this; }
        @Override public VertexConsumer color(int argb) { return this; }
        @Override public VertexConsumer uv(float u, float v) { return this; }
        @Override public VertexConsumer overlayCoords(int u, int v) { return this; }
        @Override public VertexConsumer overlayCoords(int packed) { return this; }
        @Override public VertexConsumer uv2(int u, int v) { return this; }
        @Override public VertexConsumer uv2(int packed) { return this; }
        @Override public VertexConsumer normal(float x, float y, float z) { return this; }
        @Override public VertexConsumer normal(Matrix3f matrix, float x, float y, float z) { return this; }
        @Override public void endVertex() {}
        @Override public void defaultColor(int red, int green, int blue, int alpha) {}
        @Override public void unsetDefaultColor() {}
        @Override public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float r, float g, float b,
                                          int light, int overlay) {}
        @Override public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness,
                                          float r, float g, float b, int[] lights, int overlay, boolean mulColor) {}
        @Override public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float[] brightness,
                                          float r, float g, float b, float a, int[] lights, int overlay, boolean mulColor) {}
        @Override public void putBulkData(PoseStack.Pose pose, BakedQuad quad, float r, float g, float b, float a,
                                          int light, int overlay, boolean readExistingColor) {}
    }
}
