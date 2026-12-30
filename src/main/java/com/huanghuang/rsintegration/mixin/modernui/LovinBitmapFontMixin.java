package com.huanghuang.rsintegration.mixin.modernui;

import com.huanghuang.rsintegration.feature.doll.GooseTitle;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.PhoebeTitle;
import com.huanghuang.rsintegration.feature.doll.client.LovinModernText;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "icyllis.modernui.mc.text.BitmapFont", remap = false)
public abstract class LovinBitmapFontMixin implements LovinModernText.Atlas {
    @Shadow @Final private ResourceLocation mName;
    @Shadow @Final private Int2ObjectOpenHashMap<?> mGlyphs;
    @Unique private ResourceLocation rsi$lovinFont;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0, remap = false)
    private void rsi$alignLovinCells(CallbackInfo ci) {
        rsi$lovinFont = LovinTitle.bitmapFont(mName);
        boolean phoebe = rsi$lovinFont == null;
        if (phoebe) rsi$lovinFont = PhoebeTitle.bitmapFont(mName);
        if (rsi$lovinFont != null) {
            for (var entry : mGlyphs.int2ObjectEntrySet()) {
                float advance = phoebe ? PhoebeTitle.advance(rsi$lovinFont, entry.getIntKey())
                        : LovinTitle.advance(rsi$lovinFont, entry.getIntKey());
                if (advance > 0 && entry.getValue() instanceof LovinBitmapGlyphAccessor glyph) {
                    glyph.rsi$setLovinAdvance(advance);
                }
            }
            return;
        }
        ResourceLocation gooseFont = GooseTitle.bitmapFont(mName);
        if (gooseFont == null) return;
        for (var entry : mGlyphs.int2ObjectEntrySet()) {
            float advance = GooseTitle.advance(gooseFont, entry.getIntKey());
            if (advance > 0 && entry.getValue() instanceof LovinBitmapGlyphAccessor glyph) {
                glyph.rsi$setLovinAdvance(advance);
            }
        }
    }

    @Override public ResourceLocation rsi$lovinFont() { return rsi$lovinFont; }
}
