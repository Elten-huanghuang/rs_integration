package com.huanghuang.rsintegration.mixin.modernui;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Used once, before a Lovin bitmap font is published to the text engine. */
@Pseudo
@Mixin(targets = "icyllis.modernui.mc.text.BitmapFont$Glyph", remap = false)
public interface LovinBitmapGlyphAccessor {
    @Mutable
    @Accessor(value = "advance", remap = false)
    void rsi$setLovinAdvance(float advance);
}
