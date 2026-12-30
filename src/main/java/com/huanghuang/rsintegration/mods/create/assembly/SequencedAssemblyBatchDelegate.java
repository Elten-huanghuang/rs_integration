package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.DeployerState;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.MachineAddress;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeOutcome;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeStatus;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ResolvedStepMachine;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.simibubi.create.content.fluids.spout.FillingBySpout;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingBehaviour;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Complete real multi-machine physical pipeline delegate for Create 6.0.8
 * {@link SequencedAssemblyRecipe}.
 *
 * <p>Executes EVERY step {@code 0 .. (sequence.size() * loops - 1)} on genuine bound Create
 * machines ({@link DeployerBlockEntity} + Depot, {@link MechanicalPressBlockEntity} + Depot,
 * {@link SpoutBlockEntity} + Depot, {@link SawBlockEntity}), waiting for real Create animations
 * and timers so Create itself runs {@code SequencedAssemblyRecipe#advance(ItemStack)} (producing
 * genuine {@code "SequencedAssembly":{id, Step, Progress}} NBT) and calls {@code rollResult()} on
 * the final step — ZERO fabrication, ZERO skipped steps, ZERO double-rolling.</p>
 *
 * <p>On mid-way cancellation, power loss, chunk unload, or machine demolition:</p>
 * <ul>
 *     <li>Before Step 0 settles: recovers exact original inputs (items + drained fluid tokens).</li>
 *     <li>After {@code >= 1} step settles: marks inputs consumed (NEVER double-refunds already
 *     consumed earlier steps), safely extracts and returns the REAL half-built transitional item
 *     preserving its exact {@code "SequencedAssembly"} NBT, plus all remaining unexecuted future
 *     steps' materials/fluids (fluid overflow routed through {@link CraftFluidRecovery}), plus
 *     any surviving catalysts, durability tools, and byproducts.</li>
 * </ul>
 */
public final class SequencedAssemblyBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long PER_STEP_STALL_TIMEOUT_TICKS = 1200L;

    @Nullable
    private SequencedAssemblyRecipe assemblyRecipe;
    @Nullable
    private AnalyzedAssembly analyzed;
    @Nullable
    private UUID ownerId;
    @Nullable
    private CraftStorageEndpoint reusableReturnEndpoint;

    private final Map<AssemblyStepKind, ResolvedStepMachine> assignedMachines = new EnumMap<>(AssemblyStepKind.class);
    private final Object pipelineLockToken = new Object();
    private final List<ResolvedStepMachine> lockedMachines = new ArrayList<>();

    private int currentStep;
    private boolean pipelineCompleted;
    private boolean stepProgressObserved;

    // Active step runtime state
    private ItemStack currentItem = ItemStack.EMPTY;
    private boolean currentItemInMachine;
    private boolean sawActiveMachineRunning;
    private boolean activeStepSettled;
    private int activeStepInputSlot = -1;
    private ItemStack activePlacedHeld = ItemStack.EMPTY;
    private boolean activeHeldIsReusable;
    private FluidStack activeInjectedFluid = FluidStack.EMPTY;
    private int activeSpoutPreExistingFluidMb;
    private ItemStack activeStepInputSnapshot = ItemStack.EMPTY;

    // Reusable catalysts / durability tools owned across loops (keyed by aggregatedInputSlot)
    private final Map<Integer, ItemStack> reusableHeldStock = new LinkedHashMap<>();
    // Container remainders (e.g. empty buckets/bottles) from deploying steps
    private final List<ItemStack> collectedByproducts = new ArrayList<>();
    // Create's genuine rolled final product or scrap (NEVER re-rolled)
    private ItemStack finalPhysicalOutput = ItemStack.EMPTY;

    private Component customFailureMessage;

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof SequencedAssemblyRecipe;
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        if (!(found instanceof SequencedAssemblyRecipe seq)) return null;
        AnalyzedAssembly parsed = SequencedAssemblyRecipeSupport.analyze(seq);
        return parsed == null ? null : parsed.aggregatedInputs();
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        // Anchor can be any of the 4 participating real machines; full multi-machine resolution
        // happens in validateMachinePreconditions where player and recipe are available.
        return SequencedAssemblyMachineSupport.stepKindFromBlockEntity(root) != null;
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        releasePipelineLocks();
        assignedMachines.clear();
        ownerId = player.getUUID();
        reusableReturnEndpoint = storageEndpoint();

        if (!(recipe instanceof SequencedAssemblyRecipe seq)) {
            return PreparationResult.fatal("not a sequenced assembly recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        AnalyzedAssembly parsed = SequencedAssemblyRecipeSupport.analyze(seq);
        if (parsed == null) {
            return PreparationResult.fatal("unsupported sequenced assembly recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        assemblyRecipe = seq;
        analyzed = parsed;

        if (parsed.hasFluidSteps()
                && (storageEndpoint() == null || !MachineWaterSupply.supportsFluidStorage(storageEndpoint()))) {
            return PreparationResult.fatal("fluid storage required for sequenced assembly filling step",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }

        ResourceLocation anchorDim = level != null ? level.dimension().location() : null;
        for (AssemblyStepKind kind : parsed.requiredKinds()) {
            List<MachineAddress> candidates = SequencedAssemblyMachineSupport.discoverBoundMachines(
                    player, kind, anchorDim, pos);
            if (candidates.isEmpty()) {
                releasePipelineLocks();
                return PreparationResult.fatal(
                        "missing bound machine for sequenced assembly step: " + kind,
                        Component.translatable(
                                "rsi.create.error.assembly_missing_machine",
                                Component.translatable(kind.displayLangKey())));
            }

            ResolvedStepMachine chosen = null;
            ProbeOutcome bestFailure = null;
            for (MachineAddress addr : candidates) {
                ServerLevel machineLevel = player.server.getLevel(
                        ResourceKey.create(Registries.DIMENSION, addr.dim()));
                if (machineLevel == null) continue;
                ProbeOutcome probe = SequencedAssemblyMachineSupport.probeMachine(
                        machineLevel, addr.pos(), kind, parsed, pipelineLockToken, true);
                if (probe.ready()) {
                    BlockPos depotPos = kind == AssemblyStepKind.CUTTING ? null : addr.pos().below(2);
                    ResolvedStepMachine candidate = new ResolvedStepMachine(
                            kind, machineLevel, addr.dim(), addr.pos(), depotPos);
                    if (CreateWorkstationLocks.tryAcquireAll(
                            candidate.dim(), candidate.lockPositions(), pipelineLockToken)) {
                        chosen = candidate;
                        lockedMachines.add(candidate);
                        break;
                    } else {
                        bestFailure = new ProbeOutcome(ProbeStatus.BUSY,
                                Component.translatable("rsi.create.error.workstation_busy"));
                    }
                } else {
                    bestFailure = selectMostInformativeFailure(bestFailure, probe);
                }
            }

            if (chosen == null) {
                releasePipelineLocks();
                if (bestFailure == null) {
                    return PreparationResult.fatal("no valid machine for " + kind,
                            Component.translatable(
                                    "rsi.create.error.assembly_missing_machine",
                                    Component.translatable(kind.displayLangKey())));
                }
                return switch (bestFailure.status()) {
                    case UNPOWERED -> PreparationResult.waiting("assembly step machine unpowered: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason() : unpoweredMessage());
                    case UNLOADED, BUSY -> PreparationResult.retry("assembly step machine busy/unloaded: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason()
                                    : Component.translatable("rsi.create.error.workstation_busy"));
                    default -> PreparationResult.fatal("assembly step machine incompatible: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason()
                                    : Component.translatable("rsi.create.error.structure"));
                };
            }
            assignedMachines.put(kind, chosen);
        }

        return PreparationResult.ready();
    }

    @Override
    protected boolean structureValid() {
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return false;
        }
        if (analyzed == null) return true;
        for (Map.Entry<AssemblyStepKind, ResolvedStepMachine> entry : assignedMachines.entrySet()) {
            ResolvedStepMachine m = entry.getValue();
            if (!CreateKineticSupport.isPosLoaded(m.level(), m.machinePos())) return false;
            BlockEntity be = m.level().getBlockEntity(m.machinePos());
            if (be == null || be.isRemoved()
                    || SequencedAssemblyMachineSupport.stepKindFromBlockEntity(be) != entry.getKey()) {
                return false;
            }
            if (m.depotPos() != null
                    && SequencedAssemblyMachineSupport.validateDepotBelow(m.level(), m.machinePos()) == null) {
                return false;
            }
        }
        return !assignedMachines.isEmpty();
    }

    @Override
    protected boolean inputsIdle() {
        // Real per-machine idle check is enforced in validateMachinePreconditions across all step machines.
        return true;
    }

    @Override
    protected boolean isPowered() {
        if (analyzed == null || assignedMachines.isEmpty()) return true;
        if (started && !pipelineCompleted && currentStep < analyzed.totalSteps()) {
            AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
            return isStepMachinePowered(assignedMachines.get(step.kind()));
        }
        for (ResolvedStepMachine m : assignedMachines.values()) {
            if (!isStepMachinePowered(m)) return false;
        }
        return true;
    }

    private boolean isStepMachinePowered(@Nullable ResolvedStepMachine machine) {
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            return false;
        }
        BlockEntity be = machine.level().getBlockEntity(machine.machinePos());
        return switch (machine.kind()) {
            case DEPLOYING -> be instanceof DeployerBlockEntity d && CreateKineticSupport.isPowered(d, false);
            case PRESSING -> be instanceof MechanicalPressBlockEntity p && CreateKineticSupport.isPowered(p, false);
            case CUTTING -> be instanceof SawBlockEntity s && CreateKineticSupport.isPowered(s, false);
            case FILLING -> be instanceof SpoutBlockEntity; // Spout needs no rotation.
        };
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (assemblyRecipe == null || analyzed == null || !structureValid()) {
            return false;
        }
        currentStep = 0;
        pipelineCompleted = false;
        stepProgressObserved = false;
        currentItem = materials.get(0).copyWithCount(1);
        placed(0);
        currentItemInMachine = false;
        sawActiveMachineRunning = false;
        activeStepSettled = false;
        activeStepInputSlot = -1;
        activePlacedHeld = ItemStack.EMPTY;
        activeHeldIsReusable = false;
        activeInjectedFluid = FluidStack.EMPTY;
        collectedByproducts.clear();
        finalPhysicalOutput = ItemStack.EMPTY;
        customFailureMessage = null;

        // Seed reusable catalysts/durability tools into reusableHeldStock (unless already transferred from prior op).
        for (AnalyzedStep step : analyzed.sequenceSteps()) {
            if (!step.isReusableHeld() || step.aggregatedInputSlot() < 0) continue;
            int slot = step.aggregatedInputSlot();
            if (!reusableHeldStock.containsKey(slot)) {
                ItemStack reserved = materials.get(slot);
                if (reserved == null || reserved.isEmpty()) return false;
                reusableHeldStock.put(slot, reserved.copyWithCount(1));
                placed(slot);
            } else {
                // Already owned from previous worker operation; avoid double-refunding slot copy.
                placed(slot);
            }
        }

        // Retain chunks of every assigned machine in the pipeline.
        for (ResolvedStepMachine machine : assignedMachines.values()) {
            forceMachineChunk(machine.level(), machine.machinePos(), true);
        }

        // Dispatch Step 0 onto its real bound Create machine.
        if (!dispatchCurrentStep()) {
            // Roll back currentItem into remaining slot 0 so start failure refunds cleanly.
            if (!currentItem.isEmpty()) {
                remaining.set(0, currentItem.copy());
                currentItem = ItemStack.EMPTY;
            }
            return false;
        }
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || assemblyRecipe == null || analyzed == null) return false;
        if (pipelineCompleted) return true;

        AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
        ResolvedStepMachine machine = assignedMachines.get(step.kind());
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            customFailureMessage = Component.translatable("rsi.create.error.chunk_unloaded");
            return false;
        }

        StepPollResult poll = pollActiveStep(step, machine);
        if (poll == StepPollResult.FAILED) {
            // Observed externally broken/corrupted state; observeMachineCraft will fail honestly.
            return false;
        }
        if (poll != StepPollResult.STEP_DONE) {
            return false;
        }

        // Real Create machine completed this step! Advance step counter.
        currentStep++;
        currentItemInMachine = false;
        sawActiveMachineRunning = false;
        activeStepSettled = false;
        activeStepInputSlot = -1;
        activePlacedHeld = ItemStack.EMPTY;
        activeHeldIsReusable = false;
        activeInjectedFluid = FluidStack.EMPTY;
        activeSpoutPreExistingFluidMb = 0;
        activeStepInputSnapshot = ItemStack.EMPTY;
        stepProgressObserved = true;
        observedCycle = MachineCycleProgress.of(currentStep, analyzed.totalSteps());

        if (currentStep >= analyzed.totalSteps()) {
            // Final step completed: Create itself executed SequencedAssemblyRecipe#rollResult().
            // NEVER re-roll! Accept Create's genuine physical output (main product or scrap).
            finalPhysicalOutput = currentItem.copy();
            currentItem = ItemStack.EMPTY;
            pipelineCompleted = true;
            consumed = true;
            return true;
        }

        // Verify Create produced the genuine transitional item with exact SequencedAssembly NBT.
        if (!SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(
                currentItem, assemblyRecipe, currentStep)) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_unexpected_output");
            return false;
        }

        // Immediately dispatch the next physical step in the pipeline!
        if (!dispatchCurrentStep()) {
            if (customFailureMessage == null) {
                customFailureMessage = Component.translatable("rsi.create.error.assembly_step_dispatch");
            }
            return false;
        }
        return false;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(
            @Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (customFailureMessage != null) {
            return failObservation("sequenced assembly step failed");
        }
        CraftObservation baseObs = super.observeMachineCraft(current, be);
        if (customFailureMessage != null && baseObs.phase() != CraftPhase.DONE) {
            return failObservation("sequenced assembly step failed");
        }
        return baseObs;
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected boolean hasProcessingProgress() {
        boolean p = stepProgressObserved;
        stepProgressObserved = false;
        return p;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (analyzed == null) return MachineCycleProgress.UNKNOWN;
        return MachineCycleProgress.of(Math.min(currentStep, analyzed.totalSteps()), analyzed.totalSteps());
    }

    @Override
    protected long stallTimeoutTicks() {
        return PER_STEP_STALL_TIMEOUT_TICKS;
    }

    // -------------------------------------------------------------------------
    // Step dispatching onto real Create machines (NO skipped timers/animations)
    // -------------------------------------------------------------------------

    private boolean dispatchCurrentStep() {
        if (assemblyRecipe == null || analyzed == null || currentItem.isEmpty()) return false;
        AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
        ResolvedStepMachine machine = assignedMachines.get(step.kind());
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            return false;
        }

        // Step 0 multi-sequence collision check before committing base item.
        if (currentStep == 0) {
            ItemStack previewHeld = peekStepHeldItem(step);
            FluidStack previewFluid = peekStepFluid(step);
            if (SequencedAssemblyMachineSupport.hasStepZeroSequenceConflict(
                    machine.level(), assemblyRecipe, step, currentItem, previewHeld, previewFluid)) {
                customFailureMessage = Component.translatable("rsi.create.error.assembly_step0_conflict");
                return false;
            }
        }

        return switch (step.kind()) {
            case DEPLOYING -> dispatchDeployerStep(step, machine);
            case PRESSING -> dispatchPressStep(machine);
            case FILLING -> dispatchSpoutStep(step, machine);
            case CUTTING -> dispatchSawStep(step, machine);
        };
    }

    private boolean dispatchDeployerStep(AnalyzedStep step, ResolvedStepMachine machine) {
        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (deployer == null || depotBe == null) return false;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
        if (depot == null || !depot.isEmpty() || handler == null || handler.getSlots() != 1
                || !handler.getHeld().isEmpty()) {
            return false;
        }

        DeployerState ds = SequencedAssemblyMachineSupport.readDeployerState(deployer);
        if (!SequencedAssemblyMachineSupport.DEPLOYER_MODE_USE.equals(ds.mode())
                || ds.redstoneLocked()
                || !SequencedAssemblyMachineSupport.DEPLOYER_STATE_WAITING.equals(ds.state())) {
            return false;
        }

        ItemStack heldToPlace;
        int slot = step.aggregatedInputSlot();
        if (step.isReusableHeld()) {
            ItemStack reusable = reusableHeldStock.get(slot);
            if (reusable == null || reusable.isEmpty()) {
                customFailureMessage = Component.translatable("rsi.create.error.assembly_tool_broken");
                return false;
            }
            heldToPlace = reusable.copyWithCount(1);
        } else {
            if (slot < 0 || slot >= remaining.size() || remaining.get(slot).isEmpty()) {
                return false;
            }
            heldToPlace = remaining.get(slot).copyWithCount(1);
        }

        if (!CreateKineticSupport.filterAllowsItem(deployer, heldToPlace)) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_deployer_filter");
            return false;
        }
        // Interference guard #2: SandPaperItem preempts SequencedAssemblyRecipe when a polishing recipe matches!
        if (SequencedAssemblyMachineSupport.isPreemptedBySandpaperPolishing(
                machine.level(), currentItem, heldToPlace)) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_sandpaper_conflict");
            return false;
        }

        handler.set(heldToPlace.copy());
        // Verify Create's Deployer actually resolves a DeployerApplicationRecipe for (currentItem, heldToPlace).
        Recipe<?> nativeMatch = deployer.getRecipe(currentItem.copy());
        if (!(nativeMatch instanceof DeployerApplicationRecipe)) {
            handler.set(ItemStack.EMPTY);
            customFailureMessage = Component.translatable("rsi.create.error.assembly_deployer_conflict");
            return false;
        }

        if (!step.isReusableHeld()) {
            placedPartial(slot, 1);
        } else {
            reusableHeldStock.remove(slot);
        }

        activeStepInputSlot = slot;
        activePlacedHeld = heldToPlace.copy();
        activeHeldIsReusable = step.isReusableHeld();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        currentItemInMachine = true;
        return true;
    }

    private boolean dispatchPressStep(ResolvedStepMachine machine) {
        MechanicalPressBlockEntity press = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), MechanicalPressBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (press == null || depotBe == null || press.getPressingBehaviour().running) return false;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || !depot.isEmpty()) return false;

        activeStepInputSlot = -1;
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        currentItemInMachine = true;
        return true;
    }

    private boolean dispatchSpoutStep(AnalyzedStep step, ResolvedStepMachine machine) {
        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
        DepotBlockEntity depotBe = SequencedAssemblyMachineSupport.validateDepotBelow(
                machine.level(), machine.machinePos());
        if (spout == null || depotBe == null || spout.processingTicks != -1) return false;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || !depot.isEmpty()) return false;

        int slot = step.aggregatedInputSlot();
        if (slot < 0 || slot >= remaining.size() || remaining.get(slot).isEmpty()) return false;
        FluidStack availableTokenFluid = FluidTokenItem.fluid(remaining.get(slot));
        int reqMb = step.requiredFluidMb();
        if (availableTokenFluid.isEmpty() || availableTokenFluid.getAmount() < reqMb) return false;

        FluidStack toInject = availableTokenFluid.copy();
        toInject.setAmount(reqMb);

        // Verify on server main thread that Create's FillingBySpout matches our exact item+fluid volume.
        if (!FillingBySpout.canItemBeFilled(machine.level(), currentItem)
                || FillingBySpout.getRequiredAmountForItem(machine.level(), currentItem, toInject.copy()) != reqMb) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_spout_mismatch");
            return false;
        }

        SmartFluidTankBehaviour tankBehaviour = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        if (tankBehaviour == null) return false;
        SmartFluidTank tank = tankBehaviour.getPrimaryHandler();
        int preExistingMb = tank.isEmpty() ? 0 : tank.getFluidAmount();
        if (!tank.isEmpty() && (!tank.getFluid().isFluidEqual(toInject) || tank.getSpace() < reqMb)) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_spout_tank");
            return false;
        }
        int filled = tank.fill(toInject.copy(), IFluidHandler.FluidAction.EXECUTE);
        if (filled != reqMb) {
            if (filled > 0) {
                FluidStack undo = toInject.copy();
                undo.setAmount(filled);
                tank.drain(undo, IFluidHandler.FluidAction.EXECUTE);
            }
            return false;
        }

        placedPartial(slot, reqMb);
        activeStepInputSlot = slot;
        activeInjectedFluid = toInject.copy();
        activeSpoutPreExistingFluidMb = preExistingMb;
        activeStepInputSnapshot = currentItem.copy();
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        depot.setCenteredHeldItem(new TransportedItemStack(currentItem.copy()));
        depotBe.notifyUpdate();
        currentItemInMachine = true;
        return true;
    }

    private boolean dispatchSawStep(AnalyzedStep step, ResolvedStepMachine machine) {
        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SawBlockEntity.class);
        if (saw == null || !saw.inventory.isEmpty()) return false;
        if (!CreateKineticSupport.filterAllowsItem(saw, step.declaredStepResult())) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_saw_filter");
            return false;
        }

        activeStepInputSlot = -1;
        sawActiveMachineRunning = false;
        activeStepSettled = false;

        ItemStack leftover = saw.inventory.insertItem(0, currentItem.copy(), false);
        if (!leftover.isEmpty()) return false;
        saw.sendData();
        currentItemInMachine = true;
        return true;
    }

    // -------------------------------------------------------------------------
    // Step completion polling (real timers + genuine Create outputs)
    // -------------------------------------------------------------------------

    private enum StepPollResult {
        RUNNING,
        STEP_DONE,
        FAILED
    }

    private StepPollResult pollActiveStep(AnalyzedStep step, ResolvedStepMachine machine) {
        return switch (step.kind()) {
            case DEPLOYING -> pollDeployerStep(step, machine);
            case PRESSING -> pollPressStep(machine);
            case FILLING -> pollSpoutStep(machine);
            case CUTTING -> pollSawStep(machine);
        };
    }

    private StepPollResult pollDeployerStep(AnalyzedStep step, ResolvedStepMachine machine) {
        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (deployer == null || depotBe == null) {
            customFailureMessage = Component.translatable("rsi.create.error.structure_changed");
            return StepPollResult.FAILED;
        }
        DeployerState ds = SequencedAssemblyMachineSupport.readDeployerState(deployer);
        if (!SequencedAssemblyMachineSupport.DEPLOYER_MODE_USE.equals(ds.mode())) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_deployer_mode");
            return StepPollResult.FAILED;
        }
        if (SequencedAssemblyMachineSupport.DEPLOYER_STATE_EXPANDING.equals(ds.state())
                || SequencedAssemblyMachineSupport.DEPLOYER_STATE_RETRACTING.equals(ds.state())) {
            sawActiveMachineRunning = true;
            stepProgressObserved = true;
        }
        if (SequencedAssemblyMachineSupport.DEPLOYER_STATE_RETRACTING.equals(ds.state())
                && ds.timer() < 1000) {
            activeStepSettled = true;
            consumed = true;
        }

        if (!sawActiveMachineRunning || !SequencedAssemblyMachineSupport.DEPLOYER_STATE_WAITING.equals(ds.state())) {
            return StepPollResult.RUNNING;
        }

        // Step finished: harvest genuine output from Depot + surviving held tool/catalyst/remainders from Deployer.
        List<ItemStack> depotItems = drainDepot(depotBe);
        harvestDeployerHandAndOverflow(deployer, step);

        if (depotItems.isEmpty()) {
            customFailureMessage = Component.translatable("rsi.create.error.output_removed");
            return StepPollResult.FAILED;
        }
        currentItem = depotItems.get(0).copy();
        for (int i = 1; i < depotItems.size(); i++) {
            collectedByproducts.add(depotItems.get(i).copy());
        }
        activeStepSettled = true;
        consumed = true;
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollPressStep(ResolvedStepMachine machine) {
        MechanicalPressBlockEntity press = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), MechanicalPressBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (press == null || depotBe == null) {
            customFailureMessage = Component.translatable("rsi.create.error.structure_changed");
            return StepPollResult.FAILED;
        }
        PressingBehaviour pb = press.getPressingBehaviour();
        if (pb.running) {
            sawActiveMachineRunning = true;
            stepProgressObserved = true;
        }
        if (pb.runningTicks >= PressingBehaviour.CYCLE / 2 || pb.finished) {
            activeStepSettled = true;
            consumed = true;
        }
        if (!sawActiveMachineRunning || pb.running) {
            return StepPollResult.RUNNING;
        }

        List<ItemStack> depotItems = drainDepot(depotBe);
        if (depotItems.isEmpty()) {
            customFailureMessage = Component.translatable("rsi.create.error.output_removed");
            return StepPollResult.FAILED;
        }
        currentItem = depotItems.get(0).copy();
        for (int i = 1; i < depotItems.size(); i++) {
            collectedByproducts.add(depotItems.get(i).copy());
        }
        activeStepSettled = true;
        consumed = true;
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollSpoutStep(ResolvedStepMachine machine) {
        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.depotPos(), DepotBlockEntity.class);
        if (spout == null || depotBe == null) {
            customFailureMessage = Component.translatable("rsi.create.error.structure_changed");
            return StepPollResult.FAILED;
        }
        if (spout.processingTicks >= 0) {
            sawActiveMachineRunning = true;
            stepProgressObserved = true;
            // Avoid Tick-5 cross-BE tick-order race: if Depot ticked before Spout on tick 5,
            // FillingBySpout.fillItem has not yet run. Settle unconditionally for ticks < 5,
            // and at ticks == 5 only after confirming depot item changed or injected fluid drained.
            if (spout.processingTicks < 5
                    || (spout.processingTicks == 5 && hasSpoutAlreadyApplied(spout, depotBe))) {
                activeStepSettled = true;
                consumed = true;
                activeInjectedFluid = FluidStack.EMPTY;
                activeSpoutPreExistingFluidMb = 0;
            }
            return StepPollResult.RUNNING;
        }
        if (!sawActiveMachineRunning) {
            return StepPollResult.RUNNING;
        }

        List<ItemStack> depotItems = drainDepot(depotBe);
        if (depotItems.isEmpty()) {
            customFailureMessage = Component.translatable("rsi.create.error.output_removed");
            return StepPollResult.FAILED;
        }
        currentItem = depotItems.get(0).copy();
        for (int i = 1; i < depotItems.size(); i++) {
            collectedByproducts.add(depotItems.get(i).copy());
        }
        activeStepSettled = true;
        consumed = true;
        activeInjectedFluid = FluidStack.EMPTY;
        return StepPollResult.STEP_DONE;
    }

    private StepPollResult pollSawStep(ResolvedStepMachine machine) {
        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                machine.level(), machine.machinePos(), SawBlockEntity.class);
        if (saw == null) {
            customFailureMessage = Component.translatable("rsi.create.error.structure_changed");
            return StepPollResult.FAILED;
        }
        if (!saw.inventory.isEmpty()) {
            sawActiveMachineRunning = true;
            stepProgressObserved = true;
        }
        if (!saw.inventory.appliedRecipe) {
            if (sawActiveMachineRunning && saw.inventory.isEmpty()) {
                customFailureMessage = Component.translatable("rsi.create.error.output_removed");
                return StepPollResult.FAILED;
            }
            return StepPollResult.RUNNING;
        }

        // Intercept output from saw.inventory slots 1..31 BEFORE Create ejects it as an ItemEntity!
        List<ItemStack> outputs = new ArrayList<>();
        for (int slot = 1; slot < saw.inventory.getSlots(); slot++) {
            ItemStack s = saw.inventory.getStackInSlot(slot);
            if (!s.isEmpty()) outputs.add(s.copy());
        }
        saw.inventory.clear();
        saw.inventory.remainingTime = -1.0F;
        saw.sendData();

        if (outputs.isEmpty()) {
            customFailureMessage = Component.translatable("rsi.create.error.output_removed");
            return StepPollResult.FAILED;
        }
        currentItem = outputs.get(0).copy();
        for (int i = 1; i < outputs.size(); i++) {
            collectedByproducts.add(outputs.get(i).copy());
        }
        activeStepSettled = true;
        consumed = true;
        return StepPollResult.STEP_DONE;
    }

    // -------------------------------------------------------------------------
    // Physical output handoff & reusable tool/catalyst lifecycle
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        List<ItemStack> out = new ArrayList<>();
        if (!finalPhysicalOutput.isEmpty()) {
            out.add(finalPhysicalOutput.copy());
            finalPhysicalOutput = ItemStack.EMPTY;
        }
        for (ItemStack byproduct : collectedByproducts) {
            if (!byproduct.isEmpty()) out.add(byproduct.copy());
        }
        collectedByproducts.clear();

        if (hasPlannedDurabilityReturn() && analyzed != null) {
            for (AnalyzedStep step : analyzed.sequenceSteps()) {
                if (!step.durabilityTool()) continue;
                ItemStack tool = reusableHeldStock.remove(step.aggregatedInputSlot());
                if (tool != null && !tool.isEmpty()) {
                    out.add(tool.copy());
                }
            }
        }
        return out;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : reusableHeldStock.values()) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        reusableHeldStock.clear();
        return out;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        CraftStorageEndpoint endpoint = reusableReturnEndpoint != null ? reusableReturnEndpoint : storageEndpoint();
        for (ItemStack stack : collectReusableMaterials(player)) {
            returnPhysicalItemSafe(player, stack, endpoint);
        }
        reusableReturnEndpoint = null;
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (reusableHeldStock.isEmpty()) return true;
        if (!(successor instanceof SequencedAssemblyBatchDelegate next)
                || assemblyRecipe == null || next.assemblyRecipe == null
                || !assemblyRecipe.getId().equals(next.assemblyRecipe.getId())
                || !next.reusableHeldStock.isEmpty()) {
            return false;
        }
        for (Map.Entry<Integer, ItemStack> entry : reusableHeldStock.entrySet()) {
            next.reusableHeldStock.put(entry.getKey(), entry.getValue().copy());
        }
        next.reusableReturnEndpoint = reusableReturnEndpoint;
        reusableHeldStock.clear();
        reusableReturnEndpoint = null;
        return true;
    }

    // -------------------------------------------------------------------------
    // Honest mid-way cancellation / failure / demolition / power-loss recovery
    // -------------------------------------------------------------------------

    /**
     * Pure snapshot describing what an honest mid-way cancellation MUST return:
     * <ul>
     *     <li>{@code unconsumedOriginalInputs}: remaining unexecuted steps' items/fluids + catalysts
     *     (passed to {@code settleFailureRecoveredInputs}, NEVER including already-consumed inputs!).</li>
     *     <li>{@code transformedAndByproductReturns}: the REAL half-built transitional item (with exact
     *     {@code "SequencedAssembly"} NBT), any worn durability tools, and any already-collected byproducts
     *     (returned physically to storage/player without polluting committed input refunds).</li>
     * </ul>
     */
    public record CancellationRecoveryPlan(
            boolean inputsConsumed,
            List<ItemStack> unconsumedOriginalInputs,
            List<ItemStack> transformedAndByproductReturns) {
        public CancellationRecoveryPlan {
            unconsumedOriginalInputs = List.copyOf(unconsumedOriginalInputs);
            transformedAndByproductReturns = List.copyOf(transformedAndByproductReturns);
        }
    }

    /**
     * Pure recovery planner — directly unit-testable for every Create sequence recipe
     * ({@code precision_mechanism}, {@code sturdy_sheet}, {@code track}, custom cutting/catalyst).
     */
    public static CancellationRecoveryPlan buildCancellationRecovery(
            int completedSteps,
            boolean activeStepSettled,
            ItemStack recoveredActiveItem,
            ItemStack recoveredActiveHeld,
            boolean activeHeldIsReusable,
            ItemStack recoveredActiveFluidToken,
            List<ItemStack> remainingFutureSlots,
            List<IngredientSpec> requiredSpecs,
            Map<Integer, ItemStack> reusableHeldStock,
            List<ItemStack> byproducts) {
        boolean anyConsumed = completedSteps > 0 || activeStepSettled;
        List<ItemStack> unconsumedOriginals = new ArrayList<>();
        List<ItemStack> transformedReturns = new ArrayList<>();

        // 1. Active workpiece: original base item if step 0 never settled; real half-built NBT item otherwise!
        if (recoveredActiveItem != null && !recoveredActiveItem.isEmpty()) {
            if (!anyConsumed && !SequencedAssemblyRecipeSupport.hasSequencedAssemblyTag(recoveredActiveItem)) {
                unconsumedOriginals.add(recoveredActiveItem.copy());
            } else {
                transformedReturns.add(recoveredActiveItem.copy());
            }
        }

        // 2. Active step's held item (from Deployer main hand):
        if (recoveredActiveHeld != null && !recoveredActiveHeld.isEmpty()) {
            if (!activeStepSettled) {
                unconsumedOriginals.add(recoveredActiveHeld.copy());
            } else if (activeHeldIsReusable && recoveredActiveHeld.isDamageableItem()
                    && recoveredActiveHeld.getDamageValue() > 0) {
                transformedReturns.add(recoveredActiveHeld.copy());
            } else if (activeHeldIsReusable) {
                unconsumedOriginals.add(recoveredActiveHeld.copy());
            } else {
                // Remainder from consumed item (e.g. empty bucket)
                transformedReturns.add(recoveredActiveHeld.copy());
            }
        }

        // 3. Active step's drained unconsumed fluid token (Spout before processingTicks <= 5):
        if (!activeStepSettled && recoveredActiveFluidToken != null && !recoveredActiveFluidToken.isEmpty()) {
            unconsumedOriginals.add(recoveredActiveFluidToken.copy());
        }

        // 4. All unexecuted future steps' remaining inputs (items + fluid tokens):
        if (remainingFutureSlots != null) {
            for (ItemStack slot : remainingFutureSlots) {
                if (slot != null && !slot.isEmpty()) {
                    unconsumedOriginals.add(slot.copy());
                }
            }
        }

        // 5. Surviving catalysts / durability tools across loops:
        if (reusableHeldStock != null) {
            for (Map.Entry<Integer, ItemStack> entry : reusableHeldStock.entrySet()) {
                ItemStack stack = entry.getValue();
                if (stack == null || stack.isEmpty()) continue;
                int slot = entry.getKey();
                boolean isDamagedTool = stack.isDamageableItem() && stack.getDamageValue() > 0
                        && slot >= 0 && slot < requiredSpecs.size()
                        && requiredSpecs.get(slot).role() == DemandRole.DURABILITY;
                if (isDamagedTool) {
                    transformedReturns.add(stack.copy());
                } else {
                    unconsumedOriginals.add(stack.copy());
                }
            }
        }

        // 6. Any already-collected byproducts from earlier completed steps:
        if (byproducts != null) {
            for (ItemStack byproduct : byproducts) {
                if (byproduct != null && !byproduct.isEmpty()) {
                    transformedReturns.add(byproduct.copy());
                }
            }
        }

        return new CancellationRecoveryPlan(anyConsumed, unconsumedOriginals, transformedReturns);
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        // Handled completely by our overridden clearMachineState / clearMissingMachineState / clearUnavailableMachineState.
        return List.of();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        settlePipelineRecovery(player, true);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settlePipelineRecovery(player, true);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        // Never force-load unloaded chunks; only recover what is already in memory / loaded step machines.
        settlePipelineRecovery(player, false);
    }

    private void settlePipelineRecovery(@Nullable ServerPlayer player, boolean inspectActiveMachine) {
        ItemStack recoveredWorkpiece = ItemStack.EMPTY;
        ItemStack recoveredHeld = ItemStack.EMPTY;
        ItemStack recoveredFluidToken = ItemStack.EMPTY;

        if (inspectActiveMachine && currentItemInMachine && analyzed != null && currentStep < analyzed.totalSteps()) {
            AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
            ResolvedStepMachine machine = assignedMachines.get(step.kind());
            if (machine != null && CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
                switch (step.kind()) {
                    case DEPLOYING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                        DeployerBlockEntity deployer = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), DeployerBlockEntity.class);
                        if (deployer != null) {
                            DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
                            if (handler != null) {
                                ItemStack held = handler.getHeld();
                                if (!held.isEmpty()) {
                                    recoveredHeld = held.copy();
                                    handler.set(ItemStack.EMPTY);
                                }
                                drainDeployerOverflowToByproducts(deployer, handler);
                            }
                        }
                    }
                    case PRESSING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                    }
                    case FILLING -> {
                        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.depotPos(), DepotBlockEntity.class);
                        if (depotBe != null) {
                            List<ItemStack> items = drainDepot(depotBe);
                            if (!items.isEmpty()) recoveredWorkpiece = items.get(0);
                            for (int i = 1; i < items.size(); i++) collectedByproducts.add(items.get(i));
                        }
                        SpoutBlockEntity spout = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), SpoutBlockEntity.class);
                        if (!activeStepSettled) {
                            boolean itemAlreadyTransformed = recoveredWorkpiece.isEmpty()
                                    || !matchesUnchangedActiveInput(recoveredWorkpiece);
                            boolean spoutPastApplyPoint = spout != null
                                    && ((spout.processingTicks >= 0 && spout.processingTicks < 5)
                                    || (spout.processingTicks == 5 && hasSpoutTankConsumedInjected(spout)));
                            if (itemAlreadyTransformed || spoutPastApplyPoint) {
                                activeStepSettled = true;
                                activeInjectedFluid = FluidStack.EMPTY;
                            }
                        }
                        if (!activeStepSettled && !activeInjectedFluid.isEmpty() && spout != null) {
                            // Never drain pre-existing player fluid and never double-recover if Spout
                            // finished to -1 between polls. Only drain surplus above preExistingMb when
                            // either processingTicks >= 5 (pre-apply) or Spout never started (!sawRunning)
                            // with the exact unchanged input still on the Depot.
                            boolean safeToDrain = spout.processingTicks > 5
                                    || (spout.processingTicks == 5 && !hasSpoutTankConsumedInjected(spout))
                                    || (spout.processingTicks == -1
                                    && !sawActiveMachineRunning
                                    && matchesUnchangedActiveInput(recoveredWorkpiece));
                            if (safeToDrain) {
                                SmartFluidTankBehaviour tb = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
                                if (tb != null) {
                                    SmartFluidTank tank = tb.getPrimaryHandler();
                                    FluidStack stored = tank.getFluid();
                                    if (!stored.isEmpty() && stored.isFluidEqual(activeInjectedFluid)) {
                                        int surplus = Math.max(0, stored.getAmount() - activeSpoutPreExistingFluidMb);
                                        int drainable = Math.min(activeInjectedFluid.getAmount(), surplus);
                                        if (drainable > 0) {
                                            FluidStack request = activeInjectedFluid.copy();
                                            request.setAmount(drainable);
                                            FluidStack drained = tank.drain(request, IFluidHandler.FluidAction.EXECUTE);
                                            if (!drained.isEmpty()) {
                                                recoveredFluidToken = FluidTokenItem.token(drained);
                                            }
                                        }
                                    }
                                }
                                spout.processingTicks = -1;
                                spout.notifyUpdate();
                            }
                        }
                    }
                    case CUTTING -> {
                        SawBlockEntity saw = CreateKineticSupport.loadedBlockEntity(
                                machine.level(), machine.machinePos(), SawBlockEntity.class);
                        if (saw != null && !saw.inventory.isEmpty()) {
                            if (!saw.inventory.appliedRecipe) {
                                recoveredWorkpiece = saw.inventory.getStackInSlot(0).copy();
                            } else {
                                activeStepSettled = true;
                                for (int s = 1; s < saw.inventory.getSlots(); s++) {
                                    ItemStack st = saw.inventory.getStackInSlot(s);
                                    if (!st.isEmpty()) {
                                        if (recoveredWorkpiece.isEmpty()) recoveredWorkpiece = st.copy();
                                        else collectedByproducts.add(st.copy());
                                    }
                                }
                            }
                            saw.inventory.clear();
                            saw.inventory.remainingTime = -1.0F;
                            saw.sendData();
                        }
                    }
                }
            }
        } else if (!currentItemInMachine && !currentItem.isEmpty()) {
            // Only refund in-memory currentItem when it is NOT physically sitting inside a machine
            // (e.g. an unloaded chunk), preventing item duplication on chunk-unload cancellation.
            recoveredWorkpiece = currentItem.copy();
        } else if (!currentItemInMachine && !finalPhysicalOutput.isEmpty()) {
            recoveredWorkpiece = finalPhysicalOutput.copy();
        }

        CancellationRecoveryPlan plan = buildCancellationRecovery(
                currentStep,
                activeStepSettled,
                recoveredWorkpiece,
                recoveredHeld,
                activeHeldIsReusable,
                recoveredFluidToken,
                remaining,
                required,
                reusableHeldStock,
                collectedByproducts);

        consumed = plan.inputsConsumed() || (currentItemInMachine && !inspectActiveMachine);

        // Return real half-built transitional item (with exact SequencedAssembly NBT), worn tools, and byproducts.
        CraftStorageEndpoint endpoint = reusableReturnEndpoint != null ? reusableReturnEndpoint : storageEndpoint();
        for (ItemStack physicalReturn : plan.transformedAndByproductReturns()) {
            returnPhysicalItemSafe(player, physicalReturn, endpoint);
        }

        // Settle ONLY genuine unconsumed original inputs (never double-refunding consumed earlier steps).
        settleFailureRecoveredInputs(plan.unconsumedOriginalInputs(), player);

        releasePipelineLocks();
        releaseWorkstationLocks();
        resetState();
    }

    @Override
    public void releasePreparationResources() {
        releasePipelineLocks();
        super.releasePreparationResources();
    }

    @Override
    protected void onResetSubclassState() {
        releasePipelineLocks();
        assemblyRecipe = null;
        analyzed = null;
        assignedMachines.clear();
        currentStep = 0;
        pipelineCompleted = false;
        stepProgressObserved = false;
        currentItem = ItemStack.EMPTY;
        currentItemInMachine = false;
        sawActiveMachineRunning = false;
        activeStepSettled = false;
        activeStepInputSlot = -1;
        activePlacedHeld = ItemStack.EMPTY;
        activeHeldIsReusable = false;
        activeInjectedFluid = FluidStack.EMPTY;
        activeSpoutPreExistingFluidMb = 0;
        activeStepInputSnapshot = ItemStack.EMPTY;
        reusableHeldStock.clear();
        collectedByproducts.clear();
        finalPhysicalOutput = ItemStack.EMPTY;
        customFailureMessage = null;
        reusableReturnEndpoint = null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (assemblyRecipe == null) return OutputContract.none();
        var declared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(assemblyRecipe);
        return CreateProcessingOutputSemantics.buildOutputContract(
                assemblyRecipe.getId(), declared, OutputContract.Source.SLOT);
    }

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        return true;
    }

    // -------------------------------------------------------------------------
    // Low-level machine extraction & fluid-safe return helpers
    // -------------------------------------------------------------------------

    private boolean matchesUnchangedActiveInput(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && !activeStepInputSnapshot.isEmpty()
                && ItemStack.isSameItemSameTags(stack, activeStepInputSnapshot);
    }

    private boolean hasSpoutTankConsumedInjected(SpoutBlockEntity spout) {
        if (activeInjectedFluid.isEmpty()) return true;
        SmartFluidTankBehaviour tb = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        if (tb == null) return false;
        FluidStack stored = tb.getPrimaryHandler().getFluid();
        if (stored.isEmpty() || !stored.isFluidEqual(activeInjectedFluid)) return true;
        return stored.getAmount() <= activeSpoutPreExistingFluidMb;
    }

    private boolean hasSpoutAlreadyApplied(SpoutBlockEntity spout, DepotBlockEntity depotBe) {
        if (hasSpoutTankConsumedInjected(spout)) return true;
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot == null || depot.isEmpty()) return true;
        return !matchesUnchangedActiveInput(depot.getHeldItemStack());
    }

    private List<ItemStack> drainDepot(DepotBlockEntity depotBe) {
        List<ItemStack> drained = new ArrayList<>();
        IItemHandler handler = depotBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                ItemStack extracted = handler.extractItem(slot, stack.getCount(), false);
                if (!extracted.isEmpty()) drained.add(extracted.copy());
            }
        }
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot != null && !depot.getHeldItemStack().isEmpty()) {
            drained.add(depot.getHeldItemStack().copy());
            depot.removeHeldItem();
        }
        depotBe.notifyUpdate();
        return drained;
    }

    private void harvestDeployerHandAndOverflow(DeployerBlockEntity deployer, AnalyzedStep step) {
        DeployerItemHandler handler = SequencedAssemblyMachineSupport.resolveDeployerHandler(deployer);
        if (handler == null) return;
        ItemStack held = handler.getHeld();
        if (!held.isEmpty()) {
            if (step.isReusableHeld()) {
                reusableHeldStock.put(step.aggregatedInputSlot(), held.copy());
            } else {
                // Consumable produced a craftingRemainingItem (e.g. empty bucket/bottle) placed in main hand.
                collectedByproducts.add(held.copy());
            }
            handler.set(ItemStack.EMPTY);
        }
        drainDeployerOverflowToByproducts(deployer, handler);
    }

    private void drainDeployerOverflowToByproducts(
            DeployerBlockEntity deployer, DeployerItemHandler handler) {
        // Slots 0 .. getSlots() - 2 are Deployer overflowItems (extractable).
        int overflowCount = Math.max(0, handler.getSlots() - 1);
        for (int i = 0; i < overflowCount; i++) {
            ItemStack st = handler.extractItem(i, 64, false);
            if (!st.isEmpty()) collectedByproducts.add(st.copy());
        }
        if (deployer.getPlayer() != null) {
            Inventory inv = deployer.getPlayer().getInventory();
            for (int i = 0; i < inv.getContainerSize(); i++) {
                if (i == inv.selected) continue;
                ItemStack st = inv.getItem(i);
                if (!st.isEmpty()) {
                    collectedByproducts.add(st.copy());
                    inv.setItem(i, ItemStack.EMPTY);
                }
            }
        }
    }

    private void returnPhysicalItemSafe(
            @Nullable ServerPlayer player,
            ItemStack stack,
            @Nullable CraftStorageEndpoint endpoint) {
        if (stack == null || stack.isEmpty()) return;
        ServerPlayer targetPlayer = player;
        if (targetPlayer == null && machineServer != null && ownerId != null) {
            targetPlayer = machineServer.getPlayerList().getPlayer(ownerId);
        }
        if (FluidTokenItem.isToken(stack)) {
            ItemStack leftover = endpoint != null && targetPlayer != null
                    ? CraftStorageEndpoint.insertInternal(endpoint, targetPlayer, stack, false)
                            .remainder().orElse(ItemStack.EMPTY)
                    : stack.copy();
            if (!leftover.isEmpty() && machineServer != null && ownerId != null) {
                CraftFluidRecovery.retainToEndpoint(machineServer, ownerId, targetPlayer, leftover, endpoint);
            }
            return;
        }
        ItemStack leftover = endpoint != null && targetPlayer != null
                ? CraftStorageEndpoint.insertInternal(endpoint, targetPlayer, stack, false)
                        .remainder().orElse(ItemStack.EMPTY)
                : stack.copy();
        if (!leftover.isEmpty() && targetPlayer != null) {
            PlayerUtils.safeGiveToStorage(targetPlayer, leftover, endpoint);
        }
    }

    @Nullable
    private ItemStack peekStepHeldItem(AnalyzedStep step) {
        if (step.kind() != AssemblyStepKind.DEPLOYING) return null;
        int slot = step.aggregatedInputSlot();
        if (step.isReusableHeld()) {
            return reusableHeldStock.get(slot);
        }
        return slot >= 0 && slot < remaining.size() ? remaining.get(slot) : null;
    }

    @Nullable
    private FluidStack peekStepFluid(AnalyzedStep step) {
        if (step.kind() != AssemblyStepKind.FILLING) return null;
        int slot = step.aggregatedInputSlot();
        if (slot < 0 || slot >= remaining.size()) return null;
        FluidStack fs = FluidTokenItem.fluid(remaining.get(slot));
        if (fs.isEmpty()) return null;
        FluidStack copy = fs.copy();
        copy.setAmount(step.requiredFluidMb());
        return copy;
    }

    private void releasePipelineLocks() {
        if (!lockedMachines.isEmpty()) {
            lockedMachines.clear();
        }
        CreateWorkstationLocks.releaseAllByOwner(pipelineLockToken);
    }

    private static ProbeOutcome selectMostInformativeFailure(
            @Nullable ProbeOutcome current, ProbeOutcome candidate) {
        if (current == null) return candidate;
        // Prefer retryable (UNPOWERED / BUSY / UNLOADED) over fatal when multiple machines are bound,
        // so one misconfigured spare machine doesn't hide a busy valid machine.
        int currentRank = failureRank(current.status());
        int candidateRank = failureRank(candidate.status());
        return candidateRank > currentRank ? candidate : current;
    }

    private static int failureRank(ProbeStatus status) {
        return switch (status) {
            case READY -> 5;
            case BUSY -> 4;
            case UNPOWERED -> 3;
            case UNLOADED -> 2;
            case FILTER_CONFLICT, MODE_CONFLICT -> 1;
            case INVALID_STRUCTURE -> 0;
        };
    }
}
