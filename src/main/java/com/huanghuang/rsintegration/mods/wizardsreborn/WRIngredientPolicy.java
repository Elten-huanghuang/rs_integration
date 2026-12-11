package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.recipe.RecipeIngredientHooks;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 保留巫师重生配方的水晶筛选与隐式材料约定。 */
public final class WRIngredientPolicy {
    static {
        register();
    }

    public static void register() {
        RecipeIngredientHooks.registerIngredientFilter(WRIngredientPolicy::filterWRCrystal);
    }

    private WRIngredientPolicy() {}

    /** 过滤 WR 仪式/注魔中作为催化剂的水晶，并为奥术迭代器附魔配方补上隐式中心书。 */
    public static List<Ingredient> filterWRCrystal(Object recipe, List<Ingredient> ingredients) {
        String className = recipe.getClass().getName();
        boolean isWR = className.startsWith("mod.maxbogomol.wizards_reborn.");
        if (!isWR) return ingredients;

        // 灵知结晶器里的碎裂水晶是真实消耗材料，不能过滤。
        if (className.endsWith("WissenCrystallizerRecipe")) return ingredients;

        // 奥术迭代器的水晶作为消耗品放在基座上；附魔配方隐式需要中心槽的一本书。
        if (className.endsWith("ArcaneIteratorRecipe")) {
            if (isArcaneIteratorEnchantRecipe(recipe)) {
                List<Ingredient> withBook = new ArrayList<>(ingredients.size() + 1);
                withBook.add(Ingredient.of(new ItemStack(Items.BOOK)));
                withBook.addAll(ingredients);
                RsiCore.LOGGER.debug("[RSI] filterWRCrystal: ArcaneIteratorRecipe enchant — prepended center book, {} → {} ingredients",
                        ingredients.size(), withBook.size());
                return withBook;
            }
            RsiCore.LOGGER.debug("[RSI] filterWRCrystal: ArcaneIteratorRecipe — keeping all {} ingredients (crystal goes on pedestal)",
                    ingredients.size());
            return ingredients;
        }

        Set<Item> crystalItems = new HashSet<>();
        Object ritual = null;
        Method getCrystalType = null;
        try {
            Method getRitual = Reflect.findMethod(
                    recipe.getClass(), "getRitual", new Class<?>[0]);
            if (getRitual != null) {
                ritual = getRitual.invoke(recipe);
                if (ritual != null) {
                    getCrystalType = Reflect.findMethod(ritual.getClass(),
                            "getCrystalType", new Class<?>[]{ItemStack.class});
                }
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] WR ritual access failed", e);
        }

        if (getCrystalType != null && ritual != null) {
            for (Ingredient ing : ingredients) {
                for (ItemStack is : ing.getItems()) {
                    try {
                        Object ct = getCrystalType.invoke(ritual, is);
                        if (ct != null) {
                            crystalItems.add(is.getItem());
                        }
                    } catch (Exception e) {
                        RsiCore.LOGGER.warn("[RSI] Crystal type detection failed", e);
                    }
                }
            }
        }

        if (crystalItems.isEmpty()) {
            try {
                Class<?> handlerClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.api.crystal.CrystalHandler");
                Method getItems = handlerClass.getMethod("getItems");
                @SuppressWarnings("unchecked")
                ArrayList<Item> registered = (ArrayList<Item>) getItems.invoke(null);
                if (registered != null) {
                    crystalItems.addAll(registered);
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] CrystalHandler.getItems failed", e);
            }
        }

        if (crystalItems.isEmpty()) {
            try {
                Class<?> crystalItemClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.CrystalItem");
                Class<?> fracturedClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.FracturedCrystalItem");
                Class<?> precisionClass = Class.forName(
                        "mod.maxbogomol.wizards_reborn.common.item.PrecisionCrystalItem");
                for (Ingredient ing : ingredients) {
                    for (ItemStack is : ing.getItems()) {
                        Item item = is.getItem();
                        if (crystalItemClass.isInstance(item)
                                || fracturedClass.isInstance(item)
                                || precisionClass.isInstance(item)) {
                            crystalItems.add(item);
                        }
                    }
                }
            } catch (Exception e) {
                RsiCore.LOGGER.warn("[RSI] WR crystal class detection failed", e);
            }
        }

        if (crystalItems.isEmpty()) {
            RsiCore.LOGGER.debug("[RSI] filterWRCrystal: no crystal items identified for recipe class {}, returning {} unfiltered ingredients",
                    className, ingredients.size());
            return normalizeWRCrystalInfusionIngredients(recipe, ingredients);
        }

        List<Ingredient> filtered = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            boolean isCrystal = false;
            for (ItemStack is : ing.getItems()) {
                if (crystalItems.contains(is.getItem())) { isCrystal = true; break; }
            }
            if (!isCrystal) filtered.add(ing);
        }
        filtered = normalizeWRCrystalInfusionIngredients(recipe, filtered);
        RsiCore.LOGGER.debug("[RSI] filterWRCrystal: recipe={}, removed {} crystal ingredient(s), kept {} material ingredient(s)",
                className, ingredients.size() - filtered.size(), filtered.size());
        return filtered;
    }

    /** 金冠注魔接受任意耐久/NBT 的 tarnished_helmet，规范化为按物品匹配。 */
    private static List<Ingredient> normalizeWRCrystalInfusionIngredients(
            Object recipe, List<Ingredient> ingredients) {
        if (!(recipe instanceof Recipe<?> r)
                || !isNbtInsensitiveWRCrystalInfusion(r.getId(), null)) {
            return ingredients;
        }

        List<Ingredient> normalized = new ArrayList<>(ingredients.size());
        boolean changed = false;
        for (Ingredient ingredient : ingredients) {
            ItemStack[] candidates = ingredient.getItems();
            Item targetItem = null;
            boolean targetOnly = candidates.length > 0;
            for (ItemStack candidate : candidates) {
                ResourceLocation itemId = candidate.isEmpty() ? null
                        : ForgeRegistries.ITEMS
                                .getKey(candidate.getItem());
                if (candidate.isEmpty()
                        || !isNbtInsensitiveWRCrystalInfusion(r.getId(), itemId)) {
                    targetOnly = false;
                    break;
                }
                targetItem = candidate.getItem();
            }
            if (targetOnly && targetItem != null) {
                normalized.add(Ingredient.of(targetItem));
                changed = true;
                continue;
            }
            normalized.add(ingredient);
        }
        if (changed) {
            RsiCore.LOGGER.debug(
                    "[RSI] Crystal Infusion {}: normalized tarnished helmet ingredient to ignore NBT",
                    r.getId());
        }
        return changed ? normalized : ingredients;
    }

    static boolean isNbtInsensitiveWRCrystalInfusion(@Nullable ResourceLocation recipeId,
                                                      @Nullable ResourceLocation itemId) {
        return recipeId != null
                && new ResourceLocation("wizards_reborn", "crystal_infusion/irons_spellbooks_gold_crown")
                        .equals(recipeId)
                && (itemId == null
                    || new ResourceLocation("irons_spellbooks", "tarnished_helmet").equals(itemId));
    }

    /** 判断是否为需要隐式中心书的奥术迭代器附魔配方。 */
    private static boolean isArcaneIteratorEnchantRecipe(Object recipe) {
        try {
            Method hasEnch = Reflect.findMethod(
                    recipe.getClass(), "hasEnchantment", new Class<?>[0]);
            if (hasEnch != null && (boolean) hasEnch.invoke(recipe)) return true;
            Method hasArcane = Reflect.findMethod(
                    recipe.getClass(), "hasArcaneEnchantment", new Class<?>[0]);
            if (hasArcane != null && (boolean) hasArcane.invoke(recipe)) return true;
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] ArcaneIterator enchant probe failed", e);
        }
        return false;
    }
}
