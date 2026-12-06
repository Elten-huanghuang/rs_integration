package com.huanghuang.rsintegration.feature.doll;

/**
 * 晃晃玩偶“弯腰捧腹大笑”动画姿态采样器（纯数学，服务端/单测可安全调用）。
 *
 * <p>角度单位均为度（degree），遵循模型面朝 -Z、+X 为角色左（屏幕左侧）、+Y 朝上的坐标系。</p>
 */
public final class DollLaughAnimation {

    public record Pose(
            float torsoBendForwardDeg,
            float torsoSwayZDeg,
            float headNodForwardDeg,
            float headTiltZDeg,
            float armPitchDeg,
            float armInwardDeg,
            float leftLegKickDeg,
            float rightLegKickDeg) {

        public static final Pose IDLE = new Pose(0.0F, 0.0F, 0.0F, 0.0F, -22.5F, 0.0F, 0.0F, 0.0F);
    }

    private DollLaughAnimation() {}

    /** 根据已播放的连续 tick（含帧间插值）和总时长计算当前骨骼姿态。 */
    public static Pose sample(float elapsedTicks, int durationTicks) {
        if (elapsedTicks < 0.0F || durationTicks <= 0 || elapsedTicks >= durationTicks) {
            return Pose.IDLE;
        }

        // 起势（0..6t）轻微吸气后仰，主段（6..duration-10t）弯腰捧腹抽笑，尾段（最后 10t）平滑回正。
        float rampIn = smoothstep(4.0F, 12.0F, elapsedTicks);
        float rampOut = 1.0F - smoothstep(durationTicks - 10.0F, durationTicks, elapsedTicks);
        float laughEnvelope = rampIn * rampOut;

        float inhale = elapsedTicks < 7.0F
                ? (float) Math.sin(Math.PI * (elapsedTicks / 7.0F))
                : 0.0F;

        // 约 3.6 Hz 的一耸一耸高频狂笑节拍 + 较慢的左右摇摆节拍。
        float bounce = (float) Math.sin(elapsedTicks * 1.15F);
        float delayedBounce = (float) Math.sin(elapsedTicks * 1.15F - 0.65F);
        float sway = (float) Math.sin(elapsedTicks * 0.55F);

        // 躯干保持在 16°~32° 区间弯腰抽笑，头部微抬并随节奏点头，既能看出弯腰捧腹又不至于低头磕地遮脸。
        float torsoBend = -8.0F * inhale + laughEnvelope * (24.0F + 8.0F * bounce);
        float torsoSway = laughEnvelope * (5.5F * sway);

        float headNod = -6.0F * inhale + laughEnvelope * (-4.0F + 9.5F * delayedBounce);
        float headTilt = laughEnvelope * (8.5F * (float) Math.sin(elapsedTicks * 0.55F + 0.45F));

        // 静息双臂 X 角度为 -22.5°；大笑时向内收拢捧住胸腹并随笑声小幅拍动。
        float armInward = laughEnvelope * 32.0F + inhale * 10.0F;
        float armPitch = -22.5F + laughEnvelope * (2.0F - 7.5F * bounce) + inhale * 6.0F;

        // 坐姿双腿随笑声轻微交替颠脚。
        float leftLegKick = laughEnvelope * (4.5F + 5.0F * bounce);
        float rightLegKick = laughEnvelope * (4.5F - 5.0F * bounce);

        return new Pose(torsoBend, torsoSway, headNod, headTilt,
                armPitch, armInward, leftLegKick, rightLegKick);
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        if (edge1 <= edge0) {
            return x >= edge1 ? 1.0F : 0.0F;
        }
        float t = Math.max(0.0F, Math.min(1.0F, (x - edge0) / (edge1 - edge0)));
        return t * t * (3.0F - 2.0F * t);
    }
}
