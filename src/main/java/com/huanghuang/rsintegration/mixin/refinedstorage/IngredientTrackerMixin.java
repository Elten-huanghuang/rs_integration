package com.huanghuang.rsintegration.mixin.refinedstorage;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPattern;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingPatternProvider;
import com.refinedmods.refinedstorage.api.network.grid.GridType;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.integration.jei.IngredientTracker;
import com.refinedmods.refinedstorage.item.PatternItem;
import com.refinedmods.refinedstorage.util.ItemStackKey;
import mezz.jei.api.gui.ingredient.IRecipeSlotView;
import net.minecraft.client.Minecraft;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 对 JEI 填充与可用性检查做两阶段条件式 NBT 匹配：
 * storedItems / patternItems 仅维护空 tag 归一化后的精确 key；
 * 配方候选带非空 NBT 时严格匹配，不带时先走精确匹配，再对剩余需求按真实精确 key 共享扣减降级匹配。
 */
@Mixin(value = IngredientTracker.class, remap = false)
public abstract class IngredientTrackerMixin {

    @Shadow
    private Map<ItemStackKey, Integer> storedItems;
    @Shadow
    private Map<ItemStackKey, Integer> patternItems;
    @Shadow
    private Map<ItemStackKey, UUID> craftableItems;

    @Unique
    private static volatile boolean rsi$reflectionResolved;
    @Unique
    private static Field rsi$ingredientsField;
    @Unique
    private static Method rsi$isAvailableMethod;
    @Unique
    private static Method rsi$getMissingAmountMethod;
    @Unique
    private static Method rsi$getSlotViewMethod;
    @Unique
    private static Method rsi$getCraftStackIdMethod;
    @Unique
    private static Method rsi$setCraftStackIdMethod;
    @Unique
    private static Method rsi$fulfillMethod;

    @Unique
    private static boolean rsi$matchesExact(ItemStack recipeStack, ItemStack candidate) {
        if (!rsi$requiresNbt(recipeStack) && !rsi$requiresNbt(candidate)) {
            return API.instance().getComparer().isEqual(recipeStack, candidate, 0);
        }
        return API.instance().getComparer().isEqual(recipeStack, candidate, IComparer.COMPARE_NBT);
    }

    @Unique
    private static boolean rsi$matchesLoose(ItemStack recipeStack, ItemStack candidate) {
        return API.instance().getComparer().isEqual(recipeStack, candidate, 0);
    }

    @Unique
    private static boolean rsi$matchesConditional(ItemStack recipeStack, ItemStack candidate) {
        return rsi$requiresNbt(recipeStack)
                ? rsi$matchesExact(recipeStack, candidate)
                : rsi$matchesLoose(recipeStack, candidate);
    }

    @Unique
    private static boolean rsi$requiresNbt(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        CompoundTag tag = stack.getTag();
        if (tag == null || tag.isEmpty()) {
            return false;
        }
        // 可损坏物品构造时会自动写入默认 {Damage: 0}，不视为显式 NBT 要求。
        if (stack.isDamageableItem() && tag.size() == 1
                && tag.contains("Damage", Tag.TAG_INT) && tag.getInt("Damage") == 0) {
            return false;
        }
        return true;
    }

    @Unique
    private static ItemStackKey rsi$normalizedKey(ItemStack stack) {
        ItemStack copy = stack.copyWithCount(1);
        CompoundTag tag = copy.getTag();
        // ItemStack.hasTag() 对空 CompoundTag 返回 false，直接读 getTag() 才能真正归一化空 tag。
        if (tag != null && tag.isEmpty()) {
            copy.setTag(null);
        }
        return new ItemStackKey(copy);
    }

    @Unique
    private static int rsi$saturatingAdd(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, (long) a + b));
    }

    @Unique
    private static int rsi$clampLong(long value) {
        return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, value));
    }

    @Unique
    private static void rsi$mergeSaturating(Map<ItemStackKey, Integer> map, ItemStack stack, int count) {
        map.merge(rsi$normalizedKey(stack), Math.max(0, count), (a, b) -> rsi$saturatingAdd(a, b));
    }

    @Inject(method = "addStack", at = @At("HEAD"), cancellable = true)
    private void rsi$addStack(ItemStack stack, CallbackInfo ci) {
        if (stack.isEmpty()) {
            ci.cancel();
            return;
        }
        if (stack.getItem() instanceof ICraftingPatternProvider) {
            ICraftingPattern pattern = PatternItem.fromCache(Minecraft.getInstance().level, stack);
            if (pattern.isValid()) {
                for (ItemStack outputStack : pattern.getOutputs()) {
                    rsi$mergeSaturating(patternItems, outputStack, 1);
                }
            }
        } else {
            rsi$mergeSaturating(storedItems, stack, stack.getCount());
        }
        ci.cancel();
    }

    @Inject(method = "findBestMatch", at = @At("HEAD"), cancellable = true)
    private void rsi$findBestMatch(GridContainerMenu gridContainer, Player player, List<ItemStack> list,
                                   CallbackInfoReturnable<ItemStack> cir) {
        CraftingContainer craftingMatrix = gridContainer.getGrid().getGridType().equals(GridType.CRAFTING)
                ? gridContainer.getGrid().getCraftingMatrix()
                : null;

        // Pass 1：精确 NBT 匹配（O(1) 查询精确 storedItems，避免无 NBT 配方误选带 NBT 变体）
        ItemStack bestExact = rsi$findBestExact(craftingMatrix, player, list);
        if (!bestExact.isEmpty()) {
            cir.setReturnValue(bestExact);
            return;
        }

        // Pass 2：仅对不带非空 NBT 的配方候选做忽略 NBT 降级
        ItemStack bestLoose = rsi$findBestLoose(craftingMatrix, player, list);
        if (!bestLoose.isEmpty()) {
            cir.setReturnValue(bestLoose);
            return;
        }

        // Pass 3：检查可合成物 / 样板输出（先精确 O(1)，再对无 NBT 候选宽松匹配）
        for (ItemStack itemStack : list) {
            if (itemStack.isEmpty()) continue;
            ItemStackKey exactKey = rsi$normalizedKey(itemStack);
            if (craftableItems.containsKey(exactKey) || craftableItems.containsKey(new ItemStackKey(itemStack))
                    || patternItems.containsKey(exactKey)) {
                cir.setReturnValue(itemStack);
                return;
            }
        }
        for (ItemStack itemStack : list) {
            if (itemStack.isEmpty()) continue;
            for (ItemStackKey key : craftableItems.keySet()) {
                if (rsi$matchesConditional(itemStack, key.getStack())) {
                    cir.setReturnValue(itemStack);
                    return;
                }
            }
            for (ItemStackKey key : patternItems.keySet()) {
                if (rsi$matchesConditional(itemStack, key.getStack())) {
                    cir.setReturnValue(itemStack);
                    return;
                }
            }
        }

        cir.setReturnValue(ItemStack.EMPTY);
    }

    @Unique
    private ItemStack rsi$findBestExact(CraftingContainer craftingMatrix, Player player, List<ItemStack> list) {
        ItemStack resultStack = ItemStack.EMPTY;
        int count = 0;

        for (ItemStack listStack : list) {
            if (listStack.isEmpty()) continue;

            if (craftingMatrix != null) {
                for (int matrixSlot = 0; matrixSlot < craftingMatrix.getContainerSize(); matrixSlot++) {
                    ItemStack stackInSlot = craftingMatrix.getItem(matrixSlot);
                    if (rsi$matchesExact(listStack, stackInSlot) && stackInSlot.getCount() > count) {
                        count = stackInSlot.getCount();
                        resultStack = stackInSlot.copy();
                    }
                }
            }

            for (int inventorySlot = 0; inventorySlot < player.getInventory().getContainerSize(); inventorySlot++) {
                ItemStack stackInSlot = player.getInventory().getItem(inventorySlot);
                if (rsi$matchesExact(listStack, stackInSlot) && stackInSlot.getCount() > count) {
                    count = stackInSlot.getCount();
                    resultStack = stackInSlot.copy();
                }
            }

            Integer stored = storedItems.get(rsi$normalizedKey(listStack));
            if (stored != null && stored > count) {
                resultStack = listStack;
                count = stored;
            }
        }

        return resultStack;
    }

    @Unique
    private ItemStack rsi$findBestLoose(CraftingContainer craftingMatrix, Player player, List<ItemStack> list) {
        ItemStack resultStack = ItemStack.EMPTY;
        int count = 0;
        Map<Item, Long> looseStoredTotals = null;

        for (ItemStack listStack : list) {
            if (listStack.isEmpty() || rsi$requiresNbt(listStack)) {
                continue;
            }

            if (craftingMatrix != null) {
                for (int matrixSlot = 0; matrixSlot < craftingMatrix.getContainerSize(); matrixSlot++) {
                    ItemStack stackInSlot = craftingMatrix.getItem(matrixSlot);
                    if (rsi$matchesLoose(listStack, stackInSlot) && stackInSlot.getCount() > count) {
                        count = stackInSlot.getCount();
                        resultStack = stackInSlot.copy();
                    }
                }
            }

            for (int inventorySlot = 0; inventorySlot < player.getInventory().getContainerSize(); inventorySlot++) {
                ItemStack stackInSlot = player.getInventory().getItem(inventorySlot);
                if (rsi$matchesLoose(listStack, stackInSlot) && stackInSlot.getCount() > count) {
                    count = stackInSlot.getCount();
                    resultStack = stackInSlot.copy();
                }
            }

            if (looseStoredTotals == null && !storedItems.isEmpty()) {
                looseStoredTotals = new HashMap<>();
                for (var entry : storedItems.entrySet()) {
                    if (entry.getValue() > 0 && !entry.getKey().getStack().isEmpty()) {
                        looseStoredTotals.merge(entry.getKey().getStack().getItem(),
                                (long) entry.getValue(), Long::sum);
                    }
                }
            }
            if (looseStoredTotals != null) {
                Long total = looseStoredTotals.get(listStack.getItem());
                int available = total == null ? 0 : rsi$clampLong(total);
                if (available > count) {
                    resultStack = listStack;
                    count = available;
                }
            }
        }

        return resultStack;
    }

    @Inject(method = "updateAvailability", at = @At("HEAD"), cancellable = true)
    private void rsi$updateAvailability(@Coerce Object ingredientListObj, GridContainerMenu gridContainer,
                                        Player player, CallbackInfo ci) {
        if (!rsi$ensureReflection(ingredientListObj)) {
            return;
        }
        try {
            @SuppressWarnings("unchecked")
            List<Object> ingredients = (List<Object>) rsi$ingredientsField.get(ingredientListObj);
            if (ingredients == null) {
                ci.cancel();
                return;
            }

            CraftingContainer craftingMatrix = gridContainer.getGrid().getGridType().equals(GridType.CRAFTING)
                    ? gridContainer.getGrid().getCraftingMatrix()
                    : null;

            Map<Integer, Integer> usedMatrixSlots = new HashMap<>();
            Map<Integer, Integer> usedPlayerSlots = new HashMap<>();
            Map<ItemStackKey, Integer> usedStoredItems = new HashMap<>();

            // Pass 1：全部槽位先做精确匹配，确保需要精确 NBT 的槽位与纯净物品不被宽松降级提前占走
            List<Object> remaining = null;
            for (Object ingredient : ingredients) {
                List<ItemStack> candidates = rsi$getSlotView(ingredient).getItemStacks().toList();
                for (ItemStack candidate : candidates) {
                    if (rsi$isAvailable(ingredient)) break;
                    if (candidate.isEmpty()) continue;

                    if (rsi$getCraftStackId(ingredient) == null) {
                        UUID craftId = rsi$findExactCraftableId(candidate);
                        if (craftId != null) {
                            rsi$setCraftStackId(ingredient, craftId);
                        }
                    }

                    if (rsi$fulfillFromMatrix(craftingMatrix, usedMatrixSlots, ingredient, candidate, true)) continue;
                    if (rsi$fulfillFromPlayer(player, usedPlayerSlots, ingredient, candidate, true)) continue;

                    ItemStackKey key = rsi$normalizedKey(candidate);
                    Integer available = storedItems.get(key);
                    if (available != null && available > 0) {
                        rsi$fulfillFromStoredEntry(usedStoredItems, ingredient, key, available);
                    }
                }
                if (!rsi$isAvailable(ingredient)) {
                    if (remaining == null) remaining = new ArrayList<>();
                    remaining.add(ingredient);
                }
            }

            // Pass 2：仅对 Pass 1 后仍缺料的槽位，且仅限不带非空 NBT 的候选，共享账本按真实精确 key 宽松扣减
            if (remaining != null) {
                Map<Item, List<Map.Entry<ItemStackKey, Integer>>> storedByItem = null;
                for (Object ingredient : remaining) {
                    List<ItemStack> candidates = rsi$getSlotView(ingredient).getItemStacks().toList();
                    for (ItemStack candidate : candidates) {
                        if (rsi$isAvailable(ingredient)) break;
                        if (candidate.isEmpty() || rsi$requiresNbt(candidate)) continue;

                        if (rsi$fulfillFromMatrix(craftingMatrix, usedMatrixSlots, ingredient, candidate, false)) continue;
                        if (rsi$fulfillFromPlayer(player, usedPlayerSlots, ingredient, candidate, false)) continue;

                        if (storedByItem == null && !storedItems.isEmpty()) {
                            storedByItem = rsi$indexStoredByItem();
                        }
                        if (storedByItem != null) {
                            List<Map.Entry<ItemStackKey, Integer>> entries = storedByItem.get(candidate.getItem());
                            if (entries != null) {
                                for (var entry : entries) {
                                    if (rsi$fulfillFromStoredEntry(usedStoredItems, ingredient,
                                            entry.getKey(), entry.getValue())) {
                                        break;
                                    }
                                }
                            }
                        }

                        if (!rsi$isAvailable(ingredient) && rsi$getCraftStackId(ingredient) == null) {
                            UUID craftId = rsi$findLooseCraftableId(candidate);
                            if (craftId != null) {
                                rsi$setCraftStackId(ingredient, craftId);
                            }
                        }
                    }
                }
            }

            ci.cancel();
        } catch (ReflectiveOperationException ignored) {
            // 反射意外失败时不取消，回退到 RS 原版实现。
        }
    }

    @Unique
    private Map<Item, List<Map.Entry<ItemStackKey, Integer>>> rsi$indexStoredByItem() {
        Map<Item, List<Map.Entry<ItemStackKey, Integer>>> byItem = new HashMap<>();
        for (var entry : storedItems.entrySet()) {
            if (entry.getValue() > 0 && !entry.getKey().getStack().isEmpty()) {
                byItem.computeIfAbsent(entry.getKey().getStack().getItem(), k -> new ArrayList<>()).add(entry);
            }
        }
        return byItem;
    }

    @Unique
    private UUID rsi$findExactCraftableId(ItemStack candidate) {
        UUID id = craftableItems.get(new ItemStackKey(candidate));
        if (id != null) return id;
        return craftableItems.get(rsi$normalizedKey(candidate));
    }

    @Unique
    private UUID rsi$findLooseCraftableId(ItemStack candidate) {
        for (var entry : craftableItems.entrySet()) {
            if (rsi$matchesLoose(candidate, entry.getKey().getStack())) {
                return entry.getValue();
            }
        }
        return null;
    }

    @Unique
    private static boolean rsi$fulfillFromMatrix(CraftingContainer craftingMatrix,
                                                 Map<Integer, Integer> usedMatrixSlots,
                                                 Object ingredient, ItemStack candidate,
                                                 boolean exact) throws ReflectiveOperationException {
        if (craftingMatrix == null) return false;
        for (int slot = 0; slot < craftingMatrix.getContainerSize(); slot++) {
            ItemStack stackInSlot = craftingMatrix.getItem(slot);
            if (rsi$fulfillFromSlot(usedMatrixSlots, ingredient, candidate, slot, stackInSlot, exact)) {
                return true;
            }
        }
        return false;
    }

    @Unique
    private static boolean rsi$fulfillFromPlayer(Player player, Map<Integer, Integer> usedPlayerSlots,
                                                 Object ingredient, ItemStack candidate,
                                                 boolean exact) throws ReflectiveOperationException {
        int size = player.getInventory().getContainerSize();
        for (int slot = 0; slot < size; slot++) {
            ItemStack stackInSlot = player.getInventory().getItem(slot);
            if (rsi$fulfillFromSlot(usedPlayerSlots, ingredient, candidate, slot, stackInSlot, exact)) {
                return true;
            }
        }
        return false;
    }

    @Unique
    private static boolean rsi$fulfillFromSlot(Map<Integer, Integer> usedSlots, Object ingredient,
                                               ItemStack candidate, int slot, ItemStack stackInSlot,
                                               boolean exact) throws ReflectiveOperationException {
        if (stackInSlot.isEmpty()) return false;
        boolean matched = exact ? rsi$matchesExact(candidate, stackInSlot) : rsi$matchesLoose(candidate, stackInSlot);
        if (!matched) return false;

        int used = usedSlots.getOrDefault(slot, 0);
        int taken = Math.min(rsi$getMissingAmount(ingredient), stackInSlot.getCount() - used);
        if (taken > 0) {
            rsi$fulfill(ingredient, taken);
            usedSlots.put(slot, used + taken);
        }
        return rsi$isAvailable(ingredient);
    }

    @Unique
    private static boolean rsi$fulfillFromStoredEntry(Map<ItemStackKey, Integer> usedStoredItems,
                                                      Object ingredient, ItemStackKey key,
                                                      int available) throws ReflectiveOperationException {
        int used = usedStoredItems.getOrDefault(key, 0);
        int taken = Math.min(rsi$getMissingAmount(ingredient), available - used);
        if (taken > 0) {
            rsi$fulfill(ingredient, taken);
            usedStoredItems.put(key, used + taken);
        }
        return rsi$isAvailable(ingredient);
    }

    @Unique
    private static boolean rsi$ensureReflection(Object ingredientListObj) {
        if (ingredientListObj == null) return false;
        if (!rsi$reflectionResolved) {
            synchronized (IngredientTracker.class) {
                if (!rsi$reflectionResolved) {
                    try {
                        Class<?> listClass = ingredientListObj.getClass();
                        Field ingredients = listClass.getDeclaredField("ingredients");
                        ingredients.setAccessible(true);

                        Class<?> ingredientClass = Class.forName(
                                "com.refinedmods.refinedstorage.integration.jei.Ingredient",
                                false, listClass.getClassLoader());
                        Method isAvailable = ingredientClass.getDeclaredMethod("isAvailable");
                        Method getMissingAmount = ingredientClass.getDeclaredMethod("getMissingAmount");
                        Method getSlotView = ingredientClass.getDeclaredMethod("getSlotView");
                        Method getCraftStackId = ingredientClass.getDeclaredMethod("getCraftStackId");
                        Method setCraftStackId = ingredientClass.getDeclaredMethod("setCraftStackId", UUID.class);
                        Method fulfill = ingredientClass.getDeclaredMethod("fulfill", int.class);
                        isAvailable.setAccessible(true);
                        getMissingAmount.setAccessible(true);
                        getSlotView.setAccessible(true);
                        getCraftStackId.setAccessible(true);
                        setCraftStackId.setAccessible(true);
                        fulfill.setAccessible(true);

                        rsi$ingredientsField = ingredients;
                        rsi$isAvailableMethod = isAvailable;
                        rsi$getMissingAmountMethod = getMissingAmount;
                        rsi$getSlotViewMethod = getSlotView;
                        rsi$getCraftStackIdMethod = getCraftStackId;
                        rsi$setCraftStackIdMethod = setCraftStackId;
                        rsi$fulfillMethod = fulfill;
                    } catch (ReflectiveOperationException ignored) {
                        // 保持字段为 null，后续自动回退到原版实现。
                    }
                    rsi$reflectionResolved = true;
                }
            }
        }
        return rsi$ingredientsField != null && rsi$fulfillMethod != null;
    }

    @Unique
    private static boolean rsi$isAvailable(Object ingredient) throws ReflectiveOperationException {
        return (boolean) rsi$isAvailableMethod.invoke(ingredient);
    }

    @Unique
    private static int rsi$getMissingAmount(Object ingredient) throws ReflectiveOperationException {
        return (int) rsi$getMissingAmountMethod.invoke(ingredient);
    }

    @Unique
    private static IRecipeSlotView rsi$getSlotView(Object ingredient) throws ReflectiveOperationException {
        return (IRecipeSlotView) rsi$getSlotViewMethod.invoke(ingredient);
    }

    @Unique
    private static UUID rsi$getCraftStackId(Object ingredient) throws ReflectiveOperationException {
        return (UUID) rsi$getCraftStackIdMethod.invoke(ingredient);
    }

    @Unique
    private static void rsi$setCraftStackId(Object ingredient, UUID id) throws ReflectiveOperationException {
        rsi$setCraftStackIdMethod.invoke(ingredient, id);
    }

    @Unique
    private static void rsi$fulfill(Object ingredient, int amount) throws ReflectiveOperationException {
        rsi$fulfillMethod.invoke(ingredient, amount);
    }
}
