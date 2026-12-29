package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared {@link AbstractBatchDelegate} base for Create 6.0.8 fluid machines
 * ({@link SpoutBatchDelegate} and {@link ItemDrainBatchDelegate}).
 *
 * <p>Resolves both static {@code RecipeManager} recipes and dynamic on-demand recipes via
 * {@link CraftRecipeResolver} / {@link CreateFluidDynamicRecipeResolver}, enforces strict single
 * RS/BD storage endpoint isolation, verifies fluid storage capacity before committing inputs,
 * manages cross-{@code ModType} auxiliary workstation locks via {@link CreateWorkstationLocks},
 * and routes any post-consumption overflow fluid returns through {@link CraftFluidRecovery} so
 * bare {@link FluidTokenItem}s never leak to the player or world.</p>
 */
abstract class CreateFluidBatchDelegateBase extends AbstractBatchDelegate {
    private static final long DEFAULT_STALL_TIMEOUT_TICKS = 600L;

    protected ServerLevel level;
    protected BlockPos pos;
    protected Recipe<?> recipe;
    protected List<IngredientSpec> required = List.of();
    protected final List<ItemStack> remaining = new ArrayList<>();
    protected boolean started;
    protected boolean consumed;
    @Nullable
    protected UUID ownerPlayerId;

    private final Object lockToken = new Object();
    private final List<BlockPos> lockedAuxPositions = new ArrayList<>();
    private long startTick;
    @Nullable
    private Component failureMessage;

    // -------------------------------------------------------------------------
    // Subclass hooks
    // -------------------------------------------------------------------------

    protected abstract boolean isRecipe(Recipe<?> candidate);

    /**
     * Validates machine block entity and structure, returning {@link PreparationResult#ready()}
     * on success or a specific actionable error (such as replacing an open Belt with a Depot).
     */
    protected abstract PreparationResult bindAndValidateStructure(ServerLevel level, BlockPos target);

    /**
     * Performs server-side recipe verification (via {@link CreateFluidRecipeVerifier}) and caches
     * verified fluid/item expectations before storage capacity checks run.
     */
    protected abstract PreparationResult bindAndVerifyRecipe(ServerLevel level, Recipe<?> found);

    protected abstract boolean structureValid();

    protected abstract boolean inputsIdle();

    protected abstract boolean placeInputs(List<ItemStack> materials);

    protected abstract boolean isProcessingFinished(ServerLevel current, BlockEntity be);

    protected abstract List<ItemStack> collectPhysicalOutputs(ServerPlayer player);

    /** Recovers any still-unconsumed physical items or fluids from the machine on cancel/failure. */
    protected abstract List<ItemStack> recoverPhysicalInputs();

    /** Optional cleanup of already-produced outputs when cancelled after the machine's consumption point. */
    protected void deliverPostConsumptionOutputsOnCancel(@Nullable ServerPlayer player) {}

    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        return List.of();
    }

    protected List<FluidStack> expectedFluidOutputs() {
        return List.of();
    }

    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        var handler = ModRecipeHandlers.claimFor(found).winner();
        return handler == null ? null : handler.getIngredients(found);
    }

    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        return PreparationResult.ready();
    }

    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        return MachineCycleProgress.UNKNOWN;
    }

    protected boolean hasProcessingProgress() {
        return false;
    }

    /**
     * Returns true if physical inputs disappeared externally before completion.
     * Note: subclasses control whether {@code consumed} is set so unconsumed fluid in a Spout
     * tank is still recovered if only the Depot item vanished before tick 5.
     */
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        return false;
    }

    protected long stallTimeoutTicks() {
        return DEFAULT_STALL_TIMEOUT_TICKS;
    }

    protected void onResetSubclassState() {}

    /** Hook for tests to inject an explicit fluid token item without mutating global registries. */
    @Nullable
    protected Item overrideFluidTokenItem() {
        return null;
    }

    protected final ItemStack fluidToToken(@Nullable FluidStack fluid) {
        if (fluid == null || fluid.isEmpty()) return ItemStack.EMPTY;
        Item override = overrideFluidTokenItem();
        return override != null
                ? CreateFluidIngredients.tokenFromFluid(fluid, override)
                : CreateFluidIngredients.tokenFromFluid(fluid);
    }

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
        ownerPlayerId = player.getUUID();
        level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (!CreateKineticSupport.isPosLoaded(level, target)) {
            return PreparationResult.retry("create fluid machine chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        Recipe<?> found = resolveFluidRecipe(level, recipeId);
        if (found == null || CreateExclusionRules.isExcludedRecipe(found) || !isRecipe(found)) {
            return PreparationResult.fatal("create fluid recipe type mismatch or excluded",
                    Component.translatable("rsi.create.error.recipe"));
        }

        PreparationResult structureResult = bindAndValidateStructure(level, target);
        if (structureResult.state() != PreparationState.READY) {
            return structureResult;
        }

        List<BlockPos> auxPositions = auxiliaryLockPositions(level, target);
        for (BlockPos aux : auxPositions) {
            if (!CreateKineticSupport.isPosLoaded(level, aux)) {
                return PreparationResult.retry("create fluid auxiliary chunk unloaded",
                        Component.translatable("rsi.create.error.chunk_unloaded"));
            }
        }

        PreparationResult verifiedResult = bindAndVerifyRecipe(level, found);
        if (verifiedResult.state() != PreparationState.READY) {
            return verifiedResult;
        }

        List<IngredientSpec> specs = resolveRequiredIngredients(found);
        if (specs == null || specs.isEmpty()) {
            return PreparationResult.fatal("create fluid recipe has no valid ingredients",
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
            return PreparationResult.fatal("fluid storage unavailable or full for output",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }
        if (!acquireWorkstationLocks(level.dimension().location(), auxPositions)) {
            return PreparationResult.retry("create fluid auxiliary workstation busy",
                    Component.translatable("rsi.create.error.workstation_busy"));
        }
        if (!inputsIdle()) {
            releaseWorkstationLocks();
            return PreparationResult.retry("create fluid machine inputs occupied",
                    Component.translatable("rsi.create.error.inputs_occupied"));
        }
        PreparationResult extra = validateMachinePreconditions(player);
        if (extra.state() != PreparationState.READY) {
            releaseWorkstationLocks();
            return extra;
        }
        return PreparationResult.ready();
    }

    @Nullable
    protected Recipe<?> resolveFluidRecipe(ServerLevel currentLevel, ResourceLocation recipeId) {
        Recipe<?> direct = currentLevel.getRecipeManager().byKey(recipeId).orElse(null);
        if (direct != null) return direct;
        Recipe<?> fromCatalog = CraftRecipeResolver.resolve(currentLevel, recipeId);
        if (fromCatalog != null) return fromCatalog;
        return CreateFluidDynamicRecipeResolver.resolve(currentLevel, recipeId);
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
            ItemStack token = fluidToToken(fluid);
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
        return storageEndpoint() != null && inputsIdle() && canStoreFluidOutputs(player);
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(required);
    }

    // -------------------------------------------------------------------------
    // Start & ledger accounting
    // -------------------------------------------------------------------------

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (!validateExecutionContext(player)) return false;
        ledger = materialAccess().newLedger();
        ledger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(required.size());
        for (IngredientSpec spec : required) {
            ItemStack material = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), pos, spec.ingredient(), spec.count(), ledger);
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
        for (ItemStack material : materials) {
            remaining.add(material == null ? ItemStack.EMPTY : material.copy());
        }
        if (materials.size() != required.size() || !validateExecutionContext(player)) return false;
        for (int i = 0; i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            IngredientSpec spec = required.get(i);
            if (material == null || material.isEmpty()
                    || material.getCount() != spec.count()
                    || !IngredientMatcher.test(spec.ingredient(), material)) {
                return false;
            }
        }
        if (!placeInputs(materials)) return false;
        started = true;
        startTick = level.getGameTime();
        markCraftStarted();
        forceMachineChunk(level, pos, true);
        return true;
    }

    protected final void placed(int index) {
        if (index >= 0 && index < remaining.size()) {
            remaining.set(index, ItemStack.EMPTY);
        }
    }

    protected final void restoreRemaining(int index, ItemStack stack) {
        if (index >= 0 && index < remaining.size() && stack != null && !stack.isEmpty()) {
            remaining.set(index, stack.copy());
        }
    }

    // -------------------------------------------------------------------------
    // Observation & output handoff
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
            return failObservation("create fluid machine structure changed");
        }
        if (isMachineCraftFinished(current, be)) {
            return doneObservation();
        }
        if (started && detectExternalInputLoss(current, be)) {
            failureMessage = Component.translatable("rsi.create.error.output_removed");
            return failObservation("create fluid machine inputs/outputs disappeared externally");
        }
        observedCycle = sampleCycleProgress(current, be);
        if (hasProcessingProgress()) {
            startTick = current.getGameTime();
        }
        if (current.getGameTime() - startTick > stallTimeoutTicks()) {
            failureMessage = Component.translatable("rsi.create.error.stalled");
            return failObservation("create fluid machine processing stalled");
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

    @Override
    public OperationOutputSource outputSource() {
        return player -> OperationOutputSource.Handoff.physical(takeVerifiedResults(player), outputContract());
    }

    private List<ItemStack> takeVerifiedResults(ServerPlayer player) {
        if (!started || level == null || pos == null
                || !CreateKineticSupport.isPosLoaded(level, pos)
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
    // Safe fluid-aware recovery & idempotent cleanup
    // -------------------------------------------------------------------------

    /**
     * Safely returns a physical output item or fluid token to the unique {@code storageEndpoint()}
     * (used only for already-produced outputs when cancelled after the machine's consumption point).
     * Fluid tokens that cannot fit in storage or when the player is offline are ALWAYS routed
     * through {@link CraftFluidRecovery} so bare {@link FluidTokenItem}s never leak.
     */
    protected final void returnPhysicalOutputSafely(@Nullable ServerPlayer player, @Nonnull ItemStack stack) {
        if (stack.isEmpty()) return;
        CraftStorageEndpoint endpoint = storageEndpoint();
        ItemStack leftover = stack.copy();
        if (endpoint != null) {
            leftover = player != null
                    ? insertIntoStorage(player, leftover, false)
                    : CraftStorageEndpoint.insertInternal(endpoint, leftover, false)
                            .remainder().orElse(ItemStack.EMPTY);
        }
        if (leftover.isEmpty()) return;
        if (FluidTokenItem.isToken(leftover)) {
            if (player != null) {
                CraftFluidRecovery.retainToEndpoint(player, leftover, endpoint);
            } else if (machineServer != null && ownerPlayerId != null) {
                CraftFluidRecovery.retainToEndpoint(machineServer, ownerPlayerId, null, leftover, endpoint);
            }
            return;
        }
        if (player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = collectRemainingInputs();
        boolean finished = structureValid() && isMachineCraftFinished(level, be);
        if (structureValid()) {
            if (consumed || finished) {
                consumed = true;
                deliverPostConsumptionOutputsOnCancel(player);
            } else {
                List<ItemStack> physical = recoverPhysicalInputs();
                if (physical != null) {
                    for (ItemStack stack : physical) {
                        if (stack != null && !stack.isEmpty()) recovered.add(stack.copy());
                    }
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
        failureMessage = null;
        onResetSubclassState();
        super.resetState();
    }

    @Nonnull
    @Override
    public BlockPos getMachinePos() {
        return pos;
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
        remaining.clear();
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
