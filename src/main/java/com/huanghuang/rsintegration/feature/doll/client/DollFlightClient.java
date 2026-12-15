package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.Update;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

@OnlyIn(Dist.CLIENT)
public final class DollFlightClient {
    private static final Map<Integer, VisualState> STATES = new HashMap<>();
    private static LocalPlayer recordedPlayer;
    private static boolean localLastFlying;

    private DollFlightClient() {}

    public static void accept(Update update) {
        long now = Util.getMillis();
        STATES.compute(update.entityId(), (id, old) -> {
            if (old != null && old.state() == update.state()) return old;
            return new VisualState(update.state(), old == null || !old.state().hasWings() ? 0 : old.spread(now), now);
        });
        if (recordedPlayer != null && recordedPlayer.getId() == update.entityId() && !update.state().hasWings()) {
            recordedPlayer = null;
        }
    }

    /** 客户端判断该玩家当前是否已激活晃晃玩偶飞行翅膀。 */
    public static boolean hasActiveFlight(@Nullable Player player) {
        if (player == null || !player.isAlive() || player.isSpectator()) return false;
        VisualState visual = STATES.get(player.getId());
        return visual != null && visual.state().hasWings();
    }

    /** 拦截客户端侧其他模组（如双端 curioTick 的复苏之叶）粗暴清零本地 mayfly/flying。 */
    public static void preserveLocalFlight(@Nullable LocalPlayer player) {
        if (player == null || player.isCreative() || !hasActiveFlight(player)) {
            recordedPlayer = null;
            return;
        }
        Abilities abilities = player.getAbilities();
        if (!abilities.mayfly) {
            abilities.mayfly = true;
            abilities.flying = recordedPlayer == player ? localLastFlying
                    : STATES.get(player.getId()).state() == State.FLYING;
        }
        recordedPlayer = player;
        localLastFlying = abilities.flying;
    }

    @Nullable
    static State localState() {
        var player = Minecraft.getInstance().player;
        VisualState visual = player == null ? null : STATES.get(player.getId());
        return visual == null ? null : visual.state();
    }

    static float spread(int entityId) {
        VisualState visual = STATES.get(entityId);
        return visual == null || !visual.state().hasWings() ? -1F : visual.spread(Util.getMillis());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.player instanceof LocalPlayer local) {
            // 原版能力包直接写字段，不能在两包间隙凭旧翅膀状态重新授权。
            if (local.isCreative() || !hasActiveFlight(local)) {
                recordedPlayer = null;
            } else if (local.getAbilities().mayfly) {
                recordedPlayer = local;
                localLastFlying = local.getAbilities().flying;
            }
        }
    }

    @SubscribeEvent
    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        if (!event.getLevel().isClientSide()) return;
        STATES.remove(event.getEntity().getId());
        if (recordedPlayer == event.getEntity()) recordedPlayer = null;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        STATES.clear();
        recordedPlayer = null;
    }

    private record VisualState(State state, float startSpread, long changedAt) {
        float spread(long now) {
            float t = Mth.clamp((now - changedAt) / 230F, 0F, 1F);
            return Mth.lerp(t * t * (3F - 2F * t), startSpread, state == State.FLYING ? 1F : 0F);
        }
    }
}
