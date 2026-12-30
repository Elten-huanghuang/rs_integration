package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.DollBlock;
import com.huanghuang.rsintegration.feature.doll.DollBlockEntity;
import com.huanghuang.rsintegration.feature.doll.GooseReaction;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.DollLaughAnimation;
import com.huanghuang.rsintegration.feature.doll.DollRegistry;
import com.huanghuang.rsintegration.core.RsiItems;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/** 玩偶动态渲染器：共用命名变体，晃晃玩偶另有大笑动画。 */
public final class DollBlockEntityRenderer implements BlockEntityRenderer<DollBlockEntity> {

    static final ResourceLocation HUANG_SKIN =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/block/huang_love_doll.png");
    static final ResourceLocation KK_SKIN =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/block/kk_doll.png");
    static final ResourceLocation PHOEBE_SKIN =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/block/phoebe_doll.png");
    static final ResourceLocation LOVIN_SKIN =
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/block/lovin_doll.png");
    private static final float UNIT = 1.0F / 16.0F;
    /** 坐姿玩偶总高 13.8 像素，倒立翻转枢轴取其半高使头顶恰好贴地。 */
    private static final float MODEL_HALF_HEIGHT = 6.9F * UNIT;

    public DollBlockEntityRenderer(BlockEntityRendererProvider.Context context) {}

    static ResourceLocation skin(Item item) {
        if (item == RsiItems.LOVIN_DOLL.get()) return LOVIN_SKIN;
        if (RsiItems.PHOEBE_DOLL.isPresent() && item == RsiItems.PHOEBE_DOLL.get()) return PHOEBE_SKIN;
        if (item == RsiItems.KK_DOLL.get()) return KK_SKIN;
        return HUANG_SKIN;
    }

    @Override
    public void render(DollBlockEntity entity, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = entity.getBlockState();
        if (state.is(DollRegistry.GOOSE_DOLL.get())) {
            renderGoose(entity, partialTick, poseStack, bufferSource, packedLight);
            return;
        }
        boolean laughing = state.hasProperty(DollBlock.LAUGHING) && state.getValue(DollBlock.LAUGHING);
        DollDisplayStyle style = state.hasProperty(DollBlock.STYLE)
                ? state.getValue(DollBlock.STYLE) : DollDisplayStyle.NORMAL;
        var skin = skin(state.getBlock().asItem());
        boolean lovin = skin.equals(LOVIN_SKIN);
        if (!lovin && !laughing && style == DollDisplayStyle.NORMAL) {
            return;
        }

        DollLaughAnimation.Pose pose = laughing
                ? DollLaughAnimation.sample(entity.getClientLaughElapsedTicks(partialTick), entity.getClientLaughDuration())
                : DollLaughAnimation.Pose.IDLE;

        float yaw = facingDegrees(state.getValue(DollBlock.FACING));
        float spread = -1F, time = 0;
        if (lovin && LovinClient.active()) {
            var frame = LovinReactionRenderer.sample(entity, partialTick);
            pose = frame.pose();
            yaw += frame.yaw();
            spread = frame.spread();
            time = frame.time();
        }
        poseStack.pushPose();
        // 对齐方块朝向（模型静息正面朝 NORTH / -Z，与 blockstate 旋转方向一致）。
        poseStack.translate(0.5F, 0.0F, 0.5F);
        poseStack.mulPose(Axis.YN.rotationDegrees(yaw));
        poseStack.translate(-0.5F, 0.0F, -0.5F);

        renderDoll(poseStack, bufferSource, packedLight, packedOverlay, style, pose, spread, time, skin);
        poseStack.popPose();
    }

    private static void renderGoose(DollBlockEntity entity, float partialTick, PoseStack poseStack,
                                    MultiBufferSource bufferSource, int packedLight) {
        BlockState state = entity.getBlockState();
        DollDisplayStyle style = state.hasProperty(DollBlock.STYLE)
                ? state.getValue(DollBlock.STYLE) : DollDisplayStyle.NORMAL;
        float elapsed = entity.gooseElapsed(partialTick);
        GooseRig rig = GooseRig.of(style);
        GooseRig.Action action = entity.gooseReaction() == GooseReaction.PET
                ? GooseRig.Action.PET : GooseRig.Action.FEED;
        if (elapsed < 0 || elapsed >= rig.duration(action)) {
            elapsed = -1;
            action = GooseRig.Action.PET;
        }
        poseStack.pushPose();
        poseStack.translate(.5F, 0, .5F);
        poseStack.mulPose(Axis.YN.rotationDegrees(state.getValue(DollBlock.FACING).toYRot() + 180F));
        poseStack.translate(-.5F, 0, -.5F);
        GooseModelRenderer.draw(poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY, style,
                action, elapsed, entity.gooseFedType(), -1);
        poseStack.popPose();
    }

    /** 方块实体与 Curios 头饰共用坐姿和命名变体。 */
    static void renderDoll(PoseStack poseStack, MultiBufferSource bufferSource,
                           int packedLight, int packedOverlay, DollDisplayStyle style,
                           DollLaughAnimation.Pose pose, float wingSpread, float age, ResourceLocation skin) {
        VertexConsumer consumer = bufferSource.getBuffer(RenderType.entityCutoutNoCull(skin));

        poseStack.pushPose();
        float scale = style.scale();
        if (scale != 1.0F) {
            // 围绕底面中心缩放，保证迷你和 2x2x2 巨型形态均稳稳贴地。
            poseStack.translate(0.5F, 0.0F, 0.5F);
            poseStack.scale(scale, scale, scale);
            poseStack.translate(-0.5F, 0.0F, -0.5F);
        }
        if (style.isUpsideDown()) {
            // 绕 Z 轴翻转 180°，头顶着地倒立且正面仍朝向 -Z。
            poseStack.translate(0.5F, MODEL_HALF_HEIGHT, 0.5F);
            poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
            poseStack.translate(-0.5F, -MODEL_HALF_HEIGHT, -0.5F);
        }

        // 1. 坐姿双腿（随笑声轻微颠脚）
        renderLeftLeg(poseStack, consumer, packedLight, packedOverlay, pose.leftLegKickDeg());
        renderRightLeg(poseStack, consumer, packedLight, packedOverlay, pose.rightLegKickDeg());

        // 2. 上半身群组：围绕腰部枢轴 (8.0, 1.0, 11.0) 向前弯腰与左右摇晃
        poseStack.pushPose();
        rotateAround(poseStack, 8.0F, 1.0F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.XN.rotationDegrees(pose.torsoBendForwardDeg()));
                    poseStack.mulPose(Axis.ZP.rotationDegrees(pose.torsoSwayZDeg()));
                });

        renderTorso(poseStack, consumer, packedLight, packedOverlay);
        renderHead(poseStack, consumer, packedLight, packedOverlay, pose.headNodForwardDeg(), pose.headTiltZDeg());
        renderLeftArm(poseStack, consumer, packedLight, packedOverlay, pose.armPitchDeg(), pose.armInwardDeg());
        renderRightArm(poseStack, consumer, packedLight, packedOverlay, pose.armPitchDeg(), pose.armInwardDeg());
        if (wingSpread >= 0F) {
            if (LOVIN_SKIN.equals(skin)) {
                LovinWingRenderer.render(poseStack, bufferSource, packedLight, packedOverlay, wingSpread, age);
            } else if (HUANG_SKIN.equals(skin)) {
                DollWingRenderer.render(poseStack, bufferSource, packedLight, packedOverlay, wingSpread, age);
            }
        }

        poseStack.popPose();
        poseStack.popPose();
    }

    private static void renderTorso(PoseStack poseStack, VertexConsumer consumer, int light, int overlay) {
        drawBox(poseStack, consumer, light, overlay,
                5.6F, 0.2F, 9.6F, 10.4F, 6.2F, 12.4F,
                uv(5, 5, 7, 8, 0), uv(8, 5, 10, 8, 0),
                uv(7, 5, 8, 8, 0), uv(4, 5, 5, 8, 0),
                uv(5, 5, 7, 4, 0), uv(7, 5, 9, 4, 0));
        drawBox(poseStack, consumer, light, overlay,
                5.5F, 0.1F, 9.5F, 10.5F, 6.3F, 12.5F,
                uv(5, 9, 7, 12, 0), uv(8, 9, 10, 12, 0),
                uv(7, 9, 8, 12, 0), uv(4, 9, 5, 12, 0),
                uv(5, 9, 7, 8, 0), uv(7, 9, 9, 8, 0));
    }

    private static void renderHead(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                   float nodForwardDeg, float tiltZDeg) {
        poseStack.pushPose();
        rotateAround(poseStack, 8.0F, 6.2F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.XN.rotationDegrees(nodForwardDeg));
                    poseStack.mulPose(Axis.ZP.rotationDegrees(tiltZDeg));
                });
        drawBox(poseStack, consumer, light, overlay,
                4.35F, 6.2F, 7.35F, 11.65F, 13.5F, 14.65F,
                uv(2, 2, 4, 4, 0), uv(6, 2, 8, 4, 0),
                uv(4, 2, 6, 4, 0), uv(0, 2, 2, 4, 0),
                uv(2, 2, 4, 0, 0), uv(4, 0, 6, 2, 0));
        drawBox(poseStack, consumer, light, overlay,
                4.1F, 6.2F, 7.0F, 11.8F, 13.8F, 14.675F,
                uv(10, 2, 12, 4, 0), uv(14, 2, 16, 4, 0),
                uv(12, 2, 14, 4, 0), uv(8, 2, 10, 4, 0),
                uv(10, 2, 12, 0, 0), uv(12, 0, 14, 2, 0));
        poseStack.popPose();
    }

    private static void renderLeftArm(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                      float pitchDeg, float inwardDeg) {
        poseStack.pushPose();
        rotateAround(poseStack, 4.95F, 5.1F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.YN.rotationDegrees(inwardDeg));
                    poseStack.mulPose(Axis.XP.rotationDegrees(pitchDeg));
                });
        drawBox(poseStack, consumer, light, overlay,
                4.2F, 4.1F, 6.6F, 5.7F, 6.1F, 12.2F,
                uv(9.75F, 12, 10.5F, 13, 180), uv(9, 12, 9.75F, 13, 0),
                uv(9.75F, 13, 10.5F, 16, 90), uv(8, 13, 9, 16, 270),
                uv(9, 13, 9.75F, 16, 180), uv(10.5F, 13, 11.5F, 16, 0));
        drawBox(poseStack, consumer, light, overlay,
                4.1F, 4.0F, 6.5F, 5.8F, 6.2F, 12.3F,
                uv(13.75F, 12, 14.5F, 13, 180), uv(13, 12, 13.75F, 13, 0),
                uv(13.75F, 13, 14.5F, 16, 90), uv(12, 13, 13, 16, 270),
                uv(13, 13, 13.75F, 16, 180), uv(14.5F, 13, 15.5F, 16, 0));
        poseStack.popPose();
    }

    private static void renderRightArm(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                       float pitchDeg, float inwardDeg) {
        poseStack.pushPose();
        rotateAround(poseStack, 11.05F, 5.1F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.YP.rotationDegrees(inwardDeg));
                    poseStack.mulPose(Axis.XP.rotationDegrees(pitchDeg));
                });
        drawBox(poseStack, consumer, light, overlay,
                10.3F, 4.1F, 6.6F, 11.8F, 6.1F, 12.2F,
                uv(11.75F, 4, 12.5F, 5, 180), uv(11, 4, 11.75F, 5, 0),
                uv(11.75F, 5, 12.5F, 8, 90), uv(10, 5, 11, 8, 270),
                uv(11, 5, 11.75F, 8, 180), uv(12.5F, 5, 13.5F, 8, 0));
        drawBox(poseStack, consumer, light, overlay,
                10.2F, 4.0F, 6.5F, 11.9F, 6.2F, 12.3F,
                uv(11.75F, 8, 12.5F, 9, 180), uv(11, 8, 11.75F, 9, 0),
                uv(11.75F, 9, 12.5F, 12, 90), uv(10, 9, 11, 12, 270),
                uv(11, 9, 11.75F, 12, 180), uv(12.5F, 9, 13.5F, 12, 0));
        poseStack.popPose();
    }

    private static void renderLeftLeg(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                      float kickDeg) {
        poseStack.pushPose();
        rotateAround(poseStack, 8.0F, 0.2F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.YP.rotationDegrees(-22.5F));
                    poseStack.mulPose(Axis.XP.rotationDegrees(kickDeg));
                });
        drawBox(poseStack, consumer, light, overlay,
                8.0F, 0.1F, 4.0F, 10.0F, 2.1F, 10.0F,
                uv(2, 4, 3, 5, 0), uv(1, 4, 2, 5, 0),
                uv(2, 5, 3, 8, 90), uv(0, 8, 1, 5, 90),
                uv(2, 8, 1, 5, 0), uv(3, 5, 4, 8, 0));
        drawBox(poseStack, consumer, light, overlay,
                7.9F, 0.0F, 3.9F, 10.1F, 2.2F, 10.1F,
                uv(2, 8, 3, 9, 0), uv(1, 8, 2, 9, 0),
                uv(2, 9, 3, 12, 90), uv(0, 12, 1, 9, 90),
                uv(2, 12, 1, 9, 0), uv(3, 9, 4, 12, 0));
        poseStack.popPose();
    }

    private static void renderRightLeg(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                       float kickDeg) {
        poseStack.pushPose();
        rotateAround(poseStack, 8.0F, 0.2F, 11.0F,
                () -> {
                    poseStack.mulPose(Axis.YP.rotationDegrees(22.5F));
                    poseStack.mulPose(Axis.XP.rotationDegrees(kickDeg));
                });
        drawBox(poseStack, consumer, light, overlay,
                6.0F, 0.1F, 4.0F, 8.0F, 2.1F, 10.0F,
                uv(6, 12, 7, 13, 0), uv(5, 12, 6, 13, 0),
                uv(6, 13, 7, 16, 90), uv(4, 16, 5, 13, 90),
                uv(6, 16, 5, 13, 0), uv(7, 13, 8, 16, 0));
        drawBox(poseStack, consumer, light, overlay,
                5.9F, 0.0F, 3.9F, 8.1F, 2.2F, 10.1F,
                uv(2, 12, 3, 13, 0), uv(1, 12, 2, 13, 0),
                uv(2, 13, 3, 16, 90), uv(0, 16, 1, 13, 90),
                uv(2, 16, 1, 13, 0), uv(3, 13, 4, 16, 0));
        poseStack.popPose();
    }

    private static void rotateAround(PoseStack poseStack, float ox, float oy, float oz, Runnable rotation) {
        poseStack.translate(ox * UNIT, oy * UNIT, oz * UNIT);
        rotation.run();
        poseStack.translate(-ox * UNIT, -oy * UNIT, -oz * UNIT);
    }

    static float facingDegrees(Direction facing) {
        return switch (facing) {
            case EAST -> 90.0F;
            case SOUTH -> 180.0F;
            case WEST -> 270.0F;
            default -> 0.0F;
        };
    }

    private record FaceUv(float u0, float v0, float u1, float v1, int rotationDeg) {}

    private static FaceUv uv(float u0, float v0, float u1, float v1, int rotationDeg) {
        return new FaceUv(u0 * UNIT, v0 * UNIT, u1 * UNIT, v1 * UNIT, rotationDeg);
    }

    private static void drawBox(PoseStack poseStack, VertexConsumer consumer, int light, int overlay,
                                float x0, float y0, float z0, float x1, float y1, float z1,
                                FaceUv north, FaceUv south, FaceUv west, FaceUv east, FaceUv up, FaceUv down) {
        float fx0 = x0 * UNIT;
        float fy0 = y0 * UNIT;
        float fz0 = z0 * UNIT;
        float fx1 = x1 * UNIT;
        float fy1 = y1 * UNIT;
        float fz1 = z1 * UNIT;

        PoseStack.Pose last = poseStack.last();
        Matrix4f pose = last.pose();
        Matrix3f normal = last.normal();

        drawQuad(consumer, pose, normal, light, overlay,
                fx1, fy1, fz0, fx0, fy1, fz0, fx0, fy0, fz0, fx1, fy0, fz0, 0, 0, -1, north);
        drawQuad(consumer, pose, normal, light, overlay,
                fx0, fy1, fz1, fx1, fy1, fz1, fx1, fy0, fz1, fx0, fy0, fz1, 0, 0, 1, south);
        drawQuad(consumer, pose, normal, light, overlay,
                fx0, fy1, fz0, fx0, fy1, fz1, fx0, fy0, fz1, fx0, fy0, fz0, -1, 0, 0, west);
        drawQuad(consumer, pose, normal, light, overlay,
                fx1, fy1, fz1, fx1, fy1, fz0, fx1, fy0, fz0, fx1, fy0, fz1, 1, 0, 0, east);
        drawQuad(consumer, pose, normal, light, overlay,
                fx0, fy1, fz0, fx1, fy1, fz0, fx1, fy1, fz1, fx0, fy1, fz1, 0, 1, 0, up);
        drawQuad(consumer, pose, normal, light, overlay,
                fx0, fy0, fz1, fx1, fy0, fz1, fx1, fy0, fz0, fx0, fy0, fz0, 0, -1, 0, down);
    }

    private static void drawQuad(VertexConsumer consumer, Matrix4f pose, Matrix3f normal,
                                 int light, int overlay,
                                 float x0, float y0, float z0,
                                 float x1, float y1, float z1,
                                 float x2, float y2, float z2,
                                 float x3, float y3, float z3,
                                 float nx, float ny, float nz,
                                 FaceUv uv) {
        float[] us = {uv.u0, uv.u1, uv.u1, uv.u0};
        float[] vs = {uv.v0, uv.v0, uv.v1, uv.v1};
        int shift = Math.floorMod(uv.rotationDeg / 90, 4);
        int i0 = Math.floorMod(-shift, 4);
        int i1 = Math.floorMod(1 - shift, 4);
        int i2 = Math.floorMod(2 - shift, 4);
        int i3 = Math.floorMod(3 - shift, 4);

        putVertex(consumer, pose, normal, x0, y0, z0, us[i0], vs[i0], overlay, light, nx, ny, nz);
        putVertex(consumer, pose, normal, x1, y1, z1, us[i1], vs[i1], overlay, light, nx, ny, nz);
        putVertex(consumer, pose, normal, x2, y2, z2, us[i2], vs[i2], overlay, light, nx, ny, nz);
        putVertex(consumer, pose, normal, x3, y3, z3, us[i3], vs[i3], overlay, light, nx, ny, nz);
    }

    private static void putVertex(VertexConsumer consumer, Matrix4f pose, Matrix3f normal,
                                  float x, float y, float z, float u, float v,
                                  int overlay, int light, float nx, float ny, float nz) {
        consumer.vertex(pose, x, y, z)
                .color(255, 255, 255, 255)
                .uv(u, v)
                .overlayCoords(overlay)
                .uv2(light)
                .normal(normal, nx, ny, nz)
                .endVertex();
    }
}
