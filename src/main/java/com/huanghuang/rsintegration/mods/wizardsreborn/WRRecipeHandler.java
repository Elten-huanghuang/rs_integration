package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.crafting.recipe.ReflectiveRecipeIngredients;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import com.huanghuang.rsintegration.ModType;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentInstance;
import net.minecraft.resources.ResourceLocation;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

public final class WRRecipeHandler extends AbstractRecipeHandler {

    static {
        registerRecipePrefixes(WRRecipeHandler.class, "mod.maxbogomol.wizards_reborn.");
    }

    @Override
    public ModType modType() { return ModType.byId("wizards_reborn"); }

    @Override
    public int claimPriority() {
        return CLAIM_PRIORITY_MOD_FAMILY;
    }

    @Override
    public boolean cacheByRecipeClass() {
        // CraftTweaker 可用同一配方类包装多种机器；识别时还要看配方 ID。
        return false;
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        // 香炉没有执行器；结晶仪式是迭代器配方引用的数据，不能独立投料。
        String kind = recipe.getClass().getSimpleName();
        if (kind.equals("CenserRecipe") || kind.equals("CrystalRitualRecipe")) return false;
        return isArcaneWorkbenchRecipeId(recipe) || super.canHandle(recipe);
    }

    /** 用配方 ID 识别被脚本包装的奥术工作台配方。 */
    public static boolean isArcaneWorkbenchRecipeId(Recipe<?> recipe) {
        return recipe != null && isArcaneWorkbenchRecipeId(recipe.getId());
    }

    public static boolean isArcaneWorkbenchRecipeId(ResourceLocation id) {
        return id != null && "wizards_reborn".equals(id.getNamespace())
                && id.getPath().startsWith("arcane_workbench/");
    }

    @Override
    public boolean supportsBackgroundPlanning(Recipe<?> recipe) {
        // 固定产物可用作递归供给；逐级附魔和继承 NBT 的结晶仍依赖实物。
        return recipe.getClass().getName().endsWith("ArcaneWorkbenchRecipe")
                || isArcaneWorkbenchRecipeId(recipe)
                || recipe.getClass().getSimpleName().equals("CrystalInfusionRecipe")
                || hasStaticCrystallizerOutput(recipe)
                || hasStaticIteratorOutput(recipe);
    }

    @Override
    public boolean hasRuntimeDependentPrimaryNbt(Recipe<?> recipe) {
        return isCrystallizer(recipe) && !hasStaticCrystallizerOutput(recipe)
                || recipe.getClass().getName().endsWith("ArcaneIteratorRecipe") && !hasStaticIteratorOutput(recipe);
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return hasRuntimeDependentPrimaryNbt(recipe);
    }

    private static boolean hasStaticCrystallizerOutput(Recipe<?> recipe) {
        if (!isCrystallizer(recipe)) return false;
        try {
            return Boolean.FALSE.equals(invoke(recipe, "getIsNBTCrystal"))
                    && Boolean.FALSE.equals(invoke(recipe, "getIsSaveNBT"))
                    && !recipe.getResultItem(RegistryAccess.EMPTY).isEmpty()
                    && recipe.getIngredients().stream().anyMatch(ingredient -> !ingredient.isEmpty());
        } catch (Exception failure) {
            return false;
        }
    }

    private static boolean isCrystallizer(Recipe<?> recipe) {
        return recipe.getClass().getSimpleName().equals("WissenCrystallizerRecipe");
    }

    private static boolean hasStaticIteratorOutput(Recipe<?> recipe) {
        if (!recipe.getClass().getName().endsWith("ArcaneIteratorRecipe")) return false;
        try {
            return !invokeBool(recipe, "hasEnchantment")
                    && !invokeBool(recipe, "hasArcaneEnchantment")
                    && !invokeBool(recipe, "hasCrystalRitual")
                    && !scanOutputField(recipe).isEmpty();
        } catch (Exception failure) {
            return false;
        }
    }

    @Override
    public boolean useClickedPrimaryOutput(Recipe<?> recipe, ItemStack declared, ItemStack clicked) {
        return recipe.getClass().getName().endsWith("ArcaneIteratorRecipe")
                || super.useClickedPrimaryOutput(recipe, declared, clicked);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (isCrystallizer(recipe)) return recipe.getResultItem(access).copy();

        // 原生无参方法返回祭坛图标；仪式只安装到祭坛，不交付祭坛物品。
        String className = recipe.getClass().getName();
        if (className.endsWith("CrystalRitualRecipe")) return ItemStack.EMPTY;

        // ArcaneIteratorRecipe enchantment recipes declare no "output" in their
        // JSON, so getResultItem()/assemble()/field-scan all return EMPTY. The
        // enchanted book is built at runtime by the block entity from the
        // recipe's `enchantment` field (new ENCHANTED_BOOK + addEnchantment at
        // min level). Reconstruct it here so the plan builder doesn't reject the
        // recipe as "unsupported machine" and the UI shows the real book icon.
        if (className.endsWith("ArcaneIteratorRecipe")) {
            ItemStack book = buildEnchantedBookOutput(recipe);
            if (!book.isEmpty()) return book;
            // Not an enchantment recipe (e.g. arcanum_lens declares a static
            // "output") — fall through to the standard probe chain below.
        }

        // Probe getResult/getOutput/getOutputCopy/getAssembledItem first —
        // these are the canonical output methods that don't delegate to
        // the deprecated 0-arg getResultItem() which WR abuses to return
        // machine block icons.  Fall back to getResultItem last because
        // some recipes (e.g. ArcaneIteratorRecipe) only expose output
        // through it.
        for (String name : new String[]{"getResult", "getOutput", "getOutputCopy", "getAssembledItem", "getResultItem"}) {
            for (Method m : recipe.getClass().getMethods()) {
                if (!m.getName().equals(name)) continue;
                if (!ItemStack.class.isAssignableFrom(m.getReturnType())) continue;
                if (m.getParameterCount() == 1) {
                    try {
                        Object r = m.invoke(recipe, access);
                        if (r instanceof ItemStack s && !s.isEmpty()) return s;
                    } catch (Exception e) {
                        RSIntegrationMod.LOGGER.debug("[RSI-Recipe] reflection probe failed", e);
                    }
                } else if (m.getParameterCount() == 0) {
                    try {
                        Object r = m.invoke(recipe);
                        if (r instanceof ItemStack s && !s.isEmpty()) return s;
                    } catch (Exception e) {
                        RSIntegrationMod.LOGGER.debug("[RSI-Recipe] reflection probe failed", e);
                    }
                }
            }
        }

        // Field-scanning fallback: some WR recipes (e.g. ArcaneIteratorRecipe)
        // may not expose output through the standard methods at runtime if
        // Forge SRG→MCP remapping hasn't been applied yet or the recipe uses
        // a different output mechanism.  Scan for common output field names.
        return scanOutputField(recipe);
    }

    private static ItemStack scanOutputField(Object recipe) {
        Class<?> scan = recipe.getClass();
        while (scan != null && scan != Object.class) {
            for (Field f : scan.getDeclaredFields()) {
                if (!ItemStack.class.isAssignableFrom(f.getType())) continue;
                String fn = f.getName();
                if (fn.equals("output") || fn.equals("result") || fn.equals("resultItem")) {
                    f.setAccessible(true);
                    try {
                        ItemStack s = (ItemStack) f.get(recipe);
                        if (s != null && !s.isEmpty()) return s.copy();
                    } catch (Exception e) {
                        RSIntegrationMod.LOGGER.debug("[RSI-Recipe] reflection probe failed", e);
                    }
                }
            }
            scan = scan.getSuperclass();
        }
        return ItemStack.EMPTY;
    }

    /**
     * Reconstruct the enchanted-book output for an ArcaneIteratorRecipe whose
     * JSON declares no static {@code output}. The block entity builds this at
     * runtime as {@code new ItemStack(Items.ENCHANTED_BOOK)} enchanted with the
     * recipe's {@code enchantment} at (canEnchantBook + 1); for a fresh book
     * that lands on the enchantment's minimum level. Handles both vanilla
     * {@link Enchantment} recipes and WR arcane-enchantment recipes (via WR's
     * own {@code ArcaneEnchantmentUtil}, reflected because it is addon API).
     *
     * @return the enchanted book, or EMPTY if the recipe carries no enchantment
     *         (e.g. arcanum_lens, which declares a static output instead).
     */
    private static ItemStack buildEnchantedBookOutput(Recipe<?> recipe) {
        // The JEI/plan icon shows the recipe's minimum-level book. The block
        // entity computes the real level at craft time (input level + 1), so
        // the min-level book is the correct display for a fresh first craft.
        return buildEnchantedBookOutput(recipe, -1);
    }

    /**
     * Build the enchanted-book output for an ArcaneIteratorRecipe at a specific
     * level. Handles vanilla {@link Enchantment} recipes and WR arcane-enchantment
     * recipes (via WR's own {@code ArcaneEnchantmentUtil}, reflected because it is
     * addon API).
     *
     * @param level the enchantment level to stamp, or a negative value to use the
     *              enchantment's minimum level (vanilla) / level 1 (arcane) — i.e.
     *              the level the machine produces from a fresh, unenchanted book.
     * @return the enchanted book, or EMPTY if the recipe carries no enchantment
     *         (e.g. arcanum_lens, which declares a static output instead).
     */
    public static ItemStack buildEnchantedBookOutput(Recipe<?> recipe, int level) {
        try {
            // Vanilla enchantment path: matches the block entity's
            // EnchantedBookItem.addEnchantment(book, EnchantmentInstance).
            if (invokeBool(recipe, "hasEnchantment")) {
                Object ench = invoke(recipe, "getEnchantment");
                if (ench instanceof Enchantment enchantment) {
                    int lvl = level >= 1 ? level : enchantment.getMinLevel();
                    ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
                    EnchantedBookItem.addEnchantment(book,
                            new EnchantmentInstance(enchantment, lvl));
                    return book;
                }
            }
            // Arcane enchantment path: the block entity calls
            // ArcaneEnchantmentUtil.addItemArcaneEnchantment(book, arcaneEnch),
            // which stamps (current level + 1) → level 1 for a fresh book.
            // addArcaneEnchantment(book, ench, lvl) sets an exact level (the
            // 3-arg variant writes the level straight into NBT, not additive).
            if (invokeBool(recipe, "hasArcaneEnchantment")) {
                Object arcaneEnch = invoke(recipe, "getArcaneEnchantment");
                if (arcaneEnch != null) {
                    ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
                    Class<?> arcaneEnchClass = Class.forName(
                            "mod.maxbogomol.wizards_reborn.api.arcaneenchantment.ArcaneEnchantment");
                    Class<?> util = Class.forName(
                            "mod.maxbogomol.wizards_reborn.api.arcaneenchantment.ArcaneEnchantmentUtil");
                    if (level >= 1) {
                        util.getMethod("addArcaneEnchantment", ItemStack.class, arcaneEnchClass, int.class)
                                .invoke(null, book, arcaneEnch, level);
                    } else {
                        util.getMethod("addItemArcaneEnchantment", ItemStack.class, arcaneEnchClass)
                                .invoke(null, book, arcaneEnch);
                    }
                    return book;
                }
            }
        } catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Recipe] Failed to build ArcaneIterator book output", e);
        }
        return ItemStack.EMPTY;
    }

    static int exactTargetLevel(Recipe<?> recipe, @Nullable ItemStack clicked) {
        if (clicked == null || clicked.isEmpty()) return 0;
        int first = firstIteratorLevel(recipe);
        int maximum = maximumIteratorLevel(recipe);
        if (maximum > 64) throw new DynamicTargetRecipeProvider.FreezeLimit();
        for (int level = first; level > 0 && level <= maximum; level++) {
            ItemStack candidate = buildEnchantedBookOutput(recipe, level);
            if (candidate.isEmpty()) break;
            if (ItemStack.isSameItemSameTags(candidate, clicked)) return level;
        }
        return 0;
    }

    static int firstIteratorLevel(Recipe<?> recipe) {
        try {
            if (invokeBool(recipe, "hasEnchantment") && invoke(recipe, "getEnchantment") instanceof Enchantment e) {
                return e.getMinLevel();
            }
            if (invokeBool(recipe, "hasArcaneEnchantment")) return 1;
        } catch (Exception failure) {
            RSIntegrationMod.LOGGER.debug("读取迭代器最低等级失败", failure);
        }
        return 0;
    }

    static int maximumIteratorLevel(Recipe<?> recipe) {
        try {
            if (invokeBool(recipe, "hasEnchantment") && invoke(recipe, "getEnchantment") instanceof Enchantment e) {
                return e.getMaxLevel();
            }
            if (invokeBool(recipe, "hasArcaneEnchantment")) {
                Object enchantment = invoke(recipe, "getArcaneEnchantment");
                if (enchantment != null && invoke(enchantment, "getMaxLevel") instanceof Integer max) return max;
            }
        } catch (Exception failure) {
            RSIntegrationMod.LOGGER.debug("读取迭代器最高等级失败", failure);
        }
        return 0;
    }

    private static boolean invokeBool(Object target, String method) throws Exception {
        Method m = Reflect.findMethod(target.getClass(), method, new Class<?>[0]);
        return m != null && (boolean) m.invoke(target);
    }

    @Nullable
    private static Object invoke(Object target, String method) throws Exception {
        Method m = Reflect.findMethod(target.getClass(), method, new Class<?>[0]);
        return m != null ? m.invoke(target) : null;
    }

    @Nullable
    @Override
    @SuppressWarnings("unchecked")
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        // 结晶器声明了完整投料顺序，重复的材料占不同物理槽位。
        List<Ingredient> ingredients = isCrystallizer(recipe) ? recipe.getIngredients()
                : ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (ingredients == null || ingredients.isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ing : ingredients) {
            if (!ing.isEmpty()) specs.add(new IngredientSpec(ing, 1));
        }
        return specs.isEmpty() ? null : specs;
    }
}
