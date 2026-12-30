package com.huanghuang.rsintegration.feature.doll;

import com.huanghuang.rsintegration.config.GooseSettings;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.core.RsiItems;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.entity.living.LivingAttackEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.living.LivingDropsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** Server authority for Goose collection, combat effects and the mob-model drop loop. */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class GooseService {
    public enum FeedResult { REJECTED, FIRST, REPEAT }

    public static final TagKey<EntityType<?>> GOOSE_COLLECTIBLE = TagKey.create(Registries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "goose_collectible"));
    public static final TagKey<EntityType<?>> GOOSE_EXCLUDED = TagKey.create(Registries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "goose_excluded"));
    public static final TagKey<EntityType<?>> GOOSE_UNDEAD = TagKey.create(Registries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "goose_undead"));
    public static final TagKey<EntityType<?>> GOOSE_AQUATIC = TagKey.create(Registries.ENTITY_TYPE,
            ResourceLocation.fromNamespaceAndPath(RsiCore.MOD_ID, "goose_aquatic"));

    private static final Set<ResourceLocation> DEFAULT_COLLECTIBLE = Set.of(
            ResourceLocation.fromNamespaceAndPath("minecraft", "iron_golem"),
            ResourceLocation.fromNamespaceAndPath("minecraft", "snow_golem"),
            ResourceLocation.fromNamespaceAndPath("minecraft", "villager"),
            ResourceLocation.fromNamespaceAndPath("minecraft", "wandering_trader"));
    private static final Set<ResourceLocation> DEFAULT_EXCLUDED = Set.of(
            ResourceLocation.fromNamespaceAndPath("minecraft", "player"),
            ResourceLocation.fromNamespaceAndPath("minecraft", "giant"),
            ResourceLocation.fromNamespaceAndPath("minecraft", "illusioner"));
    private static final ResourceLocation CHICKEN_ID = ResourceLocation.fromNamespaceAndPath("minecraft", "chicken");

    public static final ResourceLocation THEME_ADVANCEMENT = ResourceLocation.fromNamespaceAndPath(
            RsiCore.MOD_ID, "doll/goose/theme_saved");
    private static final long WORN_24H_TICKS = 24L * 72000L;
    private static final long WORN_100H_TICKS = 100L * 72000L;
    private static final UUID HEALTH_ID = UUID.fromString("c07a071f-9fe0-4c8e-9ccf-1f607aad8f01");
    private static final UUID LUCK_ID = UUID.fromString("c07a071f-9fe0-4c8e-9ccf-1f607aad8f02");
    private static volatile Set<ResourceLocation> availableSnapshot = Set.of();
    private static final Map<ServerPlayer, Session> SESSIONS = new IdentityHashMap<>();
    private static final PlayerRateLimiter SELECT_LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter THEME_LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter INTERACT_LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter FEED_LIMITER = new PlayerRateLimiter();
    private static final PlayerRateLimiter BOOK_REQUEST_LIMITER = new PlayerRateLimiter();
    private static volatile BooleanSupplier clientActive = () -> false;
    private static volatile boolean tagsLoaded;

    private GooseService() {}

    private static final class Session {
        final GooseProgress progress;
        final Set<ResourceLocation> owned;
        GooseState state = GooseState.OFF;
        int lastWornTick = -1;
        boolean dirty = true;
        boolean bookDirty = true;

        Session(ServerPlayer player) {
            progress = new GooseProgress(DollTitle.saved(player));
            owned = new LinkedHashSet<>(progress.ids());
        }
    }

    public static void bindClient(BooleanSupplier synced) {
        if (synced != null) clientActive = synced;
    }

    private static GooseSettings settings() { return RSIntegrationConfig.GOOSE; }

    public static boolean active() {
        return RSIntegrationConfig.enabled(RSIntegrationConfig.SERVER_SPEC, settings().enabled);
    }

    public static boolean active(@Nullable LivingEntity entity) {
        return entity != null && (entity.level().isClientSide ? clientActive.getAsBoolean() : active());
    }

    static boolean activeForRecipe(boolean client) {
        return client ? clientActive.getAsBoolean() : active();
    }

    public static boolean isCollectibleType(@Nullable EntityType<?> type, @Nullable ResourceLocation id) {
        if (type == null || id == null || type == EntityType.PLAYER || type == EntityType.ARMOR_STAND) return false;
        // 生成分类不能证明实体是生物。先核对原版和 Forge 的生物属性注册，再允许标签补录杂项生物。
        if (!DefaultAttributes.hasSupplier(type)) return false;
        if (tagsLoaded) {
            if (type.is(GOOSE_EXCLUDED)) return false;
            return type.is(GOOSE_COLLECTIBLE) || type.getCategory() != MobCategory.MISC;
        }
        if (DEFAULT_EXCLUDED.contains(id)) return false;
        return DEFAULT_COLLECTIBLE.contains(id) || type.getCategory() != MobCategory.MISC;
    }

    private static Session session(ServerPlayer player) {
        return SESSIONS.computeIfAbsent(player, Session::new);
    }

    public static boolean wearing(Player player) {
        return active(player) && CuriosAccess.isPresent() && player.isAlive() && !player.isSpectator()
                && !(player instanceof FakePlayer) && DollCurioItem.wearingGoose(player);
    }

    /** O(1) cached wear check for high-frequency combat/jump events (kept fresh by equip & scan ticks). */
    static boolean isWearingCached(ServerPlayer player) {
        Session s = SESSIONS.get(player);
        return s != null && s.state.active() && s.state.wearing() && player.isAlive() && !player.isSpectator();
    }

    /** Snapshot from currently loaded living entity types. Published as an immutable set for lock-free reads. */
    public static synchronized void refreshTypes() {
        LinkedHashSet<ResourceLocation> next = new LinkedHashSet<>();
        for (var type : ForgeRegistries.ENTITY_TYPES.getValues()) {
            ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (isCollectibleType(type, id)) next.add(id);
        }
        availableSnapshot = Collections.unmodifiableSet(next);
        for (Session s : SESSIONS.values()) {
            s.dirty = true;
            s.bookDirty = true;
        }
    }

    public static int availableCount() { return availableSnapshot.size(); }
    public static Set<ResourceLocation> availableTypes() { return availableSnapshot; }

    public static int collected(ServerPlayer player) {
        return countCollected(session(player).owned, availableSnapshot);
    }

    private static int countCollected(Set<ResourceLocation> owned, Set<ResourceLocation> available) {
        if (owned.isEmpty() || available.isEmpty()) return 0;
        int n = 0;
        Set<ResourceLocation> smaller = owned.size() <= available.size() ? owned : available;
        Set<ResourceLocation> larger = smaller == owned ? available : owned;
        for (ResourceLocation id : smaller) {
            if (larger.contains(id)) n++;
        }
        return n;
    }

    public static boolean awakened(ServerPlayer player) {
        int total = availableCount();
        return total > 0 && collected(player) >= Math.ceil(total * settings().awakeningRatio.get());
    }

    static int displayedTitle(ServerPlayer player) {
        Session s = SESSIONS.get(player);
        return s != null && s.state.active() ? s.state.shown() : GooseState.HIDDEN;
    }

    /** Returns true when Goose should take precedence over Huang/Lovin in unified DollTitles formatting. */
    static boolean prefersGoose(ServerPlayer player, boolean otherManual) {
        Session s = SESSIONS.get(player);
        if (s == null || !s.state.wearing() || s.state.shown() < 0) return false;
        boolean gooseManual = s.state.choice() >= 0;
        if (gooseManual != otherManual) return gooseManual;
        return s.progress.preferGoose();
    }

    static boolean manualChoice(ServerPlayer player) {
        Session session = SESSIONS.get(player);
        return session != null && session.state.shown() >= 0 && session.state.choice() >= 0;
    }

    static void otherDollTitleSelected(ServerPlayer player) {
        PhoebeService.otherSelected(player);
        Session s = SESSIONS.get(player);
        if (s != null && s.progress.preferGoose()) {
            s.progress.preferGoose(false);
            refreshName(player);
        }
    }

    private static int computeUnlocked(ServerPlayer player, GooseProgress p, Set<ResourceLocation> owned,
                                       Set<ResourceLocation> available, int collected, int total) {
        int existing = p.unlockedTitles();
        int mask = existing;
        long feedCount = p.feedCount();
        if (feedCount >= 1) mask |= 1;
        if (collected >= 10) mask |= 1 << 1;
        if (collected >= 25) mask |= 1 << 2;
        if (collected >= 50) mask |= 1 << 3;
        if (collected >= 100) mask |= 1 << 4;
        if (total > 0 && (long) collected * 4 >= total) mask |= 1 << 5;
        if (feedCount >= 1000) mask |= 1 << 6;
        if ((mask & (1 << 7)) == 0 && hasRepeated100(owned, p)) mask |= 1 << 7;
        if ((mask & (1 << 8)) == 0 && p.rapid(player.level().getGameTime())) mask |= 1 << 8;
        if (feedCount >= 64) mask |= 1 << 9;
        if ((mask & (1 << 10)) == 0 && collected >= 10 && countUndead(owned, available) >= 10) mask |= 1 << 10;
        if ((mask & (1 << 11)) == 0 && collected >= 10 && countAquatic(owned, available) >= 10) mask |= 1 << 11;
        if ((mask & (1 << 12)) == 0 && owned.contains(CHICKEN_ID)) mask |= 1 << 12;
        if ((mask & (1 << 13)) == 0 && kills(player) >= 10000) mask |= 1 << 13;
        if ((mask & (1 << 14)) == 0 && p.wornSinceFeedTicks() >= WORN_24H_TICKS) mask |= 1 << 14;
        if ((mask & (1 << 15)) == 0 && p.wornTicks() >= WORN_100H_TICKS) mask |= 1 << 15;
        if ((mask & (1 << 16)) == 0 && p.selfFeedAttempts() > 0) mask |= 1 << 16;
        if (total > 0 && collected >= Math.ceil(total * settings().awakeningRatio.get())) mask |= 1 << 17;
        if (total > 0 && collected >= Math.ceil(total * 0.75)) mask |= 1 << 18;
        if (total > 0 && collected >= Math.ceil(total * 0.90)) mask |= 1 << 19;
        if (total >= 2 && collected >= total - 1) mask |= 1 << 20;
        if (total > 0 && collected >= total) mask |= 1 << 21;
        return mask == existing ? existing : p.unlockTitles(mask);
    }

    private static boolean hasRepeated100(Set<ResourceLocation> owned, GooseProgress p) {
        for (ResourceLocation id : owned) {
            if (p.repeated(id) >= 100) return true;
        }
        return false;
    }

    private static long kills(ServerPlayer p) {
        return p.getPersistentData().getCompound(ServerPlayer.PERSISTED_NBT_TAG).getLong("rs_integration:goose_kills");
    }

    private static int countUndead(Set<ResourceLocation> owned, Set<ResourceLocation> available) {
        int n = 0;
        for (ResourceLocation id : owned) {
            if (!available.contains(id)) continue;
            EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
            if (isUndead(type, id) && ++n >= 10) return n;
        }
        return n;
    }

    static boolean isUndead(@Nullable EntityType<?> type, ResourceLocation id) {
        if (type != null && (type.is(GOOSE_UNDEAD) || type.is(EntityTypeTags.SKELETONS))) return true;
        String path = id.getPath();
        return path.contains("zombie") || path.contains("skeleton") || path.equals("drowned")
                || path.equals("phantom") || path.equals("wither") || path.equals("husk")
                || path.equals("stray") || path.equals("zombified_piglin") || path.equals("zoglin");
    }

    private static int countAquatic(Set<ResourceLocation> owned, Set<ResourceLocation> available) {
        int n = 0;
        for (ResourceLocation id : owned) {
            if (!available.contains(id)) continue;
            EntityType<?> type = ForgeRegistries.ENTITY_TYPES.getValue(id);
            if (isAquatic(type) && ++n >= 10) return n;
        }
        return n;
    }

    static boolean isAquatic(@Nullable EntityType<?> type) {
        if (type == null) return false;
        if (type.is(GOOSE_AQUATIC)) return true;
        MobCategory category = type.getCategory();
        return category == MobCategory.WATER_AMBIENT
                || category == MobCategory.WATER_CREATURE
                || category == MobCategory.UNDERGROUND_WATER_CREATURE
                || category == MobCategory.AXOLOTLS;
    }

    public static GooseState state(ServerPlayer p) {
        return state(p, wearing(p));
    }

    private static GooseState state(ServerPlayer p, boolean worn) {
        if (!active()) return GooseState.OFF;
        Session s = session(p);
        Set<ResourceLocation> available = availableSnapshot;
        int total = available.size();
        int n = countCollected(s.owned, available);
        int unlocked = computeUnlocked(p, s.progress, s.owned, available, n, total);
        return new GooseState(true, worn, n, total, unlocked, s.progress.choice(),
                settings().healthPerModel.get(), settings().luckPerModel.get(),
                settings().dropChance.get(), settings().awakeningRatio.get());
    }

    public static void select(ServerPlayer p, int choice) {
        if (!wearing(p) || SELECT_LIMITER.isRateLimited(p.getUUID(), 80)) return;
        Session s = session(p);
        GooseState current = state(p, true);
        if (!GooseState.selectable(choice, current.unlocked())) return;
        PhoebeService.otherSelected(p);
        s.progress.choice(choice);
        s.progress.preferGoose(choice != GooseState.HIDDEN);
        s.dirty = true;
        sync(p, true);
    }

    static boolean interactionRateLimited(UUID playerId, long intervalMillis) {
        return INTERACT_LIMITER.isRateLimited(playerId, intervalMillis);
    }

    public static void reload(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            Session s = SESSIONS.get(player);
            if (s != null) s.dirty = true;
            sync(player, true);
        }
    }

    public static void sync(ServerPlayer p, boolean force) {
        sync(p, force, wearing(p));
    }

    private static void sync(ServerPlayer p, boolean force, boolean worn) {
        if (p instanceof FakePlayer) return;
        if (!active()) {
            Session removed = SESSIONS.remove(p);
            boolean hadName = removed != null && removed.state.shown() != GooseState.HIDDEN;
            update(p.getAttribute(Attributes.MAX_HEALTH), HEALTH_ID, "Goose Doll collection health", 0);
            update(p.getAttribute(Attributes.LUCK), LUCK_ID, "Goose Doll awakening luck", 0);
            if (hadName || force) refreshName(p);
            if (force || (removed != null && removed.state.active())) {
                PacketRegistrar.sendToPlayer(p, GooseState.OFF);
            }
            return;
        }
        Session s = session(p);
        GooseState previous = s.state;
        GooseState next = state(p, worn);
        s.state = next;
        s.dirty = false;
        applyAttributes(p, next);
        if (force || next.unlocked() != previous.unlocked()) {
            GooseTitle.awardUnlocked(p, next.unlocked());
        }
        if (s.progress.themeRewarded()) {
            if (force) awardThemeAdvancement(p);
            if (s.progress.themePending()) deliverThemeGift(p, s.progress);
        }
        boolean nameChanged = force || previous.wearing() != next.wearing()
                || previous.shown() != next.shown() || previous.choice() != next.choice();
        if (nameChanged) refreshName(p);
        if (force || !next.equals(previous)) {
            PacketRegistrar.sendToPlayer(p, next);
        }
        if (s.bookDirty) {
            GooseBook.sendSnapshot(p, availableSnapshot, s.progress);
            s.bookDirty = false;
        }
        if (next.wearing()) ensureWaterBreathing(p);
    }

    static void sendBook(ServerPlayer player) {
        if (!wearing(player) || BOOK_REQUEST_LIMITER.isRateLimited(player.getUUID(), 250)) return;
        GooseBook.sendSnapshot(player, availableSnapshot, new GooseProgress(DollTitle.saved(player)));
    }

    private static void refreshName(ServerPlayer player) {
        player.refreshDisplayName();
        player.refreshTabListName();
    }

    static synchronized void clear() {
        availableSnapshot = Set.of();
        SESSIONS.clear();
        SELECT_LIMITER.clear();
        THEME_LIMITER.clear();
        INTERACT_LIMITER.clear();
        FEED_LIMITER.clear();
        BOOK_REQUEST_LIMITER.clear();
        tagsLoaded = false;
    }

    public static void recordThemeSaved(ServerPlayer player) {
        if (!active() || !player.isAlive() || player.isSpectator()
                || player instanceof FakePlayer || THEME_LIMITER.isRateLimited(player.getUUID(), 500)) return;
        GooseProgress progress = session(player).progress;
        boolean newlyClaimed = progress.claimThemeReward();
        awardThemeAdvancement(player);
        if (progress.themePending() && !deliverThemeGift(player, progress) && newlyClaimed) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.CRAFTING, "message.rs_integration.goose.theme_pending");
        }
    }

    private static void awardThemeAdvancement(ServerPlayer player) {
        var advancement = player.server.getAdvancements().getAdvancement(THEME_ADVANCEMENT);
        if (advancement == null) return;
        var progress = player.getAdvancements();
        if (!progress.getOrStartProgress(advancement).isDone()) {
            progress.award(advancement, "saved");
        }
    }

    private static boolean deliverThemeGift(ServerPlayer player, GooseProgress progress) {
        if (!progress.themePending() || !player.isAlive() || player.isSpectator()) return false;
        Inventory inventory = player.getInventory();
        ItemStack gift = new ItemStack(RsiItems.GOOSE_DOLL.get());
        if (inventory.getFreeSlot() == -1 && inventory.getSlotWithRemainingSpace(gift) == -1) return false;
        if (!inventory.add(gift) || !gift.isEmpty()) return false;
        progress.markThemeDelivered();
        RsiChatNotifier.sendSuccess(player, RsiChatNotifier.Channel.CRAFTING, "message.rs_integration.goose.theme_gift");
        return true;
    }

    public static void recordGooseSelfFeed(ServerPlayer player) {
        if (!active() || !player.isAlive() || player.isSpectator()
                || player instanceof FakePlayer) return;
        Session s = session(player);
        s.progress.recordSelfFeedAttempt();
        s.dirty = true;
        sync(player, false);
    }

    /** 摆放和佩戴共用服务端结算。重复喂食仍计入头衔，但不会重复增加收藏种类。 */
    static FeedResult feed(ServerPlayer player, ItemStack stack) {
        if (!active() || !player.isAlive() || player.isSpectator()
                || player instanceof FakePlayer || stack.isEmpty()
                || !stack.is(RsiItems.MOB_MODEL_DOLL.get())) return FeedResult.REJECTED;
        ResourceLocation id = MobModelDollData.entityId(stack);
        if (id == null || !availableSnapshot.contains(id)
                || FEED_LIMITER.isDuplicateTimestamp(player.getUUID(), player.tickCount)) return FeedResult.REJECTED;
        Session s = session(player);
        long count = s.progress.record(id);
        s.progress.recordRapid(player.level().getGameTime());
        boolean first = s.owned.add(id);
        if (first) s.progress.add(id);
        var name = stack.getHoverName();
        if (!player.getAbilities().instabuild) stack.shrink(1);
        // 首次同步或目录重载会发送包含本次喂食的完整图鉴。
        if (!s.bookDirty) PacketRegistrar.sendToPlayer(player, GooseBook.update(id, count));
        sync(player, false);
        player.displayClientMessage(first
                ? RsiChatNotifier.formatBody(RsiChatNotifier.Level.SUCCESS, "message.rs_integration.goose.first_feed", name)
                : RsiChatNotifier.formatBody(RsiChatNotifier.Level.INFO, "message.rs_integration.goose.repeat_feed", name, count), true);
        return first ? FeedResult.FIRST : FeedResult.REPEAT;
    }

    public static void refreshAttributes(ServerPlayer player) {
        if (!active()) {
            update(player.getAttribute(Attributes.MAX_HEALTH), HEALTH_ID, "Goose Doll collection health", 0);
            update(player.getAttribute(Attributes.LUCK), LUCK_ID, "Goose Doll awakening luck", 0);
            return;
        }
        applyAttributes(player, state(player));
    }

    private static void applyAttributes(ServerPlayer player, GooseState current) {
        boolean worn = current.wearing();
        int count = worn ? current.collected() : 0;
        double hp = worn && settings().health.get() ? current.healthPerModel() * count : 0;
        double luck = worn && current.awake() && settings().luck.get() ? current.luckPerModel() * count : 0;
        update(player.getAttribute(Attributes.MAX_HEALTH), HEALTH_ID, "Goose Doll collection health", hp);
        update(player.getAttribute(Attributes.LUCK), LUCK_ID, "Goose Doll awakening luck", luck);
    }

    private static void update(AttributeInstance attribute, UUID id, String name, double amount) {
        if (attribute == null) return;
        AttributeModifier old = attribute.getModifier(id);
        if (old != null) {
            if (old.getAmount() == amount) return;
            attribute.removeModifier(id);
        }
        if (amount > 0 && Double.isFinite(amount)) {
            attribute.addTransientModifier(new AttributeModifier(id, name, amount, AttributeModifier.Operation.ADDITION));
        }
    }

    private static void ensureWaterBreathing(ServerPlayer player) {
        MobEffectInstance current = player.getEffect(MobEffects.WATER_BREATHING);
        if (current == null || (current.getAmplifier() == 0 && current.endsWithin(120))) {
            player.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 220, 0, true, false, true));
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void attack(LivingAttackEvent event) {
        if (!event.getSource().is(DamageTypeTags.IS_FALL)) return;
        if (event.getEntity() instanceof ServerPlayer player && isWearingCached(player)) {
            event.setCanceled(true);
        }
    }

    private static ServerPlayer killer(Entity source) {
        if (source instanceof ServerPlayer player) return player;
        if (source instanceof Projectile projectile
                && projectile.getOwner() instanceof ServerPlayer player) return player;
        return null;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void kill(LivingDeathEvent event) {
        if (event.getEntity() instanceof Player || event.getEntity().level().isClientSide) return;
        ServerPlayer player = killer(event.getSource().getEntity());
        if (player == null || !isWearingCached(player)) return;
        var persisted = DollTitle.saved(player);
        long kills = persisted.getLong("rs_integration:goose_kills");
        if (kills < Long.MAX_VALUE) {
            long nextKills = kills + 1;
            persisted.putLong("rs_integration:goose_kills", nextKills);
            if (nextKills == 10000L) {
                Session s = SESSIONS.get(player);
                if (s != null) s.dirty = true;
                sync(player, false, true);
            }
        }
    }

    static double effectiveDropChance(double base, double cap, double halfSaturation, double luck) {
        double safeBase = Double.isFinite(base) ? Math.max(0.0, Math.min(1.0, base)) : 0.0;
        double safeCap = Double.isFinite(cap) ? Math.max(safeBase, Math.min(1.0, cap)) : safeBase;
        if (!Double.isFinite(luck) || luck <= 0.0 || safeCap <= safeBase) return safeBase;
        double k = Double.isFinite(halfSaturation) && halfSaturation > 0.0 ? halfSaturation : 20.0;
        return safeBase + (safeCap - safeBase) * (luck / (luck + k));
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void drops(LivingDropsEvent event) {
        if (event.getEntity() instanceof Player || event.getEntity().level().isClientSide
                || !active() || !settings().drops.get()) return;
        ServerPlayer player = killer(event.getSource().getEntity());
        if (player == null || !isWearingCached(player)) return;
        ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(event.getEntity().getType());
        if (id == null || !availableSnapshot.contains(id)) return;
        double luck = player.getAttributeValue(Attributes.LUCK);
        double chance = effectiveDropChance(settings().dropChance.get(), settings().maxDropChance.get(),
                settings().dropLuckHalfSaturation.get(), luck);
        if (player.getRandom().nextDouble() >= chance) return;
        ItemStack model = new ItemStack(RsiItems.MOB_MODEL_DOLL.get());
        MobModelDollData.setEntityId(model, id);
        if (!model.isEmpty()) {
            var pos = event.getEntity().position();
            event.getDrops().add(new ItemEntity(event.getEntity().level(),
                    pos.x, pos.y, pos.z, model));
        }
    }

    /** Curio tick refreshes water breathing and accumulates wearing duration with zero work for idle non-wearers. */
    public static void tick(ServerPlayer player, boolean scan, int elapsedWornTicks) {
        if (!active() || player instanceof FakePlayer) return;
        Session s = SESSIONS.get(player);
        if (s == null) return;
        boolean worn = s.state.wearing();
        if (scan) {
            worn = wearing(player);
            if (worn && elapsedWornTicks > 0 && s.lastWornTick != player.tickCount) {
                s.lastWornTick = player.tickCount;
                long prevStreak = s.progress.wornSinceFeedTicks();
                long prevTotal = s.progress.wornTicks();
                s.progress.wornTick(elapsedWornTicks);
                if ((prevStreak < WORN_24H_TICKS && s.progress.wornSinceFeedTicks() >= WORN_24H_TICKS)
                        || (prevTotal < WORN_100H_TICKS && s.progress.wornTicks() >= WORN_100H_TICKS)) {
                    s.dirty = true;
                }
            }
            if (s.progress.themePending()) deliverThemeGift(player, s.progress);
            if (s.dirty || worn != s.state.wearing()) {
                sync(player, false, worn);
            }
        }
        if (worn && player.tickCount % 20 == 0) {
            ensureWaterBreathing(player);
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void start(ServerAboutToStartEvent event) { refreshTypes(); }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void tagsUpdated(TagsUpdatedEvent event) {
        tagsLoaded = true;
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD) {
            refreshTypes();
        }
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void datapacks(OnDatapackSyncEvent event) {
        if (event.getPlayer() != null) return;
        refreshTypes();
        MinecraftServer server = event.getPlayerList().getServer();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) sync(player, true);
    }

    @SubscribeEvent
    public static void serverStopped(ServerStoppedEvent event) { clear(); }

    @SubscribeEvent
    public static void clone(PlayerEvent.Clone event) {
        if (event.getOriginal() instanceof ServerPlayer player) SESSIONS.remove(player);
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            SESSIONS.remove(player);
            SELECT_LIMITER.remove(player.getUUID());
            THEME_LIMITER.remove(player.getUUID());
            INTERACT_LIMITER.remove(player.getUUID());
            FEED_LIMITER.remove(player.getUUID());
            BOOK_REQUEST_LIMITER.remove(player.getUUID());
            update(player.getAttribute(Attributes.MAX_HEALTH), HEALTH_ID, "Goose Doll collection health", 0);
            update(player.getAttribute(Attributes.LUCK), LUCK_ID, "Goose Doll awakening luck", 0);
        }
    }
}
