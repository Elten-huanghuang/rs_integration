package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.util.IdentityHashMap;
import java.util.Map;

/** 公开头衔随原版玩家列表同步，只有本人接收解锁进度和偏好。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class DollTitles {
    private static final Map<ServerPlayer, State> ACTIVE = new IdentityHashMap<>();
    private static final PlayerRateLimiter SELECTIONS = new PlayerRateLimiter();
    private static final State OFF = new State(0, 0, DollTitle.HIDDEN);

    private DollTitles() {}

    public record Select(DollTitle choice) {}

    public record State(int unlocked, int styles, DollTitle choice) {
        public DollTitle shown() {
            return choice.resolve(unlocked);
        }
    }

    public record Update(State state, int newlyUnlocked) {
        void encode(FriendlyByteBuf buf) {
            buf.writeVarInt(state.unlocked()).writeVarInt(state.styles()).writeEnum(state.choice());
            buf.writeVarInt(newlyUnlocked);
        }

        static Update decode(FriendlyByteBuf buf) {
            State state = new State(buf.readVarInt(), buf.readVarInt(), buf.readEnum(DollTitle.class));
            return new Update(state, buf.readVarInt());
        }
    }

    static void register() {
        PacketRegistrar.registerS2C(NetworkPacketIds.DOLL_TITLE_STATE, Update.class, Update::encode, Update::decode);
        PacketRegistrar.registerC2S(NetworkPacketIds.DOLL_TITLE_SELECT, Select.class,
                (packet, buf) -> buf.writeEnum(packet.choice()), buf -> new Select(buf.readEnum(DollTitle.class)),
                DollTitles::select);
    }

    static void collect(ServerPlayer player, ItemStack stack) {
        DollAdvancements.awardStyles(player, collect(DollTitle.saved(player), stack));
    }

    /** 背包和头饰共用同一份记录，只返回本次新收集的形态。 */
    static int collect(CompoundTag saved, ItemStack stack) {
        int old = saved.getInt(DollTitle.STYLES);
        int styles = old | (1 << DollDisplayStyle.fromStack(stack).ordinal());
        if (old != styles) saved.putInt(DollTitle.STYLES, styles);
        return styles & ~old;
    }

    private static void select(ServerPlayer player, Select packet) {
        if (SELECTIONS.isRateLimited(player.getUUID(), 80) || !CuriosAccess.isPresent()
                || !player.isAlive() || !DollCurioItem.isWearingDoll(player)) return;
        // 重新检查服务端进度，不能用客户端预览或过期状态越级选择。
        CompoundTag saved = DollTitle.saved(player);
        int mask = unlocked(player, DollFlight.hasElytra(player), saved.getInt(DollTitle.STYLES));
        if (packet.choice().select(saved, mask)) {
            refresh(player, false);
            LovinService.huangSelected(player);
            GooseService.otherDollTitleSelected(player);
        }
    }

    private static int unlocked(ServerPlayer player, boolean hasElytra, int styles) {
        return DollTitle.unlocks(hasElytra,
                DollVisionUnlock.isUnlocked(player.getPersistentData()), styles);
    }

    private static void refresh(ServerPlayer player, boolean force) {
        boolean curiosPresent = CuriosAccess.isPresent();
        if (!curiosPresent) return;
        ItemStack doll = player.isAlive() ? DollCurioItem.wornDoll(player) : ItemStack.EMPTY;
        boolean hasElytra = !doll.isEmpty() && DollFlight.hasElytra(player);
        refresh(player, true, doll, hasElytra, force);
    }

    static void refresh(ServerPlayer player, boolean curiosPresent, ItemStack doll, boolean hasElytra, boolean force) {
        if (!curiosPresent) return;
        ItemStack activeDoll = player.isAlive() ? doll : ItemStack.EMPTY;
        State previous = ACTIVE.getOrDefault(player, OFF);
        State next = OFF;
        int newlyUnlocked = 0;
        if (!activeDoll.isEmpty()) {
            CompoundTag saved = DollTitle.saved(player);
            DollAdvancements.awardStyles(player, collect(saved, activeDoll));
            int styles = saved.getInt(DollTitle.STYLES);
            int mask = unlocked(player, hasElytra, styles);
            next = new State(mask, styles, DollTitle.choice(saved));
            int notified = saved.getInt(DollTitle.NOTIFIED);
            newlyUnlocked = mask & ~notified;
            if (newlyUnlocked != 0) {
                saved.putInt(DollTitle.NOTIFIED, notified | mask);
                newlyUnlocked = DollAdvancements.awardTitles(player, newlyUnlocked);
            }
        }
        if (!force && previous.equals(next)) return;
        if (next == OFF) ACTIVE.remove(player);
        else ACTIVE.put(player, next);
        if (force || previous.shown() != next.shown()) {
            player.refreshDisplayName();
            player.refreshTabListName();
        }
        PacketRegistrar.sendToPlayer(player, new Update(next, newlyUnlocked));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onName(PlayerEvent.NameFormat event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        State state = ACTIVE.getOrDefault(player, OFF);
        DollTitle title = state.shown();
        boolean huangManual = title != DollTitle.HIDDEN && state.choice() != DollTitle.AUTO;
        int lovin = LovinService.displayed(player, title != DollTitle.HIDDEN, state.choice() != DollTitle.AUTO);
        int goose = GooseService.displayedTitle(player);
        boolean otherShown = lovin >= 0 || title != DollTitle.HIDDEN;
        boolean otherManual = huangManual || (lovin >= 0 && LovinService.manualChoice(player));
        if (goose >= 0 && (!otherShown || GooseService.prefersGoose(player, otherManual))) {
            event.setDisplayname(GooseTitle.prefix(goose, event.getDisplayname(), player.getScoreboardName()));
        } else if (lovin >= 0) {
            event.setDisplayname(LovinTitle.prefix(lovin, event.getDisplayname(), player.getScoreboardName()));
        } else if (title != DollTitle.HIDDEN) {
            event.setDisplayname(title.prefix(event.getDisplayname(), player.getScoreboardName()));
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onTab(PlayerEvent.TabListNameFormat event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        State state = ACTIVE.getOrDefault(player, OFF);
        DollTitle title = state.shown();
        boolean huangManual = title != DollTitle.HIDDEN && state.choice() != DollTitle.AUTO;
        int lovin = LovinService.displayed(player, title != DollTitle.HIDDEN, state.choice() != DollTitle.AUTO);
        int goose = GooseService.displayedTitle(player);
        if (title == DollTitle.HIDDEN && lovin < 0 && goose < 0) return;
        Component base = event.getDisplayName();
        if (base == null) base = PlayerTeam.formatNameForTeam(player.getTeam(), player.getName());
        boolean otherShown = lovin >= 0 || title != DollTitle.HIDDEN;
        boolean otherManual = huangManual || (lovin >= 0 && LovinService.manualChoice(player));
        if (goose >= 0 && (!otherShown || GooseService.prefersGoose(player, otherManual))) {
            event.setDisplayName(GooseTitle.prefix(goose, base, player.getScoreboardName()));
        } else if (lovin >= 0) {
            event.setDisplayName(LovinTitle.prefix(lovin, base, player.getScoreboardName()));
        } else {
            event.setDisplayName(title.prefix(base, player.getScoreboardName()));
        }
    }

    @SubscribeEvent
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DollAdvancements.restore(player);
            refresh(player, true);
        }
    }

    @SubscribeEvent
    public static void onClone(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer old) ACTIVE.remove(old);
    }

    @SubscribeEvent
    public static void onRespawn(PlayerEvent.PlayerRespawnEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !CuriosAccess.isPresent()) return;
        refresh(player, true);
        // 新实体的缓存初始为 null；若重生丢失饰品，Forge 的 null → null 不会清除旧列表前缀。
        if (player.getTabListDisplayName() == null) {
            player.server.getPlayerList().broadcastAll(new ClientboundPlayerInfoUpdatePacket(
                    ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, player));
        }
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ACTIVE.remove(player);
            SELECTIONS.remove(player.getUUID());
        }
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent event) {
        ACTIVE.clear();
        SELECTIONS.clear();
    }
}
