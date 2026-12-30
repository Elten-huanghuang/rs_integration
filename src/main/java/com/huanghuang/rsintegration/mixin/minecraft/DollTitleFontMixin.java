package com.huanghuang.rsintegration.mixin.minecraft;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.doll.GooseTitle;
import com.huanghuang.rsintegration.feature.doll.LovinTitle;
import com.huanghuang.rsintegration.feature.doll.PhoebeTitle;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.font.GlyphInfo;
import net.minecraft.Util;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** 仅为玩偶字体选择动画帧。Lovin 的静态字与所有动画帧共用固定排版，聊天记录保留原文。 */
@Mixin(FontSet.class)
public abstract class DollTitleFontMixin {
    @Shadow @Final private ResourceLocation name;
    @Unique private static final GlyphInfo.SpaceGlyphInfo rsi$lovinCell = () -> LovinTitle.CELL_WIDTH;
    @Unique private static final GlyphInfo.SpaceGlyphInfo rsi$lovinLeading = () -> LovinTitle.CELL_WIDTH + .25F;
    @Unique private static final GlyphInfo.SpaceGlyphInfo rsi$lovinTrailing = () -> LovinTitle.CELL_WIDTH - .25F;

    // BitmapProvider 按最右边有色像素计算步长，左右镜像的花饰会被算成不同宽度。
    // 测宽和落笔都固定为定稿的 16 × 18 半尺寸字格。实际贴图仍由 getGlyph 独立烘焙。
    @ModifyReturnValue(method = "getGlyphInfo", at = @At("RETURN"))
    private GlyphInfo rsi$lovinAdvance(GlyphInfo original, int codepoint, boolean filterFishyGlyphs) {
        if (!RsiCore.MOD_ID.equals(name.getNamespace())) return original;
        if (name.getPath().startsWith(LovinTitle.FONT_PREFIX)) {
            float step = LovinTitle.advance(name, codepoint);
            if (step < 0) return original;
            if (step == LovinTitle.CELL_WIDTH) return rsi$lovinCell;
            return step > LovinTitle.CELL_WIDTH ? rsi$lovinLeading : rsi$lovinTrailing;
        }
        if (name.getPath().startsWith(PhoebeTitle.FONT_PREFIX)) {
            return PhoebeTitle.advance(name, codepoint) > 0 ? rsi$lovinCell : original;
        }
        if (name.getPath().startsWith(GooseTitle.FONT_PREFIX)) {
            return GooseTitle.advance(name, codepoint) > 0 ? rsi$lovinCell : original;
        }
        return original;
    }

    @ModifyVariable(method = "getGlyph", at = @At("HEAD"), argsOnly = true)
    private int rsi$dollFrame(int codepoint) {
        if (!RsiCore.MOD_ID.equals(name.getNamespace()) || !name.getPath().startsWith("doll_title/")) return codepoint;
        if (name.getPath().startsWith(LovinTitle.FONT_PREFIX)) {
            return LovinTitle.glyph(name, codepoint, Util.getMillis());
        }
        if (name.getPath().startsWith(GooseTitle.FONT_PREFIX)) {
            return GooseTitle.glyph(name, codepoint, Util.getMillis());
        }
        if (name.getPath().startsWith(PhoebeTitle.FONT_PREFIX)) {
            return PhoebeTitle.glyph(name, codepoint, Util.getMillis());
        }
        if (name.getPath().equals("doll_title/family")) return codepoint;
        // 字图第一行是可独立使用的静态字符，其余 64 行对应四秒循环。每帧预留 64 个字位。
        int index = "[]奶家人行者守夜藏话事ABCDEFGHIJKLMNOPQRSTUVWXYZ".indexOf(codepoint);
        if (index < 0) return codepoint;
        return 0xe000 + (int) (Util.getMillis() % 4000 * 64 / 4000) * 64 + index;
    }
}
