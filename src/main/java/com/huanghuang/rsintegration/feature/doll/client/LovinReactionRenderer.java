package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollBlockEntity;
import com.huanghuang.rsintegration.feature.doll.DollLaughAnimation.Pose;
import com.huanghuang.rsintegration.feature.doll.LovinDollBlock;

/** Lovin 的喂食动作在客户端采样。无需方块轮询，也不将喂食者的觉醒写入方块。 */
final class LovinReactionRenderer {
    private LovinReactionRenderer() {}

    record Frame(Pose pose, float yaw, float spread, float time) {}
    private static final Frame IDLE = new Frame(Pose.IDLE, 0, -1F, 0);

    static Frame sample(DollBlockEntity entity, float partialTick) {
        float t = entity.lovinElapsed(partialTick);
        int reaction = entity.lovinReaction();
        int index = reaction & 15;
        boolean wing = (reaction & LovinDollBlock.WING) != 0;
        float duration = wing ? 54 : 32;
        if (t <= 0 || t >= duration) return IDLE;
        float strength = Math.min(1F, Math.min(t / 6F, (duration - t) / 9F));
        float spread = wing ? strength : -1F;
        float sway = strength * (float) Math.sin(t * .32);
        float yaw = index == 11 ? 38 * sway : 0;
        Pose pose = switch (index) {
            case 5 -> new Pose(4 * strength, 0, 10 * strength, 0, -22.5F + 49 * strength, 27 * strength, 0, 0);
            case 6 -> {
                float shake = strength * (float) Math.sin(t * 2.3);
                yield new Pose(3 * strength, 3 * shake, 0, -6 * shake, -22.5F + 3 * shake, 0, 0, 0);
            }
            case 9 -> new Pose(70 * strength, 0, 18 * strength, 0, -22.5F + 55 * strength, 0, 0, 0);
            case 10 -> new Pose(5 * strength, 19 * sway, 0, 9 * sway, -22.5F, 0, 0, 0);
            default -> new Pose(0, 0, 9 * sway, 0, -22.5F, 0, 0, 0);
        };
        return new Frame(pose, yaw, spread, t);
    }
}
