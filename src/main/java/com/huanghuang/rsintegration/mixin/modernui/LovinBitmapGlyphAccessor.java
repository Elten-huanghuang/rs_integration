package com.huanghuang.rsintegration.mixin.modernui;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

/** 仅在 Lovin 位图字体交给排版引擎前调整一次。 */
@Pseudo
@Mixin(targets = "icyllis.modernui.mc.text.BitmapFont$Glyph", remap = false)
public interface LovinBitmapGlyphAccessor {
    @Mutable
    @Accessor(value = "advance", remap = false)
    void rsi$setLovinAdvance(float advance);
}
