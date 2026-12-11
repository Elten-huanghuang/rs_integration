package com.huanghuang.rsintegration.feature.autoeat;

import com.huanghuang.rsintegration.api.RSIAutoEatFoodSources.Context;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.autoeat.AutoEatFoodBatch.Candidate;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatMode;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatPreferences;
import com.huanghuang.rsintegration.feature.autoeat.model.AutoEatSyncPacket;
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
    private static final int SAFE_MAX_PER_REQUEST = 16;
    private static final String NBT_KEY = "rsi:food_blacklist";
    private static final String EFFECT_NBT_KEY = "rsi:food_effect_blacklist";
    private static final ResourceLocation GNAWS_GIFT = ResourceLocation.fromNamespaceAndPath("crockpot", "gnaws_gift");
    public static final int MAX_BLACKLIST_SIZE = AutoEatBlacklistPolicy.MAX_SIZE;

    private static final Set<UUID> runningTasks = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Request> pendingTasks = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> stackRoundRobinOffsets = new ConcurrentHashMap<>();

    private record Request(AutoEatMode mode, List<ResourceLocation> selectedItems, int eaten) {
        private Request {
            mode = mode == null ? AutoEatMode.DIVERSITY : mode;
            selectedItems = boundedSelection(selectedItems);
        }
    }

    private static MethodHandle foodList_get, foodList_hasEaten, foodList_addFood, solConfig_shouldCount, maxHealth_update, solApi_sync;
    private static MethodHandle lazyOptional_orElse, dietCapability_get, dietApi_getInstance, dietApi_getGroupsForStack,
            dietTracker_getValues, dietTracker_consume, dietTracker_sync, dietGroup_getName;

    static { initSolCarrot(); initDiet(); }
    private AutoEatEngine() {}

    private static void initSolCarrot() {
        if (!ModList.get().isLoaded("solcarrot")) return;
        try {
            var l = MethodHandles.publicLookup();
            Class<?> fl = Class.forName("com.cazsius.solcarrot.tracking.FoodList");
            foodList_get = l.findStatic(fl, "get", MethodType.methodType(fl, Player.class));
            foodList_hasEaten = l.findVirtual(fl, "hasEaten", MethodType.methodType(boolean.class, Item.class));
            foodList_addFood = l.findVirtual(fl, "addFood", MethodType.methodType(boolean.class, Item.class));
            solConfig_shouldCount = l.findStatic(Class.forName("com.cazsius.solcarrot.SOLCarrotConfig"), "shouldCount", MethodType.methodType(boolean.class, Item.class));
            maxHealth_update = l.findStatic(Class.forName("com.cazsius.solcarrot.tracking.MaxHealthHandler"), "updateFoodHPModifier", MethodType.methodType(boolean.class, Player.class));
            solApi_sync = l.findStatic(Class.forName("com.cazsius.solcarrot.api.SOLCarrotAPI"), "syncFoodList", MethodType.methodType(void.class, Player.class));
        } catch (Throwable e) { foodList_get = null; }
    }

    private static void initDiet() {
        if (!ModList.get().isLoaded("diet")) return;
        try {
            var l = MethodHandles.publicLookup();
            lazyOptional_orElse = l.findVirtual(LazyOptional.class, "orElse", MethodType.methodType(Object.class, Object.class));
            dietCapability_get = l.findStatic(Class.forName("com.illusivesoulworks.diet.common.capability.DietCapability"), "get", MethodType.methodType(LazyOptional.class, Player.class));
            Class<?> api = Class.forName("com.illusivesoulworks.diet.api.DietApi");
            dietApi_getInstance = l.findStatic(api, "getInstance", MethodType.methodType(api));
            dietApi_getGroupsForStack = l.findVirtual(api, "getGroups", MethodType.methodType(Set.class, Player.class, ItemStack.class));
            Class<?> trk = Class.forName("com.illusivesoulworks.diet.api.type.IDietTracker");
            dietTracker_getValues = l.findVirtual(trk, "getValues", MethodType.methodType(Map.class));
            dietTracker_consume = l.findVirtual(trk, "consume", MethodType.methodType(void.class, ItemStack.class));
            dietTracker_sync = l.findVirtual(trk, "sync", MethodType.methodType(void.class));
            dietGroup_getName = l.findVirtual(Class.forName("com.illusivesoulworks.diet.api.type.IDietGroup"), "getName", MethodType.methodType(String.class));
        } catch (Throwable e) { dietCapability_get = null; }
    }

    private static int configuredRequestLimit() {
        return Math.max(1, Math.min(64, RSIntegrationConfig.AUTO_EAT_MAX_PER_BATCH.get()));
    }

    private static void sendSync(ServerPlayer player, AutoEatMode mode, int eaten, Component message) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new AutoEatSyncPacket(mode, eaten, message));
    }

    public static void execute(ServerPlayer player, AutoEatMode mode, Collection<ResourceLocation> selectedItems) {
        if (!runningTasks.add(player.getUUID())) return;
        pendingTasks.put(player.getUUID(), new Request(mode, boundedSelection(selectedItems), 0));
    }

    public static void stop(ServerPlayer player) {
        pendingTasks.remove(player.getUUID());
        runningTasks.remove(player.getUUID());
    }

    public static void tick(MinecraftServer server) {
        for (var entry : pendingTasks.entrySet()) {
            UUID pid = entry.getKey();
            ServerPlayer player = server.getPlayerList().getPlayer(pid);
            if (player == null || player.hasDisconnected()) { pendingTasks.remove(pid); runningTasks.remove(pid); continue; }
            Request req = entry.getValue(), cur = req;
            boolean again;
            try {
                int limit = configuredRequestLimit(), rem = limit - req.eaten();
                if (req.mode() == AutoEatMode.STACK) {
                    int eaten = rem > 0 ? executeInner(player, req.mode(), req.selectedItems(), Math.min(SAFE_MAX_PER_REQUEST, rem)) : 0;
                    Request updated = new Request(req.mode(), req.selectedItems(), req.eaten() + eaten);
                    if (pendingTasks.replace(pid, req, updated)) cur = updated;
                    again = eaten > 0 && updated.eaten() < limit;
                } else {
                    executeInner(player, req.mode(), req.selectedItems(), SAFE_MAX_PER_REQUEST);
                    again = false;
                }
            } catch (Throwable error) {
                RsiCore.LOGGER.error("[RSI-AutoEat] request failed for {}", pid, error);
                again = false;
            }
            if (!again || !runningTasks.contains(pid)) { pendingTasks.remove(pid, cur); runningTasks.remove(pid); }
        }
    }

    public static void onPlayerLogout(UUID playerId) {
        pendingTasks.remove(playerId);
        runningTasks.remove(playerId);
        stackRoundRobinOffsets.remove(playerId);
    }

    public static void sendFailure(ServerPlayer player, AutoEatMode mode, String translationKey) {
        sendSync(player, mode, 0, Component.translatable(translationKey));
    }

    private static void failState(ServerPlayer player, AutoEatMode mode, String key, String reason) {
        RsiCore.debug("[RSI-AutoEat] request rejected for {}: {}", player.getGameProfile().getName(), reason);
        sendFailure(player, mode, key);
    }

    public static Set<ResourceLocation> getBlacklist(Player player) { return readResourceLocations(player.getPersistentData(), NBT_KEY); }
    public static Set<ResourceLocation> getEffectBlacklist(Player player) { return readResourceLocations(player.getPersistentData(), EFFECT_NBT_KEY); }

    private static Set<ResourceLocation> readResourceLocations(CompoundTag data, String key) {
        Set<ResourceLocation> set = new HashSet<>();
        ListTag list = data.getList(key, 8);
        for (int i = 0; i < list.size(); i++) {
            ResourceLocation rl = ResourceLocation.tryParse(list.getString(i));
            if (rl != null) set.add(rl);
        }
        return set;
    }

    public static void updateBlacklist(Player p, Set<ResourceLocation> add, Set<ResourceLocation> rem) {
        updateResourceLocations(p, NBT_KEY, getBlacklist(p), add, rem);
    }

    public static void updateEffectBlacklist(Player p, Set<ResourceLocation> add, Set<ResourceLocation> rem) {
        updateResourceLocations(p, EFFECT_NBT_KEY, getEffectBlacklist(p), add, rem);
    }

    public static void replaceBlacklists(Player player, Set<ResourceLocation> items, Set<ResourceLocation> effects) {
        if (items != null && items.size() <= AutoEatBlacklistPolicy.MAX_SIZE) writeResourceLocations(player, NBT_KEY, items);
        if (effects != null && effects.size() <= AutoEatBlacklistPolicy.MAX_SIZE) writeResourceLocations(player, EFFECT_NBT_KEY, effects);
    }

    private static void updateResourceLocations(Player p, String key, Set<ResourceLocation> cur, Set<ResourceLocation> add, Set<ResourceLocation> rem) {
        Set<ResourceLocation> merged = AutoEatBlacklistPolicy.merge(cur, add, rem);
        if (merged != null) writeResourceLocations(p, key, merged);
    }

    private static void writeResourceLocations(Player player, String key, Set<ResourceLocation> values) {
        ListTag list = new ListTag();
        for (ResourceLocation rl : values) if (rl != null) list.add(StringTag.valueOf(rl.toString()));
        player.getPersistentData().put(key, list);
    }

    public static boolean hasBlacklistedEffect(ItemStack stack, LivingEntity consumer, Set<ResourceLocation> effectBlacklist) {
        if (stack.isEmpty() || effectBlacklist.isEmpty()) return false;
        try { return FoodEffectBlacklist.matches(stack.getFoodProperties(consumer), effectBlacklist); }
        catch (RuntimeException | LinkageError e) {
            RsiCore.debug("[RSI-AutoEat] Failed to inspect food effects for {}: {}", ForgeRegistries.ITEMS.getKey(stack.getItem()), e.toString());
            return false;
        }
    }

    private static boolean isFoodBlacklisted(ItemStack stack, Set<ResourceLocation> blacklist) {
        if (stack.isEmpty()) return true;
        ResourceLocation key = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return key == null || blacklist.contains(key);
    }

    private static int executeInner(ServerPlayer player, AutoEatMode mode, List<ResourceLocation> selectedItems, int batchLimit) {
        AutoEatStorage storage = AutoEatStorage.resolve(player).orElse(null);
        if (storage == null) { failState(player, mode, "rsi.autoeat.error.network_unavailable", "storage_unavailable"); return 0; }
        String reqEffect = RSIntegrationConfig.AUTO_EAT_REQUIRED_EFFECT.get();
        if (!reqEffect.isEmpty()) {
            String[] parts = reqEffect.split(":", 2);
            if (parts.length != 2) {
                RsiCore.LOGGER.warn("[RSI-AutoEat] requiredEffect '{}' is malformed — must be namespace:path. Auto-eat blocked until config is fixed.", reqEffect);
                sendSync(player, mode, 0, Component.translatable("rsi.autoeat.invalid_effect_config", reqEffect));
                return 0;
            }
            MobEffect eff = ForgeRegistries.MOB_EFFECTS.getValue(ResourceLocation.fromNamespaceAndPath(parts[0], parts[1]));
            if (eff == null || !player.hasEffect(eff)) {
                sendSync(player, mode, 0, Component.translatable("rsi.autoeat.missing_effect", eff == null ? Component.literal(reqEffect) : eff.getDisplayName()));
                return 0;
            }
        }
        return switch (mode) {
            case DIVERSITY -> { executeDiversity(player, storage); yield 0; }
            case STACK -> executeStack(player, storage, selectedItems, batchLimit);
            case DIET -> { executeDiet(player, storage); yield 0; }
        };
    }

    private static boolean executeDiversity(ServerPlayer player, AutoEatStorage storage) {
        if (foodList_get == null) { sendFailure(player, AutoEatMode.DIVERSITY, "rsi.autoeat.error.solcarrot_missing"); return false; }
        Object foodList;
        try { foodList = foodList_get.invoke(player); } catch (Throwable e) { return false; }
        if (foodList == null) return false;
        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        var batch = new AutoEatFoodBatch(storage, new Context(player, Set.of()), configuredCost());
        int eaten = eatDiversityBatch(player, batch,
                c -> eatNewFood(player, storage, batch, c, foodList, effectBlacklist),
                item -> runNutritionHook("SolCarrot addFood", () -> foodList_addFood.invoke(foodList, item)));
        if (eaten > 0) {
            runNutritionHook("SolCarrot update health", () -> maxHealth_update.invoke(player));
            runNutritionHook("SolCarrot sync", () -> solApi_sync.invoke(player));
            sendSync(player, AutoEatMode.DIVERSITY, eaten, Component.translatable("rsi.autoeat.result.diversity", eaten));
        } else if (batch.failure() == null) sendFailure(player, AutoEatMode.DIVERSITY, "rsi.autoeat.result.none");
        if (batch.failure() != null) sendFailure(player, AutoEatMode.DIVERSITY, batch.failure());
        return false;
    }

    static int eatDiversityBatch(ServerPlayer player, AutoEatFoodBatch batch,
                                 Function<Candidate, ItemStack> eatIfEligible, Predicate<Item> recordFood) {
        int eaten = 0;
        for (Candidate c : batch.candidates()) {
            if (!runningTasks.contains(player.getUUID()) || eaten >= SAFE_MAX_PER_REQUEST) break;
            ItemStack food = eatIfEligible.apply(c);
            if (batch.failure() != null) break;
            if (food.isEmpty()) continue;
            eaten++;
            if (!recordFood.test(food.getItem())) break;
        }
        return eaten;
    }

    private static ItemStack eatNewFood(ServerPlayer player, AutoEatStorage storage, AutoEatFoodBatch batch,
                                        Candidate c, Object foodList, Set<ResourceLocation> effectBlacklist) {
        ItemStack stack = c.template;
        Item item = stack.getItem();
        if (stack.isEmpty() || !item.isEdible()) return ItemStack.EMPTY;
        try {
            if (!(boolean) solConfig_shouldCount.invoke(item) || (boolean) foodList_hasEaten.invoke(foodList, item)) return ItemStack.EMPTY;
        } catch (Throwable e) { return ItemStack.EMPTY; }
        if (isFoodBlacklisted(stack, getBlacklist(player)) || hasBlacklistedEffect(stack, player, effectBlacklist)) return ItemStack.EMPTY;
        ItemStack taken = batch.take(c, food -> !isFoodBlacklisted(food, getBlacklist(player)) && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
        return taken.isEmpty() ? ItemStack.EMPTY : finishServing(storage, player, taken);
    }

    private static ItemStack configuredCost() {
        int count = RSIntegrationConfig.AUTO_EAT_COST_PER_ITEM.get();
        if (count <= 0) return ItemStack.EMPTY;
        ResourceLocation id = ResourceLocation.tryParse(RSIntegrationConfig.AUTO_EAT_COST_ITEM.get());
        Item item = id == null ? null : ForgeRegistries.ITEMS.getValue(id);
        return item == null ? ItemStack.EMPTY : new ItemStack(item, count);
    }

    private static int executeStack(ServerPlayer player, AutoEatStorage storage, List<ResourceLocation> selectedItems, int maxPerBatch) {
        if (selectedItems.isEmpty()) { sendFailure(player, AutoEatMode.STACK, "rsi.autoeat.no_item_selected"); return 0; }
        LinkedHashMap<ResourceLocation, List<Candidate>> candidates = new LinkedHashMap<>();
        Set<Item> wanted = new HashSet<>();
        for (ResourceLocation sel : selectedItems) {
            Item item = ForgeRegistries.ITEMS.getValue(sel);
            if (!ForgeRegistries.ITEMS.containsKey(sel) || item == null || !item.isEdible()) {
                sendSync(player, AutoEatMode.STACK, 0, Component.translatable("rsi.autoeat.not_edible", sel.toString()));
                return 0;
            }
            wanted.add(item);
            candidates.put(sel, new ArrayList<>());
        }
        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        boolean effectBlocked = false, anyCandidate = false;
        var batch = new AutoEatFoodBatch(storage, new Context(player, wanted), configuredCost());
        for (Candidate c : batch.candidates()) {
            if (c.template.isEmpty()) continue;
            List<Candidate> group = candidates.get(ForgeRegistries.ITEMS.getKey(c.template.getItem()));
            if (group == null) continue;
            if (hasBlacklistedEffect(c.template, player, effectBlacklist)) { effectBlocked = true; continue; }
            group.add(c);
            anyCandidate = true;
        }
        if (!anyCandidate) {
            sendFailure(player, AutoEatMode.STACK, effectBlocked ? "rsi.autoeat.effect_blacklisted" : "rsi.autoeat.result.none");
            return 0;
        }

        Object dietTracker = findOptionalDietTracker(player);
        MobEffect gnawsGift = ForgeRegistries.MOB_EFFECTS.getValue(GNAWS_GIFT);
        List<List<Candidate>> groups = new ArrayList<>(candidates.values());
        int eaten = 0, start = Math.floorMod(stackRoundRobinOffsets.getOrDefault(player.getUUID(), 0), groups.size());
        boolean hungerBlocked = false;

        outer:
        while (eaten < maxPerBatch && runningTasks.contains(player.getUUID())) {
            boolean atePass = false;
            for (int step = 0; step < groups.size(); step++) {
                if (eaten >= maxPerBatch || !runningTasks.contains(player.getUUID())) break outer;
                int idx = (start + step) % groups.size();
                ItemStack taken = ItemStack.EMPTY;
                for (Candidate c : groups.get(idx)) {
                    if (!canStackEat(player, c.template, gnawsGift)) { hungerBlocked = true; continue; }
                    taken = batch.take(c, food -> canStackEat(player, food, gnawsGift) && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
                    if (batch.failure() != null) break outer;
                    if (!taken.isEmpty()) break;
                }
                if (taken.isEmpty()) continue;
                ItemStack before = finishServing(storage, player, taken);
                eaten++; atePass = true;
                stackRoundRobinOffsets.put(player.getUUID(), (idx + 1) % groups.size());
                recordOptionalSolFood(player, before.getItem());
                if (dietTracker != null) runNutritionHook("Diet consume", () -> dietTracker_consume.invoke(dietTracker, before));
            }
            if (!atePass) break;
            start = stackRoundRobinOffsets.getOrDefault(player.getUUID(), 0);
        }

        if (dietTracker != null) syncDiet(dietTracker);
        if (eaten > 0) {
            Component msg = selectedItems.size() == 1
                    ? Component.translatable("rsi.autoeat.result.stack", eaten, ForgeRegistries.ITEMS.getValue(selectedItems.get(0)).getDescription())
                    : Component.translatable("rsi.autoeat.result.stack_multi", eaten);
            sendSync(player, AutoEatMode.STACK, eaten, msg);
        } else if (batch.failure() == null) sendFailure(player, AutoEatMode.STACK, hungerBlocked ? "rsi.autoeat.full" : "rsi.autoeat.result.none");
        if (batch.failure() != null) { sendFailure(player, AutoEatMode.STACK, batch.failure()); return 0; }
        return eaten;
    }

    private static boolean canStackEat(ServerPlayer player, ItemStack food, MobEffect gnawsGift) {
        FoodProperties props = food.getFoodProperties(player);
        return player.canEat(AutoEatHungerPolicy.canIgnoreFullHunger(
                props != null && props.canAlwaysEat(), gnawsGift != null && player.hasEffect(gnawsGift)));
    }

    private static List<ResourceLocation> boundedSelection(Collection<ResourceLocation> selectedItems) {
        if (selectedItems == null || selectedItems.isEmpty()) return List.of();
        LinkedHashSet<ResourceLocation> unique = new LinkedHashSet<>();
        for (ResourceLocation item : selectedItems) {
            if (item != null) unique.add(item);
            if (unique.size() >= AutoEatPreferences.MAX_SELECTED_ITEMS) break;
        }
        return List.copyOf(unique);
    }

    private static boolean executeDiet(ServerPlayer player, AutoEatStorage storage) {
        if (dietCapability_get == null) { sendFailure(player, AutoEatMode.DIET, "rsi.autoeat.error.diet_missing"); return false; }
        Object tracker, dietApi;
        Map<String, Float> values;
        try {
            tracker = lazyOptional_orElse.invoke(dietCapability_get.invoke(player), (Object) null);
            if (tracker == null) { sendFailure(player, AutoEatMode.DIET, "rsi.autoeat.error.diet_tracker_missing"); return false; }
            dietApi = dietApi_getInstance.invoke();
            @SuppressWarnings("unchecked") Map<String, Float> raw = (Map<String, Float>) dietTracker_getValues.invoke(tracker);
            values = new HashMap<>(raw);
        } catch (Throwable e) {
            sendSync(player, AutoEatMode.DIET, 0, Component.literal("§cDiet API error: " + e.getMessage()));
            return false;
        }
        if (values.isEmpty()) { sendFailure(player, AutoEatMode.DIET, "rsi.autoeat.error.diet_no_groups"); return false; }

        Set<ResourceLocation> effectBlacklist = getEffectBlacklist(player);
        var batch = new AutoEatFoodBatch(storage, new Context(player, Set.of()), configuredCost());
        Collection<Candidate> candidates = batch.candidates();
        int eaten = 0;

        while (eaten < SAFE_MAX_PER_REQUEST && runningTasks.contains(player.getUUID())) {
            Set<ResourceLocation> blacklist = getBlacklist(player);
            String lowestGroup = null;
            float lowestVal = Float.MAX_VALUE;
            for (var e : values.entrySet()) if (e.getValue() < lowestVal) { lowestVal = e.getValue(); lowestGroup = e.getKey(); }
            if (lowestGroup == null || lowestVal >= 1.0f) break;

            ItemStack taken = ItemStack.EMPTY;
            for (var it = candidates.iterator(); it.hasNext(); ) {
                Candidate c = it.next();
                ItemStack stack = c.template;
                if (!stack.getItem().isEdible() || isFoodBlacklisted(stack, blacklist) || hasBlacklistedEffect(stack, player, effectBlacklist)) continue;
                if (!isInDietGroup(dietApi, player, stack, lowestGroup)) continue;
                taken = batch.take(c, food -> !isFoodBlacklisted(food, getBlacklist(player)) && !hasBlacklistedEffect(food, player, getEffectBlacklist(player)));
                if (batch.failure() != null || !taken.isEmpty()) break;
                it.remove();
            }
            if (batch.failure() != null) break;
            if (taken.isEmpty()) { values.put(lowestGroup, 1.0f); continue; }
            ItemStack before = finishServing(storage, player, taken);
            eaten++;
            recordOptionalSolFood(player, before.getItem());
            if (!runNutritionHook("Diet consume and refresh", () -> {
                dietTracker_consume.invoke(tracker, before);
                @SuppressWarnings("unchecked") Map<String, Float> fresh = (Map<String, Float>) dietTracker_getValues.invoke(tracker);
                values.putAll(fresh);
            })) break;
        }
        syncDiet(tracker);
        if (eaten > 0) sendSync(player, AutoEatMode.DIET, eaten, Component.translatable("rsi.autoeat.result.diet", eaten));
        else if (batch.failure() == null) sendFailure(player, AutoEatMode.DIET, "rsi.autoeat.result.none");
        if (batch.failure() != null) sendFailure(player, AutoEatMode.DIET, batch.failure());
        return false;
    }

    private static boolean isInDietGroup(Object dietApi, ServerPlayer player, ItemStack stack, String group) {
        try {
            @SuppressWarnings("unchecked") Set<Object> groups = (Set<Object>) dietApi_getGroupsForStack.invoke(dietApi, player, stack);
            if (groups != null) for (Object g : groups) if (group.equals(dietGroup_getName.invoke(g))) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static Object findOptionalDietTracker(ServerPlayer player) {
        if (dietCapability_get == null) return null;
        try { return lazyOptional_orElse.invoke(dietCapability_get.invoke(player), (Object) null); }
        catch (VirtualMachineError | ThreadDeath fatal) { throw fatal; }
        catch (Throwable error) { LOGGER.debug("[RSI-AutoEat] Diet tracker unavailable", error); return null; }
    }

    private static void recordOptionalSolFood(ServerPlayer player, Item item) {
        if (foodList_get == null) return;
        runNutritionHook("SolCarrot addFood", () -> {
            Object foodList = foodList_get.invoke(player);
            if (foodList != null) foodList_addFood.invoke(foodList, item);
        });
    }

    private static void syncDiet(Object tracker) { runNutritionHook("Diet sync", () -> dietTracker_sync.invoke(tracker)); }

    @FunctionalInterface interface NutritionHook { void run() throws Throwable; }

    static boolean runNutritionHook(String description, NutritionHook operation) {
        try { operation.run(); return true; }
        catch (VirtualMachineError | ThreadDeath fatal) { throw fatal; }
        catch (Throwable error) { LOGGER.debug("[RSI-AutoEat] {} failed", description, error); return false; }
    }

    private static ItemStack finishServing(AutoEatStorage storage, ServerPlayer player, ItemStack food) {
        ItemStack before = food.copy();
        ItemStack rem = food.finishUsingItem(player.level(), player);
        LivingEntityUseItemEvent.Finish ev = new LivingEntityUseItemEvent.Finish(player, before.copy(), 0, rem);
        MinecraftForge.EVENT_BUS.post(ev);
        storage.returnStack(player, ev.getResultStack() != null ? ev.getResultStack() : rem);
        return before;
    }
}
