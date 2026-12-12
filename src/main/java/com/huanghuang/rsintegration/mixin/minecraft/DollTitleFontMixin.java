package com.huanghuang.rsintegration.mixin.minecraft;

import com.huanghuang.rsintegration.core.RsiCore;
import net.minecraft.Util;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** 聊天历史已缓存排版，Forge 没有逐字绘制事件。仅在取玩偶字形时换帧，不改变测宽和文本。 */
@Mixin(FontSet.class)
public abstract class DollTitleFontMixin {
    @Shadow @Final private ResourceLocation name;

    @ModifyVariable(method = "getGlyph", at = @At("HEAD"), argsOnly = true)
    private int rsi$dollFrame(int codepoint) {
        if (!RsiCore.MOD_ID.equals(name.getNamespace()) || !name.getPath().startsWith("doll_title/")
                || name.getPath().equals("doll_title/family")) return codepoint;
        // 字图第一行是可独立使用的静态字符，其余 64 行对应四秒循环。每帧预留 64 个字位。
        int index = "[]奶家人行者守夜藏话事ABCDEFGHIJKLMNOPQRSTUVWXYZ".indexOf(codepoint);
        if (index < 0) return codepoint;
        return 0xe000 + (int) (Util.getMillis() % 4000 * 64 / 4000) * 64 + index;
    }
}
