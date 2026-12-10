package com.huanghuang.rsintegration.mixin.minecraft;

import com.huanghuang.rsintegration.feature.doll.client.DollVisionClient;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.util.FastColor.ABGR32;
import net.minecraft.util.Mth;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * 原版黑暗效果可以把光照压到零，调高伽马也无法恢复；因此在最终光贴图颜色上提亮。
 * 不改玩家设置，也不插手其他渲染参数。
 */
@Mixin(LightTexture.class)
public abstract class LightTextureVisionMixin {

    /** 注入点缺失时静默跳过，纯观感功能不值得让游戏启动失败。 */
    @ModifyArg(
            method = "updateLightTexture",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/platform/NativeImage;setPixelRGBA(III)V"),
            index = 2,
            require = 0)
    private int rsi$dollWardenLight(int color) {
        float boost = DollVisionClient.lightBoost();
        if (boost <= 0.0F) return color;
        return ABGR32.color(ABGR32.alpha(color),
                Mth.lerpInt(boost, ABGR32.blue(color), 255),
                Mth.lerpInt(boost, ABGR32.green(color), 255),
                Mth.lerpInt(boost, ABGR32.red(color), 255));
    }
}
