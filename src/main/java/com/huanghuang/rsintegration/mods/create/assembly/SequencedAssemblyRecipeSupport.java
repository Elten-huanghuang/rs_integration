package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingOutput;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedRecipe;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Generic analyzer and NBT protocol utilities for ANY Create 6.0.8 {@link SequencedAssemblyRecipe}
 * (including vanilla Create's {@code precision_mechanism}, {@code sturdy_sheet}, {@code track},
 * and arbitrary datapack/addon sequences using {@code deploying}, {@code pressing},
 * {@code filling}, {@code cutting}, {@code keepHeldItem}, durability tools, and multi-loop runs).
 *
 * <p>Sub-step {@link SequencedRecipe} entries are NEVER registered or exposed as standalone recipes;
 * they exist solely inside {@link AnalyzedAssembly} to drive the real physical pipeline.</p>
 */
public final class SequencedAssemblyRecipeSupport {
    /** Exact Create 6.0.8 root NBT compound key written by {@code SequencedAssemblyRecipe#advance}. */
    public static final String NBT_ROOT = "SequencedAssembly";
    public static final String NBT_ID = "id";
    public static final String NBT_STEP = "Step";
    public static final String NBT_PROGRESS = "Progress";

    /** Spout internal tank maximum capacity in Create 6.0.8 (1000 mB). */
    public static final int MAX_SPOUT_FLUID_MB = 1000;

    private SequencedAssemblyRecipeSupport() {}

    public enum AssemblyStepKind {
        DEPLOYING(CreateModIds.ID_DEPLOYER, "rsi.create.machine.deployer"),
        PRESSING(CreateModIds.ID_PRESS, "rsi.create.machine.press"),
        FILLING(CreateModIds.ID_SPOUT, "rsi.create.machine.spout"),
        CUTTING(CreateModIds.ID_SAW, "rsi.create.machine.saw");

        private final String modTypeId;
        private final String displayLangKey;

        AssemblyStepKind(String modTypeId, String displayLangKey) {
            this.modTypeId = modTypeId;
            this.displayLangKey = displayLangKey;
        }

        public String modTypeId() {
            return modTypeId;
        }

        public String displayLangKey() {
            return displayLangKey;
        }
    }

    public record AnalyzedStep(
            int sequenceIndex,
            AssemblyStepKind kind,
            ProcessingRecipe<?> subRecipe,
            int aggregatedInputSlot,
            @Nullable Ingredient extraItemIngredient,
            boolean keepHeldItem,
            boolean durabilityTool,
            @Nullable FluidIngredient extraFluidIngredient,
            int requiredFluidMb,
            ItemStack declaredStepResult) {
        public AnalyzedStep {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(subRecipe, "subRecipe");
            declaredStepResult = declaredStepResult == null ? ItemStack.EMPTY : declaredStepResult.copy();
        }

        public boolean hasExtraInput() {
            return aggregatedInputSlot >= 0;
        }

        public boolean isReusableHeld() {
            return keepHeldItem || durabilityTool;
        }
    }

    public record AnalyzedAssembly(
            ResourceLocation recipeId,
            Ingredient baseIngredient,
            ItemStack transitionalItem,
            int loops,
            List<AnalyzedStep> sequenceSteps,
            int totalSteps,
            Set<AssemblyStepKind> requiredKinds,
            List<IngredientSpec> aggregatedInputs) {
        public AnalyzedAssembly {
            Objects.requireNonNull(recipeId, "recipeId");
            Objects.requireNonNull(baseIngredient, "baseIngredient");
            transitionalItem = transitionalItem == null ? ItemStack.EMPTY : transitionalItem.copy();
            sequenceSteps = List.copyOf(sequenceSteps);
            requiredKinds = Set.copyOf(requiredKinds);
            aggregatedInputs = List.copyOf(aggregatedInputs);
        }

        public AnalyzedStep stepForGlobalIndex(int globalStep) {
            return sequenceSteps.get(globalStep % sequenceSteps.size());
        }

        public boolean hasFluidSteps() {
            return requiredKinds.contains(AssemblyStepKind.FILLING);
        }
    }

    // -------------------------------------------------------------------------
    // Generic recipe analysis
    // -------------------------------------------------------------------------

    @Nullable
    public static AnalyzedAssembly analyze(@Nullable SequencedAssemblyRecipe recipe) {
        return analyze(recipe, null);
    }

    /**
     * Parses any {@link SequencedAssemblyRecipe} into its aggregated input bill (base ingredient
     * at slot 0 plus per-sequence-step extra consumables, catalysts, durability tools, and fluid
     * tokens scaled by {@code loops}) and ordered step plan.
     *
     * @param fluidTokenItem optional explicit fluid token item for headless tests without bound Forge registries
     */
    @Nullable
    public static AnalyzedAssembly analyze(
            @Nullable SequencedAssemblyRecipe recipe, @Nullable Item fluidTokenItem) {
        if (recipe == null || CreateExclusionRules.isExcludedRecipe(recipe)) return null;
        Ingredient base = recipe.getIngredient();
        if (base == null || base.isEmpty()) return null;

        int loops = recipe.getLoops();
        List<SequencedRecipe<?>> rawSequence = recipe.getSequence();
        if (loops <= 0 || rawSequence == null || rawSequence.isEmpty()) return null;

        ItemStack transitional = recipe.getTransitionalItem();
        if (transitional == null || transitional.isEmpty()) return null;

        List<IngredientSpec> aggregated = new ArrayList<>();
        aggregated.add(new IngredientSpec(base, 1, InputConsumption.consumed()));

        List<AnalyzedStep> steps = new ArrayList<>(rawSequence.size());
        Set<AssemblyStepKind> requiredKinds = new LinkedHashSet<>();

        for (int i = 0; i < rawSequence.size(); i++) {
            SequencedRecipe<?> sequenced = rawSequence.get(i);
            if (sequenced == null) return null;
            ProcessingRecipe<?> sub = sequenced.getRecipe();
            if (sub == null) return null;

            ItemStack declaredResult = safeSubResult(sub, transitional);

            if (sub instanceof DeployerApplicationRecipe deployerRecipe) {
                Ingredient held = deployerRecipe.getRequiredHeldItem();
                if (held == null || held.isEmpty()) return null;
                boolean keepHeld = deployerRecipe.shouldKeepHeldItem();
                boolean durabilityTool = !keepHeld && isDurabilityToolIngredient(held);

                int slotIndex = aggregated.size();
                if (keepHeld) {
                    aggregated.add(new IngredientSpec(held, 1, InputConsumption.catalyst()));
                } else if (durabilityTool) {
                    aggregated.add(new IngredientSpec(held, 1, InputConsumption.durability(loops)));
                } else {
                    aggregated.add(new IngredientSpec(held, loops, InputConsumption.consumed()));
                }
                requiredKinds.add(AssemblyStepKind.DEPLOYING);
                steps.add(new AnalyzedStep(
                        i, AssemblyStepKind.DEPLOYING, sub, slotIndex,
                        held, keepHeld, durabilityTool, null, 0, declaredResult));
            } else if (sub instanceof PressingRecipe) {
                requiredKinds.add(AssemblyStepKind.PRESSING);
                steps.add(new AnalyzedStep(
                        i, AssemblyStepKind.PRESSING, sub, -1,
                        null, false, false, null, 0, declaredResult));
            } else if (sub instanceof FillingRecipe fillingRecipe) {
                FluidIngredient reqFluid = fillingRecipe.getRequiredFluid();
                if (reqFluid == null || reqFluid == FluidIngredient.EMPTY) return null;
                int amountPerStep = reqFluid.getRequiredAmount();
                if (amountPerStep <= 0 || amountPerStep > MAX_SPOUT_FLUID_MB) return null;

                IngredientSpec singleFluidSpec = fluidTokenItem != null
                        ? CreateFluidIngredients.toIngredientSpec(reqFluid, fluidTokenItem)
                        : CreateFluidIngredients.toIngredientSpec(reqFluid);
                if (singleFluidSpec == null) {
                    // Fail closed: never drop a required fluid ingredient silently.
                    return null;
                }
                int totalFluidMb;
                try {
                    totalFluidMb = Math.multiplyExact(amountPerStep, loops);
                } catch (ArithmeticException overflow) {
                    return null;
                }
                int slotIndex = aggregated.size();
                aggregated.add(new IngredientSpec(
                        singleFluidSpec.ingredient(), totalFluidMb, InputConsumption.consumed()));
                requiredKinds.add(AssemblyStepKind.FILLING);
                steps.add(new AnalyzedStep(
                        i, AssemblyStepKind.FILLING, sub, slotIndex,
                        null, false, false, reqFluid, amountPerStep, declaredResult));
            } else if (sub instanceof CuttingRecipe) {
                requiredKinds.add(AssemblyStepKind.CUTTING);
                steps.add(new AnalyzedStep(
                        i, AssemblyStepKind.CUTTING, sub, -1,
                        null, false, false, null, 0, declaredResult));
            } else {
                // Unknown custom IAssemblyRecipe step type: fail closed instead of faking execution.
                return null;
            }
        }

        int totalSteps;
        try {
            totalSteps = Math.multiplyExact(steps.size(), loops);
        } catch (ArithmeticException overflow) {
            return null;
        }
        return new AnalyzedAssembly(
                recipe.getId(),
                base,
                transitional,
                loops,
                steps,
                totalSteps,
                requiredKinds,
                aggregated);
    }

    /**
     * Checks whether all matching candidates of a deploying held-item ingredient are damageable
     * tools (meaning Create's {@code BeltDeployerCallbacks} calls {@code hurtAndBreak(1, ...)}
     * instead of {@code shrink(1)}).
     */
    public static boolean isDurabilityToolIngredient(@Nullable Ingredient ingredient) {
        if (ingredient == null || ingredient.isEmpty()) return false;
        ItemStack[] candidates;
        try {
            candidates = ingredient.getItems();
        } catch (RuntimeException ignored) {
            return false;
        }
        if (candidates == null || candidates.length == 0) return false;
        boolean sawAny = false;
        for (ItemStack candidate : candidates) {
            if (candidate == null || candidate.isEmpty()) continue;
            sawAny = true;
            if (!candidate.isDamageableItem() || candidate.getMaxDamage() <= 0) {
                return false;
            }
        }
        return sawAny;
    }

    private static ItemStack safeSubResult(ProcessingRecipe<?> sub, ItemStack transitionalFallback) {
        try {
            List<ProcessingOutput> results = sub.getRollableResults();
            if (results != null && !results.isEmpty() && !results.get(0).getStack().isEmpty()) {
                return results.get(0).getStack().copy();
            }
        } catch (RuntimeException ignored) {
            // Fall back to transitional item below.
        }
        return transitionalFallback.copy();
    }

    // -------------------------------------------------------------------------
    // Create 6.0.8 "SequencedAssembly" NBT protocol helpers
    // -------------------------------------------------------------------------

    public static boolean hasSequencedAssemblyTag(@Nullable ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.hasTag()
                && stack.getTag().contains(NBT_ROOT, Tag.TAG_COMPOUND);
    }

    @Nullable
    public static ResourceLocation readAssemblyRecipeId(@Nullable ItemStack stack) {
        if (!hasSequencedAssemblyTag(stack)) return null;
        CompoundTag sub = stack.getTag().getCompound(NBT_ROOT);
        if (!sub.contains(NBT_ID, Tag.TAG_STRING)) return null;
        return ResourceLocation.tryParse(sub.getString(NBT_ID));
    }

    public static int readAssemblyStep(@Nullable ItemStack stack) {
        if (!hasSequencedAssemblyTag(stack)) return 0;
        return stack.getTag().getCompound(NBT_ROOT).getInt(NBT_STEP);
    }

    public static float readAssemblyProgress(@Nullable ItemStack stack) {
        if (!hasSequencedAssemblyTag(stack)) return 0.0F;
        return stack.getTag().getCompound(NBT_ROOT).getFloat(NBT_PROGRESS);
    }

    /**
     * Verifies that {@code stack} is the genuine Create transitional item for {@code recipe}
     * carrying the exact {@code "SequencedAssembly":{id, Step, Progress}} NBT at {@code expectedStep}.
     */
    public static boolean isExpectedTransitionalAtStep(
            @Nullable ItemStack stack, @Nullable SequencedAssemblyRecipe recipe, int expectedStep) {
        if (stack == null || stack.isEmpty() || recipe == null || expectedStep <= 0) return false;
        ItemStack transitional = recipe.getTransitionalItem();
        if (transitional == null || transitional.isEmpty() || !ItemStack.isSameItem(stack, transitional)) {
            return false;
        }
        ResourceLocation id = readAssemblyRecipeId(stack);
        return recipe.getId().equals(id) && readAssemblyStep(stack) == expectedStep;
    }

    /**
     * Verifies that {@code stack} is one of the valid real outcomes declared in {@code recipe.resultPool}
     * (either the main product or any scrap outcome) and carries no lingering transitional NBT.
     */
    public static boolean isPossibleFinalOutput(
            @Nullable SequencedAssemblyRecipe recipe, @Nullable ItemStack stack) {
        if (recipe == null || stack == null || stack.isEmpty() || hasSequencedAssemblyTag(stack)) {
            return false;
        }
        if (recipe.resultPool == null || recipe.resultPool.isEmpty()) return false;
        for (ProcessingOutput entry : recipe.resultPool) {
            if (entry == null) continue;
            ItemStack candidate = entry.getStack();
            if (!candidate.isEmpty() && ItemStack.isSameItem(stack, candidate)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Constructs a Create-exact {@code "SequencedAssembly"} NBT tag (intended for unit tests
     * and validation; {@code SequencedAssemblyBatchDelegate} NEVER fabricates outputs with it).
     */
    public static CompoundTag createSequencedAssemblyTag(
            ResourceLocation recipeId, int completedSteps, int totalSteps) {
        CompoundTag root = new CompoundTag();
        CompoundTag sub = new CompoundTag();
        sub.putString(NBT_ID, recipeId.toString());
        sub.putInt(NBT_STEP, completedSteps);
        sub.putFloat(NBT_PROGRESS, totalSteps > 0 ? completedSteps / (float) totalSteps : 0.0F);
        root.put(NBT_ROOT, sub);
        return root;
    }
}
