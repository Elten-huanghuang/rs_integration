package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.util.Mth;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/**
 * 晃晃玩偶「直面坚守者」的视线判定与亮度渐变。
 *
 * <p>觉醒判定由 {@code DollVisionUnlock} 在服务端调用；客户端只负责
 * 亮度渐变，光贴图注入见 {@code LightTextureVisionMixin}。</p>
 */
public final class DollWardenVision {

    /** 能看见坚守者的最远距离。 */
    private static final double RANGE = 32.0D;

    /** 进入判定：视线与目标方向夹角 35° 以内。 */
    static final double VIEW_DOT = Math.cos(Math.toRadians(35.0D));

    /** 每 tick 睁眼/闭眼的渐变步长：约 13 tick 全开，20 tick 全关。 */
    private static final float RISE_STEP = 0.08F;
    private static final float FALL_STEP = 0.05F;

    private DollWardenVision() {}

    /**
     * 目标是否落在以 {@code look} 为中心、半角为 {@code minDot} 对应角度的视锥内。
     * 距离极近时直接视为在视锥内，避免除零。
     */
    static boolean isInViewCone(Vec3 eye, Vec3 look, Vec3 target, double minDot) {
        Vec3 toTarget = target.subtract(eye);
        if (toTarget.lengthSqr() < 1.0E-6D) return true;
        if (look.lengthSqr() < 1.0E-6D) return false;
        return look.normalize().dot(toTarget.normalize()) >= minDot;
    }

    /** 亮度向目标状态逼近一步，并夹在 [0, 1]。 */
    public static float approach(float current, boolean active) {
        return Mth.clamp(current + (active ? RISE_STEP : -FALL_STEP), 0.0F, 1.0F);
    }

    /** 玩家是否正看着一只活着的、视线可达的坚守者。 */
    static boolean seesWarden(Player player) {
        List<Warden> wardens = player.level().getEntitiesOfClass(
                Warden.class, player.getBoundingBox().inflate(RANGE), Warden::isAlive);
        if (wardens.isEmpty()) return false;
        Vec3 eye = player.getEyePosition();
        Vec3 look = player.getLookAngle();
        for (Warden warden : wardens) {
            Vec3 target = warden.position().add(0.0D, warden.getBbHeight() * 0.6D, 0.0D);
            if (eye.distanceToSqr(target) <= RANGE * RANGE
                    && isInViewCone(eye, look, target, VIEW_DOT)
                    && player.hasLineOfSight(warden)) return true;
        }
        return false;
    }
}
