package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.PhoebeTitle;
import net.minecraft.Util;
import net.minecraft.resources.ResourceLocation;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;

/** Modern UI 按布局和栅格尺寸缓存字形数组，绕过了原版 FontSet。 */
public final class LovinModernText {
    public interface Atlas {
        ResourceLocation rsi$lovinFont();
    }

    private record Cell(int index, Object font, ResourceLocation id, int original) {}
    public static final LovinModernText NONE = new LovinModernText(new Cell[0]);
    private static final int BITMAP = 0x40000000;
    private static boolean unavailable;
    private final Cell[] cells;
    private Object[] previous;
    private int phase = -1;

    private LovinModernText(Cell[] cells) { this.cells = cells; }

    // 只在布局包含位图时解析可选接口。
    // 方法签名不引用 Modern UI 类型，避免未安装时加载相关类。
    private record Api(MethodHandle font, MethodHandle glyph) {
        static final Api INSTANCE = resolve();

        private static Api resolve() {
            try {
                var lookup = MethodHandles.publicLookup();
                var layout = Class.forName("icyllis.modernui.mc.text.TextLayout");
                var manager = Class.forName("icyllis.modernui.mc.text.GlyphManager");
                var font = layout.getMethod("getFont", int.class);
                var glyph = manager.getMethod("lookupGlyph", font.getReturnType(), int.class, int.class);
                return new Api(lookup.unreflect(font), lookup.unreflect(glyph)
                        .bindTo(manager.getMethod("getInstance").invoke(null)));
            } catch (ReflectiveOperationException | LinkageError e) {
                disable(e);
                return null;
            }
        }
    }

    public static LovinModernText bind(Object layout, int[] flags, int[] glyphs) {
        if (unavailable || flags == null || glyphs == null || glyphs.length != flags.length) return NONE;
        ArrayList<Cell> matched = null;
        try {
            for (int i = 0; i < flags.length; i++) {
                if ((flags[i] & BITMAP) == 0) continue;
                if (Api.INSTANCE == null) return NONE;
                Object font = Api.INSTANCE.font.invoke(layout, i);
                if (!(font instanceof Atlas atlas)) continue;
                ResourceLocation id = atlas.rsi$lovinFont();
                if (id == null || LovinTitle.advance(id, glyphs[i]) < 0 && PhoebeTitle.advance(id, glyphs[i]) < 0) continue;
                if (matched == null) matched = new ArrayList<>();
                matched.add(new Cell(i, font, id, glyphs[i]));
            }
        } catch (Throwable e) {
            disable(e);
            return NONE;
        }
        return matched == null ? NONE : new LovinModernText(matched.toArray(Cell[]::new));
    }

    public void update(Object[] baked) {
        if (unavailable || baked == null) return;
        long now = Util.getMillis();
        int frame = Math.floorMod(now, 4000) * 64 / 4000;
        if (previous == baked && phase == frame) return;
        previous = baked;
        phase = frame;
        try {
            for (Cell cell : cells) {
                int cp = cell.id.getPath().startsWith(PhoebeTitle.FONT_PREFIX)
                        ? PhoebeTitle.glyph(cell.id, cell.original, now)
                        : LovinTitle.glyph(cell.id, cell.original, now);
                // 位图字形按码点查找，不使用矢量字体的字号。
                Object glyph = Api.INSTANCE.glyph.invoke(cell.font, 0, cp);
                if (glyph != null) baked[cell.index] = glyph;
            }
        } catch (Throwable e) {
            disable(e);
        }
    }

    private static void disable(Throwable cause) {
        if (cause instanceof VirtualMachineError fatal) throw fatal;
        if (cause instanceof ThreadDeath stop) throw stop;
        if (!unavailable) RsiCore.LOGGER.warn("Modern UI title animation unavailable, using static Lovin glyphs", cause);
        unavailable = true;
    }
}
