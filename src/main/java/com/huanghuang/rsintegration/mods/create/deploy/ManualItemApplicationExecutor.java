package com.huanghuang.rsintegration.mods.create.deploy;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.feature.resonance.api.ResonanceStorageView;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.simibubi.create.content.kinetics.deployer.ManualApplicationRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraftforge.items.ItemStackHandler;
import net.minecraftforge.items.wrapper.RecipeWrapper;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Package-private executor for Route 2 of {@link ItemApplicationBatchDelegate}: authentic player
 * manual block-application semantics aligned strictly with Create 6.0.8's
 * {@code ManualApplicationRecipe.manualApplicationRecipesApplyInWorld} bytecode.
 *
 * <p>Compliance invariants:</p>
 * <ul>
 *     <li>Requires a real {@link BlockItem} base passing {@code ManualApplicationRecipe#testBlock}
 *         (non-BlockItem bases are unconditionally rejected).</li>
 *     <li>Enforces player mode ({@code !isSpectator()}, not {@code GameType.ADVENTURE}) and
 *         {@link CreateMultiMachineLifecycle#canPlayerInteract} protection check at player position.</li>
 *     <li>Invokes {@code recipe.rollResults(recipe.getRollableResults())} ONCE per execution
 *         (never skips {@code results[0]} BlockItem, never double-rolls).</li>
 *     <li>Only returns {@code getCraftingRemainingItem()} for consumed held items — NEVER fabricates
 *         a remainder from the placed/transformed base block item.</li>
 *     <li>Never silently discards uncollected {@code pendingResults} or unreturned reusable tools /
 *         catalysts on cancellation/offline cleanup (returns them via {@link CreatePhysicalRecovery}).</li>
 * </ul>
 */
final class ManualItemApplicationExecutor {
    static final int MAX_MANUAL_BATCH = 64;

    private ServerPlayer player;
    private ServerLevel level;
    @Nullable
    private MinecraftServer server;
    @Nullable
    private UUID ownerPlayerId;
    @Nullable
    private BlockPos interactionPos;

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

    void configure(
            ServerPlayer player,
            ServerLevel level,
            ManualApplicationRecipe manual,
            CreateDeployerSupport.RecipeInputs inputs,
            IngredientSpec baseSpec,
            IngredientSpec heldSpec,
            @Nullable CraftStorageEndpoint endpoint) {
        this.player = player;
        this.level = level;
        this.server = player.getServer() != null ? player.getServer() : player.server;
        this.ownerPlayerId = player.getUUID();
        this.interactionPos = player.blockPosition();
        this.manualRecipe = manual;
        this.recipeInputs = inputs;
        this.keepHeldItem = inputs.keepHeldItem();
        this.durabilityHeld = heldSpec.role() == DemandRole.DURABILITY;
        this.requiredSpecs = List.of(baseSpec, heldSpec);
        this.heldReturnEndpoint = endpoint;
    }

    /**
     * Checks player game mode and land-claim protection permission required for authentic
     * in-world manual block application.
     */
    static boolean hasManualPermission(@Nullable ServerPlayer player, @Nullable ServerLevel level) {
        if (player == null || level == null || player.hasDisconnected()) return false;
        if (player.isSpectator()) return false;
        if (player.gameMode != null && player.gameMode.getGameModeForPlayer() == GameType.ADVENTURE) {
            return false;
        }
        BlockPos checkPos = player.blockPosition();
        if (checkPos == null) checkPos = BlockPos.ZERO;
        return CreateMultiMachineLifecycle.canPlayerInteract(player, level, checkPos);
    }

    /**
     * Strictly verifies BOTH {@link ManualApplicationRecipe#matches(RecipeWrapper, Level)}
     * AND that {@code base} is a real {@link BlockItem} passing {@link ManualApplicationRecipe#testBlock}.
     */
    static boolean verifyManualRecipeMatches(
            @Nullable ManualApplicationRecipe recipe,
            @Nullable ServerLevel level,
            ItemStack base,
            ItemStack held) {
        if (recipe == null || level == null || base.isEmpty() || held.isEmpty()) return false;
        if (!(base.getItem() instanceof BlockItem blockItem)) {
            return false;
        }
        if (!recipe.testBlock(blockItem.getBlock().defaultBlockState())) {
            return false;
        }
        ItemStackHandler inv = new ItemStackHandler(2);
        inv.setStackInSlot(0, base.copyWithCount(1));
        inv.setStackInSlot(1, held.copyWithCount(1));
        return recipe.matches(new RecipeWrapper(inv), level);
    }

    // -------------------------------------------------------------------------
    // State queries & batch sizing
    // -------------------------------------------------------------------------

    boolean isKeepHeldItem() {
        return keepHeldItem;
    }

    boolean isDurabilityHeld() {
        return durabilityHeld;
    }

    boolean isCraftDone() {
        return craftDone;
    }

    ManualApplicationRecipe recipe() {
        return manualRecipe;
    }

    CreateDeployerSupport.RecipeInputs recipeInputs() {
        return recipeInputs;
    }

    List<IngredientSpec> requiredSpecs() {
        return requiredSpecs;
    }

    int preparedExecutions() {
        return preparedExecutions;
    }

    void setPreparedExecutions(int executions) {
        this.preparedExecutions = Math.max(1, executions);
    }

    void setZeroExecutions() {
        this.preparedExecutions = 0;
    }

    @Nullable
    String lastStartFailureDetail() {
        return startFailureDetail;
    }

    int selectedToolCapacity(MaterialAccess access, @Nullable CraftStorageEndpoint endpoint) {
        if (reusableInitialized) {
            return Math.max(1, Math.min(MAX_MANUAL_BATCH, reusableHeld.stream()
                    .mapToInt(CreateDeployToolSemantics::remainingDurability).max().orElse(0)));
        }
        if (player == null || recipeInputs == null) return 1;
        var selection = CreateDeployToolSemantics.selectTool(access, player, recipeInputs.held(), endpoint);
        if (selection == null) return 1;
        return Math.max(1, Math.min(MAX_MANUAL_BATCH,
                CreateDeployToolSemantics.remainingDurability(selection.stack())));
    }

    // -------------------------------------------------------------------------
    // Manual execution (single rollResults per op, held-only crafting remainder)
    // -------------------------------------------------------------------------

    boolean executeBatch(
            ServerPlayer activePlayer,
            List<ItemStack> materials,
            ExtractionLedger sharedLedger) {
        this.startFailureDetail = null;
        if (manualRecipe == null || recipeInputs == null || level == null) {
            return rejectStart("manual application recipe not initialized");
        }
        if (!hasManualPermission(activePlayer, level)) {
            return rejectStart("player lacks permission or valid game mode for manual application");
        }
        if (materials.size() != 2) {
            return rejectStart("expected 2 materials, got " + materials.size());
        }
        this.player = activePlayer;
        this.ownerPlayerId = activePlayer.getUUID();
        this.interactionPos = activePlayer.blockPosition();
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
                executeSingleManualRoll(ItemStack.EMPTY);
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
                CraftChatNotifier.sendError(activePlayer, Component.translatable(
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
                executeSingleManualRoll(ItemStack.EMPTY);
                toolBroke |= CreateDeployToolSemantics.damageOnce(currentTool, level.getRandom(), activePlayer);
            }
            reusableHeld.clear();
            if (!currentTool.isEmpty()) reusableHeld.add(currentTool.copy());
            for (ItemStack leftoverTool : toolStock) {
                if (!leftoverTool.isEmpty()) reusableHeld.add(leftoverTool.copy());
            }
            reusableInitialized = true;
            craftDone = true;
            if (toolBroke) {
                CraftChatNotifier.sendWarn(activePlayer, Component.translatable(
                        "rsi.create.deploy.warn.tool_broke", toolName));
            }
            return true;
        }

        // Normal consumable held item: deducts 1 per execution and returns ONLY held's craftingRemainingItem().
        for (int op = 0; op < executions; op++) {
            executeSingleManualRoll(singleHeld);
        }
        craftDone = true;
        return true;
    }

    /**
     * Executes ONE roll of {@code manualRecipe.rollResults(manualRecipe.getRollableResults())}
     * (including {@code results[0]} BlockItem and any extra outputs, never double-rolling) and
     * returns only {@code consumedHeld.getCraftingRemainingItem()} — matching Create 6.0.8's
     * {@code ManualApplicationRecipe.manualApplicationRecipesApplyInWorld} bytecode.
     */
    private void executeSingleManualRoll(ItemStack consumedHeld) {
        List<ItemStack> rolled = manualRecipe.rollResults(manualRecipe.getRollableResults());
        for (ItemStack out : rolled) {
            if (out != null && !out.isEmpty()) {
                pendingResults.add(out.copy());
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
    // Output handoff, reusable stock & conservative recovery
    // -------------------------------------------------------------------------

    List<ItemStack> takeResults(boolean plannedDurabilityReturn) {
        List<ItemStack> results = new ArrayList<>(pendingResults);
        pendingResults.clear();
        if (plannedDurabilityReturn && craftDone && durabilityHeld) {
            results.addAll(reusableHeld);
            reusableHeld.clear();
            reusableInitialized = false;
        }
        return List.copyOf(results);
    }

    boolean acceptReusableStock(int inputSlot, List<ItemStack> stock, ExtractionLedger sourceLedger) {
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

    List<ItemStack> collectReusableMaterials() {
        if (!reusableInitialized || reusableHeld.isEmpty()) return List.of();
        List<ItemStack> out = List.copyOf(reusableHeld);
        reusableHeld.clear();
        reusableInitialized = false;
        return out;
    }

    boolean transferReusableMaterialsTo(ManualItemApplicationExecutor next) {
        if (!reusableInitialized) return true;
        if (next.reusableInitialized || !next.reusableHeld.isEmpty()) {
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

    void releaseReusableMaterials(
            @Nullable ServerPlayer targetPlayer, @Nullable CraftStorageEndpoint fallbackEndpoint) {
        ServerPlayer online = CreatePhysicalRecovery.resolveOnlinePlayer(targetPlayer, server, ownerPlayerId);
        boolean resonanceAvailable = durabilityHeld && resonanceToolView != null && resonanceToolSlot >= 0;
        CraftStorageEndpoint endpoint = heldReturnEndpoint != null ? heldReturnEndpoint : fallbackEndpoint;
        for (ItemStack stored : List.copyOf(reusableHeld)) {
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
                        online, server, ownerPlayerId, endpoint, level, interactionPos, leftover);
            }
        }
        clearReusableState();
    }

    /**
     * Conservatively returns any uncollected {@code pendingResults} and unreturned {@code reusableHeld}
     * via {@link CreatePhysicalRecovery} before resetting — never silently destroys finished outputs
     * or borrowed tools on cancellation/cleanup/offline disconnect.
     */
    void recoverUnclaimedAndReset(
            @Nullable ServerPlayer targetPlayer, @Nullable CraftStorageEndpoint fallbackEndpoint) {
        CraftStorageEndpoint endpoint = heldReturnEndpoint != null ? heldReturnEndpoint : fallbackEndpoint;
        if (!pendingResults.isEmpty()) {
            List<ItemStack> unclaimed = List.copyOf(pendingResults);
            pendingResults.clear();
            CreatePhysicalRecovery.returnPhysicalItemsSafely(
                    targetPlayer, server, ownerPlayerId, endpoint, level, interactionPos, unclaimed);
        }
        if (!reusableHeld.isEmpty()) {
            releaseReusableMaterials(targetPlayer, fallbackEndpoint);
        }
        reset();
    }

    void reset() {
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
        player = null;
        level = null;
        server = null;
        ownerPlayerId = null;
        interactionPos = null;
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
            if (tool == null || tool.isEmpty()) continue;
            var target = sourceLedger.resonanceReturnTarget(tool, ingredient);
            if (target != null) {
                resonanceToolView = target.view();
                resonanceToolSlot = target.slot();
                return;
            }
        }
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
