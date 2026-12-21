package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.doll.DollFlightSync.State;
import net.minecraft.advancements.Advancement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class DollFlight {
    static final ResourceLocation ELYTRA = ResourceLocation.fromNamespaceAndPath("minecraft", "end/elytra");
    // 重生会复用实体 ID，但权限归属于当前 ServerPlayer 实例。
    private static final Map<ServerPlayer, Tracked> LAST_STATE = new IdentityHashMap<>();
    private static final Set<ServerPlayer> GRANTED = Collections.newSetFromMap(new IdentityHashMap<>());
    private static volatile Predicate<Player> clientActiveFlightCheck;

    private DollFlight() {}

    /** 仅由客户端初始化入口绑定，避免服务端类链接客户端类型。 */
    public static void bindClientActiveFlightCheck(Predicate<Player> check) {
        clientActiveFlightCheck = check;
    }

    /** 双端统一判断玩家当前是否正由晃晃玩偶提供有效飞行（用于跳过低优先级飞行饰品的下沉拉扯）。 */
    public static boolean hasActiveFlight(Player player) {
        if (player == null || !player.isAlive() || player.isSpectator()) return false;
        if (player instanceof ServerPlayer sp) {
            Tracked tracked = LAST_STATE.get(sp);
            return tracked != null && !tracked.equipmentChanged
                    && tracked.state != null && tracked.state.hasWings()
                    && isFlightEnabled();
        }
        if (player.level() != null && player.level().isClientSide()) {
            Predicate<Player> check = clientActiveFlightCheck;
            return check != null && check.test(player);
        }
        return false;
    }

    private static final class Tracked {
        State state;
        boolean equipmentChanged;
        boolean alive;
        boolean creative;
        boolean spectator;
        boolean lastFlying;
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

    /** 每刻开始记录玩偶飞行玩家的正常起降状态，供外部误关飞行时无损还原。 */
    public static void recordFlying(ServerPlayer player) {
        Tracked tracked = LAST_STATE.get(player);
        if (tracked == null || tracked.state == null || !tracked.state.hasWings()) return;
        Abilities abilities = player.getAbilities();
        if (abilities.mayfly) tracked.lastFlying = abilities.flying;
    }

    /**
     * 在服务端发出能力同步包前拦截其他模组（如复苏之叶）对 mayfly/flying 的粗暴清零。
     * 玩家自己落地或双击空格只会把 flying 置 false，不会清除 mayfly，因此不会被误拦。
     */
    public static void preserveBeforeAbilitySync(ServerPlayer player) {
        if (player.isCreative() || player.isSpectator() || !player.isAlive()) return;
        Tracked tracked = LAST_STATE.get(player);
        if (tracked == null || tracked.equipmentChanged || tracked.state == null || !tracked.state.hasWings()) return;
        if (!isFlightEnabled()) return;
        Abilities abilities = player.getAbilities();
        if (abilities.mayfly) {
            tracked.lastFlying = abilities.flying;
            return;
        }
        abilities.mayfly = true;
        abilities.flying = tracked.lastFlying;
        // 外部模组已放弃控制权，此时由玩偶兜底维持，摘下玩偶时需正常收回。
        GRANTED.add(player);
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
        tracked.lastFlying = abilities.flying;
        State next = abilities.flying ? State.FLYING : State.EQUIPPED;
        if (next != previous) {
            tracked.state = next;
            DollFlightSync.broadcast(player, next);
        }
        return true;
    }

    static void refresh(ServerPlayer player, boolean curiosPresent, boolean flightEnabled,
                        ItemStack wornDoll, boolean hasElytra, boolean force) {
        Tracked existing = LAST_STATE.get(player);
        State state = resolve(player, curiosPresent, flightEnabled, wornDoll, hasElytra);
        boolean changed = updateGrant(player, state.hasWings());
        if (changed && state.hasWings() && existing != null && !existing.creative && !existing.spectator) {
            player.getAbilities().flying = existing.lastFlying;
        }
        if (state == State.EQUIPPED && player.getAbilities().flying) state = State.FLYING;

        Tracked tracked = LAST_STATE.computeIfAbsent(player, ignored -> new Tracked());
        State previous = tracked.state;
        tracked.state = state;
        tracked.equipmentChanged = false;
        tracked.alive = player.isAlive();
        tracked.creative = player.isCreative();
        tracked.spectator = player.isSpectator();
        tracked.lastFlying = state.hasWings() && player.getAbilities().flying;
        // 先发布资格，再同步能力。撤权时服务端钩子及客户端均不能沿用上一刻的翅膀状态。
        if (force || state != previous) {
            if (state.hasWings() || previous != null && previous.hasWings()) {
                DollFlightSync.broadcast(player, state);
            } else {
                DollFlightSync.send(player, player, state);
            }
        }
        // 跨维度 teleportTo 等场景原版不会补发能力包，强制刷新且具备飞行资格时需重发以同步客户端。
        if (changed || (force && state.hasWings())) player.onUpdateAbilities();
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
