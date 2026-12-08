package com.huanghuang.rsintegration.crafting.support;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionUtils;
import net.minecraft.world.item.alchemy.Potions;

import javax.annotation.Nullable;
import java.util.Objects;

/** 共享运行时堆栈身份规则，供预览计数与材料匹配共用。 */
public final class RuntimeStackIdentity {
    private RuntimeStackIdentity() {}

    public static boolean equivalentFragments(ItemStack first, ItemStack second) {
        return matchesRuntimeIdentity(first, second) && matchesRuntimeIdentity(second, first);
    }

    /**
     * Starter/tool loot commonly serializes an otherwise pristine item as
     * {@code {Damage:0,Unbreakable:1}}, while CraftTweaker's strict template
     * contains only {@code {Unbreakable:1}}. Treat those two representations as
     * equal without weakening any other strict NBT ingredient.
     */
    public static boolean nbtMatches(CompoundTag expected, CompoundTag actual, boolean partial) {
        if (isUnbreakable(expected)) {
            if (!isUnbreakable(actual)) return false;
            boolean pristine = isDefaultDamage(expected);
            if (pristine && !isDefaultDamage(actual)) return false;
            expected = expected.copy();
            actual = actual.copy();
            expected.putBoolean("Unbreakable", true);
            actual.putBoolean("Unbreakable", true);
            if (pristine) {
                expected.remove("Damage");
                actual.remove("Damage");
            }
        }
        return partial ? matchesPartialTag(expected, actual)
                : Objects.equals(expected, actual);
    }

    private static boolean matchesPartialTag(CompoundTag expected, CompoundTag actual) {
        if (expected == null || actual == null) return expected == actual;
        for (String key : expected.getAllKeys()) {
            if (!actual.contains(key)) return false;
            Tag expectedValue = expected.get(key);
            Tag actualValue = actual.get(key);
            if ("Unbreakable".equals(key)) {
                if (!(expectedValue instanceof NumericTag expectedNumeric)
                        || !(actualValue instanceof NumericTag actualNumeric)
                        || expectedNumeric.getAsInt() != actualNumeric.getAsInt()) return false;
            } else if (expectedValue instanceof CompoundTag expectedCompound
                    && actualValue instanceof CompoundTag actualCompound) {
                if (!matchesPartialTag(expectedCompound, actualCompound)) return false;
            } else if (!NbtUtils.compareNbt(expectedValue, actualValue, true)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Match a produced stack against a player-selected output template. A
     * pristine unbreakable tool may legitimately retain runtime state such as
     * RepairCost or an item modifier while it is upgraded; that state must not
     * make the final product fall through to storage. Other tagged outputs stay
     * exact. 声明里只带默认伤害（{Damage:0}）时按"不约束运行时数值"处理：锻造、
     * 升级一类的配方会把底材的耐久原样带进产物，实产带着耐久是配方的真实行为，
     * 不能因为声明停在全新状态就判成没能确认完整产物。
     */
    public static boolean matchesProducedOutput(ItemStack expected, ItemStack actual) {
        if (expected == null || actual == null || expected.isEmpty() || actual.isEmpty()
                || expected.getItem() != actual.getItem()) return false;
        if (!expected.hasTag()) return true;
        if (ItemStack.isSameItemSameTags(expected, actual)) return true;
        if (isDefaultDamageOnly(expected.getTag())) return true;
        if (matchesPotionIgnoringPurity(expected, actual)) return true;
        return expected.getMaxDamage() > 0 && isUnbreakable(expected.getTag())
                && nbtMatches(expected.getTag(), actual.getTag(), true);
    }

    /** Compare a concrete stack while preserving semantic equality for pristine tools. */
    public static boolean matchesRuntimeIdentity(ItemStack expected, ItemStack actual) {
        if (expected == null || actual == null || expected.isEmpty() || actual.isEmpty()
                || expected.getItem() != actual.getItem()) return false;
        if (FluidTokenItem.sameIdentity(expected, actual)) return true;
        if (expected.getMaxDamage() > 0 && isUnbreakable(expected.getTag())) {
            return matchesProducedOutput(expected, actual);
        }
        // 与规划键一致：空 CompoundTag 等同于无标签，但仍需检查 Forge 能力数据。
        if (!expected.hasTag() && !actual.hasTag()) return expected.areCapsCompatible(actual);
        return ItemStack.isSameItemSameTags(expected, actual);
    }

    public static boolean isUnbreakable(CompoundTag tag) {
        return tag != null && (tag.contains("Unbreakable", Tag.TAG_BYTE)
                || tag.contains("Unbreakable", Tag.TAG_INT)) && tag.getInt("Unbreakable") != 0;
    }

    public static boolean isDefaultDamage(@Nullable CompoundTag tag) {
        if (tag == null || !tag.contains("Damage")) return true;
        return tag.contains("Damage", Tag.TAG_ANY_NUMERIC)
                && ((NumericTag) tag.get("Damage")).getAsDouble() == 0;
    }

    private static boolean isDefaultDamageOnly(@Nullable CompoundTag tag) {
        return tag != null && tag.size() == 1 && tag.contains("Damage", Tag.TAG_ANY_NUMERIC)
                && isDefaultDamage(tag);
    }

    /** Thirst Was Taken adds a non-brewing "Purity" tag to water bottles. */
    public static boolean matchesWaterBottleIgnoringPurity(ItemStack expected, ItemStack actual) {
        if (expected.isEmpty() || actual.isEmpty()
                || expected.getItem() != actual.getItem()
                || !isVanillaPotionContainer(expected)
                || PotionUtils.getPotion(expected) != Potions.WATER
                || PotionUtils.getPotion(actual) != Potions.WATER) return false;
        if (hasPurity(expected)
                && (!hasPurity(actual) || !Objects.equals(expected.getTag().get("Purity"),
                actual.getTag().get("Purity")))) return false;
        return potionTagsEqualIgnoringPurity(expected.getTag(), actual.getTag());
    }

    /** Match an exact vanilla potion state while ignoring Thirst's non-brewing Purity metadata. */
    public static boolean matchesPotionIgnoringPurity(ItemStack expected, ItemStack actual) {
        if (expected.isEmpty() || actual.isEmpty()
                || expected.getItem() != actual.getItem()
                || !isVanillaPotionContainer(expected)
                || PotionUtils.getPotion(expected) != PotionUtils.getPotion(actual)) return false;
        if (hasPurity(expected)
                && (!hasPurity(actual) || !Objects.equals(expected.getTag().get("Purity"),
                actual.getTag().get("Purity")))) return false;
        return potionTagsEqualIgnoringPurity(expected.getTag(), actual.getTag());
    }

    /**
     * 精确 NBT 比较失败后，仅桥接实际堆栈多出的 Thirst {@code Purity} 元数据。
     * 调用方必须已完成物品类型和普通 NBT 匹配。
     */
    public static boolean matchesPotionPurityBridge(@Nullable CompoundTag expectedTag,
                                                    @Nullable CompoundTag actualTag) {
        if (hasPurity(expectedTag) || !hasPurity(actualTag)) return false;
        return potionTagsEqualIgnoringPurity(expectedTag, actualTag);
    }

    private static boolean hasPurity(ItemStack stack) {
        return hasPurity(stack.getTag());
    }

    private static boolean hasPurity(@Nullable CompoundTag tag) {
        return tag != null && tag.contains("Purity", Tag.TAG_ANY_NUMERIC);
    }

    private static boolean potionTagsEqualIgnoringPurity(@Nullable CompoundTag expectedTag,
                                                         @Nullable CompoundTag actualTag) {
        CompoundTag expectedCopy = expectedTag == null ? null : expectedTag.copy();
        CompoundTag actualCopy = actualTag == null ? null : actualTag.copy();
        if (expectedCopy != null) expectedCopy.remove("Purity");
        if (actualCopy != null) actualCopy.remove("Purity");
        return Objects.equals(expectedCopy, actualCopy);
    }

    private static boolean isVanillaPotionContainer(ItemStack stack) {
        return stack.is(Items.POTION) || stack.is(Items.SPLASH_POTION)
                || stack.is(Items.LINGERING_POTION);
    }

}
