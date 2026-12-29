package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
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
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Execution delegate for Create {@link ManualApplicationRecipe} ({@code create:item_application}).
 *
 * <p>Supports two strictly separated, authentic execution paths:</p>
 * <ol>
 *     <li><b>Bound Deployer + Depot automation path</b> (preferred automatically when
 *         {@code !CreateExclusionRules.isIgnoredInAutomation(recipe)} and the player has a ready
 *         bound {@code create_deployer}): delegates the entire physical lifecycle to
 *         {@link DeployerBatchDelegate}.</li>
 *     <li><b>Real manual application path</b> (NO fictional machine! Used when the player has no
 *         ready bound Deployer or when the recipe carries {@code _manual_only}): strictly validates
 *         {@link ManualApplicationRecipe} inputs and {@code testBlock}, deducts base + held item
 *         (supporting {@code keepHeldItem} catalyst preservation, 1-durability tool wear with
 *         Resonance borrowing, and {@code getCraftingRemainingItem()} return), and invokes
 *         {@code recipe.rollResults(recipe.getRollableResults())} ONCE without double-rolling.</li>
 * </ol>
 *
 * <p>{@code LogStrippingFakeRecipes} ({@code *_via_vanilla_stripping}) are always rejected.</p>
 */
public final class ItemApplicationBatchDelegate extends AbstractBatchDelegate {
    private static final int MAX_MANUAL_BATCH = 64;

    @Nullable
    private DeployerBatchDelegate delegatedDeployer;

    private ServerPlayer player;
    private ServerLevel level;
    private ManualApplicationRecipe manualRecipe;
    private CreateDeployerSupport.RecipeInputs recipeInputs;
    private List<IngredientSpec> requiredSpecs = List.of();
    private boolean keepHeldItem;
    private boolean durabilityHeld;
    private int preparedExecutions = 1;
    private boolean craftDone;

    private final List<ItemStack> pendingResults = new ArrayList<>();
    private final List<ItemStack> reusableHeld = new ArrayList<>();
    private boolean reusableInitialized;
    @Nullable
    private ResonanceStorageView resonanceToolView;
    private int resonanceToolSlot = -1;
    @Nullable
    private CraftStorageEndpoint heldReturnEndpoint;
    @Nullable
    private String startFailureDetail;

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos pos) {
        releaseDelegatedDeployer();
        resetManualState();

        if (recipeId.getPath().endsWith("_via_vanilla_stripping")) {
            return PreparationResult.fatal("log stripping fake recipe is display-only",
                    Component.translatable("rsi.create.deploy.error.log_stripping_fake_recipe"));
        }

        ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(player.server, dim, player);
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
                this.manualRecipe = manual;
                this.recipeInputs = inputs;
                this.player = player;
                this.level = resolvedLevel;
                if (readyDeployer.getMachineDim() != null) {
                    setMachineDim(readyDeployer.getMachineDim());
                }
                setMachineServer(player.server);
                return PreparationResult.ready();
            }
        }

        // Route 2: Real player manual application path (no fictional machine!).
        if (player.isSpectator()) {
            return PreparationResult.fatal("spectator cannot perform manual item application",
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

        this.player = player;
        this.level = resolvedLevel;
        this.manualRecipe = manual;
        this.recipeInputs = inputs;
        this.keepHeldItem = inputs.keepHeldItem();
        this.durabilityHeld = heldSpec.role() == DemandRole.DURABILITY;
        this.requiredSpecs = List.of(baseSpec, heldSpec);
        this.heldReturnEndpoint = storageEndpoint();
        setMachineDim(resolvedLevel.dimension().location());
        setMachineServer(player.server);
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

    @Nullable
    private DeployerBatchDelegate tryBindReadyDeployer(ServerPlayer player, ResourceLocation recipeId) {
        if (player.server == null) return null;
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
    // Batch sizing (manual mode batches up to remaining durability / 64; Deployer mode runs 1-by-1)
    // -------------------------------------------------------------------------

    @Override
    public void prepareGraphBatch(int executions) {
        if (delegatedDeployer != null) {
            delegatedDeployer.prepareGraphBatch(executions);
            return;
        }
        this.preparedExecutions = Math.max(1, executions);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.prepareFlatBatch(remainingOperations);
        }
        if (remainingOperations <= 0) {
            preparedExecutions = 0;
            return 0;
        }
        int cap = durabilityHeld ? Math.min(MAX_MANUAL_BATCH, selectedToolCapacity()) : MAX_MANUAL_BATCH;
        this.preparedExecutions = Math.min(Math.max(1, cap), remainingOperations);
        return this.preparedExecutions;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.flatBatchOperationLimit(configuredLimit);
        }
        return Math.max(Math.max(1, configuredLimit), MAX_MANUAL_BATCH);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return delegatedDeployer != null
                ? delegatedDeployer.expandsFlatBatchOperationLimit()
                : true;
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.preferredParallelBatchSize(totalOperations, workerCount);
        }
        int cap = durabilityHeld ? Math.min(MAX_MANUAL_BATCH, selectedToolCapacity()) : MAX_MANUAL_BATCH;
        return ParallelBatchSizing.boundedEvenShare(totalOperations, workerCount, Math.max(1, cap));
    }

    @Override
    public boolean supportsReusableBatchAggregation() {
        return delegatedDeployer == null && (durabilityHeld || keepHeldItem);
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        if (delegatedDeployer != null) return delegatedDeployer.materialPlan();
        return MaterialPlan.graphSlots(requiredSpecs);
    }

    @Override
    public void configureMaterialReservation(@Nonnull ExtractionLedger targetLedger, @Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            delegatedDeployer.configureMaterialReservation(targetLedger, player);
            return;
        }
        if (durabilityHeld && recipeInputs != null) {
            targetLedger.preferResonanceFor(recipeInputs.held());
        }
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.materialReservationFailureMessage(player);
        }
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
        return player != null && !player.isSpectator() && manualRecipe != null && storageEndpoint() != null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (delegatedDeployer != null) return delegatedDeployer.outputContract();
        if (manualRecipe == null) return OutputContract.none();
        List<RecipeOutputSpec> declared = CreateProcessingOutputSemantics.declareProcessingOutputs(manualRecipe, false);
        return CreateProcessingOutputSemantics.buildOutputContract(
                manualRecipe.getId(), declared, OutputContract.Source.SLOT);
    }

    // -------------------------------------------------------------------------
    // Execution start (delegated Deployer OR real manual application)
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
        if (requiredSpecs.size() != 2) return false;
        List<ItemStack> materials = new ArrayList<>(2);
        try (ExtractionLedger local = materialAccess().newLedger()) {
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, level.dimension(), player.blockPosition()).orElse(null));
            if (storageEndpoint() == null) return false;
            local.setStorageEndpoint(storageEndpoint());
            configureMaterialReservation(local, player);
            int executions = Math.max(1, preparedExecutions);
            int baseNeed = executions;
            int heldNeed = (keepHeldItem || durabilityHeld) ? 1 : executions;
            ItemStack base = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    requiredSpecs.get(0).ingredient(), baseNeed, local);
            if (base.isEmpty()) return false;
            ItemStack held = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    requiredSpecs.get(1).ingredient(), heldNeed, local);
            if (held.isEmpty()) return false;
            materials.add(base.copyWithCount(baseNeed));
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
        this.startFailureDetail = null;
        if (manualRecipe == null || recipeInputs == null || level == null) {
            return rejectStart("manual application recipe not initialized");
        }
        if (player.isSpectator()) {
            return rejectStart("spectator cannot perform manual application");
        }
        if (materials.size() != 2) {
            return rejectStart("expected 2 materials, got " + materials.size());
        }
        this.player = player;
        useSharedLedger(sharedLedger);
        if (!reusableInitialized) {
            resonanceToolView = null;
            resonanceToolSlot = -1;
            heldReturnEndpoint = sharedLedger.storageEndpoint();
        }
        pendingResults.clear();
        craftDone = false;

        ItemStack baseMat = materials.get(0);
        ItemStack heldMat = materials.get(1);
        int executions = Math.max(1, preparedExecutions);
        if (baseMat == null || baseMat.isEmpty() || baseMat.getCount() != executions) {
            return rejectStart("base material count mismatch");
        }
        if (heldMat == null || heldMat.isEmpty()) {
            return rejectStart("held material empty");
        }
        if (!keepHeldItem && !durabilityHeld && heldMat.getCount() != executions) {
            return rejectStart("consumable held material count mismatch");
        }

        // Strict server-side ManualApplicationRecipe verification (both RecipeWrapper.matches AND testBlock!).
        ItemStack singleBase = baseMat.copyWithCount(1);
        ItemStack singleHeld = heldMat.copyWithCount(1);
        if (!verifyManualRecipeMatches(manualRecipe, level, singleBase, singleHeld)) {
            return rejectStart("inputs failed ManualApplicationRecipe server validation");
        }

        if (keepHeldItem) {
            if (!reusableInitialized) {
                reusableHeld.clear();
                reusableHeld.add(singleHeld.copy());
                reusableInitialized = true;
            }
            for (int op = 0; op < executions; op++) {
                executeSingleManualRoll(singleBase, ItemStack.EMPTY);
            }
            craftDone = true;
            return true;
        }

        if (durabilityHeld) {
            List<ItemStack> toolStock = new ArrayList<>();
            if (reusableInitialized) {
                for (ItemStack t : reusableHeld) {
                    if (!t.isEmpty()) toolStock.add(t.copy());
                }
            } else {
                toolStock.add(heldMat.copy());
            }
            if (toolStock.isEmpty()) {
                return rejectStart("no usable tool reserved");
            }
            ItemStack template = toolStock.get(0).copyWithCount(1);
            if (!recipeInputs.held().test(template)) {
                return rejectStart("carried tool does not match manual application held ingredient");
            }
            if (!reusableInitialized) {
                bindResonanceTarget(sharedLedger, recipeInputs.held(), List.of(template));
            }
            long availableUses = CreateDeployToolSemantics.totalAvailableUses(toolStock);
            if (availableUses < executions) {
                CraftChatNotifier.sendError(player, Component.translatable(
                        "rsi.create.deploy.error.tool_durability_insufficient",
                        template.getHoverName(), availableUses, executions));
                return rejectStart("tool durability insufficient: " + availableUses + " < " + executions);
            }

            Component toolName = template.getHoverName().copy();
            boolean toolBroke = false;
            ItemStack currentTool = takeNextItem(toolStock);
            for (int op = 0; op < executions; op++) {
                if (currentTool.isEmpty()) {
                    currentTool = takeNextItem(toolStock);
                    if (currentTool.isEmpty()) {
                        return rejectStart("tool exhausted mid-batch");
                    }
                }
                executeSingleManualRoll(singleBase, ItemStack.EMPTY);
                toolBroke |= CreateDeployToolSemantics.damageOnce(currentTool, level.getRandom(), player);
            }
            reusableHeld.clear();
            if (!currentTool.isEmpty()) reusableHeld.add(currentTool.copy());
            for (ItemStack leftoverTool : toolStock) {
                if (!leftoverTool.isEmpty()) reusableHeld.add(leftoverTool.copy());
            }
            reusableInitialized = true;
            craftDone = true;
            if (toolBroke) {
                CraftChatNotifier.sendWarn(player, Component.translatable(
                        "rsi.create.deploy.warn.tool_broke", toolName));
            }
            return true;
        }

        // Normal consumable held item: deducts 1 per execution and returns craftingRemainingItem().
        for (int op = 0; op < executions; op++) {
            executeSingleManualRoll(singleBase, singleHeld);
        }
        craftDone = true;
        return true;
    }

    /**
     * Strictly verifies both {@link ManualApplicationRecipe#matches(RecipeWrapper, net.minecraft.world.level.Level)}
     * and (when the base item is a {@link BlockItem}) {@link ManualApplicationRecipe#testBlock}.
     */
    public static boolean verifyManualRecipeMatches(
            ManualApplicationRecipe recipe, ServerLevel level, ItemStack base, ItemStack held) {
        if (recipe == null || base.isEmpty() || held.isEmpty()) return false;
        ItemStackHandler inv = new ItemStackHandler(2);
        inv.setStackInSlot(0, base.copyWithCount(1));
        inv.setStackInSlot(1, held.copyWithCount(1));
        if (!recipe.matches(new RecipeWrapper(inv), level)) {
            return false;
        }
        if (base.getItem() instanceof BlockItem blockItem) {
            if (!recipe.testBlock(blockItem.getBlock().defaultBlockState())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Executes ONE roll of {@code manualRecipe.rollResults(manualRecipe.getRollableResults())}
     * (including {@code results[0]} BlockItem and any extra outputs, NEVER double-rolling!)
     * and captures any {@code getCraftingRemainingItem()} from base and consumed held item.
     */
    private void executeSingleManualRoll(ItemStack singleBase, ItemStack consumedHeld) {
        List<ItemStack> rolled = manualRecipe.rollResults(manualRecipe.getRollableResults());
        for (ItemStack out : rolled) {
            if (out != null && !out.isEmpty()) {
                pendingResults.add(out.copy());
            }
        }
        if (singleBase.hasCraftingRemainingItem()) {
            ItemStack baseRemainder = singleBase.getCraftingRemainingItem();
            if (!baseRemainder.isEmpty()) {
                pendingResults.add(baseRemainder.copy());
            }
        }
        if (!consumedHeld.isEmpty() && consumedHeld.hasCraftingRemainingItem()) {
            ItemStack heldRemainder = consumedHeld.getCraftingRemainingItem();
            if (!heldRemainder.isEmpty()) {
                pendingResults.add(heldRemainder.copy());
            }
        }
    }

    // -------------------------------------------------------------------------
    // Observation & output handoff
    // -------------------------------------------------------------------------

    @Override
    protected boolean isMachineCraftFinished(@Nullable ServerLevel current, @Nullable BlockEntity be) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.observe(current != null ? current : level).phase() == CraftPhase.DONE;
        }
        return craftDone;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (delegatedDeployer != null) {
            CraftObservation obs = delegatedDeployer.observe(current);
            observedCycle = delegatedDeployer.monitorCycleProgress();
            return obs;
        }
        return craftDone ? doneObservation() : workingObservation();
    }

    @Override
    public MachineCycleProgress monitorCycleProgress() {
        if (delegatedDeployer != null) {
            return delegatedDeployer.monitorCycleProgress();
        }
        return super.monitorCycleProgress();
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
        return p -> OperationOutputSource.Handoff.physical(takeManualResults(), outputContract());
    }

    private List<ItemStack> takeManualResults() {
        List<ItemStack> results = new ArrayList<>(pendingResults);
        pendingResults.clear();
        if (hasPlannedDurabilityReturn() && craftDone && durabilityHeld) {
            results.addAll(reusableHeld);
            reusableHeld.clear();
            reusableInitialized = false;
        }
        return List.copyOf(results);
    }

    // -------------------------------------------------------------------------
    // Reusable stock / catalyst / Resonance lifecycle
    // -------------------------------------------------------------------------

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) {
        if (delegatedDeployer != null) return delegatedDeployer.supportsMixedReusableStock(inputSlot);
        return inputSlot == 1 && durabilityHeld;
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.acceptReusableStock(inputSlot, stock, sourceLedger);
        }
        if (inputSlot != 1 || !(durabilityHeld || keepHeldItem) || reusableInitialized || !reusableHeld.isEmpty()) {
            return false;
        }
        for (ItemStack item : stock) {
            if (item != null && !item.isEmpty()) reusableHeld.add(item.copy());
        }
        reusableInitialized = true;
        heldReturnEndpoint = sourceLedger.storageEndpoint();
        if (durabilityHeld && recipeInputs != null) {
            bindResonanceTarget(sourceLedger, recipeInputs.held(), stock);
        }
        return true;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            return delegatedDeployer.collectReusableMaterials(player);
        }
        if (!reusableInitialized || reusableHeld.isEmpty()) return List.of();
        List<ItemStack> out = List.copyOf(reusableHeld);
        reusableHeld.clear();
        reusableInitialized = false;
        return out;
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (delegatedDeployer != null) {
            return successor instanceof ItemApplicationBatchDelegate next
                    && next.delegatedDeployer != null
                    && delegatedDeployer.transferReusableMaterialsTo(next.delegatedDeployer);
        }
        if (!reusableInitialized) return true;
        if (!(successor instanceof ItemApplicationBatchDelegate next)
                || next.delegatedDeployer != null
                || next.reusableInitialized
                || !next.reusableHeld.isEmpty()) {
            return false;
        }
        next.reusableHeld.addAll(reusableHeld);
        next.reusableInitialized = true;
        next.resonanceToolView = resonanceToolView;
        next.resonanceToolSlot = resonanceToolSlot;
        next.heldReturnEndpoint = heldReturnEndpoint;
        clearReusableState();
        return true;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        if (delegatedDeployer != null) {
            delegatedDeployer.releaseReusableMaterials(player);
            return;
        }
        boolean resonanceAvailable = durabilityHeld && resonanceToolView != null && resonanceToolSlot >= 0;
        CraftStorageEndpoint endpoint = heldReturnEndpoint != null ? heldReturnEndpoint : storageEndpoint();
        for (ItemStack stored : List.copyOf(reusableHeld)) {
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
        clearReusableState();
    }

    // -------------------------------------------------------------------------
    // Recovery & cleanup
    // -------------------------------------------------------------------------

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
        resetManualState();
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
        resetManualState();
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
        resetManualState();
        resetState();
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return delegatedDeployer != null ? delegatedDeployer.lastStartFailureDetail() : startFailureDetail;
    }

    private void releaseDelegatedDeployer() {
        if (delegatedDeployer != null) {
            delegatedDeployer.releasePreparationResources();
            delegatedDeployer = null;
        }
    }

    private void resetManualState() {
        pendingResults.clear();
        clearReusableState();
        craftDone = false;
        preparedExecutions = 1;
        startFailureDetail = null;
        manualRecipe = null;
        recipeInputs = null;
        requiredSpecs = List.of();
        keepHeldItem = false;
        durabilityHeld = false;
    }

    private void clearReusableState() {
        reusableHeld.clear();
        reusableInitialized = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        heldReturnEndpoint = null;
    }

    private void bindResonanceTarget(
            ExtractionLedger sourceLedger, Ingredient ingredient, List<ItemStack> candidates) {
        for (ItemStack tool : candidates) {
            var target = sourceLedger.resonanceReturnTarget(tool, ingredient);
            if (target != null) {
                resonanceToolView = target.view();
                resonanceToolSlot = target.slot();
                return;
            }
        }
    }

    private int selectedToolCapacity() {
        if (reusableInitialized) {
            return Math.max(1, Math.min(MAX_MANUAL_BATCH, reusableHeld.stream()
                    .mapToInt(CreateDeployToolSemantics::remainingDurability).max().orElse(0)));
        }
        if (player == null || recipeInputs == null) return 1;
        var selection = CreateDeployToolSemantics.selectTool(
                materialAccess(), player, recipeInputs.held(), storageEndpoint());
        if (selection == null) return 1;
        return Math.max(1, Math.min(MAX_MANUAL_BATCH,
                CreateDeployToolSemantics.remainingDurability(selection.stack())));
    }

    private boolean rejectStart(String detail) {
        this.startFailureDetail = detail;
        return false;
    }

    private static ItemStack takeNextItem(List<ItemStack> stock) {
        for (ItemStack stack : stock) {
            if (!stack.isEmpty()) return stack.split(1);
        }
        return ItemStack.EMPTY;
    }
}
