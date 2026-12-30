package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.batch.ParallelBatchSizing;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Player manual sandpaper polishing execution delegate (NO fictional machine!).
 *
 * <p>Strictly follows Create 6.0.8 {@link SandPaperPolishingRecipe} semantics:</p>
 * <ul>
 *     <li>Deducts 1 durability per polish from {@code #create:sandpaper} (respecting Unbreaking)</li>
 *     <li>Prioritizes borrowing sandpaper from Resonance Disks and returns remaining-durability
 *         sandpaper to its Resonance slot or storage endpoint</li>
 *     <li>Calls {@code recipe.rollResults(recipe.getRollableResults())} ONCE per operation
 *         (never double-rolling!) and preserves any {@code getCraftingRemainingItem()}</li>
 * </ul>
 */
public final class SandPaperPolishingBatchDelegate extends AbstractBatchDelegate {
    private static final int MAX_INSTANT_BATCH = 64;

    private ServerPlayer player;
    private ServerLevel level;
    @Nullable
    private UUID ownerPlayerId;
    @Nullable
    private BlockPos dropPos;
    private SandPaperPolishingRecipe polishingRecipe;
    private List<IngredientSpec> requiredSpecs = List.of();
    private int preparedExecutions = 1;
    private boolean craftDone;

    private final List<ItemStack> pendingResults = new ArrayList<>();
    private final List<ItemStack> reusableTools = new ArrayList<>();
    private boolean toolStockInitialized;
    @Nullable
    private ResonanceStorageView resonanceToolView;
    private int resonanceToolSlot = -1;
    @Nullable
    private CraftStorageEndpoint toolReturnEndpoint;
    @Nullable
    private String startFailureDetail;

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos pos) {
        clearRuntimeState();
        var server = player.getServer() != null ? player.getServer() : player.server;
        ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(server, dim, player);
        if (resolvedLevel == null) {
            return PreparationResult.fatal("dimension unavailable",
                    Component.translatable("rsi.generic.error.dim_not_found"));
        }
        Recipe<?> found = resolvedLevel.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(found instanceof SandPaperPolishingRecipe polishing)
                || CreateExclusionRules.isExcludedRecipe(found)) {
            return PreparationResult.fatal("not a valid sandpaper polishing recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        if (player.isSpectator()) {
            return PreparationResult.fatal("spectator cannot perform manual sandpaper polishing",
                    Component.translatable("rsi.create.deploy.error.manual_permission_denied"));
        }
        if (polishing.getIngredients().isEmpty() || polishing.getIngredients().get(0).isEmpty()) {
            return PreparationResult.fatal("sandpaper recipe missing input",
                    Component.translatable("rsi.create.error.recipe"));
        }

        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                .resolveEndpointForCraft(player, resolvedLevel.dimension(), player.blockPosition()).orElse(null));
        if (storageEndpoint() == null) {
            return PreparationResult.fatal("storage endpoint unavailable",
                    Component.translatable("rsi.create.error.no_storage"));
        }

        Ingredient sandpaper = CreateDeployToolSemantics.sandPaperIngredient();
        if (sandpaper.isEmpty()) {
            return PreparationResult.fatal("sandpaper ingredient unavailable",
                    Component.translatable("rsi.create.deploy.error.sandpaper_missing"));
        }

        this.player = player;
        this.level = resolvedLevel;
        this.ownerPlayerId = player.getUUID();
        this.dropPos = player.blockPosition();
        this.polishingRecipe = polishing;
        this.requiredSpecs = List.of(
                new IngredientSpec(polishing.getIngredients().get(0), 1, DemandRole.CONSUMED),
                new IngredientSpec(sandpaper, 1, InputConsumption.durability(1L)));
        this.toolReturnEndpoint = storageEndpoint();
        setMachineDim(resolvedLevel.dimension().location());
        setMachineServer(player.getServer() != null ? player.getServer() : player.server);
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

    @Override
    public void prepareGraphBatch(int executions) {
        this.preparedExecutions = Math.max(1, executions);
    }

    @Override
    public int prepareFlatBatch(int remainingOperations) {
        if (remainingOperations <= 0) {
            this.preparedExecutions = 0;
            return 0;
        }
        int limit = Math.min(MAX_INSTANT_BATCH, selectedSandPaperCapacity());
        this.preparedExecutions = Math.min(Math.max(1, limit), remainingOperations);
        return this.preparedExecutions;
    }

    @Override
    public int flatBatchOperationLimit(int configuredLimit) {
        return Math.max(Math.max(1, configuredLimit), MAX_INSTANT_BATCH);
    }

    @Override
    public boolean expandsFlatBatchOperationLimit() {
        return true;
    }

    @Override
    public int preferredParallelBatchSize(int totalOperations, int workerCount) {
        return ParallelBatchSizing.boundedEvenShare(
                totalOperations, workerCount, Math.min(MAX_INSTANT_BATCH, selectedSandPaperCapacity()));
    }

    @Override
    public boolean supportsReusableBatchAggregation() {
        return true;
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(requiredSpecs);
    }

    @Override
    public void configureMaterialReservation(@Nonnull ExtractionLedger targetLedger, @Nonnull ServerPlayer player) {
        if (requiredSpecs.size() == 2) {
            targetLedger.preferResonanceFor(requiredSpecs.get(1).ingredient());
        }
    }

    @Nullable
    @Override
    public Component materialReservationFailureMessage(@Nonnull ServerPlayer player) {
        if (requiredSpecs.size() == 2
                && CreateDeployToolSemantics.selectTool(
                        materialAccess(), player, requiredSpecs.get(1).ingredient(), storageEndpoint()) == null) {
            return Component.translatable("rsi.create.deploy.error.sandpaper_missing");
        }
        return null;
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

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        return player != null && !player.isSpectator() && polishingRecipe != null && storageEndpoint() != null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (polishingRecipe == null) return OutputContract.none();
        List<RecipeOutputSpec> declared =
                CreateProcessingOutputSemantics.declareProcessingOutputs(polishingRecipe, false);
        return CreateProcessingOutputSemantics.buildOutputContract(
                polishingRecipe.getId(), declared, OutputContract.Source.SLOT);
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (requiredSpecs.size() != 2 || level == null) return false;
        List<ItemStack> materials = new ArrayList<>(2);
        try (ExtractionLedger local = materialAccess().newLedger()) {
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, level.dimension(), player.blockPosition()).orElse(null));
            if (storageEndpoint() == null) return false;
            local.setStorageEndpoint(storageEndpoint());
            configureMaterialReservation(local, player);
            int executions = Math.max(1, preparedExecutions);
            ItemStack input = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    requiredSpecs.get(0).ingredient(), executions, local);
            if (input.isEmpty()) return false;
            ItemStack sandpaper = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), player.blockPosition(),
                    requiredSpecs.get(1).ingredient(), 1, local);
            if (sandpaper.isEmpty()) return false;
            materials.add(input.copyWithCount(executions));
            materials.add(sandpaper.copyWithCount(1));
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
        this.startFailureDetail = null;
        if (polishingRecipe == null || level == null || requiredSpecs.size() != 2) {
            return rejectStart("sandpaper recipe not initialized");
        }
        if (player.isSpectator()) {
            return rejectStart("spectator cannot perform sandpaper polishing");
        }
        if (materials.size() != 2) {
            return rejectStart("expected 2 reserved materials, got " + materials.size());
        }
        this.player = player;
        this.ownerPlayerId = player.getUUID();
        this.dropPos = player.blockPosition();
        useSharedLedger(sharedLedger);
        pendingResults.clear();
        if (!toolStockInitialized) {
            resonanceToolView = null;
            resonanceToolSlot = -1;
            toolReturnEndpoint = sharedLedger.storageEndpoint();
        }
        craftDone = false;

        ItemStack inputMat = materials.get(0);
        ItemStack toolMat = materials.get(1);
        int executions = Math.max(1, preparedExecutions);
        if (inputMat == null || inputMat.isEmpty() || inputMat.getCount() != executions) {
            return rejectStart("polishing input count mismatch");
        }
        if (toolMat == null || toolMat.isEmpty() || toolMat.getCount() <= 0) {
            return rejectStart("sandpaper material empty");
        }

        ItemStack singleInput = inputMat.copyWithCount(1);
        if (!polishingRecipe.matches(new SandPaperPolishingRecipe.SandPaperInv(singleInput), level)) {
            return rejectStart("input does not match SandPaperPolishingRecipe");
        }

        Ingredient sandpaperIngredient = requiredSpecs.get(1).ingredient();
        if (!IngredientMatcher.test(sandpaperIngredient, toolMat)) {
            return rejectStart("reserved tool does not satisfy #create:sandpaper");
        }

        List<ItemStack> toolStock = new ArrayList<>();
        if (toolStockInitialized) {
            for (ItemStack tool : reusableTools) {
                if (!tool.isEmpty()) toolStock.add(tool.copy());
            }
        } else {
            toolStock.add(toolMat.copy());
        }
        if (toolStock.isEmpty()) {
            return rejectStart("no usable sandpaper reserved");
        }
        ItemStack template = toolStock.get(0).copyWithCount(1);
        if (!IngredientMatcher.test(sandpaperIngredient, template)) {
            return rejectStart("carried sandpaper does not satisfy #create:sandpaper");
        }
        if (!toolStockInitialized) {
            bindResonanceTarget(sharedLedger, sandpaperIngredient, List.of(template));
        }

        long availableUses = CreateDeployToolSemantics.totalAvailableUses(toolStock);
        if (availableUses < executions) {
            CraftChatNotifier.sendError(player, Component.translatable(
                    "rsi.create.deploy.error.tool_durability_insufficient",
                    template.getHoverName(), availableUses, executions));
            return rejectStart("sandpaper durability insufficient: " + availableUses + " < " + executions);
        }

        Component toolName = template.getHoverName().copy();
        boolean broke = false;
        ItemStack currentSandpaper = takeNextTool(toolStock);
        for (int op = 0; op < executions; op++) {
            if (currentSandpaper.isEmpty()) {
                currentSandpaper = takeNextTool(toolStock);
                if (currentSandpaper.isEmpty()) {
                    return rejectStart("sandpaper exhausted mid-batch");
                }
            }
            // Single rollResults() call per polish — never double-roll!
            List<ItemStack> rolled = polishingRecipe.rollResults(polishingRecipe.getRollableResults());
            for (ItemStack out : rolled) {
                if (out != null && !out.isEmpty()) {
                    pendingResults.add(out.copy());
                }
            }
            if (singleInput.hasCraftingRemainingItem()) {
                ItemStack remainder = singleInput.getCraftingRemainingItem();
                if (!remainder.isEmpty()) {
                    pendingResults.add(remainder.copy());
                }
            }
            broke |= CreateDeployToolSemantics.damageOnce(currentSandpaper, level.getRandom(), player);
        }

        reusableTools.clear();
        if (!currentSandpaper.isEmpty()) reusableTools.add(currentSandpaper.copy());
        for (ItemStack remaining : toolStock) {
            if (!remaining.isEmpty()) reusableTools.add(remaining.copy());
        }
        toolStockInitialized = true;
        craftDone = true;
        if (broke) {
            CraftChatNotifier.sendWarn(player, Component.translatable(
                    "rsi.create.deploy.warn.tool_broke", toolName));
        }
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(@Nullable ServerLevel current, @Nullable BlockEntity be) {
        return craftDone;
    }

    @Override
    public OperationOutputSource outputSource() {
        return p -> CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                takeResults(),
                outputContract(),
                Math.max(1L, preparedExecutions));
    }

    private List<ItemStack> takeResults() {
        List<ItemStack> results = new ArrayList<>(pendingResults);
        pendingResults.clear();
        if (hasPlannedDurabilityReturn() && craftDone) {
            results.addAll(reusableTools);
            reusableTools.clear();
            toolStockInitialized = false;
        }
        return List.copyOf(results);
    }

    @Override
    public boolean supportsMixedReusableStock(int inputSlot) {
        return inputSlot == 1;
    }

    @Override
    public boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
        if (inputSlot != 1 || toolStockInitialized || !reusableTools.isEmpty()) return false;
        for (ItemStack tool : stock) {
            if (tool != null && !tool.isEmpty()) reusableTools.add(tool.copy());
        }
        toolStockInitialized = true;
        toolReturnEndpoint = sourceLedger.storageEndpoint();
        if (requiredSpecs.size() == 2) {
            bindResonanceTarget(sourceLedger, requiredSpecs.get(1).ingredient(), stock);
        }
        return true;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        if (!toolStockInitialized || reusableTools.isEmpty()) return List.of();
        List<ItemStack> out = List.copyOf(reusableTools);
        reusableTools.clear();
        toolStockInitialized = false;
        return out;
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (!toolStockInitialized) return true;
        if (!(successor instanceof SandPaperPolishingBatchDelegate next)
                || next.toolStockInitialized
                || !next.reusableTools.isEmpty()) {
            return false;
        }
        next.reusableTools.addAll(reusableTools);
        next.toolStockInitialized = true;
        next.resonanceToolView = resonanceToolView;
        next.resonanceToolSlot = resonanceToolSlot;
        next.toolReturnEndpoint = toolReturnEndpoint;
        clearToolState();
        return true;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        releaseReusableMaterialsInternal(player);
    }

    private void releaseReusableMaterialsInternal(@Nullable ServerPlayer targetPlayer) {
        ServerPlayer online = CreatePhysicalRecovery.resolveOnlinePlayer(targetPlayer, machineServer, ownerPlayerId);
        boolean resonanceAvailable = resonanceToolView != null && resonanceToolSlot >= 0;
        CraftStorageEndpoint endpoint = toolReturnEndpoint != null ? toolReturnEndpoint : storageEndpoint();
        for (ItemStack stored : List.copyOf(reusableTools)) {
            ItemStack leftover = stored.copy();
            if (resonanceAvailable) {
                leftover = resonanceToolView.insertView(resonanceToolSlot, leftover, leftover.getCount(), false);
                if (online != null) {
                    resonanceToolView.markDirty(online);
                }
                resonanceAvailable = false;
            }
            if (!leftover.isEmpty()) {
                CreatePhysicalRecovery.returnPhysicalItemSafely(
                        online, machineServer, ownerPlayerId, endpoint, level, dropPos, leftover);
            }
        }
        clearToolState();
    }

    private void recoverUnclaimedAndClear(@Nullable ServerPlayer targetPlayer) {
        CraftStorageEndpoint endpoint = toolReturnEndpoint != null ? toolReturnEndpoint : storageEndpoint();
        if (!pendingResults.isEmpty()) {
            List<ItemStack> unclaimed = List.copyOf(pendingResults);
            pendingResults.clear();
            CreatePhysicalRecovery.returnPhysicalItemsSafely(
                    targetPlayer, machineServer, ownerPlayerId, endpoint, level, dropPos, unclaimed);
        }
        if (!reusableTools.isEmpty()) {
            releaseReusableMaterialsInternal(targetPlayer);
        }
        clearRuntimeState();
    }

    @Override
    @Nullable
    public BlockPos getMachinePos() {
        return null;
    }

    @Override
    protected boolean isFailureRefundSafe() {
        return true;
    }

    @Override
    protected void clearVirtualState(@Nullable ServerPlayer player) {
        recoverUnclaimedAndClear(player);
        resetState();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        clearVirtualState(player);
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        recoverUnclaimedAndClear(player);
        resetState();
    }

    @Nullable
    @Override
    public String lastStartFailureDetail() {
        return startFailureDetail;
    }

    private void clearRuntimeState() {
        pendingResults.clear();
        clearToolState();
        craftDone = false;
        preparedExecutions = 1;
        startFailureDetail = null;
        polishingRecipe = null;
        requiredSpecs = List.of();
    }

    private void clearToolState() {
        reusableTools.clear();
        toolStockInitialized = false;
        resonanceToolView = null;
        resonanceToolSlot = -1;
        toolReturnEndpoint = null;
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

    private int selectedSandPaperCapacity() {
        if (toolStockInitialized) {
            return Math.max(1, Math.min(MAX_INSTANT_BATCH, reusableTools.stream()
                    .mapToInt(CreateDeployToolSemantics::remainingDurability).max().orElse(0)));
        }
        if (player == null || requiredSpecs.size() != 2) return 1;
        var selection = CreateDeployToolSemantics.selectTool(
                materialAccess(), player, requiredSpecs.get(1).ingredient(), storageEndpoint());
        if (selection == null) return 1;
        return Math.max(1, Math.min(MAX_INSTANT_BATCH,
                CreateDeployToolSemantics.remainingDurability(selection.stack())));
    }

    private boolean rejectStart(String detail) {
        this.startFailureDetail = detail;
        return false;
    }

    private static ItemStack takeNextTool(List<ItemStack> stock) {
        for (ItemStack stack : stock) {
            if (!stack.isEmpty()) return stack.split(1);
        }
        return ItemStack.EMPTY;
    }
}
