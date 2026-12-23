package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.MobModelDollItem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/** Renderer for R11's four independent Blockbench meshes and sampled bone timelines. */
final class GooseModelRenderer {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(
            "rs_integration", "textures/block/goose_doll.png");
    private static final int[][] FACE_AXES = {{2,-1,-1,-2},{2,1,1,-2},{0,-1,3,-2},{0,1,-3,-2},{1,1,1,3},{1,-1,1,-3}};
    private static final int[][] FACE_ORDERS = buildFaceOrders();
    private static final float[] FACE_NX = {0, 0, -1, 1, 0, 0};
    private static final float[] FACE_NY = {0, 0, 0, 0, 1, -1};
    private static final float[] FACE_NZ = {-1, 1, 0, 0, 0, 0};
    private static final float INV_TEX = GooseRig.INV_TEX;
    private static final float[] EYES_OPEN_UV = {7F * INV_TEX, 7F * INV_TEX, 15F * INV_TEX, 14F * INV_TEX};
    private static final float[] EYES_CLOSED_UV = {0F * INV_TEX, 52F * INV_TEX, 8F * INV_TEX, 59F * INV_TEX};
    private static final float PIXEL = 1F / 16F;

    private static final class RenderScratch {
        final Matrix4f partMat = new Matrix4f();
        final Matrix3f boneNorm = new Matrix3f();
        final Matrix3f partNorm = new Matrix3f();
    }

    private static final ThreadLocal<RenderScratch> SCRATCH = ThreadLocal.withInitial(RenderScratch::new);

    private static ResourceLocation cachedFedId;
    private static ItemStack cachedFedStack = ItemStack.EMPTY;

    private GooseModelRenderer() {}

    private static int[][] buildFaceOrders() {
        int[][] orders = new int[6][4];
        for (int f = 0; f < 6; f++) {
            int[] d = FACE_AXES[f];
            orders[f][0] = faceVertex(d, -1, -1);
            orders[f][1] = faceVertex(d, 1, -1);
            orders[f][2] = faceVertex(d, 1, 1);
            orders[f][3] = faceVertex(d, -1, 1);
        }
        return orders;
    }

    private static int faceVertex(int[] d, int a, int b) {
        int bits = d[1] > 0 ? 1 << d[0] : 0;
        if (a * d[2] > 0) bits |= 1 << (Math.abs(d[2]) - 1);
        if (b * d[3] > 0) bits |= 1 << (Math.abs(d[3]) - 1);
        return bits;
    }

    static void draw(PoseStack pose, MultiBufferSource buffers, int light, int overlay, DollDisplayStyle style,
                     GooseRig.Action action, float elapsed, ResourceLocation fedType, float playerJump) {
        GooseRig rig = GooseRig.of(style);
        GooseRig.Part[] parts = rig.parts();
        Matrix4f[] bones = rig.pose(action, elapsed);
        float duration = rig.duration(action);
        float t = elapsed < 0 || duration <= 0 ? 0 : Math.max(0, Math.min(1, elapsed / duration));
        VertexConsumer out = buffers.getBuffer(RenderType.entityCutoutNoCull(TEXTURE));
        pose.pushPose();
        pose.translate(.5F, 0, .5F);
        if (action == GooseRig.Action.JUMP && playerJump >= 0) {
            float jumpDuration = Math.max(1F, rig.duration(GooseRig.Action.JUMP));
            float phase = Math.min(1, playerJump / jumpDuration);
            float impulse = (float) Math.sin(Math.PI * phase);
            pose.translate(0, .11F * impulse, 0);
        }
        // 外层统一缩放 PIXEL，避免在部件循环内反复 pushPose/popPose 分配矩阵
        pose.pushPose();
        pose.scale(PIXEL, PIXEL, PIXEL);
        PoseStack.Pose base = pose.last();
        Matrix4f baseMat = base.pose();
        Matrix3f baseNorm = base.normal();
        if (bones == null) {
            for (int i = 0; i < parts.length; ++i) {
                drawPart(out, baseMat, baseNorm, parts[i], rig, action, t, light, overlay);
            }
        } else {
            RenderScratch s = SCRATCH.get();
            for (int i = 0; i < parts.length; ++i) {
                Matrix4f bone = bones[i];
                if (bone == null) {
                    drawPart(out, baseMat, baseNorm, parts[i], rig, action, t, light, overlay);
                } else {
                    baseMat.mul(bone, s.partMat);
                    // 骨骼变换为纯刚体旋转+平移，左上 3x3 已是正交旋转阵，无需再求逆转置
                    s.partNorm.set(baseNorm).mul(s.boneNorm.set(bone));
                    drawPart(out, s.partMat, s.partNorm, parts[i], rig, action, t, light, overlay);
                }
            }
        }
        pose.popPose();
        if (action == GooseRig.Action.FEED && fedType != null) {
            drawFedModel(pose, buffers, light, fedType, style, t);
        }
        pose.popPose();
    }

    private static void drawPart(VertexConsumer out, Matrix4f mat, Matrix3f norm, GooseRig.Part part,
                                 GooseRig rig, GooseRig.Action action, float t, int light, int overlay) {
        boolean isHead = part.head();
        boolean eyesOpen = isHead && rig.eyesOpen(action, t);
        float[][] vertices = part.v();
        float[][] faces = part.uv();

        for (int f = 0; f < 6; ++f) {
            float[] uv = faces[f];
            if (uv == null) continue;
            if (isHead && f == 0) {
                uv = eyesOpen ? EYES_OPEN_UV : EYES_CLOSED_UV;
            }
            int[] bits = FACE_ORDERS[f];
            float u0 = uv[0], v0 = uv[1], u1 = uv[2], v1 = uv[3];
            float nx = FACE_NX[f], ny = FACE_NY[f], nz = FACE_NZ[f];

            float[] v = vertices[bits[0]];
            out.vertex(mat, v[0], v[1], v[2]).color(255, 255, 255, 255).uv(u0, v0)
                    .overlayCoords(overlay).uv2(light).normal(norm, nx, ny, nz).endVertex();
            v = vertices[bits[1]];
            out.vertex(mat, v[0], v[1], v[2]).color(255, 255, 255, 255).uv(u1, v0)
                    .overlayCoords(overlay).uv2(light).normal(norm, nx, ny, nz).endVertex();
            v = vertices[bits[2]];
            out.vertex(mat, v[0], v[1], v[2]).color(255, 255, 255, 255).uv(u1, v1)
                    .overlayCoords(overlay).uv2(light).normal(norm, nx, ny, nz).endVertex();
            v = vertices[bits[3]];
            out.vertex(mat, v[0], v[1], v[2]).color(255, 255, 255, 255).uv(u0, v1)
                    .overlayCoords(overlay).uv2(light).normal(norm, nx, ny, nz).endVertex();
        }
    }

    private static ItemStack fedStack(ResourceLocation id) {
        if (!id.equals(cachedFedId) || cachedFedStack.isEmpty()) {
            cachedFedId = id;
            cachedFedStack = MobModelDollItem.create(id);
        }
        return cachedFedStack;
    }

    private static void drawFedModel(PoseStack pose, MultiBufferSource buffers, int light,
                                     ResourceLocation id, DollDisplayStyle style, float t) {
        if (t > .51F) return;
        float p = Math.max(0, Math.min(1, (t - .08F) / .43F));
        float shrink = 1 - .98F * Math.max(0, Math.min(1, (t - .30F) / .20F));
        float arc = (float) Math.sin(Math.PI * p);

        float x, y, z, baseSize;
        switch (style) {
            case UPSIDE_DOWN -> {
                x = -0.28F + 0.11F * p;
                y = 0.16F + 0.13F * p + 0.10F * arc;
                z = -0.56F + 0.21F * p - 0.08F * arc;
                baseSize = 0.30F;
            }
            case MINI -> {
                x = -0.04F + 0.07F * p;
                y = 0.08F + 0.05F * p + 0.07F * arc;
                z = -0.40F + 0.16F * p - 0.05F * arc;
                baseSize = 0.20F;
            }
            case BIG -> {
                x = -0.24F + 0.19F * p;
                y = 1.05F + 0.39F * p + 0.22F * arc;
                z = -0.95F + 0.39F * p - 0.16F * arc;
                baseSize = 0.52F;
            }
            default -> {
                x = -0.12F + 0.12F * p;
                y = 0.30F + 0.26F * p + 0.16F * arc;
                z = -0.58F + 0.24F * p - 0.10F * arc;
                baseSize = 0.36F;
            }
        }
        float size = baseSize * shrink;
        pose.pushPose();
        pose.translate(x, y, z);
        pose.scale(size, size, size);
        Minecraft mc = Minecraft.getInstance();
        mc.getItemRenderer().renderStatic(fedStack(id), ItemDisplayContext.NONE, light, OverlayTexture.NO_OVERLAY,
                pose, buffers, mc.level, 0);
        pose.popPose();
    }
}
