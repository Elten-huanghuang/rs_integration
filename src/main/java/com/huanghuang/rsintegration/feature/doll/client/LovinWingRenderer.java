package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** 独立的右肩羽翼，挂在上身局部坐标中，仅随姿势和呼吸摆动。 */
final class LovinWingRenderer {
    private static final ResourceLocation TEXTURE =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/block/lovin_doll_wing.png");
    private static final float UNIT = 1F / 16F;

    private LovinWingRenderer() {}

    static void render(PoseStack pose, MultiBufferSource buffers, int light, int overlay, float spread, float age) {
        var vertices = buffers.getBuffer(RenderType.entityCutoutNoCull(TEXTURE));
        pose.pushPose();
        pose.translate(9.6F * UNIT, 4.6F * UNIT, 12.55F * UNIT);
        pose.mulPose(Axis.YN.rotationDegrees(23F + 4F * Mth.sin(age * 0.1F)));
        pose.mulPose(Axis.ZP.rotationDegrees(-24F * (1F - spread) + 3F * Mth.sin(age * 0.1F)));
        for (int side = -1; side <= 1; side += 2) {
            int start = side > 0 ? 0 : 16;
            int end = 16 - start;
            vertex(pose.last(), vertices, light, overlay, start, 0, side);
            vertex(pose.last(), vertices, light, overlay, start, 16, side);
            vertex(pose.last(), vertices, light, overlay, end, 16, side);
            vertex(pose.last(), vertices, light, overlay, end, 0, side);
        }
        pose.popPose();
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer vertices, int light, int overlay,
                               int u, int v, int side) {
        vertices.vertex(pose.pose(), u * 0.72F * UNIT, (10 - v) * 0.72F * UNIT, side * 0.07F * UNIT)
                .color(255, 255, 255, 255).uv(u * UNIT, v * UNIT).overlayCoords(overlay).uv2(light)
                .normal(pose.normal(), 0F, 0F, side).endVertex();
    }
}
