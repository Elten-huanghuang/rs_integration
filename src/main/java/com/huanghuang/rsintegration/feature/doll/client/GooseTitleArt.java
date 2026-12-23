package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.PlanSurface;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** Goose's moonlit lake banner and 3D gallery renderer for the unified title/book UI. */
final class GooseTitleArt {
    static final ResourceLocation BANNER = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/goose_doll_title.png");
    private static final int BANNER_W = 534;
    private static final int BANNER_H = 46;
    private static final int SKY = 0xFF131526;

    private GooseTitleArt() {}

    static void banner(GuiGraphics g, int x, int y, int w, int h) {
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            g.fill(x, y, x + w, y + h, Color.BORDER.value());
            g.fill(x + 1, y + 1, x + w - 1, y + h - 1, SKY);
        } else {
            PlanSurface.card(g, x, y, w, h, SKY, Color.BORDER.value(), false);
        }
        int inner = w - 2, height = h - 2;
        int image = Math.min(inner, Math.round(height * (BANNER_W / (float) BANNER_H)));
        int right = x + w - 1;
        g.flush();
        g.blit(BANNER, right - image, y + 1, image, height, 0, 0, BANNER_W, BANNER_H, BANNER_W, BANNER_H);
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(right, y + 1, 0);
            pose.mulPose(Axis.ZP.rotationDegrees(90));
            int clear = Math.round(inner * 0.24F);
            int dusk = Math.round(inner * 0.54F);
            g.fillGradient(0, clear, height, dusk, 0x00131526, 0xD8131526);
            g.fillGradient(0, dusk, height, image + 1, 0xD8131526, SKY);
        } finally {
            pose.popPose();
        }
    }

    static void doll(GuiGraphics g, int cx, int cy, int height, float yaw, DollDisplayStyle style) {
        float factor;
        float centerY;
        switch (style) {
            case UPSIDE_DOWN -> {
                factor = height * 0.72F;
                centerY = 7.5F / 16.0F;
            }
            case MINI -> {
                factor = height * 0.92F;
                centerY = 2.6F / 16.0F;
            }
            case BIG -> {
                factor = height * 0.40F;
                centerY = 15.0F / 16.0F;
            }
            default -> {
                factor = height * 0.78F;
                centerY = 6.9F / 16.0F;
            }
        }
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(cx, cy, 110);
            pose.scale(factor, -factor, -factor);
            pose.last().normal().rotationZYX(45f * Mth.DEG_TO_RAD, 135f * Mth.DEG_TO_RAD, 60f * Mth.DEG_TO_RAD);
            pose.mulPose(Axis.XN.rotationDegrees(10));
            pose.mulPose(Axis.YN.rotationDegrees(yaw));
            pose.translate(-0.5f, -centerY, -0.5f);
            GooseModelRenderer.draw(pose, g.bufferSource(), LightTexture.FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY, style, GooseRig.Action.PET, -1F, null, -1F);
            g.flush();
        } finally {
            pose.popPose();
        }
    }
}
