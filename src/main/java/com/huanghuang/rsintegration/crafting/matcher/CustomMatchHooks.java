package com.huanghuang.rsintegration.crafting.matcher;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** 特殊物品等价、二级索引键与原料匹配扩展点。 */
public final class CustomMatchHooks {
    private static final List<BiPredicate<ItemStack, ItemStack>> EQUIVALENCES = new CopyOnWriteArrayList<>();
    private static final List<Function<ItemStack, Object>> OUTPUT_KEYS = new CopyOnWriteArrayList<>();
    private static final List<BiPredicate<Ingredient, MaterialKey>> INGREDIENT_MATCHERS = new CopyOnWriteArrayList<>();

    private CustomMatchHooks() {}

    public static void registerItemEquivalence(BiPredicate<ItemStack, ItemStack> equivalence) {
        Objects.requireNonNull(equivalence, "equivalence");
        if (!EQUIVALENCES.contains(equivalence)) EQUIVALENCES.add(equivalence);
    }

    public static void registerCustomOutputKey(Function<ItemStack, Object> keyExtractor) {
        Objects.requireNonNull(keyExtractor, "keyExtractor");
        if (!OUTPUT_KEYS.contains(keyExtractor)) OUTPUT_KEYS.add(keyExtractor);
    }

    public static void registerIngredientKeyMatcher(BiPredicate<Ingredient, MaterialKey> matcher) {
        Objects.requireNonNull(matcher, "matcher");
        if (!INGREDIENT_MATCHERS.contains(matcher)) INGREDIENT_MATCHERS.add(matcher);
    }

    public static boolean matchesEquivalentItem(ItemStack expected, ItemStack actual) {
        for (int i = 0, n = EQUIVALENCES.size(); i < n; i++) {
            try {
                if (EQUIVALENCES.get(i).test(expected, actual)) return true;
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
        return false;
    }

    @Nullable
    public static Object customOutputKey(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return null;
        for (int i = 0, n = OUTPUT_KEYS.size(); i < n; i++) {
            try {
                Object key = OUTPUT_KEYS.get(i).apply(stack);
                if (key != null) return key;
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
        return null;
    }

    public static boolean matchesIngredientKey(Ingredient ingredient, MaterialKey actual) {
        for (int i = 0, n = INGREDIENT_MATCHERS.size(); i < n; i++) {
            try {
                if (INGREDIENT_MATCHERS.get(i).test(ingredient, actual)) return true;
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
        return false;
    }
}
