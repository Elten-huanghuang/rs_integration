package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** 两片镜像小鞘翅，随飞行状态展开和扇动。 */
final class DollWingRenderer {
    private static final RenderType WING = RenderType.entityCutoutNoCull(
            ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "textures/block/huang_love_doll_wing.png"));
    private static final float UNIT = 1F / 16F;

    private DollWingRenderer() {}

    static void render(PoseStack pose, MultiBufferSource buffers, int light, int overlay, float spread, float age) {
        VertexConsumer vertices = buffers.getBuffer(WING);
        float flutter = Mth.sin(age * 0.26F) * 0.115F * spread;
        for (int side = -1; side <= 1; side += 2) {
            for (int face = -1; face <= 1; face += 2) {
                float first = side * face == 1 ? 0F : 11F;
                float last = 11F - first;
                vertex(pose.last(), vertices, light, overlay, spread, flutter, side, face, first, 0);
                vertex(pose.last(), vertices, light, overlay, spread, flutter, side, face, first, 9);
                vertex(pose.last(), vertices, light, overlay, spread, flutter, side, face, last, 9);
                vertex(pose.last(), vertices, light, overlay, spread, flutter, side, face, last, 0);
            }
        }
    }

    private static void vertex(PoseStack.Pose pose, VertexConsumer vertices, int light, int overlay,
                               float spread, float flutter, int side, int face, float u, float v) {
        float w = u * 0.83F;
        float h = (3.1F - v) * 0.58F;
        float x = 8F + side * (1.19F + Mth.lerp(spread, 0.72F * (w * 0.73F + h * 0.69F), w));
        float y = 5.9F + Mth.lerp(spread, 0.78F * (-w * 0.69F + h * 0.73F), h);
        float z = 13.1F + 0.09F * u + face * 0.12F + w * flutter;
        int tint = face == 1 ? 255 : 229;
        vertices.vertex(pose.pose(), x * UNIT, y * UNIT, z * UNIT)
                .color(tint, tint, tint, 255).uv(u * UNIT, v * UNIT)
                .overlayCoords(overlay).uv2(light).normal(pose.normal(), 0F, 0F, face).endVertex();
    }
}
