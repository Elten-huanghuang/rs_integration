package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;

/**
 * 不可变纯 CPU 静态 3D 网格快照：在首次包围盒探测期间同步捕获实体的可见几何，
 * 后续高频渲染（物品栏/终端/掉落物/展示框/远距底座）可直接按 {@link PoseStack} 变换并重放顶点，
 * 跳过实体动画、骨骼树与模组渲染器开销。
 *
 * <p>重放路径零每顶点堆分配、零 OpenGL 状态调用、零 FBO：
 * <ul>
 *   <li>对于与标准 6 项 {@code NEW_ENTITY}（POSITION/COLOR/UV0/UV1/UV2/NORMAL）布局完全一致的顶点格式，
 *       直接调用 14 参 {@link VertexConsumer#vertex(float, float, float, float, float, float, float, float, float, int, int, float, float, float)}
 *       热路径（与原版、GeckoLib、Embeddium 及 Oculus/Iris 光影管线 100% 兼容）。</li>
 *   <li>对于子集或属性顺序不同的标准顶点格式（如 {@code BLOCK} / {@code POSITION_TEX} / {@code POSITION_TEX_COLOR} / {@code PARTICLE}），
 *       严格按格式元素顺序逐项提交并调用 {@link VertexConsumer#endVertex()}，避免向第三方/光影包装器写入该格式不存在的属性。</li>
 * </ul>
 *
 * <p>光照与覆盖层约定：
 * <ul>
 *   <li>探测阶段使用 {@link MobModelBoundsCollector#PROBE_LIGHT}（{@code LightTexture.pack(0, 0)}）渲染：
 *       普通受光顶点记录 {@code uv2 == 0}，重放时直接采用调用方 {@code packedLight}；
 *       自发光层（眼睛、发光冰刺等写死 {@code FULL_BRIGHT} 或局部高亮的顶点）在重放时按方块光与天空光
 *       分别取最大值（{@link #combineLight(int, int)}），确保暗处仍保持自发光。</li>
 *   <li>覆盖层（overlay）：{@code LivingEntityRenderer.getOverlayCoords} 对未受伤且未闪烁的静止预览实体
 *       固定输出 {@link OverlayTexture#NO_OVERLAY}；重放时直接透传调用方传入的 {@code packedOverlay}
 *       （调用方应传 {@link OverlayTexture#NO_OVERLAY} 或上游渲染器给出的 {@code packedOverlay}，
 *       切勿传 {@code 0}，否则会采样到闪白/受击覆层区域）。</li>
 * </ul>
 */
final class MobModelMesh {
    static final int FLOATS_PER_VERTEX = 8; // x, y, z, u, v, nx, ny, nz
    static final int INTS_PER_VERTEX = 2;   // packed ARGB, packed uv2 lightmap

    static final double NORMAL_EPSILON_SQ = 1.0E-16;
    static final double NORMAL_UNIT_TOLERANCE = 1.0E-4;

    static final byte ELEM_POSITION = 0;
    static final byte ELEM_COLOR = 1;
    static final byte ELEM_UV0 = 2;
    static final byte ELEM_UV1 = 3;
    static final byte ELEM_UV2 = 4;
    static final byte ELEM_NORMAL = 5;

    /** 哨兵数组：表示 {@link VertexFormat} 包含无法捕获的自定义属性（如 {@code GENERIC}），应中止烘焙。 */
    static final byte[] UNSUPPORTED_FORMAT = new byte[0];

    private static final int MESH_OBJECT_OVERHEAD_BYTES = 32;
    private static final int SECTION_OBJECT_OVERHEAD_BYTES = 72;
    private static final int BYTES_PER_VERTEX = FLOATS_PER_VERTEX * Float.BYTES + INTS_PER_VERTEX * Integer.BYTES;

    /**
     * 0..255 到 [0.0f, 1.0f] 的查找表：保证 {@code (int) (UBYTE_TO_FLOAT[c] * 255.0F) == c}
     * 精确无截断偏差，避免 {@code BufferBuilder} 14 参快路径写入颜色字节时出现 off-by-one 变暗。
     */
    private static final float[] UBYTE_TO_FLOAT = new float[256];

    static {
        UBYTE_TO_FLOAT[0] = 0.0F;
        for (int i = 1; i < 255; i++) {
            float value = i / 255.0F;
            if ((int) (value * 255.0F) < i) {
                value = Math.nextUp(value);
            }
            UBYTE_TO_FLOAT[i] = value;
        }
        UBYTE_TO_FLOAT[255] = 1.0F;
    }

    private final Section[] sections;
    private final int vertexCount;
    private final int estimatedBytes;

    private MobModelMesh(Section[] sections, int vertexCount) {
        this.sections = sections;
        this.vertexCount = vertexCount;
        this.estimatedBytes = MESH_OBJECT_OVERHEAD_BYTES
                + sections.length * SECTION_OBJECT_OVERHEAD_BYTES
                + vertexCount * BYTES_PER_VERTEX;
    }

    static MobModelMesh fromSections(List<Section> sectionList) {
        int count = sectionList.size();
        if (count == 0) {
            throw new IllegalArgumentException("MobModelMesh requires at least one non-empty section");
        }
        Section[] array = new Section[count];
        int totalVertices = 0;
        for (int i = 0; i < count; i++) {
            Section section = Objects.requireNonNull(sectionList.get(i), "section");
            array[i] = section;
            totalVertices += section.vertexCount;
        }
        return new MobModelMesh(array, totalVertices);
    }

    /**
     * 检查 {@link VertexFormat} 的属性顺序：
     * <ul>
     *   <li>返回 {@code null}：与标准 6 项 {@code NEW_ENTITY}（POSITION/COLOR/UV0/UV1/UV2/NORMAL）布局完全一致，
     *       可直接走 14 参 {@code VertexConsumer.vertex(...)} 快路径；</li>
     *   <li>返回非空 {@code byte[]}：标准元素但为子集或顺序不同，重放时严格按格式元素逐项提交，
     *       避免向第三方/光影 {@code VertexConsumer} 包装器写入该格式不存在的属性；</li>
     *   <li>返回 {@link #UNSUPPORTED_FORMAT}：包含未知/泛型或重复属性，不能安全烘焙。</li>
     * </ul>
     */
    @Nullable
    static byte[] resolveElementOrder(@Nullable VertexFormat format) {
        if (format == null) {
            return null;
        }
        List<VertexFormatElement> elements = format.getElements();
        byte[] scratch = new byte[elements.size()];
        int len = 0;
        int prevRank = -1;
        int seenMask = 0;
        boolean monotonic = true;
        boolean hasPosition = false;
        for (int i = 0; i < elements.size(); i++) {
            VertexFormatElement element = elements.get(i);
            VertexFormatElement.Usage usage = element.getUsage();
            if (usage == VertexFormatElement.Usage.PADDING) {
                continue;
            }
            byte code;
            switch (usage) {
                case POSITION -> {
                    code = ELEM_POSITION;
                    hasPosition = true;
                }
                case COLOR -> code = ELEM_COLOR;
                case UV -> {
                    int idx = element.getIndex();
                    if (idx == 0) code = ELEM_UV0;
                    else if (idx == 1) code = ELEM_UV1;
                    else if (idx == 2) code = ELEM_UV2;
                    else return UNSUPPORTED_FORMAT;
                }
                case NORMAL -> code = ELEM_NORMAL;
                default -> {
                    return UNSUPPORTED_FORMAT;
                }
            }
            int bit = 1 << code;
            if ((seenMask & bit) != 0) {
                return UNSUPPORTED_FORMAT;
            }
            seenMask |= bit;
            if (code <= prevRank) {
                monotonic = false;
            }
            prevRank = code;
            scratch[len++] = code;
        }
        if (!hasPosition || len == 0) {
            return UNSUPPORTED_FORMAT;
        }
        if (monotonic && len == 6) {
            return null;
        }
        byte[] order = new byte[len];
        System.arraycopy(scratch, 0, order, 0, len);
        return order;
    }

    /**
     * 将烘焙的静态三维几何按 {@code pose} 变换后提交至 {@code buffers}。
     *
     * @param pose          目标渲染姿态栈（读取栈顶矩阵，不会修改栈状态）
     * @param buffers       目标 {@link MultiBufferSource}
     * @param packedLight   调用方环境光照（{@link LightTexture#pack(int, int)}）
     * @param packedOverlay 调用方覆盖层坐标（通常为 {@link OverlayTexture#NO_OVERLAY}）
     */
    void render(PoseStack pose, MultiBufferSource buffers, int packedLight, int packedOverlay) {
        Objects.requireNonNull(pose, "pose");
        Objects.requireNonNull(buffers, "buffers");

        PoseStack.Pose last = pose.last();
        Matrix4f poseMatrix = last.pose();
        Matrix3f normalMatrix = last.normal();

        float m00 = poseMatrix.m00(), m10 = poseMatrix.m10(), m20 = poseMatrix.m20(), m30 = poseMatrix.m30();
        float m01 = poseMatrix.m01(), m11 = poseMatrix.m11(), m21 = poseMatrix.m21(), m31 = poseMatrix.m31();
        float m02 = poseMatrix.m02(), m12 = poseMatrix.m12(), m22 = poseMatrix.m22(), m32 = poseMatrix.m32();

        float n00 = normalMatrix.m00(), n10 = normalMatrix.m10(), n20 = normalMatrix.m20();
        float n01 = normalMatrix.m01(), n11 = normalMatrix.m11(), n21 = normalMatrix.m21();
        float n02 = normalMatrix.m02(), n12 = normalMatrix.m12(), n22 = normalMatrix.m22();

        for (Section section : sections) {
            VertexConsumer consumer = buffers.getBuffer(section.renderType);
            if (consumer == null) {
                continue;
            }
            float[] geometry = section.geometry;
            int[] attributes = section.attributes;
            int count = section.vertexCount;
            byte[] elementOrder = section.elementOrder;
            if (elementOrder == null) {
                for (int i = 0, fi = 0, ai = 0; i < count; i++, fi += FLOATS_PER_VERTEX, ai += INTS_PER_VERTEX) {
                    float x = geometry[fi];
                    float y = geometry[fi + 1];
                    float z = geometry[fi + 2];
                    float u = geometry[fi + 3];
                    float v = geometry[fi + 4];
                    float nx = geometry[fi + 5];
                    float ny = geometry[fi + 6];
                    float nz = geometry[fi + 7];

                    float tx = m00 * x + m10 * y + m20 * z + m30;
                    float ty = m01 * x + m11 * y + m21 * z + m31;
                    float tz = m02 * x + m12 * y + m22 * z + m32;

                    float tnx = n00 * nx + n10 * ny + n20 * nz;
                    float tny = n01 * nx + n11 * ny + n21 * nz;
                    float tnz = n02 * nx + n12 * ny + n22 * nz;
                    double lenSq = (double) tnx * tnx + (double) tny * tny + (double) tnz * tnz;
                    if (lenSq > NORMAL_EPSILON_SQ && Double.isFinite(lenSq)) {
                        if (Math.abs(lenSq - 1.0) > NORMAL_UNIT_TOLERANCE) {
                            double invLen = 1.0 / Math.sqrt(lenSq);
                            tnx = (float) (tnx * invLen);
                            tny = (float) (tny * invLen);
                            tnz = (float) (tnz * invLen);
                        }
                    } else {
                        tnx = 0.0F;
                        tny = 1.0F;
                        tnz = 0.0F;
                    }

                    int argb = attributes[ai];
                    int light = combineLight(attributes[ai + 1], packedLight);

                    float r = UBYTE_TO_FLOAT[(argb >>> 16) & 0xFF];
                    float g = UBYTE_TO_FLOAT[(argb >>> 8) & 0xFF];
                    float b = UBYTE_TO_FLOAT[argb & 0xFF];
                    float a = UBYTE_TO_FLOAT[(argb >>> 24) & 0xFF];

                    consumer.vertex(tx, ty, tz, r, g, b, a, u, v, packedOverlay, light, tnx, tny, tnz);
                }
            } else {
                renderOrderedSection(consumer, geometry, attributes, count, elementOrder,
                        m00, m10, m20, m30, m01, m11, m21, m31, m02, m12, m22, m32,
                        n00, n10, n20, n01, n11, n21, n02, n12, n22,
                        packedLight, packedOverlay);
            }
        }
    }

    private static void renderOrderedSection(
            VertexConsumer consumer, float[] geometry, int[] attributes, int count, byte[] elementOrder,
            float m00, float m10, float m20, float m30,
            float m01, float m11, float m21, float m31,
            float m02, float m12, float m22, float m32,
            float n00, float n10, float n20,
            float n01, float n11, float n21,
            float n02, float n12, float n22,
            int packedLight, int packedOverlay) {
        for (int i = 0, fi = 0, ai = 0; i < count; i++, fi += FLOATS_PER_VERTEX, ai += INTS_PER_VERTEX) {
            float x = geometry[fi];
            float y = geometry[fi + 1];
            float z = geometry[fi + 2];
            float u = geometry[fi + 3];
            float v = geometry[fi + 4];
            float nx = geometry[fi + 5];
            float ny = geometry[fi + 6];
            float nz = geometry[fi + 7];

            float tx = m00 * x + m10 * y + m20 * z + m30;
            float ty = m01 * x + m11 * y + m21 * z + m31;
            float tz = m02 * x + m12 * y + m22 * z + m32;

            int argb = attributes[ai];
            int light = combineLight(attributes[ai + 1], packedLight);

            for (byte elem : elementOrder) {
                switch (elem) {
                    case ELEM_POSITION -> consumer.vertex(tx, ty, tz);
                    case ELEM_COLOR -> consumer.color(
                            (argb >>> 16) & 0xFF, (argb >>> 8) & 0xFF, argb & 0xFF, (argb >>> 24) & 0xFF);
                    case ELEM_UV0 -> consumer.uv(u, v);
                    case ELEM_UV1 -> consumer.overlayCoords(packedOverlay);
                    case ELEM_UV2 -> consumer.uv2(light);
                    case ELEM_NORMAL -> {
                        float tnx = n00 * nx + n10 * ny + n20 * nz;
                        float tny = n01 * nx + n11 * ny + n21 * nz;
                        float tnz = n02 * nx + n12 * ny + n22 * nz;
                        double lenSq = (double) tnx * tnx + (double) tny * tny + (double) tnz * tnz;
                        if (lenSq > NORMAL_EPSILON_SQ && Double.isFinite(lenSq)) {
                            if (Math.abs(lenSq - 1.0) > NORMAL_UNIT_TOLERANCE) {
                                double invLen = 1.0 / Math.sqrt(lenSq);
                                tnx = (float) (tnx * invLen);
                                tny = (float) (tny * invLen);
                                tnz = (float) (tnz * invLen);
                            }
                        } else {
                            tnx = 0.0F;
                            tny = 1.0F;
                            tnz = 0.0F;
                        }
                        consumer.normal(tnx, tny, tnz);
                    }
                    default -> {}
                }
            }
            consumer.endVertex();
        }
    }

    int vertexCount() {
        return vertexCount;
    }

    int sectionCount() {
        return sections.length;
    }

    /** 返回该烘焙网格在 JVM 堆中的近似字节占用，供渲染缓存做全局内存上限控制。 */
    int estimatedBytes() {
        return estimatedBytes;
    }

    /**
     * 合并探测期记录的顶点光照与重放期调用方光照：
     * 普通顶点在 {@code PROBE_LIGHT = 0} 探测下记录 {@code 0}，走零开销快路径直接返回 {@code callerLight}；
     * 自发光顶点按 block / sky 两通道分别取最大值并钳位至 {@code [0, 15]}。
     */
    static int combineLight(int recordedLight, int callerLight) {
        if (recordedLight == 0) {
            return callerLight;
        }
        int block = Math.max(clampLightChannel(LightTexture.block(recordedLight)),
                clampLightChannel(LightTexture.block(callerLight)));
        int sky = Math.max(clampLightChannel(LightTexture.sky(recordedLight)),
                clampLightChannel(LightTexture.sky(callerLight)));
        return LightTexture.pack(block, sky);
    }

    private static int clampLightChannel(int channel) {
        return channel <= 0 ? 0 : Math.min(15, channel);
    }

    static final class Section {
        final RenderType renderType;
        final float[] geometry;
        final int[] attributes;
        final int vertexCount;
        @Nullable final byte[] elementOrder;

        Section(RenderType renderType, float[] geometry, int[] attributes, int vertexCount,
                @Nullable byte[] elementOrder) {
            this.renderType = Objects.requireNonNull(renderType, "renderType");
            this.geometry = Objects.requireNonNull(geometry, "geometry");
            this.attributes = Objects.requireNonNull(attributes, "attributes");
            if (vertexCount <= 0
                    || geometry.length != vertexCount * FLOATS_PER_VERTEX
                    || attributes.length != vertexCount * INTS_PER_VERTEX) {
                throw new IllegalArgumentException("Invalid MobModelMesh section buffer lengths");
            }
            this.vertexCount = vertexCount;
            this.elementOrder = elementOrder;
        }
    }
}
