package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import dev.tc4port.thaumcraft.api.ThaumcraftApiHelper;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.aspect.VisAction;
import dev.tc4port.thaumcraft.api.aspect.VisCostSource;
import dev.tc4port.thaumcraft.api.aspect.VisPaymentResult;
import dev.tc4port.thaumcraft.api.event.ArcaneCraftingEvent;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingApi;
import dev.tc4port.thaumcraft.api.recipe.ArcaneCraftingRecipe;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.api.wand.WandMachineContext;
import dev.tc4port.thaumcraft.api.wand.WandVis;
import dev.tc4port.thaumcraft.block.entity.ArcaneWorktableBlockEntity;
import dev.tc4port.thaumcraft.recipe.ArcaneRecipe;
import dev.tc4port.thaumcraft.recipe.WandAssemblyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.TransientCraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.MinecraftForge;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Instant batch delegate for Thaumcraft 4R's Arcane Worktable.
 *
 * <p>Validates research unlock (online or offline UUID fallback), wand presence in slot 10,
 * quotes and prices exact centivis via {@link ArcaneCraftingApi#quote} + {@link WandVis#cost},
 * atomically simulates before deducting via {@link ThaumcraftApiHelper#consumeExactVisFromWand},
 * preserves retained/reusable tools cleanly via {@link #collectReusableMaterials}, and returns
 * non-reusable container remainders cleanly back to storage.</p>
 */
public final class TcArcaneWorktableBatchDelegate extends InstantBatchDelegate {
    private static final AbstractContainerMenu DUMMY_MENU = new AbstractContainerMenu(null, -1) {
        @Override public ItemStack quickMoveStack(Player player, int slot) { return ItemStack.EMPTY; }
        @Override public boolean stillValid(Player player) { return false; }
    };

    private ResourceKey<Level> dimension;
    private BlockPos machinePos;
    @Nullable private UUID ownerPlayerId;
    private ArcaneCraftingRecipe recipe;
    private List<IngredientSpec> requiredMaterials = List.of();
    private int[] gridSlotMapping = new int[0];
    private int gridWidth = 3;
    private int gridHeight = 3;
    private ItemStack singleExpectedOutput = ItemStack.EMPTY;
    private int maxAffordableBatch = MAX_INSTANT_BATCH;

    private ItemStack pendingResult = ItemStack.EMPTY;
    private final List<ItemStack> pendingNonReusableRemainders = new ArrayList<>();
    private final List<ItemStack> heldReusableMaterials = new ArrayList<>();
    @Nullable private CraftStorageEndpoint reusableReturnEndpoint;
    private boolean craftDone;

    @Override
    public PreparationResult prepare(@Nonnull ServerPlayer player,
                                     @Nonnull ResourceLocation recipeId,
                                     @Nullable ResourceLocation dim,
                                     @Nonnull BlockPos pos) {
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
        if (level == null) {
            return PreparationResult.fatal("Machine dimension unavailable");
        }
        if (!level.isLoaded(pos)) {
            return PreparationResult.retry("Arcane Worktable chunk is not loaded");
        }

        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof ArcaneWorktableBlockEntity worktable)) {
            return PreparationResult.fatal("Bound block is not an Arcane Worktable");
        }

        Recipe<?> candidate = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(candidate instanceof ArcaneCraftingRecipe arcane) || candidate instanceof WandAssemblyRecipe) {
            return PreparationResult.fatal("Recipe is not a supported Arcane Crafting recipe: " + recipeId);
        }

        Optional<ResearchKey> requiredResearch = TcResearchHelper.requiredKey(arcane);
        if (requiredResearch.isPresent()
                && !TcResearchHelper.isComplete(player, level.getServer(), player.getUUID(), requiredResearch.get())) {
            return PreparationResult.fatal(
                    "Player lacks required research: " + requiredResearch.get().serialized(),
                    Component.translatable(
                            "error.rs_integration.thaumcraft.missing_research",
                            TcResearchHelper.displayName(requiredResearch.get())));
        }

        ItemStack wand = worktable.getItem(ArcaneWorktableBlockEntity.WAND_SLOT);
        if (!TcPlanWarnings.isValidArcaneWand(wand)) {
            return PreparationResult.fatal(
                    "Arcane Worktable has no valid crafting wand in slot 10",
                    Component.translatable("error.rs_integration.thaumcraft.missing_wand"));
        }

        Map<AspectId, Integer> singleCost = TcPlanWarnings.estimateEffectiveCentivis(arcane, wand, player);
        if (!singleCost.isEmpty()) {
            VisPaymentResult sim = simulateVisPayment(wand, player, level, pos, singleCost);
            if (!sim.affordable()) {
                Map<AspectId, Long> missing = TcPlanWarnings.computeMissingCentivis(
                        TcPlanWarnings.readWandCentivis(wand), toLongMap(singleCost));
                return PreparationResult.waiting(
                        "Insufficient Vis in Arcane Worktable wand",
                        Component.translatable(
                                "error.rs_integration.thaumcraft.insufficient_vis",
                                TcResearchHelper.formatMissingCentivis(missing)));
            }
        }

        return initInternal(player, level, pos, arcane, wand, singleCost)
                ? PreparationResult.ready()
                : PreparationResult.fatal("Failed to initialize Arcane Worktable recipe: " + recipeId);
    }

    @Override
    public boolean validateAndInit(@Nonnull ServerPlayer player,
                                   @Nonnull ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim,
                                   @Nonnull BlockPos pos) {
        return prepare(player, recipeId, dim, pos).state() == PreparationState.READY;
    }

    private boolean initInternal(ServerPlayer player,
                                 ServerLevel level,
                                 BlockPos pos,
                                 ArcaneCraftingRecipe arcane,
                                 ItemStack wand,
                                 Map<AspectId, Integer> singleCost) {
        resetLocalState();
        List<IngredientSpec> specs = TcRecipeHandler.extractArcaneIngredients(arcane);
        if (specs == null || specs.isEmpty()) return false;

        NonNullList<Ingredient> raw = arcane.getIngredients();
        int[] mapping = new int[specs.size()];
        int specCursor = 0;
        for (int i = 0; i < raw.size() && specCursor < mapping.length; i++) {
            if (!IngredientSpec.isEmptySlot(raw.get(i))) {
                mapping[specCursor++] = i;
            }
        }
        if (specCursor != specs.size()) return false;

        this.dimension = level.dimension();
        this.machineDim = dimension.location();
        this.machineServer = player.server;
        this.machinePos = pos.immutable();
        this.ownerPlayerId = player.getUUID();
        this.recipe = arcane;
        this.requiredMaterials = specs;
        this.gridSlotMapping = mapping;
        if (arcane instanceof ArcaneRecipe shaped) {
            this.gridWidth = Math.max(1, shaped.width());
            this.gridHeight = Math.max(1, shaped.height());
        } else {
            this.gridWidth = 3;
            this.gridHeight = 3;
        }
        this.singleExpectedOutput = arcane.getResultItem(level.registryAccess()).copy();
        this.maxAffordableBatch = computeAffordableBatchLimit(
                TcPlanWarnings.readWandCentivis(wand), singleCost, MAX_INSTANT_BATCH);
        resetInstantBatch();
        return true;
    }

    @Override
    protected boolean supportsInstantBatch() {
        return !singleExpectedOutput.isEmpty() && singleExpectedOutput.getMaxStackSize() > 1;
    }

    @Override
    protected int instantBatchCapacity() {
        return maxAffordableBatch;
    }

    @Nullable
    @Override
    public ItemStack getExpectedOutput() {
        return singleExpectedOutput.isEmpty()
                ? null : scaledCopy(singleExpectedOutput, preparedExecutions());
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        return singleExpectedOutput.isEmpty() ? null : new ExpectedProduction(
                singleExpectedOutput.copyWithCount(1),
                scaledCount(singleExpectedOutput.getCount(), preparedExecutions()));
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(requiredMaterials);
    }

    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.delegateResult();
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        resolveStorageEndpointIfMissing(() -> CraftEndpointSelection.resolveEndpointForCraft(
                player, dimension, machinePos).orElse(null));
        return startPrivateMaterialOperation(
                player, requiredMaterials, dimension, machinePos,
                (p, mats) -> executeCraft(p, mats, 1), false);
    }

    @Override
    public boolean startPreparedOperation(@Nonnull ServerPlayer player,
                                          @Nonnull List<ItemStack> materials,
                                          @Nonnull ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        int executions = preparedExecutions();
        return executeCraft(player, materials, executions);
    }

    private boolean executeCraft(@Nullable ServerPlayer player,
                                 List<ItemStack> materials,
                                 int executions) {
        ServerLevel level = resolveMachineLevel(player);
        if (level == null || machinePos == null || recipe == null || !level.isLoaded(machinePos)) {
            return false;
        }
        if (materials == null || materials.size() != requiredMaterials.size()) {
            return false;
        }

        BlockEntity be = level.getBlockEntity(machinePos);
        if (!(be instanceof ArcaneWorktableBlockEntity worktable)) {
            return false;
        }

        MinecraftServer server = level.getServer();
        ServerPlayer onlinePlayer = resolveOnlinePlayer(player, server);
        Optional<ResearchKey> researchKey = TcResearchHelper.requiredKey(recipe);
        if (researchKey.isPresent()
                && !TcResearchHelper.isComplete(onlinePlayer, server, ownerPlayerId, researchKey.get())) {
            CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.missing_research",
                    TcResearchHelper.displayName(researchKey.get()));
            return false;
        }

        ItemStack wand = worktable.getItem(ArcaneWorktableBlockEntity.WAND_SLOT);
        if (!TcPlanWarnings.isValidArcaneWand(wand)) {
            CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.missing_wand");
            return false;
        }

        TransientCraftingContainer grid = new TransientCraftingContainer(DUMMY_MENU, gridWidth, gridHeight);
        int[] gridSlotToSpec = new int[grid.getContainerSize()];
        java.util.Arrays.fill(gridSlotToSpec, -1);

        for (int i = 0; i < materials.size(); i++) {
            ItemStack mat = materials.get(i);
            IngredientSpec spec = requiredMaterials.get(i);
            if (mat == null || mat.isEmpty() || !spec.ingredient().test(mat)) {
                return false;
            }
            int expectedCount = spec.consumption().reusableWithinWorkerBatch() ? 1 : executions;
            if (mat.getCount() < expectedCount) {
                return false;
            }
            int slot = gridSlotMapping[i];
            if (slot < 0 || slot >= grid.getContainerSize()) return false;
            grid.setItem(slot, mat.copyWithCount(1));
            gridSlotToSpec[slot] = i;
        }

        if (!recipe.matches(grid, level)) {
            RsiCore.LOGGER.warn("[RSI-TC-Arcane] Recipe {} failed matches() at {}", recipe.getId(), machinePos);
            return false;
        }

        Optional<Map<AspectId, Integer>> quotedOpt = ArcaneCraftingApi.quote(recipe, grid);
        if (quotedOpt.isEmpty()) {
            return false;
        }
        Map<AspectId, Integer> perCraftCentivis = WandVis.cost(
                wand, onlinePlayer, quotedOpt.get(), VisCostSource.ARCANE_WORKTABLE);
        Map<AspectId, Integer> totalCentivis = scaleCentivisMap(perCraftCentivis, executions);

        // Simulate before mutating wand or accepting inputs.
        if (!totalCentivis.isEmpty()) {
            VisPaymentResult sim = simulateVisPayment(wand, onlinePlayer, level, machinePos, totalCentivis);
            if (!sim.affordable()) {
                Map<AspectId, Long> missing = TcPlanWarnings.computeMissingCentivis(
                        TcPlanWarnings.readWandCentivis(wand), toLongMap(totalCentivis));
                CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.insufficient_vis",
                        TcResearchHelper.formatMissingCentivis(missing));
                return false;
            }
        }

        ItemStack singleResult = recipe.assemble(grid, level.registryAccess());
        if (singleResult.isEmpty()) {
            return false;
        }

        // Compute remainders before mutating grid / executing Vis.
        NonNullList<ItemStack> remainingItems = recipe.getRemainingItems(grid);
        List<ItemStack> reusableToHold = new ArrayList<>();
        List<ItemStack> nonReusableToReturn = new ArrayList<>();
        for (int g = 0; g < remainingItems.size(); g++) {
            ItemStack rem = remainingItems.get(g);
            if (rem == null || rem.isEmpty()) continue;
            int specIdx = g < gridSlotToSpec.length ? gridSlotToSpec[g] : -1;
            boolean isReusable = specIdx >= 0
                    && requiredMaterials.get(specIdx).consumption().reusableWithinWorkerBatch();
            if (isReusable) {
                // Reusable catalyst/tool was only reserved once for the entire batch.
                reusableToHold.add(rem.copyWithCount(1));
            } else {
                nonReusableToReturn.add(scaledCopy(rem, executions));
            }
        }

        // Execute Vis payment atomically.
        if (!totalCentivis.isEmpty()) {
            VisPaymentResult paid = executeVisPayment(wand, onlinePlayer, level, machinePos, totalCentivis);
            if (!paid.consumed()) {
                return false;
            }
            worktable.setChanged();
            level.sendBlockUpdated(machinePos, worktable.getBlockState(), worktable.getBlockState(), 3);
        }

        if (onlinePlayer != null) {
            List<ItemStack> gridSnapshot = new ArrayList<>(grid.getContainerSize());
            for (int g = 0; g < grid.getContainerSize(); g++) {
                gridSnapshot.add(grid.getItem(g).copy());
            }
            MinecraftForge.EVENT_BUS.post(new ArcaneCraftingEvent.Crafted(
                    level, machinePos, recipe.getId(), onlinePlayer,
                    singleResult.copy(), totalCentivis, gridWidth, gridSnapshot,
                    wand.copy(), executions > 1));
        }

        this.heldReusableMaterials.clear();
        this.heldReusableMaterials.addAll(reusableToHold);
        if (!reusableToHold.isEmpty() && storageEndpoint() != null) {
            this.reusableReturnEndpoint = storageEndpoint();
        }
        this.pendingNonReusableRemainders.clear();
        this.pendingNonReusableRemainders.addAll(nonReusableToReturn);
        this.pendingResult = scaledCopy(singleResult, executions);
        this.craftDone = true;
        return true;
    }

    @Override
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        return craftDone;
    }

    @Override
    public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(@Nonnull ServerPlayer player) {
        craftDone = false;
        ItemStack result = pendingResult.copy();
        pendingResult = ItemStack.EMPTY;
        if (!pendingNonReusableRemainders.isEmpty()) {
            for (ItemStack rem : List.copyOf(pendingNonReusableRemainders)) {
                returnPhysicalItem(player, rem);
            }
            pendingNonReusableRemainders.clear();
        }
        return result;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        if (heldReusableMaterials.isEmpty()) return List.of();
        List<ItemStack> collected = heldReusableMaterials.stream().map(ItemStack::copy).toList();
        heldReusableMaterials.clear();
        reusableReturnEndpoint = null;
        return collected;
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (heldReusableMaterials.isEmpty()) return true;
        if (!(successor instanceof TcArcaneWorktableBatchDelegate next)
                || machinePos == null
                || !machinePos.equals(next.machinePos)
                || !next.heldReusableMaterials.isEmpty()) {
            return false;
        }
        for (ItemStack stack : heldReusableMaterials) {
            next.heldReusableMaterials.add(stack.copy());
        }
        if (reusableReturnEndpoint != null) {
            next.reusableReturnEndpoint = reusableReturnEndpoint;
        }
        heldReusableMaterials.clear();
        reusableReturnEndpoint = null;
        return true;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        if (heldReusableMaterials.isEmpty()) return;
        CraftStorageEndpoint endpoint = reusableReturnEndpoint != null
                ? reusableReturnEndpoint : storageEndpoint();
        for (ItemStack stack : List.copyOf(heldReusableMaterials)) {
            ItemStack leftover = endpoint == null ? stack.copy()
                    : CraftStorageEndpoint.insertInternal(endpoint, player, stack, false)
                            .remainder().orElse(ItemStack.EMPTY);
            if (!leftover.isEmpty()) {
                PlayerUtils.safeGiveToStorage(player, leftover, endpoint);
            }
        }
        heldReusableMaterials.clear();
        reusableReturnEndpoint = null;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        recoverHeldMaterials(player);
        resetOperationOutputs();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recoverHeldMaterials(player);
        resetOperationOutputs();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        recoverHeldMaterials(player);
        resetOperationOutputs();
        resetState();
    }

    private void recoverHeldMaterials(@Nullable ServerPlayer player) {
        if (!heldReusableMaterials.isEmpty()) {
            settleFailureRecoveredInputs(List.copyOf(heldReusableMaterials), player);
            heldReusableMaterials.clear();
        }
        reusableReturnEndpoint = null;
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        // Preserve heldReusableMaterials & reusableReturnEndpoint across OperationLifecycle#finish()
        // so ParallelCraftGroup#transferReusableMaterialsTo and CraftNodeRuntime#collect/releaseReusableMaterials
        // settle reusable catalysts exactly once without duplication.
        if (reusableReturnEndpoint == null && storageEndpoint() != null) {
            reusableReturnEndpoint = storageEndpoint();
        }
        resetOperationOutputs();
        resetState();
    }

    /** Package-private test hooks for reusable catalyst lifecycle verification. */
    void seedReusableForTest(BlockPos pos, List<ItemStack> catalysts) {
        this.machinePos = pos.immutable();
        this.heldReusableMaterials.clear();
        for (ItemStack stack : catalysts) {
            this.heldReusableMaterials.add(stack.copy());
        }
    }

    List<ItemStack> heldReusableSnapshotForTest() {
        return heldReusableMaterials.stream().map(ItemStack::copy).toList();
    }

    @Override
    public BlockPos getMachinePos() {
        return machinePos;
    }

    // ── Pure & helper methods ───────────────────────────────────

    private static VisPaymentResult simulateVisPayment(ItemStack wand,
                                                       @Nullable ServerPlayer player,
                                                       ServerLevel level,
                                                       BlockPos pos,
                                                       Map<AspectId, Integer> centivis) {
        if (player != null) {
            return ThaumcraftApiHelper.consumeExactVisFromWand(
                    wand, player, centivis, VisAction.SIMULATE, VisCostSource.ARCANE_WORKTABLE);
        }
        return ThaumcraftApiHelper.consumeExactVisFromWand(
                wand, new WandMachineContext(level, pos), centivis,
                VisAction.SIMULATE, VisCostSource.ARCANE_WORKTABLE);
    }

    private static VisPaymentResult executeVisPayment(ItemStack wand,
                                                      @Nullable ServerPlayer player,
                                                      ServerLevel level,
                                                      BlockPos pos,
                                                      Map<AspectId, Integer> centivis) {
        if (player != null) {
            return ThaumcraftApiHelper.consumeExactVisFromWand(
                    wand, player, centivis, VisAction.EXECUTE, VisCostSource.ARCANE_WORKTABLE);
        }
        return ThaumcraftApiHelper.consumeExactVisFromWand(
                wand, new WandMachineContext(level, pos), centivis,
                VisAction.EXECUTE, VisCostSource.ARCANE_WORKTABLE);
    }

    static int computeAffordableBatchLimit(Map<AspectId, Integer> availableCentivis,
                                           Map<AspectId, Integer> perCraftCentivis,
                                           int maxBatch) {
        int limit = Math.max(1, maxBatch);
        if (perCraftCentivis == null || perCraftCentivis.isEmpty()) return limit;
        for (Map.Entry<AspectId, Integer> entry : perCraftCentivis.entrySet()) {
            Integer cost = entry.getValue();
            if (cost == null || cost <= 0) continue;
            int have = availableCentivis == null ? 0
                    : Math.max(0, availableCentivis.getOrDefault(entry.getKey(), 0));
            limit = Math.min(limit, have / cost);
        }
        return Math.max(1, limit);
    }

    static Map<AspectId, Integer> scaleCentivisMap(Map<AspectId, Integer> perCraft, int executions) {
        Map<AspectId, Integer> out = new LinkedHashMap<>();
        if (perCraft == null || perCraft.isEmpty()) return out;
        long mult = Math.max(1, executions);
        for (Map.Entry<AspectId, Integer> entry : perCraft.entrySet()) {
            Integer cv = entry.getValue();
            if (cv == null || cv <= 0) continue;
            long scaled = Math.min(Integer.MAX_VALUE, cv * mult);
            out.put(entry.getKey(), (int) scaled);
        }
        return out;
    }

    private static Map<AspectId, Long> toLongMap(Map<AspectId, Integer> map) {
        Map<AspectId, Long> out = new LinkedHashMap<>();
        for (Map.Entry<AspectId, Integer> e : map.entrySet()) {
            if (e.getValue() != null && e.getValue() > 0) {
                out.put(e.getKey(), e.getValue().longValue());
            }
        }
        return out;
    }

    @Nullable
    private ServerPlayer resolveOnlinePlayer(@Nullable ServerPlayer candidate, @Nullable MinecraftServer server) {
        if (candidate != null && !candidate.hasDisconnected()) return candidate;
        if (server != null && ownerPlayerId != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(ownerPlayerId);
            if (online != null && !online.hasDisconnected()) return online;
        }
        return null;
    }

    private void resetLocalState() {
        resetOperationOutputs();
        heldReusableMaterials.clear();
        reusableReturnEndpoint = null;
    }

    private void resetOperationOutputs() {
        pendingResult = ItemStack.EMPTY;
        pendingNonReusableRemainders.clear();
        craftDone = false;
        resetInstantBatch();
    }
}
