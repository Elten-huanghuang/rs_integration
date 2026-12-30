package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.CraftOutputInterceptor;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.Cell;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.CrafterState;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementPlan;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementSlot;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyError;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.behaviour.DirectBeltInputBehaviour;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Real physical batch delegate for Create 6.0.8 Mechanical Crafter arrays
 * ({@code create:mechanical_crafting} and {@code create:automatic_shaped}).
 *
 * <p>Key safety invariants:</p>
 * <ul>
 *     <li>Locks EVERY crafter cell in the array (plus output container/depot when present)
 *     via {@code CreateWorkstationLocks.tryAcquireAll}.</li>
 *     <li>Inserts per-cell directly through {@code crafter.getInventory().insertItem(0, ...)} —
 *     NEVER via {@code getCapability(ITEM_HANDLER)}, which routes through {@code ConnectedInput}.</li>
 *     <li>Triggers uncovered-empty-slot layouts via {@code terminal.checkCompletedRecipe(true)}
 *     without skipping Create's real {@code EXPORTING} / {@code CRAFTING} countdowns.</li>
 *     <li>Continuously drains primary output + all {@code craftingRemainingItem} remainders
 *     during {@code INSERTING} and on return to {@code IDLE} (supporting Depot, container
 *     {@code IItemHandler}, and {@code CraftOutputInterceptor} fallback for open-air terminals).</li>
 *     <li>Honest rollback: before leaving {@code IDLE}, recovers placed items via
 *     {@code crafter.getInventory().setStackInSlot(0, ItemStack.EMPTY)}; after leaving {@code IDLE},
 *     marks inputs consumed and returns any completed outputs without double-refunding.</li>
 * </ul>
 */
public final class MechanicalCrafterBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long TOTAL_CYCLE_TICKS = 3000L;

    @Nullable
    private GridLayout layout;
    @Nullable
    private TopologyError topologyError;
    @Nullable
    private PlacementPlan placementPlan;
    @Nullable
    private MechanicalCrafterBlockEntity terminal;
    @Nullable
    private BlockPos outputPos;
    private boolean hasOutputDepot;
    private boolean hasOutputContainer;
    private boolean hasOutputBelt;

    private final Map<BlockPos, ItemStack> placedPerCell = new LinkedHashMap<>();
    private final Map<Integer, ItemStack> containerBaseline = new HashMap<>();
    private final List<ItemStack> collectedOutputs = new ArrayList<>();
    @Nullable
    private CraftOutputInterceptor.CaptureHandle worldCaptureHandle;

    private boolean sawNonIdle;
    private String lastTerminalPhase = MechanicalCrafterTopology.PHASE_IDLE;
    private int lastTerminalCountdown;
    private boolean progressObserved;

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return MechanicalCrafterRecipeHandler.isSupportedByCrafter(candidate);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        return MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(found);
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        layout = null;
        topologyError = null;
        placementPlan = null;
        terminal = null;
        outputPos = null;
        hasOutputDepot = false;
        hasOutputContainer = false;
        hasOutputBelt = false;

        if (!(root instanceof MechanicalCrafterBlockEntity anchor)) {
            topologyError = TopologyError.EMPTY_CHAIN;
            return false;
        }
        TopologyResult result = MechanicalCrafterTopology.analyzeChain(currentLevel, anchor);
        if (!result.valid()) {
            topologyError = result.error();
            return false;
        }
        layout = result.layout();
        terminal = CreateKineticSupport.loadedBlockEntity(
                currentLevel, layout.terminalPos(), MechanicalCrafterBlockEntity.class);
        if (terminal == null || terminal.isRemoved()) {
            topologyError = TopologyError.NO_TERMINAL;
            return false;
        }

        Direction outDir = terminal.getTargetDirection();
        outputPos = terminal.getBlockPos().relative(outDir).immutable();
        detectOutputTarget(currentLevel);
        return true;
    }

    private void detectOutputTarget(ServerLevel currentLevel) {
        hasOutputDepot = false;
        hasOutputContainer = false;
        hasOutputBelt = false;
        if (outputPos == null || !CreateKineticSupport.isPosLoaded(currentLevel, outputPos)) return;
        BlockEntity outBe = currentLevel.getBlockEntity(outputPos);
        if (outBe instanceof DepotBlockEntity depotBe
                && depotBe.getBehaviour(DepotBehaviour.TYPE) != null) {
            hasOutputDepot = true;
            hasOutputContainer = true;
            return;
        }
        // Check BeltBlockEntity BEFORE ForgeCapabilities.ITEM_HANDLER: Create belts expose a non-null
        // ItemHandlerBeltSegment capability, which would otherwise look like a normal container and
        // allow moving belts to carry away crafted outputs.
        if (outBe instanceof BeltBlockEntity) {
            hasOutputBelt = true;
            return;
        }
        if (outBe != null && !outBe.isRemoved()) {
            Direction insertSide = terminal.getTargetDirection().getOpposite();
            IItemHandler handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, insertSide).orElse(null);
            if (handler == null) {
                handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
            }
            if (handler != null) {
                hasOutputContainer = true;
            }
        }
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel currentLevel, BlockPos machinePos) {
        if (layout == null) return List.of();
        List<BlockPos> locks = new ArrayList<>(layout.cells().size() + 1);
        locks.addAll(layout.allPositions());
        if (outputPos != null && hasOutputContainer) {
            locks.add(outputPos);
        }
        return locks;
    }

    @Override
    protected boolean structureValid() {
        if (level == null || layout == null || terminal == null || terminal.isRemoved()) {
            return false;
        }
        if (!CreateKineticSupport.isPosLoaded(level, layout.terminalPos())) return false;
        if (level.getBlockEntity(layout.terminalPos()) != terminal) return false;
        for (Cell cell : layout.cells()) {
            if (!CreateKineticSupport.isPosLoaded(level, cell.pos())) return false;
            MechanicalCrafterBlockEntity be = CreateKineticSupport.loadedBlockEntity(
                    level, cell.pos(), MechanicalCrafterBlockEntity.class);
            if (be == null || be.isRemoved()) return false;
        }
        if (outputPos != null && !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return false;
        }
        return true;
    }

    @Override
    protected boolean inputsIdle() {
        if (!structureValid() || layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity be = resolveCellBe(cell);
            if (be == null) return false;
            if (be.craftingItemPresent()) return false;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(be))) {
                return false;
            }
        }
        if (hasOutputDepot && outputPos != null) {
            DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                    level, outputPos, DepotBlockEntity.class);
            if (depotBe == null) return false;
            DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
            if (depot == null || !depot.isEmpty()) return false;
        }
        return true;
    }

    @Override
    protected boolean isPowered() {
        if (!structureValid() || layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity be = resolveCellBe(cell);
            if (!CreateKineticSupport.isPowered(be, false)) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (topologyError != null) {
            return PreparationResult.fatal(
                    "mechanical crafter topology invalid: " + topologyError,
                    MechanicalCrafterTopology.errorComponent(topologyError));
        }
        if (layout == null || recipe == null) {
            return PreparationResult.fatal(
                    "mechanical crafter not initialized",
                    Component.translatable("rsi.create.error.crafter_structure"));
        }
        // Re-verify fresh cell states (covers may have changed) and fit recipe into the grid.
        TopologyResult fresh = MechanicalCrafterTopology.analyzeChain(level, terminal);
        if (!fresh.valid()) {
            return PreparationResult.fatal(
                    "mechanical crafter topology changed: " + fresh.error(),
                    MechanicalCrafterTopology.errorComponent(fresh.error()));
        }
        layout = fresh.layout();
        placementPlan = MechanicalCrafterTopology.fitRecipe(layout, recipe, required).orElse(null);
        if (placementPlan == null) {
            return PreparationResult.fatal(
                    "mechanical crafter grid cannot fit recipe " + recipe.getId(),
                    Component.translatable("rsi.create.error.crafter_layout_mismatch"));
        }

        // Refresh output target before validating in case a Belt was placed after bindMachine.
        detectOutputTarget(level);

        // If terminal points into a Belt (BeltBlockEntity or non-Depot DirectBeltInputBehaviour),
        // fail closed to avoid losing crafted outputs downstream.
        if (hasOutputBelt) {
            return PreparationResult.fatal(
                    "mechanical crafter points to uncontrolled belt",
                    Component.translatable("rsi.create.error.crafter_output_belt"));
        }
        if (!hasOutputDepot && outputPos != null && CreateKineticSupport.isPosLoaded(level, outputPos)) {
            BlockEntity outBe = level.getBlockEntity(outputPos);
            if (outBe instanceof SmartBlockEntity smart
                    && !(outBe instanceof DepotBlockEntity)
                    && smart.getBehaviour(DirectBeltInputBehaviour.TYPE) != null
                    && !hasOutputContainer) {
                return PreparationResult.fatal(
                        "mechanical crafter points to uncontrolled belt",
                        Component.translatable("rsi.create.error.crafter_output_belt"));
            }
        }

        return PreparationResult.ready();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (!structureValid() || layout == null || placementPlan == null || terminal == null) {
            return false;
        }
        placedPerCell.clear();
        containerBaseline.clear();
        collectedOutputs.clear();
        closeWorldCaptureQuietly();
        sawNonIdle = false;
        progressObserved = false;

        if (hasOutputContainer && !hasOutputDepot) {
            snapshotOutputContainerBaseline();
        } else if (!hasOutputContainer) {
            AABB captureRegion = new AABB(terminal.getBlockPos()).inflate(1.75);
            worldCaptureHandle = CraftOutputInterceptor.arm(
                    level.dimension(), captureRegion, ItemStack.EMPTY, false);
            if (worldCaptureHandle == null) {
                return false;
            }
        }

        // Place each non-empty slot directly via crafter.getInventory().insertItem(0, ...)
        // NEVER use getCapability(ITEM_HANDLER) because ConnectedInput redirects across cells.
        for (PlacementSlot slot : placementPlan.slots()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, slot.pos(), MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved() || MechanicalCrafterTopology.isCovered(cellBe)) {
                rollbackIdlePlacedCells();
                closeWorldCaptureQuietly();
                return false;
            }
            ItemStack single = materials.get(slot.ingredientIndex()).copyWithCount(1);
            ItemStack leftover = cellBe.getInventory().insertItem(0, single, false);
            if (!leftover.isEmpty()) {
                rollbackIdlePlacedCells();
                closeWorldCaptureQuietly();
                return false;
            }
            placed(slot.ingredientIndex());
            placedPerCell.put(slot.pos(), single.copy());
            cellBe.setChanged();
            cellBe.sendData();
        }

        // If the array has uncovered empty slots, Create stayed IDLE after inserting the last item.
        // Simulate a redstone pulse via terminal.checkCompletedRecipe(true) to kick off the real animation & countdown.
        if (allCraftersIdle()) {
            terminal.checkCompletedRecipe(true);
        }

        if (allCraftersIdle()) {
            // Crafter refused to start (e.g. disconnected chain or unpowered mid-insert); roll back cleanly.
            rollbackIdlePlacedCells();
            closeWorldCaptureQuietly();
            return false;
        }

        sawNonIdle = true;
        consumed = true;
        CrafterState initial = MechanicalCrafterTopology.readState(terminal);
        lastTerminalPhase = initial.phase();
        lastTerminalCountdown = initial.countDown();
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || layout == null || terminal == null) return false;
        CrafterState termState = MechanicalCrafterTopology.readState(terminal);
        if (!MechanicalCrafterTopology.PHASE_IDLE.equals(termState.phase())) {
            sawNonIdle = true;
            consumed = true;
        }

        if (!termState.phase().equals(lastTerminalPhase)
                || termState.countDown() != lastTerminalCountdown) {
            progressObserved = true;
            lastTerminalPhase = termState.phase();
            lastTerminalCountdown = termState.countDown();
        }

        // While terminal is in INSERTING, drain output container/depot every tick so multi-item
        // results (primary + craftingRemainingItem empty buckets/bottles) never deadlock a 1-slot Depot.
        if (MechanicalCrafterTopology.PHASE_INSERTING.equals(termState.phase())) {
            if (drainOutputTargetIntoCollected()) {
                progressObserved = true;
            }
            return false;
        }

        if (!sawNonIdle) {
            if (!allCraftersIdle()) {
                sawNonIdle = true;
                consumed = true;
            }
            return false;
        }

        if (!allCraftersIdle() || terminal.craftingItemPresent()) {
            return false;
        }

        // All crafters have returned to IDLE -> perform final drain of outputs + remainders.
        drainOutputTargetIntoCollected();
        drainWorldCaptureIntoCollected();
        return true;
    }

    @Override
    protected boolean hasProcessingProgress() {
        boolean progressed = progressObserved;
        progressObserved = false;
        return progressed;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (layout == null || terminal == null) return MachineCycleProgress.UNKNOWN;
        CrafterState termState = MechanicalCrafterTopology.readState(terminal);
        long completed;
        switch (termState.phase()) {
            case MechanicalCrafterTopology.PHASE_CRAFTING -> {
                int remainingCd = Math.max(0, Math.min(2000, termState.countDown()));
                completed = 1000L + (2000L - remainingCd);
            }
            case MechanicalCrafterTopology.PHASE_INSERTING -> completed = 2950L;
            case MechanicalCrafterTopology.PHASE_IDLE -> completed = sawNonIdle ? TOTAL_CYCLE_TICKS : 0L;
            default -> {
                int totalCells = Math.max(1, layout.cells().size());
                int advancedCells = 0;
                for (Cell cell : layout.cells()) {
                    MechanicalCrafterBlockEntity cellBe = resolveCellBe(cell);
                    if (cellBe == null) continue;
                    String p = MechanicalCrafterTopology.readPhase(cellBe);
                    if (MechanicalCrafterTopology.PHASE_WAITING.equals(p)
                            || MechanicalCrafterTopology.PHASE_EXPORTING.equals(p)
                            || MechanicalCrafterTopology.PHASE_CRAFTING.equals(p)) {
                        advancedCells++;
                    }
                }
                completed = Math.min(999L, (advancedCells * 950L) / totalCells);
            }
        }
        return MachineCycleProgress.of(completed, TOTAL_CYCLE_TICKS);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        drainOutputTargetIntoCollected();
        drainWorldCaptureIntoCollected();
        List<ItemStack> out = new ArrayList<>(collectedOutputs.size());
        for (ItemStack stack : collectedOutputs) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        collectedOutputs.clear();
        return out;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        // Only called when !consumed && !isMachineCraftFinished (still IDLE).
        return extractIdlePlacedCells();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (consumed) {
            // Already entered EXPORTING/CRAFTING/INSERTING: never double-refund inputs;
            // salvage any physically produced outputs/remainders and return honestly.
            drainOutputTargetIntoCollected();
            drainWorldCaptureIntoCollected();
            for (ItemStack stack : collectedOutputs) {
                if (stack != null && !stack.isEmpty()) {
                    returnPhysicalItem(player, stack.copy());
                }
            }
            collectedOutputs.clear();
        }
        closeWorldCaptureQuietly();
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        closeWorldCaptureQuietly();
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        closeWorldCaptureQuietly();
        super.clearUnavailableMachineState(player);
    }

    @Override
    protected void onResetSubclassState() {
        closeWorldCaptureQuietly();
        layout = null;
        topologyError = null;
        placementPlan = null;
        terminal = null;
        outputPos = null;
        hasOutputDepot = false;
        hasOutputContainer = false;
        hasOutputBelt = false;
        placedPerCell.clear();
        containerBaseline.clear();
        collectedOutputs.clear();
        sawNonIdle = false;
        lastTerminalPhase = MechanicalCrafterTopology.PHASE_IDLE;
        lastTerminalCountdown = 0;
        progressObserved = false;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (recipe == null || level == null) return OutputContract.none();
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result == null || result.isEmpty()) return OutputContract.none();
        int count = result.getCount();
        List<RecipeOutputSpec> declared = List.of(RecipeOutputSpec.item(
                MaterialKey.of(result),
                count,
                count,
                count,
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                null));
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declared, OutputContract.Source.SLOT);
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
    // Internal helpers
    // -------------------------------------------------------------------------

    @Nullable
    private MechanicalCrafterBlockEntity resolveCellBe(Cell cell) {
        if (level == null || !CreateKineticSupport.isPosLoaded(level, cell.pos())) return null;
        return CreateKineticSupport.loadedBlockEntity(level, cell.pos(), MechanicalCrafterBlockEntity.class);
    }

    private boolean allCraftersIdle() {
        if (layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity cellBe = resolveCellBe(cell);
            if (cellBe == null) return false;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Rolls back items placed into IDLE cells during a failed start. Because Create's
     * {@code MechanicalCrafterBlockEntity.Inventory} calls {@code forbidExtraction()},
     * extraction MUST use {@code setStackInSlot(0, ItemStack.EMPTY)}.
     */
    private void rollbackIdlePlacedCells() {
        if (level == null) return;
        for (Map.Entry<BlockPos, ItemStack> entry : placedPerCell.entrySet()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, entry.getKey(), MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved()) continue;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                continue;
            }
            ItemStack present = cellBe.getInventory().getStackInSlot(0);
            if (!present.isEmpty()) {
                cellBe.getInventory().setStackInSlot(0, ItemStack.EMPTY);
                cellBe.setChanged();
                cellBe.sendData();
                // Restore into remaining so AbstractBatchDelegate refunds cleanly if needed.
                restoreIntoRemaining(present.copy());
            }
        }
        placedPerCell.clear();
    }

    private List<ItemStack> extractIdlePlacedCells() {
        List<ItemStack> recovered = new ArrayList<>();
        if (level == null) return recovered;
        for (BlockPos cellPos : placedPerCell.keySet()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, cellPos, MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved()) continue;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                continue;
            }
            ItemStack present = cellBe.getInventory().getStackInSlot(0);
            if (!present.isEmpty()) {
                recovered.add(present.copy());
                cellBe.getInventory().setStackInSlot(0, ItemStack.EMPTY);
                cellBe.setChanged();
                cellBe.sendData();
            }
        }
        placedPerCell.clear();
        return recovered;
    }

    private void restoreIntoRemaining(ItemStack stack) {
        if (stack.isEmpty()) return;
        for (int i = 0; i < remaining.size(); i++) {
            if (remaining.get(i).isEmpty()) {
                remaining.set(i, stack);
                return;
            }
        }
        remaining.add(stack);
    }

    private void snapshotOutputContainerBaseline() {
        containerBaseline.clear();
        IItemHandler handler = resolveOutputItemHandler();
        if (handler == null) return;
        for (int i = 0; i < handler.getSlots(); i++) {
            ItemStack stack = handler.getStackInSlot(i);
            containerBaseline.put(i, stack.isEmpty() ? ItemStack.EMPTY : stack.copy());
        }
    }

    @Nullable
    private IItemHandler resolveOutputItemHandler() {
        if (level == null || outputPos == null || terminal == null
                || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return null;
        }
        BlockEntity outBe = level.getBlockEntity(outputPos);
        if (outBe == null || outBe.isRemoved()) return null;
        Direction side = terminal.getTargetDirection().getOpposite();
        IItemHandler handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
        if (handler == null) {
            handler = outBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        }
        return handler;
    }

    /**
     * Drains newly arrived primary outputs and {@code craftingRemainingItem} remainders from
     * the terminal Depot or output container into {@link #collectedOutputs}.
     */
    private boolean drainOutputTargetIntoCollected() {
        if (level == null || outputPos == null || !CreateKineticSupport.isPosLoaded(level, outputPos)) {
            return false;
        }
        if (hasOutputDepot) {
            return drainDepotOutputs();
        }
        if (hasOutputContainer) {
            return drainContainerDeltaOutputs();
        }
        return false;
    }

    private boolean drainDepotOutputs() {
        DepotBlockEntity depotBe = CreateKineticSupport.loadedBlockEntity(
                level, outputPos, DepotBlockEntity.class);
        if (depotBe == null || depotBe.isRemoved()) return false;
        boolean drainedAny = false;
        IItemHandler handler = depotBe.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (handler != null) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                ItemStack stack = handler.getStackInSlot(slot);
                if (stack.isEmpty()) continue;
                ItemStack extracted = handler.extractItem(slot, stack.getCount(), false);
                if (!extracted.isEmpty()) {
                    collectedOutputs.add(extracted.copy());
                    drainedAny = true;
                }
            }
        }
        DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
        if (depot != null && !depot.getHeldItemStack().isEmpty()) {
            collectedOutputs.add(depot.getHeldItemStack().copy());
            depot.removeHeldItem();
            drainedAny = true;
        }
        if (drainedAny) {
            depotBe.notifyUpdate();
        }
        return drainedAny;
    }

    private boolean drainContainerDeltaOutputs() {
        IItemHandler handler = resolveOutputItemHandler();
        if (handler == null) return false;
        boolean drainedAny = false;
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            ItemStack current = handler.getStackInSlot(slot);
            ItemStack base = containerBaseline.getOrDefault(slot, ItemStack.EMPTY);
            if (current.isEmpty()) {
                containerBaseline.put(slot, ItemStack.EMPTY);
                continue;
            }
            int delta;
            if (base.isEmpty()) {
                delta = current.getCount();
            } else if (ItemStack.isSameItemSameTags(current, base)) {
                delta = current.getCount() - base.getCount();
            } else {
                // Slot contents changed completely from baseline; extract entire new stack.
                delta = current.getCount();
                containerBaseline.put(slot, ItemStack.EMPTY);
            }
            if (delta > 0) {
                ItemStack extracted = handler.extractItem(slot, delta, false);
                if (!extracted.isEmpty()) {
                    collectedOutputs.add(extracted.copy());
                    drainedAny = true;
                }
            }
        }
        return drainedAny;
    }

    private void drainWorldCaptureIntoCollected() {
        if (worldCaptureHandle == null) return;
        List<ItemStack> captured = worldCaptureHandle.drainAndClose();
        worldCaptureHandle = null;
        for (ItemStack stack : captured) {
            if (stack != null && !stack.isEmpty()) {
                collectedOutputs.add(stack.copy());
            }
        }
    }

    private void closeWorldCaptureQuietly() {
        if (worldCaptureHandle != null) {
            worldCaptureHandle.drainAndClose();
            worldCaptureHandle = null;
        }
    }

    // Package-private test hooks for same-package JUnit tests (avoids cross-package protected field access).
    void initForTest(ServerLevel testLevel, BlockPos testPos, Recipe<?> testRecipe, List<IngredientSpec> testRequired) {
        this.level = testLevel;
        this.pos = testPos;
        this.recipe = testRecipe;
        this.required = List.copyOf(testRequired);
    }

    void addRemainingForTest(ItemStack stack) {
        this.remaining.add(stack);
    }

    List<ItemStack> remainingForTest() {
        return List.copyOf(this.remaining);
    }

    void markStartedForTest() {
        this.started = true;
    }
}
