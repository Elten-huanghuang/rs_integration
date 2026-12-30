package com.huanghuang.rsintegration.mods.create.common;

import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.fan.processing.HauntingRecipe;
import com.simibubi.create.content.kinetics.fan.processing.SplashingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;

/**
 * Centralized exclusion rules for Create integration:
 * <ul>
 *     <li>Fan processing recipes ({@code create:splashing}, {@code create:haunting}) and
 *     all 4 fan JEI categories ({@code fan_washing}, {@code fan_smoking}, {@code fan_blasting},
 *     {@code fan_haunting}) are strictly excluded.</li>
 *     <li>Display-only entries ({@code create:conversion}, {@code create:mystery_conversion},
 *     and {@code LogStrippingFakeRecipes} synthetic {@code *_via_vanilla_stripping} entries)
 *     are strictly excluded.</li>
 *     <li>Recipes marked ignored for automation via {@link AllRecipeTypes#shouldIgnoreInAutomation}
 *     (serializer tag {@code #create:automation_ignore} or {@code *_manual_only} IDs) are excluded.</li>
 * </ul>
 *
 * <p>Exclusions operate strictly at the recipe/category level; an output item is NEVER
 * globally banned merely because a fan recipe can also produce it.</p>
 */
public final class CreateExclusionRules {
    private static final String CONVERSION_RECIPE_CLASS =
            "com.simibubi.create.compat.jei.ConversionRecipe";
    private static final String LOG_STRIPPING_SUFFIX = "_via_vanilla_stripping";
    private static final String MANUAL_ONLY_SUFFIX = "_manual_only";

    private CreateExclusionRules() {}

    public static boolean isExcludedFanCategory(@Nullable ResourceLocation categoryId) {
        return categoryId != null && CreateModIds.EXCLUDED_FAN_JEI_CATEGORIES.contains(categoryId);
    }

    public static boolean isExcludedFanCategory(@Nullable String categoryUid) {
        if (categoryUid == null || categoryUid.isBlank()) return false;
        return isExcludedFanCategory(ResourceLocation.tryParse(categoryUid));
    }

    public static boolean isDisplayOnlyCategory(@Nullable ResourceLocation categoryId) {
        return categoryId != null && CreateModIds.DISPLAY_ONLY_JEI_CATEGORIES.contains(categoryId);
    }

    public static boolean isDisplayOnlyCategory(@Nullable String categoryUid) {
        if (categoryUid == null || categoryUid.isBlank()) return false;
        return isDisplayOnlyCategory(ResourceLocation.tryParse(categoryUid));
    }

    public static boolean isExcludedJeiCategory(@Nullable ResourceLocation categoryId) {
        return categoryId != null && CreateModIds.EXCLUDED_JEI_CATEGORIES.contains(categoryId);
    }

    public static boolean isExcludedJeiCategory(@Nullable String categoryUid) {
        if (categoryUid == null || categoryUid.isBlank()) return false;
        return isExcludedJeiCategory(ResourceLocation.tryParse(categoryUid));
    }

    public static boolean isExcludedFanRecipeType(@Nullable ResourceLocation recipeTypeId) {
        return recipeTypeId != null && CreateModIds.EXCLUDED_FAN_RECIPE_TYPES.contains(recipeTypeId);
    }

    public static boolean isExcludedFanRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        if (recipe instanceof SplashingRecipe || recipe instanceof HauntingRecipe) {
            return true;
        }
        ResourceLocation typeId = recipeTypeId(recipe);
        return isExcludedFanRecipeType(typeId);
    }

    public static boolean isLogStrippingFakeRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        ResourceLocation id = recipe.getId();
        return id != null && id.getPath().endsWith(LOG_STRIPPING_SUFFIX);
    }

    public static boolean isDisplayOnlyRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        if (CONVERSION_RECIPE_CLASS.equals(recipe.getClass().getName())) return true;
        if (isLogStrippingFakeRecipe(recipe)) return true;
        ResourceLocation typeId = recipeTypeId(recipe);
        return CreateModIds.RECIPE_TYPE_CONVERSION.equals(typeId);
    }

    public static boolean isIgnoredInAutomation(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        ResourceLocation id = recipe.getId();
        if (id != null && id.getPath().endsWith(MANUAL_ONLY_SUFFIX)) return true;
        try {
            return AllRecipeTypes.shouldIgnoreInAutomation(recipe);
        } catch (RuntimeException | LinkageError ignored) {
            // In headless unit tests without bound serializer tags, rely on the _manual_only suffix check above.
            return false;
        }
    }

    /**
     * Narrow global exclusion predicate for {@code ModType.registerRecipeExclusion}:
     * excludes ONLY Create fan-processing recipes and display-only entries so third-party
     * {@code #create:automation_ignore} recipes (such as Occultism rituals/trades) and
     * Create {@code _manual_only} manual application recipes are never globally suppressed.
     */
    public static boolean isGloballyExcludedRecipe(@Nullable Recipe<?> recipe) {
        return recipe != null && (isExcludedFanRecipe(recipe) || isDisplayOnlyRecipe(recipe));
    }

    /**
     * Master recipe-level exclusion predicate for automated Create machine handlers.
     * Never excludes a non-fan recipe just because its output overlaps with a fan recipe.
     */
    public static boolean isExcludedRecipe(@Nullable Recipe<?> recipe) {
        return recipe == null
                || isGloballyExcludedRecipe(recipe)
                || isIgnoredInAutomation(recipe);
    }

    @Nullable
    public static ResourceLocation recipeTypeId(@Nullable Recipe<?> recipe) {
        // 全局排除规则会遍历其他模组的配方，不能为此触发它们的注册表初始化。
        // 鼓风机、工作盆等类型的兜底识别只针对 Create 加工配方，包含其他命名空间下的扩展。
        if (!(recipe instanceof ProcessingRecipe<?>)) return null;
        RecipeType<?> type = recipe.getType();
        if (type == null) return null;
        try {
            ResourceLocation forgeKey = ForgeRegistries.RECIPE_TYPES.getKey(type);
            if (forgeKey != null) return forgeKey;
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to BuiltInRegistries in lightweight tests.
        }
        try {
            return BuiltInRegistries.RECIPE_TYPE.getKey(type);
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
