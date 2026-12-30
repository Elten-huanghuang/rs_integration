package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.fluid.FluidIngredient;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.fluids.capability.IFluidHandler.FluidAction;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Physical executor for Create 6.0.8 Spout filling ({@link SpoutBlockEntity} +
 * {@link DepotBlockEntity} 2 blocks below).
 *
 * <p>Guarantees:</p>
 * <ul>
 *     <li>Strictly requires a {@link DepotBlockEntity} at {@code pos.below(2)}; rejects open
 *     Belts and world blocks before consuming materials.</li>
 *     <li>Locks the Depot via {@link CreateWorkstationLocks}
 *     (cross-{@code ModType}) and {@code supportOffsets} (same-{@code ModType}).</li>
 *     <li>Server-verifies every static and dynamic {@link FillingRecipe} via
 *     {@link CreateFluidRecipeVerifier} (never trusting client outputs or >1000 mB recipes).</li>
 *     <li>Injects exact {@code requiredAmount} mB through {@link ForgeCapabilities#FLUID_HANDLER}
 *     and places the item via {@link DepotBehaviour#setCenteredHeldItem}, letting the real Spout
 *     complete its full {@code FILLING_TIME = 20} tick cycle without skipping ticks.</li>
 *     <li>On cancel/failure before {@code processingTicks == 5}, recovers both the unconsumed
 *     Depot item and the exact unconsumed fluid injected into the Spout tank without touching any
 *     preexisting player fluid and without double-refunding.</li>
 * </ul>
 */
public class SpoutBatchDelegate extends CreateFluidBatchDelegateBase {
    private static final int FILL_SETTLEMENT_TICK = 5;
    private static final BatchConcurrencyCapabilities CAPABILITIES = new BatchConcurrencyCapabilities(
            BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
            BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
            BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
            BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
            BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
            List.of(new BlockPos(0, -2, 0)));

    private SpoutBlockEntity spout;
    private DepotBlockEntity depot;
    private DepotBehaviour depotBehaviour;
    private BlockPos depotPos;
    private CreateFluidRecipeVerifier.VerifiedFilling verifiedFilling;

    private FluidStack injectedFluid = FluidStack.EMPTY;
    private int injectedFluidAmount;
    private int preExistingTankAmount;
    private ItemStack placedItem = ItemStack.EMPTY;
    private boolean sawProcessing;
    private boolean fluidConsumed;
    private boolean outputCollected;
    private int lastObservedTicks = -1;

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return CAPABILITIES;
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof FillingRecipe;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel currentLevel, BlockPos machinePos) {
        return List.of(machinePos.below(2));
    }

    @Override
    protected PreparationResult bindAndValidateStructure(ServerLevel currentLevel, BlockPos target) {
        CreateFluidStructureSupport.SpoutStructure structure =
                CreateFluidStructureSupport.inspectSpoutStructure(currentLevel, target);
        if (!structure.isValid()) {
            if (structure.status() == CreateFluidStructureSupport.SpoutStructureStatus.CHUNK_UNLOADED) {
                return PreparationResult.retry("spout structure chunk unloaded", structure.errorMessage());
            }
            return PreparationResult.fatal("spout structure invalid: " + structure.status(),
                    structure.errorMessage());
        }
        spout = structure.spout();
        depot = structure.depot();
        depotBehaviour = structure.depotBehaviour();
        depotPos = structure.depotPos();
        return PreparationResult.ready();
    }

    @Override
    protected PreparationResult bindAndVerifyRecipe(ServerLevel currentLevel, Recipe<?> found) {
        FillingRecipe filling = (FillingRecipe) found;
        try {
            FluidIngredient fi = filling.getRequiredFluid();
            if (fi == null || fi == FluidIngredient.EMPTY || fi.getRequiredAmount() <= 0) {
                return PreparationResult.fatal("filling recipe has empty fluid ingredient",
                        Component.translatable("rsi.create.error.recipe"));
            }
            if (fi.getRequiredAmount() > CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY) {
                return PreparationResult.fatal("filling recipe exceeds 1000 mB spout tank capacity",
                        Component.translatable("rsi.create.fluid.error.spout_capacity_exceeded"));
            }
        } catch (RuntimeException invalid) {
            return PreparationResult.fatal("filling recipe fluid invalid",
                    Component.translatable("rsi.create.error.recipe"));
        }

        CreateFluidRecipeVerifier.VerifiedFilling verified = verifyFillingRecipe(currentLevel, filling);
        if (verified == null || verified.requiredFluid().isEmpty()) {
            return PreparationResult.fatal("server verification rejected filling recipe",
                    Component.translatable("rsi.create.fluid.error.spout_verify_failed"));
        }
        if (verified.requiredFluid().getAmount() > CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY) {
            return PreparationResult.fatal("verified filling exceeds 1000 mB spout tank capacity",
                    Component.translatable("rsi.create.fluid.error.spout_capacity_exceeded"));
        }
        verifiedFilling = verified;
        return PreparationResult.ready();
    }

    /** Seam for tests to supply custom container verification without global Forge caps. */
    @Nullable
    protected CreateFluidRecipeVerifier.VerifiedFilling verifyFillingRecipe(
            ServerLevel currentLevel, FillingRecipe filling) {
        return CreateFluidRecipeVerifier.verifyFillingRecipe(currentLevel, filling);
    }

    @Nullable
    protected CreateFluidRecipeVerifier.VerifiedFilling verifyRuntimeFilling(
            ServerLevel currentLevel, ItemStack runtimeItem, FluidStack runtimeFluid) {
        if (verifiedFilling != null && verifiedFilling.fromStaticRecipe()
                && recipe instanceof FillingRecipe staticFilling) {
            if (staticFilling.getIngredients().isEmpty()
                    || !staticFilling.getIngredients().get(0).test(runtimeItem)) {
                return null;
            }
            FluidIngredient req = staticFilling.getRequiredFluid();
            if (!CreateFluidIngredients.matches(req, runtimeFluid)
                    || runtimeFluid.getAmount() != req.getRequiredAmount()
                    || runtimeFluid.getAmount() > CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY) {
                return null;
            }
            return new CreateFluidRecipeVerifier.VerifiedFilling(
                    runtimeItem, runtimeFluid, verifiedFilling.expectedOutput(), true, staticFilling);
        }
        return CreateFluidRecipeVerifier.verifyFilling(currentLevel, runtimeItem, runtimeFluid);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        if (verifiedFilling != null && !verifiedFilling.fromStaticRecipe()) {
            Ingredient itemIng = verifiedFilling.inputItem().hasTag()
                    && !verifiedFilling.inputItem().getTag().isEmpty()
                    ? StrictNBTIngredient.of(verifiedFilling.inputItem())
                    : Ingredient.of(verifiedFilling.inputItem());
            FluidIngredient exactFluidIng = FluidIngredient.fromFluidStack(verifiedFilling.requiredFluid());
            IngredientSpec fluidSpec = overrideFluidTokenItem() != null
                    ? CreateFluidIngredients.toIngredientSpec(exactFluidIng, overrideFluidTokenItem())
                    : CreateFluidIngredients.toIngredientSpec(exactFluidIng);
            if (fluidSpec == null) return null;
            return List.of(new IngredientSpec(itemIng, 1), fluidSpec);
        }
        List<IngredientSpec> fromHandler = super.resolveRequiredIngredients(found);
        if (fromHandler != null && !fromHandler.isEmpty()) return fromHandler;
        if (!(found instanceof FillingRecipe filling)) return null;
        if (filling.getIngredients().isEmpty()) return null;
        Ingredient itemIng = filling.getIngredients().get(0);
        if (itemIng == null || itemIng.isEmpty()) return null;
        IngredientSpec fluidSpec = overrideFluidTokenItem() != null
                ? CreateFluidIngredients.toIngredientSpec(filling.getRequiredFluid(), overrideFluidTokenItem())
                : CreateFluidIngredients.toIngredientSpec(filling.getRequiredFluid());
        if (fluidSpec == null) return null;
        return List.of(new IngredientSpec(itemIng, 1), fluidSpec);
    }

    @Override
    protected boolean structureValid() {
        if (level == null || pos == null || depotPos == null || spout == null || depot == null
                || depotBehaviour == null || spout.isRemoved() || depot.isRemoved()) {
            return false;
        }
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, pos.below(), depotPos)) {
            return false;
        }
        return level.getBlockEntity(pos) == spout && level.getBlockEntity(depotPos) == depot;
    }

    @Override
    protected boolean inputsIdle() {
        return spout != null && spout.processingTicks == -1
                && depotBehaviour != null && depotBehaviour.isEmpty();
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        SmartFluidTank tank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
        if (tank == null) {
            return PreparationResult.fatal("spout tank behaviour missing",
                    Component.translatable("rsi.create.error.structure"));
        }
        CreateFluidStructureSupport.TankCompatibility compat =
                CreateFluidStructureSupport.checkTankCanAccept(
                        tank.getFluid(), tank.getCapacity(), verifiedFilling.requiredFluid());
        return switch (compat) {
            case COMPATIBLE -> PreparationResult.ready();
            case EXCEEDS_CAPACITY -> PreparationResult.fatal("spout tank capacity exceeded",
                    Component.translatable("rsi.create.fluid.error.spout_capacity_exceeded"));
            case FLUID_CONFLICT -> PreparationResult.fatal("spout tank holds conflicting fluid",
                    Component.translatable("rsi.create.fluid.error.spout_tank_conflict"));
            case INSUFFICIENT_SPACE -> PreparationResult.retry("spout tank lacks free space",
                    Component.translatable("rsi.create.fluid.error.spout_tank_full"));
        };
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        int itemIdx = -1;
        int fluidIdx = -1;
        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (CreateFluidIngredients.isFluidToken(stack)) {
                if (fluidIdx >= 0) return false;
                fluidIdx = i;
            } else {
                if (itemIdx >= 0) return false;
                itemIdx = i;
            }
        }
        if (itemIdx < 0 || fluidIdx < 0) return false;

        ItemStack singleItem = materials.get(itemIdx).copyWithCount(1);
        FluidStack extractedFluid = CreateFluidIngredients.fluidFromToken(materials.get(fluidIdx));
        if (singleItem.isEmpty() || extractedFluid.isEmpty()) return false;

        // Re-verify against the exact runtime item + runtime fluid NBT before touching the machine.
        CreateFluidRecipeVerifier.VerifiedFilling runtimeVerified =
                verifyRuntimeFilling(level, singleItem, extractedFluid);
        if (runtimeVerified == null
                || runtimeVerified.requiredFluid().getAmount() != extractedFluid.getAmount()
                || runtimeVerified.requiredFluid().getAmount() > CreateFluidRecipeVerifier.SPOUT_TANK_CAPACITY) {
            return false;
        }
        verifiedFilling = runtimeVerified;

        SmartFluidTank primaryTank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
        IFluidHandler insertionCap = CreateFluidStructureSupport.spoutInsertionHandler(spout);
        if (primaryTank == null || insertionCap == null) return false;

        if (CreateFluidStructureSupport.checkTankCanAccept(
                primaryTank.getFluid(), primaryTank.getCapacity(), extractedFluid)
                != CreateFluidStructureSupport.TankCompatibility.COMPATIBLE) {
            return false;
        }

        int requiredAmount = extractedFluid.getAmount();
        if (insertionCap.fill(extractedFluid.copy(), FluidAction.SIMULATE) != requiredAmount) {
            return false;
        }

        int beforeAmount = primaryTank.getFluidAmount();
        int filled = insertionCap.fill(extractedFluid.copy(), FluidAction.EXECUTE);
        if (filled != requiredAmount) {
            // Roll back any partial injection so zero fluid leaks into the Spout tank.
            if (filled > 0) {
                FluidStack rollback = extractedFluid.copy();
                rollback.setAmount(filled);
                primaryTank.drain(rollback, FluidAction.EXECUTE);
            }
            return false;
        }
        injectedFluid = extractedFluid.copy();
        injectedFluidAmount = filled;
        preExistingTankAmount = beforeAmount;
        placed(fluidIdx);

        // Place single item centered on the Depot so real 20-tick Spout filling starts on next tick.
        if (!depotBehaviour.isEmpty()) {
            rollbackInjectedFluid(primaryTank, fluidIdx);
            return false;
        }
        try {
            depotBehaviour.setCenteredHeldItem(new TransportedItemStack(singleItem.copy()));
            depot.notifyUpdate();
        } catch (RuntimeException failure) {
            rollbackInjectedFluid(primaryTank, fluidIdx);
            return false;
        }
        placedItem = singleItem.copy();
        placed(itemIdx);
        sawProcessing = false;
        fluidConsumed = false;
        outputCollected = false;
        lastObservedTicks = -1;
        return true;
    }

    private void rollbackInjectedFluid(SmartFluidTank primaryTank, int fluidIdx) {
        if (injectedFluidAmount <= 0 || injectedFluid.isEmpty()) return;
        FluidStack toDrain = injectedFluid.copy();
        toDrain.setAmount(injectedFluidAmount);
        FluidStack drained = primaryTank.drain(toDrain, FluidAction.EXECUTE);
        if (!drained.isEmpty()) {
            restoreRemaining(fluidIdx, fluidToToken(drained));
        }
        injectedFluidAmount = 0;
        injectedFluid = FluidStack.EMPTY;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        updateSpoutProgressState();
        if (spout.processingTicks >= 0) {
            return false;
        }
        // Only complete after the real 20-tick processing cycle finished (processingTicks returned to -1).
        if (!fluidConsumed && !sawProcessing) {
            return false;
        }
        if (!fluidConsumed) {
            return false;
        }
        if (!depotBehaviour.isEmpty()) {
            return true;
        }
        // Permit legal empty drop ONLY when OutputContract explicitly permits 0 outputs.
        return outputContract().permitsEmptyResult();
    }

    private boolean hasTankOrDepotSettled() {
        if (depotHoldsTransformedOutput()) {
            return true;
        }
        SmartFluidTank tank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
        return tank != null && tank.getFluidAmount() <= preExistingTankAmount;
    }

    private void updateSpoutProgressState() {
        int ticks = spout.processingTicks;
        if (ticks >= 0) {
            sawProcessing = true;
            if (ticks < FILL_SETTLEMENT_TICK) {
                markFluidAndItemConsumed();
            } else if (ticks == FILL_SETTLEMENT_TICK && hasTankOrDepotSettled()) {
                // Guard against cross-BE tick-order race when Spout reaches tick 5 before FillingBySpout runs.
                markFluidAndItemConsumed();
            }
        } else if (sawProcessing) {
            // Spout returned to -1 after running; confirm tank decreased or Depot holds transformed item.
            if (hasTankOrDepotSettled()) {
                markFluidAndItemConsumed();
            }
        } else if (depotHoldsTransformedOutput()) {
            // Even if the entire cycle elapsed between observations, detect real transformation.
            SmartFluidTank tank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
            if (tank != null && tank.getFluidAmount() <= preExistingTankAmount) {
                sawProcessing = true;
                markFluidAndItemConsumed();
            }
        }
    }

    private void markFluidAndItemConsumed() {
        fluidConsumed = true;
        consumed = true;
        injectedFluidAmount = 0;
    }

    private boolean depotHoldsTransformedOutput() {
        if (depotBehaviour == null || depotBehaviour.isEmpty()) return false;
        ItemStack held = depotBehaviour.getHeldItemStack();
        if (!held.isEmpty() && !ItemStack.isSameItemSameTags(held, placedItem)) {
            return true;
        }
        return !depotBehaviour.isOutputEmpty();
    }

    @Override
    protected boolean hasProcessingProgress() {
        int current = spout == null ? -1 : spout.processingTicks;
        if (current >= 0 && current != lastObservedTicks) {
            lastObservedTicks = current;
            return true;
        }
        return false;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (spout == null) return MachineCycleProgress.UNKNOWN;
        int ticks = spout.processingTicks;
        if (ticks >= 0) {
            int completed = Mth.clamp(SpoutBlockEntity.FILLING_TIME - ticks, 0, SpoutBlockEntity.FILLING_TIME);
            return MachineCycleProgress.of(completed, SpoutBlockEntity.FILLING_TIME);
        }
        if (fluidConsumed) {
            return MachineCycleProgress.of(SpoutBlockEntity.FILLING_TIME, SpoutBlockEntity.FILLING_TIME);
        }
        return MachineCycleProgress.of(0, SpoutBlockEntity.FILLING_TIME);
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        updateSpoutProgressState();
        if (fluidConsumed) {
            // Already settled at tick 5, but product vanished from Depot before Spout finished cooldown.
            return spout.processingTicks == -1 && depotBehaviour.isEmpty() && !outputContract().permitsEmptyResult();
        }
        // Input item vanished from Depot before tick 5; keep fluidConsumed=false so Spout tank fluid IS refunded!
        return spout.processingTicks == -1 && depotBehaviour.isEmpty();
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (outputCollected || depot == null || depotBehaviour == null) {
            return List.of();
        }
        List<ItemStack> results = extractAllFromDepot();
        outputCollected = true;
        return results;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        List<ItemStack> recovered = new ArrayList<>();
        // Refresh consumption state before deciding whether fluid/item are unconsumed.
        if (spout != null && depotBehaviour != null) {
            updateSpoutProgressState();
        }

        // 1. Stop mid-cycle Spout animation before settlement (including pre-execution tick 5) so it cannot consume later.
        if (!fluidConsumed && spout != null && spout.processingTicks >= FILL_SETTLEMENT_TICK) {
            spout.processingTicks = -1;
            spout.notifyUpdate();
        }

        // 2. Recover exact unconsumed fluid injected by this operation (never touching player's preexisting fluid).
        if (!fluidConsumed && injectedFluidAmount > 0 && !injectedFluid.isEmpty()) {
            SmartFluidTank primaryTank = CreateFluidStructureSupport.spoutPrimaryTank(spout);
            if (primaryTank != null) {
                FluidStack stored = primaryTank.getFluid();
                if (!stored.isEmpty() && stored.isFluidEqual(injectedFluid)) {
                    int removable = Math.min(injectedFluidAmount, Math.max(0, stored.getAmount() - preExistingTankAmount));
                    if (removable > 0) {
                        FluidStack toDrain = injectedFluid.copy();
                        toDrain.setAmount(removable);
                        FluidStack drained = primaryTank.drain(toDrain, FluidAction.EXECUTE);
                        if (!drained.isEmpty()) {
                            ItemStack token = fluidToToken(drained);
                            if (!token.isEmpty()) recovered.add(token);
                        }
                    }
                }
            }
            // Zero immediately to make double-refund structurally impossible.
            injectedFluidAmount = 0;
            injectedFluid = FluidStack.EMPTY;
        }

        // 3. Recover unconsumed Depot input item if still present.
        if (!fluidConsumed && depotBehaviour != null && !depotBehaviour.isEmpty()) {
            ItemStack held = depotBehaviour.getHeldItemStack();
            if (!held.isEmpty() && ItemStack.isSameItemSameTags(held, placedItem)) {
                ItemStack copy = held.copy();
                depotBehaviour.removeHeldItem();
                depot.notifyUpdate();
                recovered.add(copy);
            }
        }
        return recovered;
    }

    @Override
    protected void deliverPostConsumptionOutputsOnCancel(@Nullable ServerPlayer player) {
        if (outputCollected || depot == null || depotBehaviour == null) return;
        List<ItemStack> produced = extractAllFromDepot();
        outputCollected = true;
        BlockPos dropTarget = depotPos != null ? depotPos : pos;
        for (ItemStack stack : produced) {
            returnPhysicalOutputSafely(player, stack, dropTarget);
        }
    }

    private List<ItemStack> extractAllFromDepot() {
        List<ItemStack> extracted = new ArrayList<>();
        IItemHandler handler = depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack inSlot = handler.getStackInSlot(slot);
                if (inSlot.isEmpty()) continue;
                ItemStack taken = handler.extractItem(slot, inSlot.getCount(), false);
                if (!taken.isEmpty()) {
                    extracted.add(taken.copy());
                }
            }
        } else if (depotBehaviour != null && !depotBehaviour.getHeldItemStack().isEmpty()) {
            ItemStack held = depotBehaviour.getHeldItemStack().copy();
            depotBehaviour.removeHeldItem();
            extracted.add(held);
        }
        depot.notifyUpdate();
        return extracted;
    }

    @Override
    public OutputContract outputContract() {
        if (!(recipe instanceof FillingRecipe filling)) return OutputContract.none();
        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(filling, false);
        return CreateProcessingOutputSemantics.buildOutputContract(
                filling.getId(), declared, OutputContract.Source.SLOT, overrideFluidTokenItem());
    }

    @Override
    protected void onResetSubclassState() {
        spout = null;
        depot = null;
        depotBehaviour = null;
        depotPos = null;
        verifiedFilling = null;
        injectedFluid = FluidStack.EMPTY;
        injectedFluidAmount = 0;
        preExistingTankAmount = 0;
        placedItem = ItemStack.EMPTY;
        sawProcessing = false;
        fluidConsumed = false;
        outputCollected = false;
        lastObservedTicks = -1;
    }
}
