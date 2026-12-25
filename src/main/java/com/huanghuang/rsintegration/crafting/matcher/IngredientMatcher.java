package com.huanghuang.rsintegration.crafting.matcher;


import java.util.List;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.CanonicalNbt;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.support.RuntimeStackIdentity;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.common.crafting.PartialNBTIngredient;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.PotionItem;

/** Shared ingredient matching for stateful items whose semantic state may use
 * different numeric NBT tag types across CraftTweaker and the owning mod. */
public final class IngredientMatcher {
    private static final ResourceLocation EARTH_HEART =
            new ResourceLocation("enigmaticlegacy", "earth_heart");
    private static final ResourceLocation IRON_SPELL_SCROLL =
            new ResourceLocation("irons_spellbooks", "scroll");
    private static final ClassValue<Boolean> POTION_CONTAINER_ITEM = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return PotionItem.class.isAssignableFrom(type);
        }
    };

    private IngredientMatcher() {}

    /** 由外部系统验证的匹配器，不适用 RSI 的物品语义补偿。 */
    public interface AuthoritativePredicate {
        /**
         * 若该谓词只可能接受固定集合内的物品类型，返回非空集合以缩小规划与提取扫描范围；
         * 返回 {@code null} 表示可能接受任意物品（如物品过滤器），必须全量扫描。
         */
        @Nullable
        default Set<Item> candidateItemTypes() {
            return null;
        }
    }

    public static boolean hasCompleteItemList(Ingredient ingredient) {
        Class<?> type = ingredient.getClass();
        if (ingredient instanceof CompoundIngredient compound) {
            // 任选配方的清单只有在每个子条件都能完整列出物品时才可靠。
            for (Ingredient child : compound.getChildren()) {
                if (!hasCompleteItemList(child)) return false;
            }
            return true;
        }
        return type == Ingredient.class || type == StrictNBTIngredient.class
                || type == PartialNBTIngredient.class;
    }

    /** Null means the predicate may match outside its display items; never filter those ingredients. */
    public static Set<Item> itemTypesForMatching(Ingredient ingredient) {
        if (ingredient instanceof AuthoritativePredicate predicate) {
            return predicate.candidateItemTypes();
        }
        if (!hasCompleteItemList(ingredient)) return null;
        ItemStack[] templates = ingredient.getItems();
        if (templates.length == 1) {
            return templates[0].isEmpty() ? Set.of() : Set.of(templates[0].getItem());
        }
        Set<Item> types = new HashSet<>();
        for (ItemStack template : templates) {
            if (!template.isEmpty()) types.add(template.getItem());
        }
        return Set.copyOf(types);
    }

    /** A single unknown predicate requires the complete inventory candidate set. */
    public static Set<Item> itemTypesForAll(Iterable<Ingredient> ingredients) {
        Set<Item> types = new HashSet<>();
        try {
            for (Ingredient ingredient : ingredients) {
                Set<Item> candidates = itemTypesForMatching(ingredient);
                if (candidates == null) return null;
                types.addAll(candidates);
            }
        } catch (RuntimeException | LinkageError failure) {
            return null;
        }
        return Set.copyOf(types);
    }

    /**
     * Match a graph material without losing state that cannot be reconstructed as
     * a fully initialized mod ItemStack (notably SlashBlade capability state).
     */
    public static boolean test(Ingredient ingredient, MaterialKey actual) {
        Objects.requireNonNull(actual, "actual");
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (test(child, actual)) return true;
            }
            return false;
        }
        if (ingredient instanceof AuthoritativePredicate) return ingredient.test(actual.toStack(1));
        // 执行图节点校验最常见路径：StrictNBTIngredient 与 MaterialKey 直接比对，避免每次构造 ItemStack 与拷贝 NBT。
        if (ingredient.getClass() == StrictNBTIngredient.class) {
            ItemStack[] items = ingredient.getItems();
            if (items.length == 1) {
                ItemStack template = items[0];
                if (template.getItem() != actual.item()) return false;
                if (template.areCapsCompatible((CapabilityDispatcher) null)) {
                    String actualTagSnbt = actual.tag();
                    CompoundTag templateTag = template.getTag();
                    if (actualTagSnbt == null && (templateTag == null || templateTag.isEmpty())) {
                        return true;
                    }
                    if (actualTagSnbt != null && templateTag != null && !templateTag.isEmpty()) {
                        CompoundTag actualTag = CanonicalNbt.readOnlyTag(actualTagSnbt);
                        if (actualTag != null && actualTag.equals(templateTag)) return true;
                    }
                }
            }
        }
        return test(ingredient, actual.toStack(1))
                || CustomMatchHooks.matchesIngredientKey(ingredient, actual);
    }

    public static boolean test(Ingredient ingredient, StackKey actual) {
        Objects.requireNonNull(actual, "actual");
        return test(ingredient, new MaterialKey(actual.item(), actual.tag()));
    }

    public static boolean test(Ingredient ingredient, ItemStack actual) {
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (test(child, actual)) return true;
            }
            return false;
        }
        if (ingredient instanceof AuthoritativePredicate) return ingredient.test(actual);
        // 普通原版 Ingredient（占 95%+ 配方）仅按物品类型匹配，永不要求 NBT，可直接 O(1) 调用原生 test()。
        if (ingredient.getClass() == Ingredient.class) {
            return ingredient.test(actual);
        }
        if (actual == null || actual.isEmpty()) return ingredient.test(actual);

        Item actualItem = actual.getItem();
        boolean checkWater = POTION_CONTAINER_ITEM.get(actualItem.getClass());
        boolean checkScroll = !checkWater && actual.hasTag() && isIronSpellScroll(actualItem);
        boolean checkTool = actual.getMaxDamage() > 0;
        boolean statefulTool = false;
        if (checkWater || checkScroll || checkTool) {
            for (ItemStack template : ingredient.getItems()) {
                if (template.getItem() != actualItem) continue;
                if (checkWater && matchesWaterBottleIgnoringPurity(template, actual)) return true;
                if (checkScroll && matchesSpellScrollSemantics(template, actual)) return true;
                if (checkTool && template.getMaxDamage() > 0
                        && RuntimeStackIdentity.isUnbreakable(template.getTag()) && requiresNbt(ingredient)) {
                    statefulTool = true;
                    if (!RuntimeStackIdentity.isUnbreakable(actual.getTag())) continue;
                    if (RuntimeStackIdentity.isDefaultDamage(template.getTag()) && !RuntimeStackIdentity.isDefaultDamage(actual.getTag())) continue;
                    ItemStack normalized = actual.copy();
                    CompoundTag tag = normalized.getTag();
                    tag.put("Unbreakable", template.getTag().get("Unbreakable").copy());
                    if (RuntimeStackIdentity.isDefaultDamage(template.getTag()) && RuntimeStackIdentity.isDefaultDamage(tag)) {
                        if (template.getTag().contains("Damage")) {
                            tag.put("Damage", template.getTag().get("Damage").copy());
                        } else {
                            tag.remove("Damage");
                        }
                    }
                    if (ingredient.test(normalized)) return true;
                    if (nbtMatches(template.getTag(), actual.getTag(), true)) return true;
                }
            }
        }
        if (statefulTool) return false;
        if (ingredient.test(actual)) return true;
        if (checkTool && matchesTaglessPristineTool(ingredient, actual)) return true;
        if (!actual.hasTag() || !EARTH_HEART.equals(ForgeRegistries.ITEMS.getKey(actualItem))) {
            return false;
        }
        // CraftTweaker's `.withTag({isTainted: 1})` may serialize the template as
        // IntTag while Enigmatic Legacy writes its ITaintable flag as ByteTag.
        // Strict NBT comparison rejects that representation mismatch even though
        // both mean true. Scope the semantic bridge to this one documented state.
        if (!actual.getTag().getBoolean("isTainted")) return false;
        for (ItemStack template : ingredient.getItems()) {
            if (template.isEmpty() || template.getItem() != actualItem || template.getTag() == null) continue;
            if (template.getTag().contains("isTainted")
                    && template.getTag().getBoolean("isTainted")) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIronSpellScroll(Item item) {
        return IRON_SPELL_SCROLL.equals(ForgeRegistries.ITEMS.getKey(item));
    }

    /**
     * Some machine ingredients implement a tagless item predicate by delegating
     * to a strict stack comparison. Runtime metadata on a pristine unbreakable
     * tool must not make that ordinary item ingredient reject the tool.
     */
    private static boolean matchesTaglessPristineTool(Ingredient ingredient, ItemStack actual) {
        if (actual.isEmpty() || actual.getMaxDamage() <= 0 || !RuntimeStackIdentity.isUnbreakable(actual.getTag())
                || !RuntimeStackIdentity.isDefaultDamage(actual.getTag()) || requiresNbt(ingredient)) return false;
        for (ItemStack template : ingredient.getItems()) {
            if (template.isEmpty() || template.getItem() != actual.getItem()
                    || template.hasTag()) continue;
            try {
                if (ingredient.test(new ItemStack(template.getItem()))) return true;
            } catch (RuntimeException | LinkageError ignored) {
                return false;
            }
        }
        return false;
    }

    public static boolean nbtMatches(CompoundTag expected, CompoundTag actual, boolean partial) {
        return RuntimeStackIdentity.nbtMatches(expected, actual, partial);
    }

    public static boolean matchesProducedOutput(ItemStack expected, ItemStack actual) {
        return RuntimeStackIdentity.matchesProducedOutput(expected, actual);
    }

    public static boolean matchesRuntimeIdentity(ItemStack expected, ItemStack actual) {
        return RuntimeStackIdentity.matchesRuntimeIdentity(expected, actual);
    }

    public static boolean matchesWaterBottleIgnoringPurity(ItemStack expected, ItemStack actual) {
        return RuntimeStackIdentity.matchesWaterBottleIgnoringPurity(expected, actual);
    }

    public static boolean matchesPotionIgnoringPurity(ItemStack expected, ItemStack actual) {
        return RuntimeStackIdentity.matchesPotionIgnoringPurity(expected, actual);
    }

    public static boolean matchesPotionPurityBridge(@Nullable CompoundTag expectedTag, @Nullable CompoundTag actualTag) {
        return RuntimeStackIdentity.matchesPotionPurityBridge(expectedTag, actualTag);
    }

    /** Iron 3.15 rewrote scroll-container NBT while retaining spell identity. */
    private static boolean matchesSpellScrollSemantics(ItemStack expected, ItemStack actual) {
        if (expected == null || actual == null || expected.isEmpty() || actual.isEmpty()
                || expected.getItem() != actual.getItem()) return false;
        ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(expected.getItem());
        if (!IRON_SPELL_SCROLL.equals(itemId)) return false;
        return CustomMatchHooks.matchesEquivalentItem(expected, actual);
    }

    /**
     * Returns whether this ingredient actually rejects tagless stacks of every
     * displayed item. A tagged display stack alone does not imply strict NBT:
     * vanilla {@link Ingredient} compares only the item, even when it was built
     * from an ItemStack carrying damage or other tags.
     */
    public static boolean requiresNbt(Ingredient ingredient) {
        if (ingredient instanceof StrictNBTIngredient || ingredient instanceof PartialNBTIngredient) return true;
        if (ingredient instanceof CompoundIngredient compound) {
            for (Ingredient child : compound.getChildren()) {
                if (requiresNbt(child)) return true;
            }
            return false;
        }
        boolean hasTaggedCandidate = false;
        for (ItemStack candidate : ingredient.getItems()) {
            if (candidate.isEmpty()) continue;
            hasTaggedCandidate |= candidate.hasTag();
            try {
                if (ingredient.test(new ItemStack(candidate.getItem()))) return false;
            } catch (RuntimeException ignored) {
                // Some modded ingredients assume their probe already contains
                // capability/NBT state. Treat an invalid tagless probe as a
                // rejection instead of allowing third-party code to crash the
                // planning tick.
            }
        }
        return hasTaggedCandidate;
    }

    public static int remainderExecutions(ItemStack remainder, List<IngredientSpec> specs,
                                          int executions) {
        for (IngredientSpec spec : specs) {
            if (spec.role() == DemandRole.CATALYST
                    && test(spec.ingredient(), remainder)) {
                return 1;
            }
        }
        return Math.max(1, executions);
    }
}
