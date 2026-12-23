package com.huanghuang.rsintegration.mods.goety;

import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;

/** 诡厄遗物黄金之书与背包被动书籍的共振盘扫描协作者。 */
public final class GoldenBookResonance {
    private static final ResourceLocation PATCHOULI_GUIDE_BOOK_ID =
            ResourceLocation.fromNamespaceAndPath("patchouli", "guide_book");
    private static final String PATCHOULI_BOOK_KEY = "patchouli:book";

    private GoldenBookResonance() {}

    record BookKey(Item item, String variant) {}

    /** 与 GoldenBookPassives.key 保持一致：帕秋莉指南书按 patchouli:book 区分，其余按物品区分。 */
    static BookKey keyOf(ItemStack stack) {
        Item item = stack.getItem();
        String variant = "";
        if (stack.hasTag() && PATCHOULI_GUIDE_BOOK_ID.equals(BuiltInRegistries.ITEM.getKey(item))) {
            variant = stack.getTag().getString(PATCHOULI_BOOK_KEY);
        }
        return new BookKey(item, variant);
    }

    /** 将共振盘中的黄金之书追加到有效载体列表；无匹配时直接返回原列表避免额外分配。 */
    public static List<ItemStack> appendCarriers(List<ItemStack> existing,
                                                 List<ResonanceStorageView> views,
                                                 Predicate<ItemStack> isCarrier) {
        List<ItemStack> merged = null;
        for (ResonanceStorageView view : views) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (stack.isEmpty() || !isCarrier.test(stack)) continue;
                if (merged == null) {
                    merged = new ArrayList<>(existing.size() + 2);
                    merged.addAll(existing);
                }
                merged.add(stack.copy());
            }
        }
        return merged != null ? merged : existing;
    }

    /** 将共振盘中直接存放的匹配书籍按 BookKey 去重并入结果集；无新增时返回原集合。 */
    public static Set<ItemStack> mergeMatchingBooks(Set<ItemStack> existing,
                                                    List<ResonanceStorageView> views,
                                                    Predicate<ItemStack> predicate) {
        Set<BookKey> seen = null;
        Set<ItemStack> merged = null;
        for (ResonanceStorageView view : views) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (stack.isEmpty() || !predicate.test(stack)) continue;
                if (seen == null) {
                    seen = new HashSet<>(Math.max(8, existing.size() * 2));
                    for (ItemStack item : existing) {
                        if (!item.isEmpty()) seen.add(keyOf(item));
                    }
                }
                if (!seen.add(keyOf(stack))) continue;
                if (merged == null) {
                    merged = new LinkedHashSet<>(existing);
                }
                merged.add(stack.copy());
            }
        }
        return merged != null ? merged : existing;
    }

    /** 在共振盘中查找首本满足条件的书籍副本。 */
    public static ItemStack findFirstMatching(List<ResonanceStorageView> views,
                                              Predicate<ItemStack> predicate) {
        for (ResonanceStorageView view : views) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (!stack.isEmpty() && predicate.test(stack)) return stack.copy();
            }
        }
        return ItemStack.EMPTY;
    }

    /** 合并共振盘中黄金之书的藏书幸运计数，取最大值。 */
    public static int maxLuckCount(int existingMax,
                                   List<ResonanceStorageView> views,
                                   ToIntFunction<ItemStack> bonusCounter) {
        int max = existingMax;
        for (ResonanceStorageView view : views) {
            for (ResonanceStorageView.StoredStack stored : view.storedStacks()) {
                ItemStack stack = stored.stack();
                if (!stack.isEmpty()) {
                    max = Math.max(max, bonusCounter.applyAsInt(stack));
                }
            }
        }
        return max;
    }
}
