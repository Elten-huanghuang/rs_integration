package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.crusher.AbstractCrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingRecipe;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillingRecipe;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Physical execution delegate for Create 6.0.8 Crushing Wheels
 * ({@link CrushingWheelControllerBlockEntity}), supporting both {@link CrushingRecipe}
 * and {@link MillingRecipe} fallback with strict {@code CRUSHING -> MILLING} priority.
 *
 * <p>Bytecode-verified red lines enforced:</p>
 * <ul>
 *     <li>NEVER calls {@code ProcessingInventory.insertItem(..., true)} ({@code simulate=true}
 *     triggers Create's {@code callback} and pollutes {@code remainingTime}).</li>
 *     <li>Verifies the controller is unoccupied and native recipe lookup matches the requested
 *     recipe before inserting (preventing both wrong-recipe execution and item destruction for
 *     unmatchable items).</li>
 *     <li>Inserts single items ({@code count == 1}) per operation, avoiding Create's native
 *     container-remainder quirk where stacked inputs only yield 1 container remainder.</li>
 *     <li>Intercepts {@code inventory} slots {@code 1..31} when {@code appliedRecipe == true}
 *     right before ejection for 0-drop, 100% ownership-isolated output collection, with a strict
 *     {@code BypassCrushingWheel}-tagged entity fallback for extreme speed-jump edge cases.</li>
 * </ul>
 */
public final class CreateCrushingWheelBatchDelegate extends CreateAbstractBatchDelegate {
    static final int DEFAULT_DURATION = 100;

    private CrushingWheelControllerBlockEntity controller;
    private AbstractCrushingRecipe crushingRecipe;
    private List<RecipeOutputSpec> declaredOutputs = List.of();
    private List<BlockPos> cachedSupportOffsets = List.of();
    private int expectedDuration = DEFAULT_DURATION;
    private float lastObservedRemaining = Float.NaN;
    private boolean sawApplied;
    private boolean outputsIntercepted;
    private List<ItemStack> interceptedOutputs = List.of();
    @Nullable
    private Component customFailureMessage;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                cachedSupportOffsets);
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || declaredOutputs.isEmpty()) return OutputContract.none();
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declaredOutputs, OutputContract.Source.SLOT);
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof CrushingRecipe || candidate instanceof MillingRecipe;
    }

    @Override
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof AbstractCrushingRecipe acr) || !acr.getFluidIngredients().isEmpty()) {
            return null;
        }
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : acr.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Override
    protected boolean bindMachine(ServerLevel level, BlockEntity root) {
        if (!(root instanceof CrushingWheelControllerBlockEntity ctrl)) return false;
        this.controller = ctrl;
        CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                level, ctrl.getBlockPos());
        if (pair != null) {
            BlockPos origin = ctrl.getBlockPos();
            this.cachedSupportOffsets = List.of(
                    pair.firstPos().subtract(origin),
                    pair.secondPos().subtract(origin));
        } else {
            this.cachedSupportOffsets = List.of();
        }
        return true;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                level, machinePos);
        return pair == null ? List.of() : pair.positions();
    }

    @Override
    protected boolean structureValid() {
        if (controller == null || controller.isRemoved() || level == null) return false;
        BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return false;
        if (level.getBlockEntity(ctrlPos) != controller) return false;
        BlockState state = level.getBlockState(ctrlPos);
        if (!(state.getBlock() instanceof CrushingWheelControllerBlock)) return false;
        return CreateCrushingWheelSupport.findPairedWheels(level, ctrlPos) != null;
    }

    @Override
    protected boolean inputsIdle() {
        return controller != null && !controller.isOccupied();
    }

    @Override
    protected boolean isPowered() {
        if (controller == null || level == null) return false;
        BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, ctrlPos)) return false;
        return CreateCrushingWheelSupport.isControllerValidAndPowered(
                level, ctrlPos, level.getBlockState(ctrlPos), controller);
    }

    @Override
    protected Component unpoweredMessage() {
        if (controller != null && level != null) {
            BlockPos ctrlPos = pos != null ? pos : controller.getBlockPos();
            CreateCrushingWheelSupport.WheelPair pair = CreateCrushingWheelSupport.findPairedWheels(
                    level, ctrlPos);
            if (pair != null && (pair.firstWheel().isOverStressed() || pair.secondWheel().isOverStressed())) {
                return Component.translatable("rsi.create.error.overstressed");
            }
        }
        return Component.translatable("rsi.create.error.crushing_wheels_not_powered");
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!(recipe instanceof AbstractCrushingRecipe acr)) {
            return PreparationResult.fatal("not a crushing or milling recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        this.crushingRecipe = acr;
        this.declaredOutputs = CreateProcessingOutputSemantics.declareProcessingOutputs(acr, false);
        this.expectedDuration = effectiveDuration(acr);

        // Pre-check MillingRecipe shadowing when every sample item of the ingredient is overridden by CRUSHING.
        if (acr instanceof MillingRecipe && !required.isEmpty()) {
            ItemStack[] samples = required.get(0).ingredient().getItems();
            if (samples.length > 0 && allSamplesShadowed(level, samples, acr.getId())) {
                return PreparationResult.fatal("milling fallback shadowed by crushing recipe",
                        Component.translatable("rsi.create.error.crushing_recipe_conflict"));
            }
        }
        return PreparationResult.ready();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (controller == null || crushingRecipe == null || materials.size() != 1) return false;
        ItemStack input = materials.get(0);
        if (input == null || input.isEmpty() || input.getCount() != 1) return false;
        if (controller.isOccupied()) return false;

        // Verify native CRUSHING -> MILLING selection BEFORE touching ProcessingInventory.
        // Never call insertItem(..., simulate=true) because ProcessingInventory invokes callback on simulate!
        Optional<ProcessingRecipe<RecipeWrapper>> nativeMatch =
                CreateCrushingWheelSupport.resolveNativeRecipe(level, input);
        CreateCrushingWheelSupport.SelectionCheck check =
                CreateCrushingWheelSupport.verifyTargetSelection(nativeMatch, crushingRecipe.getId());
        if (check.status() == CreateCrushingWheelSupport.SelectionStatus.SHADOWED_BY_OTHER_RECIPE) {
            customFailureMessage = Component.translatable("rsi.create.error.crushing_recipe_conflict");
            return false;
        }
        if (check.status() == CreateCrushingWheelSupport.SelectionStatus.NO_MATCH) {
            customFailureMessage = Component.translatable("rsi.create.error.crushing_no_recipe");
            return false;
        }

        // Single-item insertion avoids Create's native stacked container-remainder quirk (only 1 remainder).
        ItemStack leftover = controller.inventory.insertItem(0, input.copy(), false);
        if (!leftover.isEmpty()) {
            if (leftover.getCount() < input.getCount()) {
                controller.inventory.clear();
                controller.sendData();
            }
            return false;
        }
        // CrushingWheelControllerBlockEntity.itemInserted does not assign recipeDuration; record it explicitly.
        controller.inventory.recipeDuration = expectedDuration;
        controller.sendData();
        placed(0);
        sawApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        lastObservedRemaining = controller.inventory.remainingTime;
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) return true;
        if (controller == null || controller.inventory == null) return false;

        if (controller.inventory.appliedRecipe) {
            sawApplied = true;
            consumed = true;
            if (CreateCrushingWheelSupport.shouldInterceptBeforeEject(
                    true, controller.inventory.remainingTime, controller.crushingspeed)) {
                interceptedOutputs = CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory);
                controller.sendData();
                outputsIntercepted = true;
                return true;
            }
            return false;
        }

        // Extreme edge case: speed jumped mid-tick and controller ejected between observations.
        if (sawApplied && controller.inventory.isEmpty()) {
            BlockState state = current.getBlockState(pos);
            Direction facing = state.hasProperty(CrushingWheelControllerBlock.FACING)
                    ? state.getValue(CrushingWheelControllerBlock.FACING)
                    : Direction.DOWN;
            interceptedOutputs = CreateCrushingWheelSupport.collectBypassTaggedEntities(current, pos, facing);
            consumed = true;
            outputsIntercepted = true;
            return true;
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || outputsIntercepted || sawApplied || controller == null || controller.inventory == null) {
            return false;
        }
        return controller.inventory.isEmpty() && !controller.inventory.appliedRecipe;
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (controller == null || controller.inventory == null) return false;
        float currentRemaining = controller.inventory.remainingTime;
        if (Float.isFinite(currentRemaining)
                && (Float.isNaN(lastObservedRemaining) || currentRemaining < lastObservedRemaining)) {
            lastObservedRemaining = currentRemaining;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) {
            return MachineCycleProgress.of(expectedDuration, expectedDuration);
        }
        if (controller == null || controller.inventory == null) return MachineCycleProgress.UNKNOWN;
        float duration = controller.inventory.recipeDuration > 0.0F
                ? controller.inventory.recipeDuration
                : expectedDuration;
        return CreateCrushingWheelSupport.computeProgress(
                controller.inventory.remainingTime, duration, controller.inventory.appliedRecipe);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (outputsIntercepted) {
            List<ItemStack> handoff = interceptedOutputs;
            interceptedOutputs = List.of();
            return handoff;
        }
        if (controller != null && controller.inventory != null && controller.inventory.appliedRecipe) {
            List<ItemStack> handoff = CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory);
            controller.sendData();
            outputsIntercepted = true;
            return handoff;
        }
        return List.of();
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (controller == null || controller.inventory == null
                || controller.inventory.appliedRecipe || outputsIntercepted) {
            return List.of();
        }
        ItemStack unconsumed = controller.inventory.getStackInSlot(0).copy();
        controller.inventory.clear();
        controller.sendData();
        return unconsumed.isEmpty() ? List.of() : List.of(unconsumed);
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (outputsIntercepted && !interceptedOutputs.isEmpty()) {
            consumed = true;
            for (ItemStack output : interceptedOutputs) {
                if (!output.isEmpty()) returnPhysicalItem(player, output);
            }
            interceptedOutputs = List.of();
        } else if (structureValid() && controller != null && controller.inventory != null
                && controller.inventory.appliedRecipe) {
            consumed = true;
            for (ItemStack output : CreateCrushingWheelSupport.interceptOutputSlots(controller.inventory)) {
                if (!output.isEmpty()) returnPhysicalItem(player, output);
            }
            controller.sendData();
        }
        super.clearMachineState(be, player);
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected void onResetSubclassState() {
        controller = null;
        crushingRecipe = null;
        declaredOutputs = List.of();
        cachedSupportOffsets = List.of();
        expectedDuration = DEFAULT_DURATION;
        lastObservedRemaining = Float.NaN;
        sawApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        customFailureMessage = null;
    }

    static int effectiveDuration(@Nullable AbstractCrushingRecipe recipe) {
        if (recipe == null) return DEFAULT_DURATION;
        int duration = recipe.getProcessingDuration();
        return duration > 0 ? duration : DEFAULT_DURATION;
    }

    private static boolean allSamplesShadowed(
            ServerLevel level, ItemStack[] samples, ResourceLocation targetId) {
        boolean checkedAny = false;
        for (ItemStack sample : samples) {
            if (sample == null || sample.isEmpty()) continue;
            checkedAny = true;
            Optional<ProcessingRecipe<RecipeWrapper>> match =
                    CreateCrushingWheelSupport.resolveNativeRecipe(level, sample);
            if (match.isEmpty() || targetId.equals(match.get().getId())) {
                return false;
            }
        }
        return checkedAny;
    }
}
