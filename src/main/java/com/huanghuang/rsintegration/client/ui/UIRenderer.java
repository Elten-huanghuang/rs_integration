package com.huanghuang.rsintegration.client.ui;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import org.joml.Matrix4f;

/** 客户端圆角矩形与颜色渐变绘制原语。 */
@OnlyIn(Dist.CLIENT)
public final class UIRenderer {

    private static final int ARC_SEGMENTS = 28;

    private UIRenderer() {}

    public static int mix(int a, int b, float t) {
        t = clamp(t);
        return (((int) lerp((a >> 24) & 0xFF, (b >> 24) & 0xFF, t)) << 24)
             | (((int) lerp((a >> 16) & 0xFF, (b >> 16) & 0xFF, t)) << 16)
             | (((int) lerp((a >> 8)  & 0xFF, (b >> 8)  & 0xFF, t)) << 8)
             |  ((int) lerp( a        & 0xFF,  b        & 0xFF, t));
    }

    public static void rounded(GuiGraphics gfx, float x, float y, float w, float h,
                               float radius, int color) {
        if (w <= 0 || h <= 0) return;
        radius = clampRadius(radius, w, h);
        Matrix4f mat = gfx.pose().last().pose();

        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Tesselator tess = Tesselator.getInstance();
        BufferBuilder buf = tess.getBuilder();
        buf.begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);

        vertex(buf, mat, x + w / 2f, y + h / 2f, color);
        arc(buf, mat, x + w - radius, y + radius,       radius, -90f,   0f, color);
        arc(buf, mat, x + w - radius, y + h - radius,   radius,   0f,  90f, color);
        arc(buf, mat, x + radius,     y + h - radius,   radius,  90f, 180f, color);
        arc(buf, mat, x + radius,     y + radius,       radius, 180f, 270f, color);

        tess.end();
    }

    /** 垂直渐变线段（用于树状连接线过渡段）。 */
    public static void vLineGradient(GuiGraphics gfx, float x, float y1, float y2,
                                     float width, int colorTop, int colorBottom) {
        float h = y2 - y1;
        if (h <= 0) return;
        int steps = Math.max(1, Math.min(12, (int) h / 2));
        for (int i = 0; i < steps; i++) {
            float t = (float) i / steps;
            int c = mix(colorTop, colorBottom, t);
            float segY = y1 + t * h;
            float segH = h / steps + 1;
            gfx.fill((int) x, (int) segY, (int) (x + width), (int) (segY + segH), c);
        }
    }

    private static float clamp(float t) { return Math.max(0f, Math.min(1f, t)); }

    private static float lerp(float a, float b, float t) { return a + (b - a) * t; }

    private static void vertex(BufferBuilder buf, Matrix4f mat, float x, float y, int color) {
        int a = (color >> 24) & 0xFF;
        int r = (color >> 16) & 0xFF;
        int g = (color >> 8)  & 0xFF;
        int b =  color        & 0xFF;
        buf.vertex(mat, x, y, 0f).color(r, g, b, a).endVertex();
    }

    private static void arc(BufferBuilder buf, Matrix4f mat, float cx, float cy,
                            float radius, float startAngle, float endAngle, int color) {
        float step = (endAngle - startAngle) / ARC_SEGMENTS;
        for (int i = 0; i <= ARC_SEGMENTS; i++) {
            double rad = Math.toRadians(startAngle + step * i);
            float x = cx + (float) Math.cos(rad) * radius;
            float y = cy + (float) Math.sin(rad) * radius;
            vertex(buf, mat, x, y, color);
        }
    }

    private static float clampRadius(float radius, float w, float h) {
        return Math.max(0f, Math.min(radius, Math.min(w, h) / 2f));
    }
}
