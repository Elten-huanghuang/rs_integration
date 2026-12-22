package com.huanghuang.rsintegration.feature.doll;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

public final class LovinJump {
    public record Granted(double speed) {}

    private LovinJump() {}

    public static boolean canJump(Player player) {
        return player.isAlive() && !player.onGround() && !player.isSpectator() && !player.isSleeping()
                && !player.isPassenger() && !player.getAbilities().flying && !player.isFallFlying()
                && !player.isSwimming() && !player.isInFluidType() && !player.onClimbable();
    }

    /** 只改变竖直速度，保留客户端实际的横向惯性，也不直接清除摔落距离。 */
    public static void apply(Player player, double speed) {
        Vec3 motion = player.getDeltaMovement();
        player.setDeltaMovement(motion.x, speed, motion.z);
    }
}
