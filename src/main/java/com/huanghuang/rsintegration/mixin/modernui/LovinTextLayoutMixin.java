package com.huanghuang.rsintegration.mixin.modernui;

import com.huanghuang.rsintegration.feature.doll.client.LovinModernText;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "icyllis.modernui.mc.text.TextLayout", remap = false)
public abstract class LovinTextLayoutMixin {
    @Shadow @Final private int[] mGlyphs;
    @Shadow @Final private int[] mGlyphFlags;
    @Unique private LovinModernText rsi$lovinText;

    @Inject(method = {
            "getGlyphs(I)[Licyllis/modernui/mc/text/GLBakedGlyph;",
            "getGlyphsUniformScale(F)[Licyllis/modernui/mc/text/GLBakedGlyph;"
    }, at = @At("RETURN"), require = 0, remap = false)
    private void rsi$animateLovinText(CallbackInfoReturnable<Object[]> cir) {
        if (rsi$lovinText == null) rsi$lovinText = LovinModernText.bind(this, mGlyphFlags, mGlyphs);
        if (rsi$lovinText != LovinModernText.NONE) rsi$lovinText.update(cir.getReturnValue());
    }
}
