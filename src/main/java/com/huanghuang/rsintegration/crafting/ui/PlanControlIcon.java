package com.huanghuang.rsintegration.crafting.ui;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;

/** 枚举顺序对应 controls.png 和 center_controls.png 中的图标排列。 */
public enum PlanControlIcon {
    UNDO(0x040,0x080,0x1fc,0x082,0x041,0x001,0x001,0x002,0x07c),
    REDO(0x004,0x002,0x07f,0x082,0x104,0x100,0x100,0x080,0x07c),
    EXPAND(0x1c7,0x101,0x101,0,0,0,0x101,0x101,0x1c7),
    RECHECK(0x07c,0x083,0x103,0x007,0,0x1c0,0x181,0x182,0x07c),
    SEARCH(0x078,0x084,0x102,0x102,0x102,0x084,0x07a,0x001,0),
    FIT(0x1c7,0x101,0x101,0x038,0x038,0x038,0x101,0x101,0x1c7),
    FOLD(0x044,0x028,0x010,0,0x0fe,0,0x010,0x028,0x044),
    UNFOLD(0x010,0x028,0x044,0,0x0fe,0,0x044,0x028,0x010),
    TREE, LIST, FILTER, ALERT, PLAY, PALETTE, CLOSE, PLAYER,
    STORAGE, BAG, CRAFT, CHECK, HELP, CHEVRON, LOCATE, SWAP,
    CIRCLE_CHECK, MINIMIZE, MINUS, PLUS, STAR, MORE, BACK, NEXT,
    STAR_FILLED, CHEVRON_RIGHT, LOCK, GRID, BOX, FIRE, INFO, UP,
    CLOCK, TRASH, EDIT, MONITOR, HUD, MACHINE, POWER, PIN, DASHBOARD, PLANS, SWITCH_TRACK, DISC, STOP,
    REPORT, CODE, DOWNLOAD, FOLDER, COPY, SPARK, SPINNER, SLIDERS;

    private final int[] rows;
    PlanControlIcon(int... rows) { this.rows = rows; }

    /** 常用物理尺寸已预先采样，绘制时无需缩放图集或切换过滤方式。 */
    private static final class Atlas {
        private record Band(int size, int columns, int top, int centerTop) {}
        private static final int WIDTH = 512, CENTER_WIDTH = 1008;
        private static final int HEIGHT = 1580, CENTER_HEIGHT = 590;
        private static final Band[] BY_PIXELS = new Band[49];
        private static final RenderType TYPE = RenderType.text(ResourceLocation.fromNamespaceAndPath(
                "rs_integration", "textures/gui/plan/controls.png"));

        private static final RenderType CENTER = RenderType.text(ResourceLocation.fromNamespaceAndPath(
                "rs_integration", "textures/gui/plan/center_controls.png"));

        static {
            int top = 0, centerTop = 0;
            int count = CLOCK.ordinal();
            for (int size : new int[] {8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21,
                    22, 23, 24, 26, 28, 30, 32, 34, 36, 40, 44, 48}) {
                int columns = WIDTH / size;
                Band band = new Band(size, columns, top, centerTop);
                centerTop += size;
                for (int i = 0; i < BY_PIXELS.length; i++) {
                    if (BY_PIXELS[i] == null || Math.abs(i - size) < Math.abs(i - BY_PIXELS[i].size())) {
                        BY_PIXELS[i] = band;
                    }
                }
                top += (count + columns - 1) / columns * size;
            }
            assert top == HEIGHT && centerTop == CENTER_HEIGHT;
            assert (values().length - count) * 48 == CENTER_WIDTH;
        }
    }

    /** 按局部 GUI 坐标向当前批次添加着色图标。 */
    public void paint(GuiGraphics g, int centerX, int centerY, int size, int argb) {
        paint(g, (float) centerX, (float) centerY, size, argb);
    }

    /** 按浮点局部 GUI 坐标向当前批次添加着色图标，避免奇数尺寸按钮产生半像素偏移。 */
    public void paint(GuiGraphics g, float centerX, float centerY, int size, int argb) {
        if (size <= 0 || argb >>> 24 == 0 || g.bufferSource() == null) return;
        var matrix = g.pose().last().pose();
        var window = Minecraft.getInstance().getWindow();
        if (window == null) return;
        float scale = this == SPINNER ? (float) Math.hypot(matrix.m00(), matrix.m01()) : Math.abs(matrix.m00());
        int pixels = Math.round(size * scale * (float) window.getGuiScale());
        Atlas.Band band = Atlas.BY_PIXELS[Math.min(pixels, Atlas.BY_PIXELS.length - 1)];
        int tile = band.size();
        int index = ordinal() - CLOCK.ordinal();
        boolean center = index >= 0;
        int x = (center ? index : ordinal() % band.columns()) * tile;
        int y = center ? band.centerTop() : band.top() + ordinal() / band.columns() * tile;
        float height = center ? Atlas.CENTER_HEIGHT : Atlas.HEIGHT;
        float width = center ? Atlas.CENTER_WIDTH : Atlas.WIDTH;
        float u0 = x / width, u1 = (x + tile) / width;
        float v0 = (float) y / height, v1 = (float) (y + tile) / height;
        float left = centerX - size * 0.5f, top = centerY - size * 0.5f;
        float right = left + size, bottom = top + size;
        var vertices = g.bufferSource().getBuffer(center ? Atlas.CENTER : Atlas.TYPE);
        vertices.vertex(matrix, left, top, 0).color(argb).uv(u0, v0).uv2(LightTexture.FULL_BRIGHT).endVertex();
        vertices.vertex(matrix, left, bottom, 0).color(argb).uv(u0, v1).uv2(LightTexture.FULL_BRIGHT).endVertex();
        vertices.vertex(matrix, right, bottom, 0).color(argb).uv(u1, v1).uv2(LightTexture.FULL_BRIGHT).endVertex();
        vertices.vertex(matrix, right, top, 0).color(argb).uv(u1, v0).uv2(LightTexture.FULL_BRIGHT).endVertex();
    }

    public void draw(GuiGraphics g, Rect b, boolean enabled, boolean hover) {
        if (enabled && hover) PlanUiDraw.rounded(g, b.x(), b.y(), b.width(), b.height(), 3, Color.HOVER.value());
        int ink = (!enabled ? Color.DISABLED : hover ? Color.ACCENT : Color.MUTED).value();
        if (usesAtlas(g)) {
            int size = Math.min(11, Math.min(b.width(), b.height()) - 4);
            paint(g, b.x() + b.width() * 0.5f, b.y() + b.height() * 0.5f, size, ink);
            return;
        }
        int x = b.x() + (b.width() - 9) / 2, y = b.y() + (b.height() - 9) / 2;
        for (int i = 0; i < rows.length; i++) {
            int bits = rows[i];
            while (bits != 0) {
                int end = Integer.numberOfTrailingZeros(bits);
                int run = Integer.numberOfTrailingZeros(~(bits >>> end));
                g.fill(x + 9 - end - run, y + i, x + 9 - end, y + i + 1, ink);
                bits &= ~(((1 << run) - 1) << end);
            }
        }
    }

    private boolean usesAtlas(GuiGraphics g) {
        return PlanUiConfig.renderingMoonlight() || rows.length == 0
                || (g instanceof PlanGraphics && CraftingUiTheme.current() != CraftingUiTheme.CLASSIC);
    }
}
