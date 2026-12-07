package com.huanghuang.rsintegration.mods.crockpot;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.consumption.FuelMath;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.ForgeHooks;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

/** CrockPot 预览和自动补料共用的燃料选择规则。 */
public final class CrockPotFuelPolicy {

    private CrockPotFuelPolicy() {}

    record Candidate(ItemStack stack, long amount) {}

    public static void addPreviewMaterials(Map<StackKey, Long> available,
                                           Map<Item, Ingredient> itemSource,
                                           Map<Item, Long> neededCounts,
                                           long requiredBurnUnits) {
        if (requiredBurnUnits <= 0L) return;
        List<Candidate> candidates = new ArrayList<>(available.size());
        available.forEach((key, amount) -> candidates.add(new Candidate(key.toStack(), amount)));
        ItemStack fuel = select(candidates);
        // 没有可选燃料时显示缺煤，不将带标签的煤算作普通煤的库存。
        if (fuel.isEmpty()) fuel = new ItemStack(Items.COAL);
        long needed = FuelMath.requiredItems(requiredBurnUnits,
                Math.max(1, burnTime(fuel)));
        neededCounts.merge(fuel.getItem(), needed, SaturatingLongMath::signedAdd);
        itemSource.putIfAbsent(fuel.getItem(), StrictNBTIngredient.of(fuel));
    }

    static ItemStack select(List<Candidate> candidates) {
        return select(candidates, RSIntegrationConfig.CROCKPOT_FUEL_PRIORITY.get(),
                CrockPotFuelPolicy::burnTime);
    }

    /**
     * 按配置顺序挑选燃料；没有匹配时，按库存可提供的总燃烧值选择安全候补。
     */
    static ItemStack select(List<Candidate> candidates,
                            List<? extends String> priorityIds,
                            ToIntFunction<ItemStack> burnTime) {
        List<Candidate> available = new ArrayList<>();
        for (Candidate candidate : candidates) {
            if (candidate.amount() > 0L && !candidate.stack().isEmpty()
                    && burnTime.applyAsInt(candidate.stack()) > 0) {
                available.add(candidate);
            }
        }
        available.sort(Comparator.comparing((Candidate fuel) -> registryId(fuel.stack()))
                .thenComparing(fuel -> CanonicalNbt.exactSnbt(fuel.stack().getTag()),
                        Comparator.nullsFirst(Comparator.naturalOrder())));

        for (String id : priorityIds) {
            ResourceLocation key = ResourceLocation.tryParse(id);
            if (key == null) continue;
            Item item = ForgeRegistries.ITEMS.getValue(key);
            if (item == null || item == Items.AIR) continue;
            for (Candidate candidate : available) {
                if (candidate.stack().getItem() == item) return candidate.stack().copyWithCount(1);
            }
        }

        ItemStack best = ItemStack.EMPTY;
        long bestCoverage = 0L;
        for (Candidate candidate : available) {
            ItemStack stack = candidate.stack();
            if (!isSafeFallback(stack)) continue;
            long coverage = SaturatingLongMath.multiply(candidate.amount(), burnTime.applyAsInt(stack));
            if (coverage > bestCoverage) {
                bestCoverage = coverage;
                best = stack;
            }
        }
        return best.isEmpty() ? ItemStack.EMPTY : best.copyWithCount(1);
    }

    public static int insertionRoom(ItemStack current, ItemStack candidate, int slotLimit) {
        if (candidate.isEmpty() || slotLimit <= 0) return 0;
        if (!current.isEmpty() && !ItemStack.isSameItemSameTags(current, candidate)) return 0;
        int limit = Math.min(slotLimit, candidate.getMaxStackSize());
        return Math.max(0, limit - current.getCount());
    }

    private static boolean isSafeFallback(ItemStack stack) {
        if (stack.isDamageableItem()) return false;
        if (!stack.getCraftingRemainingItem().isEmpty()) return false;
        return !stack.hasTag();
    }

    private static int burnTime(ItemStack stack) {
        try {
            return ForgeHooks.getBurnTime(stack, null);
        } catch (RuntimeException failure) {
            RSIntegrationMod.LOGGER.warn("[RSI-CrockPot] 燃料检测失败：{}", stack, failure);
            return 0;
        }
    }

    private static String registryId(ItemStack stack) {
        ResourceLocation id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id != null ? id.toString() : "";
    }
}
