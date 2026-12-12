package com.huanghuang.rsintegration.feature.resonance.bridge;

import net.minecraft.world.item.ItemStack;

import java.util.List;

/** 服务端同步的共振盘客户端缓存，供资源提示和 TaCZ 换弹预检查使用。 */
public final class ClientDiskData {
    private static final int POWDER_SNOW_BUCKET = 1;

    private static int gemCount;
    private static int lycheeCatalystMask;
    private static int abilityMask;
    private static long revision = -1L;
    private static List<ItemStack> taczAmmo = List.of();
    private static boolean experienceWand;
    private static boolean normalArrow;
    private static int goldenCardMask;

    private ClientDiskData() {}

    public static int getGemCount() {
        return gemCount;
    }

    public static void setGemCount(int count) {
        gemCount = count;
    }

    public static boolean hasPowderSnowBucket() {
        return hasLycheeCatalyst(POWDER_SNOW_BUCKET);
    }

    public static boolean hasLycheeCatalyst(int requiredMask) {
        return hasCatalyst(requiredMask);
    }

    public static boolean hasCatalyst(int requiredMask) {
        return requiredMask != 0 && (lycheeCatalystMask & requiredMask) == requiredMask;
    }

    public static int lycheeCatalystMask() {
        return lycheeCatalystMask;
    }

    public static boolean hasAbility(int ability) {
        return (abilityMask & ability) == ability;
    }

    public static int abilityMask() {
        return abilityMask;
    }

    public static long revision() {
        return revision;
    }

    public static boolean hasExperienceWand() {
        return experienceWand;
    }

    public static boolean hasNormalArrow() {
        return normalArrow;
    }

    public static void apply(int count, int catalystMask, int newAbilityMask,
                             long newRevision) {
        apply(count, catalystMask, newAbilityMask, newRevision, List.of());
    }

    public static List<ItemStack> getTaczAmmo() {
        return taczAmmo.stream().map(ItemStack::copy).toList();
    }

    public static void apply(int count, int catalystMask, int newAbilityMask,
                             long newRevision, List<ItemStack> ammo) {
        apply(count, catalystMask, newAbilityMask, newRevision, ammo, false);
    }

    public static void apply(int count, int catalystMask, int newAbilityMask,
                             long newRevision, List<ItemStack> ammo, boolean hasExperienceWand) {
        apply(count, catalystMask, newAbilityMask, newRevision, ammo, hasExperienceWand, false);
    }

    public static int goldenCardMask() {
        return goldenCardMask;
    }

    public static void apply(int count, int catalystMask, int newAbilityMask,
                             long newRevision, List<ItemStack> ammo,
                             boolean hasExperienceWand, boolean hasNormalArrow) {
        apply(count, catalystMask, newAbilityMask, newRevision, ammo, hasExperienceWand, hasNormalArrow, 0);
    }

    public static void apply(int count, int catalystMask, int newAbilityMask,
                             long newRevision, List<ItemStack> ammo,
                             boolean hasExperienceWand, boolean hasNormalArrow, int newGoldenCardMask) {
        if (newRevision < revision) return;
        gemCount = count;
        lycheeCatalystMask = catalystMask;
        abilityMask = newAbilityMask;
        revision = newRevision;
        taczAmmo = ammo.stream().map(ItemStack::copy).toList();
        experienceWand = hasExperienceWand;
        normalArrow = hasNormalArrow;
        goldenCardMask = newGoldenCardMask;
    }

    public static void clear() {
        gemCount = 0;
        lycheeCatalystMask = 0;
        abilityMask = 0;
        revision = -1L;
        taczAmmo = List.of();
        experienceWand = false;
        normalArrow = false;
        goldenCardMask = 0;
    }
}
