package com.huanghuang.rsintegration.feature.autoeat;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatMode;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatPreferences;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources.Context;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatFoodBatch.Candidate;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatSyncPacket;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.mojang.logging.LogUtils;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.LazyOptional;
import net.minecraftforge.event.entity.living.LivingEntityUseItemEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;
import org.slf4j.Logger;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Predicate;

public final class AutoEatEngine {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** 每刻处理份数上限，避免存储操作和食物回调长时间占用服务端主线程。 */
    private static final int SAFE_MAX_PER_REQUEST = 16;

    private static final String NBT_KEY = "rsi:food_blacklist";
    private static final String EFFECT_NBT_KEY = "rsi:food_effect_blacklist";
    private static final ResourceLocation GNAWS_GIFT = new ResourceLocation("crockpot", "gnaws_gift");
    /** 与数据包解码上限保持一致，界面允许屏蔽注册表中的全部食物。 */
    public static final int MAX_BLACKLIST_SIZE = AutoEatBlacklistPolicy.MAX_SIZE;
    private static final Set<UUID> runningTasks = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Request> pendingTasks = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> stackRoundRobinOffsets =
            new ConcurrentHashMap<>();

    private record Request(AutoEatMode mode, List<ResourceLocation> selectedItems, int eaten) {
        private Request {
            mode = mode == null ? AutoEatMode.DIVERSITY : mode;
            selectedItems = boundedSelection(selectedItems);
        }
    }

    // SolCarrot 联动使用的方法句柄。
    private static MethodHandle foodList_get;
    private static MethodHandle foodList_hasEaten;
    private static MethodHandle foodList_addFood;
    private static MethodHandle solConfig_shouldCount;
    private static MethodHandle maxHealth_update;
    private static MethodHandle solApi_sync;

    // Diet 联动使用的方法句柄。
    private static MethodHandle lazyOptional_orElse;
    private static MethodHandle dietCapability_get;
    private static MethodHandle dietApi_getInstance;
    private static MethodHandle dietApi_getGroupsForStack;
    private static MethodHandle dietTracker_getValues;
    private static MethodHandle dietTracker_consume;
    private static MethodHandle dietTracker_sync;
    private static MethodHandle dietGroup_getName;

    static {
        initSolCarrot();
        initDiet();
    }

    private static void initSolCarrot() {
        if (!ModList.get().isLoaded("solcarrot")) return;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();

            Class<?> foodListCls = Class.forName("com.cazsius.solcarrot.tracking.FoodList");
            foodList_get = lookup.findStatic(foodListCls, "get",
                    MethodType.methodType(foodListCls, Player.class));
            foodList_hasEaten = lookup.findVirtual(foodListCls, "hasEaten",
                    MethodType.methodType(boolean.class, Item.class));
            foodList_addFood = lookup.findVirtual(foodListCls, "addFood",
                    MethodType.methodType(boolean.class, Item.class));

            Class<?> cfgCls = Class.forName("com.cazsius.solcarrot.SOLCarrotConfig");
            solConfig_shouldCount = lookup.findStatic(cfgCls, "shouldCount",
                    MethodType.methodType(boolean.class, Item.class));

            Class<?> mhCls = Class.forName("com.cazsius.solcarrot.tracking.MaxHealthHandler");
            maxHealth_update = lookup.findStatic(mhCls, "updateFoodHPModifier",
                    MethodType.methodType(boolean.class, Player.class));

            Class<?> apiCls = Class.forName("com.cazsius.solcarrot.api.SOLCarrotAPI");
            solApi_sync = lookup.findStatic(apiCls, "syncFoodList",
                    MethodType.methodType(void.class, Player.class));
        } catch (Throwable e) {
            foodList_get = null;
        }
    }

    private static void initDiet() {
        if (!ModList.get().isLoaded("diet")) return;
        try {
            MethodHandles.Lookup lookup = MethodHandles.publicLookup();

            lazyOptional_orElse = lookup.findVirtual(
                    LazyOptional.class, "orElse",
                    MethodType.methodType(Object.class, Object.class));

            Class<?> capCls = Class.forName("com.illusivesoulworks.diet.common.capability.DietCapability");
            dietCapability_get = lookup.findStatic(capCls, "get",
                    MethodType.methodType(LazyOptional.class, Player.class));

            Class<?> apiCls = Class.forName("com.illusivesoulworks.diet.api.DietApi");
            dietApi_getInstance = lookup.findStatic(apiCls, "getInstance",
                    MethodType.methodType(apiCls));
            dietApi_getGroupsForStack = lookup.findVirtual(apiCls, "getGroups",
                    MethodType.methodType(Set.class, Player.class,
                            ItemStack.class));

            Class<?> trackerCls = Class.forName("com.illusivesoulworks.diet.api.type.IDietTracker");
            dietTracker_getValues = lookup.findVirtual(trackerCls, "getValues",
                    MethodType.methodType(Map.class));
            dietTracker_consume = lookup.findVirtual(trackerCls, "consume",
                    MethodType.methodType(void.class, ItemStack.class));
            dietTracker_sync = lookup.findVirtual(trackerCls, "sync",
                    MethodType.methodType(void.class));

            Class<?> groupCls = Class.forName("com.illusivesoulworks.diet.api.type.IDietGroup");
            dietGroup_getName = lookup.findVirtual(groupCls, "getName",
                    MethodType.methodType(String.class));
        } catch (Throwable e) {
            dietCapability_get = null;
        }
    }

    private AutoEatEngine() {}

    private static int configuredRequestLimit() {
        return Math.max(1, Math.min(64, RSIntegrationConfig.AUTO_EAT_MAX_PER_BATCH.get()));
    }

    // 公共入口

    public static void execute(ServerPlayer player, AutoEatMode mode,
                               Collection<ResourceLocation> selectedItems) {
        if (!runningTasks.add(player.getUUID())) return;
        pendingTasks.put(player.getUUID(), new Request(mode, boundedSelection(selectedItems), 0));
    }

    public static void stop(ServerPlayer player) {
        pendingTasks.remove(player.getUUID());
        runningTasks.remove(player.getUUID());
    }

    /** 每个服务端刻为每名玩家处理至多一批。 */
    public static void tick(MinecraftServer server) {
        for (var entry : pendingTasks.entrySet()) {
            UUID playerId = entry.getKey();
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null || player.hasDisconnected()) {
                pendingTasks.remove(playerId);
                runningTasks.remove(playerId);
                continue;
            }
            Request request = entry.getValue();
            boolean again;
            Request current = request;
            try {
                int remaining = configuredRequestLimit() - request.eaten();
                int eaten = request.mode() == AutoEatMode.STACK && remaining > 0
                        ? executeInner(player, request.mode(), request.selectedItems(), Math.min(16, remaining)) : 0;
                if (request.mode() == AutoEatMode.STACK) {
                    Request updated = new Request(request.mode(), request.selectedItems(), request.eaten() + eaten);
                    if (pendingTasks.replace(playerId, request, updated)) current = updated;
                    again = eaten > 0 && updated.eaten() < configuredRequestLimit();
                } else {
                    executeInner(player, request.mode(), request.selectedItems(), 16);
                    again = false;
                }
            } catch (Throwable error) {
                RsiCore.LOGGER.error("[RSI-AutoEat] request failed for {}", playerId, error);
                again = false;
            }
            if (!again || !runningTasks.contains(playerId)) {
                pendingTasks.remove(playerId, current);
                runningTasks.remove(playerId);
            }
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        pendingTasks.remove(playerId);
        runningTasks.remove(playerId);
        stackRoundRobinOffsets.remove(playerId);
    }

    public static void sendFailure(ServerPlayer player, AutoEatMode mode, String translationKey) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new AutoEatSyncPacket(mode, 0, Component.translatable(translationKey)));
    }

    private static void failState(ServerPlayer player, AutoEatMode mode,
                                  String translationKey, String reason) {
        RsiCore.debug("[RSI-AutoEat] request rejected for {}: {}",
                player.getGameProfile().getName(), reason);
        sendFailure(player, mode, translationKey);
    }


    public static Set<ResourceLocation> getBlacklist(Player player) {
        return readResourceLocations(player.getPersistentData(), NBT_KEY);
    }

    public static Set<ResourceLocation> getEffectBlacklist(Player player) {
        return readResourceLocations(player.getPersistentData(), EFFECT_NBT_KEY);
    }

    private static Set<ResourceLocation> readResourceLocations(CompoundTag data, String key) {
        Set<ResourceLocation> set = new HashSet<>();
        ListTag list = data.getList(key, 8);
        for (int i = 0; i < list.size(); i++) {
            ResourceLocation rl = ResourceLocation.tryParse(list.getString(i));
            if (rl != null) set.add(rl);
        }
        return set;
    }

    public static void updateBlacklist(Player player,
                                        Set<ResourceLocation> added, Set<ResourceLocation> removed) {
        updateResourceLocations(player, NBT_KEY, getBlacklist(player), added, removed);
    }

    public static void updateEffectBlacklist(Player player,
                                              Set<ResourceLocation> added, Set<ResourceLocation> removed) {
        updateResourceLocations(player, EFFECT_NBT_KEY, getEffectBlacklist(player), added, removed);
    }

    /** 用客户端提交的完整快照替换黑名单，避免退出时增量包丢失导致显示与服务端不一致。 */
    public static void replaceBlacklists(Player player, Set<ResourceLocation> items,
                                         Set<ResourceLocation> effects) {
        replaceResourceLocations(player, NBT_KEY, items);
        replaceResourceLocations(player, EFFECT_NBT_KEY, effects);
    }

    private static void replaceResourceLocations(Player player, String key,
                                                  Set<ResourceLocation> values) {
        if (values == null || values.size() > AutoEatBlacklistPolicy.MAX_SIZE) return;
        ListTag list = new ListTag();
        for (ResourceLocation rl : values) {
            if (rl != null) list.add(StringTag.valueOf(rl.toString()));
        }
        player.getPersistentData().put(key, list);
    }

    private static void updateResourceLocations(Player player,
                                                String key, Set<ResourceLocation> current,
                                                Set<ResourceLocation> added, Set<ResourceLocation> removed) {
        Set<ResourceLocation> merged = AutoEatBlacklistPolicy.merge(current, added, removed);
        if (merged == null) return;
        ListTag list = new ListTag();
        for (ResourceLocation rl : merged) {
            list.add(StringTag.valueOf(rl.toString()));
        }
        player.getPersistentData().put(key, list);
    }


    public static boolean hasBlacklistedEffect(ItemStack stack, LivingEntity consumer,
                                               Set<ResourceLocation> effectBlacklist) {
        if (stack.isEmpty() || effectBlacklist.isEmpty()) return false;
        try {
            FoodProperties properties = stack.getFoodProperties(consumer);
            return FoodEffectBlacklist.matches(properties, effectBlacklist);
        } catch (RuntimeException | LinkageError error) {
            ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());
            RsiCore.debug("[RSI-AutoEat] Failed to inspect food effects for {}: {}",
                    itemId, error.toString());
            return false;
        }
    }

    /**
     * 两种自动吃模式共用同一份服务端食物黑名单。
     * 黑名单必须在提取前后都检查，避免模式切换或同步延迟时误吃已拉黑的食物。
     */
    private static boolean isFoodBlacklisted(ItemStack stack, Set<ResourceLocation> blacklist) {
        if (stack.isEmpty()) return true;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key == null || blacklist.contains(key);
    }

    // 请求执行

    private static int executeInner(ServerPlayer player, AutoEatMode mode,
                                    List<ResourceLocation> selectedItems, int batchLimit) {
        Optional<AutoEatStorage> resolved = AutoEatStorage.resolve(player);
        if (resolved.isEmpty()) {
            failState(player, mode, "rsi.autoeat.error.network_unavailable", "storage_unavailable");
            return 0;
        }
        AutoEatStorage storage = resolved.orElseThrow();

        // 检查启动进食所需的状态效果。
        String requiredEffect = RSIntegrationConfig.AUTO_EAT_REQUIRED_EFFECT.get();
        if (!requiredEffect.isEmpty()) {
            String[] parts = requiredEffect.split(":", 2);
            if (parts.length != 2) {
                RsiCore.LOGGER.warn("[RSI-AutoEat] requiredEffect '{}' is malformed — must be namespace:path. "
                        + "Auto-eat blocked until config is fixed.", requiredEffect);
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new AutoEatSyncPacket(mode, 0,
                                Component.translatable("rsi.autoeat.invalid_effect_config", requiredEffect)));
                return 0;
            }
            ResourceLocation rl = new ResourceLocation(parts[0], parts[1]);
            MobEffect effect = ForgeRegistries.MOB_EFFECTS.getValue(rl);
            if (effect == null || !player.hasEffect(effect)) {
                // 传递效果组件，让客户端按当前语言显示效果名称，而不是直接显示注册 ID。
                Component effectName = effect == null
                        ? Component.literal(requiredEffect)
                        : effect.getDisplayName();
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new AutoEatSyncPacket(mode, 0,
                                Component.translatable("rsi.autoeat.missing_effect", effectName)));
                return 0;
            }
        }

        return switch (mode) {
            case DIVERSITY -> { executeDiversity(player, storage); yield 0; }
            case STACK -> executeStack(player, storage, selectedItems, batchLimit);
            case DIET -> { executeDiet(player, storage); yield 0; }
        };
    }

    // 多样饮食

    private static boolean executeDiversity(ServerPlayer player, AutoEatStorage storage) {
        if (foodList_get == null) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIVERSITY, 0,
                            Component.translatable("rsi.autoeat.error.solcarrot_missing")));
            return false;
        }

        Object foodList;
        try {
            foodList = foodList_get.invoke(player);
        } catch (Throwable e) { return false; }
        if (foodList == null) return false;

        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        var batch = new AutoEatFoodBatch(storage, new Context(player, Set.of()), configuredCost());
        int eaten = eatDiversityBatch(player, batch,
                candidate -> eatNewFood(player, storage, batch, candidate, foodList, effectBlacklist),
                item -> runNutritionHook("SolCarrot addFood", () -> foodList_addFood.invoke(foodList, item)));

        if (eaten > 0) {
            runNutritionHook("SolCarrot update health", () -> maxHealth_update.invoke(player));
            runNutritionHook("SolCarrot sync", () -> solApi_sync.invoke(player));
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIVERSITY, eaten,
                            Component.translatable("rsi.autoeat.result.diversity", eaten)));
        } else if (batch.failure() == null) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIVERSITY, 0,
                            Component.translatable("rsi.autoeat.result.none")));
        }
        if (batch.failure() != null) sendFailure(player, AutoEatMode.DIVERSITY, batch.failure());
        // 每次点击只处理一批，网络仍有符合条件的食物也不续跑。
        return false;
    }

    static int eatDiversityBatch(ServerPlayer player, AutoEatFoodBatch batch,
                                 Function<Candidate, ItemStack> eatIfEligible, Predicate<Item> recordFood) {
        int eaten = 0;
        for (Candidate candidate : batch.candidates()) {
            if (!runningTasks.contains(player.getUUID()) || eaten >= SAFE_MAX_PER_REQUEST) break;
            ItemStack eatenFood = eatIfEligible.apply(candidate);
            if (batch.failure() != null) break;
            if (eatenFood.isEmpty()) continue;
            eaten++;
            // 食物已经结算；记录失败时保留本份计数，停止选择后续食物。
            if (!recordFood.test(eatenFood.getItem())) break;
        }
        return eaten;
    }

    private static ItemStack eatNewFood(ServerPlayer player, AutoEatStorage storage, AutoEatFoodBatch batch,
                                        Candidate candidate, Object foodList, Set<ResourceLocation> effectBlacklist) {
        ItemStack stack = candidate.template;
        Item item = stack.getItem();
        if (stack.isEmpty() || !item.isEdible()) return ItemStack.EMPTY;
        try {
            if (!(boolean) solConfig_shouldCount.invoke(item)
                    || (boolean) foodList_hasEaten.invoke(foodList, item)) return ItemStack.EMPTY;
        } catch (Throwable e) { return ItemStack.EMPTY; }

        if (isFoodBlacklisted(stack, getBlacklist(player))
                || hasBlacklistedEffect(stack, player, effectBlacklist)) return ItemStack.EMPTY;
        ItemStack taken = batch.take(candidate, food -> !isFoodBlacklisted(food, getBlacklist(player))
                && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
        return taken.isEmpty() ? ItemStack.EMPTY : finishServing(storage, player, taken);
    }

    // 进食费用

    private static ItemStack configuredCost() {
        int count = RSIntegrationConfig.AUTO_EAT_COST_PER_ITEM.get();
        if (count <= 0) return ItemStack.EMPTY;
        ResourceLocation id = ResourceLocation.tryParse(RSIntegrationConfig.AUTO_EAT_COST_ITEM.get());
        Item item = id == null ? null : ForgeRegistries.ITEMS.getValue(id);
        return item == null ? ItemStack.EMPTY : new ItemStack(item, count);
    }

    // 堆叠暴食

    private static int executeStack(ServerPlayer player, AutoEatStorage storage,
                                    List<ResourceLocation> selectedItems, int maxPerBatch) {
        if (selectedItems.isEmpty()) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.STACK, 0,
                            Component.translatable("rsi.autoeat.no_item_selected")));
            return 0;
        }

        LinkedHashMap<ResourceLocation, List<Candidate>> candidates = new LinkedHashMap<>();
        Set<Item> wanted = new HashSet<>();
        for (ResourceLocation selectedItem : selectedItems) {
            Item targetItem = ForgeRegistries.ITEMS.getValue(selectedItem);
            if (!ForgeRegistries.ITEMS.containsKey(selectedItem)
                    || targetItem == null || !targetItem.isEdible()) {
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new AutoEatSyncPacket(AutoEatMode.STACK, 0,
                                Component.translatable("rsi.autoeat.not_edible", selectedItem.toString())));
                return 0;
            }
            wanted.add(targetItem);
            candidates.put(selectedItem, new ArrayList<>());
        }

        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        boolean effectBlocked = false;
        var batch = new AutoEatFoodBatch(storage, new Context(player, wanted), configuredCost());
        for (Candidate candidate : batch.candidates()) {
            ItemStack stored = candidate.template;
            if (stored.isEmpty()) continue;
            ResourceLocation key = ForgeRegistries.ITEMS.getKey(stored.getItem());
            List<Candidate> itemCandidates = candidates.get(key);
            if (itemCandidates == null) continue;
            if (hasBlacklistedEffect(stored, player, effectBlacklist)) {
                effectBlocked = true;
                continue;
            }
            itemCandidates.add(candidate);
        }
        if (candidates.values().stream().allMatch(List::isEmpty)) {
            sendFailure(player, AutoEatMode.STACK,
                    effectBlocked ? "rsi.autoeat.effect_blacklisted" : "rsi.autoeat.result.none");
            return 0;
        }

        Object dietTracker = findOptionalDietTracker(player);

        MobEffect gnawsGift = ForgeRegistries.MOB_EFFECTS.getValue(GNAWS_GIFT);

        int eaten = 0;
        boolean hungerBlocked = false;
        List<List<Candidate>> candidateGroups = new ArrayList<>(candidates.values());
        int startIndex = Math.floorMod(
                stackRoundRobinOffsets.getOrDefault(player.getUUID(), 0), candidateGroups.size());

        outer:
        while (eaten < maxPerBatch && runningTasks.contains(player.getUUID())) {
            boolean ateThisPass = false;
            for (int step = 0; step < candidateGroups.size(); step++) {
                if (eaten >= maxPerBatch || !runningTasks.contains(player.getUUID())) break outer;
                int groupIndex = (startIndex + step) % candidateGroups.size();
                List<Candidate> itemCandidates = candidateGroups.get(groupIndex);

                ItemStack taken = ItemStack.EMPTY;
                for (Candidate candidate : itemCandidates) {
                    if (!canStackEat(player, candidate.template, gnawsGift)) {
                        hungerBlocked = true;
                        continue;
                    }
                    taken = batch.take(candidate, food -> canStackEat(player, food, gnawsGift)
                            && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
                    if (batch.failure() != null) break outer;
                    if (!taken.isEmpty()) break;
                }
                if (taken.isEmpty()) continue;
                ItemStack beforeEat = finishServing(storage, player, taken);
                eaten++;
                ateThisPass = true;
                stackRoundRobinOffsets.put(player.getUUID(),
                        (groupIndex + 1) % candidateGroups.size());
                recordOptionalSolFood(player, beforeEat.getItem());
                if (dietTracker != null) {
                    runNutritionHook("Diet consume", () -> dietTracker_consume.invoke(dietTracker, beforeEat));
                }
            }
            if (!ateThisPass) break;
            startIndex = stackRoundRobinOffsets.getOrDefault(player.getUUID(), 0);
        }

        if (dietTracker != null) syncDiet(dietTracker);

        if (eaten > 0) {
            Component result = selectedItems.size() == 1
                    ? Component.translatable("rsi.autoeat.result.stack", eaten,
                    ForgeRegistries.ITEMS.getValue(selectedItems.get(0)).getDescription())
                    : Component.translatable("rsi.autoeat.result.stack_multi", eaten);
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.STACK, eaten, result));
        } else if (batch.failure() == null) {
            sendFailure(player, AutoEatMode.STACK,
                    hungerBlocked ? "rsi.autoeat.full" : "rsi.autoeat.result.none");
        }
        if (batch.failure() != null) {
            sendFailure(player, AutoEatMode.STACK, batch.failure());
            return 0; // 即使这一批吃成了几份，失败后也不再续跑。
        }
        return eaten;
    }

    private static boolean canStackEat(ServerPlayer player, ItemStack food, MobEffect gnawsGift) {
        FoodProperties properties = food.getFoodProperties(player);
        return player.canEat(AutoEatHungerPolicy.canIgnoreFullHunger(
                properties != null && properties.canAlwaysEat(), gnawsGift != null && player.hasEffect(gnawsGift)));
    }

    private static List<ResourceLocation> boundedSelection(Collection<ResourceLocation> selectedItems) {
        if (selectedItems == null || selectedItems.isEmpty()) return List.of();
        LinkedHashSet<ResourceLocation> unique = new LinkedHashSet<>();
        for (ResourceLocation selectedItem : selectedItems) {
            if (selectedItem != null) unique.add(selectedItem);
            if (unique.size() >= AutoEatPreferences.MAX_SELECTED_ITEMS) break;
        }
        return List.copyOf(unique);
    }

    // 膳食均衡

    private static boolean executeDiet(ServerPlayer player, AutoEatStorage storage) {
        if (dietCapability_get == null) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIET, 0,
                            Component.translatable("rsi.autoeat.error.diet_missing")));
            return false;
        }

        Object tracker;
        Object dietApi;
        Map<String, Float> values;
        try {
            Object lazyOpt = dietCapability_get.invoke(player);
            tracker = lazyOptional_orElse.invoke(lazyOpt, (Object) null);
            if (tracker == null) {
                NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                        new AutoEatSyncPacket(AutoEatMode.DIET, 0,
                                Component.translatable("rsi.autoeat.error.diet_tracker_missing")));
                return false;
            }

            dietApi = dietApi_getInstance.invoke();

            @SuppressWarnings("unchecked")
            Map<String, Float> raw = (Map<String, Float>) dietTracker_getValues.invoke(tracker);
            values = new HashMap<>(raw);
        } catch (Throwable e) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIET, 0,
                            Component.literal("§cDiet API error: " + e.getMessage())));
            return false;
        }
        if (values.isEmpty()) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIET, 0,
                            Component.translatable("rsi.autoeat.error.diet_no_groups")));
            return false;
        }

        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        int maxPerBatch = 16;
        int eaten = 0;

        var batch = new AutoEatFoodBatch(storage, new Context(player, Set.of()), configuredCost());
        Collection<Candidate> candidates = batch.candidates();

        while (eaten < maxPerBatch && runningTasks.contains(player.getUUID())) {
            // 不复用模式切换前的快照，确保本轮每次选食物都遵守最新黑名单。
            Set<ResourceLocation> blacklist = getBlacklist(player);
            String lowestGroup = null;
            float lowestValue = Float.MAX_VALUE;
            for (Map.Entry<String, Float> entry : values.entrySet()) {
                if (entry.getValue() < lowestValue) {
                    lowestValue = entry.getValue();
                    lowestGroup = entry.getKey();
                }
            }
            if (lowestGroup == null || lowestValue >= 1.0f) break;

            ItemStack taken = ItemStack.EMPTY;
            var remaining = candidates.iterator();
            while (remaining.hasNext()) {
                Candidate candidate = remaining.next();
                ItemStack stack = candidate.template;
                if (!stack.getItem().isEdible()) continue;
                if (isFoodBlacklisted(stack, blacklist)) continue;
                if (hasBlacklistedEffect(stack, player, effectBlacklist)) continue;

                boolean inGroup = false;
                try {
                    @SuppressWarnings("unchecked")
                    Set<Object> itemGroups = (Set<Object>) dietApi_getGroupsForStack.invoke(
                            dietApi, player, stack);
                    if (itemGroups != null) {
                        for (Object g : itemGroups) {
                            if (lowestGroup.equals(dietGroup_getName.invoke(g))) {
                                inGroup = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable e) { continue; }
                if (!inGroup) continue;
                taken = batch.take(candidate, food -> !isFoodBlacklisted(food, getBlacklist(player))
                        && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
                if (batch.failure() != null || !taken.isEmpty()) break;
                remaining.remove();
            }
            if (batch.failure() != null) break;
            if (taken.isEmpty()) {
                values.put(lowestGroup, 1.0f);
                continue;
            }

            ItemStack beforeEat = finishServing(storage, player, taken);
            eaten++;
            recordOptionalSolFood(player, beforeEat.getItem());

            // 营养值更新失败后不能继续选食，但已经吃下的份数仍需反馈给玩家。
            if (!runNutritionHook("Diet consume and refresh", () -> {
                dietTracker_consume.invoke(tracker, beforeEat);
                @SuppressWarnings("unchecked")
                Map<String, Float> fresh = (Map<String, Float>) dietTracker_getValues.invoke(tracker);
                values.putAll(fresh);
            })) break;
        }

        syncDiet(tracker);

        if (eaten > 0) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIET, eaten,
                            Component.translatable("rsi.autoeat.result.diet", eaten)));
        } else if (batch.failure() == null) {
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                    new AutoEatSyncPacket(AutoEatMode.DIET, 0,
                            Component.translatable("rsi.autoeat.result.none")));
        }
        if (batch.failure() != null) sendFailure(player, AutoEatMode.DIET, batch.failure());
        // 膳食均衡每次点击也只处理一批。
        return false;
    }

    private static Object findOptionalDietTracker(ServerPlayer player) {
        if (dietCapability_get == null) return null;
        try {
            Object lazyOpt = dietCapability_get.invoke(player);
            return lazyOptional_orElse.invoke(lazyOpt, (Object) null);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable error) {
            LOGGER.debug("[RSI-AutoEat] Diet tracker unavailable", error);
            return null;
        }
    }

    private static void recordOptionalSolFood(ServerPlayer player, Item item) {
        if (foodList_get == null) return;
        runNutritionHook("SolCarrot addFood", () -> {
            Object foodList = foodList_get.invoke(player);
            if (foodList != null) foodList_addFood.invoke(foodList, item);
        });
    }

    private static void syncDiet(Object tracker) {
        runNutritionHook("Diet sync", () -> dietTracker_sync.invoke(tracker));
    }

    @FunctionalInterface
    interface NutritionHook {
        void run() throws Throwable;
    }

    static boolean runNutritionHook(String description, NutritionHook operation) {
        try {
            operation.run();
            return true;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable error) {
            LOGGER.debug("[RSI-AutoEat] {} failed", description, error);
            return false;
        }
    }

    private static ItemStack finishServing(AutoEatStorage storage, ServerPlayer player, ItemStack food) {
        ItemStack beforeEat = food.copy();
        ItemStack remainder = food.finishUsingItem(player.level(), player);
        storage.returnStack(player, fireEatEvent(player, beforeEat.copy(), remainder));
        return beforeEat;
    }

    private static ItemStack fireEatEvent(ServerPlayer player, ItemStack eaten, ItemStack remainder) {
        LivingEntityUseItemEvent.Finish ev = new LivingEntityUseItemEvent.Finish(player, eaten, 0, remainder);
        MinecraftForge.EVENT_BUS.post(ev);
        ItemStack result = ev.getResultStack();
        return result != null ? result : remainder;
    }
}
