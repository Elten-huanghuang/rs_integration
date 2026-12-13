package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import net.minecraft.advancements.Advancement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.item.ItemStack;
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
    static final ResourceLocation ELYTRA = ResourceLocation.fromNamespaceAndPath("minecraft", "end/elytra");
    // 重生会复用实体 ID，但权限归属于当前 ServerPlayer 实例。
    private static final Map<ServerPlayer, Tracked> LAST_STATE = new IdentityHashMap<>();
    private static final Set<ServerPlayer> GRANTED = Collections.newSetFromMap(new IdentityHashMap<>());

    private DollFlight() {}

    private static final class Tracked {
        State state;
        boolean equipmentChanged;
        boolean alive;
        boolean creative;
        boolean spectator;
    }

    static void markEquipmentChanged(ServerPlayer player) {
        Tracked tracked = LAST_STATE.get(player);
        if (tracked != null) tracked.equipmentChanged = true;
    }

    static void sendWings(ServerPlayer viewer, ServerPlayer subject) {
        Tracked tracked = LAST_STATE.get(subject);
        if (tracked != null && tracked.state.hasWings()) DollFlightSync.send(viewer, subject, tracked.state);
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

    static boolean isFlightEnabled() {
        return RSIntegrationConfig.enabled(RSIntegrationConfig.SERVER_SPEC, RSIntegrationConfig.DOLL_CREATIVE_FLIGHT);
    }

    /** 资格未变时只同步起降；返回 false 表示必须重新读取装备与进度。 */
    static boolean syncFlyingPhase(ServerPlayer player) {
        Tracked tracked = LAST_STATE.get(player);
        if (tracked == null || tracked.equipmentChanged || tracked.alive != player.isAlive()
                || tracked.creative != player.isCreative() || tracked.spectator != player.isSpectator()) {
            return false;
        }
        State previous = tracked.state;
        if (previous == State.NO_CURIOS) return true;
        if ((previous == State.DISABLED) == isFlightEnabled()) return false;
        if (!previous.hasWings()) return true;
        Abilities abilities = player.getAbilities();
        if (!abilities.mayfly && !tracked.creative) return false;
        State next = abilities.flying ? State.FLYING : State.EQUIPPED;
        if (next != previous) {
            tracked.state = next;
            DollFlightSync.broadcast(player, next);
        }
        return true;
    }

    static void refresh(ServerPlayer player, boolean curiosPresent, boolean flightEnabled,
                        ItemStack wornDoll, boolean hasElytra, boolean force) {
        State state = resolve(player, curiosPresent, flightEnabled, wornDoll, hasElytra);
        if (updateGrant(player, state.hasWings())) player.onUpdateAbilities();
        if (state == State.EQUIPPED && player.getAbilities().flying) state = State.FLYING;

        Tracked tracked = LAST_STATE.computeIfAbsent(player, ignored -> new Tracked());
        State previous = tracked.state;
        tracked.state = state;
        tracked.equipmentChanged = false;
        tracked.alive = player.isAlive();
        tracked.creative = player.isCreative();
        tracked.spectator = player.isSpectator();
        if (!force && state == previous) return;
        if (state.hasWings() || previous != null && previous.hasWings()) {
            DollFlightSync.broadcast(player, state);
        } else {
            DollFlightSync.send(player, player, state);
        }
    }

    private static State resolve(ServerPlayer player, boolean curiosPresent, boolean flightEnabled,
                                 ItemStack wornDoll, boolean hasElytra) {
        if (!curiosPresent) return State.NO_CURIOS;
        if (!flightEnabled) return State.DISABLED;
        if (!hasElytra) return State.LOCKED;
        return player.isAlive() && !player.isSpectator() && !wornDoll.isEmpty()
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
