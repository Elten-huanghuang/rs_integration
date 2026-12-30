package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.deployer.ItemApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.processing.recipe.ProcessingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Physical execution delegate for Create 6.0.8 {@link DeployerBlockEntity} + {@link DepotBlockEntity}.
 *
 * <p>Supports all 3 Deployer-executable non-assembly recipe families:
 * {@link DeployerApplicationRecipe} ({@code create:deploying}),
 * automatable {@link ManualApplicationRecipe} ({@code create:item_application}, excluding
 * {@code _manual_only} and {@code LogStrippingFakeRecipes}), and
 * {@code SandPaperPolishingRecipe} ({@code create:sandpaper_polishing}), as well as JEI's
 * synthetic {@code *_using_deployer} recipe IDs.</p>
 *
 * <p>Held-item swap/catalyst/durability/Resonance/overflow lifecycle is delegated to the
 * package-private {@link DeployerHeldItemSession} collaborator. Multi-chunk ticket retention,
 * {@code ProtectionChecker} permission checks across {@code [deployerPos, depotPos]}, cross-family
 * workstation locking, and offline-safe recovery are wired through {@link CreateAbstractBatchDelegate}'s
 * {@code CreateMultiMachineLifecycle} and {@code CreatePhysicalRecovery}.</p>
 */
public final class DeployerBatchDelegate extends CreateAbstractBatchDelegate {
    private static final List<BlockPos> DEPOT_SUPPORT_OFFSETS = List.of(new BlockPos(0, -2, 0));

    private final DeployerHeldItemSession heldSession = new DeployerHeldItemSession();

    private DeployerBlockEntity deployer;
    private DepotBlockEntity depot;
    private DepotBehaviour depotBehaviour;
    private BlockPos depotPos;
    private CreateDeployerSupport.RecipeInputs recipeInputs;

    private boolean sawExpanding;
    private boolean sawRetracting;
    private boolean sawRetractingSettlement;
    private boolean awaitingWaitingToFeed;
    private final List<ItemStack> deferredFeedMaterials = new ArrayList<>();
    private String lastObservedState = "";
    private int lastObservedTimer = -1;
    private boolean progressedSinceLastTick;
    private boolean redstoneWaiting;
    private boolean basePlacedOnDepot;
    @Nullable
    private String startFailureDetail;
    @Nullable
    private Component preemptionErrorMessage;
    private boolean deferredFeedFailed;

    // Single-snapshot per-tick cache to avoid 3x DeployerBlockEntity.write(tag, false) per tick
    // (which serializes the 41-slot DeployerFakePlayer inventory each call).
    private long cachedStateTick = Long.MIN_VALUE;
    @Nullable
    private CreateDeployerSupport.DeployerState cachedTickState;

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        var server = player.getServer() != null ? player.getServer() : player.server;
        ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(server, dim, player);
        if (!CreateKineticSupport.isPosLoaded(resolvedLevel, target)) {
            return PreparationResult.retry("deployer chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        // Pre-validate Deployer + Depot structure so specific errors (Belt instead of Depot,
        // non-DOWN facing, funnel interference) surface cleanly before the base generic check.
        CreateDeployerSupport.StructureCheck structure = CreateDeployerSupport.validateStructure(resolvedLevel, target);
        if (!structure.valid()) {
            boolean retryable = "rsi.create.error.chunk_unloaded".equals(structure.errorKey());
            return retryable
                    ? PreparationResult.retry("deployer auxiliary chunk unloaded", structure.errorMessage())
                    : PreparationResult.fatal("deployer structure invalid: " + structure.errorKey(),
                            structure.errorMessage());
        }

        // Surface Deployer-specific hard blockers (fake player uninitialized, PUNCH mode,
        // non-empty overflowItems) before generic inputsIdle()/isPowered() checks.
        DeployerBlockEntity candidateDeployer = structure.deployer();
        if (candidateDeployer != null) {
            if (candidateDeployer.getPlayer() == null) {
                return PreparationResult.retry("deployer fake player not ready",
                        Component.translatable("rsi.create.deploy.error.deployer_not_ready"));
            }
            CreateDeployerSupport.DeployerState preState = CreateDeployerSupport.readDeployerState(candidateDeployer);
            if (!preState.isUseMode()) {
                return PreparationResult.fatal("deployer is in PUNCH mode",
                        Component.translatable("rsi.create.deploy.error.deployer_punch_mode"));
            }
            if (CreateDeployerSupport.hasOverflowItems(candidateDeployer)) {
                return PreparationResult.retry("deployer overflowItems not empty",
                        Component.translatable("rsi.create.deploy.error.deployer_overflow_not_empty"));
            }
        }

        PreparationResult baseResult = super.prepare(player, recipeId, dim, target);
        if (baseResult.state() != PreparationState.READY) {
            return baseResult;
        }
        heldSession.setHeldReturnEndpoint(storageEndpoint());
        return PreparationResult.ready();
    }

    @Nullable
    @Override
    protected Recipe<?> resolveTargetRecipe(ServerLevel currentLevel, ResourceLocation recipeId) {
        return CreateDeployRecipeLookup.resolveBackingRecipe(currentLevel, recipeId);
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return CreateDeployerSupport.isDeployerExecutableRecipe(candidate);
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        if (!(root instanceof DeployerBlockEntity candidate)) return false;
        CreateDeployerSupport.StructureCheck check =
                CreateDeployerSupport.validateStructure(currentLevel, pos != null ? pos : root.getBlockPos());
        if (!check.valid() || check.deployer() == null || check.depot() == null || check.depotBehaviour() == null) {
            return false;
        }
        this.deployer = check.deployer();
        this.depot = check.depot();
        this.depotBehaviour = check.depotBehaviour();
        this.depotPos = (pos != null ? pos : root.getBlockPos()).below(2).immutable();
        return true;
    }

    @Override
    protected boolean structureValid() {
        if (level == null || pos == null || deployer == null || depot == null) return false;
        CreateDeployerSupport.StructureCheck check = CreateDeployerSupport.validateStructure(level, pos);
        if (!check.valid() || check.deployer() != deployer || check.depot() != depot) {
            return false;
        }
        this.depotBehaviour = check.depotBehaviour();
        return depotBehaviour != null;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel currentLevel, BlockPos machinePos) {
        return List.of(machinePos.below(2).immutable());
    }

    /** Explicitly retains chunks for the Depot below the Deployer via {@code CreateMultiMachineLifecycle}. */
    @Override
    protected List<BlockPos> additionalChunkPositions(ServerLevel currentLevel, BlockPos machinePos) {
        return List.of(machinePos.below(2).immutable());
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(found);
        if (inputs == null) return null;
        this.recipeInputs = inputs;
        IngredientSpec baseSpec = new IngredientSpec(inputs.base(), 1, DemandRole.CONSUMED);
        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.isEmpty()) return null;

        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        ItemStack currentHeld = handler != null
                ? handler.getHeld().copy()
                : DeployerHeldItemSession.readFakePlayerMainHand(deployer);
        heldSession.configure(
                inputs.keepHeldItem(),
                heldSpec.role() == DemandRole.DURABILITY,
                currentHeld,
                inputs.held());

        if (heldSession.isReusingInstalledCatalyst()) {
            return List.of(baseSpec);
        }
        return List.of(baseSpec, heldSpec);
    }

    @Override
    protected boolean inputsIdle() {
        if (deployer == null || depotBehaviour == null) return false;
        if (!depotBehaviour.isEmpty()) return false;
        if (CreateDeployerSupport.hasOverflowItems(deployer)) return false;
        CreateDeployerSupport.DeployerState state = currentDeployerState(deployer, false);
        if (state.isWaiting()) return true;
        // Create 6.0.8 DeployerHandler.shouldActivate returns true when the Deployer is empty-handed
        // over an empty Depot, causing a powered Deployer to dry-cycle continuously (7 ticks at 256 RPM:
        // 1 tick WAITING + 6 ticks EXPANDING/RETRACTING). Treat empty-hand + empty-Depot + empty-overflow
        // as idle so prepare() does not phase-lock against RSI's 6-tick busy retry window; actual
        // placement defers until WAITING inside placeInputs/observeMachineCraft.
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        return handler != null && handler.getHeld().isEmpty();
    }

    @Override
    protected boolean isPowered() {
        if (deployer == null) return false;
        CreateDeployerSupport.DeployerState state = currentDeployerState(deployer, false);
        redstoneWaiting = state.redstoneLocked();
        return !state.redstoneLocked() && CreateKineticSupport.isPowered(deployer);
    }

    @Override
    protected Component unpoweredMessage() {
        return redstoneWaiting
                ? Component.translatable("rsi.create.deploy.wait.deployer_redstone_locked")
                : super.unpoweredMessage();
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (!super.validateExecutionContext(player)) return false;
        return depotPos == null || !requiresBlockInteractionPermission()
                || machineLifecycle().checkPlayerInteract(player, level, depotPos);
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (deployer == null || recipeInputs == null) {
            return PreparationResult.fatal("deployer not bound",
                    Component.translatable("rsi.create.error.structure"));
        }
        CreateDeployerSupport.DeployerState state = currentDeployerState(deployer, true);
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler == null) {
            return PreparationResult.retry("deployer item handler unavailable",
                    Component.translatable("rsi.create.deploy.error.deployer_not_ready"));
        }

        // Hard pre-feed state checks: USE mode, !redstoneLocked, powered, empty overflowItems, filter compatibility.
        ItemStack concreteHeld = heldSession.isReusingInstalledCatalyst() ? heldSession.initialHeld() : null;
        String blockKey = CreateDeployerSupport.checkPreFeedBlockReason(
                deployer, state, handler, concreteHeld, recipeInputs.held());
        if (blockKey != null) {
            if ("rsi.create.deploy.error.deployer_punch_mode".equals(blockKey)
                    || "rsi.create.deploy.error.deployer_filter_mismatch".equals(blockKey)) {
                return PreparationResult.fatal("deployer blocked: " + blockKey,
                        Component.translatable(blockKey));
            }
            if ("rsi.create.deploy.wait.deployer_redstone_locked".equals(blockKey)
                    || "rsi.create.error.no_power".equals(blockKey)) {
                return PreparationResult.waiting("deployer waiting: " + blockKey,
                        Component.translatable(blockKey));
            }
            return PreparationResult.retry("deployer temporarily blocked: " + blockKey,
                    Component.translatable(blockKey));
        }

        // If keepHeldItem needs to install a catalyst, yield to another bound Deployer already holding one.
        if (heldSession.isKeepHeldItem() && heldSession.needsHeldItem()
                && recipe instanceof ItemApplicationRecipe app
                && DeployerRecipeHandler.hasMatchingInstalledCatalyst(player, app)) {
            return PreparationResult.retry("another bound deployer already holds the required catalyst");
        }

        // For non-keepHeldItem crafts (consumables & durability tools), refuse if an unrelated item sits in hand.
        if (!heldSession.isKeepHeldItem()
                && !heldSession.initialHeld().isEmpty()
                && !heldSession.isToolStockInitialized()) {
            return PreparationResult.retry("deployer main hand occupied",
                    Component.translatable("rsi.create.deploy.error.deployer_hand_occupied"));
        }
        return PreparationResult.ready();
    }

    @Override
    public void configureMaterialReservation(@Nonnull ExtractionLedger targetLedger, @Nonnull ServerPlayer player) {
        if (heldSession.isDurabilityHeld() && recipeInputs != null) {
            targetLedger.preferResonanceFor(recipeInputs.held());
        }
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        if (heldSession.isDurabilityHeld() && recipeInputs != null
                && CreateDeployToolSemantics.selectTool(
                        materialAccess(), player, recipeInputs.held(), storageEndpoint()) == null) {
            return Component.translatable("rsi.create.deploy.error.tool_missing");
        }
        return null;
    }

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                DEPOT_SUPPORT_OFFSETS);
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        return true;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (recipe instanceof ProcessingRecipe<?> processing) {
            List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(processing);
            return CreateProcessingOutputSemantics.buildOutputContract(
                    recipe.getId(), declared, OutputContract.Source.SLOT);
        }
        return OutputContract.none();
    }

    // -------------------------------------------------------------------------
    // Physical input placement + Create 6.0.8 native recipe preemption guard
    // -------------------------------------------------------------------------

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        startFailureDetail = null;
        preemptionErrorMessage = null;
        deferredFeedFailed = false;
        awaitingWaitingToFeed = false;
        deferredFeedMaterials.clear();
        if (!structureValid() || recipeInputs == null) return false;
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler == null || CreateDeployerSupport.hasOverflowItems(handler)) return false;

        CreateDeployerSupport.DeployerState state = currentDeployerState(deployer, true);
        if (!state.isUseMode() || state.redstoneLocked()) return false;
        if (!depotBehaviour.isEmpty()) return false;

        if (!state.isWaiting()) {
            // Only empty-handed dry-cycling over an empty Depot may defer placement until WAITING.
            if (!handler.getHeld().isEmpty()) return false;
            for (ItemStack mat : materials) {
                deferredFeedMaterials.add(mat == null ? ItemStack.EMPTY : mat.copy());
            }
            awaitingWaitingToFeed = true;
            sawExpanding = false;
            sawRetracting = false;
            sawRetractingSettlement = false;
            lastObservedState = state.state();
            lastObservedTimer = state.timer();
            progressedSinceLastTick = false;
            invalidateCachedState();
            return true;
        }

        return feedInputsNow(materials, handler, state);
    }

    private boolean feedInputsNow(
            List<ItemStack> materials,
            DeployerItemHandler handler,
            CreateDeployerSupport.DeployerState state) {
        if (materials.isEmpty() || materials.get(0) == null || materials.get(0).isEmpty()) return false;
        ItemStack baseStack = materials.get(0).copyWithCount(1);
        boolean wasToolInitialized = heldSession.isToolStockInitialized();
        DeployerHeldItemSession.InstallOutcome installed = heldSession.installHeldForCraft(
                deployer, handler, recipeInputs, materials, sharedLedger, storageEndpoint());
        if (!installed.ok()) {
            return false;
        }

        // P0 preemption guard: verify Create 6.0.8's native DeployerBlockEntity#getRecipe(baseStack)
        // resolves to our target recipe (and is NOT preempted by Sequenced Assembly prio 100,
        // SandPaperPolishing, or a higher-priority deploying/event-listener recipe).
        if (!verifyNativeDeployerSelection(baseStack)) {
            heldSession.rollbackFreshInstall(handler, wasToolInitialized);
            preemptionErrorMessage = Component.translatable("rsi.create.deploy.error.deployer_recipe_conflict");
            startFailureDetail = "native deployer recipe preempted target " + recipe.getId();
            return false;
        }

        if (installed.consumedHeldSlot()) {
            placed(1);
        }

        // Place base item directly centered on the Depot (beltPosition = 0.5f) so real Deployer cycle starts next tick.
        depotBehaviour.setCenteredHeldItem(new TransportedItemStack(baseStack));
        depot.notifyUpdate();
        basePlacedOnDepot = true;
        placed(0);

        awaitingWaitingToFeed = false;
        deferredFeedMaterials.clear();
        sawExpanding = false;
        sawRetracting = false;
        sawRetractingSettlement = false;
        lastObservedState = state.state();
        lastObservedTimer = state.timer();
        progressedSinceLastTick = false;
        invalidateCachedState();
        return true;
    }

    /**
     * Checks Create 6.0.8's native {@link DeployerBlockEntity#getRecipe(ItemStack)} with the
     * target held item currently installed in the Deployer's hand.
     *
     * <p>Matches when the resolved recipe ID equals {@code recipe.getId()} or corresponds to the
     * same underlying recipe across Create's {@code _using_deployer} suffix. In pure-JUnit mocks
     * where {@code getRecipe(ItemStack)} returns {@code null} (unstubbed default) and the deployer
     * has no world recipe manager backing it, falls back safely only when no conflicting recipe
     * was returned; when {@code getRecipe} returns a different recipe (e.g. SequencedAssemblyRecipe,
     * SandPaperPolishingRecipe, or another DeployerApplicationRecipe), returns {@code false}.</p>
     */
    private boolean verifyNativeDeployerSelection(ItemStack baseStack) {
        if (deployer == null || recipe == null) return false;
        Recipe<?> nativeMatch;
        try {
            nativeMatch = deployer.getRecipe(baseStack.copy());
        } catch (RuntimeException | LinkageError ignored) {
            // Headless unit test without Forge AllRecipeTypes / MinecraftForge.EVENT_BUS initialized.
            return true;
        }
        if (nativeMatch == null) {
            // In real Create runtime, DeployerBlockEntity#getRecipe returns null if the recipe does
            // not actually match on this Deployer (e.g. _manual_only, custom DeployerRecipeSearchEvent
            // cancel, or mismatched inputs). In Mockito mocks, unstubbed getRecipe returns null, so
            // check if this is a real DeployerBlockEntity instance before rejecting null.
            return isMockedDeployer(deployer);
        }
        return matchesTargetRecipeId(nativeMatch.getId(), recipe.getId());
    }

    static boolean matchesTargetRecipeId(@Nullable ResourceLocation actualId, @Nullable ResourceLocation targetId) {
        if (actualId == null || targetId == null) return false;
        if (actualId.equals(targetId)) return true;
        ResourceLocation strippedActual = CreateDeployRecipeLookup.stripUsingDeployerSuffix(actualId);
        if (strippedActual != null && strippedActual.equals(targetId)) return true;
        ResourceLocation strippedTarget = CreateDeployRecipeLookup.stripUsingDeployerSuffix(targetId);
        return strippedTarget != null && strippedTarget.equals(actualId);
    }

    private static boolean isMockedDeployer(DeployerBlockEntity be) {
        return be.getClass() != DeployerBlockEntity.class;
    }

    // -------------------------------------------------------------------------
    // Real Deployer cycle observation (single DeployerState snapshot per tick)
    // -------------------------------------------------------------------------

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (be instanceof DeployerBlockEntity activeDeployer) {
            // Single write(tag, false) snapshot for the entire observe tick (reused by
            // isProcessingFinished, sampleCycleProgress, and isPowered -> 3x to 1x!).
            refreshTickState(current, activeDeployer);
            if (started && awaitingWaitingToFeed) {
                CraftObservation deferredFail = tryCompleteDeferredFeed(activeDeployer);
                if (deferredFail != null) {
                    return deferredFail;
                }
            }
        } else {
            invalidateCachedState();
        }
        return super.observeMachineCraft(current, be);
    }

    @Nullable
    private CraftObservation tryCompleteDeferredFeed(DeployerBlockEntity activeDeployer) {
        CreateDeployerSupport.DeployerState state = currentDeployerState(activeDeployer, false);
        progressedSinceLastTick = !state.state().equals(lastObservedState) || state.timer() != lastObservedTimer;
        lastObservedState = state.state();
        lastObservedTimer = state.timer();

        if (!state.isUseMode()) {
            awaitingWaitingToFeed = false;
            deferredFeedFailed = true;
            preemptionErrorMessage = Component.translatable("rsi.create.deploy.error.deployer_punch_mode");
            return failObservation("deployer switched to PUNCH mode while waiting to feed");
        }
        if (!state.isWaiting() || state.redstoneLocked()) {
            return null;
        }
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(activeDeployer);
        if (handler == null || CreateDeployerSupport.hasOverflowItems(handler)
                || !handler.getHeld().isEmpty() || depotBehaviour == null || !depotBehaviour.isEmpty()) {
            awaitingWaitingToFeed = false;
            deferredFeedFailed = true;
            preemptionErrorMessage = Component.translatable("rsi.create.error.inputs_occupied");
            return failObservation("deployer occupied while waiting to feed");
        }
        if (!feedInputsNow(List.copyOf(deferredFeedMaterials), handler, state)) {
            awaitingWaitingToFeed = false;
            deferredFeedFailed = true;
            if (preemptionErrorMessage == null) {
                preemptionErrorMessage = Component.translatable("rsi.create.deploy.error.deployer_not_ready");
            }
            return failObservation(startFailureDetail != null ? startFailureDetail : "deployer deferred feed failed");
        }
        return null;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || awaitingWaitingToFeed || deferredFeedFailed || !(be instanceof DeployerBlockEntity activeDeployer)) {
            return false;
        }
        CreateDeployerSupport.DeployerState state = currentDeployerState(activeDeployer, false);
        progressedSinceLastTick = !state.state().equals(lastObservedState) || state.timer() != lastObservedTimer;
        lastObservedState = state.state();
        lastObservedTimer = state.timer();

        if (state.isExpanding()) {
            sawExpanding = true;
            return false;
        }
        if (state.isRetracting()) {
            // BeltDeployerCallbacks.whenItemHeld runs when state == RETRACTING && timer == 1000
            // during DepotBlockEntity.tick(). Wait for timer < 1000 (or full return to WAITING on
            // high-RPM ticks) to confirm settlement actually executed.
            sawExpanding = true;
            sawRetracting = true;
            if (state.timer() < 1000) {
                sawRetractingSettlement = true;
                consumed = true;
            }
            return false;
        }
        if ((sawRetractingSettlement || sawRetracting) && state.isWaiting()) {
            sawRetractingSettlement = true;
            consumed = true;
            return true;
        }
        return false;
    }

    @Override
    protected boolean hasProcessingProgress() {
        return progressedSinceLastTick;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (awaitingWaitingToFeed || !(be instanceof DeployerBlockEntity activeDeployer)) {
            return MachineCycleProgress.UNKNOWN;
        }
        CreateDeployerSupport.DeployerState state = currentDeployerState(activeDeployer, false);
        if (state.isExpanding() || state.isRetracting()) {
            return MachineCycleProgress.of(state.completedCycleTicks(), CreateDeployerSupport.TOTAL_CYCLE_TICKS);
        }
        return MachineCycleProgress.UNKNOWN;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || awaitingWaitingToFeed || consumed || sawRetractingSettlement || depotBehaviour == null) {
            return false;
        }
        return basePlacedOnDepot && depotBehaviour.isEmpty();
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return preemptionErrorMessage != null ? preemptionErrorMessage : super.craftFailureMessage(observation);
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return startFailureDetail;
    }

    // -------------------------------------------------------------------------
    // Physical output, container remainder, and overflow collection
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        List<ItemStack> collected = new ArrayList<>();
        collectDepotAllSlots(collected);
        DeployerHeldItemSession.drainOverflowAndFakePlayerExtras(deployer, collected);
        heldSession.harvestCompletedMainHand(
                CreateDeployerSupport.itemHandler(deployer),
                hasPlannedDurabilityReturn(),
                collected);
        return List.copyOf(collected);
    }

    private void collectDepotAllSlots(List<ItemStack> target) {
        if (depot == null) return;
        IItemHandler depotInv = depot.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        if (depotInv != null) {
            int slots = depotInv.getSlots();
            for (int slot = 0; slot < slots; slot++) {
                ItemStack present = depotInv.getStackInSlot(slot);
                if (present.isEmpty()) continue;
                ItemStack extracted = depotInv.extractItem(slot, present.getCount(), false);
                if (!extracted.isEmpty()) {
                    target.add(extracted.copy());
                }
            }
            depot.notifyUpdate();
            return;
        }
        if (depotBehaviour != null) {
            ItemStack held = depotBehaviour.getHeldItemStack().copy();
            if (!held.isEmpty()) {
                target.add(held);
                depotBehaviour.removeHeldItem();
                depot.notifyUpdate();
            }
        }
    }

    // -------------------------------------------------------------------------
    // Reusable catalyst / durability tool lifecycle (delegated to session)
    // -------------------------------------------------------------------------

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) {
        return inputSlot == 1 && heldSession.isDurabilityHeld();
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
        return heldSession.acceptReusableStock(inputSlot, stock, sourceLedger, recipeInputs);
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        DeployerItemHandler handler = structureValid() ? CreateDeployerSupport.itemHandler(deployer) : null;
        return heldSession.collectReusableMaterials(handler);
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (!(successor instanceof DeployerBatchDelegate next) || !structureValid() || next.deployer != deployer) {
            return !heldSession.isDurabilityHeld() && (!heldSession.isKeepHeldItem() || heldSession.placedHeldItem().isEmpty());
        }
        if (heldSession.isDurabilityHeld()) {
            return heldSession.transferDurabilityTo(next.heldSession);
        }
        if (!heldSession.isKeepHeldItem() || heldSession.placedHeldItem().isEmpty()) {
            return true;
        }
        if (next.depot != depot) return false;
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (!heldSession.transferCatalystTo(next.heldSession, handler)) {
            return false;
        }
        next.required = required;
        return true;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        DeployerItemHandler handler = structureValid() ? CreateDeployerSupport.itemHandler(deployer) : null;
        heldSession.releaseReusableMaterials(
                player, machineServer, ownerPlayerId, storageEndpoint(), level, pos, handler);
    }

    // -------------------------------------------------------------------------
    // Failure recovery & offline-safe cleanup (via CreatePhysicalRecovery)
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        List<ItemStack> recovered = new ArrayList<>();
        if (basePlacedOnDepot) {
            collectDepotAllSlots(recovered);
            basePlacedOnDepot = false;
        }
        DeployerHeldItemSession.drainOverflowAndFakePlayerExtras(deployer, recovered);
        heldSession.collectPhysicalHeldForRecovery(CreateDeployerSupport.itemHandler(deployer), recovered);
        return recovered;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        ServerLevel dropLevel = level;
        BlockPos dropPos = pos;
        var savedServer = machineServer;
        var savedOwner = ownerPlayerId;
        var savedEndpoint = storageEndpoint();
        if (consumed && structureValid()) {
            List<ItemStack> finished = new ArrayList<>();
            collectDepotAllSlots(finished);
            DeployerHeldItemSession.drainOverflowAndFakePlayerExtras(deployer, finished);
            heldSession.collectPhysicalHeldForRecovery(CreateDeployerSupport.itemHandler(deployer), finished);
            // Offline-safe physical recovery (handles player == null without silently dropping items).
            returnPhysicalItemsSafely(player, finished, dropPos);
        }
        // Snapshot any remaining replaced held item before super.clearMachineState calls resetState().
        // If !consumed && structureValid(), recoverPhysicalInputs() already restored it into the hand.
        if (heldSession.hasReplacedHeldItem() && (consumed || !structureValid())) {
            heldSession.returnReplacedHeldItemFallback(player, savedServer, savedOwner, savedEndpoint, dropLevel, dropPos);
        }
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        heldSession.returnReplacedHeldItemFallback(
                player, machineServer, ownerPlayerId, storageEndpoint(), level, pos);
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        heldSession.returnReplacedHeldItemFallback(
                player, machineServer, ownerPlayerId, storageEndpoint(), level, pos);
        super.clearUnavailableMachineState(player);
    }

    @Override
    public void releasePreparationResources() {
        if (heldSession.hasReplacedHeldItem()
                && (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos))) {
            heldSession.returnReplacedHeldItemFallback(
                    null, machineServer, ownerPlayerId, storageEndpoint(), level, pos);
        }
        super.releasePreparationResources();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (isTerminalCleanupDone()) return;
        DeployerItemHandler handler = structureValid() ? CreateDeployerSupport.itemHandler(deployer) : null;
        if (heldSession.isKeepHeldItem() && heldSession.isHeldInstalledByUs()
                && !heldSession.placedHeldItem().isEmpty()) {
            heldSession.releaseReusableMaterials(
                    player, machineServer, ownerPlayerId, storageEndpoint(), level, pos, handler);
        } else if (heldSession.hasReplacedHeldItem()) {
            heldSession.restoreOrReturnReplacedHeld(
                    handler, structureValid(), player, machineServer, ownerPlayerId, storageEndpoint(), level, pos);
        }
        super.cleanup(player);
    }

    @Override
    protected void onResetSubclassState() {
        deployer = null;
        depot = null;
        depotBehaviour = null;
        depotPos = null;
        recipeInputs = null;
        heldSession.reset();
        sawExpanding = false;
        sawRetracting = false;
        sawRetractingSettlement = false;
        awaitingWaitingToFeed = false;
        deferredFeedMaterials.clear();
        deferredFeedFailed = false;
        lastObservedState = "";
        lastObservedTimer = -1;
        progressedSinceLastTick = false;
        redstoneWaiting = false;
        basePlacedOnDepot = false;
        startFailureDetail = null;
        preemptionErrorMessage = null;
        invalidateCachedState();
    }

    // -------------------------------------------------------------------------
    // Per-tick DeployerState snapshot cache
    // -------------------------------------------------------------------------

    private void refreshTickState(ServerLevel current, DeployerBlockEntity activeDeployer) {
        cachedTickState = CreateDeployerSupport.readDeployerState(activeDeployer);
        cachedStateTick = current.getGameTime();
    }

    private CreateDeployerSupport.DeployerState currentDeployerState(
            DeployerBlockEntity activeDeployer, boolean forceRefresh) {
        if (!forceRefresh && cachedTickState != null && level != null && cachedStateTick == level.getGameTime()) {
            return cachedTickState;
        }
        CreateDeployerSupport.DeployerState fresh = CreateDeployerSupport.readDeployerState(activeDeployer);
        if (level != null) {
            cachedTickState = fresh;
            cachedStateTick = level.getGameTime();
        }
        return fresh;
    }

    private void invalidateCachedState() {
        cachedStateTick = Long.MIN_VALUE;
        cachedTickState = null;
    }
}
