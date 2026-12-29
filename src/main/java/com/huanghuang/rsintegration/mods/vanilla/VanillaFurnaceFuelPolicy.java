package com.huanghuang.rsintegration.mods.vanilla;

import com.huanghuang.rsintegration.crafting.consumption.FuelMath;
import com.huanghuang.rsintegration.storage.StorageSnapshot;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.registries.ForgeRegistries;
import java.util.function.ToIntFunction;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Pure selection policy shared by automatic furnace crafting and GUI prefill. */
public final class VanillaFurnaceFuelPolicy {

    private VanillaFurnaceFuelPolicy() {}

    public record Selection(ItemStack fuel, int amount, boolean partial) {}

    /**
     * Select one safe fuel type. Configured fuels are tried in order; remaining
     * fuels are ordered by registry id so RS cache iteration cannot affect the result.
     */
    @Nullable
    public static Selection select(List<ItemStack> candidates,
                                   List<? extends String> priorityIds,
                                   RecipeType<?> recipeType,
                                   int requiredTicks) {
        return select(candidates, priorityIds, requiredTicks,
                stack -> ForgeHooks.getBurnTime(stack, recipeType));
    }

    public static Selection select(List<ItemStack> candidates,
                            List<? extends String> priorityIds,
                            int requiredTicks,
                            ToIntFunction<ItemStack> burnTime) {
        if (requiredTicks <= 0) return null;

        List<ItemStack> safe = new ArrayList<>();
        for (ItemStack stack : candidates) {
            if (!stack.isEmpty() && isSafeAutoFuel(stack, burnTime.applyAsInt(stack))) safe.add(stack);
        }
        safe.sort(Comparator.comparing(VanillaFurnaceFuelPolicy::registryId));

        // A storage snapshot may expose one logical stack per backend entry;
        // consolidate same-item entries before checking whether one fuel type
        // can cover the request. This avoids rejecting coal/charcoal when the
        // backend split their amount across several stacks.
        List<ItemStack> consolidated = new ArrayList<>();
        for (ItemStack stack : safe) {
            ItemStack existing = findByItem(consolidated, stack.getItem());
            if (existing == null) {
                consolidated.add(stack.copy());
            } else {
                existing.setCount(Math.min(existing.getMaxStackSize(), existing.getCount() + stack.getCount()));
            }
        }
        safe = consolidated;

        Set<Item> tried = new HashSet<>();
        for (String id : priorityIds) {
            ResourceLocation key = ResourceLocation.tryParse(id);
            if (key == null) continue;
            Item item = ForgeRegistries.ITEMS.getValue(key);
            if (item == null || item == Items.AIR || !tried.add(item)) continue;
            Selection selection = fullSelection(findByItem(safe, item), requiredTicks, burnTime);
            if (selection != null) return selection;
        }

        for (ItemStack stack : safe) {
            if (tried.contains(stack.getItem())) continue;
            Selection selection = fullSelection(stack, requiredTicks, burnTime);
            if (selection != null) return selection;
        }

        ItemStack best = ItemStack.EMPTY;
        long bestCoverage = 0;
        for (ItemStack stack : safe) {
            int singleBurnTime = burnTime.applyAsInt(stack);
            long coverage = (long) stack.getCount() * singleBurnTime;
            if (coverage > bestCoverage) {
                bestCoverage = coverage;
                best = stack;
            }
        }
        return best.isEmpty() ? null : new Selection(best.copyWithCount(1), best.getCount(), true);
    }

    /** 原生炉每次只续燃一件。先按既有优先级精准查询，未命中才回退到全部候选。 */
    public static ItemStack selectOne(StorageSnapshot snapshot, List<? extends String> priorityIds,
                                      RecipeType<?> recipeType) {
        return selectOne(snapshot, priorityIds, stack -> ForgeHooks.getBurnTime(stack, recipeType));
    }

    static ItemStack selectOne(StorageSnapshot snapshot, List<? extends String> priorityIds,
                               ToIntFunction<ItemStack> burnTime) {
        Set<ResourceLocation> tried = new HashSet<>();
        for (String id : priorityIds) {
            ResourceLocation key = ResourceLocation.tryParse(id);
            if (key == null || !tried.add(key)) continue;
            Item item = ForgeRegistries.ITEMS.getValue(key);
            if (item == null || item == Items.AIR) continue;
            for (var stored : snapshot.itemsOfType(item)) {
                ItemStack candidate = stored.stack();
                if (isSafeAutoFuel(candidate, burnTime.applyAsInt(candidate))) return candidate;
            }
        }

        // Forge 的燃烧时间可依赖完整实物，未知燃料不能用物品 ID 猜测。
        // 不构建全仓 ItemStack 列表，也不合并不同精确身份；单遍保留注册 ID 最小的合法候选。
        ItemStack best = ItemStack.EMPTY;
        String bestId = null;
        for (var stored : snapshot.items()) {
            ResourceLocation key = stored.key().itemType();
            if (tried.contains(key)) continue;
            String id = key.toString();
            if (bestId != null && id.compareTo(bestId) >= 0) continue;
            ItemStack candidate = stored.stack();
            if (isSafeAutoFuel(candidate, burnTime.applyAsInt(candidate))) {
                best = candidate;
                bestId = id;
            }
        }
        return best;
    }

    public static int requiredAmount(int requiredTicks, int singleBurnTime) {
        if (requiredTicks <= 0) return 0;
        if (singleBurnTime <= 0) return Integer.MAX_VALUE;
        return Math.max(1, (int) Math.min(Integer.MAX_VALUE,
                FuelMath.requiredItems(requiredTicks, singleBurnTime)));
    }

    public static boolean isSafeAutoFuel(ItemStack stack, RecipeType<?> recipeType) {
        return isSafeAutoFuel(stack, ForgeHooks.getBurnTime(stack, recipeType));
    }

    private static boolean isSafeAutoFuel(ItemStack stack, int burnTime) {
        if (stack.isEmpty() || burnTime <= 0) return false;
        if (stack.isDamageableItem()) return false;
        if (!stack.getCraftingRemainingItem().isEmpty()) return false;
        return !stack.hasTag();
    }

    @Nullable
    private static Selection fullSelection(@Nullable ItemStack stack,
                                           int requiredTicks,
                                           ToIntFunction<ItemStack> burnTime) {
        if (stack == null || stack.isEmpty()) return null;
        int singleBurnTime = burnTime.applyAsInt(stack);
        int amount = requiredAmount(requiredTicks, singleBurnTime);
        if (amount <= 0 || amount > stack.getCount() || amount > stack.getMaxStackSize()) return null;
        return new Selection(stack.copyWithCount(1), amount, false);
    }

    @Nullable
    private static ItemStack findByItem(List<ItemStack> candidates, Item item) {
        for (ItemStack stack : candidates) {
            if (stack.getItem() == item) return stack;
        }
        return null;
    }

    private static String registryId(ItemStack stack) {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id != null ? id.toString() : "";
    }
}
