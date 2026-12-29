package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.belt.transport.TransportedItemStack;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerFakePlayer;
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
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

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
 * <p>Key safety guarantees:</p>
 * <ul>
 *     <li>Requires downward-facing Deployer with a {@link DepotBlockEntity} 2 blocks below
 *         (rejects Belt before taking any materials with a Depot hint), and locks the Depot via
 *         {@code CreateWorkstationLocks}.</li>
 *     <li>Enforces hard pre-feed state checks: {@code Mode == "USE"}, {@code !redstoneLocked},
 *         non-zero non-overstressed speed, empty {@code overflowItems}, and {@code FilteringBehaviour}
 *         acceptance (preventing WAITING-tick kickout deadlocks).</li>
 *     <li>Full held-item lifecycle: reuses installed {@code keepHeldItem} catalysts, safely saves
 *         and restores swapped original held items to hand or storage endpoint, supports
 *         1-durability tool wear with Resonance Disk priority borrowing, and drains main hand /
 *         {@code DeployerFakePlayer} inventory / {@code overflowItems} remainders completely.</li>
 *     <li>Observes the real Deployer state machine ({@code EXPANDING -> RETRACTING(1000) -> WAITING})
 *         and reports real {@code observedCycle} progress.</li>
 * </ul>
 */
public final class DeployerBatchDelegate extends CreateAbstractBatchDelegate {
    private static final List<BlockPos> DEPOT_SUPPORT_OFFSETS = List.of(new BlockPos(0, -2, 0));

    private DeployerBlockEntity deployer;
    private DepotBlockEntity depot;
    private DepotBehaviour depotBehaviour;
    private BlockPos depotPos;
    private CreateDeployerSupport.RecipeInputs recipeInputs;
    private boolean keepHeldItem;
    private boolean durabilityHeld;
    private boolean reusingInstalledCatalyst;
    private boolean needsHeldItem = true;

    private ItemStack initialHeld = ItemStack.EMPTY;
    private ItemStack placedHeldItem = ItemStack.EMPTY;
    private ItemStack replacedHeldItem = ItemStack.EMPTY;
    private final List<ItemStack> reusableTools = new ArrayList<>();
    private boolean toolStockInitialized;
    @Nullable
    private ResonanceStorageView resonanceToolView;
    private int resonanceToolSlot = -1;
    @Nullable
    private CraftStorageEndpoint heldReturnEndpoint;
    @Nullable
    private UUID ownerId;

    private boolean sawExpanding;
    private boolean sawRetracting;
    private boolean sawRetractingSettlement;
    private String lastObservedState = "";
    private int lastObservedTimer = -1;
    private boolean progressedSinceLastTick;
    private boolean redstoneWaiting;
    private boolean basePlacedOnDepot;
    private boolean heldInstalledByUs;

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (!CreateKineticSupport.isPosLoaded(resolvedLevel, target)) {
            return PreparationResult.retry("deployer chunk unloaded",
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        // Pre-validate Deployer + Depot structure so specific errors (e.g. Belt instead of Depot,
        // non-DOWN facing, funnel interference) surface cleanly before CreateAbstractBatchDelegate's generic check.
        CreateDeployerSupport.StructureCheck structure = CreateDeployerSupport.validateStructure(resolvedLevel, target);
        if (!structure.valid()) {
            boolean retryable = "rsi.create.error.chunk_unloaded".equals(structure.errorKey());
            return retryable
                    ? PreparationResult.retry("deployer auxiliary chunk unloaded", structure.errorMessage())
                    : PreparationResult.fatal("deployer structure invalid: " + structure.errorKey(),
                            structure.errorMessage());
        }

        // Surface Deployer-specific hard blockers (PUNCH mode, non-empty overflowItems, redstone lock)
        // with dedicated messages before CreateAbstractBatchDelegate's generic inputsIdle()/isPowered() checks.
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

        // Resolve JEI synthetic *_using_deployer IDs to their real backing recipe in RecipeManager.
        ResourceLocation effectiveRecipeId = recipeId;
        if (resolvedLevel.getRecipeManager().byKey(recipeId).isEmpty()
                && CreateDeployRecipeLookup.isSyntheticDeployingId(recipeId)) {
            ResourceLocation stripped = CreateDeployRecipeLookup.stripUsingDeployerSuffix(recipeId);
            if (stripped != null) {
                effectiveRecipeId = stripped;
            }
        }

        ownerId = player.getUUID();
        PreparationResult baseResult = super.prepare(player, effectiveRecipeId, dim, target);
        if (baseResult.state() != PreparationState.READY) {
            return baseResult;
        }
        heldReturnEndpoint = storageEndpoint();
        return PreparationResult.ready();
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return CreateDeployerSupport.isDeployerExecutableRecipe(candidate);
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        if (!(root instanceof DeployerBlockEntity candidate)) return false;
        CreateDeployerSupport.StructureCheck check =
                CreateDeployerSupport.validateStructure(currentLevel, root.getBlockPos());
        if (!check.valid() || check.deployer() == null || check.depot() == null || check.depotBehaviour() == null) {
            return false;
        }
        this.deployer = check.deployer();
        this.depot = check.depot();
        this.depotBehaviour = check.depotBehaviour();
        this.depotPos = root.getBlockPos().below(2).immutable();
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

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(found);
        if (inputs == null) return null;
        this.recipeInputs = inputs;
        this.keepHeldItem = inputs.keepHeldItem();
        IngredientSpec baseSpec = new IngredientSpec(inputs.base(), 1, DemandRole.CONSUMED);
        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.isEmpty()) return null;
        this.durabilityHeld = heldSpec.role() == DemandRole.DURABILITY;

        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        this.initialHeld = handler != null ? handler.getHeld().copy() : readFakePlayerMainHand();

        if (keepHeldItem && !initialHeld.isEmpty() && inputs.held().test(initialHeld)) {
            this.reusingInstalledCatalyst = true;
            this.needsHeldItem = false;
            return List.of(baseSpec);
        }
        this.reusingInstalledCatalyst = false;
        this.needsHeldItem = true;
        return List.of(baseSpec, heldSpec);
    }

    @Override
    protected boolean inputsIdle() {
        if (deployer == null || depotBehaviour == null) return false;
        if (!depotBehaviour.isEmpty()) return false;
        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
        if (!state.isWaiting()) return false;
        return !CreateDeployerSupport.hasOverflowItems(deployer);
    }

    @Override
    protected boolean isPowered() {
        if (deployer == null) return false;
        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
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
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (deployer == null || recipeInputs == null) {
            return PreparationResult.fatal("deployer not bound",
                    Component.translatable("rsi.create.error.structure"));
        }
        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler == null) {
            return PreparationResult.retry("deployer item handler unavailable",
                    Component.translatable("rsi.create.deploy.error.deployer_not_ready"));
        }

        // Hard pre-feed state checks: USE mode, !redstoneLocked, powered, empty overflowItems, filter compatibility.
        ItemStack concreteHeld = reusingInstalledCatalyst ? initialHeld : null;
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

        // If keepHeldItem needs to install a catalyst, yield to another bound Deployer that already holds one
        // (mirrors EmbersStamperBatchDelegate so omitted planning catalysts route to the pre-equipped Deployer).
        if (keepHeldItem && needsHeldItem
                && recipe instanceof ItemApplicationRecipe app
                && DeployerRecipeHandler.hasMatchingInstalledCatalyst(player, app)) {
            return PreparationResult.retry("another bound deployer already holds the required catalyst");
        }

        // For non-keepHeldItem crafts (consumables & durability tools), refuse if an unrelated item sits in hand.
        if (!keepHeldItem && !initialHeld.isEmpty() && !toolStockInitialized) {
            return PreparationResult.retry("deployer main hand occupied",
                    Component.translatable("rsi.create.deploy.error.deployer_hand_occupied"));
        }
        return PreparationResult.ready();
    }

    @Override
    public void configureMaterialReservation(@Nonnull ExtractionLedger targetLedger, @Nonnull ServerPlayer player) {
        if (durabilityHeld && recipeInputs != null) {
            targetLedger.preferResonanceFor(recipeInputs.held());
        }
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        if (durabilityHeld && recipeInputs != null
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
    // Physical input placement (held item first, then centered base on Depot)
    // -------------------------------------------------------------------------

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (!structureValid() || recipeInputs == null) return false;
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler == null || CreateDeployerSupport.hasOverflowItems(handler)) return false;

        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(deployer);
        if (!state.isUseMode() || !state.isWaiting() || state.redstoneLocked()) return false;
        if (!depotBehaviour.isEmpty()) return false;

        ItemStack baseStack = materials.get(0).copyWithCount(1);
        ItemStack heldToVerify = ItemStack.EMPTY;

        if (reusingInstalledCatalyst) {
            // Check whether our previous op transferred an already-installed catalyst onto us.
            if (!placedHeldItem.isEmpty()) {
                if (!CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) return false;
                heldToVerify = placedHeldItem;
                if (materials.size() > 1) {
                    placed(1); // Logical view copy from shared batch, not a second physical stack.
                }
            } else {
                ItemStack current = handler.getHeld();
                if (current.isEmpty() || !recipeInputs.held().test(current)) return false;
                heldToVerify = current;
            }
            if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldToVerify)) return false;
        } else {
            if (materials.size() < 2) return false;
            ItemStack heldMaterial = materials.get(1);
            if (heldMaterial == null || heldMaterial.isEmpty()) return false;

            if (durabilityHeld) {
                ItemStack activeTool = acquireNextDurabilityTool(heldMaterial);
                if (activeTool.isEmpty() || CreateDeployToolSemantics.remainingDurability(activeTool) <= 0) {
                    return false;
                }
                if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, activeTool)) {
                    putToolBackInFront(activeTool);
                    return false;
                }
                if (!handler.getHeld().isEmpty()) {
                    putToolBackInFront(activeTool);
                    return false;
                }
                handler.set(activeTool.copy());
                placedHeldItem = activeTool.copy();
                heldInstalledByUs = true;
                heldReturnEndpoint = storageEndpoint();
                placed(1);
                heldToVerify = activeTool;
            } else if (keepHeldItem) {
                if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldMaterial)) return false;
                ItemStack current = handler.getHeld();
                if (!CreateDeployerSupport.sameStack(current, initialHeld)) return false;
                replacedHeldItem = current.copy();
                handler.set(heldMaterial.copyWithCount(1));
                placedHeldItem = heldMaterial.copyWithCount(1);
                heldInstalledByUs = true;
                heldReturnEndpoint = storageEndpoint();
                placed(1);
                heldToVerify = placedHeldItem;
            } else {
                // Normal consumable (including container items such as buckets/bottles).
                if (!CreateDeployerSupport.filterAllowsHeldItem(deployer, heldMaterial)) return false;
                if (!handler.getHeld().isEmpty()) return false;
                handler.set(heldMaterial.copyWithCount(1));
                placedHeldItem = heldMaterial.copyWithCount(1);
                heldInstalledByUs = true;
                placed(1);
                heldToVerify = placedHeldItem;
            }
        }

        // Bind Resonance return slot if a durability tool was drawn directly without acceptReusableStock.
        if (durabilityHeld && sharedLedger != null && resonanceToolView == null) {
            bindResonanceTarget(sharedLedger, recipeInputs.held(), List.of(heldToVerify));
        }

        // Place base item directly centered on the Depot (beltPosition = 0.5f) so real Deployer cycle starts next tick.
        depotBehaviour.setCenteredHeldItem(new TransportedItemStack(baseStack));
        depot.notifyUpdate();
        basePlacedOnDepot = true;
        placed(0);

        sawExpanding = false;
        sawRetracting = false;
        sawRetractingSettlement = false;
        lastObservedState = state.state();
        lastObservedTimer = state.timer();
        progressedSinceLastTick = false;
        return true;
    }

    // -------------------------------------------------------------------------
    // Real Deployer cycle observation (EXPANDING -> RETRACTING(1000) -> WAITING)
    // -------------------------------------------------------------------------

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || !(be instanceof DeployerBlockEntity activeDeployer)) return false;
        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(activeDeployer);
        progressedSinceLastTick = !state.state().equals(lastObservedState) || state.timer() != lastObservedTimer;
        lastObservedState = state.state();
        lastObservedTimer = state.timer();

        if (state.isExpanding()) {
            sawExpanding = true;
            return false;
        }
        if (state.isRetracting()) {
            // BeltDeployerCallbacks.whenItemHeld runs when state == RETRACTING && timer == 1000
            // during DepotBlockEntity.tick(). Avoid marking consumed at timer == 1000 in case
            // DeployerBlockEntity ticked before DepotBlockEntity; wait for timer < 1000 (or
            // full return to WAITING on high-RPM ticks) to confirm settlement occurred.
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
        if (!(be instanceof DeployerBlockEntity activeDeployer)) return MachineCycleProgress.UNKNOWN;
        CreateDeployerSupport.DeployerState state = CreateDeployerSupport.readDeployerState(activeDeployer);
        if (state.isExpanding() || state.isRetracting()) {
            return MachineCycleProgress.of(state.completedCycleTicks(), CreateDeployerSupport.TOTAL_CYCLE_TICKS);
        }
        return MachineCycleProgress.UNKNOWN;
    }

    @Override
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        if (!started || consumed || sawRetractingSettlement || depotBehaviour == null) return false;
        // If base item vanished from the Depot before RETRACTING settlement, an external entity/funnel stole it.
        return basePlacedOnDepot && depotBehaviour.isEmpty();
    }

    // -------------------------------------------------------------------------
    // Physical output, container remainder, and overflow collection
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        List<ItemStack> collected = new ArrayList<>();
        collectDepotAllSlots(collected);
        drainDeployerOverflowAndFakePlayerExtras(collected);

        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler != null && heldInstalledByUs) {
            if (durabilityHeld) {
                ItemStack remainingTool = handler.getHeld().copy();
                handler.set(ItemStack.EMPTY);
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
                if (!remainingTool.isEmpty()) {
                    reusableTools.add(0, remainingTool);
                }
                if (hasPlannedDurabilityReturn()) {
                    collected.addAll(reusableTools);
                    reusableTools.clear();
                    toolStockInitialized = false;
                }
            } else if (!keepHeldItem) {
                // Normal consumable: main hand may now hold getCraftingRemainingItem() (e.g. empty bucket / bottle).
                ItemStack remainder = handler.getHeld().copy();
                if (!remainder.isEmpty()) {
                    collected.add(remainder);
                }
                handler.set(ItemStack.EMPTY);
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
            }
            // keepHeldItem stays in hand for transferReusableMaterialsTo / collectReusableMaterials / releaseReusableMaterials.
        }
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

    /**
     * Drains EVERY item in {@code DeployerBlockEntity.overflowItems} (handler slots {@code 0..slots-2})
     * and non-mainhand {@code DeployerFakePlayer} inventory slots so container remainders are never
     * stranded to deadlock the next craft cycle.
     */
    private void drainDeployerOverflowAndFakePlayerExtras(List<ItemStack> target) {
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler != null) {
            // Drain from index 0 while overflow slots exist (slots = 1 + overflowItems.size()).
            int guard = 0;
            while (handler.getSlots() > 1 && guard++ < 128) {
                ItemStack overflow = handler.extractItem(0, 64, false);
                if (overflow.isEmpty()) break;
                target.add(overflow.copy());
            }
        }
        DeployerFakePlayer fakePlayer = deployer == null ? null : deployer.getPlayer();
        if (fakePlayer != null && fakePlayer.getInventory() != null) {
            var inv = fakePlayer.getInventory();
            int selected = inv.selected;
            for (int i = 0; i < inv.items.size(); i++) {
                if (i == selected) continue;
                ItemStack extra = inv.items.get(i);
                if (!extra.isEmpty()) {
                    target.add(extra.copy());
                    inv.items.set(i, ItemStack.EMPTY);
                }
            }
            for (int i = 0; i < inv.offhand.size(); i++) {
                ItemStack extra = inv.offhand.get(i);
                if (!extra.isEmpty()) {
                    target.add(extra.copy());
                    inv.offhand.set(i, ItemStack.EMPTY);
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Reusable catalyst / durability tool lifecycle & original held restoration
    // -------------------------------------------------------------------------

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) {
        return inputSlot == 1 && durabilityHeld;
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
        if (inputSlot != 1 || !durabilityHeld || toolStockInitialized || !reusableTools.isEmpty()) {
            return false;
        }
        for (ItemStack tool : stock) {
            if (tool != null && !tool.isEmpty()) {
                reusableTools.add(tool.copy());
            }
        }
        toolStockInitialized = true;
        heldReturnEndpoint = sourceLedger.storageEndpoint();
        if (recipeInputs != null) {
            bindResonanceTarget(sourceLedger, recipeInputs.held(), stock);
        }
        return true;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        if (durabilityHeld) {
            List<ItemStack> out = new ArrayList<>();
            DeployerItemHandler handler = structureValid() ? CreateDeployerSupport.itemHandler(deployer) : null;
            if (handler != null && heldInstalledByUs && !placedHeldItem.isEmpty()) {
                ItemStack inHand = handler.getHeld().copy();
                handler.set(ItemStack.EMPTY);
                if (!inHand.isEmpty()) out.add(inHand);
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
            }
            for (ItemStack tool : reusableTools) {
                if (!tool.isEmpty()) out.add(tool.copy());
            }
            reusableTools.clear();
            toolStockInitialized = false;
            return List.copyOf(out);
        }

        if (keepHeldItem && heldInstalledByUs && !placedHeldItem.isEmpty()) {
            DeployerItemHandler handler = structureValid() ? CreateDeployerSupport.itemHandler(deployer) : null;
            if (handler == null || !CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) {
                return List.of();
            }
            ItemStack extracted = placedHeldItem.copy();
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
            return List.of(extracted);
        }
        return List.of();
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (durabilityHeld) {
            if (!toolStockInitialized && !heldInstalledByUs) return true;
            if (!(successor instanceof DeployerBatchDelegate next)
                    || !structureValid()
                    || next.deployer != deployer
                    || !next.durabilityHeld
                    || next.toolStockInitialized
                    || !next.reusableTools.isEmpty()) {
                return false;
            }
            next.reusableTools.addAll(reusableTools);
            next.toolStockInitialized = true;
            next.resonanceToolView = resonanceToolView;
            next.resonanceToolSlot = resonanceToolSlot;
            next.heldReturnEndpoint = heldReturnEndpoint;
            reusableTools.clear();
            toolStockInitialized = false;
            resonanceToolView = null;
            resonanceToolSlot = -1;
            heldReturnEndpoint = null;
            return true;
        }

        if (!keepHeldItem || placedHeldItem.isEmpty()) return true;
        if (!(successor instanceof DeployerBatchDelegate next)
                || !structureValid()
                || next.deployer != deployer
                || next.depot != depot
                || !next.keepHeldItem
                || next.needsHeldItem
                || !next.placedHeldItem.isEmpty()) {
            return false;
        }
        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler == null || !CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem)) {
            return false;
        }
        next.placedHeldItem = placedHeldItem;
        next.replacedHeldItem = replacedHeldItem;
        next.heldInstalledByUs = heldInstalledByUs;
        next.required = required;
        next.heldReturnEndpoint = heldReturnEndpoint;
        placedHeldItem = ItemStack.EMPTY;
        replacedHeldItem = ItemStack.EMPTY;
        heldInstalledByUs = false;
        heldReturnEndpoint = null;
        return true;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        CraftStorageEndpoint endpoint = heldReturnEndpoint != null ? heldReturnEndpoint : storageEndpoint();
        if (durabilityHeld) {
            boolean resonanceAvailable = resonanceToolView != null && resonanceToolSlot >= 0;
            for (ItemStack stored : collectReusableMaterials(player)) {
                ItemStack leftover = stored.copy();
                if (resonanceAvailable) {
                    leftover = resonanceToolView.insertView(resonanceToolSlot, leftover, leftover.getCount(), false);
                    resonanceToolView.markDirty(player);
                    resonanceAvailable = false;
                }
                if (!leftover.isEmpty() && endpoint != null) {
                    leftover = CraftStorageEndpoint.insertInternal(endpoint, player, leftover, false)
                            .remainder().orElse(ItemStack.EMPTY);
                }
                if (!leftover.isEmpty()) {
                    PlayerUtils.safeGiveToStorage(player, leftover, endpoint);
                }
            }
            resonanceToolView = null;
            resonanceToolSlot = -1;
            heldReturnEndpoint = null;
            return;
        }

        for (ItemStack catalyst : collectReusableMaterials(player)) {
            ItemStack leftover = endpoint == null ? catalyst
                    : CraftStorageEndpoint.insertInternal(endpoint, player, catalyst, false)
                            .remainder().orElse(ItemStack.EMPTY);
            if (!leftover.isEmpty()) {
                PlayerUtils.safeGiveToStorage(player, leftover, endpoint);
            }
        }
        if (placedHeldItem.isEmpty()) {
            heldReturnEndpoint = null;
        }
    }

    // -------------------------------------------------------------------------
    // Failure recovery & original held-item restoration
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        List<ItemStack> recovered = new ArrayList<>();
        if (basePlacedOnDepot) {
            collectDepotAllSlots(recovered);
            basePlacedOnDepot = false;
        }
        drainDeployerOverflowAndFakePlayerExtras(recovered);

        DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
        if (handler != null && heldInstalledByUs && !placedHeldItem.isEmpty()) {
            ItemStack inHand = handler.getHeld().copy();
            if (!inHand.isEmpty()) {
                recovered.add(inHand);
            }
            handler.set(replacedHeldItem.copy());
            replacedHeldItem = ItemStack.EMPTY;
            placedHeldItem = ItemStack.EMPTY;
            heldInstalledByUs = false;
        }
        for (ItemStack unusedTool : reusableTools) {
            if (!unusedTool.isEmpty()) recovered.add(unusedTool.copy());
        }
        reusableTools.clear();
        toolStockInitialized = false;
        return recovered;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (consumed && structureValid()) {
            // Cancelled AFTER RETRACTING settlement: collect finished outputs + remainders so nothing stalls the Deployer.
            List<ItemStack> finished = new ArrayList<>();
            collectDepotAllSlots(finished);
            drainDeployerOverflowAndFakePlayerExtras(finished);
            DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
            if (handler != null && heldInstalledByUs) {
                ItemStack inHand = handler.getHeld().copy();
                if (!inHand.isEmpty()) finished.add(inHand);
                handler.set(replacedHeldItem.copy());
                replacedHeldItem = ItemStack.EMPTY;
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
            }
            for (ItemStack tool : reusableTools) {
                if (!tool.isEmpty()) finished.add(tool.copy());
            }
            reusableTools.clear();
            toolStockInitialized = false;
            for (ItemStack item : finished) {
                returnPhysicalItem(player, item);
            }
        }
        super.clearMachineState(be, player);
        returnReplacedHeldItemFallback(player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        returnReplacedHeldItemFallback(player);
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        returnReplacedHeldItemFallback(player);
        super.clearUnavailableMachineState(player);
    }

    @Override
    public void releasePreparationResources() {
        if (!replacedHeldItem.isEmpty() && (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos))) {
            returnReplacedHeldItemFallback(null);
        }
        super.releasePreparationResources();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (isTerminalCleanupDone()) return;
        // If this delegate finishes without a successor taking ownership of a swapped catalyst, restore original held item.
        if (keepHeldItem && heldInstalledByUs && !placedHeldItem.isEmpty() && player != null) {
            releaseReusableMaterials(player);
        } else if (!replacedHeldItem.isEmpty()) {
            restoreOrReturnReplacedHeld(player);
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
        keepHeldItem = false;
        durabilityHeld = false;
        reusingInstalledCatalyst = false;
        needsHeldItem = true;
        initialHeld = ItemStack.EMPTY;
        placedHeldItem = ItemStack.EMPTY;
        replacedHeldItem = ItemStack.EMPTY;
        reusableTools.clear();
        toolStockInitialized = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        heldReturnEndpoint = null;
        sawExpanding = false;
        sawRetracting = false;
        sawRetractingSettlement = false;
        lastObservedState = "";
        lastObservedTimer = -1;
        progressedSinceLastTick = false;
        redstoneWaiting = false;
        basePlacedOnDepot = false;
        heldInstalledByUs = false;
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private void restoreOrReturnReplacedHeld(@Nullable ServerPlayer player) {
        if (replacedHeldItem.isEmpty()) return;
        if (structureValid()) {
            DeployerItemHandler handler = CreateDeployerSupport.itemHandler(deployer);
            if (handler != null && (handler.getHeld().isEmpty()
                    || CreateDeployerSupport.sameStack(handler.getHeld(), placedHeldItem))) {
                handler.set(replacedHeldItem.copy());
                replacedHeldItem = ItemStack.EMPTY;
                placedHeldItem = ItemStack.EMPTY;
                heldInstalledByUs = false;
                return;
            }
        }
        returnReplacedHeldItemFallback(player);
    }

    private void returnReplacedHeldItemFallback(@Nullable ServerPlayer player) {
        if (replacedHeldItem.isEmpty()) return;
        if (player == null && machineServer != null && ownerId != null) {
            player = machineServer.getPlayerList().getPlayer(ownerId);
        }
        CraftStorageEndpoint endpoint = heldReturnEndpoint != null ? heldReturnEndpoint : storageEndpoint();
        ItemStack toReturn = replacedHeldItem.copy();
        replacedHeldItem = ItemStack.EMPTY;
        ItemStack leftover = (endpoint != null && player != null)
                ? CraftStorageEndpoint.insertInternal(endpoint, player, toReturn, false)
                        .remainder().orElse(ItemStack.EMPTY)
                : toReturn;
        if (leftover.isEmpty()) return;
        if (player != null) {
            PlayerUtils.safeGiveToStorage(player, leftover, endpoint);
            return;
        }
        ServerLevel dropLevel = level != null && pos != null && CreateKineticSupport.isPosLoaded(level, pos)
                ? level : (machineServer == null ? null : machineServer.overworld());
        if (dropLevel != null) {
            BlockPos dropPos = (dropLevel == level && pos != null) ? pos : dropLevel.getSharedSpawnPos();
            dropLevel.addFreshEntity(new ItemEntity(
                    dropLevel, dropPos.getX() + 0.5, dropPos.getY() + 0.5, dropPos.getZ() + 0.5, leftover));
        }
    }

    private ItemStack acquireNextDurabilityTool(ItemStack fallbackMaterial) {
        if (toolStockInitialized) {
            for (int i = 0; i < reusableTools.size(); i++) {
                ItemStack candidate = reusableTools.get(i);
                if (!candidate.isEmpty() && CreateDeployToolSemantics.remainingDurability(candidate) > 0) {
                    ItemStack one = candidate.split(1);
                    if (candidate.isEmpty()) reusableTools.remove(i);
                    return one;
                }
            }
            return ItemStack.EMPTY;
        }
        toolStockInitialized = true;
        ItemStack copy = fallbackMaterial.copy();
        ItemStack one = copy.split(1);
        if (!copy.isEmpty()) reusableTools.add(copy);
        return one;
    }

    private void putToolBackInFront(ItemStack tool) {
        if (tool != null && !tool.isEmpty()) {
            reusableTools.add(0, tool);
        }
    }

    private void bindResonanceTarget(
            ExtractionLedger sourceLedger, Ingredient ingredient, List<ItemStack> candidates) {
        for (ItemStack tool : candidates) {
            if (tool == null || tool.isEmpty()) continue;
            var target = sourceLedger.resonanceReturnTarget(tool, ingredient);
            if (target != null) {
                resonanceToolView = target.view();
                resonanceToolSlot = target.slot();
                return;
            }
        }
    }

    private ItemStack readFakePlayerMainHand() {
        DeployerFakePlayer fakePlayer = deployer == null ? null : deployer.getPlayer();
        return fakePlayer == null ? ItemStack.EMPTY : fakePlayer.getMainHandItem().copy();
    }
}
