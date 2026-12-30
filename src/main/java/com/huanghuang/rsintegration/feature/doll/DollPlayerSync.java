package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.util.CuriosAccess;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent;
import net.minecraftforge.event.entity.player.AdvancementEvent.AdvancementProgressEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * 统一协调玩偶飞行与头衔的玩家刻扫描：同一扫描刻只查询一次 Curios 槽位与鞘翅进度，
 * 非扫描刻仅对已激活翅膀的玩家做轻量飞行相位同步。
 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class DollPlayerSync {
    static final int SCAN_INTERVAL_TICKS = 10;

    private DollPlayerSync() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onPlayerTick(TickEvent.PlayerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || !(event.player instanceof ServerPlayer player)) {
            return;
        }
        boolean scan = player.tickCount % SCAN_INTERVAL_TICKS == 0 || !DollFlight.syncFlyingPhase(player);
        if (scan) refreshBoth(player, false);
        LovinService.tick(player, scan);
        PhoebeService.tick(player, scan);
        GooseService.tick(player, scan, player.tickCount % SCAN_INTERVAL_TICKS == 0 ? SCAN_INTERVAL_TICKS : 0);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onDimensionChange(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) refreshBoth(player, true);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) refreshFlight(player, true);
    }

    @SubscribeEvent
    public static void onStartTracking(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer subject) {
            if (!DollFlight.syncFlyingPhase(subject)) refreshBoth(subject, false);
            DollFlight.sendWings(viewer, subject);
        }
    }

    @SubscribeEvent
    public static void onAdvancementProgress(AdvancementProgressEvent event) {
        if (event.getProgressType() == AdvancementProgressEvent.ProgressType.REVOKE
                && event.getEntity() instanceof ServerPlayer player
                && DollFlight.ELYTRA.equals(event.getAdvancement().getId())) {
            refreshBoth(player, false);
        }
    }

    @SubscribeEvent
    public static void onAdvancementEarned(AdvancementEvent.AdvancementEarnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) {
            return;
        }
        if (DollFlight.ELYTRA.equals(event.getAdvancement().getId())) {
            refreshBoth(player, false);
        }
    }

    private static void refreshFlight(ServerPlayer player, boolean force) {
        boolean curiosPresent = CuriosAccess.isPresent();
        ItemStack wornDoll = curiosPresent && player.isAlive() ? DollCurioItem.wornDoll(player) : ItemStack.EMPTY;
        boolean flightEnabled = curiosPresent && DollFlight.isFlightEnabled();
        boolean hasElytra = flightEnabled && DollFlight.hasElytra(player);
        DollFlight.refresh(player, curiosPresent, flightEnabled, wornDoll, hasElytra, force);
    }

    static void refreshBoth(ServerPlayer player, boolean force) {
        boolean curiosPresent = CuriosAccess.isPresent();
        ItemStack wornDoll = curiosPresent && player.isAlive() ? DollCurioItem.wornDoll(player) : ItemStack.EMPTY;
        boolean flightEnabled = curiosPresent && DollFlight.isFlightEnabled();
        boolean hasElytra = (flightEnabled || !wornDoll.isEmpty()) && DollFlight.hasElytra(player);
        DollFlight.refresh(player, curiosPresent, flightEnabled, wornDoll, hasElytra, force);
        DollTitles.refresh(player, curiosPresent, wornDoll, hasElytra, force);
    }
}
