package com.huanghuang.rsintegration.mods.forbidden;

import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.recipe.model.RecipeCatalogEntry;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs.Capture;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;

/** 从禁忌仪式注册表按条采集。 */
final class FaVirtualRecipeSource {
    private FaVirtualRecipeSource() {}

    private static volatile boolean faAvailable;
    private static volatile ResourceKey<?> faRitualKey;
    private static volatile Class<?> faCreateItemResultClass;
    private static volatile Class<?> faUpgradeTierResultClass;
    private static volatile Method faSetTierOnStack;
    private static volatile Item faForgeBlockItem;

    private static synchronized void probeFaClasses() {
        if (faAvailable) return;
        try {
            Class<?> faRegistries = Class.forName(
                    "com.stal111.forbidden_arcanus.core.registry.FARegistries");
            Field f = faRegistries.getField("RITUAL");
            f.setAccessible(true);
            faRitualKey = (ResourceKey<?>) f.get(null);
            faCreateItemResultClass = Class.forName(
                    "com.stal111.forbidden_arcanus.common.block.entity.forge.ritual.result.CreateItemResult");
            faUpgradeTierResultClass = Class.forName(
                    "com.stal111.forbidden_arcanus.common.block.entity.forge.ritual.result.UpgradeTierResult");
            faAvailable = true;
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RecipeIndex] FA classes not available", e);
            faAvailable = false;
        }
    }

    /** 按原生 JEI 的方式，用 {@code setTierOnStack} 将升级等级写入锻炉物品。 */
    private static ItemStack makeUpgradeOutput(int upgradedTier) {
        try {
            if (faForgeBlockItem == null) {
                Block block = ForgeRegistries.BLOCKS.getValue(
                        new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                if (block == null) return ItemStack.EMPTY;
                faForgeBlockItem = block.asItem();
            }
            if (faSetTierOnStack == null) {
                Class<?> hfbClass = Class.forName(
                        "com.stal111.forbidden_arcanus.common.block.HephaestusForgeBlock");
                faSetTierOnStack = Reflect.findMethod(hfbClass, "setTierOnStack",
                        new Class<?>[]{ItemStack.class, int.class});
            }
            if (faSetTierOnStack == null) return ItemStack.EMPTY;
            ItemStack stack = new ItemStack(faForgeBlockItem);
            return (ItemStack) faSetTierOnStack.invoke(null, stack, upgradedTier);
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RecipeIndex] FA upgrade output failed", e);
            return ItemStack.EMPTY;
        }
    }

    /** 获取 {@code result()} 为空或产物类型未知时的仪式兜底产物。 */
    private static ItemStack fallbackOutput(Object ritual, ResourceLocation id) {
        try {
            var m = Reflect.findMethod(ritual.getClass(), "mainIngredient", new Class<?>[0]);
            if (m == null) return ItemStack.EMPTY;
            Object main = m.invoke(ritual);
            if (main instanceof Ingredient ing && !ing.isEmpty()) {
                ItemStack[] items = ing.getItems();
                if (items.length > 0 && !items[0].isEmpty()) {
                    RsiCore.LOGGER.debug("[RecipeIndex] FA fallback output for {}: {}",
                            id, ItemStackUtils.registryId(items[0]));
                    return items[0].copy();
                }
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RecipeIndex] FA fallback output failed for {}", id, e);
        }
        return ItemStack.EMPTY;
    }

    @SuppressWarnings("unchecked")
    static VirtualRecipeCatalogs.Work open(Capture capture) {
        probeFaClasses();
        if (!faAvailable || faRitualKey == null) return budget -> true;
        Registry<Object> registry = capture.level().registryAccess().registryOrThrow(
                (ResourceKey<? extends Registry<Object>>) (Object) faRitualKey);
        return VirtualRecipeCatalogs.entries(() -> registry.entrySet().iterator(), entry -> {
            ResourceLocation id = entry.getKey().location();
            Object ritual = entry.getValue();
            if (ritual == null || !capture.seen().add(id)) return;
            indexRitual(capture, id, ritual);
        });
    }

    private static void indexRitual(Capture capture, ResourceLocation id, Object ritual) {
        try {
            Method getResult = Reflect.findMethod(ritual.getClass(),
                    "result", new Class<?>[0]);
            Object result = getResult != null ? getResult.invoke(ritual) : null;

            ItemStack output = ItemStack.EMPTY;
            boolean createsItem = result != null && faCreateItemResultClass.isInstance(result);
            if (createsItem) {
                Method getStack = Reflect.findMethod(result.getClass(),
                        "getResult", new Class<?>[0]);
                if (getStack != null) {
                    Object s = getStack.invoke(result);
                    if (s instanceof ItemStack st && !st.isEmpty())
                        output = st;
                }
            } else if (result != null && faUpgradeTierResultClass != null
                    && faUpgradeTierResultClass.isInstance(result)) {
                int from = 0, to = 0;
                try {
                    Method getFrom = Reflect.findMethod(result.getClass(), "getRequiredTier", new Class<?>[0]);
                    Method getTo = Reflect.findMethod(result.getClass(), "getUpgradedTier", new Class<?>[0]);
                    if (getFrom != null) from = (int) getFrom.invoke(result);
                    if (getTo != null) to = (int) getTo.invoke(result);
                } catch (Exception e) { RsiCore.LOGGER.debug("[RecipeIndex] tier read failed", e); }
                output = makeUpgradeOutput(to);
                if (output.isEmpty()) return;
                FaRitualWrapper wrapper = new FaRitualWrapper(id, ritual, output, from, to);
                RecipeCatalogEntry entryObj = new RecipeCatalogEntry(wrapper, ModType.byId(ModIds.FORBIDDEN_ARCANUS),
                        new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
                capture.entries().computeIfAbsent(output.getItem(),
                        k -> new ArrayList<>()).add(entryObj);
                return;
            }

            // 原地修改物品的仪式可能没有显式产物，取主材料的首个匹配物品兜底。
            boolean fixedOutput = createsItem && !output.isEmpty();
            if (output.isEmpty()) {
                output = fallbackOutput(ritual, id);
            }
            if (output.isEmpty()) return;

            FaRitualWrapper wrapper = new FaRitualWrapper(id, ritual, output);
            RecipeCatalogEntry entryObj = new RecipeCatalogEntry(wrapper, ModType.byId(ModIds.FORBIDDEN_ARCANUS),
                    new ResourceLocation(ModIds.FORBIDDEN_ARCANUS, "hephaestus_forge"));
            if (fixedOutput) {
                capture.addDeterministicEntry(entryObj, output);
            } else {
                capture.entries().computeIfAbsent(output.getItem(), k -> new ArrayList<>()).add(entryObj);
            }
        } catch (Exception failure) {
            RsiCore.LOGGER.debug("[RecipeIndex] 无法索引禁忌仪式 {}", id, failure);
        }
    }
}
