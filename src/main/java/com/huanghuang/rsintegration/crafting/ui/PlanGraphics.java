package com.huanghuang.rsintegration.crafting.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;

import javax.annotation.Nullable;
import java.util.function.Consumer;

/** One isolated GUI coordinate space for the preview, including the monitor's embedded screen. */
public final class PlanGraphics extends GuiGraphics {
    private final float scale;
    private final float pixels;
    private final int width;
    private final int height;
    private boolean batching;

    public static float scaleFor(int width, int height, double guiScale) {
        // Respect the game's scale while keeping enough workspace to read a 4-level recipe.
        // One GUI unit is close to 2 CSS pixels on the reference design.
        double target = guiScale <= 1 ? 1.55 : 1.96 + (guiScale - 2) * .39;
        double limit = Math.min(width / 540.0, height / 340.0);
        return (float) Math.max(1.0 / guiScale, Math.min(limit, target / guiScale));
    }

    /** MouseHandler uses the rounded GUI width but the orthographic projection is fractional. */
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
        // Honor coordinates supplied by an embedding screen and hidden-cursor sentinels.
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

    /** Finish the underlying item batch and keep the whole overlay, including widgets, above its depth. */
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

    // Vanilla's managed flag isn't re-entrant. Keep the outer batch until a scissor, blit
    // or an item renderer needs to drain it. Smaller helpers may safely request nested batches.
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

    // EditBox requests a shadow even on dark ink. Keep it for bright overlays
    // (including item counts) without doubling the strokes of dark letters.
    static boolean textShadow(int ink, boolean requested) {
        return requested && CraftingUiTheme.isLightColor(ink);
    }
    @Override public int drawString(Font font, @Nullable String s, float x, float y, int argb, boolean shadow) {
        if (s == null) return 0;
        shadow = textShadow(argb, shadow);
        if (!shadow && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC && PlanSmoothText.draw(this, font, s, x, y, argb, false)) return (int) x + font.width(s);
        return super.drawString(font, s, x, y, argb, shadow);
    }

    @Override public int drawString(Font font, FormattedCharSequence text, float x, float y, int argb, boolean shadow) {
        shadow = textShadow(argb, shadow);
        if (!shadow && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC && PlanSmoothText.draw(this, font, text, x, y, argb, false)) return (int) x + font.width(text);
        return super.drawString(font, text, x, y, argb, shadow);
    }
}
