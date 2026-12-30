package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.kinetics.mixer.CompactingRecipe;
import com.simibubi.create.content.kinetics.mixer.MixingRecipe;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.basin.BasinRecipe;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.item.ItemHelper;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.common.crafting.IShapedRecipe;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.ItemStackHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Pure classification, heat, filter, capacity, and Create 6.0.8 native recipe-selection
 * rules for Mechanical Mixer + Basin and Mechanical Press (Compacting) + Basin.
 *
 * <p>Explicitly separates {@code AllRecipeTypes.BASIN} (abstract parent / JEI wrapper with
 * zero standalone JSON recipes) from concrete {@link MixingRecipe} and {@link CompactingRecipe},
 * and mirrors Create's exact static filters and priority order to block mis-crafting before
 * any materials are placed into the basin.</p>
 */
public final class CreateBasinRecipes {
    public static final int MAX_INPUT_ITEM_SLOTS = 9;
    public static final int MAX_OUTPUT_ITEM_SLOTS = 9;
    public static final int MAX_INPUT_FLUID_TANKS = 2;
    public static final int MAX_OUTPUT_FLUID_TANKS = 2;
    public static final int TANK_CAPACITY_MB = 1000;

    public enum OperatorKind {
        MIXER,
        COMPACTING_PRESS
    }

    public enum SelectionStatus {
        UNIQUE_TARGET,
        NO_MATCH,
        OVERRIDDEN_BY_HIGHER_PRIORITY,
        AMBIGUOUS_TIE
    }

    public record SelectionOutcome(SelectionStatus status, @Nullable Recipe<?> competingRecipe) {
        public static SelectionOutcome unique() {
            return new SelectionOutcome(SelectionStatus.UNIQUE_TARGET, null);
        }

        public static SelectionOutcome noMatch() {
            return new SelectionOutcome(SelectionStatus.NO_MATCH, null);
        }

        public static SelectionOutcome overridden(Recipe<?> winner) {
            return new SelectionOutcome(SelectionStatus.OVERRIDDEN_BY_HIGHER_PRIORITY, winner);
        }

        public static SelectionOutcome ambiguous(Recipe<?> competitor) {
            return new SelectionOutcome(SelectionStatus.AMBIGUOUS_TIE, competitor);
        }

        public boolean isSafe() {
            return status == SelectionStatus.UNIQUE_TARGET;
        }
    }

    private CreateBasinRecipes() {}

    // -------------------------------------------------------------------------
    // Recipe classification (Create 6.0.8 exact static filters)
    // -------------------------------------------------------------------------

    /**
     * Identifies standalone {@code AllRecipeTypes.BASIN} base/wrapper instances
     * (neither {@link MixingRecipe} nor {@link CompactingRecipe}).
     *
     * <p>Create 6.0.8 has 0 standalone {@code create:basin} JSON recipes; {@link BasinRecipe}
     * only serves as the shared superclass for mixing/compacting and as a client-only JEI
     * display wrapper via {@code BasinRecipe.convertShapeless}. Such wrappers must never leak
     * as independent matchable recipes.</p>
     */
    public static boolean isStandaloneBasinBaseRecipe(@Nullable Recipe<?> recipe) {
        if (recipe == null) return false;
        if (recipe instanceof MixingRecipe || recipe instanceof CompactingRecipe) return false;
        if (recipe instanceof BasinRecipe) return true;
        ResourceLocation typeId = CreateExclusionRules.recipeTypeId(recipe);
        return CreateModIds.RECIPE_TYPE_BASIN.equals(typeId);
    }

    public static boolean isMixingRecipe(@Nullable Recipe<?> recipe) {
        return recipe instanceof MixingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    public static boolean isCompactingRecipe(@Nullable Recipe<?> recipe) {
        return recipe instanceof CompactingRecipe && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    /**
     * Safe mirror of {@code MechanicalPressBlockEntity.canCompress(recipe)} with explicit
     * {@link MechanicalCraftingRecipe} and {@code shouldIgnoreInAutomation} guards.
     */
    public static boolean isCompressibleSquareCrafting(@Nullable Recipe<?> recipe) {
        return isCompressibleSquareCrafting(recipe, CreateKineticSupport.allowShapedSquareInPress());
    }

    /** Pure testable overload with explicit config toggle. */
    public static boolean isCompressibleSquareCrafting(
            @Nullable Recipe<?> recipe, boolean allowShapedSquareInPress) {
        if (!allowShapedSquareInPress
                || !(recipe instanceof CraftingRecipe)
                || recipe instanceof MechanicalCraftingRecipe
                || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        NonNullList<Ingredient> ingredients = recipe.getIngredients();
        int size = ingredients.size();
        if (size != 4 && size != 9) return false;
        Ingredient first = ingredients.get(0);
        if (first == null || first.isEmpty()) return false;
        for (Ingredient ingredient : ingredients) {
            if (ingredient == null || ingredient.isEmpty()) return false;
        }
        return ItemHelper.matchAllIngredients(ingredients);
    }

    /**
     * Matches Create 6.0.8 {@code create:automatic_packing} rules:
     * 2x2 or 3x3 identical-ingredient {@link CraftingRecipe}, excluding
     * {@link MechanicalCraftingRecipe} and automation-ignored recipes,
     * gated by {@code CRecipes.allowShapedSquareInPress}.
     */
    public static boolean isAutomaticPackingRecipe(@Nullable Recipe<?> recipe) {
        return isCompressibleSquareCrafting(recipe, CreateKineticSupport.allowShapedSquareInPress());
    }

    /** Pure testable overload for {@code automatic_packing}. */
    public static boolean isAutomaticPackingRecipe(
            @Nullable Recipe<?> recipe, boolean allowShapedSquareInPress) {
        return isCompressibleSquareCrafting(recipe, allowShapedSquareInPress);
    }

    /**
     * Matches Create 6.0.8 {@code create:automatic_shapeless} rules
     * ({@code MechanicalMixerBlockEntity.matchStaticFilters}):
     * shapeless {@link CraftingRecipe} ({@code !(r instanceof IShapedRecipe)}),
     * {@code ingredients.size() > 1}, not compressible by press ({@code !canCompress}),
     * not ignored in automation, gated by {@code CRecipes.allowShapelessInMixer}.
     */
    public static boolean isAutomaticShapelessRecipe(@Nullable Recipe<?> recipe) {
        return isAutomaticShapelessRecipe(
                recipe,
                CreateKineticSupport.allowShapelessInMixer(),
                CreateKineticSupport.allowShapedSquareInPress());
    }

    /** Pure testable overload for {@code automatic_shapeless}. */
    public static boolean isAutomaticShapelessRecipe(
            @Nullable Recipe<?> recipe,
            boolean allowShapelessInMixer,
            boolean allowShapedSquareInPress) {
        if (!allowShapelessInMixer
                || !(recipe instanceof CraftingRecipe)
                || recipe instanceof IShapedRecipe<?>
                || CreateExclusionRules.isExcludedRecipe(recipe)) {
            return false;
        }
        NonNullList<Ingredient> ingredients = recipe.getIngredients();
        if (ingredients.size() <= 1 || nonEmptyIngredientCount(ingredients) <= 1) {
            return false;
        }
        return !isCompressibleSquareCrafting(recipe, allowShapedSquareInPress);
    }

    public static boolean isMixerSupportedRecipe(@Nullable Recipe<?> recipe) {
        return isMixingRecipe(recipe) || isAutomaticShapelessRecipe(recipe);
    }

    public static boolean isCompactingSupportedRecipe(@Nullable Recipe<?> recipe) {
        return isCompactingRecipe(recipe) || isAutomaticPackingRecipe(recipe);
    }

    public static boolean matchesStaticFilter(
            OperatorKind kind,
            @Nullable Recipe<?> recipe,
            boolean allowShapelessInMixer,
            boolean allowShapedSquareInPress) {
        if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)
                || isStandaloneBasinBaseRecipe(recipe)) {
            return false;
        }
        return switch (kind) {
            case MIXER -> recipe instanceof MixingRecipe
                    || isAutomaticShapelessRecipe(recipe, allowShapelessInMixer, allowShapedSquareInPress);
            case COMPACTING_PRESS -> recipe instanceof CompactingRecipe
                    || isAutomaticPackingRecipe(recipe, allowShapedSquareInPress);
        };
    }

    // -------------------------------------------------------------------------
    // Heat & fluid helpers
    // -------------------------------------------------------------------------

    public static HeatCondition requiredHeat(@Nullable Recipe<?> recipe) {
        if (recipe instanceof BasinRecipe basinRecipe) {
            HeatCondition required = basinRecipe.getRequiredHeat();
            return required == null ? HeatCondition.NONE : required;
        }
        return HeatCondition.NONE;
    }

    /**
     * Checks heat satisfaction strictly via Create's {@link HeatCondition#testBlazeBurner}:
     * {@code NONE} accepts any; {@code HEATED} requires {@code >= FADING} (rejects {@code SMOULDERING});
     * {@code SUPERHEATED} requires {@code SEETHING} only.
     */
    public static boolean satisfiesHeat(
            @Nullable Recipe<?> recipe, @Nullable BlazeBurnerBlock.HeatLevel actual) {
        return CreateKineticSupport.satisfiesHeat(requiredHeat(recipe), actual);
    }

    public static List<FluidStack> expectedFluidOutputs(@Nullable Recipe<?> recipe) {
        if (!(recipe instanceof BasinRecipe basinRecipe)) return List.of();
        List<FluidStack> raw = basinRecipe.getFluidResults();
        if (raw == null || raw.isEmpty()) return List.of();
        List<FluidStack> out = new ArrayList<>(raw.size());
        for (FluidStack fluid : raw) {
            if (fluid != null && !fluid.isEmpty()) out.add(fluid.copy());
        }
        return List.copyOf(out);
    }

    /**
     * Extracts all required item and fluid {@link IngredientSpec}s for any basin-executable recipe
     * ({@link MixingRecipe}, {@link CompactingRecipe}, {@code automatic_shapeless}, or
     * {@code automatic_packing}). Returns {@code null} if the recipe has no valid inputs or if
     * any required fluid ingredient cannot be converted to a token spec (fail-closed).
     */
    @Nullable
    public static List<IngredientSpec> ingredientSpecsFor(
            @Nullable Recipe<?> recipe, @Nullable Item fluidTokenItem) {
        if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)
                || isStandaloneBasinBaseRecipe(recipe)) {
            return null;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : recipe.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        if (recipe instanceof BasinRecipe basinRecipe) {
            for (FluidIngredient fluidIngredient : basinRecipe.getFluidIngredients()) {
                if (fluidIngredient == null || fluidIngredient == FluidIngredient.EMPTY) continue;
                IngredientSpec fluidSpec = fluidTokenItem != null
                        ? CreateFluidIngredients.toIngredientSpec(fluidIngredient, fluidTokenItem)
                        : CreateFluidIngredients.toIngredientSpec(fluidIngredient);
                if (fluidSpec == null) return null;
                specs.add(fluidSpec);
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    // -------------------------------------------------------------------------
    // Basin capacity validation (9 item slots x 64; 2 distinct fluids x 1000 mB)
    // -------------------------------------------------------------------------

    /**
     * Validates that all planned item inputs fit into a fresh 9-slot {@code BasinInventory}
     * when inserted via {@link ItemHandlerHelper#insertItemStacked}.
     */
    public static boolean validateBasinItemInputCapacity(List<ItemStack> itemInputs) {
        if (itemInputs == null || itemInputs.isEmpty()) return true;
        ItemStackHandler probe = new ItemStackHandler(MAX_INPUT_ITEM_SLOTS);
        for (ItemStack stack : itemInputs) {
            if (stack == null || stack.isEmpty()) continue;
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(probe, stack.copy(), false);
            if (!leftover.isEmpty()) return false;
        }
        return true;
    }

    /**
     * Validates that all planned fluid inputs obey Create's {@code BasinBlockEntity.inputTank}
     * contract ({@code enforceVariety = true}): at most 2 distinct fluids, and each fluid's
     * combined volume is strictly {@code <= 1000 mB}.
     */
    public static boolean validateBasinFluidInputCapacity(List<FluidStack> fluidInputs) {
        if (fluidInputs == null || fluidInputs.isEmpty()) return true;
        List<FluidStack> merged = new ArrayList<>(MAX_INPUT_FLUID_TANKS);
        for (FluidStack fluid : fluidInputs) {
            if (fluid == null || fluid.isEmpty()) continue;
            if (fluid.getAmount() <= 0 || fluid.getAmount() > TANK_CAPACITY_MB) return false;
            boolean combined = false;
            for (FluidStack existing : merged) {
                if (existing.isFluidEqual(fluid)) {
                    int sum = existing.getAmount() + fluid.getAmount();
                    if (sum > TANK_CAPACITY_MB) return false;
                    existing.setAmount(sum);
                    combined = true;
                    break;
                }
            }
            if (!combined) {
                if (merged.size() >= MAX_INPUT_FLUID_TANKS) return false;
                merged.add(fluid.copy());
            }
        }
        return true;
    }

    /** Validates recipe-level fluid ingredient constraints before material extraction. */
    public static boolean validateRecipeFluidBounds(@Nullable Recipe<?> recipe) {
        if (!(recipe instanceof BasinRecipe basinRecipe)) return true;
        List<FluidIngredient> inputs = basinRecipe.getFluidIngredients();
        int nonEmpty = 0;
        for (FluidIngredient fluid : inputs) {
            if (fluid == null || fluid == FluidIngredient.EMPTY) continue;
            if (fluid.getRequiredAmount() <= 0 || fluid.getRequiredAmount() > TANK_CAPACITY_MB) {
                return false;
            }
            if (++nonEmpty > MAX_INPUT_FLUID_TANKS) return false;
        }
        List<FluidStack> outputs = basinRecipe.getFluidResults();
        int nonEmptyOut = 0;
        for (FluidStack fluid : outputs) {
            if (fluid == null || fluid.isEmpty()) continue;
            if (fluid.getAmount() > TANK_CAPACITY_MB) return false;
            if (++nonEmptyOut > MAX_OUTPUT_FLUID_TANKS) return false;
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Basin FilteringBehaviour check (1:1 with Create BasinRecipe.match bytecode)
    // -------------------------------------------------------------------------

    /**
     * Exact mirror of Create 6.0.8 {@code BasinRecipe.match(basin, recipe)} filter logic:
     * <ul>
     *     <li>If the basin filter is inactive or empty, all recipes pass.</li>
     *     <li>If {@code recipe} is a {@link BasinRecipe} with no item results and at least one
     *     fluid result, tests {@code filter.test(fluidResults.get(0))}.</li>
     *     <li>Otherwise tests {@code filter.test(recipe.getResultItem(access))}.</li>
     * </ul>
     */
    public static boolean filterAllowsRecipe(
            @Nullable FilteringBehaviour filter,
            @Nullable Recipe<?> recipe,
            RegistryAccess access) {
        if (recipe == null) return false;
        if (filter == null || !filter.isActive() || filter.getFilter().isEmpty()) {
            return true;
        }
        return filterAllowsPrimaryOutput(filter::test, filter::test, recipe, access);
    }

    /** Pure testable filter check mirroring {@code BasinRecipe.match} bytecode. */
    public static boolean filterAllowsPrimaryOutput(
            Predicate<ItemStack> itemFilter,
            Predicate<FluidStack> fluidFilter,
            @Nullable Recipe<?> recipe,
            RegistryAccess access) {
        if (recipe == null) return false;
        if (recipe instanceof BasinRecipe basinRecipe
                && basinRecipe.getRollableResults().isEmpty()
                && !basinRecipe.getFluidResults().isEmpty()) {
            return fluidFilter.test(basinRecipe.getFluidResults().get(0));
        }
        ItemStack result = primaryItemOutput(recipe, access);
        return itemFilter.test(result);
    }

    private static ItemStack primaryItemOutput(Recipe<?> recipe, RegistryAccess access) {
        if (recipe instanceof BasinRecipe basinRecipe && !basinRecipe.getRollableResults().isEmpty()) {
            return basinRecipe.getRollableResults().get(0).getStack();
        }
        ItemStack result = recipe.getResultItem(access);
        return result == null ? ItemStack.EMPTY : result;
    }

    // -------------------------------------------------------------------------
    // Native Basin input matching & selection conflict simulator
    // -------------------------------------------------------------------------

    /**
     * Pure non-mutating simulation of {@code BasinRecipe.apply}'s input matching phase:
     * verifies every item ingredient and every fluid ingredient of {@code candidate}
     * can be satisfied simultaneously from {@code plannedItems} and {@code plannedFluids}.
     */
    public static boolean matchesBasinInputs(
            @Nullable Recipe<?> candidate,
            List<ItemStack> plannedItems,
            List<FluidStack> plannedFluids) {
        if (candidate == null) return false;

        int[] remainingItems = new int[plannedItems.size()];
        for (int i = 0; i < plannedItems.size(); i++) {
            ItemStack s = plannedItems.get(i);
            remainingItems[i] = (s == null || s.isEmpty()) ? 0 : s.getCount();
        }
        for (Ingredient ingredient : candidate.getIngredients()) {
            if (ingredient == null || ingredient.isEmpty()) continue;
            boolean matched = false;
            for (int i = 0; i < plannedItems.size(); i++) {
                if (remainingItems[i] <= 0) continue;
                ItemStack stack = plannedItems.get(i);
                if (ingredient.test(stack)) {
                    remainingItems[i]--;
                    matched = true;
                    break;
                }
            }
            if (!matched) return false;
        }

        if (candidate instanceof BasinRecipe basinRecipe) {
            List<FluidIngredient> fluidIngredients = basinRecipe.getFluidIngredients();
            if (!fluidIngredients.isEmpty()) {
                int[] remainingFluids = new int[plannedFluids.size()];
                for (int i = 0; i < plannedFluids.size(); i++) {
                    FluidStack f = plannedFluids.get(i);
                    remainingFluids[i] = (f == null || f.isEmpty()) ? 0 : f.getAmount();
                }
                for (FluidIngredient fluidIngredient : fluidIngredients) {
                    if (fluidIngredient == null || fluidIngredient == FluidIngredient.EMPTY) continue;
                    int requiredAmount = fluidIngredient.getRequiredAmount();
                    if (requiredAmount <= 0) continue;
                    int stillNeeded = requiredAmount;
                    for (int i = 0; i < plannedFluids.size() && stillNeeded > 0; i++) {
                        if (remainingFluids[i] <= 0) continue;
                        FluidStack candidateFluid = plannedFluids.get(i);
                        if (!CreateFluidIngredients.matchesTypeOnly(fluidIngredient, candidateFluid)) {
                            continue;
                        }
                        int take = Math.min(stillNeeded, remainingFluids[i]);
                        remainingFluids[i] -= take;
                        stillNeeded -= take;
                    }
                    if (stillNeeded > 0) return false;
                }
            }
        }
        return true;
    }

    /**
     * Simulates Create 6.0.8's exact basin recipe selection order:
     * <ol>
     *     <li>Filter base recipes by operator static filter, heat, basin filter, and inputs.</li>
     *     <li>Sort matching base recipes descending by {@code recipe.getIngredients().size()}
     *     (exact {@code BasinOperatingBlockEntity} comparator).</li>
     *     <li>For {@link OperatorKind#MIXER}, append matching potion brewing recipes AFTER
     *     the sorted base list (exact {@code MechanicalMixerBlockEntity} order).</li>
     *     <li>Verify {@code target} unambiguously wins index 0 without higher-priority steal
     *     or equal-priority tie.</li>
     * </ol>
     */
    public static SelectionOutcome evaluateNativeSelection(
            OperatorKind kind,
            Recipe<?> target,
            Collection<? extends Recipe<?>> basePool,
            Collection<MixingRecipe> potionPool,
            List<ItemStack> plannedItems,
            List<FluidStack> plannedFluids,
            BlazeBurnerBlock.HeatLevel heatLevel,
            Predicate<ItemStack> itemFilter,
            Predicate<FluidStack> fluidFilter,
            RegistryAccess access,
            boolean allowShapelessInMixer,
            boolean allowShapedSquareInPress,
            boolean allowBrewingInMixer) {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(target, "target");

        List<Recipe<?>> matchedBase = new ArrayList<>();
        for (Recipe<?> candidate : basePool) {
            if (!matchesStaticFilter(kind, candidate, allowShapelessInMixer, allowShapedSquareInPress)) {
                continue;
            }
            if (!satisfiesHeat(candidate, heatLevel)) continue;
            if (!filterAllowsPrimaryOutput(itemFilter, fluidFilter, candidate, access)) continue;
            if (!matchesBasinInputs(candidate, plannedItems, plannedFluids)) continue;
            matchedBase.add(candidate);
        }
        // Exact BasinOperatingBlockEntity comparator: descending item-ingredient count.
        matchedBase.sort(Comparator.comparingInt((Recipe<?> r) -> r.getIngredients().size()).reversed());

        List<MixingRecipe> matchedPotions = new ArrayList<>();
        if (kind == OperatorKind.MIXER && allowBrewingInMixer && potionPool != null) {
            for (MixingRecipe potionRecipe : potionPool) {
                if (potionRecipe == null || CreateExclusionRules.isExcludedRecipe(potionRecipe)) continue;
                if (!satisfiesHeat(potionRecipe, heatLevel)) continue;
                if (!filterAllowsPrimaryOutput(itemFilter, fluidFilter, potionRecipe, access)) continue;
                if (!matchesBasinInputs(potionRecipe, plannedItems, plannedFluids)) continue;
                matchedPotions.add(potionRecipe);
            }
        }

        List<Recipe<?>> ordered = new ArrayList<>(matchedBase.size() + matchedPotions.size());
        ordered.addAll(matchedBase);
        ordered.addAll(matchedPotions);

        boolean targetFound = false;
        boolean targetInBase = false;
        for (Recipe<?> candidate : matchedBase) {
            if (sameRecipeId(candidate, target)) {
                targetFound = true;
                targetInBase = true;
                break;
            }
        }
        if (!targetFound) {
            for (MixingRecipe candidate : matchedPotions) {
                if (sameRecipeId(candidate, target)) {
                    targetFound = true;
                    break;
                }
            }
        }
        if (!targetFound || ordered.isEmpty()) {
            return SelectionOutcome.noMatch();
        }

        Recipe<?> winner = ordered.get(0);
        if (!sameRecipeId(winner, target)) {
            return SelectionOutcome.overridden(winner);
        }

        // Check for ambiguous equal-priority ties where Create's RecipeTrie/HashMap iteration order is non-deterministic.
        if (targetInBase) {
            int targetSize = target.getIngredients().size();
            for (Recipe<?> candidate : matchedBase) {
                if (!sameRecipeId(candidate, target) && candidate.getIngredients().size() == targetSize) {
                    return SelectionOutcome.ambiguous(candidate);
                }
            }
        } else {
            for (MixingRecipe candidate : matchedPotions) {
                if (!sameRecipeId(candidate, target)) {
                    return SelectionOutcome.ambiguous(candidate);
                }
            }
        }
        return SelectionOutcome.unique();
    }

    /** 真实世界选方冲突预检：按具体 {@code RecipeType} 精准拉取候选配方，避免扫描全服 {@code getRecipes()}。 */
    public static SelectionOutcome evaluateNativeSelection(
            ServerLevel level,
            OperatorKind kind,
            BasinBlockEntity basin,
            Recipe<?> target,
            List<ItemStack> plannedItems,
            List<FluidStack> plannedFluids) {
        FilteringBehaviour filter = basin.getFilter();
        boolean filterActive = filter != null && filter.isActive() && !filter.getFilter().isEmpty();
        Predicate<ItemStack> itemFilter = filterActive ? filter::test : stack -> true;
        Predicate<FluidStack> fluidFilter = filterActive ? filter::test : fluid -> true;
        BlazeBurnerBlock.HeatLevel heat = CreateKineticSupport.heatLevelBelow(level, basin.getBlockPos());

        boolean allowShapeless = CreateKineticSupport.allowShapelessInMixer();
        boolean allowSquare = CreateKineticSupport.allowShapedSquareInPress();
        boolean allowBrewing = CreateKineticSupport.allowBrewingInMixer();

        List<MixingRecipe> potionPool = kind == OperatorKind.MIXER && allowBrewing
                ? CreatePotionMixingCatalog.allRecipes()
                : List.of();
        Collection<? extends Recipe<?>> basePool = collectTypedBasinPool(
                level.getRecipeManager(), kind, allowShapeless, allowSquare);
        return evaluateNativeSelection(
                kind,
                target,
                basePool,
                potionPool,
                plannedItems,
                plannedFluids,
                heat,
                itemFilter,
                fluidFilter,
                level.registryAccess(),
                allowShapeless,
                allowSquare,
                allowBrewing);
    }

    /**
     * 仅按当前操作机相关的 {@code RecipeType} 检索候选列表（{@code MIXING}/{@code COMPACTING}
     * 以及按配置开关按需追加 {@code CRAFTING}），彻底避免扫描熔炼、锻造及其他模组的数万条无关配方。
     * 在未初始化 Forge 注册表或仅桩化 {@code getRecipes()} 的轻量单测中优雅回退至 {@code getRecipes()}。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static Collection<? extends Recipe<?>> collectTypedBasinPool(
            RecipeManager manager,
            OperatorKind kind,
            boolean allowShapelessInMixer,
            boolean allowShapedSquareInPress) {
        if (manager == null) return List.of();
        List<Recipe<?>> typed = new ArrayList<>();
        boolean primaryAvailable = false;
        try {
            RecipeType primaryType = kind == OperatorKind.MIXER
                    ? AllRecipeTypes.MIXING.getType()
                    : AllRecipeTypes.COMPACTING.getType();
            if (primaryType != null) {
                List<?> primaryRecipes = manager.getAllRecipesFor(primaryType);
                if (primaryRecipes != null) {
                    primaryAvailable = true;
                    for (Object r : primaryRecipes) {
                        if (r instanceof Recipe<?> recipe) typed.add(recipe);
                    }
                }
            }
        } catch (RuntimeException | LinkageError ignored) {
            primaryAvailable = false;
        }

        if (!primaryAvailable) {
            Collection<Recipe<?>> fallback = manager.getRecipes();
            return fallback == null ? List.of() : fallback;
        }

        boolean needCrafting = kind == OperatorKind.MIXER ? allowShapelessInMixer : allowShapedSquareInPress;
        if (needCrafting) {
            try {
                List<CraftingRecipe> craftingRecipes = manager.getAllRecipesFor(RecipeType.CRAFTING);
                if (craftingRecipes != null) {
                    typed.addAll(craftingRecipes);
                }
            } catch (RuntimeException | LinkageError ignored) {
                // 测试桩未配置 CRAFTING 列表时不影响主类型配方。
            }
        }
        return typed;
    }

    private static boolean sameRecipeId(Recipe<?> a, Recipe<?> b) {
        return a == b || Objects.equals(a.getId(), b.getId());
    }

    private static int nonEmptyIngredientCount(List<Ingredient> ingredients) {
        int count = 0;
        for (Ingredient ingredient : ingredients) {
            if (ingredient != null && !ingredient.isEmpty()) count++;
        }
        return count;
    }
}
