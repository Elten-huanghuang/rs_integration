package com.huanghuang.rsintegration.client.gui.style;
import com.huanghuang.rsintegration.feature.uibackground.client.UiBackgroundTemplate;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanUiDraw;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;

/**
 * 按界面目标在「全屏」与「整个窗体底板」两层绘制当前启用的自定义背景图片与可读性保护遮罩。
 */
public final class UiBackgroundRenderer {
    private static UiBackgroundTarget activeRenderTarget = UiBackgroundTarget.PLAN;

    private UiBackgroundRenderer() {}

    public static void setActiveRenderTarget(UiBackgroundTarget target) {
        activeRenderTarget = target == null ? UiBackgroundTarget.PLAN : target;
    }

    public static boolean hasActiveRenderBackground() {
        return UiBackgroundStore.instance().hasAnyActiveBackground(activeRenderTarget);
    }

    public static boolean hasFullscreenBackground(UiBackgroundTarget target) {
        return UiBackgroundStore.instance().hasActiveBackground(target, UiBackgroundTemplate.Scope.FULLSCREEN);
    }

    public static boolean hasWindowBackground(UiBackgroundTarget target) {
        return UiBackgroundStore.instance().hasAnyActiveBackground(target);
    }

    public static void renderFullscreen(GuiGraphics graphics, UiBackgroundTarget target, int screenW, int screenH) {
        setActiveRenderTarget(target);
        render(graphics, target, UiBackgroundTemplate.Scope.FULLSCREEN, 0, 0, screenW, screenH);
    }

    public static void renderFrame(GuiGraphics graphics, UiBackgroundTarget target,
                                   int frameX, int frameY, int frameW, int frameH) {
        setActiveRenderTarget(target);
        render(graphics, target, UiBackgroundTemplate.Scope.FRAME, frameX, frameY, frameW, frameH);
    }

    private static void render(GuiGraphics graphics, UiBackgroundTarget target, UiBackgroundTemplate.Scope scope,
                               int areaX, int areaY, int areaW, int areaH) {
        if (areaW <= 0 || areaH <= 0) return;
        UiBackgroundStore store = UiBackgroundStore.instance();
        if (!store.isEnabled(target)) return;
        UiBackgroundTemplate template = store.activeTemplate(target);
        if (template == null || template.scope() != scope || !template.hasImage()) return;
        UiBackgroundStore.LoadedTexture texture = store.textureFor(template);
        if (texture == null) return;

        UiBackgroundTemplate.DrawRect rect = template.computeDrawRect(
                areaX, areaY, areaW, areaH, texture.width(), texture.height());
        graphics.flush();
        graphics.enableScissor(areaX, areaY, areaX + areaW, areaY + areaH);
        if (template.imageAlpha() > 0.005f) {
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, template.imageAlpha());
            graphics.blit(texture.location(), rect.x(), rect.y(), rect.width(), rect.height(),
                    0.0f, 0.0f, texture.width(), texture.height(), texture.width(), texture.height());
            graphics.flush();
            RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
        }
        if (template.scrimAlpha() > 0.005f) {
            int panelRgb = Color.PANEL.value();
            boolean panelLight = (((panelRgb >>> 16) & 0xFF) * 299
                    + ((panelRgb >>> 8) & 0xFF) * 587
                    + (panelRgb & 0xFF) * 114) / 1000 > 138;
            boolean light = CraftingUiTheme.current().isLightGlass()
                    || (!CraftingUiTheme.current().isGlass() && panelLight);
            int scrimRgb = light ? 0xEEF5FA : 0x090E16;
            int alpha = Math.max(0, Math.min(255, Math.round(template.scrimAlpha() * 255.0f)));
            graphics.fill(areaX, areaY, areaX + areaW, areaY + areaH, (alpha << 24) | scrimRgb);
        }
        graphics.disableScissor();
    }
}
