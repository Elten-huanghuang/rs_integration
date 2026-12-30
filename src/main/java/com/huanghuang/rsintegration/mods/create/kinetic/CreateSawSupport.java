package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.recipe.RecipeAliasHooks;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.box.PackageItem;
import com.simibubi.create.content.processing.recipe.ProcessingInventory;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Orientation, filter, multi-output ambiguity guard, {@code StonecutterRecipe} alias,
 * and zero-eject interception helpers for Create 6.0.8 {@link SawBlockEntity}.
 */
public final class CreateSawSupport {
    /** Default Create saw processing duration when recipe omits duration (including StonecutterRecipe). */
    public static final int DEFAULT_CUTTING_DURATION = 50;
    /** Create 6.0.8 post-apply slide-out buffer duration set in {@code SawBlockEntity.tick()}. */
    public static final float POST_APPLY_SLIDE_DURATION = 20.0F;

    public enum SelectionOutcome {
        MATCHED,
        STONECUTTING_DISABLED,
        PACKAGE_INPUT,
        SEQUENCED_CONFLICT,
        FILTER_MISMATCH,
        AMBIGUOUS_MULTI_OUTPUT,
        NO_MATCH_OR_CONFLICT
    }

    public record SelectionReport(
            SelectionOutcome outcome,
            int matchingCandidateCount,
            @Nullable String errorLangKey) {

        public boolean isMatched() {
            return outcome == SelectionOutcome.MATCHED;
        }

        @Nullable
        public Component errorMessage() {
            return errorLangKey == null ? null : Component.translatable(errorLangKey);
        }
    }

    private static final RecipeAliasHooks.AliasSupport STONECUTTING_ALIAS =
            new RecipeAliasHooks.AliasSupport() {
                @Override
                public String aliasModTypeId() {
                    return CreateModIds.ID_SAW;
                }

                @Override
                public boolean isCompatibleRecipe(@Nullable Recipe<?> recipe) {
                    return isSupportedStonecuttingRecipe(recipe);
                }

                @Override
                public boolean isRequestedAlias(
                        ServerPlayer player, Recipe<?> recipe,
                        @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
                    return isRequestedSawStonecutting(player, recipe, dimension, position);
                }

                @Override
                public ItemStack convertResult(ItemStack original) {
                    return original == null ? ItemStack.EMPTY : original.copy();
                }

                @Override
                @Nullable
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable ModType type, @Nullable List<IngredientSpec> specs,
                        Recipe<?> recipe, RegistryAccess access) {
                    return specs;
                }

                @Override
                @Nullable
                public List<IngredientSpec> adaptIngredientSpecs(
                        @Nullable List<IngredientSpec> specs, Recipe<?> recipe, RegistryAccess access) {
                    return specs;
                }
            };

    private CreateSawSupport() {}

    public static void registerStonecuttingAlias() {
        RecipeAliasHooks.register(STONECUTTING_ALIAS);
    }

    public static boolean isSupportedStonecuttingRecipe(@Nullable Recipe<?> recipe) {
        return recipe instanceof StonecutterRecipe
                && CreateKineticSupport.allowStonecuttingOnSaw()
                && !CreateExclusionRules.isExcludedRecipe(recipe);
    }

    static boolean isRequestedSawStonecutting(
            @Nullable ServerPlayer player, @Nullable Recipe<?> recipe,
            @Nullable ResourceLocation dimension, @Nullable BlockPos position) {
        if (player == null || dimension == null || position == null
                || !isSupportedStonecuttingRecipe(recipe)) {
            return false;
        }
        ModType sawType = ModType.findById(CreateModIds.ID_SAW);
        if (sawType == null) return false;
        boolean boundAtPos = AltarBindingRegistry.getBoundMachinesForType(player, sawType)
                .stream().anyMatch(m -> dimension.equals(m.dim()) && position.equals(m.pos()));
        if (boundAtPos) return true;
        var server = player.getServer();
        if (server == null) return false;
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        if (!CreateKineticSupport.isPosLoaded(level, position)) return false;
        return level.getBlockEntity(position) instanceof SawBlockEntity;
    }

    // -------------------------------------------------------------------------
    // Orientation & Binding Validation (FACING == Direction.UP strictly required)
    // -------------------------------------------------------------------------

    public static boolean isUpwardSaw(@Nullable BlockState state) {
        return state != null
                && state.getBlock() instanceof SawBlock
                && state.hasProperty(SawBlock.FACING)
                && state.getValue(SawBlock.FACING) == Direction.UP;
    }

    public static boolean isUpwardSaw(@Nullable SawBlockEntity saw) {
        return saw != null && !saw.isRemoved() && isUpwardSaw(saw.getBlockState());
    }

    @Nullable
    public static Component validateSawBinding(Level level, BlockPos sawPos) {
        if (!CreateKineticSupport.isPosLoaded(level, sawPos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        BlockState state = level.getBlockState(sawPos);
        if (!isUpwardSaw(state)) {
            return Component.translatable("rsi.create.error.saw_must_face_up");
        }
        return null;
    }

    /**
     * Live state rule for {@link CuttingRecipe} and {@link StonecutterRecipe}.
     *
     * <p>CRITICAL: For {@link StonecutterRecipe}, returns {@code true} whenever {@code be} is NOT
     * a {@link SawBlockEntity} (for example {@code null} on a vanilla {@code StonecutterBlock})
     * so vanilla stonecutters are never disturbed.</p>
     */
    public static boolean acceptsSawRecipe(@Nullable BlockEntity be, @Nullable Recipe<?> recipe) {
        if (recipe == null) return true;
        if (recipe instanceof StonecutterRecipe) {
            if (!(be instanceof SawBlockEntity saw)) {
                return true;
            }
            if (!CreateKineticSupport.allowStonecuttingOnSaw()
                    || CreateExclusionRules.isExcludedRecipe(recipe)) {
                return false;
            }
            return acceptsOnSawEntity(saw, recipe);
        }
        if (recipe instanceof CuttingRecipe) {
            if (!(be instanceof SawBlockEntity saw)) return false;
            if (CreateExclusionRules.isExcludedRecipe(recipe)) return false;
            return acceptsOnSawEntity(saw, recipe);
        }
        return true;
    }

    private static boolean acceptsOnSawEntity(SawBlockEntity saw, Recipe<?> recipe) {
        if (!isUpwardSaw(saw)) return false;
        Level level = saw.getLevel();
        RegistryAccess access = level != null ? level.registryAccess() : RegistryAccess.EMPTY;
        ItemStack result = recipe.getResultItem(access);
        if (result == null || result.isEmpty()) return false;
        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(saw);
        // Empty filter stays accepted here so preview/prepare can surface the actionable
        // "set target output in filter slot" message when multiple outputs exist;
        // a non-empty filter that rejects the target output is blocked immediately here.
        if (hasConfiguredFilter(filter) && !filter.test(result)) {
            return false;
        }
        return true;
    }

    public static boolean hasConfiguredFilter(@Nullable FilteringBehaviour filter) {
        if (filter == null || !filter.isActive()) return false;
        ItemStack filterStack = filter.getFilter();
        return filterStack != null && !filterStack.isEmpty();
    }

    // -------------------------------------------------------------------------
    // Faithful SawBlockEntity.getRecipes() simulation & multi-output guard
    // -------------------------------------------------------------------------

    /**
     * Simulates Create 6.0.8 {@code SawBlockEntity.getRecipes()} for {@code input} under the saw's
     * live {@link FilteringBehaviour} and server config {@code allowStonecuttingOnSaw}.
     */
    public static SelectionReport evaluateSelection(
            Level level, SawBlockEntity saw, Recipe<?> targetRecipe, ItemStack input) {
        if (input == null || input.isEmpty()) {
            return report(SelectionOutcome.NO_MATCH_OR_CONFLICT, 0);
        }
        if (isPackageItem(input)) {
            return report(SelectionOutcome.PACKAGE_INPUT, 0);
        }
        boolean allowStonecutting = CreateKineticSupport.allowStonecuttingOnSaw();
        if (targetRecipe instanceof StonecutterRecipe && !allowStonecutting) {
            return report(SelectionOutcome.STONECUTTING_DISABLED, 0);
        }

        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(saw);
        boolean filterConfigured = hasConfiguredFilter(filter);
        Predicate<ItemStack> filterPredicate = stack -> filter == null || !filter.isActive() || filter.test(stack);

        boolean sequencedPreempts = false;
        try {
            Optional<CuttingRecipe> seq = SequencedAssemblyRecipe.getRecipe(
                    level, input, AllRecipeTypes.CUTTING.getType(), CuttingRecipe.class);
            if (seq.isPresent() && filterPredicate.test(seq.get().getResultItem(level.registryAccess()))) {
                sequencedPreempts = true;
            }
        } catch (RuntimeException | LinkageError ignored) {
            // Headless test without registered recipe types.
        }

        List<Recipe<?>> pool = collectWorldSawRecipes(level, allowStonecutting);
        return evaluateCandidateList(
                pool, targetRecipe, input, filterPredicate, filterConfigured,
                allowStonecutting, sequencedPreempts, level.registryAccess());
    }

    /**
     * Pure selection evaluator mirroring {@code SawBlockEntity.getRecipes()}:
     * <ol>
     *     <li>Rejects Create 6.0 packages (unpacked instead of cut).</li>
     *     <li>Respects {@code allowStonecuttingOnSaw} toggle.</li>
     *     <li>Detects {@code SequencedAssemblyRecipe} cutting preemption under current filter.</li>
     *     <li>Rejects mismatched active filter immediately.</li>
     *     <li>Filters candidates by {@code !isExcludedRecipe}, first-ingredient match, and filter test.</li>
     *     <li>Hard-blocks when {@code candidates.size() > 1} (which would trigger Create's
     *     {@code recipeIndex} round-robin cycling to the wrong output!).</li>
     * </ol>
     */
    public static SelectionReport evaluateCandidateList(
            List<? extends Recipe<?>> availableSawRecipes,
            Recipe<?> targetRecipe,
            ItemStack input,
            Predicate<ItemStack> filterPredicate,
            boolean filterConfigured,
            boolean allowStonecutting,
            boolean sequencedPreempts,
            RegistryAccess access) {
        if (input == null || input.isEmpty() || targetRecipe == null) {
            return report(SelectionOutcome.NO_MATCH_OR_CONFLICT, 0);
        }
        if (isPackageItem(input)) {
            return report(SelectionOutcome.PACKAGE_INPUT, 0);
        }
        if (targetRecipe instanceof StonecutterRecipe && !allowStonecutting) {
            return report(SelectionOutcome.STONECUTTING_DISABLED, 0);
        }
        if (CreateExclusionRules.isExcludedRecipe(targetRecipe)) {
            return report(SelectionOutcome.NO_MATCH_OR_CONFLICT, 0);
        }
        if (sequencedPreempts) {
            return report(SelectionOutcome.SEQUENCED_CONFLICT, 0);
        }

        ItemStack targetResult = targetRecipe.getResultItem(access);
        if (filterConfigured && !filterPredicate.test(targetResult)) {
            return report(SelectionOutcome.FILTER_MISMATCH, 0);
        }

        List<Recipe<?>> matched = new ArrayList<>();
        boolean containsTarget = false;
        if (availableSawRecipes != null) {
            for (Recipe<?> candidate : availableSawRecipes) {
                if (candidate == null || CreateExclusionRules.isExcludedRecipe(candidate)) continue;
                if (candidate instanceof StonecutterRecipe && !allowStonecutting) continue;
                if (!firstIngredientMatches(candidate, input)) continue;
                ItemStack result = candidate.getResultItem(access);
                if (!filterPredicate.test(result)) continue;
                matched.add(candidate);
                if (targetRecipe.getId().equals(candidate.getId())) {
                    containsTarget = true;
                }
            }
        }

        if (matched.isEmpty()) {
            return report(SelectionOutcome.NO_MATCH_OR_CONFLICT, 0);
        }
        if (matched.size() == 1 && containsTarget) {
            return report(SelectionOutcome.MATCHED, 1);
        }
        if (matched.size() > 1 && containsTarget) {
            return report(SelectionOutcome.AMBIGUOUS_MULTI_OUTPUT, matched.size());
        }
        return report(SelectionOutcome.NO_MATCH_OR_CONFLICT, matched.size());
    }

    private static List<Recipe<?>> collectWorldSawRecipes(Level level, boolean allowStonecutting) {
        RecipeManager manager = level.getRecipeManager();
        List<Recipe<?>> all = new ArrayList<>();
        RecipeType<?> cuttingType = null;
        try {
            cuttingType = AllRecipeTypes.CUTTING.getType();
        } catch (RuntimeException | LinkageError ignored) {
            // Fall back to class check below when registry object is unbound in tests.
        }
        RecipeType<?> woodcuttingType = null;
        try {
            woodcuttingType = SawBlockEntity.woodcuttingRecipeType.get();
        } catch (RuntimeException | LinkageError ignored) {
            // Optional druidcraft compat; null when absent.
        }

        for (Recipe<?> recipe : manager.getRecipes()) {
            if (recipe == null) continue;
            RecipeType<?> type = recipe.getType();
            boolean isCutting = (cuttingType != null && type == cuttingType) || recipe instanceof CuttingRecipe;
            boolean isWoodcutting = woodcuttingType != null && type == woodcuttingType;
            boolean isStonecutting = allowStonecutting
                    && (type == RecipeType.STONECUTTING || recipe instanceof StonecutterRecipe);
            if (isCutting || isWoodcutting || isStonecutting) {
                all.add(recipe);
            }
        }
        return all;
    }

    private static boolean firstIngredientMatches(Recipe<?> recipe, ItemStack input) {
        var ingredients = recipe.getIngredients();
        return !ingredients.isEmpty() && ingredients.get(0).test(input);
    }

    static boolean isPackageItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        try {
            return PackageItem.isPackage(stack);
        } catch (RuntimeException | LinkageError ignored) {
            return stack.getItem() instanceof PackageItem;
        }
    }

    private static SelectionReport report(SelectionOutcome outcome, int count) {
        String key = switch (outcome) {
            case MATCHED -> null;
            case STONECUTTING_DISABLED -> "rsi.create.error.saw_stonecutting_disabled";
            case PACKAGE_INPUT -> "rsi.create.error.saw_package_input";
            case SEQUENCED_CONFLICT -> "rsi.create.error.saw_sequenced_conflict";
            case FILTER_MISMATCH -> "rsi.create.error.saw_filter_mismatch";
            case AMBIGUOUS_MULTI_OUTPUT -> "rsi.create.error.saw_filter_required";
            case NO_MATCH_OR_CONFLICT -> "rsi.create.error.saw_recipe_conflict";
        };
        return new SelectionReport(outcome, count, key);
    }

    // -------------------------------------------------------------------------
    // Processing step, progress, and zero-eject slot interception
    // -------------------------------------------------------------------------

    /** Exact Create 6.0.8 Saw tick step: {@code Mth.clamp(Math.abs(speed) / 24f, 1f, 128f)}. */
    public static float processingStep(float speed) {
        if (!Float.isFinite(speed) || speed == 0.0F) return 1.0F;
        return Mth.clamp(Math.abs(speed) / 24.0F, 1.0F, 128.0F);
    }

    /**
     * Returns true when {@code appliedRecipe == true} and the next saw tick would drop
     * {@code remainingTime <= 0} and eject items to funnel/belt/world.
     */
    public static boolean shouldInterceptBeforeEject(
            boolean appliedRecipe, float remainingTime, float speed) {
        if (!appliedRecipe) return false;
        return remainingTime <= processingStep(speed) + 0.001F;
    }

    /**
     * Intercepts output slots {@code 1..slots-1} and resets {@link ProcessingInventory} back to
     * {@link SawBlockEntity}'s exact idle state ({@code remainingTime = -1f}, {@code appliedRecipe = false}).
     */
    public static List<ItemStack> interceptOutputsAndReset(ProcessingInventory inventory) {
        if (inventory == null) return List.of();
        List<ItemStack> outputs = new ArrayList<>();
        for (int i = 1; i < inventory.getSlots(); i++) {
            ItemStack stack = inventory.getStackInSlot(i);
            if (!stack.isEmpty()) {
                outputs.add(stack.copy());
            }
        }
        resetInventoryToIdle(inventory);
        return outputs;
    }

    public static void resetInventoryToIdle(ProcessingInventory inventory) {
        if (inventory == null) return;
        inventory.clear();
        inventory.remainingTime = -1.0F;
        inventory.recipeDuration = 0.0F;
        inventory.appliedRecipe = false;
    }

    public static int baseCuttingDuration(@Nullable Recipe<?> recipe) {
        if (recipe instanceof CuttingRecipe cr && cr.getProcessingDuration() > 0) {
            return cr.getProcessingDuration();
        }
        return DEFAULT_CUTTING_DURATION;
    }

    public static MachineCycleProgress computeProgress(
            float remainingTime, boolean appliedRecipe, int baseCutDuration) {
        int cutTicks = Math.max(1, baseCutDuration);
        int slideTicks = Math.round(POST_APPLY_SLIDE_DURATION);
        long total = (long) cutTicks + slideTicks;
        if (!Float.isFinite(remainingTime) || remainingTime < 0.0F) {
            return MachineCycleProgress.UNKNOWN;
        }
        long completed;
        if (!appliedRecipe) {
            float clamped = Math.max(0.0F, Math.min(cutTicks, remainingTime));
            completed = Math.round(cutTicks - clamped);
        } else {
            float clamped = Math.max(0.0F, Math.min(POST_APPLY_SLIDE_DURATION, remainingTime));
            completed = cutTicks + Math.round(POST_APPLY_SLIDE_DURATION - clamped);
        }
        completed = Math.max(0L, Math.min(total, completed));
        return MachineCycleProgress.of(completed, total);
    }
}
