package com.huanghuang.rsintegration.feature.doll.mob.client;

import com.huanghuang.rsintegration.feature.doll.DollDisplayStyle;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.world.phys.AABB;

import javax.annotation.Nullable;

final class MobModelPreview {
    private static final float MAX_WIDTH = 0.68F;
    private static final float MAX_HEIGHT = 0.76F;
    private static final double MAX_FALLBACK_CULLING_SPAN = 24.0;

    private MobModelPreview() {}

    record Bounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        double spanX() { return Math.max(0.0, maxX - minX); }
        double spanY() { return Math.max(0.0, maxY - minY); }
        double spanZ() { return Math.max(0.0, maxZ - minZ); }
        double centerX() { return (minX + maxX) * 0.5; }
        double centerY() { return (minY + maxY) * 0.5; }
        double centerZ() { return (minZ + maxZ) * 0.5; }

        static Bounds fromHitbox(double width, double height) {
            double safeW = positiveFinite(width);
            double safeH = positiveFinite(height);
            return new Bounds(-safeW * 0.5, 0.0, -safeW * 0.5, safeW * 0.5, safeH, safeW * 0.5);
        }

        static Bounds fromEntityFallback(double bbWidth, double bbHeight, @Nullable AABB cullingBox) {
            double safeW = positiveFinite(bbWidth);
            double safeH = positiveFinite(bbHeight);
            if (cullingBox != null) {
                double cx = cullingBox.getXsize();
                double cy = cullingBox.getYsize();
                double cz = cullingBox.getZsize();
                if (Double.isFinite(cx) && Double.isFinite(cy) && Double.isFinite(cz)
                        && cx > 0.0 && cy > 0.0 && cz > 0.0
                        && Math.max(Math.max(cx, cy), cz) <= MAX_FALLBACK_CULLING_SPAN) {
                    double width = Math.max(safeW, Math.max(cx, cz));
                    double height = Math.max(safeH, cy);
                    return new Bounds(-width * 0.5, 0.0, -width * 0.5, width * 0.5, height, width * 0.5);
                }
            }
            return fromHitbox(safeW, safeH);
        }
    }

    static Bounds resolveBounds(@Nullable Bounds measured, double bbWidth, double bbHeight, @Nullable AABB cullingBox) {
        return measured != null ? measured : Bounds.fromEntityFallback(bbWidth, bbHeight, cullingBox);
    }

    static float scaleForBounds(double width, double height) {
        double safeWidth = Double.isFinite(width) ? Math.max(width, 0.2) : 0.2;
        double safeHeight = Double.isFinite(height) ? Math.max(height, 0.2) : 0.2;
        double scale = Math.min(MAX_WIDTH / safeWidth, MAX_HEIGHT / safeHeight);
        return Double.isFinite(scale) && scale > 0 ? (float) scale : 0.25F;
    }

    static float scaleForBounds(Bounds bounds, double minWidth, double minHeight) {
        double horizontal = Math.max(Math.max(bounds.spanX(), bounds.spanZ()), positiveFinite(minWidth));
        double vertical = Math.max(bounds.spanY(), positiveFinite(minHeight));
        return scaleForBounds(horizontal, vertical);
    }

    static PoseStack pose(PoseStack source, float width, float height) {
        return itemPose(source, Bounds.fromHitbox(width, height), width, height);
    }

    static PoseStack itemPose(PoseStack source, Bounds bounds, double bbWidth, double bbHeight) {
        PoseStack preview = isolatedCopy(source);
        float scale = scaleForBounds(bounds, bbWidth, bbHeight);
        preview.translate(0.5F, 0.5F, 0.5F);
        preview.scale(scale, scale, scale);
        preview.translate((float) -bounds.centerX(), (float) -bounds.centerY(), (float) -bounds.centerZ());
        return preview;
    }

    static PoseStack placedPose(PoseStack source, Bounds bounds, double bbWidth, double bbHeight,
                                DollDisplayStyle style) {
        PoseStack preview = isolatedCopy(source);
        float scale = scaleForBounds(bounds, bbWidth, bbHeight) * style.scale();
        if (style == DollDisplayStyle.UPSIDE_DOWN) {
            float visibleHeight = (float) bounds.spanY() * scale;
            preview.translate(0.0F, visibleHeight, 0.0F);
            preview.mulPose(Axis.ZP.rotationDegrees(180.0F));
        }
        preview.scale(scale, scale, scale);
        preview.translate((float) -bounds.centerX(), (float) -bounds.minY(), (float) -bounds.centerZ());
        return preview;
    }

    private static PoseStack isolatedCopy(PoseStack source) {
        // A third-party renderer can throw with arbitrarily many poses still pushed.
        PoseStack preview = new PoseStack();
        preview.last().pose().set(source.last().pose());
        preview.last().normal().set(source.last().normal());
        return preview;
    }

    private static double positiveFinite(double value) {
        return Double.isFinite(value) && value > 0.0 ? value : 0.0;
    }
}
