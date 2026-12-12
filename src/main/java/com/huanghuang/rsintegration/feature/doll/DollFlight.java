package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.advancements.Advancement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class DollFlight {
    private static final ResourceLocation ELYTRA = ResourceLocation.fromNamespaceAndPath("minecraft", "end/elytra");
    // 重生会复用实体 ID，但权限归属于当前 ServerPlayer 实例。
    private static final Map<ServerPlayer, State> LAST_STATE = new IdentityHashMap<>();
    private static final Set<ServerPlayer> GRANTED = Collections.newSetFromMap(new IdentityHashMap<>());

    private DollFlight() {}

    @SubscribeEvent
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase == TickEvent.Phase.END && event.player instanceof ServerPlayer player) {
            refresh(player, false);
        }
    }

    @SubscribeEvent
    public static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) refresh(player, true);
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (!(event.getEntity() instanceof ServerPlayer viewer) || !(event.getTarget() instanceof ServerPlayer subject)) {
            return;
        }
        State state = LAST_STATE.get(subject);
        if (state != null && state.hasWings()) DollFlightSync.send(viewer, subject, state);
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        LAST_STATE.remove(player);
        // Forge 在保存玩家前发出此事件，离线存档不应保留玩偶授予的飞行权限。
        updateGrant(player, false);
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        if (!(event.getOriginal() instanceof ServerPlayer player)) return;
        LAST_STATE.remove(player);
        GRANTED.remove(player);
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        LAST_STATE.clear();
        GRANTED.clear();
    }

    private static void refresh(ServerPlayer player, boolean force) {
        State state = resolve(player);
        if (updateGrant(player, state.hasWings())) player.onUpdateAbilities();
        if (state == State.EQUIPPED && player.getAbilities().flying) state = State.FLYING;

        State previous = LAST_STATE.put(player, state);
        if (!force && state == previous) return;
        if (state.hasWings() || previous != null && previous.hasWings()) {
            DollFlightSync.broadcast(player, state);
        } else {
            DollFlightSync.send(player, player, state);
        }
    }

    private static State resolve(ServerPlayer player) {
        if (!CuriosAccess.isPresent()) return State.NO_CURIOS;
        if (!RSIntegrationConfig.enabled(RSIntegrationConfig.SERVER_SPEC, RSIntegrationConfig.DOLL_CREATIVE_FLIGHT)) {
            return State.DISABLED;
        }
        if (!hasElytra(player)) return State.LOCKED;
        return player.isAlive() && !player.isSpectator() && DollCurioItem.isWearingDoll(player)
                ? State.EQUIPPED : State.UNLOCKED;
    }

    static boolean hasElytra(ServerPlayer player) {
        return completed(player.getAdvancements(), player.server.getAdvancements().getAdvancement(ELYTRA));
    }

    static boolean completed(PlayerAdvancements progress, Advancement advancement) {
        return advancement != null && progress.getOrStartProgress(advancement).isDone();
    }

    static boolean updateGrant(ServerPlayer player, boolean eligible) {
        if (player.isCreative() || player.isSpectator()) {
            GRANTED.remove(player);
            return false;
        }
        Abilities abilities = player.getAbilities();
        if (eligible) {
            if (abilities.mayfly) return false;
            abilities.mayfly = true;
            GRANTED.add(player);
            return true;
        }
        // 只收回自己授予的权限，已经能飞的玩家不受摘下玩偶影响。
        if (!GRANTED.remove(player) || !abilities.mayfly && !abilities.flying) return false;
        abilities.mayfly = false;
        abilities.flying = false;
        return true;
    }
}
