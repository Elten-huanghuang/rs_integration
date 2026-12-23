package com.huanghuang.rsintegration.crafting.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;

import javax.annotation.Nullable;
import java.util.function.Consumer;

/** 合成预览使用独立的 GUI 坐标系，包括嵌入监控的预览页。 */
public final class PlanGraphics extends GuiGraphics {
    private final float scale;
    private final float pixels;
    private final int width;
    private final int height;
    private boolean batching;
    private boolean squareCorners;

    /** 控制中心沿用直角控件，合成预览保留自己的美术样式。 */
    public void useSquareCorners() { squareCorners = true; }

    public boolean squareCorners() { return squareCorners; }

    public static float scaleFor(int width, int height, double guiScale) {
        if (width <= 0 || height <= 0 || guiScale <= 0) return 1;
        // GUI height and width already include Minecraft's chosen scale. Keep vanilla's
        // whole-pixel metrics whenever the design canvas fits and only compress when it cannot.
        double fit = Math.min(width / 540.0, height / 340.0);
        // Never render below one framebuffer pixel per logical pixel. If the native
        // canvas cannot fit, use the smallest Minecraft GUI scale and let the layout adapt.
        double pixelFloor = 1.0 / guiScale;
        return (float) Math.min(1.0, Math.max(pixelFloor, fit));
    }

    /** 鼠标使用取整后的 GUI 宽度，正交投影则保留小数。 */
    public static double mapMouse(double position, int physical, int logical, double guiScale, float ratio) {
        if (physical <= 0 || logical <= 0 || guiScale <= 0 || ratio <= 0) return position;
        return position * physical / (logical * guiScale * ratio);
    }

    public double pointer(double pos, boolean horizontal) {
        var window = Minecraft.getInstance().getWindow();
        return horizontal
                ? mapMouse(pos, window.getWidth(), window.getGuiScaledWidth(), window.getGuiScale(), scale)
                : mapMouse(pos, window.getHeight(), window.getGuiScaledHeight(), window.getGuiScale(), scale);
    }

    public int hover(int pos, boolean horizontal) {
        Minecraft mc = Minecraft.getInstance();
        var w = mc.getWindow();
        double raw = horizontal ? mc.mouseHandler.xpos() * w.getGuiScaledWidth() / w.getScreenWidth()
                : mc.mouseHandler.ypos() * w.getGuiScaledHeight() / w.getScreenHeight();
        // 保留宿主传入的坐标和隐藏鼠标时的特殊值。
        double actual = pos >= 0 && (int) Math.floor(raw) == pos ? raw : pos;
        return (int) Math.floor(pointer(actual, horizontal));
    }

    public static float screenScale(int width, int height) {
        if (!RenderSystem.isOnRenderThread()) return 1;
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.getWindow() == null) return 1;
        return scaleFor(width, height, mc.getWindow().getGuiScale());
    }

    public PlanGraphics(GuiGraphics source, float scale, int width, int height) {
        super(Minecraft.getInstance(), source.bufferSource());
        this.scale = scale;
        this.pixels = (float) Minecraft.getInstance().getWindow().getGuiScale() * scale;
        this.width = width;
        this.height = height;
    }

    public boolean matches(GuiGraphics source, float ratio, int w, int h) {
        return bufferSource() == source.bufferSource() && ratio == scale && width == w && height == h;
    }

    public void draw(GuiGraphics source, Consumer<GuiGraphics> render) {
        pose().pushPose();
        try {
            pose().last().pose().set(source.pose().last().pose());
            pose().last().normal().set(source.pose().last().normal());
            pose().scale(scale, scale, 1);
            super.drawManaged(() -> {
                batching = true;
                try { render.accept(this); }
                finally { batching = false; }
            });
        } finally {
            pose().popPose();
        }
    }

    /** 先提交底层物品，再将浮层及控件整体抬到物品上方。 */
    public static void renderLayer(GuiGraphics g, int depth, Runnable draw) {
        g.flush();
        g.pose().pushPose();
        try {
            g.pose().translate(0, 0, depth);
            draw.run();
            g.flush();
        } finally {
            g.pose().popPose();
        }
    }

    // 原版批处理标记不支持重入，嵌套绘制沿用外层批次，裁剪、贴图或绘制物品时再提交。
    @Override public void drawManaged(Runnable draw) {
        if (batching) draw.run();
        else super.drawManaged(draw);
    }

    @Override public int guiWidth() { return width; }
    @Override public int guiHeight() { return height; }
    public float pixelScale() { return pixels; }
    public float snap(float x) { return Math.round(x * pixels) / pixels; }

    @Override public void enableScissor(int x, int y, int endX, int endY) {
        super.enableScissor(Math.round(x * scale), Math.round(y * scale),
                Math.round(endX * scale), Math.round(endY * scale));
    }

    // 仅为浅色文字和物品数量保留阴影，避免深色输入文字出现重影。
    static boolean textShadow(int ink, boolean requested) {
        return requested && CraftingUiTheme.isLightColor(ink);
    }
    @Override public int drawString(Font font, @Nullable String s, float x, float y, int argb, boolean shadow) {
        if (s == null) return 0;
        shadow = textShadow(argb, shadow);
        if (!shadow && PlanUiConfig.smoothPreviewFont()
                && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC
                && PlanSmoothText.draw(this, font, s, x, y, argb, false)) return (int) x + font.width(s);
        return super.drawString(font, s, x, y, argb, shadow);
    }

    @Override public int drawString(Font font, FormattedCharSequence text, float x, float y, int argb, boolean shadow) {
        shadow = textShadow(argb, shadow);
        if (!shadow && PlanUiConfig.smoothPreviewFont()
                && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC
                && PlanSmoothText.draw(this, font, text, x, y, argb, false)) return (int) x + font.width(text);
        return super.drawString(font, text, x, y, argb, shadow);
    }
}
