package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.MobModelDollBlock;
import com.huanghuang.rsintegration.feature.doll.MobModelDollBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;

/** Renders the miniature mob entity standing on top of the placed Mob Model Doll pedestal. */
public final class MobModelDollBlockEntityRenderer implements BlockEntityRenderer<MobModelDollBlockEntity> {
    private static final float PEDESTAL_TOP_Y = 2.0F / 16.0F;
    /** Nearby pedestals keep live entity rendering; distant pedestals (> 10 blocks) replay baked static meshes. */
    static final double LIVE_RENDER_DISTANCE = 10.0;
    static final double LIVE_RENDER_DISTANCE_SQR = LIVE_RENDER_DISTANCE * LIVE_RENDER_DISTANCE;

    @Nullable
    private final BlockEntityRenderDispatcher dispatcher;

    public MobModelDollBlockEntityRenderer(BlockEntityRendererProvider.Context context) {
        this.dispatcher = context != null ? context.getBlockEntityRenderDispatcher() : null;
    }

    @Override
    public int getViewDistance() {
        // Keep distant pedestals lightweight: static wooden stands remain visible, dynamic 3D mob previews cull at 32 blocks.
        return 32;
    }

    @Override
    public void render(MobModelDollBlockEntity entity, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight, int packedOverlay) {
        BlockState state = entity.getBlockState();
        Direction facing = state.hasProperty(MobModelDollBlock.FACING)
                ? state.getValue(MobModelDollBlock.FACING) : Direction.NORTH;
        DollDisplayStyle style = state.hasProperty(MobModelDollBlock.STYLE)
                ? state.getValue(MobModelDollBlock.STYLE) : DollDisplayStyle.NORMAL;
        boolean preferBakedMesh = shouldUseBakedMeshForDistance(cameraPosition(), entity.getBlockPos());

        poseStack.pushPose();
        try {
            poseStack.translate(0.5F, PEDESTAL_TOP_Y, 0.5F);
            poseStack.mulPose(Axis.YN.rotationDegrees(facing.toYRot()));
            MobModelDollRenderer.renderPlaced(entity.entityId(), style, preferBakedMesh,
                    poseStack, bufferSource, packedLight, packedOverlay);
        } finally {
            poseStack.popPose();
        }
    }

    @Nullable
    private Vec3 cameraPosition() {
        Camera camera = dispatcher != null ? dispatcher.camera : null;
        if (camera == null) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft != null && minecraft.gameRenderer != null) {
                camera = minecraft.gameRenderer.getMainCamera();
            }
        }
        return camera != null ? camera.getPosition() : null;
    }

    static boolean shouldUseBakedMeshForDistance(@Nullable Vec3 cameraPos, @Nullable BlockPos pedestalPos) {
        if (cameraPos == null || pedestalPos == null) {
            return false;
        }
        double dx = (pedestalPos.getX() + 0.5) - cameraPos.x;
        double dy = (pedestalPos.getY() + 0.5) - cameraPos.y;
        double dz = (pedestalPos.getZ() + 0.5) - cameraPos.z;
        double distanceSqr = dx * dx + dy * dy + dz * dz;
        return Double.isFinite(distanceSqr) && distanceSqr > LIVE_RENDER_DISTANCE_SQR;
    }
}
