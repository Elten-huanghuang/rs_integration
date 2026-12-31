package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;

/** 九宫格遮罩预先采样，绘制时只指定位置、尺寸和颜色。支持分层合批提交以消除逐控件 DrawCall 打断。 */
public final class PlanSurface {
    private static int batchDepth;

    private PlanSurface() {}

    /** 开启同层底板合批模式：延迟逐控件 endLastBatch()，待整层绘制结束后统一提交一次。 */
    public static void beginBatch() {
        batchDepth++;
    }

    /** 结束合批模式并在最外层统一提交当前缓冲区。 */
    public static void endBatch(GuiGraphics g) {
        if (batchDepth > 0 && --batchDepth == 0 && g != null && g.bufferSource() != null) {
            g.bufferSource().endLastBatch();
        }
    }

    private static void flushIfImmediate(GuiGraphics g) {
        if (batchDepth == 0 && g != null && g.bufferSource() != null) {
            g.bufferSource().endLastBatch();
        }
    }

    private static final class Texture {
        static final RenderType TYPE = RenderType.text(ResourceLocation.fromNamespaceAndPath(
                "rs_integration", "textures/gui/plan/surfaces.png"));
    }

    public static void strong(GuiGraphics g, Font f, String s, int x, int y, int color) {
        if (!(g instanceof PlanGraphics) || CraftingUiTheme.current() == CraftingUiTheme.CLASSIC
                || !PlanUiConfig.smoothPreviewFont() || !PlanSmoothText.draw(g, f, s, x, y, color, true)) {
            g.drawString(f, s, x, y, color, false);
        }
    }

    /** 按垂直中线绘制数字或短标签，使平滑字体、Unicode 字体和原版点阵字体均与同行图标对齐。 */
    public static void strongCentered(GuiGraphics g, Font f, String s, float x, float centerY, int color) {
        if (g instanceof PlanGraphics && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC
                && PlanUiConfig.smoothPreviewFont()
                && PlanSmoothText.draw(g, f, s, x, centerY - 4.25f, color, true)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        boolean unicode = mc != null && mc.isEnforceUnicode();
        float drawX = snapToPixels(g, x);
        float drawY = centeredNumericTextY(g, f, centerY, unicode);
        g.drawString(f, s, drawX, drawY, color, false);
    }

    /** 键帽按可见字形居中。原版字体末尾有一格字距，平滑字体本身已在字宽内居中。 */
    public static void keyLabel(GuiGraphics g, Font f, String key, float centerX, float centerY, int color) {
        float x = centerX - f.width(key) * 0.5f;
        if (g instanceof PlanGraphics && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC
                && PlanUiConfig.smoothPreviewFont()
                && PlanSmoothText.draw(g, f, key, x, centerY - 4.25f, color, false)) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float y = centeredNumericTextY(g, f, centerY, mc != null && mc.isEnforceUnicode());
        g.drawString(f, key, snapToPixels(g, x + 0.5f), y, color, false);
    }

    static float centeredNumericTextY(GuiGraphics g, Font f, float centerY, boolean unicode) {
        int lineHeight = f == null || f.lineHeight <= 0 ? 9 : f.lineHeight;
        float opticalCenter = lineHeight == 9
                ? (unicode ? 4.5f : 3.5f)
                : Math.max(1, lineHeight - 1) * 0.5f;
        return snapToPixels(g, centerY - opticalCenter);
    }

    private static float snapToPixels(GuiGraphics g, float value) {
        if (g instanceof PlanGraphics pg) {
            float scale = pg.pixelScale();
            if (scale > 0f) return Math.round(value * scale) / scale;
        }
        return value;
    }

    public static void button(GuiGraphics g, int x, int y, int w, int h, int fill, int stroke) {
        paint(g, x, y, w, h, fill, stroke, 0, false);
    }

    public static void card(GuiGraphics g, int x, int y, int w, int h, int fill, int stroke, boolean glow) {
        if (g instanceof PlanGraphics pg && !pg.squareCorners()
                && !PlanUiConfig.reduceEffects() && !CraftingUiTheme.current().isLightTheme()) {
            slice(g, x, glow ? y : y + 2, w, h, 1, 2, glow ? (PlanUiConfig.Color.ACCENT.value() & 0xFFFFFF) | 0x30000000 : PlanUiConfig.Color.SHADOW.value());
        }
        paint(g, x, y, w, h, fill, stroke, 1, glow);
    }

    /** 绘制内部填充和分隔线前留出完整斜边。 */
    public static int frameInset() {
        return CraftingUiTheme.current() == CraftingUiTheme.CLASSIC ? 3 : 1;
    }

    public static void frame(GuiGraphics g, int x, int y, int w, int h, int fill, int stroke) {
        paint(g, x, y, w, h, fill, stroke, 2, false);
    }

    // 按原版 1.20.1 坐标读取当前资源包，四角保持一纹素对应一个 GUI 像素。
    private static final class NativeTextures {
        static final ResourceLocation TABS = ResourceLocation.fromNamespaceAndPath(
                "minecraft", "textures/gui/container/creative_inventory/tabs.png");
        static final RenderType CREATIVE = RenderType.text(TABS);
        static final RenderType BUTTONS = RenderType.text(ResourceLocation.fromNamespaceAndPath(
                "minecraft", "textures/gui/widgets.png"));
        static final ResourceLocation CONTAINER = ResourceLocation.fromNamespaceAndPath(
                "minecraft", "textures/gui/container/generic_54.png");
        static final RenderType CHEST = RenderType.text(CONTAINER);
    }

    /** 创造栏滑块和凹槽轨道按顺序绘制。 */
    public static void creativeThumb(GuiGraphics g, int x, int y, boolean enabled) {
        nativeRegion(g, NativeTextures.TABS, NativeTextures.CREATIVE, x, y, enabled ? 232 : 244, 0, 12, 15);
    }

    public static void nativeSlot(GuiGraphics g, int x, int y) {
        nativeRegion(g, NativeTextures.CONTAINER, NativeTextures.CHEST, x, y, 7, 17, 18, 18);
    }

    private static void nativeRegion(GuiGraphics g, ResourceLocation texture, RenderType type,
                                     int x, int y, int u, int v, int w, int h) {
        if (!(g instanceof PlanGraphics)) {
            g.blit(texture, x, y, u, v, w, h);
            return;
        }
        VertexConsumer buffer = g.bufferSource().getBuffer(type);
        Matrix4f m = g.pose().last().pose();
        vertex(buffer, m, x, y, u / 256f, v / 256f, -1);
        vertex(buffer, m, x, y + h, u / 256f, (v + h) / 256f, -1);
        vertex(buffer, m, x + w, y + h, (u + w) / 256f, (v + h) / 256f, -1);
        vertex(buffer, m, x + w, y, (u + w) / 256f, v / 256f, -1);
    }

    public static void nativeFrame(GuiGraphics g, int x, int y, int w, int h) {
        nativeSlice(g, NativeTextures.CHEST, x, y, w, h, 0, 176, 222, 5);
        if (!(g instanceof PlanGraphics)) g.bufferSource().endLastBatch();
    }

    public static void nativeButton(GuiGraphics g, int x, int y, int w, int h, boolean hover, boolean enabled) {
        if (w <= 0 || h <= 0) return;
        int v = !enabled ? 46 : hover ? 86 : 66;
        if (!(g instanceof PlanGraphics)) {
            g.blitNineSliced(ResourceLocation.fromNamespaceAndPath("minecraft", "textures/gui/widgets.png"),
                    x, y, w, h, 3, 200, 20, 0, v);
            return;
        }
        nativeSlice(g, NativeTextures.BUTTONS, x, y, w, h, v, 200, 20, 3);
        // 非合批模式下立即提交原版按钮底图，避免后续同图集图标错序；合批模式在 endBatch 统一提交。
        flushIfImmediate(g);
    }

    private static void nativeSlice(GuiGraphics g, RenderType texture, int x, int y, int w, int h,
                                    int srcY, int srcW, int srcH, int edge) {
        VertexConsumer v = g.bufferSource().getBuffer(texture);
        Matrix4f m = g.pose().last().pose();
        int e = Math.min(edge, Math.min(w, h) / 2);
        int left = x;
        float u0 = 0;
        for (int i = 0; i < 3; i++) {
            int right = x + (i == 0 ? e : i == 1 ? w - e : w);
            float u1 = (i == 0 ? e : i == 1 ? srcW - e : srcW) / 256f;
            int top = y;
            for (int j = 0; j < 3; j++) {
                int bottom = y + (j == 0 ? e : j == 1 ? h - e : h);
                int start = j == 0 ? 0 : j == 1 ? e : srcH - e;
                // 只拉伸箱子顶部的空白区，避开物品槽。
                int end = j == 0 ? e : j == 1 ? (srcH == 222 ? 14 : srcH - e) : srcH;
                float v0 = (srcY + start) / 256f, v1 = (srcY + end) / 256f;
                vertex(v, m, left, top, u0, v0, -1);
                vertex(v, m, left, bottom, u0, v1, -1);
                vertex(v, m, right, bottom, u1, v1, -1);
                vertex(v, m, right, top, u1, v0, -1);
                top = bottom;
            }
            left = right;
            u0 = u1;
        }
    }

    public static void pixelFrame(GuiGraphics g, int x, int y, int w, int h, int fill) {
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC && fill == 0xFFC6C6C6 && w >= 12 && h >= 12) {
            nativeFrame(g, x, y, w, h);
            return;
        }
        int r = x + w, b = y + h;
        // 阶梯角和两像素斜边沿用当前绘制批次。
        g.fill(x + 2, y, r - 2, b, 0xFF000000);
        g.fill(x, y + 2, r, b - 2, 0xFF000000);
        g.fill(x + 1, y + 1, r - 1, b - 1, 0xFF000000);
        g.fill(x + 2, y + 1, r - 2, b - 1, 0xFF555555);
        g.fill(x + 1, y + 2, r - 1, b - 2, 0xFF555555);
        g.fill(x + 2, y + 1, r - 3, y + 3, 0xFFFFFFFF);
        g.fill(x + 1, y + 2, x + 3, b - 3, 0xFFFFFFFF);
        g.fill(x + 3, y + 3, r - 3, b - 3, fill);
    }

    private static void pixelSurface(GuiGraphics g, int x, int y, int w, int h, int fill, int stroke, int col) {
        int r = x + w, b = y + h;
        if (col == 2 && w >= 8 && h >= 8 && fill >>> 24 == 255) {
            pixelFrame(g, x, y, w, h, fill);
            return;
        }
        if (fill >>> 24 != 0) g.fill(x, y, r, b, fill);
        if (stroke >>> 24 == 0) return;
        boolean bevel = w >= 10 && h >= 10 && fill >>> 24 == 255;
        boolean recessed = fill == PlanUiConfig.Color.SELECTED.value() || fill == PlanUiConfig.Color.BACKGROUND.value();
        boolean button = col == 0 && bevel;
        if (button && stroke == PlanUiConfig.Color.BORDER.value()) stroke = 0xFF000000;
        g.renderOutline(x, y, w, h, stroke);
        if (!bevel) return;
        int hi = button ? 0x66FFFFFF : 0x99FFFFFF;
        int lo = button ? 0x65000000 : 0x50000000;
        int top = recessed ? lo : hi, bottom = recessed ? hi : lo;
        g.fill(x + 1, y + 1, r - 1, y + 2, top);
        g.fill(x + 1, y + 2, x + 2, b - 2, top);
        g.fill(x + 1, b - 2, r - 1, b - 1, bottom);
        g.fill(r - 2, y + 2, r - 1, b - 2, bottom);
    }

    private static void paint(GuiGraphics g, int x, int y, int w, int h, int fill, int stroke, int col, boolean focus) {
        if (w <= 0 || h <= 0) return;
        if (g instanceof PlanGraphics pg && pg.squareCorners()) {
            if (fill >>> 24 != 0) g.fill(x, y, x + w, y + h, fill);
            if (stroke >>> 24 != 0) g.renderOutline(x, y, w, h, stroke);
            flushIfImmediate(g);
            return;
        }
        if (CraftingUiTheme.current() == CraftingUiTheme.CLASSIC) {
            pixelSurface(g, x, y, w, h, fill, stroke, col);
            return;
        }
        if (!(g instanceof PlanGraphics)) {
            if (fill >>> 24 != 0) g.fill(x, y, x + w, y + h, fill);
            if (stroke >>> 24 != 0) g.renderOutline(x, y, w, h, stroke);
            return;
        }
        if (h < 14 || w < 14) col = 3;
        if (fill >>> 24 != 0) slice(g, x, y, w, h, col, 0, fill);
        if (stroke >>> 24 != 0) slice(g, x, y, w, h, col, focus ? 3 : 1, stroke);
        // 非合批模式下在前景前提交底板；合批模式由调用方在底板 Pass 末尾统一提交，将 N 次 DrawCall 降为 1 次。
        if (fill >>> 24 != 0) flushIfImmediate(g);
    }

    /** 分隔线在不同 GUI 缩放下始终约为一个物理像素。 */
    public static void line(GuiGraphics g, int x, int y, int endX, int endY, int color) {
        if (g instanceof PlanGraphics pg) {
            float t = Math.max(.45f, 1.05f / pg.pixelScale());
            float sx = x, sy = y, ex = endX, ey = endY;
            if (x == endX) { sx = pg.snap(x); ex = sx + t; }
            if (y == endY) { sy = pg.snap(y); ey = sy + t; }
            VertexConsumer v = g.bufferSource().getBuffer(RenderType.gui());
            Matrix4f m = g.pose().last().pose();
            v.vertex(m, sx, sy, 0).color(color).endVertex();
            v.vertex(m, sx, ey, 0).color(color).endVertex();
            v.vertex(m, ex, ey, 0).color(color).endVertex();
            v.vertex(m, ex, sy, 0).color(color).endVertex();
        } else g.fill(x, y, Math.max(x + 1, endX), Math.max(y + 1, endY), color);
    }

    // 每个 128 像素图块包含 24 像素留白和 40 像素圆角。
    // 小尺寸控件两端对称收缩，避免切片交叉。
    private static void slice(GuiGraphics g, int x, int y, int w, int h, int column, int row, int tint) {
        VertexConsumer v = g.bufferSource().getBuffer(Texture.TYPE);
        Matrix4f m = g.pose().last().pose();
        float corner = Math.min(9.5f, Math.min(w, h) * .5f);
        float pad = row == 2 ? 6 : .5f;
        float tx = 128 * column + 64, ty = 128 * row + 64;
        float left = x - pad, u0 = (tx - 40 - pad * 4) / 512;
        for (int i = 0; i < 3; i++) {
            float right = i == 0 ? x + corner : i == 1 ? x + w - corner : x + w + pad;
            float u1 = (tx + (i == 0 ? -2 : i == 1 ? 2 : 40 + pad * 4)) / 512;
            float top = y - pad, v0 = (ty - 40 - pad * 4) / 512;
            for (int j = 0; j < 3; j++) {
                float bottom = j == 0 ? y + corner : j == 1 ? y + h - corner : y + h + pad;
                float v1 = (ty + (j == 0 ? -2 : j == 1 ? 2 : 40 + pad * 4)) / 512;
                if (right > left && bottom > top && !(i == 1 && j == 1 && (row == 1 || row == 3))) {
                    vertex(v, m, left, top, u0, v0, tint);
                    vertex(v, m, left, bottom, u0, v1, tint);
                    vertex(v, m, right, bottom, u1, v1, tint);
                    vertex(v, m, right, top, u1, v0, tint);
                }
                v0 = v1;
                top = bottom;
            }
            u0 = u1;
            left = right;
        }
    }

    private static void vertex(VertexConsumer v, Matrix4f m, float x, float y, float u, float t, int color) {
        v.vertex(m, x, y, 0).color(color).uv(u, t).uv2(LightTexture.FULL_BRIGHT).endVertex();
    }
}
