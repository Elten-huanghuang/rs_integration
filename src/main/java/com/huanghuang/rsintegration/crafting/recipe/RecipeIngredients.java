package com.huanghuang.rsintegration.crafting.recipe;

import com.huanghuang.rsintegration.crafting.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.mods.embers.EreAlchemyRecipeHandler;
import com.huanghuang.rsintegration.mods.malum.LodestoneRecipeInputs;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraftforge.common.crafting.StrictNBTIngredient;

import javax.annotation.Nullable;

import java.util.List;
import java.util.stream.Collectors;

/** 通过配方处理器及兼容探针提取材料和规划上下文。 */
public final class RecipeIngredients {
    private RecipeIngredients() {}

    /** 配方重载时清理材料提取缓存。 */
    public static void clearIngredientCache() {
        ReflectiveRecipeIngredients.clearCache();
        CraftingIngredientRoles.clearCache();
        KubeJsCraftingSemantics.clearRecipeCache();
    }

    /** 提取带数量的材料列表，优先使用已注册模组处理器，未命中再做反射探测。 */
    @Nullable
    @SuppressWarnings("unchecked")
    public static List<IngredientSpec> extractIngredientSpecs(Object recipe) {
        if (recipe instanceof CraftingRecipe craftingRecipe) {
            List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(craftingRecipe);
            if (kubeJsSpecs != null) return kubeJsSpecs;
        }
        if (recipe instanceof Recipe<?> r) {
            var handler = ModRecipeHandlers.claimFor(r).winner();
            if (handler != null && handler.preferHandlerIngredients()) {
                List<IngredientSpec> result = handler.getIngredients(r);
                if (result != null) return result;
            }
        }

        List<IngredientSpec> craftTweakerSpecs = CraftTweakerRecipeInputs.tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;

        if (recipe instanceof Recipe<?> r) {
            var handler = ModRecipeHandlers.claimFor(r).winner();
            if (handler != null) {
                List<IngredientSpec> result = handler.getIngredients(r);
                if (result != null) return result;
            }
        }

        List<IngredientSpec> result = LodestoneRecipeInputs.tryExtractIngredientSpecsWithCount(recipe);
        if (result != null) return result;

        result = ReflectiveRecipeIngredients.tryExtractRitualBasedSpecs(recipe);
        if (result != null) return result;

        List<Ingredient> ingredients = ReflectiveRecipeIngredients.extractIngredients(recipe);
        if (ingredients == null) return null;

        return ingredients.stream()
                .map(ing -> new IngredientSpec(ing, 1))
                .collect(Collectors.toList());
    }

    /**
     * 提取允许进入递归合成图的材料。运行时工具仍由代理单独预留，避免缺失时
     * 被通用规划器当成普通材料自动制作。
     */
    @Nullable
    public static List<IngredientSpec> extractSingleOperationRecursiveIngredientSpecs(
            Object recipe) {
        List<IngredientSpec> ingredients = extractIngredientSpecs(recipe);
        if (!(recipe instanceof Recipe<?> typedRecipe)) return ingredients;
        var handler = ModRecipeHandlers.claimFor(typedRecipe).winner();
        if (handler == null || ingredients == null) return ingredients;
        return handler.getRecursiveScaledIngredients(typedRecipe, ingredients.stream()
                        .map(spec -> ScaledIngredientSpec.of(spec, spec.count()))
                        .toList()).stream()
                .map(spec -> new IngredientSpec(spec.ingredient(),
                        SaturatingLongMath.clampToInt(spec.count()), spec.consumption()))
                .toList();
    }

    /** 规划时读取已绑定机器的可复用部件，例如压印锤中已安装的正确印模。 */
    public static List<IngredientSpec> applyPlanningIngredientContext(
            Recipe<?> recipe, @Nullable ServerPlayer player, @Nullable List<IngredientSpec> ingredients) {
        return applyPlanningIngredientContext(recipe, player, ingredients, false);
    }

    @Nullable
    public static List<IngredientSpec> applyPlanningIngredientContext(
            Recipe<?> recipe, @Nullable ServerPlayer player, @Nullable List<IngredientSpec> ingredients,
            boolean inferenceRequested) {
        if (ingredients == null) return null;
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (inferenceRequested && handler instanceof EreAlchemyRecipeHandler alchemy) {
            return alchemy.getPlanningIngredients(recipe, player, ingredients, true);
        }
        return handler == null ? ingredients
                : handler.getPlanningIngredients(recipe, player, ingredients);
    }

    public static List<IngredientSpec> extractCraftingIngredientSpecs(CraftingRecipe recipe) {
        // 部分机器配方仅为了 JEI 展示才实现 CraftingRecipe，先交给已注册处理器保留催化剂等语义。
        var handler = ModRecipeHandlers.claimFor(recipe).winner();
        if (handler != null && handler.preferHandlerIngredients()) {
            List<IngredientSpec> handled = handler.getIngredients(recipe);
            if (handled != null) return handled;
        }
        List<IngredientSpec> craftTweakerSpecs = CraftTweakerRecipeInputs.tryExtractCraftTweakerSpecs(recipe);
        if (craftTweakerSpecs != null) return craftTweakerSpecs;
        List<IngredientSpec> kubeJsSpecs = KubeJsCraftingSemantics.extractSpecs(recipe);
        if (kubeJsSpecs != null) return kubeJsSpecs;
        return recipe.getIngredients().stream()
                .map(ingredient -> ingredient.isEmpty()
                        ? IngredientSpec.EMPTY
                        : new IngredientSpec(ingredient, 1, CraftingIngredientRoles.craftingDemandRole(ingredient)))
                .toList();
    }

    public static Ingredient ingredientOf(ItemStack stack, boolean strictNbt) {
        if (strictNbt && stack.hasTag()) {
            return StrictNBTIngredient.of(stack.copy());
        }
        if (stack.hasTag()) {
            return Ingredient.of(new ItemStack(stack.getItem()));
        }
        return Ingredient.of(stack);
    }

    /**
     * 只有输入标签的全部可选物都是该输出时，才视为自消耗。
     * 例如 forge:seeds 同时包含 magebloom_crop 和普通种子，
     * seed -> magebloom_crop 不是净收益为零的循环。
     */
    public static boolean consumesOutput(Ingredient ingredient, ItemStack output) {
        if (ingredient == null || ingredient.isEmpty()
                || output == null || output.isEmpty()) return false;
        if (!IngredientMatcher.hasCompleteItemList(ingredient)) {
            return IngredientMatcher.test(ingredient, output);
        }
        int candidates = 0;
        for (ItemStack template : ingredient.getItems()) {
            if (template.isEmpty()) continue;
            candidates++;
            if (template.getItem() != output.getItem()) return false;
        }
        // 仅同物品的候选需要继续核验流体或 NBT；不同物品不可能形成必然自消耗。
        return candidates > 0 && IngredientMatcher.test(ingredient, output);
    }
}
