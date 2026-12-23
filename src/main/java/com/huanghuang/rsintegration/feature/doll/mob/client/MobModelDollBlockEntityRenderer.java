package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.mob.MobModelDollBlock;
import com.huanghuang.rsintegration.feature.doll.mob.MobModelDollBlockEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;

/** Renders the miniature mob entity standing on top of the placed Mob Model Doll pedestal. */
public final class MobModelDollBlockEntityRenderer implements BlockEntityRenderer<MobModelDollBlockEntity> {
    private static final float PEDESTAL_TOP_Y = 2.0F / 16.0F;

    public MobModelDollBlockEntityRenderer(BlockEntityRendererProvider.Context context) {}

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

        poseStack.pushPose();
        poseStack.translate(0.5F, PEDESTAL_TOP_Y, 0.5F);
        poseStack.mulPose(Axis.YN.rotationDegrees(facing.toYRot()));
        MobModelDollRenderer.renderPlaced(entity.entityId(), style, poseStack, bufferSource, packedLight, packedOverlay);
        poseStack.popPose();
    }
}
