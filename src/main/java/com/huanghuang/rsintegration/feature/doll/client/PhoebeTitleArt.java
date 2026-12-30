package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** 头衔页与旅途手记共用画面，右侧留给插画，左侧预留玩偶旋转空间。 */
final class PhoebeTitleArt {
    private static final ResourceLocation STORY = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/disk_tooltip/phoebe_doll_story.png");
    private static final ResourceLocation BANNER = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "textures/gui/phoebe_doll_title.png");
    private static final int IMAGE_W = 384, IMAGE_H = 216;

    private PhoebeTitleArt() {}

    static void banner(GuiGraphics g, int x, int y, int w, int h) {
        frame(g, x, y, w, h);
        g.blit(BANNER, x + 1, y + 1, w - 2, h - 2, 0, 0, 532, 44, 532, 44);
    }

    static void stage(GuiGraphics g, int x, int y, int w, int h) {
        frame(g, x, y, w, h);
        // 两个预览框都比原画窄，按高度等比缩放，只裁左侧星空。
        int sourceW = Math.round((w - 2) * (float) IMAGE_H / (h - 2));
        g.blit(STORY, x + 1, y + 1, w - 2, h - 2, IMAGE_W - sourceW, 0,
                sourceW, IMAGE_H, IMAGE_W, IMAGE_H);
    }

    private static void frame(GuiGraphics g, int x, int y, int w, int h) {
        PlanUiDraw.framed(g, x, y, w, h, 0, Color.BACKGROUND.value(), Color.BORDER.value());
        g.flush();
    }

    static void doll(GuiGraphics g, int x, int y, int w, int h, float yaw, DollDisplayStyle style) {
        LovinTitleArt.doll(g, x + w / 3, y + h / 2, Math.min(h, w * 3 / 4),
                yaw, style, DollBlockEntityRenderer.PHOEBE_SKIN);
    }
}
