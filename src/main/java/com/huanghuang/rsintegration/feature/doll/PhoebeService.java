package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.entity.living.LootingLevelEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Map;
import java.util.WeakHashMap;

public final class PhoebeService {
    public record Select(int choice) {}
    private static final PlayerRateLimiter SELECT = new PlayerRateLimiter();
    private static final PlayerRateLimiter TALK = new PlayerRateLimiter();
    private static final Map<ServerPlayer, Session> SESSIONS = new WeakHashMap<>();
    private static boolean enabled;

    private static final class Session {
        PhoebeState state;
        int revealed = -1;
        boolean dirty = true;
    }

    private PhoebeService() {}

    static void register() {
        PacketRegistrar.registerS2C(NetworkPacketIds.PHOEBE_STATE, PhoebeState.class,
                PhoebeState::encode, PhoebeState::decode);
        PacketRegistrar.registerC2S(NetworkPacketIds.PHOEBE_SELECT, Select.class,
                (p, b) -> b.writeByte(p.choice()), b -> new Select(b.readByte()), PhoebeService::select);
        enabled = PhoebeJourney.loaded() && CuriosAccess.isPresent();
        if (enabled) {
            MinecraftForge.EVENT_BUS.register(PhoebeService.class);
            PhoebeEffects.register(PhoebeService::dirty);
        }
    }

    static boolean canTalk(ServerPlayer player) {
        return enabled && !TALK.isRateLimited(player.getUUID(), 800);
    }

    static void dirty(ServerPlayer player) {
        SESSIONS.computeIfAbsent(player, p -> new Session()).dirty = true;
    }

    static void tick(ServerPlayer player, boolean scan) {
        if (!enabled || player instanceof FakePlayer || !player.isAlive()) return;
        Session session = SESSIONS.computeIfAbsent(player, p -> new Session());
        if (scan || session.dirty) sync(player, session, false);
    }

    // 精粹可能在同一刻重抽，先保存替换前的清单。
    @SubscribeEvent
    public static void beforeUse(PlayerInteractEvent.RightClickItem event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        var id = ForgeRegistries.ITEMS.getKey(event.getItemStack().getItem());
        if (id != null && PhoebeJourney.MOD.equals(id.getNamespace())) {
            PhoebeEffects.readDiaries(player, new PhoebeProgress(DollTitle.saved(player)));
            dirty(player);
        }
    }

    private static boolean gift(ServerPlayer player, PhoebeProgress progress) {
        if (!progress.pending() || player.isSpectator()) return false;
        var gift = new ItemStack(RsiItems.PHOEBE_DOLL.get());
        var inventory = player.getInventory();
        // 创造模式下 Inventory.add 可能吞掉溢出物品，先确认确实有空间。
        if (inventory.getFreeSlot() < 0 && inventory.getSlotWithRemainingSpace(gift) < 0) return false;
        if (!PlayerUtils.insertIntoPlayerInventory(player, gift).isEmpty()) return false;
        progress.gifted();
        RsiChatNotifier.sendSuccess(player, RsiChatNotifier.Channel.PHOEBE, "message.rs_integration.phoebe.gift");
        return true;
    }

    private static void sync(ServerPlayer player, Session session, boolean force) {
        session.dirty = false;
        var saved = DollTitle.saved(player);
        var progress = new PhoebeProgress(saved);
        int revealed = PhoebeJourney.revealed(saved);
        boolean wearing = !player.isSpectator() && DollCurioItem.wearingPhoebe(player);
        var old = session.state;
        PhoebeEffects.readDiaries(player, progress);
        boolean obtained = gift(player, progress);
        if (!obtained && !wearing && (progress.unlocked() & 1) == 0) {
            obtained = PlayerUtils.allCarriedStacks(player).stream().anyMatch(DollCurioItem::phoebe);
        }
        var rules = PhoebeState.Rules.read(RSIntegrationConfig.PHOEBE);
        int unlocked = progress.unlock(obtained, wearing, rules.milestones(), PhoebeJourney.ALL);
        int b = progress.biomes().size();
        int s = progress.structures().size();
        boolean rebuild = progress.takeVisibilityChange() || force || old == null || b != old.biomes() || s != old.structures()
                || revealed != session.revealed;
        var next = new PhoebeState(wearing, unlocked, progress.choice(), b, s, rules,
                rebuild ? PhoebeProgress.visible(progress.biomes(), revealed) : old.knownBiomes(),
                rebuild ? PhoebeProgress.visible(progress.structures(), revealed) : old.knownStructures());
        session.state = next;
        session.revealed = revealed;
        PhoebeEffects.apply(player, next);
        if (!force && next.equals(old)) return;
        int award = force || old == null ? unlocked : unlocked & ~old.unlocked();
        PhoebeTitle.award(player, award);
        if (force || old == null || old.shown() != next.shown() || old.choice() != next.choice()) refreshName(player);
        PacketRegistrar.sendToPlayer(player, next);
    }

    private static void refreshName(ServerPlayer player) {
        player.refreshDisplayName();
        player.refreshTabListName();
    }

    private static void select(ServerPlayer player, Select packet) {
        if (!enabled || !player.isAlive() || player.isSpectator() || SELECT.isRateLimited(player.getUUID(), 80)
                || !DollCurioItem.wearingPhoebe(player)) return;
        Session session = SESSIONS.get(player);
        int choice = packet.choice();
        if (session == null || session.state == null || choice != PhoebeState.AUTO
                && choice != PhoebeState.HIDDEN && !session.state.available(choice)) return;
        new PhoebeProgress(DollTitle.saved(player)).select(choice);
        sync(player, session, true);
    }

    static int displayed(ServerPlayer player, boolean otherShown, boolean otherManual) {
        Session session = SESSIONS.get(player);
        if (session == null || session.state == null) return PhoebeState.HIDDEN;
        var state = session.state;
        if (!otherShown || state.shown() < 0) return state.shown();
        boolean manual = state.choice() >= 0;
        boolean first = manual != otherManual ? manual : new PhoebeProgress(DollTitle.saved(player)).preferred();
        return first ? state.shown() : PhoebeState.HIDDEN;
    }

    static void otherSelected(ServerPlayer player) {
        if (!enabled || !SESSIONS.containsKey(player)) return;
        var progress = new PhoebeProgress(DollTitle.saved(player));
        if (progress.preferred()) {
            progress.prefer(false);
            refreshName(player);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public static void onLoot(LootingLevelEvent event) {
        var source = event.getDamageSource();
        if (source == null || !(source.getEntity() instanceof ServerPlayer player)
                || event.getEntity() instanceof Player) return;
        Session session = SESSIONS.get(player);
        if (player.isSpectator() || session == null || session.state == null || session.state.looting() == 0
                || !DollCurioItem.wearingPhoebe(player)) return;
        event.setLootingLevel((int) Math.min(Integer.MAX_VALUE, (long) event.getLootingLevel() + session.state.looting()));
    }

    @SubscribeEvent
    public static void reload(OnDatapackSyncEvent event) {
        if (event.getPlayer() == null) {
            for (var player : event.getPlayerList().getPlayers()) SESSIONS.remove(player);
        }
    }

    @SubscribeEvent
    public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) dirty(player);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SESSIONS.remove(player);
            TALK.remove(player.getUUID());
            SELECT.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        SESSIONS.clear();
        TALK.clear();
        SELECT.clear();
    }
}
