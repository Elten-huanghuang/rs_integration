package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.DollLaughAnimation;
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
import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotContext;
import top.theillusivec4.curios.api.client.ICurioRenderer;

/** Curios 头部饰品可选渲染器：玩偶坐在玩家头顶，并同步支持铁砧命名变体。 */
@OnlyIn(Dist.CLIENT)
public final class DollCurioRenderer implements ICurioRenderer {

    /** 头顶饰品基础缩放（与原版 CustomHeadLayer 0.625 比例一致）。 */
    private static final float HEAD_BASE_SCALE = 0.625F;

    /** Curios 已选中当前槽的可见物品，只需检查编号更小的槽有没有可见玩偶。 */
    public static boolean shouldRender(SlotContext slot) {
        if (slot.index() == 0) return true;
        var group = CuriosApi.getCuriosInventory(slot.entity()).resolve()
                .map(inventory -> inventory.getCurios().get(slot.identifier())).orElse(null);
        if (group == null) return true;

        var renders = group.getRenders();
        for (int i = 0; i < slot.index(); i++) {
            // 与 Curios 一致：外观物品优先，显示开关只控制功能槽。
            ItemStack visible = group.getCosmeticStacks().getStackInSlot(i);
            if (visible.isEmpty()) {
                if (i >= renders.size() || !renders.get(i)) continue;
                visible = group.getStacks().getStackInSlot(i);
            }
            if (visible.is(RsiItems.HUANG_LOVE_DOLL.get()) || visible.is(RsiItems.KK_DOLL.get())) return false;
        }
        return true;
    }

    @Override
    public <T extends LivingEntity, M extends EntityModel<T>> void render(
            ItemStack stack, SlotContext slotContext, PoseStack poseStack,
            RenderLayerParent<T, M> renderLayerParent, MultiBufferSource bufferSource,
            int light, float limbSwing, float limbSwingAmount, float partialTicks,
            float ageInTicks, float netHeadYaw, float headPitch) {
        if (!(renderLayerParent.getModel() instanceof HeadedModel headedModel) || !shouldRender(slotContext)) {
            return;
        }
        DollDisplayStyle style = DollDisplayStyle.fromStack(stack);

        poseStack.pushPose();
        // 完整跟随玩家头部旋转、俯仰与潜行位移。
        headedModel.getHead().translateAndRotate(poseStack);
        // 实体头部顶点在 y = -8/16 = -0.5；绕 Z 轴翻转 180° 将实体 Y 向下转为方块 Y 向上且不镜像胸口图案。
        poseStack.translate(0.0F, -0.5F, -0.06F);
        poseStack.mulPose(Axis.ZP.rotationDegrees(180.0F));
        poseStack.scale(HEAD_BASE_SCALE, HEAD_BASE_SCALE, HEAD_BASE_SCALE);
        poseStack.translate(-0.5F, 0.0F, -0.5F);

        boolean huang = stack.is(RsiItems.HUANG_LOVE_DOLL.get());
        float spread = huang && "head".equals(slotContext.identifier()) && !slotContext.cosmetic()
                && RSIntegrationConfig.enabled(RSIntegrationConfig.CLIENT_SPEC, RSIntegrationConfig.DOLL_SHOW_WINGS)
                ? DollFlightClient.spread(slotContext.entity().getId()) : -1F;
        DollBlockEntityRenderer.renderDoll(
                poseStack, bufferSource, light, OverlayTexture.NO_OVERLAY,
                style, DollLaughAnimation.Pose.IDLE, spread, ageInTicks,
                huang ? DollBlockEntityRenderer.HUANG_SKIN : DollBlockEntityRenderer.KK_SKIN);
        poseStack.popPose();
    }
}
