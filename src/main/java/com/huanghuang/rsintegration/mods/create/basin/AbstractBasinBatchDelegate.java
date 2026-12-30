package com.huanghuang.rsintegration.mods.create.basin;

import com.huanghuang.rsintegration.crafting.CraftFluidRecovery;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.recipe.catalog.VirtualRecipeCatalogs;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import com.simibubi.create.content.processing.basin.BasinRecipe;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import com.simibubi.create.content.processing.recipe.HeatCondition;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Containers;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;
import net.minecraftforge.items.ItemHandlerHelper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Shared real-execution batch delegate for Basin-operated Create 6.0.8 machines
 * (Mechanical Mixer + Basin and Mechanical Press Compacting + Basin).
 *
 * <p>Enforces every {@code create-6.0.8-machine-io-spec.md} §5 safety invariant:</p>
 * <ul>
 *     <li>Resolves both standard {@code RecipeManager} recipes and virtual
 *     {@link CreatePotionMixingCatalog} ({@code PotionMixingRecipes.ALL}) recipes server-side.</li>
 *     <li>Acquires cross-{@code ModType} exclusive lock on {@code basinPos = pos.below(2)} via
 *     {@link CreateWorkstationLocks} so Mixer and Compacting Press never contend on one Basin.</li>
 *     <li>Blocks {@code BasinBlock.FACING != Direction.DOWN} (side spout) and non-empty
 *     {@code spoutputBuffer}/{@code spoutputFluidBuffer} before consuming any materials.</li>
 *     <li>Validates basin cleanliness, {@code FilteringBehaviour}, 9-slot stacked item capacity,
 *     2-variety x 1000 mB fluid tank limits, and Create's native recipe-selection priority
 *     before placing any inputs.</li>
 *     <li>Inserts items strictly via {@link ItemHandlerHelper#insertItemStacked} and fluids via
 *     {@code inputTank.getCapability()}, lets Create run the real processing cycle, collects all
 *     physical outputs/remainders/fluids from {@code outputInventory} and {@code outputTank},
 *     and accurately distinguishes consumed vs unconsumed on cancellation/failure.</li>
 * </ul>
 */
abstract class AbstractBasinBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long EXTERNAL_LOSS_GRACE_TICKS = 2L;

    protected BasinBlockEntity basin;
    protected BlockPos basinPos;

    private final Object basinLockToken = new Object();
    @Nullable
    private BlockPos lockedBasinPos;

    private final List<ItemStack> placedItems = new ArrayList<>();
    private final List<FluidStack> placedFluids = new ArrayList<>();
    private boolean observedRunning;
    private long lastProgressValue = -1L;
    private long placementTick;
    @Nullable
    private UUID ownerPlayerId;
    @Nullable
    private Item testFluidTokenItem;

    void setTestFluidTokenItem(@Nullable Item tokenItem) {
        this.testFluidTokenItem = tokenItem;
    }

    long observedUnpoweredTicks() {
        return unpoweredTicks();
    }

    protected abstract CreateBasinRecipes.OperatorKind operatorKind();

    protected abstract boolean bindOperator(ServerLevel level, BlockEntity root);

    protected abstract boolean isOperatorValid();

    protected abstract boolean isOperatorRunning();

    protected abstract boolean isKineticPowered();

    protected abstract Component kineticUnpoweredMessage();

    protected abstract Component missingBasinMessage();

    // -------------------------------------------------------------------------
    // Concurrency & output contract
    // -------------------------------------------------------------------------

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of(new BlockPos(0, -2, 0)));
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel current, BlockPos machinePos) {
        return List.of(CreateBasinSupport.basinPosOf(machinePos));
    }

    @Override
    protected List<FluidStack> expectedFluidOutputs() {
        return CreateBasinRecipes.expectedFluidOutputs(recipe);
    }

    @Override
    public OutputContract outputContract() {
        if (recipe == null || level == null) return OutputContract.none();
        if (recipe instanceof BasinRecipe basinRecipe) {
            List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(
                    basinRecipe, false);
            return CreateProcessingOutputSemantics.buildOutputContract(
                    recipe.getId(), declared, OutputContract.Source.SLOT, testFluidTokenItem);
        }
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result == null || result.isEmpty()) return OutputContract.none();
        RecipeOutputSpec spec = RecipeOutputSpec.item(
                com.huanghuang.rsintegration.crafting.model.MaterialKey.of(result),
                result.getCount(),
                result.getCount(),
                result.getCount(),
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                null);
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), List.of(spec), OutputContract.Source.SLOT);
    }

    // -------------------------------------------------------------------------
    // Preparation (supports RecipeManager + VirtualRecipeCatalogs / PotionMixing)
    // -------------------------------------------------------------------------

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        releaseBasinLock();
        releaseWorkstationLocks();
        MinecraftServer server = player.getServer() != null ? player.getServer() : player.server;
        level = ServerLevelLookup.resolveLevel(server, dim, player);
        BlockPos expectedBasinPos = CreateBasinSupport.basinPosOf(target);
        BlockPos expectedHeatPos = CreateBasinSupport.heatSourcePosOf(target);
        if (!CreateKineticSupport.arePositionsLoaded(level, target, expectedBasinPos, expectedHeatPos)) {
            return PreparationResult.retry("create basin chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        Recipe<?> found = resolveBasinRecipe(level, recipeId);
        if (found == null
                || CreateExclusionRules.isExcludedRecipe(found)
                || CreateBasinRecipes.isStandaloneBasinBaseRecipe(found)
                || !isRecipe(found)) {
            return PreparationResult.fatal("create basin recipe mismatch or excluded",
                    Component.translatable("rsi.create.error.recipe"));
        }

        pos = target.immutable();
        BlockEntity root = level.getBlockEntity(target);
        if (root == null || root.isRemoved() || !bindMachine(level, root) || !isBasinPresent()) {
            pos = null;
            return PreparationResult.fatal("create basin machine structure invalid",
                    missingBasinMessage());
        }

        if (!CreateBasinSupport.hasDownwardFacing(basin)) {
            return PreparationResult.fatal("create basin has horizontal output spout",
                    Component.translatable("rsi.create.basin.error.side_spout"));
        }
        if (!basin.canContinueProcessing()) {
            return PreparationResult.retry("create basin spoutput buffer blocked",
                    Component.translatable("rsi.create.basin.error.spoutput_blocked"));
        }
        if (!CreateBasinRecipes.validateRecipeFluidBounds(found)) {
            return PreparationResult.fatal("create basin recipe exceeds fluid tank bounds",
                    Component.translatable("rsi.create.basin.error.capacity_exceeded"));
        }

        List<IngredientSpec> specs = resolveRequiredIngredients(found);
        if (specs == null || specs.isEmpty()) {
            return PreparationResult.fatal("create basin recipe has no valid ingredients",
                    Component.translatable("rsi.create.error.recipe"));
        }

        recipe = found;
        required = List.copyOf(specs);
        machineDim = level.dimension().location();
        machineServer = server;
        ownerPlayerId = player.getUUID();

        // Preserve chain-selected endpoint; resolve uniquely only when missing (strict RS vs BD isolation).
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, level.dimension(), target).orElse(null));
        if (storageEndpoint() == null) {
            return PreparationResult.fatal("storage endpoint unavailable",
                    Component.translatable("rsi.create.error.no_storage"));
        }
        if (!canStoreBasinFluidOutputs(player)) {
            return PreparationResult.fatal("fluid storage unavailable for create basin output",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }

        if (!acquireBasinLock(level.dimension().location(), basinPos)) {
            return PreparationResult.retry("create basin locked by another task",
                    Component.translatable("rsi.create.error.workstation_busy"));
        }

        if (!inputsIdle()) {
            releaseBasinLock();
            return PreparationResult.retry("create basin or operator occupied",
                    Component.translatable("rsi.create.basin.error.basin_not_empty"));
        }

        if (!CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), found, level.registryAccess())) {
            releaseBasinLock();
            return PreparationResult.fatal("create basin filter rejects target output",
                    Component.translatable("rsi.create.basin.error.filter_mismatch"));
        }

        if (!isKineticPowered()) {
            releaseBasinLock();
            return PreparationResult.waiting("create basin operator lacks sufficient kinetic power",
                    kineticUnpoweredMessage());
        }
        if (!isHeatSatisfied()) {
            releaseBasinLock();
            return PreparationResult.waiting("create basin heat source insufficient",
                    heatUnpoweredMessage());
        }

        PreparationResult extra = validateMachinePreconditions(player);
        if (extra.state() != PreparationState.READY) {
            releaseBasinLock();
            return extra;
        }
        return PreparationResult.ready();
    }

    @Nullable
    protected Recipe<?> resolveBasinRecipe(ServerLevel current, ResourceLocation recipeId) {
        Recipe<?> found = current.getRecipeManager().byKey(recipeId).orElse(null);
        if (found != null) return found;
        found = VirtualRecipeCatalogs.server().resolve(current, recipeId);
        if (found != null) return found;
        found = CraftRecipeResolver.resolve(current, recipeId);
        if (found != null) return found;
        return CreatePotionMixingCatalog.resolve(current, recipeId);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        return CreateBasinRecipes.ingredientSpecsFor(found, testFluidTokenItem);
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        // When all recipe ingredients have a single unambiguous representative stack,
        // detect native priority conflicts early before deducting materials from storage.
        List<ItemStack> nominalItems = new ArrayList<>();
        List<FluidStack> nominalFluids = new ArrayList<>();
        if (extractUnambiguousNominalInputs(required, nominalItems, nominalFluids)) {
            if (!CreateBasinRecipes.validateBasinItemInputCapacity(nominalItems)
                    || !CreateBasinRecipes.validateBasinFluidInputCapacity(nominalFluids)) {
                return PreparationResult.fatal("create basin input capacity exceeded",
                        Component.translatable("rsi.create.basin.error.capacity_exceeded"));
            }
            CreateBasinRecipes.SelectionOutcome selection = CreateBasinRecipes.evaluateNativeSelection(
                    level, operatorKind(), basin, recipe, nominalItems, nominalFluids);
            if (!selection.isSafe()) {
                return PreparationResult.fatal("create basin native selection conflict",
                        Component.translatable("rsi.create.basin.error.recipe_conflict"));
            }
        }
        return PreparationResult.ready();
    }

    @Override
    protected boolean bindMachine(ServerLevel current, BlockEntity root) {
        if (!bindOperator(current, root)) return false;
        BlockPos expectedBasin = CreateBasinSupport.basinPosOf(root.getBlockPos());
        BasinBlockEntity foundBasin = CreateKineticSupport.loadedBlockEntity(
                current, expectedBasin, BasinBlockEntity.class);
        if (foundBasin == null || foundBasin.isRemoved()) return false;
        basin = foundBasin;
        basinPos = expectedBasin.immutable();
        return true;
    }

    protected boolean isBasinPresent() {
        if (level == null || pos == null || basin == null || basinPos == null) return false;
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, basinPos, CreateBasinSupport.heatSourcePosOf(pos))) {
            return false;
        }
        if (basin.isRemoved() || level.getBlockEntity(basinPos) != basin) return false;
        return isOperatorValid();
    }

    @Override
    protected boolean structureValid() {
        return isBasinPresent() && CreateBasinSupport.hasDownwardFacing(basin);
    }

    @Override
    protected boolean inputsIdle() {
        return !isOperatorRunning()
                && basin != null
                && basin.isEmpty()
                && basin.canContinueProcessing();
    }

    protected boolean isHeatSatisfied() {
        if (level == null || basinPos == null || recipe == null) return false;
        BlazeBurnerBlock.HeatLevel actual = CreateKineticSupport.heatLevelBelow(level, basinPos);
        return CreateBasinRecipes.satisfiesHeat(recipe, actual);
    }

    protected Component heatUnpoweredMessage() {
        HeatCondition requiredHeat = CreateBasinRecipes.requiredHeat(recipe);
        return Component.translatable(requiredHeat == HeatCondition.SUPERHEATED
                ? "rsi.create.basin.wait.superheat"
                : "rsi.create.basin.wait.heat");
    }

    @Override
    protected boolean isPowered() {
        return isKineticPowered() && isHeatSatisfied();
    }

    @Override
    protected Component unpoweredMessage() {
        return !isKineticPowered() ? kineticUnpoweredMessage() : heatUnpoweredMessage();
    }

    @Nullable
    @Override
    public Component validateOutputStorage(@Nonnull ServerPlayer player) {
        return canStoreBasinFluidOutputs(player) ? null
                : Component.translatable("rsi.create.error.fluid_storage");
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (player == null || level == null || pos == null || !structureValid()) return false;
        if (started) return true;
        return storageEndpoint() != null
                && hasBasinLock()
                && inputsIdle()
                && isPowered()
                && CreateBasinSupport.hasDownwardFacing(basin)
                && basin.canContinueProcessing()
                && CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())
                && canStoreBasinFluidOutputs(player);
    }

    protected final boolean canStoreBasinFluidOutputs(@Nullable ServerPlayer player) {
        if (testFluidTokenItem == null) {
            return canStoreFluidOutputs(player);
        }
        List<FluidStack> fluids = expectedFluidOutputs();
        if (fluids == null || fluids.isEmpty()) return true;
        if (player == null || storageEndpoint() == null
                || !MachineWaterSupply.supportsFluidStorage(storageEndpoint())) {
            return false;
        }
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            ItemStack token = FluidTokenItem.token(testFluidTokenItem, fluid);
            if (token.isEmpty()) return false;
            if (storageEndpoint().insert(player, token, true).status() != StorageOperationStatus.SUCCESS) {
                return false;
            }
        }
        return true;
    }

    // -------------------------------------------------------------------------
    // Physical input placement (stacked item insertion + variety-checked fluids)
    // -------------------------------------------------------------------------

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (!structureValid() || !inputsIdle() || !isHeatSatisfied()) return false;
        if (!CreateBasinRecipes.filterAllowsRecipe(basin.getFilter(), recipe, level.registryAccess())) {
            return false;
        }

        List<IndexedItem> itemInputs = new ArrayList<>();
        List<IndexedFluid> fluidInputs = new ArrayList<>();
        List<ItemStack> rawItems = new ArrayList<>();
        List<FluidStack> rawFluids = new ArrayList<>();

        for (int i = 0; i < materials.size(); i++) {
            ItemStack stack = materials.get(i);
            if (stack == null || stack.isEmpty()) continue;
            if (CreateFluidIngredients.isFluidToken(stack)) {
                FluidStack fluid = CreateFluidIngredients.fluidFromToken(stack);
                if (fluid.isEmpty()) return false;
                fluidInputs.add(new IndexedFluid(i, fluid));
                rawFluids.add(fluid);
            } else {
                itemInputs.add(new IndexedItem(i, stack.copy()));
                rawItems.add(stack.copy());
            }
        }

        if (!CreateBasinRecipes.validateBasinItemInputCapacity(rawItems)
                || !CreateBasinRecipes.validateBasinFluidInputCapacity(rawFluids)) {
            return false;
        }

        CreateBasinRecipes.SelectionOutcome selection = CreateBasinRecipes.evaluateNativeSelection(
                level, operatorKind(), basin, recipe, rawItems, rawFluids);
        if (!selection.isSafe()) {
            return false;
        }

        IFluidHandler inputFluidHandler = fluidInputs.isEmpty()
                ? null
                : basin.getTanks().getFirst().getCapability().orElse(null);
        if (!fluidInputs.isEmpty() && inputFluidHandler == null) return false;

        // Simulate all fluid fills before mutating any container.
        if (!fluidInputs.isEmpty()) {
            List<FluidStack> mergedFluids = mergeIdenticalFluids(rawFluids);
            for (FluidStack merged : mergedFluids) {
                int simFilled = inputFluidHandler.fill(merged.copy(), IFluidHandler.FluidAction.SIMULATE);
                if (simFilled != merged.getAmount()) return false;
            }
        }

        placedItems.clear();
        placedFluids.clear();

        IItemHandler inputItemHandler = basin.getInputInventory();
        for (IndexedItem entry : itemInputs) {
            ItemStack toInsert = entry.stack().copy();
            ItemStack leftover = ItemHandlerHelper.insertItemStacked(inputItemHandler, toInsert, false);
            int inserted = entry.stack().getCount() - leftover.getCount();
            if (inserted > 0) {
                placedItems.add(entry.stack().copyWithCount(inserted));
                placedPartial(entry.index(), inserted);
            }
            if (!leftover.isEmpty()) {
                rollbackPartialPlacement(inputItemHandler, inputFluidHandler);
                return false;
            }
        }

        for (IndexedFluid entry : fluidInputs) {
            int filled = inputFluidHandler.fill(entry.fluid().copy(), IFluidHandler.FluidAction.EXECUTE);
            if (filled > 0) {
                FluidStack placedCopy = entry.fluid().copy();
                placedCopy.setAmount(filled);
                placedFluids.add(placedCopy);
                placedPartial(entry.index(), filled);
            }
            if (filled != entry.fluid().getAmount()) {
                rollbackPartialPlacement(inputItemHandler, inputFluidHandler);
                return false;
            }
        }

        observedRunning = false;
        lastProgressValue = -1;
        placementTick = level.getGameTime();
        basin.notifyChangeOfContents();
        basin.sendData();
        return true;
    }

    // -------------------------------------------------------------------------
    // Processing observation & completion detection
    // -------------------------------------------------------------------------

    @Override
    protected boolean hasProcessingProgress() {
        MachineCycleProgress progress = observedCycle;
        if (progress != null && progress.known()) {
            long current = progress.completedTicks();
            if (current != lastProgressValue) {
                lastProgressValue = current;
                return true;
            }
        }
        return false;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || !structureValid()) return false;
        boolean runningNow = isOperatorRunning();
        if (runningNow) {
            observedRunning = true;
            if (basinHasAnyOutput(basin)) {
                consumed = true;
            }
            return false;
        }
        boolean hasOutput = basinHasAnyOutput(basin);
        boolean inputsEmpty = basinInputsEmpty(basin);
        if (hasOutput) {
            consumed = true;
            return true;
        }
        // Legal zero-drop completion for all-probabilistic basin recipes after a real run.
        if (observedRunning && inputsEmpty) {
            consumed = true;
            return true;
        }
        return false;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || consumed || observedRunning || isOperatorRunning()) return false;
        if (current.getGameTime() - placementTick <= EXTERNAL_LOSS_GRACE_TICKS) return false;
        return basinInputsEmpty(basin) && !basinHasAnyOutput(basin);
    }

    // -------------------------------------------------------------------------
    // Output collection & cancellation rollback (strict conservation)
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (basin == null || basin.isRemoved()) return List.of();
        IFluidHandler outputFluid = basin.getTanks().getSecond().getCapability().orElse(null);
        List<ItemStack> collected = collectBasinOutputs(
                basin.getOutputInventory(), outputFluid, testFluidTokenItem);
        basin.notifyChangeOfContents();
        basin.sendData();
        return collected;
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        if (basin == null || basin.isRemoved()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        recovered.addAll(extractPlacedItems(basin.getInputInventory(), placedItems));
        IFluidHandler inputFluid = basin.getTanks().getFirst().getCapability().orElse(null);
        recovered.addAll(drainPlacedFluids(inputFluid, placedFluids, testFluidTokenItem));
        placedItems.clear();
        placedFluids.clear();
        basin.notifyChangeOfContents();
        basin.sendData();
        return recovered;
    }

    private void rollbackPartialPlacement(
            @Nullable IItemHandler inputItemHandler,
            @Nullable IFluidHandler inputFluidHandler) {
        List<ItemStack> pulledItems = extractPlacedItems(inputItemHandler, placedItems);
        List<ItemStack> pulledFluids = drainPlacedFluids(inputFluidHandler, placedFluids, testFluidTokenItem);
        placedItems.clear();
        placedFluids.clear();
        for (ItemStack pulled : pulledItems) {
            if (!pulled.isEmpty()) remaining.add(pulled);
        }
        for (ItemStack pulled : pulledFluids) {
            if (!pulled.isEmpty()) remaining.add(pulled);
        }
        basin.notifyChangeOfContents();
        basin.sendData();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        // If atomic BasinRecipe.apply already produced outputs right before cancellation,
        // salvage the finished outputs safely (with CraftFluidRecovery / offline fallback)
        // and never double-refund inputs.
        if (structureValid() && basinHasAnyOutput(basin)) {
            consumed = true;
            List<ItemStack> finishedOutputs = collectPhysicalOutputs(player);
            for (ItemStack output : finishedOutputs) {
                if (output != null && !output.isEmpty()) {
                    returnPhysicalOutputSafely(player, output);
                }
            }
        }
        super.clearMachineState(be, player);
    }

    /**
     * Safely delivers already-produced physical outputs (items or fluid tokens) when cancelled
     * after atomic consumption: routes fluid tokens via {@link TaskFluidAccess#refundNetwork} +
     * {@link CraftFluidRecovery} so bare tokens never leak, and handles storage overflow and
     * offline players without silently dropping items.
     */
    protected final void returnPhysicalOutputSafely(@Nullable ServerPlayer player, @Nonnull ItemStack stack) {
        if (stack.isEmpty()) return;
        CraftStorageEndpoint endpoint = storageEndpoint();
        ItemStack leftover = stack.copy();
        if (FluidTokenItem.isToken(leftover)) {
            if (endpoint != null && player != null) {
                leftover = TaskFluidAccess.refundNetwork(endpoint, player, leftover)
                        .remainder().orElse(ItemStack.EMPTY);
            }
            if (!leftover.isEmpty()) {
                if (player != null) {
                    CraftFluidRecovery.retainToEndpoint(player, leftover, endpoint);
                } else if (machineServer != null && ownerPlayerId != null) {
                    CraftFluidRecovery.retainToEndpoint(
                            machineServer, ownerPlayerId, null, leftover, endpoint);
                }
            }
            return;
        }
        if (endpoint != null) {
            leftover = player != null
                    ? insertIntoStorage(player, leftover, false)
                    : CraftStorageEndpoint.insertInternal(endpoint, leftover, false)
                            .remainder().orElse(ItemStack.EMPTY);
        }
        if (leftover.isEmpty()) return;
        if (player != null) {
            ItemHandlerHelper.giveItemToPlayer(player, leftover);
        } else if (level != null && basinPos != null) {
            Containers.dropItemStack(
                    level,
                    basinPos.getX() + 0.5D,
                    basinPos.getY() + 0.5D,
                    basinPos.getZ() + 0.5D,
                    leftover);
        }
    }

    @Override
    public void releasePreparationResources() {
        releaseBasinLock();
        super.releasePreparationResources();
    }

    @Override
    protected void onResetSubclassState() {
        releaseBasinLock();
        placedItems.clear();
        placedFluids.clear();
        observedRunning = false;
        lastProgressValue = -1L;
        placementTick = 0L;
    }

    // -------------------------------------------------------------------------
    // Cross-ModType basin lock management
    // -------------------------------------------------------------------------

    protected final boolean acquireBasinLock(ResourceLocation dim, BlockPos targetBasinPos) {
        if (dim == null || targetBasinPos == null) return false;
        if (!CreateWorkstationLocks.tryAcquire(dim, targetBasinPos, basinLockToken)) {
            return false;
        }
        lockedBasinPos = targetBasinPos.immutable();
        return true;
    }

    protected final boolean hasBasinLock() {
        return lockedBasinPos != null && level != null
                && basinLockToken.equals(CreateWorkstationLocks.ownerOf(
                        level.dimension().location(), lockedBasinPos));
    }

    protected final void releaseBasinLock() {
        lockedBasinPos = null;
        CreateWorkstationLocks.releaseAllByOwner(basinLockToken);
    }

    // -------------------------------------------------------------------------
    // Pure / package-private IO helpers (directly unit-testable for conservation)
    // -------------------------------------------------------------------------

    static boolean basinInputsEmpty(@Nullable BasinBlockEntity targetBasin) {
        if (targetBasin == null) return true;
        return targetBasin.getInputInventory().isEmpty()
                && targetBasin.getTanks().getFirst().isEmpty();
    }

    static boolean basinHasAnyOutput(@Nullable BasinBlockEntity targetBasin) {
        if (targetBasin == null) return false;
        return !targetBasin.getOutputInventory().isEmpty()
                || !targetBasin.getTanks().getSecond().isEmpty();
    }

    /**
     * Collects ALL physical items (primary, secondary, and container remainders) from
     * {@code outputInv} and drains ALL physical fluids from {@code outputTank}, wrapping
     * fluids as {@link FluidTokenItem} tokens without fabricating any template output.
     */
    static List<ItemStack> collectBasinOutputs(
            @Nullable IItemHandler outputInv,
            @Nullable IFluidHandler outputTank,
            @Nullable Item testFluidTokenItem) {
        List<ItemStack> collected = new ArrayList<>();
        if (outputInv != null) {
            int slots = outputInv.getSlots();
            for (int slot = 0; slot < slots; slot++) {
                ItemStack inSlot = outputInv.getStackInSlot(slot);
                if (inSlot.isEmpty()) continue;
                ItemStack extracted = outputInv.extractItem(slot, inSlot.getCount(), false);
                if (!extracted.isEmpty()) {
                    collected.add(extracted);
                }
            }
        }
        if (outputTank != null) {
            int tanks = outputTank.getTanks();
            for (int tank = 0; tank < tanks; tank++) {
                FluidStack stored = outputTank.getFluidInTank(tank);
                if (stored.isEmpty()) continue;
                FluidStack drained = outputTank.drain(stored.copy(), IFluidHandler.FluidAction.EXECUTE);
                if (!drained.isEmpty()) {
                    ItemStack token = testFluidTokenItem != null
                            ? CreateFluidIngredients.tokenFromFluid(drained, testFluidTokenItem)
                            : CreateFluidIngredients.tokenFromFluid(drained);
                    if (!token.isEmpty()) {
                        collected.add(token);
                    }
                }
            }
        }
        return collected;
    }

    /**
     * Physically extracts ONLY up to the exact {@code placed} item stacks from {@code inputInv},
     * supporting stacked entries (e.g. 9x identical ingredients stacked in one Basin slot)
     * and never fabricating missing items.
     */
    static List<ItemStack> extractPlacedItems(
            @Nullable IItemHandler inputInv, List<ItemStack> placed) {
        if (inputInv == null || placed == null || placed.isEmpty()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        int slots = inputInv.getSlots();
        for (ItemStack expected : placed) {
            if (expected == null || expected.isEmpty()) continue;
            int needed = expected.getCount();
            for (int slot = 0; slot < slots && needed > 0; slot++) {
                ItemStack present = inputInv.getStackInSlot(slot);
                if (present.isEmpty() || !ItemStack.isSameItemSameTags(present, expected)) continue;
                int take = Math.min(needed, present.getCount());
                ItemStack extracted = inputInv.extractItem(slot, take, false);
                if (!extracted.isEmpty()) {
                    recovered.add(extracted);
                    needed -= extracted.getCount();
                }
            }
        }
        return recovered;
    }

    /**
     * Physically drains ONLY up to the exact {@code placed} fluid stacks from {@code inputTank}
     * and returns them as {@link FluidTokenItem} tokens for endpoint refund / {@code CraftFluidRecovery}.
     */
    static List<ItemStack> drainPlacedFluids(
            @Nullable IFluidHandler inputTank,
            List<FluidStack> placed,
            @Nullable Item testFluidTokenItem) {
        if (inputTank == null || placed == null || placed.isEmpty()) return List.of();
        List<ItemStack> recovered = new ArrayList<>();
        for (FluidStack expected : placed) {
            if (expected == null || expected.isEmpty()) continue;
            FluidStack drained = inputTank.drain(expected.copy(), IFluidHandler.FluidAction.EXECUTE);
            if (!drained.isEmpty()) {
                ItemStack token = testFluidTokenItem != null
                        ? CreateFluidIngredients.tokenFromFluid(drained, testFluidTokenItem)
                        : CreateFluidIngredients.tokenFromFluid(drained);
                if (!token.isEmpty()) {
                    recovered.add(token);
                }
            }
        }
        return recovered;
    }

    private static List<FluidStack> mergeIdenticalFluids(List<FluidStack> fluids) {
        List<FluidStack> merged = new ArrayList<>(fluids.size());
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            boolean combined = false;
            for (FluidStack existing : merged) {
                if (existing.isFluidEqual(fluid)) {
                    existing.grow(fluid.getAmount());
                    combined = true;
                    break;
                }
            }
            if (!combined) merged.add(fluid.copy());
        }
        return merged;
    }

    private static boolean extractUnambiguousNominalInputs(
            List<IngredientSpec> specs, List<ItemStack> outItems, List<FluidStack> outFluids) {
        for (IngredientSpec spec : specs) {
            if (spec == null || spec.isEmpty()) continue;
            ItemStack[] choices = spec.ingredient().getItems();
            if (choices == null || choices.length != 1 || choices[0].isEmpty()) {
                return false;
            }
            ItemStack sample = choices[0].copyWithCount(spec.count());
            if (CreateFluidIngredients.isFluidToken(sample)) {
                FluidStack fluid = CreateFluidIngredients.fluidFromToken(sample);
                if (fluid.isEmpty()) return false;
                outFluids.add(fluid);
            } else {
                outItems.add(sample);
            }
        }
        return true;
    }

    private record IndexedItem(int index, ItemStack stack) {}

    private record IndexedFluid(int index, FluidStack fluid) {}
}
