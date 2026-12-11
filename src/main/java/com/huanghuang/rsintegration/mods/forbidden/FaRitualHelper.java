package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.reflection.probes.FAReflection;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Shared MethodHandle-backed helpers for Forbidden & Arcanus Hephaestus Forge rituals. */
public final class FaRitualHelper {
    private FaRitualHelper() {}

    private static volatile ResourceKey<?> cachedFaRitualKey;
    private static volatile boolean faRegistryUnavailable;
    private static volatile Map<ResourceLocation, Object> cachedRitualMap;
    private static volatile Integer cachedMainSlot;
    private static volatile Item faForgeBlockItem;

    @Nullable
    static ResourceKey<?> getFARegistryKey() {
        if (cachedFaRitualKey != null || faRegistryUnavailable) return cachedFaRitualKey;
        try {
            Class<?> cls = Class.forName("com.stal111.forbidden_arcanus.core.registry.FARegistries");
            cachedFaRitualKey = (ResourceKey<?>) Reflect.read(Reflect.getterHandle(cls, "RITUAL"), null);
            if (cachedFaRitualKey == null) faRegistryUnavailable = true;
        } catch (ClassNotFoundException | LinkageError ex) {
            faRegistryUnavailable = true;
        }
        return cachedFaRitualKey;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    public static Object getRitualById(ResourceLocation id, ServerLevel level) {
        ResourceKey<?> key = getFARegistryKey();
        if (key == null) return null;
        try {
            Registry<?> registry = level.registryAccess().registryOrThrow((ResourceKey<? extends Registry<?>>) (Object) key);
            Map<ResourceLocation, Object> map = cachedRitualMap;
            if (map == null) {
                synchronized (FaRitualHelper.class) {
                    map = cachedRitualMap;
                    if (map == null) {
                        map = new ConcurrentHashMap<>();
                        for (var entry : registry.entrySet()) map.put(entry.getKey().location(), entry.getValue());
                        cachedRitualMap = map;
                    }
                }
            }
            return map.get(id);
        } catch (Exception e) {
            return null;
        }
    }

    static int getForgeTier(BlockState state, @Nullable BlockEntity be) {
        for (Property<?> prop : state.getProperties()) {
            if ("tier".equals(prop.getName()) && state.getValue(prop) instanceof Number n) return n.intValue();
        }
        if (be != null && FAReflection.hephaestusForgeBEClass != null && FAReflection.hephaestusForgeBEClass.isInstance(be)) {
            for (String m : new String[]{"getTier", "getForgeTier"}) {
                Object v = invoke(be, m);
                if (v instanceof Number n) return n.intValue();
            }
            for (String f : new String[]{"tier", "forgeTier"}) {
                Object v = Reflect.read(Reflect.getterHandle(be.getClass(), f), be);
                if (v instanceof Number n) return n.intValue();
            }
            Object notifier = Reflect.read(Reflect.getterHandle(be.getClass(), "forgeLevel"), be);
            Object level = notifier == null ? null : invoke(notifier, "get");
            Object val = level == null ? null : invoke(level, "getAsInt");
            if (val instanceof Number n) return n.intValue();
        }
        return 1;
    }

    static int getRitualRequiredTier(Object ritual) {
        Object req = invoke(ritual, "requirements");
        int tier = req == null ? 1 : invokeInt(req, "tier");
        return tier > 0 ? tier : 1;
    }

    static int readUpgradeRequiredTier(Object upgradeResult) {
        return readUpgradeTier(upgradeResult, "getRequiredTier", "requiredTier");
    }

    static int readUpgradeTargetTier(Object upgradeResult) {
        return readUpgradeTier(upgradeResult, "getUpgradedTier", "upgradedTier");
    }

    private static int readUpgradeTier(@Nullable Object obj, String getter, String field) {
        if (obj == null) return -1;
        Object v = invoke(obj, getter);
        if (v == null) v = invoke(obj, field);
        if (v == null) v = Reflect.read(Reflect.getterHandle(obj.getClass(), field), obj);
        return v instanceof Number n ? n.intValue() : -1;
    }

    static List<Object> collectEnhancerModifiers(Object ritualManager, Object ritual) {
        List<Object> modifiers = new ArrayList<>();
        Set<Object> requiredDefs = new HashSet<>();
        Object req = invoke(ritual, "requirements");
        List<?> reqEnhancers = req == null ? null : invokeList(req, "enhancers");
        if (reqEnhancers != null) {
            for (Object holder : reqEnhancers) {
                Object def = Reflect.extractHolderValue(holder);
                if (def != null) requiredDefs.add(def);
            }
        }
        if (requiredDefs.isEmpty() || FAReflection.ritualManagerClass == null) return modifiers;
        Object accessor = Reflect.read(Reflect.getterHandle(FAReflection.ritualManagerClass, "enhancerAccessor"), ritualManager);
        List<?> enhancers = accessor == null ? null : invokeList(accessor, "getEnhancers");
        if (enhancers == null) return modifiers;
        for (Object def : enhancers) {
            if (!requiredDefs.contains(def)) continue;
            List<?> effects = invokeList(def, "effects");
            if (effects == null) continue;
            for (Object effect : effects) {
                if (FAReflection.essenceModifierClass != null && FAReflection.essenceModifierClass.isInstance(effect)) {
                    modifiers.add(effect);
                }
            }
        }
        return modifiers;
    }

    static boolean checkEssences(ServerPlayer player, Object ritual, Object forge, Object ritualManager) {
        Object ritualEss = invoke(ritual, "essences");
        Object curEss = invoke(forge, "getEssences");
        if (ritualEss == null || curEss == null) {
            CraftChatNotifier.sendError(player, Component.translatable("rsi.fa.error.essence_check_failed"));
            return false;
        }
        List<Object> mods = collectEnhancerModifiers(ritualManager, ritual);
        Object reqEss = ritualEss;
        if (!mods.isEmpty()) {
            Object applied = Reflect.callWithArgs(
                    Reflect.methodHandle(ritualEss.getClass(), "applyModifiers", List.class), ritualEss, mods);
            if (applied != null) reqEss = applied;
        }
        String[] methods = {"aureal", "souls", "blood", "experience"};
        String[] keys = {"rsi.fa.error.insufficient_aureal", "rsi.fa.error.insufficient_souls",
                "rsi.fa.error.insufficient_blood", "rsi.fa.error.insufficient_experience"};
        boolean ok = true;
        for (int i = 0; i < 4; i++) {
            int req = invokeInt(reqEss, methods[i]);
            int cur = invokeInt(curEss, methods[i]);
            if (req > 0 && cur < req) {
                CraftChatNotifier.sendError(player, Component.translatable(keys[i], req, cur));
                ok = false;
            }
        }
        return ok;
    }

    static List<Object> findPedestals(BlockPos forgePos, ServerLevel level) {
        List<Object> result = new ArrayList<>();
        if (FAReflection.pedestalBEClass == null) return result;
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        for (int dy = -3; dy <= 3; dy++) {
            for (int dx = -8; dx <= 8; dx++) {
                for (int dz = -8; dz <= 8; dz++) {
                    cursor.set(forgePos.getX() + dx, forgePos.getY() + dy, forgePos.getZ() + dz);
                    if (!level.hasChunkAt(cursor)) continue;
                    BlockEntity be = level.getBlockEntity(cursor);
                    if (be != null && FAReflection.pedestalBEClass.isInstance(be)) result.add(be);
                }
            }
        }
        return result;
    }

    static int getMainSlot() {
        Integer v = cachedMainSlot;
        if (v != null) return v;
        Object raw = FAReflection.hephaestusForgeBEClass == null ? null
                : Reflect.read(Reflect.getterHandle(FAReflection.hephaestusForgeBEClass, "MAIN_SLOT"), null);
        if (raw instanceof Integer n) { cachedMainSlot = n; return n; }
        return 0;
    }

    @SuppressWarnings("unchecked")
    static void setForgeSlot(Object be, int slot, ItemStack stack) {
        for (String name : new String[]{"setStack", "setStackInSlot", "setItem"}) {
            MethodHandle mh = Reflect.methodHandle(be.getClass(), name, int.class, ItemStack.class);
            if (mh != null) { Reflect.callWithArgs(mh, be, slot, stack); return; }
        }
        IItemHandler ih = findForgeHandler(be);
        if (ih != null && slot < ih.getSlots()) {
            ih.extractItem(slot, ih.getStackInSlot(slot).getCount(), false);
            if (!stack.isEmpty()) ih.insertItem(slot, stack.copy(), false);
            return;
        }
        Object list = Reflect.read(Reflect.getterHandle(be.getClass(), "inventory"), be);
        if (list == null) list = Reflect.read(Reflect.getterHandle(be.getClass(), "items"), be);
        if (list instanceof NonNullList<?> nl && slot < nl.size()) {
            ((NonNullList<ItemStack>) nl).set(slot, stack.copy());
            if (be instanceof BlockEntity tile) tile.setChanged();
        }
    }

    static ItemStack getForgeSlot(Object be, int slot) {
        for (String name : new String[]{"getStack", "getStackInSlot", "getItem"}) {
            MethodHandle mh = Reflect.methodHandle(be.getClass(), name, int.class);
            if (mh != null) {
                Object v = Reflect.callWithArgs(mh, be, slot);
                return v instanceof ItemStack s ? s : ItemStack.EMPTY;
            }
        }
        IItemHandler ih = findForgeHandler(be);
        if (ih != null && slot < ih.getSlots()) return ih.getStackInSlot(slot);
        Object list = Reflect.read(Reflect.getterHandle(be.getClass(), "inventory"), be);
        if (list == null) list = Reflect.read(Reflect.getterHandle(be.getClass(), "items"), be);
        if (list instanceof NonNullList<?> nl && slot < nl.size() && nl.get(slot) instanceof ItemStack s) return s;
        return ItemStack.EMPTY;
    }

    @Nullable private static IItemHandler findForgeHandler(Object be) {
        if (be instanceof BlockEntity tile) {
            IItemHandler cap = tile.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
            if (cap != null) return cap;
        }
        Object f = Reflect.read(Reflect.getterHandle(be.getClass(), "itemStackHandler"), be);
        return f instanceof IItemHandler ih ? ih : null;
    }

    @Nullable static Object invoke(@Nullable Object obj, String methodName) {
        return obj == null ? null : Reflect.call(Reflect.methodHandle(obj.getClass(), methodName), obj);
    }

    @Nullable static List<?> invokeList(@Nullable Object obj, String methodName) {
        Object v = invoke(obj, methodName);
        return v instanceof List<?> list ? list : null;
    }

    static int invokeInt(@Nullable Object obj, String methodName) {
        Object v = invoke(obj, methodName);
        return v instanceof Number n ? n.intValue() : 0;
    }

    @Nullable static Object getValidRitualSafe(@Nullable Object ritualManager) {
        if (ritualManager == null) return null;
        for (String m : new String[]{"getValidRitual", "getRitual"}) {
            Object v = invoke(ritualManager, m);
            if (v != null) return v;
        }
        for (String f : new String[]{"validRitual", "ritual"}) {
            Object v = Reflect.read(Reflect.getterHandle(ritualManager.getClass(), f), ritualManager);
            if (v != null) return v;
        }
        return null;
    }

    public static final class StarterResult {
        private final ItemStack stack;
        private final CraftStorageEndpoint sourceEndpoint;
        StarterResult(ItemStack stack, @Nullable CraftStorageEndpoint sourceEndpoint) {
            this.stack = stack;
            this.sourceEndpoint = sourceEndpoint;
        }
        public ItemStack stack() { return stack; }
        @Nullable public CraftStorageEndpoint sourceEndpoint() { return sourceEndpoint; }
        public boolean isEmpty() { return stack.isEmpty(); }
        public static final StarterResult EMPTY = new StarterResult(ItemStack.EMPTY, null);
    }

    static StarterResult findRitualStarterItem(MaterialAccess access, ServerPlayer player,
                                               @Nullable CraftStorageEndpoint endpoint) {
        if (FAReflection.ritualStarterItemClass == null) return StarterResult.EMPTY;
        if (endpoint != null) {
            var snapshot = access.snapshot(player, endpoint).snapshot().orElse(null);
            if (snapshot != null) {
                for (var entry : snapshot.items()) {
                    ItemStack candidate = entry.stack();
                    if (!isUsableRitualStarter(candidate)) continue;
                    var extracted = access.extractExact(player, endpoint, candidate.copyWithCount(1), 1, false).extractedStacks();
                    if (!extracted.isEmpty() && !extracted.get(0).isEmpty()) {
                        return new StarterResult(extracted.get(0).copy(), endpoint);
                    }
                }
            }
        }
        for (List<ItemStack> inv : List.of(player.getInventory().items, player.getInventory().offhand, player.getInventory().armor)) {
            for (ItemStack c : inv) if (isUsableRitualStarter(c)) return new StarterResult(c, null);
        }
        return StarterResult.EMPTY;
    }

    static boolean canStartRitual(ItemStack stack) {
        if (stack == null || stack.isEmpty() || FAReflection.ritualStarterItemClass == null) return false;
        MethodHandle mh = Reflect.methodHandle(FAReflection.ritualStarterItemClass, "canStartRitual", ItemStack.class);
        return Boolean.TRUE.equals(Reflect.callWithArgs(mh, stack.getItem(), stack.copy()));
    }

    private static boolean isUsableRitualStarter(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && FAReflection.ritualStarterItemClass.isInstance(stack.getItem())
                && canStartRitual(stack);
    }

    static void returnStarterToSource(MaterialAccess access, ItemStack stack, ServerPlayer player,
                                      @Nullable CraftStorageEndpoint endpoint) {
        if (stack.isEmpty() || endpoint == null) return;
        ItemStack leftover = access.refund(player, endpoint, stack).remainder().orElse(stack);
        if (!leftover.isEmpty()) ItemHandlerHelper.giveItemToPlayer(player, leftover);
    }

    static void consumeRitualStarterUse(MaterialAccess access, ItemStack starterStack, ServerPlayer player,
                                        @Nullable CraftStorageEndpoint endpoint) {
        if (starterStack.isEmpty()) return;
        if (!player.isCreative() && FAReflection.ritualStarterItemClass != null) {
            Object item = starterStack.getItem();
            Object remObj = Reflect.callWithArgs(Reflect.methodHandle(
                    FAReflection.ritualStarterItemClass, "getRemainingUses", ItemStack.class), item, starterStack);
            if (remObj instanceof Integer rem && rem > 0) {
                Reflect.callWithArgs(Reflect.methodHandle(
                        FAReflection.ritualStarterItemClass, "setRemainingUses", ItemStack.class, int.class),
                        item, starterStack, rem - 1);
            }
        }
        returnStarterToSource(access, starterStack, player, endpoint);
    }

    static String enhancerDefName(Object enhancerDef) {
        Object item = Reflect.read(Reflect.getterHandle(enhancerDef.getClass(), "item"), enhancerDef);
        if (item instanceof Item it) return it.getDescription().getString();
        Object desc = invoke(enhancerDef, "getDescription");
        if (desc instanceof Component c) return c.getString();
        return enhancerDef.toString();
    }

    @Nullable
    public static ItemStack makeFaUpgradeOutput(int upgradedTier) {
        try {
            if (faForgeBlockItem == null) {
                Block block = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                if (block == null) return ItemStack.EMPTY;
                faForgeBlockItem = block.asItem();
            }
            Class<?> cls = Class.forName("com.stal111.forbidden_arcanus.common.block.HephaestusForgeBlock");
            MethodHandle mh = Reflect.methodHandle(cls, "setTierOnStack", ItemStack.class, int.class);
            Object res = Reflect.callWithArgs(mh, null, new ItemStack(faForgeBlockItem), upgradedTier);
            return res instanceof ItemStack s ? s : ItemStack.EMPTY;
        } catch (Exception e) {
            return ItemStack.EMPTY;
        }
    }

    @Nullable
    public static ItemStack faFallbackOutput(Object ritual, ResourceLocation recipeId) {
        Object main = invoke(ritual, "mainIngredient");
        if (main instanceof Ingredient ing && !ing.isEmpty()) {
            ItemStack[] items = ing.getItems();
            if (items.length > 0 && !items[0].isEmpty()) return items[0].copy();
        }
        return ItemStack.EMPTY;
    }

    @SuppressWarnings("unchecked")
    @Nullable
    public static Recipe<?> resolveFARitualScan(ServerLevel level, ResourceLocation recipeId) {
        ResourceKey<?> key = getFARegistryKey();
        if (key == null) return null;
        try {
            Registry<?> registry = level.registryAccess().registryOrThrow((ResourceKey<? extends Registry<?>>) (Object) key);
            for (var entry : registry.entrySet()) {
                if (entry.getKey().location().equals(recipeId)) return wrapFaRitual(recipeId, entry.getValue());
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI-FA] Scan failed", e);
        }
        return null;
    }

    @Nullable
    public static Recipe<?> wrapFaRitual(ResourceLocation recipeId, Object ritual) {
        Object result = invoke(ritual, "result");
        ItemStack output = ItemStack.EMPTY;
        if (result != null && FAReflection.createItemResultClass != null && FAReflection.createItemResultClass.isInstance(result)) {
            Object s = invoke(result, "getResult");
            if (s instanceof ItemStack st && !st.isEmpty()) output = st;
        } else if (result != null && FAReflection.upgradeTierResultClass != null && FAReflection.upgradeTierResultClass.isInstance(result)) {
            int from = Math.max(0, readUpgradeRequiredTier(result));
            int to = Math.max(0, readUpgradeTargetTier(result));
            output = makeFaUpgradeOutput(to);
            if (output != null && !output.isEmpty()) return new FaRitualWrapper(recipeId, ritual, output, from, to);
        }
        if (output == null || output.isEmpty()) output = faFallbackOutput(ritual, recipeId);
        return (output == null || output.isEmpty()) ? null : new FaRitualWrapper(recipeId, ritual, output);
    }
}
