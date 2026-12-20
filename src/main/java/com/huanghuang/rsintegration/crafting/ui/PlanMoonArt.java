package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;

/** V4's seeded pixel scenery and dot field baked once as ordinary resource-pack textures. */
public final class PlanMoonArt {
    private static final ResourceLocation CANVAS = texture("canvas");
    private static final ResourceLocation BANNER = texture("banner");

    private PlanMoonArt() {}

    private static ResourceLocation texture(String name) {
        return ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "textures/gui/plan/moon_" + name + ".png");
    }

    public static void canvas(GuiGraphics g, int x, int y, int w, int h) {
        int tw = 1260, th = 630;
        if (w <= 0 || h <= 0 || !RenderSystem.isOnRenderThread()) return;
        if (CraftingUiTheme.current() != CraftingUiTheme.MOONLIGHT) {
            g.fillGradient(x, y, x + w, y + h, Color.BACKGROUND.value(),
                    PlanUiDraw.blend(Color.BACKGROUND.value(), Color.ACCENT.value(), .06f));
            return;
        }
        float scale = Math.min((float) tw / w, (float) th / h);
        int sw = Math.max(1, Math.round(w * scale));
        int sh = Math.max(1, Math.round(h * scale));
        g.flush();
        g.blit(CANVAS, x, y, w, h, (tw - sw) * 0.5f, (th - sh) * 0.5f, sw, sh, tw, th);
    }

    public static boolean hasCustomBanner() {
        return RenderSystem.isOnRenderThread()
                && TargetBanner.forTarget(UiBackgroundTarget.PLAN).saved().mode() != TargetBanner.Mode.AUTO;
    }

    public static void banner(GuiGraphics g, int x, int y, int w, int h) {
        if (w <= 0 || h <= 0 || !RenderSystem.isOnRenderThread()) return;
        banner(g, x, y, w, h, UiBackgroundTarget.PLAN);
    }

    public static void banner(GuiGraphics g, int x, int y, int w, int h, UiBackgroundTarget target) {
        if (w <= 0 || h <= 0 || !RenderSystem.isOnRenderThread()) return;
        TargetBanner banner = TargetBanner.forTarget(target);
        if (banner.saved().mode() != TargetBanner.Mode.AUTO || CraftingUiTheme.current() != CraftingUiTheme.MOONLIGHT) {
            banner.draw(g, x, y, w, h, banner.saved());
            return;
        }
        // The title veil absorbs changes in sidebar width. The moon and pines retain their aspect.
        int right = Math.min(w, 2 * h);
        int left = w - right;
        g.flush();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        try {
            if (left > 0) g.blit(BANNER, x, y, left, h, 0f, 0f, 464, 176, 816, 176);
            g.blit(BANNER, x + left, y, right, h, 464f, 0f, 352, 176, 816, 176);
        } finally {
            RenderSystem.disableBlend();
        }
    }
}
