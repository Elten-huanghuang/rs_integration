package com.huanghuang.rsintegration.feature.uibackground.client;

import net.minecraft.util.Mth;

import java.util.Objects;

/**
 * 自定义界面背景模板模型，定义图片文件、生效范围、缩放适配、偏移及透明通道参数。
 */
public record UiBackgroundTemplate(
        String id,
        String name,
        String imageFile,
        Scope scope,
        FitMode fitMode,
        float scale,
        float offsetX,
        float offsetY,
        float imageAlpha,
        float scrimAlpha
) {
    public static final float MIN_SCALE = 0.10f;
    public static final float MAX_SCALE = 3.00f;

    public enum Scope {
        FRAME("rsi.bg.scope.frame"),
        FULLSCREEN("rsi.bg.scope.fullscreen");

        private final String translationKey;

        Scope(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }

        public Scope next() {
            return this == FRAME ? FULLSCREEN : FRAME;
        }
    }

    public enum FitMode {
        CONTAIN("rsi.bg.fit.contain"),
        COVER("rsi.bg.fit.cover"),
        STRETCH("rsi.bg.fit.stretch"),
        FREE("rsi.bg.fit.free");

        private final String translationKey;

        FitMode(String translationKey) {
            this.translationKey = translationKey;
        }

        public String translationKey() {
            return translationKey;
        }

        public FitMode next() {
            FitMode[] all = values();
            return all[(ordinal() + 1) % all.length];
        }
    }

    public record DrawRect(int x, int y, int width, int height) {}

    public UiBackgroundTemplate {
        id = id == null ? "" : id.trim();
        name = (name == null || name.isBlank()) ? "未命名模板" : name.trim();
        imageFile = imageFile == null ? "" : imageFile.trim();
        scope = scope == null ? Scope.FRAME : scope;
        fitMode = fitMode == null ? FitMode.COVER : fitMode;
        scale = Mth.clamp(Float.isFinite(scale) ? scale : 1.0f, MIN_SCALE, MAX_SCALE);
        offsetX = Mth.clamp(Float.isFinite(offsetX) ? offsetX : 0.0f, -1.0f, 1.0f);
        offsetY = Mth.clamp(Float.isFinite(offsetY) ? offsetY : 0.0f, -1.0f, 1.0f);
        imageAlpha = Mth.clamp(Float.isFinite(imageAlpha) ? imageAlpha : 0.85f, 0.0f, 1.0f);
        scrimAlpha = Mth.clamp(Float.isFinite(scrimAlpha) ? scrimAlpha : 0.25f, 0.0f, 0.90f);
    }

    public static UiBackgroundTemplate createDefault(String id, String name) {
        return new UiBackgroundTemplate(id, name, "", Scope.FRAME, FitMode.COVER,
                1.0f, 0.0f, 0.0f, 0.85f, 0.25f);
    }

    public UiBackgroundTemplate withName(String nextName) {
        return new UiBackgroundTemplate(id, nextName, imageFile, scope, fitMode,
                scale, offsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withImageFile(String nextImageFile) {
        return new UiBackgroundTemplate(id, name, nextImageFile, scope, fitMode,
                scale, offsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withScope(Scope nextScope) {
        return new UiBackgroundTemplate(id, name, imageFile, nextScope, fitMode,
                scale, offsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withFitMode(FitMode nextFitMode) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, nextFitMode,
                scale, offsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withScale(float nextScale) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, fitMode,
                nextScale, offsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withOffsetX(float nextOffsetX) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, fitMode,
                scale, nextOffsetX, offsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withOffsetY(float nextOffsetY) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, fitMode,
                scale, offsetX, nextOffsetY, imageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withImageAlpha(float nextImageAlpha) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, fitMode,
                scale, offsetX, offsetY, nextImageAlpha, scrimAlpha);
    }

    public UiBackgroundTemplate withScrimAlpha(float nextScrimAlpha) {
        return new UiBackgroundTemplate(id, name, imageFile, scope, fitMode,
                scale, offsetX, offsetY, imageAlpha, nextScrimAlpha);
    }

    public boolean hasImage() {
        return !imageFile.isEmpty();
    }

    /**
     * 根据目标容器尺寸与图片原始宽高计算实际绘制矩形（再由渲染器裁剪到容器范围内）。
     */
    public DrawRect computeDrawRect(int areaX, int areaY, int areaW, int areaH, int texW, int texH) {
        if (areaW <= 0 || areaH <= 0 || texW <= 0 || texH <= 0) {
            return new DrawRect(areaX, areaY, Math.max(0, areaW), Math.max(0, areaH));
        }
        double baseW;
        double baseH;
        switch (fitMode) {
            case CONTAIN, FREE -> {
                // 自由缩放同样以当前容器的等比适应尺寸作为 100% 基准，避免高分辨率原图在 GUI 缩放下过大失控
                double ratio = Math.min((double) areaW / texW, (double) areaH / texH);
                baseW = texW * ratio;
                baseH = texH * ratio;
            }
            case COVER -> {
                double ratio = Math.max((double) areaW / texW, (double) areaH / texH);
                baseW = texW * ratio;
                baseH = texH * ratio;
            }
            case STRETCH -> {
                baseW = areaW;
                baseH = areaH;
            }
            default -> throw new IllegalStateException("未处理的适配模式: " + Objects.requireNonNull(fitMode));
        }
        int drawW = Math.max(1, (int) Math.round(baseW * scale));
        int drawH = Math.max(1, (int) Math.round(baseH * scale));
        int centerX = areaX + areaW / 2 + Math.round(offsetX * (areaW * 0.5f));
        int centerY = areaY + areaH / 2 + Math.round(offsetY * (areaH * 0.5f));
        return new DrawRect(centerX - drawW / 2, centerY - drawH / 2, drawW, drawH);
    }
}
