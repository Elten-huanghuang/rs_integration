package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.client.ICurioRenderer;

/** MC 方块风格大鹅头饰，复用 Blockbench 导出的完整立体模型。 */
@OnlyIn(Dist.CLIENT)
public final class GooseCurioRenderer implements ICurioRenderer {
    private static final float SCALE = 0.54F;

    @Override
    public <T extends LivingEntity, M extends EntityModel<T>> void render(
            ItemStack stack, SlotContext slotContext, PoseStack poseStack,
            RenderLayerParent<T, M> renderLayerParent, MultiBufferSource bufferSource,
            int light, float limbSwing, float limbSwingAmount, float partialTicks,
            float ageInTicks, float netHeadYaw, float headPitch) {
        if (!(renderLayerParent.getModel() instanceof HeadedModel model)
                || !DollCurioRenderer.shouldRender(slotContext)) return;
        DollDisplayStyle style = DollDisplayStyle.fromStack(stack);

        poseStack.pushPose();
        model.getHead().translateAndRotate(poseStack);
        // 方块坐标以脚底为 Y=0。翻转模型局部 Y 轴后脚掌落在玩家头顶，正面仍朝北。
        poseStack.translate(0.0F, -0.5F, -0.06F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        poseStack.scale(SCALE, SCALE, SCALE);
        poseStack.translate(-0.5F, 0, -0.5F);
        GooseClient.Motion motion = GooseClient.motion(slotContext.entity(), style, partialTicks);
        GooseRig.Action action = motion == null ? GooseRig.Action.PET : motion.action();
        float elapsed = motion == null ? -1F : motion.elapsed(slotContext.entity(), partialTicks);
        GooseModelRenderer.draw(poseStack, bufferSource, light, OverlayTexture.NO_OVERLAY,
                style, action, elapsed, motion == null ? null : motion.fedType(), elapsed);
        poseStack.popPose();
    }
}
