package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Shared {@link AbstractBatchDelegate} base for Create 6.0.8 machines.
 *
 * <p>Guarantees:</p>
 * <ul>
 *     <li>Single unique storage endpoint per craft (strict RS vs BD isolation, never merging inventories).</li>
 *     <li>Zero forced chunk loads (strictly checks {@link CreateKineticSupport#isPosLoaded}).</li>
 *     <li>Cross-{@code ModType} auxiliary workstation locks via {@link CreateWorkstationLocks},
 *     always released on preparation discard, failure recovery, or terminal cleanup.</li>
 *     <li>Fluid output storage pre-check via {@link MachineWaterSupply#supportsFluidStorage}
 *     and simulated insertion before committing any materials.</li>
 *     <li>Stall timer pauses while the machine lacks kinetic power, heat, or is overstressed
 *     ({@code unpoweredTicks}), and reports real cycle progress via {@code observedCycle}.</li>
 *     <li>Strict resource ledger and idempotent cleanup: unplaced {@code remaining} inputs plus
 *     physically recovered machine inputs settle via {@link #settleFailureRecoveredInputs};
 *     no double-refund and no fabricated template outputs.</li>
 * </ul>
 */
public abstract class CreateAbstractBatchDelegate extends AbstractBatchDelegate {
    private static final long DEFAULT_STALL_TIMEOUT_TICKS = 2400L;

    protected ServerLevel level;
    protected BlockPos pos;
    protected Recipe<?> recipe;
    protected List<IngredientSpec> required = List.of();
    protected final List<ItemStack> remaining = new ArrayList<>();
    protected boolean started;
    protected boolean consumed;

    private final Object lockToken = new Object();
    private final List<BlockPos> lockedAuxPositions = new ArrayList<>();
    private long startTick;
    private long unpoweredTicks;
    @Nullable
    private Component failureMessage;

    // -------------------------------------------------------------------------
    // Subclass contract
    // -------------------------------------------------------------------------

    protected abstract boolean isRecipe(Recipe<?> candidate);

    protected abstract boolean bindMachine(ServerLevel level, BlockEntity root);

    protected abstract boolean structureValid();

    protected abstract boolean inputsIdle();

    protected abstract boolean isPowered();

    protected abstract boolean placeInputs(List<ItemStack> materials);

    protected abstract boolean isProcessingFinished(ServerLevel current, BlockEntity be);

    protected abstract List<ItemStack> collectPhysicalOutputs(ServerPlayer player);

    protected abstract List<ItemStack> recoverPhysicalInputs();

    // -------------------------------------------------------------------------
    // Optional hooks for subclasses
    // -------------------------------------------------------------------------

    /** Auxiliary positions (e.g. Basin, Depot, multi-crafter grid) needing cross-ModType locks. */
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        return List.of();
    }

    /** Expected fluid outputs requiring fluid storage capacity verification before craft start. */
    protected List<FluidStack> expectedFluidOutputs() {
        return List.of();
    }

    /** Optional recipe ingredient override; defaults to the winning {@code ModRecipeHandler}. */
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        var handler = ModRecipeHandlers.claimFor(found).winner();
        return handler == null ? null : handler.getIngredients(found);
    }

    /** Additional machine-specific preconditions (tank capacity, filter compatibility, etc.). */
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        return PreparationResult.ready();
    }

    protected Component unpoweredMessage() {
        return Component.translatable("rsi.create.error.no_power");
    }

    protected int requiredMaterialCount(IngredientSpec spec) {
        return spec.count();
    }

    protected boolean hasProcessingProgress() {
        return false;
    }

    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        return MachineCycleProgress.UNKNOWN;
    }

    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        return false;
    }

    protected long stallTimeoutTicks() {
        return DEFAULT_STALL_TIMEOUT_TICKS;
    }

    protected void onResetSubclassState() {}

    // -------------------------------------------------------------------------
    // Preparation & validation
    // -------------------------------------------------------------------------

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        releaseWorkstationLocks();
        level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (!CreateKineticSupport.isPosLoaded(level, target)) {
            return PreparationResult.retry("create machine chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        Recipe<?> found = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null || CreateExclusionRules.isExcludedRecipe(found) || !isRecipe(found)) {
            return PreparationResult.fatal("create recipe type mismatch or excluded",
                    Component.translatable("rsi.create.error.recipe"));
        }

        BlockEntity root = level.getBlockEntity(target);
        if (root == null || root.isRemoved() || !bindMachine(level, root) || !structureValid()) {
            return PreparationResult.fatal("create machine structure invalid",
                    Component.translatable("rsi.create.error.structure"));
        }

        List<BlockPos> auxPositions = auxiliaryLockPositions(level, target);
        for (BlockPos aux : auxPositions) {
            if (!CreateKineticSupport.isPosLoaded(level, aux)) {
                return PreparationResult.retry("create auxiliary chunk unloaded",
                        Component.translatable("rsi.create.error.chunk_unloaded"));
            }
        }

        List<IngredientSpec> specs = resolveRequiredIngredients(found);
        if (specs == null || specs.isEmpty()) {
            return PreparationResult.fatal("create recipe has no valid ingredients",
                    Component.translatable("rsi.create.error.recipe"));
        }

        pos = target.immutable();
        recipe = found;
        required = List.copyOf(specs);
        machineDim = level.dimension().location();
        machineServer = player.server;

        // Preserve chain-selected endpoint; resolve uniquely only when missing (never merge RS + BD).
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, level.dimension(), target).orElse(null));
        if (storageEndpoint() == null) {
            return PreparationResult.fatal("storage endpoint unavailable",
                    Component.translatable("rsi.create.error.no_storage"));
        }
        if (!canStoreFluidOutputs(player)) {
            return PreparationResult.fatal("fluid storage unavailable for create output",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }
        if (!acquireWorkstationLocks(level.dimension().location(), auxPositions)) {
            return PreparationResult.retry("create auxiliary workstation busy",
                    Component.translatable("rsi.create.error.workstation_busy"));
        }

        if (!inputsIdle()) {
            releaseWorkstationLocks();
            return PreparationResult.retry("create machine inputs occupied",
                    Component.translatable("rsi.create.error.inputs_occupied"));
        }
        if (!isPowered()) {
            releaseWorkstationLocks();
            return PreparationResult.waiting("create machine lacks kinetic power or heat",
                    unpoweredMessage());
        }
        PreparationResult extra = validateMachinePreconditions(player);
        if (extra.state() != PreparationState.READY) {
            releaseWorkstationLocks();
            return extra;
        }
        return PreparationResult.ready();
    }

    @Override
    public boolean validateAndInit(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        return prepare(player, recipeId, dim, target).state() == PreparationState.READY;
    }

    protected final boolean canStoreFluidOutputs(@Nullable ServerPlayer player) {
        List<FluidStack> fluids = expectedFluidOutputs();
        if (fluids == null || fluids.isEmpty()) return true;
        if (player == null || storageEndpoint() == null
                || !MachineWaterSupply.supportsFluidStorage(storageEndpoint())) {
            return false;
        }
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            ItemStack token = FluidTokenItem.token(fluid);
            if (token.isEmpty()) return false;
            if (storageEndpoint().insert(player, token, true).status() != StorageOperationStatus.SUCCESS) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    @Override
    public Component validateOutputStorage(@Nonnull ServerPlayer player) {
        return canStoreFluidOutputs(player) ? null
                : Component.translatable("rsi.create.error.fluid_storage");
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (player == null || level == null || pos == null || !structureValid()) return false;
        if (started) return true;
        return storageEndpoint() != null
                && inputsIdle()
                && isPowered()
                && canStoreFluidOutputs(player);
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(required);
    }

    // -------------------------------------------------------------------------
    // Operation start & ledger accounting
    // -------------------------------------------------------------------------

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (!validateExecutionContext(player)) return false;
        ledger = materialAccess().newLedger();
        ledger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(required.size());
        for (IngredientSpec spec : required) {
            ItemStack material = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), pos, spec.ingredient(),
                    requiredMaterialCount(spec), ledger);
            if (material.isEmpty()) {
                ledger.rollback(player);
                return false;
            }
            materials.add(material.copy());
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        return start(player, materials);
    }

    @Override
    public boolean startPreparedOperation(
            @Nonnull ServerPlayer player,
            @Nonnull List<ItemStack> materials,
            @Nonnull ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        return start(player, materials);
    }

    private boolean start(ServerPlayer player, List<ItemStack> materials) {
        if (started) return false;
        remaining.clear();
        // Retain full copies of all committed inputs so any post-commit start failure refunds cleanly.
        for (ItemStack material : materials) {
            remaining.add(material == null ? ItemStack.EMPTY : material.copy());
        }
        if (materials.size() != required.size() || !validateExecutionContext(player)) return false;
        for (int i = 0; i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            IngredientSpec spec = required.get(i);
            if (material == null || material.isEmpty()
                    || material.getCount() != requiredMaterialCount(spec)
                    || !IngredientMatcher.test(spec.ingredient(), material)) {
                return false;
            }
        }
        if (!placeInputs(materials)) return false;
        started = true;
        startTick = level.getGameTime();
        unpoweredTicks = 0L;
        markCraftStarted();
        forceMachineChunk(level, pos, true);
        return true;
    }

    /** Marks input slot {@code index} as physically placed inside the machine. */
    protected final void placed(int index) {
        if (index >= 0 && index < remaining.size()) {
            remaining.set(index, ItemStack.EMPTY);
        }
    }

    /** Marks {@code count} items of input slot {@code index} as physically placed. */
    protected final void placedPartial(int index, int count) {
        if (index < 0 || index >= remaining.size() || count <= 0) return;
        ItemStack stack = remaining.get(index);
        if (stack.isEmpty()) return;
        if (count >= stack.getCount()) {
            remaining.set(index, ItemStack.EMPTY);
        } else {
            stack.shrink(count);
        }
    }

    // -------------------------------------------------------------------------
    // Observation, cycle progress, and stall timer pause
    // -------------------------------------------------------------------------

    @Override
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (!started || !structureValid()) return false;
        boolean done = isProcessingFinished(current, be);
        if (done) consumed = true;
        return done;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(
            @Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (!structureValid()) {
            failureMessage = Component.translatable("rsi.create.error.structure_changed");
            return failObservation("create machine structure changed");
        }
        if (isMachineCraftFinished(current, be)) {
            return doneObservation();
        }
        if (started && detectExternalInputLoss(current, be)) {
            consumed = true;
            failureMessage = Component.translatable("rsi.create.error.output_removed");
            return failObservation("create machine inputs/outputs disappeared externally");
        }
        observedCycle = sampleCycleProgress(current, be);
        if (hasProcessingProgress()) {
            startTick = current.getGameTime();
            unpoweredTicks = 0L;
        }
        if (!isPowered()) {
            unpoweredTicks++;
        }
        if (current.getGameTime() - startTick - unpoweredTicks > stallTimeoutTicks()) {
            failureMessage = Component.translatable("rsi.create.error.stalled");
            return failObservation("create machine processing stalled");
        }
        return workingObservation();
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return failureMessage;
    }

    @Override
    public boolean failureConsumesInputs(@Nonnull CraftObservation observation) {
        return consumed;
    }

    // -------------------------------------------------------------------------
    // Output handoff (never fabricates template outputs)
    // -------------------------------------------------------------------------

    @Override
    public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeVerifiedResults(player), outputContract());
    }

    private List<ItemStack> takeVerifiedResults(ServerPlayer player) {
        if (!started || level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)
                || !structureValid()) {
            return List.of();
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return List.of();
        if (!consumed && !isMachineCraftFinished(level, be)) return List.of();
        List<ItemStack> collected = collectPhysicalOutputs(player);
        return collected == null ? List.of() : collected;
    }

    // -------------------------------------------------------------------------
    // Failure recovery, cleanup & workstation lock lifecycle
    // -------------------------------------------------------------------------

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = collectRemainingInputs();
        if (structureValid() && !consumed && !isMachineCraftFinished(level, be)) {
            List<ItemStack> physical = recoverPhysicalInputs();
            if (physical != null) {
                for (ItemStack stack : physical) {
                    if (stack != null && !stack.isEmpty()) recovered.add(stack.copy());
                }
            }
        }
        settleFailureRecoveredInputs(recovered, player);
        releaseWorkstationLocks();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(collectRemainingInputs(), player);
        releaseWorkstationLocks();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        // Never force-load unloaded chunks or claim unreachable machine contents as recovered.
        settleFailureRecoveredInputs(collectRemainingInputs(), player);
        releaseWorkstationLocks();
        resetState();
    }

    @Override
    public void releasePreparationResources() {
        releaseWorkstationLocks();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        releaseWorkstationLocks();
        resetState();
    }

    @Override
    protected void resetState() {
        releaseWorkstationLocks();
        remaining.clear();
        started = false;
        consumed = false;
        startTick = 0L;
        unpoweredTicks = 0L;
        failureMessage = null;
        onResetSubclassState();
        super.resetState();
    }

    @Nonnull
    @Override
    public BlockPos getMachinePos() {
        return pos;
    }

    protected final long unpoweredTicks() {
        return unpoweredTicks;
    }

    protected final boolean hasActiveLockAt(@Nullable BlockPos auxPos) {
        return auxPos != null && level != null
                && lockToken.equals(CreateWorkstationLocks.ownerOf(level.dimension().location(), auxPos));
    }

    private List<ItemStack> collectRemainingInputs() {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : remaining) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        return out;
    }

    private boolean acquireWorkstationLocks(ResourceLocation dim, List<BlockPos> positions) {
        if (positions == null || positions.isEmpty()) return true;
        if (!CreateWorkstationLocks.tryAcquireAll(dim, positions, lockToken)) {
            return false;
        }
        for (BlockPos aux : positions) {
            if (aux != null) lockedAuxPositions.add(aux.immutable());
        }
        return true;
    }

    protected final void releaseWorkstationLocks() {
        if (!lockedAuxPositions.isEmpty()) {
            lockedAuxPositions.clear();
        }
        CreateWorkstationLocks.releaseAllByOwner(lockToken);
    }
}
