package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.execution.RecursiveCraftSucceededEvent;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.huanghuang.rsintegration.util.RsiChatNotifier.Channel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Predicate;

/** 服务端负责赠礼、个人进度、头衔与追踪同步。 */
public final class LovinService {
    private static final Map<ServerPlayer, Session> SESSIONS = new IdentityHashMap<>();
    private static final PlayerRateLimiter BOOKS = new PlayerRateLimiter();
    private static final PlayerRateLimiter SELECTIONS = new PlayerRateLimiter();
    private static final PlayerRateLimiter JUMPS = new PlayerRateLimiter();
    private static final String MESSAGE = "message.rs_integration.lovin.";

    private LovinService() {}

    private static final class Session {
        final LovinProgress progress;
        int foods, available, usedAirJumps;
        boolean firstVisible, gifted;
        LovinState state = LovinState.OFF;

        Session(ServerPlayer player) {
            progress = new LovinProgress(DollTitle.saved(player));
            updateContent();
        }

        void updateContent() {
            foods = LovinGate.availableFoods();
            available = LovinProgress.availableTitles(foods, CuriosAccess.isPresent(), LovinGate.quests(), LovinGate.boss());
        }
    }

    private static Session session(ServerPlayer player) {
        return SESSIONS.computeIfAbsent(player, Session::new);
    }

    public static boolean wearing(ServerPlayer player) {
        return LovinGate.active() && CuriosAccess.isPresent() && !player.isSpectator()
                && !(player instanceof FakePlayer) && DollCurioItem.wearingLovin(player);
    }

    public static boolean awake(ServerPlayer player) {
        return LovinGate.active() && session(player).progress.awake();
    }

    public static int fed(ServerPlayer player) {
        return LovinGate.active() ? session(player).progress.fed() : 0;
    }

    public static boolean feed(ServerPlayer player, int index) {
        if (!LovinGate.active() || !player.isAlive() || player.isSpectator() || player instanceof FakePlayer) return false;
        Session session = session(player);
        if (!session.progress.feed(index, session.foods)) return false;
        sync(player, session, false);
        return true;
    }

    static void airJump(ServerPlayer player) {
        Session s = SESSIONS.get(player);
        if (s == null || s.usedAirJumps >= s.state.airJumps()
                || JUMPS.isDuplicateTimestamp(player.getUUID(), player.tickCount)
                || !LovinJump.canJump(player) || !wearing(player)) return;
        s.usedAirJumps++;
        double speed = LovinConfig.airJumpPower() + player.getJumpBoostPower();
        LovinJump.apply(player, speed);
        PacketRegistrar.sendToPlayer(player, new LovinJump.Granted(speed));
    }

    static void select(ServerPlayer player, int choice) {
        if (!player.isAlive() || !wearing(player)) return;
        Session s = session(player);
        if (!LovinState.selectable(choice, s.progress.titles())
                || SELECTIONS.isDuplicateTimestamp(player.getUUID(), player.tickCount)) return;
        s.progress.select(choice);
        GooseService.otherDollTitleSelected(player);
        boolean reselected = choice >= 0 && choice == s.state.choice();
        sync(player, s, false);
        if (reselected) refreshName(player);
    }

    static void openBook(ServerPlayer player) {
        if (!player.isAlive() || !wearing(player) || !LovinGate.quests()) return;
        Session s = session(player);
        if ((s.progress.titles() & LovinProgress.QUEST) != 0
                || BOOKS.isRateLimited(player.getUUID(), player.tickCount, 5)) return;
        // FTB 任务书在客户端打开，佩戴状态和打开次数由服务端判定。
        s.progress.openBook();
        sync(player, s, false);
    }

    public static void death(ServerPlayer player, boolean boss) {
        if (!wearing(player)) return;
        Session s = session(player);
        s.progress.death(boss);
        sync(player, s, false);
        if ((s.progress.titles() & LovinProgress.REFLECTION) != 0 && LovinConfig.talkEnabled()
                && player.getRandom().nextDouble() < LovinConfig.reflectionChance()) {
            s.progress.reflect();
        }
    }

    public static void killBoss(ServerPlayer player) {
        if (!wearing(player) || !LovinGate.boss()) return;
        Session s = session(player);
        s.progress.killBoss();
        sync(player, s, false);
    }

    static boolean recordProducts(LovinProgress progress, Map<IntegrationResourceKey, Long> products,
                                  Predicate<ResourceLocation> valid) {
        boolean found = false, star = false;
        for (var entry : products.entrySet()) {
            var key = entry.getKey();
            if (key.kind() != IntegrationResourceKey.ResourceKind.ITEM || entry.getValue() <= 0) continue;
            ResourceLocation id = key.id();
            found |= valid.test(id);
            star |= id.equals(LovinFood.IDS.get(12));
            if (found && star) break;
        }
        return progress.recordCraft(found, star);
    }

    @SubscribeEvent
    public static void crafted(RecursiveCraftSucceededEvent event) {
        if (!LovinGate.active() || event.producedItems().isEmpty() || event.player() instanceof FakePlayer) return;
        ServerPlayer player = event.player();
        Session s = session(player);
        if (s.progress.gifted() && (s.progress.titles() & LovinProgress.STAR_CRAFT) != 0) return;
        if (!recordProducts(s.progress, event.producedItems(), LovinGate::valid)) return;
        if (s.progress.pending() && !deliver(player, s.progress)) {
            RsiChatNotifier.sendWarn(player, Channel.LOVIN, MESSAGE + "pending");
        }
        sync(player, s, false);
    }

    private static boolean deliver(ServerPlayer player, LovinProgress progress) {
        if (!progress.pending() || !player.isAlive() || player.isSpectator()) return false;
        Inventory inventory = player.getInventory();
        ItemStack gift = new ItemStack(RsiItems.LOVIN_DOLL.get());
        // 背包满时直接放回会掉落物品，改为保留待领取状态。
        if (inventory.getFreeSlot() == -1 && inventory.getSlotWithRemainingSpace(gift) == -1) return false;
        if (!inventory.add(gift) || !gift.isEmpty()) return false;
        progress.delivered();
        if (LovinConfig.talkEnabled()) {
            for (int i = 0; i < 4; i++) RsiChatNotifier.sendInfo(player, Channel.LOVIN, MESSAGE + "gift." + i);
        }
        return true;
    }

    /** 由玩偶共用的更新入口调用，只在装备变化和定期扫描时检查佩戴状态。 */
    static void tick(ServerPlayer player, boolean scan) {
        if (!LovinGate.active() || player instanceof FakePlayer) return;
        Session s = SESSIONS.get(player);
        if (s == null) return;
        if (player.onGround()) s.usedAirJumps = 0;
        if (scan) {
            boolean worn = player.isAlive() && wearing(player);
            boolean first = worn && DollCurioItem.lovinFirst(player);
            boolean delivered = s.progress.pending() && deliver(player, s.progress);
            if (worn != s.state.wearing() || first != s.firstVisible || delivered) {
                sync(player, s, false);
            }
        }
        if (s.state.wearing() && s.progress.tick()) sync(player, s, false);
    }

    private static void wing(ServerPlayer player, boolean visible) {
        NetworkHandler.CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> player),
                new LovinState.Wing(player, visible));
    }

    private static boolean displaysWing(LovinState state) {
        return state.wearing() && state.awake() && state.wingEnabled();
    }

    private static void sync(ServerPlayer player, Session s, boolean force) {
        LovinProgress p = s.progress;
        boolean worn = player.isAlive() && wearing(player);
        boolean first = worn && DollCurioItem.lovinFirst(player);
        boolean awake = p.awake();
        p.reconcile(s.available, LovinConfig.hours(), LovinConfig.books(), LovinConfig.deaths());
        LovinState previous = s.state;
        LovinState next = new LovinState(true, worn, p.fed(), s.foods, p.titles(), s.available | p.titles(),
                p.choice(), p.ticks(), LovinConfig.hours(), LovinConfig.books(), LovinConfig.deaths(),
                LovinConfig.looting(awake), LovinConfig.luck(awake), LovinConfig.experienceBonus(),
                LovinConfig.jumpsPerFood(), LovinConfig.maxAirJumps(), LovinConfig.wingEnabled());
        boolean nameChanged = force || first != s.firstVisible || previous.wearing() != worn
                || previous.shown() != next.shown() || previous.choice() != next.choice();
        s.state = next;
        s.firstVisible = first;
        LovinLuck.refresh(player, worn, awake);
        if (nameChanged) refreshName(player);
        if (force || !next.equals(previous)) PacketRegistrar.sendToPlayer(player, next);
        if (displaysWing(previous) != displaysWing(next) || force && displaysWing(next)) {
            wing(player, displaysWing(next));
        }
        if (force || s.gifted != p.gifted() || previous.unlocked() != next.unlocked() || previous.awake() != awake) {
            s.gifted = p.gifted();
            LovinAdvancements.restore(player, p.gifted(), awake, p.titles());
        }
    }

    private static void refreshName(ServerPlayer player) {
        player.refreshDisplayName();
        player.refreshTabListName();
    }

    static void huangSelected(ServerPlayer player) {
        Session s = SESSIONS.get(player);
        if (s != null) {
            s.progress.preferLovin(false);
            refreshName(player);
        }
    }

    static boolean manualChoice(ServerPlayer player) {
        Session s = SESSIONS.get(player);
        return s != null && s.state.wearing() && s.state.choice() >= 0;
    }

    static int displayed(ServerPlayer player, boolean huangShown, boolean huangManual) {
        Session s = SESSIONS.get(player);
        if (s == null || !s.state.wearing()) return LovinState.HIDDEN;
        int id = s.state.shown();
        if (!huangShown || id < 0) return id;
        boolean manual = s.state.choice() >= 0;
        boolean prefer = manual != huangManual ? manual : (manual ? s.progress.preferred() : s.firstVisible);
        return prefer ? id : LovinState.HIDDEN;
    }

    private static void initialize(ServerPlayer player) {
        if (player instanceof FakePlayer) return;
        if (CuriosAccess.isPresent()) DollCurioItem.refreshLovinSlot(player);
        if (!LovinGate.active()) {
            Session s = removeSession(player);
            if (s != null) {
                LovinLuck.refresh(player, false, false);
                refreshName(player);
                PacketRegistrar.sendToPlayer(player, LovinState.OFF);
                if (displaysWing(s.state)) wing(player, false);
            }
            return;
        }
        Session s = session(player);
        s.updateContent();
        if (s.progress.pending()) deliver(player, s.progress);
        sync(player, s, true);
    }

    public static void reload(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) initialize(player);
    }

    @SubscribeEvent
    public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) initialize(player);
    }

    @SubscribeEvent
    public static void dimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (LovinGate.active() && event.getEntity() instanceof ServerPlayer player) initialize(player);
    }

    @SubscribeEvent
    public static void respawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!LovinGate.active() || !(event.getEntity() instanceof ServerPlayer player) || player instanceof FakePlayer) return;
        initialize(player);
        if (session(player).progress.takeReflection() && LovinConfig.talkEnabled()) {
            RsiChatNotifier.sendInfo(player, Channel.LOVIN, MESSAGE + "reflection");
        }
    }

    @SubscribeEvent
    public static void track(PlayerEvent.StartTracking event) {
        if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer subject) {
            Session s = SESSIONS.get(subject);
            if (s != null && displaysWing(s.state)) PacketRegistrar.sendToPlayer(viewer, new LovinState.Wing(subject, true));
        }
    }

    private static Session removeSession(ServerPlayer player) {
        BOOKS.remove(player.getUUID());
        SELECTIONS.remove(player.getUUID());
        JUMPS.remove(player.getUUID());
        return SESSIONS.remove(player);
    }

    @SubscribeEvent
    public static void clone(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer player) removeSession(player);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && removeSession(player) != null) {
            LovinLuck.refresh(player, false, false);
        }
    }

    @SubscribeEvent
    public static void stop(ServerStoppedEvent event) {
        SESSIONS.clear();
        BOOKS.clear();
        SELECTIONS.clear();
        JUMPS.clear();
    }
}
