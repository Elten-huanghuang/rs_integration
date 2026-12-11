package com.huanghuang.rsintegration.mods.arsnouveau;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.recipe.AbstractRecipeHandler;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;

import javax.annotation.Nullable;
import java.util.List;

/**
 * Recipe handler for Ars Nouveau Imbuement, Enchanting Apparatus, and glyph recipes.
 * Source cost is a per-tile integer resource handled by the delegate, not an ingredient.
 */
public final class ArsNouveauRecipeHandler extends AbstractRecipeHandler {

    static {
        registerRecipePrefixes(ArsNouveauRecipeHandler.class,
                "com.hollingsworth.arsnouveau.common.crafting.recipes.",
                "com.hollingsworth.arsnouveau.api.enchanting_apparatus.");
    }

    @Override
    public ModType modType() {
        return ModType.byId(ModIds.ID_ARS_IMBUEMENT);
    }

    /** 一个处理器覆盖三种机器，执行类型必须按配方判定：符文走抄写台，注魔走注魔台，其余走附魔装置。 */
    @Override
    public ModType modType(Recipe<?> recipe) {
        return ModType.byId(machineTypeId(ArsTileAccess.recipeTypeId(recipe)));
    }

    /** 配方类型 id 到执行机器类型 id 的映射，独立出来便于纯单元测试。 */
    static String machineTypeId(@Nullable String recipeTypeId) {
        if (ArsRecipeClassifier.isGlyph(recipeTypeId)) return ModIds.ID_ARS_SCRIBES_TABLE;
        if (ArsRecipeClassifier.isImbuement(recipeTypeId)) return ModIds.ID_ARS_IMBUEMENT;
        return ModIds.ID_ARS_APPARATUS;
    }

    @Override
    public boolean canHandle(Recipe<?> recipe) {
        return super.canHandle(recipe) && ArsRecipeClassifier.isAutomatable(ArsTileAccess.recipeTypeId(recipe));
    }

    @Override
    public boolean cacheByRecipeClass() {
        // 同一 Java 配方类可能对应不同 RecipeType，能否处理必须按具体配方判定。
        return false;
    }

    @Override
    public ItemStack getResultItem(Recipe<?> recipe, RegistryAccess access) {
        String typeId = ArsTileAccess.recipeTypeId(recipe);
        if (ArsRecipeClassifier.isImbuement(typeId) || ArsRecipeClassifier.isGlyph(typeId)) {
            return readStack(recipe, "output");
        }
        if (ArsRecipeClassifier.TYPE_APPARATUS.equals(typeId)) return readStack(recipe, "result");
        if (ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(typeId)) {
            return ArsDynamicApparatusRecipe.canonicalEnchantmentOutput(recipe);
        }
        if (ArsRecipeClassifier.TYPE_ARMOR_UPGRADE.equals(typeId)) return ItemStack.EMPTY;
        RsiCore.LOGGER.warn("ArsNouveauRecipeHandler: unexpected recipe type requested for result {}", typeId);
        return ItemStack.EMPTY;
    }

    @Nullable
    @Override
    public List<IngredientSpec> getIngredients(Recipe<?> recipe) {
        String typeId = ArsTileAccess.recipeTypeId(recipe);
        List<IngredientSpec> specs;
        if (ArsRecipeClassifier.isImbuement(typeId)) {
            specs = ArsImbuementMaterials.build(readIngredient(recipe, "input"), readIngredients(recipe, "pedestalItems"));
        } else if (ArsRecipeClassifier.TYPE_APPARATUS.equals(typeId)) {
            specs = ArsApparatusMaterials.build(readIngredient(recipe, "reagent"), readIngredients(recipe, "pedestalItems"));
        } else if (ArsRecipeClassifier.TYPE_ENCHANTMENT.equals(typeId)) {
            specs = ArsDynamicApparatusRecipe.buildMaterials(recipe, null);
        } else if (ArsRecipeClassifier.isGlyph(typeId)) {
            specs = ArsGlyphMaterials.build(readIngredients(recipe, "inputs"));
        } else {
            return null;
        }
        return specs.isEmpty() ? null : specs;
    }

    private static ItemStack readStack(Recipe<?> recipe, String field) {
        Object value = Reflect.read(Reflect.getterHandle(recipe.getClass(), field), recipe);
        return value instanceof ItemStack stack ? stack.copy() : ItemStack.EMPTY;
    }

    private static Ingredient readIngredient(Recipe<?> recipe, String field) {
        Object value = Reflect.read(Reflect.getterHandle(recipe.getClass(), field), recipe);
        return value instanceof Ingredient ing ? ing : Ingredient.EMPTY;
    }

    @SuppressWarnings("unchecked")
    private static List<Ingredient> readIngredients(Recipe<?> recipe, String field) {
        Object value = Reflect.read(Reflect.getterHandle(recipe.getClass(), field), recipe);
        return value instanceof List<?> list ? (List<Ingredient>) list : List.of();
    }
}
