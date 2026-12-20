package com.huanghuang.rsintegration.crafting.ui;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.logging.LogUtils;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.StringSplitter;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.util.StringDecomposer;
import org.joml.Matrix4f;

import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.GlyphVector;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.util.BitSet;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Client-only text for the crafting preview. Keep the vanilla advance of each glyph so that
 * EditBox selection, clipping, hit areas and carets keep using the same coordinates as drawing.
 * Unsupported styles and special fonts are delegated as a whole before emitting any vertices.
 */
public final class PlanSmoothText {
    private static final int SIDE = 1024, CELL = 40, COLUMNS = SIDE / CELL;
    private static final int CAPACITY = COLUMNS * COLUMNS;
    private static final int MIP_LEVELS = 2;
    // Reserve half a texel even at the smallest mip. Adjacent letters must not bleed into one another.
    private static final int PAD = 1 << (MIP_LEVELS - 1), INNER = CELL - 2 * PAD;
    private static final ResourceLocation LOCATION = ResourceLocation.tryParse("rs_integration:dynamic/preview_glyphs");
    private static volatile CompletableFuture<Raster> startup;
    private static boolean started;
    private static Atlas atlas;
    private static boolean unavailable;

    private PlanSmoothText() {}

    /**
     * Run once during client setup. A single worker owns the CPU rasterizer until publication.
     * The render thread never joins a font scan or calls an AWT method while it is running.
     */
    public static synchronized void warmUp() {
        if (started) return;
        started = true;
        startup = CompletableFuture.supplyAsync(() -> Raster.create());
    }

    private static Raster takeRaster() {
        CompletableFuture<Raster> task = startup;
        if (task == null) return Raster.create();
        if (!task.isDone()) return null;
        startup = null;
        return task.getNow(null);
    }

    public static boolean draw(GuiGraphics g, Font font, String text, float x, float y, int color, boolean bold) {
        if (text == null || text.isEmpty()) return true;
        return render(g, font, text, null, x, y, color, bold);
    }

    public static boolean draw(GuiGraphics g, Font font, FormattedCharSequence text, float x, float y,
                               int color, boolean bold) {
        if (text == null || text == FormattedCharSequence.EMPTY) return true;
        return render(g, font, null, text, x, y, color, bold);
    }

    private static boolean render(GuiGraphics g, Font font, String raw, FormattedCharSequence shaped,
                                  float x, float y, int color, boolean bold) {
        if (unavailable || !RenderSystem.isOnRenderThread() || font == null || font.isBidirectional()) return false;
        Atlas page;
        try {
            if (atlas == null || atlas.getPixels() == null) {
                TextureManager manager = Minecraft.getInstance().getTextureManager();
                if (manager == null || font.getSplitter() == null) return false;
                Raster raster = takeRaster();
                if (raster == null) return false;
                atlas = new Atlas(raster, manager);
                manager.register(LOCATION, atlas);
            }
            page = atlas;
            if (!page.prepare(g, font.getSplitter(), raw, shaped, color, bold)) return false;
        } catch (RuntimeException | LinkageError ex) {
            // Headless VMs without installed fonts and stripped-down game runtimes can use vanilla text.
            unavailable = true;
            LogUtils.getLogger().warn("Crafting preview is using Minecraft's font renderer", ex);
            return false;
        }
        page.draw(g, x, y);
        return true;
    }

    /** Call from the render thread when disposing the preview's shared resources. */
    public static void release() {
        if (atlas == null) return;
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(PlanSmoothText::release);
            return;
        }
        Atlas old = atlas;
        atlas = null;
        if (old.manager.getTexture(LOCATION, null) == old) old.manager.release(LOCATION);
        else old.close();
    }

    private record Glyph(int slot, float advance, float boldAdvance, int ink, float shift, float u, float v) {}

    /** One LRU page. A prepared string is shorter than the page, so none of its glyphs can be evicted. */
    private static final class Atlas extends DynamicTexture implements FormattedCharSink {
        final TextureManager manager;
        private final RenderType type = RenderType.text(LOCATION);
        private final Raster raster;
        private final NativeImage[] levels = new NativeImage[MIP_LEVELS + 1];
        private final Int2ObjectLinkedOpenHashMap<Glyph> cache = new Int2ObjectLinkedOpenHashMap<>(CAPACITY);
        private final BitSet unsupported = new BitSet();
        private final Glyph[] run = new Glyph[512];
        private final int[] colors = new int[run.length];
        private final float[] widths = new float[run.length];
        private StringSplitter metrics;
        private GuiGraphics graphics;
        private boolean heavy;
        private int length;
        private int baseColor;

        Atlas(Raster raster, TextureManager manager) {
            super(SIDE, SIDE, true);
            this.manager = manager;
            this.raster = raster;
            TextureUtil.prepareImage(getId(), MIP_LEVELS, SIDE, SIDE);
            levels[0] = getPixels();
            for (int i = 1; i <= MIP_LEVELS; i++) {
                levels[i] = new NativeImage(CELL >> i, CELL >> i, false);
            }
        }

        @Override public void close() {
            if (getPixels() == null) return;
            if (atlas == this) atlas = null;
            raster.close();
            for (int i = 1; i <= MIP_LEVELS; i++) levels[i].close();
            super.close();
        }

        // RenderType.text normally switches to nearest-neighbour. Our page contains coverage mipmaps.
        @Override public void setFilter(boolean blur, boolean mipmap) {
            if (!this.blur || !this.mipmap) super.setFilter(true, true);
        }

        boolean prepare(GuiGraphics g, StringSplitter splitter, String raw, FormattedCharSequence shaped,
                        int color, boolean bold) {
            if (metrics != splitter) {
                if (metrics != null) g.flush();
                cache.clear();
                unsupported.clear();
                metrics = splitter;
            }
            graphics = g;
            baseColor = (color & 0xfc000000) == 0 ? color | 0xff000000 : color;
            heavy = bold;
            length = 0;
            try {
                return raw != null ? StringDecomposer.iterateFormatted(raw, Style.EMPTY, this) : shaped.accept(this);
            } finally {
                graphics = null;
            }
        }

        @Override public boolean accept(int index, Style style, int codepoint) {
            if (length == run.length || style.isObfuscated() || style.isUnderlined() || style.isStrikethrough()
                    || style.isItalic() || !Style.DEFAULT_FONT.equals(style.getFont()) || codepoint < 32
                    || codepoint > 0xffff || (codepoint >= 0xe000 && codepoint <= 0xf8ff)) return false;
            boolean bold = heavy || style.isBold();
            int key = bold ? codepoint + 0x10000 : codepoint;
            Glyph glyph = cache.getAndMoveToLast(key);
            if (glyph == null) {
                if (unsupported.get(key)) return false;
                glyph = bake(codepoint, bold);
                if (glyph == null) {
                    unsupported.set(key);
                    return false;
                }
                cache.put(key, glyph);
            }
            run[length] = glyph;
            widths[length] = style.isBold() ? glyph.boldAdvance : glyph.advance;
            colors[length] = style.getColor() == null ? baseColor
                    : (baseColor & 0xff000000) | style.getColor().getValue();
            length++;
            return true;
        }

        private Glyph bake(int codepoint, boolean bold) {
            if (!raster.generate((char) codepoint, bold)) return null;
            float width = metrics.stringWidth(FormattedCharSequence.codepoint(codepoint, Style.EMPTY));
            float strong = metrics.stringWidth(FormattedCharSequence.codepoint(codepoint, Style.EMPTY.withBold(true)));
            if (width <= 0) return null;
            int slot;
            if (cache.size() == CAPACITY) {
                // In-flight quads must still see the old cell until they are submitted.
                graphics.flush();
                slot = cache.removeFirst().slot;
            } else slot = cache.size();
            int x = slot % COLUMNS * CELL;
            int y = slot / COLUMNS * CELL;
            bind();
            raster.upload(levels, x, y);
            return new Glyph(slot, width, strong, raster.ink, raster.shift,
                    (float) (x + PAD) / SIDE, (float) (y + PAD) / SIDE);
        }

        void draw(GuiGraphics g, float x, float y) {
            if (length == 0) return;
            Matrix4f matrix = g.pose().last().pose();
            VertexConsumer buffer = g.bufferSource().getBuffer(type);
            float row = y + 4.25f - INNER / 8f;
            float uv = (float) INNER / SIDE;
            for (int i = 0; i < length; ++i) {
                Glyph glyph = run[i];
                float width = widths[i];
                if (glyph.ink > 0) {
                    float mid = x + width * 0.5f;
                    float top = row + glyph.shift, bottom = top + INNER / 4f;
                    float radius = INNER / 8f * Math.min(1f, (width - 0.25f) * 4f / glyph.ink);
                    int argb = colors[i];
                    vertex(buffer, matrix, mid - radius, top, argb, glyph.u, glyph.v);
                    vertex(buffer, matrix, mid - radius, bottom, argb, glyph.u, glyph.v + uv);
                    vertex(buffer, matrix, mid + radius, bottom, argb, glyph.u + uv, glyph.v + uv);
                    vertex(buffer, matrix, mid + radius, top, argb, glyph.u + uv, glyph.v);
                }
                x += width;
            }
        }

        private static void vertex(VertexConsumer out, Matrix4f matrix, float x, float y, int color, float u, float v) {
            out.vertex(matrix, x, y, 0).color(color).uv(u, v).uv2(0xf000f0).endVertex();
        }
    }

    /** AWT is touched only on the first use and on cache misses. No desktop window is required. */
    private static final class Raster {
        private final BufferedImage tile = new BufferedImage(CELL, CELL, BufferedImage.TYPE_INT_ARGB_PRE);
        private final int[] samples = ((DataBufferInt) tile.getRaster().getDataBuffer()).getData();
        private final Graphics2D pen = tile.createGraphics();
        private final Face[] latin, cjk, symbols;
        private int ink;
        private float shift;

        // Keep even the AWT exception type inside the lazily linked client rasterizer.
        static Raster create() {
            try {
                return new Raster();
            } catch (java.awt.AWTError ex) {
                throw new IllegalStateException("System font library unavailable", ex);
            }
        }

        private Raster() {
            pen.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            pen.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            pen.setBackground(new java.awt.Color(0, true));
            pen.setColor(java.awt.Color.WHITE);
            pen.setComposite(AlphaComposite.Src);
            latin = faces('H', 35, "Segoe UI", "Inter", "Helvetica Neue", "Noto Sans", "DejaVu Sans");
            cjk = faces('中', 35, "Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC",
                    "Noto Sans CJK SC", "Noto Sans SC", "Source Han Sans SC", "WenQuanYi Micro Hei");
            symbols = faces('✓', 31, "Segoe UI Symbol", "Noto Sans Symbols 2", "Apple Symbols", "DejaVu Sans");
        }

        private record Face(java.awt.Font font, float baseline) {}

        private Face[] faces(char reference, int size, String... families) {
            java.awt.Font base = new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, size);
            for (String name : families) {
                var candidate = new java.awt.Font(name, java.awt.Font.PLAIN, size);
                if (!java.awt.Font.DIALOG.equalsIgnoreCase(candidate.getFamily(Locale.ROOT))
                        && candidate.canDisplay(reference)) {
                    base = candidate;
                    break;
                }
            }
            Face[] result = new Face[2];
            for (int style = 0; style < result.length; style++) {
                var face = base.deriveFont(style);
                var ref = face.createGlyphVector(pen.getFontRenderContext(), new char[]{reference});
                result[style] = new Face(face, CELL / 2f - (float) ref.getVisualBounds().getCenterY());
            }
            return result;
        }

        boolean generate(char ch, boolean bold) {
            int style = bold ? 1 : 0;
            Face face = (ch > 0x2fff ? cjk : latin)[style];
            if (!face.font.canDisplay(ch)) {
                face = (ch > 0x2fff ? latin : cjk)[style];
                if (!face.font.canDisplay(ch)) face = symbols[style];
                if (!face.font.canDisplay(ch)) return false;
            }
            GlyphVector shape = face.font.createGlyphVector(pen.getFontRenderContext(), new char[]{ch});
            var bounds = shape.getVisualBounds();
            double extent = Math.max(bounds.getWidth(), bounds.getHeight());
            if (extent > INNER) {
                float size = face.font.getSize2D() * (INNER - 1) / (float) extent;
                shape = face.font.deriveFont(size).createGlyphVector(pen.getFontRenderContext(), new char[]{ch});
                bounds = shape.getVisualBounds();
            }
            ink = (int) Math.ceil(bounds.getWidth());
            float x = CELL / 2f - (float) bounds.getCenterX();
            float y = Math.max(PAD - (float) bounds.getMinY(),
                    Math.min(face.baseline, CELL - PAD - (float) bounds.getMaxY()));
            shift = (face.baseline - y) / 4f;
            pen.clearRect(0, 0, CELL, CELL);
            pen.drawGlyphVector(shape, x, y);
            return true;
        }

        /** Upload just this cell. Smaller GUI scales sample prefiltered coverage, not isolated strokes. */
        void upload(NativeImage[] levels, int x, int y) {
            int size = CELL;
            for (int i = 0; i < samples.length; i++) samples[i] >>>= 24;
            for (int level = 0; level <= MIP_LEVELS; level++) {
                NativeImage image = levels[level];
                int sx = level == 0 ? x : 0, sy = level == 0 ? y : 0;
                for (int row = 0; row < size; row++) {
                    for (int col = 0; col < size; col++) {
                        int alpha = samples[row * size + col];
                        image.setPixelRGBA(sx + col, sy + row, alpha << 24 | 0x00ffffff);
                    }
                }
                image.upload(level, x >> level, y >> level, sx, sy, size, size, true, true, true, false);
                if (level == MIP_LEVELS) break;
                int dest = 0;
                for (int row = 0; row < size; row += 2) {
                    for (int col = 0; col < size; col += 2) {
                        int i = row * size + col;
                        samples[dest++] = (samples[i] + samples[i + 1] + samples[i + size] + samples[i + size + 1] + 2) / 4;
                    }
                }
                size /= 2;
            }
        }

        void close() { pen.dispose(); }
    }
}
