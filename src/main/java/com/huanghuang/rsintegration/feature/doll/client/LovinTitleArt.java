package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.huanghuang.rsintegration.feature.doll.DollLaughAnimation;
import com.mojang.math.Axis;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** Lovin's lake banner and seated model occupy independent regions of the title screen. */
final class LovinTitleArt {
    private static final ResourceLocation BANNER = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/lovin_doll_title.png");
    private static final int SKY = 0xFF121824;

    private LovinTitleArt() {}

    static void panel(GuiGraphics g, int x, int y, int w, int h, int fill, int border, int radius, boolean pressed) {
        if (CraftingUiTheme.current().usesVanillaEdges()) {
            PlanUiDraw.bevelButton(g, x, y, w, h, fill, border, pressed);
        } else if (CraftingUiTheme.current().isGlass() || fill >>> 24 != 255) {
            PlanUiDraw.framed(g, x, y, w, h, 0, fill, border);
        } else {
            PlanUiDraw.rounded(g, x, y, w, h, radius, border);
            PlanUiDraw.rounded(g, x + 1, y + 1, w - 2, h - 2, radius - 1, fill);
        }
    }

    static void banner(GuiGraphics g, int x, int y, int w, int h) {
        // The panorama covers only the right side. A classic bevel would stop halfway across the sky.
        PlanUiDraw.framed(g, x, y, w, h, 0, SKY, Color.BORDER.value());
        int inner = w - 2, height = h - 2;
        int image = Math.round(height * 288f / 40f);
        int right = x + w - 1;
        g.flush();
        g.blit(BANNER, right - image, y + 1, image, height, 0, 0, 288, 40, 288, 40);
        // Rotate the vanilla vertical gradient to fade the lake into the extended night sky.
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(right, y + 1, 0);
            pose.mulPose(Axis.ZP.rotationDegrees(90));
            int clear = Math.round(inner * .22F), dusk = Math.round(inner * .51F);
            g.fillGradient(0, clear, height, dusk, 0x00121824, 0xDE121824);
            g.fillGradient(0, dusk, height, image + 1, 0xDE121824, SKY);
        } finally {
            pose.popPose();
        }
    }

    static void stage(GuiGraphics g, int x, int y, int w, int h) {
        boolean dark = !PlanUiDraw.isLight(Color.PANEL.value());
        int background = dark ? PlanUiDraw.blend(Color.SURFACE.value(), Color.BACKGROUND.value(), .4f)
                : Color.BACKGROUND.value();
        panel(g, x, y, w, h, background, Color.BORDER.value(), 5, true);
        if (!dark) return;
        int accent = Color.ACCENT.value() & 0xffffff;
        float cx = x + w / 2f, cy = y + h * .855f;
        ellipse(g, cx, y + h / 2f, w * .49f, h * .49f, accent | 0x3A000000, accent);
        ellipse(g, cx, cy, w * .38f, h * .13f, accent | 0x46000000, accent);
        int platform = Color.SELECTED.value();
        ellipse(g, cx, cy, w * .29f, h * .05f, accent | 0x70000000, accent | 0x70000000);
        ellipse(g, cx, cy, w * .29f - .65f, h * .05f - .65f, platform, platform);
    }

    private static void ellipse(GuiGraphics g, float x, float y, float rx, float ry, int center, int edge) {
        var buffer = g.bufferSource().getBuffer(RenderType.gui());
        var matrix = g.pose().last().pose();
        float lastX = x + rx, lastY = y;
        for (int i = 1; i <= 48; i++) {
            float a = -i * Mth.TWO_PI / 48f;
            float nextX = x + rx * Mth.cos(a), nextY = y + ry * Mth.sin(a);
            buffer.vertex(matrix, x, y, 0).color(center).endVertex();
            buffer.vertex(matrix, lastX, lastY, 0).color(edge).endVertex();
            buffer.vertex(matrix, nextX, nextY, 0).color(edge).endVertex();
            buffer.vertex(matrix, x, y, 0).color(center).endVertex();
            lastX = nextX;
            lastY = nextY;
        }
    }

    static void doll(GuiGraphics g, int cx, int cy, int height, float yaw, DollDisplayStyle style) {
        // The renderer scales around the feet. Compensate about the seated centre to keep all four views in frame.
        float scale = style.scale();
        float factor = height * .8f * Math.min(1f, 1.16f / scale);
        // Inverted dolls are flipped in model space. Reverse the camera to turn the entire view upside down.
        float direction = style.isUpsideDown() ? -1f : 1f;
        var pose = g.pose();
        pose.pushPose();
        try {
            pose.translate(cx, cy, 110);
            pose.scale(factor, -factor, -factor);
            // Reorient the GUI's two item lights as front and upper-left lights in this pose only.
            // Replacing the scaled normal matrix also keeps shading independent of the GUI zoom.
            pose.last().normal().rotationZYX(45f * Mth.DEG_TO_RAD, 135f * Mth.DEG_TO_RAD, 60f * Mth.DEG_TO_RAD);
            if (style.isUpsideDown()) pose.last().normal().rotateZ(Mth.PI);
            pose.mulPose(Axis.XN.rotationDegrees(direction * 10));
            pose.mulPose(Axis.YN.rotationDegrees(direction * yaw));
            pose.translate(-.5f, -6.9f * scale / 16f, -.5f - scale / 16f);
            DollBlockEntityRenderer.renderDoll(pose, g.bufferSource(), LightTexture.FULL_BRIGHT,
                    OverlayTexture.NO_OVERLAY, style, DollLaughAnimation.Pose.IDLE, -1, 0,
                    DollBlockEntityRenderer.LOVIN_SKIN);
        } finally {
            pose.popPose();
        }
    }
}
