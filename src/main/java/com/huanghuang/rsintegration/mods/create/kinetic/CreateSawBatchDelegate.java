package com.huanghuang.rsintegration.mods.create.kinetic;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.StonecutterRecipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Physical execution delegate for Create 6.0.8 {@link SawBlockEntity}
 * ({@code create:sawing} + {@code create:block_cutting} / {@link StonecutterRecipe}).
 *
 * <p>Bytecode-verified guarantees:</p>
 * <ul>
 *     <li>Strictly enforces {@code SawBlock.FACING == Direction.UP} (horizontal saws are tree cutters).</li>
 *     <li>Respects {@code CreateKineticSupport.allowStonecuttingOnSaw()} and
 *     {@code CreateExclusionRules.isExcludedRecipe}.</li>
 *     <li>Simulates {@code SawBlockEntity.getRecipes()} BEFORE deducting or inserting materials:
 *     hard-blocks ambiguous multi-output inputs when the filter slot is unset (preventing Create's
 *     {@code recipeIndex} round-robin from cutting the wrong output), and hard-blocks mismatched
 *     filters, Sequenced Assembly conflicts, and Create 6.0 packages.</li>
 *     <li>NEVER calls {@code ProcessingInventory.insertItem(..., true)} ({@code simulate=true}
 *     triggers {@code SawBlockEntity.start} callback!).</li>
 *     <li>Observes real {@code remainingTime} and intercepts {@code inventory} slots {@code 1..31}
 *     when {@code appliedRecipe == true} right before auto-ejection for zero spray and 100%
 *     ownership-isolated collection.</li>
 * </ul>
 */
public final class CreateSawBatchDelegate extends CreateAbstractBatchDelegate {
    private SawBlockEntity saw;
    private List<RecipeOutputSpec> declaredOutputs = List.of();
    private int baseCutDuration = CreateSawSupport.DEFAULT_CUTTING_DURATION;
    private float lastObservedRemaining = Float.NaN;
    private boolean lastObservedApplied;
    private boolean sawApplied;
    private boolean outputsIntercepted;
    private List<ItemStack> interceptedOutputs = List.of();
    @Nullable
    private Component customFailureMessage;

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null) return OutputContract.none();
        if (recipe instanceof CuttingRecipe && !declaredOutputs.isEmpty()) {
            return CreateProcessingOutputSemantics.buildOutputContract(
                    recipe.getId(), declaredOutputs, OutputContract.Source.SLOT);
        }
        if (recipe instanceof StonecutterRecipe sr && level != null) {
            ItemStack result = sr.getResultItem(level.registryAccess());
            if (!result.isEmpty()) {
                OutputContract.Port port = new OutputContract.Port(
                        sr.getId() + ":item:0",
                        null,
                        result.copyWithCount(1),
                        result.getCount(),
                        OutputContract.Kind.PRIMARY,
                        OutputContract.Source.SLOT,
                        result.getCount(),
                        result.getCount(),
                        OutputProbability.guaranteed(),
                        false,
                        null);
                return OutputContract.fromPorts(List.of(port));
            }
        }
        return OutputContract.none();
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof CuttingRecipe || candidate instanceof StonecutterRecipe;
    }

    @Override
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (found instanceof CuttingRecipe cr && !cr.getFluidIngredients().isEmpty()) return null;
        List<IngredientSpec> specs = new ArrayList<>();
        for (Ingredient ingredient : found.getIngredients()) {
            if (ingredient != null && !ingredient.isEmpty()) {
                specs.add(new IngredientSpec(ingredient, 1));
            }
        }
        return specs.isEmpty() ? null : List.copyOf(specs);
    }

    @Override
    protected boolean bindMachine(ServerLevel level, BlockEntity root) {
        if (!(root instanceof SawBlockEntity found)) return false;
        this.saw = found;
        return true;
    }

    @Override
    protected boolean structureValid() {
        if (saw == null || saw.isRemoved() || level == null) return false;
        BlockPos sawPos = pos != null ? pos : saw.getBlockPos();
        return CreateKineticSupport.isPosLoaded(level, sawPos)
                && level.getBlockEntity(sawPos) == saw
                && CreateSawSupport.isUpwardSaw(saw);
    }

    @Override
    protected boolean inputsIdle() {
        // Create 6.0.8 SawBlockEntity.tick() 喷出产物清空 inventory 后不会将 appliedRecipe 复位为 false，
        // 仅凭 inventory.isEmpty() 判断空闲态，避免手动切割过的空闲动力锯永远卡在 inputs_occupied。
        return saw != null && saw.inventory != null && saw.inventory.isEmpty();
    }

    @Override
    protected boolean isPowered() {
        return CreateKineticSupport.isPowered(saw, false);
    }

    @Override
    protected Component unpoweredMessage() {
        if (saw != null && CreateKineticSupport.isOverstressed(saw)) {
            return Component.translatable("rsi.create.error.overstressed");
        }
        return super.unpoweredMessage();
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (!CreateSawSupport.isUpwardSaw(saw)) {
            return PreparationResult.fatal("saw must face upward",
                    Component.translatable("rsi.create.error.saw_must_face_up"));
        }
        if (recipe instanceof StonecutterRecipe && !CreateKineticSupport.allowStonecuttingOnSaw()) {
            return PreparationResult.fatal("stonecutting on saw disabled in config",
                    Component.translatable("rsi.create.error.saw_stonecutting_disabled"));
        }

        if (recipe instanceof CuttingRecipe cr) {
            this.declaredOutputs = CreateProcessingOutputSemantics.declareProcessingOutputs(cr, false);
        } else {
            this.declaredOutputs = List.of();
        }
        this.baseCutDuration = CreateSawSupport.baseCuttingDuration(recipe);

        // Pre-validate filter & multi-output ambiguity BEFORE reserving/deducting materials!
        if (!required.isEmpty()) {
            ItemStack[] samples = required.get(0).ingredient().getItems();
            if (samples.length > 0) {
                CreateSawSupport.SelectionReport firstFailure = null;
                boolean anyMatched = false;
                for (ItemStack sample : samples) {
                    if (sample == null || sample.isEmpty()) continue;
                    CreateSawSupport.SelectionReport report =
                            CreateSawSupport.evaluateSelection(level, saw, recipe, sample);
                    if (report.isMatched()) {
                        anyMatched = true;
                        break;
                    }
                    if (firstFailure == null) firstFailure = report;
                }
                if (!anyMatched && firstFailure != null) {
                    Component msg = firstFailure.errorMessage() != null
                            ? firstFailure.errorMessage()
                            : Component.translatable("rsi.create.error.saw_recipe_conflict");
                    return PreparationResult.fatal("saw selection blocked: " + firstFailure.outcome(), msg);
                }
            }
        }
        return PreparationResult.ready();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (saw == null || saw.inventory == null || recipe == null || materials.size() != 1) {
            return false;
        }
        ItemStack input = materials.get(0);
        if (input == null || input.isEmpty() || input.getCount() != 1) return false;
        if (!saw.inventory.isEmpty()) return false;
        if (saw.inventory.appliedRecipe) {
            CreateSawSupport.resetInventoryToIdle(saw.inventory);
        }

        // Re-verify exact concrete stack against SawBlockEntity.getRecipes() before touching inventory.
        // Never call saw.inventory.insertItem(..., true) (ProcessingInventory fires callback on simulate!).
        CreateSawSupport.SelectionReport selection =
                CreateSawSupport.evaluateSelection(level, saw, recipe, input);
        if (!selection.isMatched()) {
            customFailureMessage = selection.errorMessage() != null
                    ? selection.errorMessage()
                    : Component.translatable("rsi.create.error.saw_recipe_conflict");
            return false;
        }

        ItemStack leftover = saw.inventory.insertItem(0, input.copy(), false);
        if (!leftover.isEmpty()) {
            if (leftover.getCount() < input.getCount()) {
                CreateSawSupport.resetInventoryToIdle(saw.inventory);
                saw.sendData();
            }
            return false;
        }
        saw.sendData();
        placed(0);
        sawApplied = false;
        lastObservedApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        lastObservedRemaining = saw.inventory.remainingTime;
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) return true;
        if (saw == null || saw.inventory == null) return false;

        if (saw.inventory.appliedRecipe) {
            // 严禁空截获假成功：Create 6.0.8 喷出并清空 inventory 后仍保持 appliedRecipe == true 且 remainingTime == -1f。
            if (!CreateSawSupport.hasOutputStacks(saw.inventory)) {
                if (saw.inventory.isEmpty() && outputContract().permitsEmptyResult()) {
                    CreateSawSupport.resetInventoryToIdle(saw.inventory);
                    saw.sendData();
                    sawApplied = true;
                    consumed = true;
                    interceptedOutputs = List.of();
                    outputsIntercepted = true;
                    return true;
                }
                return false;
            }
            sawApplied = true;
            consumed = true;
            if (CreateSawSupport.shouldInterceptBeforeEject(
                    true, saw.inventory.remainingTime, saw.getSpeed())) {
                interceptedOutputs = CreateSawSupport.interceptOutputsAndReset(saw.inventory);
                saw.sendData();
                outputsIntercepted = true;
                return true;
            }
            return false;
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || outputsIntercepted || saw == null || saw.inventory == null) return false;
        // 无论 appliedRecipe 真假（喷出清空后 Create 不重置 appliedRecipe），只要未截获但槽位全空即视为原料/产物丢失。
        return saw.inventory.isEmpty();
    }

    @Override
    protected boolean hasProcessingProgress() {
        if (saw == null || saw.inventory == null) return false;
        float currentRemaining = saw.inventory.remainingTime;
        boolean currentApplied = saw.inventory.appliedRecipe;
        if (currentApplied && !lastObservedApplied) {
            lastObservedApplied = true;
            lastObservedRemaining = currentRemaining;
            return true;
        }
        if (Float.isFinite(currentRemaining) && currentRemaining >= 0.0F
                && (Float.isNaN(lastObservedRemaining) || currentRemaining < lastObservedRemaining)) {
            lastObservedRemaining = currentRemaining;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (outputsIntercepted) {
            long total = baseCutDuration + Math.round(CreateSawSupport.POST_APPLY_SLIDE_DURATION);
            return MachineCycleProgress.of(total, total);
        }
        if (saw == null || saw.inventory == null) return MachineCycleProgress.UNKNOWN;
        return CreateSawSupport.computeProgress(
                saw.inventory.remainingTime, saw.inventory.appliedRecipe, baseCutDuration);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (outputsIntercepted) {
            List<ItemStack> handoff = interceptedOutputs;
            interceptedOutputs = List.of();
            return handoff;
        }
        if (saw != null && saw.inventory != null && saw.inventory.appliedRecipe) {
            List<ItemStack> handoff = CreateSawSupport.interceptOutputsAndReset(saw.inventory);
            saw.sendData();
            outputsIntercepted = true;
            return handoff;
        }
        return List.of();
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (saw == null || saw.inventory == null || saw.inventory.appliedRecipe || outputsIntercepted) {
            return List.of();
        }
        ItemStack unconsumed = saw.inventory.getStackInSlot(0).copy();
        CreateSawSupport.resetInventoryToIdle(saw.inventory);
        saw.sendData();
        return unconsumed.isEmpty() ? List.of() : List.of(unconsumed);
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        // 已截获到内存缓冲或机器已完成应用但尚未交付的产物，经 CreatePhysicalRecovery 安全归还，
        // 即使 player == null 或离线也绝不吞物，且不误报为未消耗原料退款。
        if (outputsIntercepted && !interceptedOutputs.isEmpty()) {
            salvageInterceptedOutputs(player);
        } else if (structureValid() && saw != null && saw.inventory != null
                && saw.inventory.appliedRecipe && CreateSawSupport.hasOutputStacks(saw.inventory)) {
            consumed = true;
            List<ItemStack> intercepted = CreateSawSupport.interceptOutputsAndReset(saw.inventory);
            saw.sendData();
            returnPhysicalItemsSafely(player, intercepted, pos);
        }
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        salvageInterceptedOutputs(player);
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        salvageInterceptedOutputs(player);
        super.clearUnavailableMachineState(player);
    }

    private void salvageInterceptedOutputs(@Nullable ServerPlayer player) {
        if (outputsIntercepted && !interceptedOutputs.isEmpty()) {
            consumed = true;
            List<ItemStack> toReturn = interceptedOutputs;
            interceptedOutputs = List.of();
            returnPhysicalItemsSafely(player, toReturn, pos);
        }
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected void onResetSubclassState() {
        saw = null;
        declaredOutputs = List.of();
        baseCutDuration = CreateSawSupport.DEFAULT_CUTTING_DURATION;
        lastObservedRemaining = Float.NaN;
        lastObservedApplied = false;
        sawApplied = false;
        outputsIntercepted = false;
        interceptedOutputs = List.of();
        customFailureMessage = null;
    }
}
