package com.huanghuang.rsintegration.mods.wizardsreborn;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.planning.DynamicTargetRecipeProvider;
import com.huanghuang.rsintegration.crafting.recipe.ReflectiveRecipeIngredients;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.EnchantedBookItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentInstance;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

public final class WRRecipeHandler extends AbstractRecipeHandler {

    private static final String ARCANE_ENCH_PKG = "mod.maxbogomol.wizards_reborn.api.arcaneenchantment.";

    static {
        registerRecipePrefixes(WRRecipeHandler.class, "mod.maxbogomol.wizards_reborn.");
    }

    @Override
    public ModType modType() { return ModType.byId("wizards_reborn"); }

    @Override
    public int claimPriority() { return CLAIM_PRIORITY_MOD_FAMILY; }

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
                || isIterator(recipe) && !hasStaticIteratorOutput(recipe);
    }

    @Override
    public boolean hasStructuredOutputContract(Recipe<?> recipe) {
        return hasRuntimeDependentPrimaryNbt(recipe);
    }

    private static boolean hasStaticCrystallizerOutput(Recipe<?> recipe) {
        if (!isCrystallizer(recipe)) return false;
        try {
            return Boolean.FALSE.equals(call(recipe, "getIsNBTCrystal"))
                    && Boolean.FALSE.equals(call(recipe, "getIsSaveNBT"))
                    && !recipe.getResultItem(RegistryAccess.EMPTY).isEmpty()
                    && recipe.getIngredients().stream().anyMatch(ingredient -> !ingredient.isEmpty());
        } catch (Exception failure) {
            return false;
        }
    }

    private static boolean isCrystallizer(Recipe<?> recipe) {
        return recipe.getClass().getSimpleName().equals("WissenCrystallizerRecipe");
    }

    private static boolean isIterator(Recipe<?> recipe) {
        return recipe.getClass().getName().endsWith("ArcaneIteratorRecipe");
    }

    private static boolean hasStaticIteratorOutput(Recipe<?> recipe) {
        return isIterator(recipe)
                && !callBool(recipe, "hasEnchantment")
                && !callBool(recipe, "hasArcaneEnchantment")
                && !callBool(recipe, "hasCrystalRitual")
                && !scanOutputField(recipe).isEmpty();
    }

    @Override
    public boolean useClickedPrimaryOutput(Recipe<?> recipe, ItemStack declared, ItemStack clicked) {
        return isIterator(recipe) || super.useClickedPrimaryOutput(recipe, declared, clicked);
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        if (isCrystallizer(recipe)) return recipe.getResultItem(access).copy();

        // 原生无参方法返回祭坛图标；仪式只安装到祭坛，不交付祭坛物品。
        if (recipe.getClass().getName().endsWith("CrystalRitualRecipe")) return ItemStack.EMPTY;

        if (isIterator(recipe)) {
            ItemStack book = buildEnchantedBookOutput(recipe, -1);
            if (!book.isEmpty()) return book;
        }

        Class<?> cls = recipe.getClass();
        for (String name : new String[]{"getResult", "getOutput", "getOutputCopy", "getAssembledItem", "getResultItem"}) {
            if (Reflect.callWithArgs(Reflect.methodHandle(cls, name, RegistryAccess.class), recipe, access)
                    instanceof ItemStack s && !s.isEmpty()) return s;
            if (Reflect.call(Reflect.methodHandle(cls, name), recipe)
                    instanceof ItemStack s && !s.isEmpty()) return s;
        }
        return scanOutputField(recipe);
    }

    private static ItemStack scanOutputField(Object recipe) {
        for (String name : new String[]{"output", "result", "resultItem"}) {
            if (Reflect.read(Reflect.getterHandle(recipe.getClass(), name), recipe)
                    instanceof ItemStack s && !s.isEmpty()) return s.copy();
        }
        return ItemStack.EMPTY;
    }

    /**
     * Build the enchanted-book output for an ArcaneIteratorRecipe at a specific level,
     * or at the minimum level when {@code level < 1}.
     */
    public static ItemStack buildEnchantedBookOutput(Recipe<?> recipe, int level) {
        if (callBool(recipe, "hasEnchantment") && call(recipe, "getEnchantment") instanceof Enchantment enchantment) {
            ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
            EnchantedBookItem.addEnchantment(book,
                    new EnchantmentInstance(enchantment, level >= 1 ? level : enchantment.getMinLevel()));
            return book;
        }
        if (callBool(recipe, "hasArcaneEnchantment")) {
            Object arcaneEnch = call(recipe, "getArcaneEnchantment");
            Class<?> arcaneEnchClass = arcaneEnch == null ? null
                    : Reflect.forName(ARCANE_ENCH_PKG + "ArcaneEnchantment").orElse(null);
            Class<?> util = arcaneEnchClass == null ? null
                    : Reflect.forName(ARCANE_ENCH_PKG + "ArcaneEnchantmentUtil").orElse(null);
            if (util != null) {
                Method add = level >= 1
                        ? Reflect.findMethod(util, "addArcaneEnchantment",
                                new Class<?>[]{ItemStack.class, arcaneEnchClass, int.class})
                        : Reflect.findMethod(util, "addItemArcaneEnchantment",
                                new Class<?>[]{ItemStack.class, arcaneEnchClass});
                if (add != null) {
                    try {
                        ItemStack book = new ItemStack(Items.ENCHANTED_BOOK);
                        if (level >= 1) add.invoke(null, book, arcaneEnch, level);
                        else add.invoke(null, book, arcaneEnch);
                        return book;
                    } catch (Exception e) {
                        RsiCore.LOGGER.debug("[RSI-Recipe] Failed to build ArcaneIterator book output", e);
                    }
                }
            }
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
        if (callBool(recipe, "hasEnchantment") && call(recipe, "getEnchantment") instanceof Enchantment e) {
            return e.getMinLevel();
        }
        return callBool(recipe, "hasArcaneEnchantment") ? 1 : 0;
    }

    static int maximumIteratorLevel(Recipe<?> recipe) {
        if (callBool(recipe, "hasEnchantment") && call(recipe, "getEnchantment") instanceof Enchantment e) {
            return e.getMaxLevel();
        }
        if (callBool(recipe, "hasArcaneEnchantment")) {
            Object enchantment = call(recipe, "getArcaneEnchantment");
            if (enchantment != null && call(enchantment, "getMaxLevel") instanceof Integer max) return max;
        }
        return 0;
    }

    private static boolean callBool(Object target, String method) {
        return Boolean.TRUE.equals(call(target, method));
    }

    @Nullable
    private static Object call(Object target, String method) {
        return Reflect.call(Reflect.methodHandle(target.getClass(), method), target);
    }

    @Nullable
    @Override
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
