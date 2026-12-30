package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Execution coordinator for Create {@link ManualApplicationRecipe} ({@code create:item_application}).
 *
 * <p>Routes between two strictly separated, authentic execution paths:</p>
 * <ol>
 *     <li><b>Route 1 — Bound Deployer + Depot automation</b> (automatically preferred when
 *         {@code !CreateExclusionRules.isIgnoredInAutomation(recipe)} and the player has a ready,
 *         permission-checked bound {@code create_deployer}): delegates full physical execution to
 *         {@link DeployerBatchDelegate}.</li>
 *     <li><b>Route 2 — Authentic manual block application</b> (delegated to package-private
 *         {@link ManualItemApplicationExecutor}): enforces real {@code BlockItem} + {@code testBlock},
 *         player game mode &amp; {@code ProtectionChecker} permission, single {@code rollResults},
 *         held-only crafting remainders, and offline-safe recovery via {@code CreatePhysicalRecovery}.</li>
 * </ol>
 *
 * <p>{@code LogStrippingFakeRecipes} ({@code *_via_vanilla_stripping}) are always rejected.</p>
 */
public final class ItemApplicationBatchDelegate extends AbstractBatchDelegate {
    private final ManualItemApplicationExecutor manualExecutor = new ManualItemApplicationExecutor();

    @Nullable
    private DeployerBatchDelegate delegatedDeployer;
    @Nullable
    private ServerLevel level;

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos pos) {
        releaseDelegatedDeployer();
        manualExecutor.reset();
        level = null;

        if (recipeId.getPath().endsWith("_via_vanilla_stripping")) {
            return PreparationResult.fatal("log stripping fake recipe is display-only",
                    Component.translatable("rsi.create.deploy.error.log_stripping_fake_recipe"));
        }

        var server = player.getServer() != null ? player.getServer() : player.server;
        ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(server, dim, player);
        if (resolvedLevel == null) {
            return PreparationResult.fatal("dimension unavailable",
                    Component.translatable("rsi.generic.error.dim_not_found"));
        }

        Recipe<?> found = resolvedLevel.getRecipeManager().byKey(recipeId).orElse(null);
        if (found == null) {
            return PreparationResult.fatal("recipe not found",
                    Component.translatable("rsi.generic.error.recipe_not_found", recipeId.toString()));
        }
        if (CreateExclusionRules.isLogStrippingFakeRecipe(found)) {
            return PreparationResult.fatal("log stripping fake recipe is display-only",
                    Component.translatable("rsi.create.deploy.error.log_stripping_fake_recipe"));
        }
        if (!ManualApplicationRecipeHandler.isRealManualApplicationRecipe(found)) {
            return PreparationResult.fatal("not a real manual application recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        ManualApplicationRecipe manual = (ManualApplicationRecipe) found;
        CreateDeployerSupport.RecipeInputs inputs = CreateDeployerSupport.extractRecipeInputs(manual);
        if (inputs == null) {
            return PreparationResult.fatal("manual application recipe has invalid inputs",
                    Component.translatable("rsi.create.error.recipe"));
        }

        // Preserve chain-selected endpoint; resolve uniquely if missing.
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, resolvedLevel.dimension(), player.blockPosition()).orElse(null));

        // Route 1: Prefer a ready bound Deployer + Depot when automation is allowed by Create.
        if (ManualApplicationRecipeHandler.allowsDeployerAutomation(manual)) {
            DeployerBatchDelegate readyDeployer = tryBindReadyDeployer(player, recipeId);
            if (readyDeployer != null) {
                this.delegatedDeployer = readyDeployer;
                this.level = resolvedLevel;
                if (readyDeployer.getMachineDim() != null) {
                    setMachineDim(readyDeployer.getMachineDim());
                }
                setMachineServer(server);
                return PreparationResult.ready();
            }
        }

        // Route 2: Authentic manual application (strict game mode + ProtectionChecker check).
        if (!ManualItemApplicationExecutor.hasManualPermission(player, resolvedLevel)) {
            return PreparationResult.fatal("player mode or protection denies manual item application",
                    Component.translatable("rsi.create.deploy.error.manual_permission_denied"));
        }
        if (storageEndpoint() == null) {
            return PreparationResult.fatal("storage endpoint unavailable",
                    Component.translatable("rsi.create.error.no_storage"));
        }

        IngredientSpec baseSpec = new IngredientSpec(inputs.base(), 1, DemandRole.CONSUMED);
        IngredientSpec heldSpec = CreateDeployToolSemantics.heldItemSpec(inputs.held(), inputs.keepHeldItem());
        if (heldSpec.isEmpty()) {
            return PreparationResult.fatal("manual application held ingredient invalid",
                    Component.translatable("rsi.create.error.recipe"));
        }

        this.level = resolvedLevel;
        manualExecutor.configure(player, resolvedLevel, manual, inputs, baseSpec, heldSpec, storageEndpoint());
        setMachineDim(resolvedLevel.dimension().location());
        setMachineServer(server);
        return PreparationResult.ready();
    }

    @Override
    public boolean validateAndInit(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    /** Returns true when this delegate is routing execution through a physical bound Deployer+Depot. */
    public boolean isUsingBoundDeployer() {
        return delegatedDeployer != null;
    }

    /** Public static verification helper delegating to {@link ManualItemApplicationExecutor}. */
    public static boolean verifyManualRecipeMatches(
            ManualApplicationRecipe recipe, ServerLevel level, ItemStack base, ItemStack held) {
        return ManualItemApplicationExecutor.verifyManualRecipeMatches(recipe, level, base, held);
    }

    @Nullable
    private DeployerBatchDelegate tryBindReadyDeployer(ServerPlayer player, ResourceLocation recipeId) {
        var server = player.getServer() != null ? player.getServer() : player.server;
        if (server == null) return null;
        ModType deployerType = ModType.byId(CreateModIds.ID_DEPLOYER);
        List<AltarBindingRegistry.BoundMachine> candidates =
                AltarBindingRegistry.getBoundMachinesForRecipe(player, deployerType, recipeId);
        for (AltarBindingRegistry.BoundMachine bound : candidates) {
            DeployerBatchDelegate delegate = new DeployerBatchDelegate();
            delegate.setMaterialAccess(materialAccess());
            if (storageEndpoint() != null) delegate.setStorageEndpoint(storageEndpoint());
            if (targetOutput != null) delegate.setTargetOutput(targetOutput, plannedOutput);
            PreparationResult prep = delegate.prepare(player, recipeId, bound.dim(), bound.pos());
            if (prep.state() == PreparationState.READY) {
                return delegate;
            }
            delegate.releasePreparationResources();
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Batch sizing & material plan
    // -------------------------------------------------------------------------

    @Override
    public void prepareGraphBatch(int executions) {
        if (delegatedDeployer != null) {
            delegatedDeployer.prepareGraphBatch(executions);
            return;
        }
        manualExecutor.setPreparedExecutions(executions);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.prepareFlatBatch(remainingOperations);
        }
        if (remainingOperations <= 0) {
            manualExecutor.setZeroExecutions();
            return 0;
        }
        int cap = manualExecutor.isDurabilityHeld()
                ? Math.min(ManualItemApplicationExecutor.MAX_MANUAL_BATCH,
                        manualExecutor.selectedToolCapacity(materialAccess(), storageEndpoint()))
                : ManualItemApplicationExecutor.MAX_MANUAL_BATCH;
        int batch = Math.min(Math.max(1, cap), remainingOperations);
        manualExecutor.setPreparedExecutions(batch);
        return batch;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.flatBatchOperationLimit(configuredLimit);
        }
        return Math.max(Math.max(1, configuredLimit), ManualItemApplicationExecutor.MAX_MANUAL_BATCH);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return delegatedDeployer == null || delegatedDeployer.expandsFlatBatchOperationLimit();
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.preferredParallelBatchSize(totalOperations, workerCount);
        }
        int cap = manualExecutor.isDurabilityHeld()
                ? Math.min(ManualItemApplicationExecutor.MAX_MANUAL_BATCH,
                        manualExecutor.selectedToolCapacity(materialAccess(), storageEndpoint()))
                : ManualItemApplicationExecutor.MAX_MANUAL_BATCH;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, Math.max(1, cap));
    }

    @Override
    public boolean supportsReusableBatchAggregation() {
        return delegatedDeployer == null
                && (manualExecutor.isDurabilityHeld() || manualExecutor.isKeepHeldItem());
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return delegatedDeployer != null
                ? delegatedDeployer.materialPlan()
                : MaterialPlan.graphSlots(manualExecutor.requiredSpecs());
    }

    @Override
    public void configureMaterialReservation(@Nonnull ExtractionLedger targetLedger, @Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            delegatedDeployer.configureMaterialReservation(targetLedger, player);
            return;
        }
        if (manualExecutor.isDurabilityHeld() && manualExecutor.recipeInputs() != null) {
            targetLedger.preferResonanceFor(manualExecutor.recipeInputs().held());
        }
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.materialReservationFailureMessage(player);
        }
        if (manualExecutor.isDurabilityHeld() && manualExecutor.recipeInputs() != null
                && CreateDeployToolSemantics.selectTool(
                        materialAccess(), player, manualExecutor.recipeInputs().held(), storageEndpoint()) == null) {
            return Component.translatable("rsi.create.deploy.error.tool_missing");
        }
        return null;
    }

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return delegatedDeployer != null
                ? delegatedDeployer.concurrencyCapabilities()
                : BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        return true;
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.validateExecutionContext(player);
        }
        return ManualItemApplicationExecutor.hasManualPermission(player, level)
                && manualExecutor.recipe() != null
                && storageEndpoint() != null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (delegatedDeployer != null) return delegatedDeployer.outputContract();
        ManualApplicationRecipe recipe = manualExecutor.recipe();
        if (recipe == null) return OutputContract.none();
        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(recipe, false);
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declared, OutputContract.Source.SLOT);
    }

    // -------------------------------------------------------------------------
    // Execution start, observation & output handoff
    // -------------------------------------------------------------------------

    @Override
    protected boolean startOperationImpl(@Nonnull OperationStartContext context) {
        if (delegatedDeployer != null) {
            delegatedDeployer.setPlannedDurabilityReturn(hasPlannedDurabilityReturn());
            boolean ok = delegatedDeployer.start(context);
            if (ok) markCraftStarted();
            return ok;
        }
        return super.startOperationImpl(context);
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            boolean ok = delegatedDeployer.startSingleOperation(player);
            if (ok) markCraftStarted();
            return ok;
        }
        List<IngredientSpec> specs = manualExecutor.requiredSpecs();
        if (specs.size() != 2 || level == null) return false;
        List<ItemStack> materials = new ArrayList<>(2);
        try (ExtractionLedger local = materialAccess().newLedger()) {
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, level.dimension(), player.blockPosition()).orElse(null));
            if (storageEndpoint() == null) return false;
            local.setStorageEndpoint(storageEndpoint());
            configureMaterialReservation(local, player);
            int executions = Math.max(1, manualExecutor.preparedExecutions());
            int heldNeed = (manualExecutor.isKeepHeldItem() || manualExecutor.isDurabilityHeld()) ? 1 : executions;
            ItemStack base = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    specs.get(0).ingredient(), executions, local);
            if (base.isEmpty()) return false;
            ItemStack held = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    specs.get(1).ingredient(), heldNeed, local);
            if (held.isEmpty()) return false;
            materials.add(base.copyWithCount(executions));
            materials.add(held.copyWithCount(heldNeed));
            if (!local.commitToEndpoint(storageEndpoint(), player)) return false;
            usingSharedLedger = false;
            if (!startPreparedOperation(player, materials, local)) {
                for (ItemStack stack : materials) {
                    if (!stack.isEmpty()) insertIntoStorage(player, stack, false);
                }
                return false;
            }
            return true;
        }
    }

    @Override
    public boolean startPreparedOperation(
            @Nonnull ServerPlayer player,
            @Nonnull List<ItemStack> materials,
            @Nonnull ExtractionLedger sharedLedger) {
        if (delegatedDeployer != null) {
            boolean ok = delegatedDeployer.startPreparedOperation(player, materials, sharedLedger);
            if (ok) markCraftStarted();
            return ok;
        }
        useSharedLedger(sharedLedger);
        return manualExecutor.executeBatch(player, materials, sharedLedger);
    }

    @Override
    protected boolean isMachineCraftFinished(@Nullable ServerLevel current, @Nullable BlockEntity be) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.observe(current != null ? current : level).phase() == CraftPhase.DONE;
        }
        return manualExecutor.isCraftDone();
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (delegatedDeployer != null) {
            CraftObservation obs = delegatedDeployer.observe(current);
            observedCycle = delegatedDeployer.monitorCycleProgress();
            return obs;
        }
        return manualExecutor.isCraftDone() ? doneObservation() : workingObservation();
    }

    @Override
    public MachineCycleProgress monitorCycleProgress() {
        return delegatedDeployer != null
                ? delegatedDeployer.monitorCycleProgress()
                : super.monitorCycleProgress();
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return delegatedDeployer != null
                ? delegatedDeployer.craftFailureMessage(observation)
                : super.craftFailureMessage(observation);
    }

    @Override
    public boolean failureConsumesInputs(@Nonnull CraftObservation observation) {
        return delegatedDeployer != null && delegatedDeployer.failureConsumesInputs(observation);
    }

    @Override
    public OperationOutputSource outputSource() {
        if (delegatedDeployer != null) {
            return delegatedDeployer.outputSource();
        }
        return p -> CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                manualExecutor.takeResults(hasPlannedDurabilityReturn()),
                outputContract(),
                Math.max(1L, manualExecutor.preparedExecutions()));
    }

    // -------------------------------------------------------------------------
    // Reusable materials & recovery (conservative offline-safe return)
    // -------------------------------------------------------------------------

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) {
        return delegatedDeployer != null
                ? delegatedDeployer.supportsMixedReusableStock(inputSlot)
                : inputSlot == 1 && manualExecutor.isDurabilityHeld();
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
        return delegatedDeployer != null
                ? delegatedDeployer.acceptReusableStock(inputSlot, stock, sourceLedger)
                : manualExecutor.acceptReusableStock(inputSlot, stock, sourceLedger);
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        return delegatedDeployer != null
                ? delegatedDeployer.collectReusableMaterials(player)
                : manualExecutor.collectReusableMaterials();
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (delegatedDeployer != null) {
            return successor instanceof ItemApplicationBatchDelegate next
                    && next.delegatedDeployer != null
                    && delegatedDeployer.transferReusableMaterialsTo(next.delegatedDeployer);
        }
        return successor instanceof ItemApplicationBatchDelegate next
                && next.delegatedDeployer == null
                && manualExecutor.transferReusableMaterialsTo(next.manualExecutor);
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            delegatedDeployer.releaseReusableMaterials(player);
            return;
        }
        manualExecutor.releaseReusableMaterials(player, storageEndpoint());
    }

    @Override
    @Nullable
    public BlockPos getMachinePos() {
        return delegatedDeployer != null ? delegatedDeployer.getMachinePos() : null;
    }

    @Override
    protected boolean isFailureRefundSafe() {
        return delegatedDeployer == null;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (delegatedDeployer != null) {
            delegatedDeployer.recover(player, "item_application_delegated_recovery");
            List<ItemStack> recovered = delegatedDeployer.failureRecoveredInputs();
            if (recovered != null) recordFailureRecoveredInputs(recovered);
            delegatedDeployer = null;
        }
        manualExecutor.recoverUnclaimedAndReset(player, storageEndpoint());
        level = null;
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        clearMachineState(null, player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        clearMachineState(null, player);
    }

    @Override
    protected void clearVirtualState(@Nullable ServerPlayer player) {
        manualExecutor.recoverUnclaimedAndReset(player, storageEndpoint());
        level = null;
        resetState();
    }

    @Override
    public void releasePreparationResources() {
        releaseDelegatedDeployer();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        if (delegatedDeployer != null) {
            delegatedDeployer.cleanup(player);
            delegatedDeployer = null;
        }
        manualExecutor.recoverUnclaimedAndReset(player, storageEndpoint());
        level = null;
        resetState();
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return delegatedDeployer != null
                ? delegatedDeployer.lastStartFailureDetail()
                : manualExecutor.lastStartFailureDetail();
    }

    private void releaseDelegatedDeployer() {
        if (delegatedDeployer != null) {
            delegatedDeployer.releasePreparationResources();
            delegatedDeployer = null;
        }
    }
}
