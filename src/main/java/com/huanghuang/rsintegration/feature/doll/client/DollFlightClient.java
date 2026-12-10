package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.Update;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Map;

@OnlyIn(Dist.CLIENT)
public final class DollFlightClient {
    private static final Map<Integer, VisualState> STATES = new HashMap<>();

    private DollFlightClient() {}

    static void accept(Update update) {
        long now = Util.getMillis();
        STATES.compute(update.entityId(), (id, old) -> {
            if (old != null && old.state() == update.state()) return old;
            return new VisualState(update.state(), old == null || !old.state().hasWings() ? 0 : old.spread(now), now);
        });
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

    @SubscribeEvent
    public static void onEntityLeave(EntityLeaveLevelEvent event) {
        if (event.getLevel().isClientSide()) STATES.remove(event.getEntity().getId());
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        STATES.clear();
    }

    private record VisualState(State state, float startSpread, long changedAt) {
        float spread(long now) {
            float t = Mth.clamp((now - changedAt) / 230F, 0F, 1F);
            return Mth.lerp(t * t * (3F - 2F * t), startSpread, state == State.FLYING ? 1F : 0F);
        }
    }
}
