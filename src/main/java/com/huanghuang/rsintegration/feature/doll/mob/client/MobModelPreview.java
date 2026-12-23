package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.mojang.blaze3d.vertex.PoseStack;

final class MobModelPreview {
    private static final float MAX_WIDTH = 0.68F;
    private static final float MAX_HEIGHT = 0.76F;

    private MobModelPreview() {}

    static float scaleForBounds(double width, double height) {
        double safeWidth = Double.isFinite(width) ? Math.max(width, 0.2) : 0.2;
        double safeHeight = Double.isFinite(height) ? Math.max(height, 0.2) : 0.2;
        double scale = Math.min(MAX_WIDTH / safeWidth, MAX_HEIGHT / safeHeight);
        return Double.isFinite(scale) && scale > 0 ? (float) scale : 0.25F;
    }

    static PoseStack pose(PoseStack source, float width, float height) {
        // A third-party renderer can throw with arbitrarily many poses still pushed.
        PoseStack preview = new PoseStack();
        preview.last().pose().set(source.last().pose());
        preview.last().normal().set(source.last().normal());
        float scale = scaleForBounds(width, height);
        float visibleHeight = Float.isFinite(height) ? Math.max(0F, height) * scale : 0F;
        preview.translate(.5F, .5F - visibleHeight * .5F, .5F);
        preview.scale(scale, scale, scale);
        return preview;
    }
}
