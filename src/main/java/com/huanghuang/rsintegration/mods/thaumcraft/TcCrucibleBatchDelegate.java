package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.service.InstantBatchDelegate;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.machine.CrucibleApi;
import dev.tc4port.thaumcraft.api.machine.CrucibleWaterUse;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.block.entity.CrucibleBlockEntity;
import dev.tc4port.thaumcraft.block.entity.ThaumatoriumBlockEntity;
import dev.tc4port.thaumcraft.recipe.CrucibleRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.capability.IFluidHandler;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Instant batch delegate executing {@link CrucibleRecipe} on either a bound
 * {@link CrucibleBlockEntity} or a bound {@link ThaumatoriumBlockEntity}.
 *
 * <p>Avoids throwing unowned {@code ItemEntity} catalysts into the crucible (which would
 * fail TC4's owner research check and dissolve the catalyst into Flux) by validating heat/water/
 * research directly and atomically consuming required essentia via {@link TcEssentiaProbe#consumeAll}
 * across local machine aspects + nearby {@code EssentiaCapabilities.SOURCE} (range 12) + bound RS network.</p>
 */
public final class TcCrucibleBatchDelegate extends InstantBatchDelegate {
    private static final int ESSENTIA_SEARCH_RANGE = 12;
    private static final int DEFAULT_CRUCIBLE_WATER_COST = 50;

    private ResourceKey<Level> dimension;
    private BlockPos machinePos;
    @Nullable private UUID ownerPlayerId;
    private CrucibleRecipe recipe;
    private List<IngredientSpec> requiredMaterials = List.of();
    private ItemStack singleExpectedOutput = ItemStack.EMPTY;
    private int maxAffordableBatch = MAX_INSTANT_BATCH;

    private ItemStack pendingResult = ItemStack.EMPTY;
    private ItemStack pendingCatalystRemainder = ItemStack.EMPTY;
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
            return PreparationResult.retry("Crucible/Thaumatorium chunk is not loaded");
        }

        BlockEntity be = level.getBlockEntity(pos);
        boolean isCrucible = be instanceof CrucibleBlockEntity;
        boolean isThaumatorium = be instanceof ThaumatoriumBlockEntity;
        if (!isCrucible && !isThaumatorium) {
            return PreparationResult.fatal("Bound block is neither a Crucible nor a Thaumatorium");
        }

        Recipe<?> candidate = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(candidate instanceof CrucibleRecipe crucibleRecipe)) {
            return PreparationResult.fatal("Recipe is not a Crucible recipe: " + recipeId);
        }

        Optional<ResearchKey> requiredResearch = TcResearchHelper.requiredKey(crucibleRecipe);
        if (requiredResearch.isPresent()
                && !TcResearchHelper.isComplete(player, level.getServer(), player.getUUID(), requiredResearch.get())) {
            return PreparationResult.fatal(
                    "Player lacks required research: " + requiredResearch.get().serialized(),
                    Component.translatable(
                            "error.rs_integration.thaumcraft.missing_research",
                            TcResearchHelper.displayName(requiredResearch.get())));
        }

        Object rsNetwork = TcResearchHelper.resolveBoundRsNetwork(player, level.dimension(), pos);
        int waterBatchCap = MAX_INSTANT_BATCH;
        Map<AspectId, Integer> localAspects;

        if (isCrucible) {
            CrucibleBlockEntity crucible = (CrucibleBlockEntity) be;
            int waterCost = CrucibleApi.previewWaterCost(
                    level, pos, CrucibleWaterUse.CRAFT, crucibleRecipe.getId(), null)
                    .orElse(DEFAULT_CRUCIBLE_WATER_COST);
            if (!crucible.boiling() || crucible.water() < waterCost) {
                return PreparationResult.waiting(
                        "Crucible is not boiling or lacks water",
                        Component.translatable("error.rs_integration.thaumcraft.crucible_not_ready"));
            }
            if (waterCost > 0) {
                waterBatchCap = Math.min(MAX_INSTANT_BATCH, crucible.water() / waterCost);
            }
            localAspects = crucible.aspects();
        } else {
            ThaumatoriumBlockEntity thaumatorium = (ThaumatoriumBlockEntity) be;
            if (!thaumatorium.heated() || thaumatorium.poweredForDisplay()) {
                return PreparationResult.waiting(
                        "Thaumatorium is not heated or is redstone-paused",
                        Component.translatable("error.rs_integration.thaumcraft.thaumatorium_not_ready"));
            }
            localAspects = thaumatorium.essentia();
        }

        Map<AspectId, Long> availableEssentia = TcEssentiaProbe.scanAvailable(
                level, pos, ESSENTIA_SEARCH_RANGE, rsNetwork, localAspects);
        if (!TcEssentiaProbe.hasAll(availableEssentia, crucibleRecipe.aspects())) {
            Map<AspectId, Integer> missing = TcEssentiaProbe.missing(availableEssentia, crucibleRecipe.aspects());
            return PreparationResult.waiting(
                    "Insufficient Essentia for Crucible recipe: " + recipeId,
                    Component.translatable(
                            "error.rs_integration.thaumcraft.insufficient_essentia",
                            TcResearchHelper.formatMissingAspects(missing)));
        }

        int essentiaBatchCap = computeEssentiaBatchLimit(availableEssentia, crucibleRecipe.aspects(), MAX_INSTANT_BATCH);
        int batchCap = Math.max(1, Math.min(waterBatchCap, essentiaBatchCap));

        return initInternal(player, level, pos, crucibleRecipe, batchCap)
                ? PreparationResult.ready()
                : PreparationResult.fatal("Failed to initialize Crucible recipe: " + recipeId);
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
                                 CrucibleRecipe crucibleRecipe,
                                 int batchCap) {
        resetLocalState();
        List<IngredientSpec> specs = TcRecipeHandler.extractCrucibleIngredients(crucibleRecipe);
        if (specs == null || specs.isEmpty()) return false;

        this.dimension = level.dimension();
        this.machineDim = dimension.location();
        this.machineServer = player.server;
        this.machinePos = pos.immutable();
        this.ownerPlayerId = player.getUUID();
        this.recipe = crucibleRecipe;
        this.requiredMaterials = specs;
        this.singleExpectedOutput = crucibleRecipe.getResultItem(level.registryAccess()).copy();
        this.maxAffordableBatch = Math.max(1, batchCap);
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
        return executeCraft(player, materials, preparedExecutions());
    }

    private boolean executeCraft(@Nullable ServerPlayer player,
                                 List<ItemStack> materials,
                                 int executions) {
        ServerLevel level = resolveMachineLevel(player);
        if (level == null || machinePos == null || recipe == null || !level.isLoaded(machinePos)) {
            return false;
        }
        if (materials == null || materials.isEmpty()) return false;

        ItemStack catalyst = materials.get(0);
        if (catalyst == null || catalyst.isEmpty() || catalyst.getCount() < executions
                || !recipe.catalystMatches(catalyst)) {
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

        BlockEntity be = level.getBlockEntity(machinePos);
        Object rsNetwork = TcResearchHelper.resolveBoundRsNetwork(onlinePlayer, level.dimension(), machinePos);
        Map<AspectId, Integer> totalAspects = scaleAspectMap(recipe.aspects(), executions);
        ItemStack singleResult = recipe.getResultItem(level.registryAccess());
        if (singleResult.isEmpty()) return false;

        if (be instanceof CrucibleBlockEntity crucible) {
            int perCraftWater = CrucibleApi.previewWaterCost(
                    level, machinePos, CrucibleWaterUse.CRAFT, recipe.getId(), null)
                    .orElse(DEFAULT_CRUCIBLE_WATER_COST);
            int totalWater = (int) Math.min(Integer.MAX_VALUE, (long) Math.max(0, perCraftWater) * executions);
            if (!crucible.boiling() || crucible.water() < totalWater) {
                CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.crucible_not_ready");
                return false;
            }
            IFluidHandler fluidHandler = crucible.getCapability(ForgeCapabilities.FLUID_HANDLER, null)
                    .resolve().orElse(null);
            if (totalWater > 0) {
                if (fluidHandler == null
                        || fluidHandler.drain(totalWater, IFluidHandler.FluidAction.SIMULATE).getAmount() < totalWater) {
                    CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.crucible_not_ready");
                    return false;
                }
            }

            boolean paidEssentia = TcEssentiaProbe.consumeAll(
                    level, machinePos, ESSENTIA_SEARCH_RANGE, rsNetwork,
                    drained -> drained.forEach((aspect, amt) -> CrucibleApi.removeAspect(level, machinePos, aspect, amt)),
                    crucible.aspects(), totalAspects);
            if (!paidEssentia) {
                Map<AspectId, Long> avail = TcEssentiaProbe.scanAvailable(
                        level, machinePos, ESSENTIA_SEARCH_RANGE, rsNetwork, crucible.aspects());
                Map<AspectId, Integer> missing = TcEssentiaProbe.missing(avail, totalAspects);
                CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.insufficient_essentia",
                        TcResearchHelper.formatMissingAspects(missing));
                return false;
            }

            if (totalWater > 0 && fluidHandler != null) {
                fluidHandler.drain(totalWater, IFluidHandler.FluidAction.EXECUTE);
            }
            CrucibleApi.changedAndSync(level, machinePos);
        } else if (be instanceof ThaumatoriumBlockEntity thaumatorium) {
            if (!thaumatorium.heated() || thaumatorium.poweredForDisplay()) {
                CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.thaumatorium_not_ready");
                return false;
            }

            boolean paidEssentia = TcEssentiaProbe.consumeAll(
                    level, machinePos, ESSENTIA_SEARCH_RANGE, rsNetwork,
                    drained -> drained.forEach(thaumatorium::takeFromContainer),
                    thaumatorium.essentia(), totalAspects);
            if (!paidEssentia) {
                Map<AspectId, Long> avail = TcEssentiaProbe.scanAvailable(
                        level, machinePos, ESSENTIA_SEARCH_RANGE, rsNetwork, thaumatorium.essentia());
                Map<AspectId, Integer> missing = TcEssentiaProbe.missing(avail, totalAspects);
                CraftChatNotifier.sendError(onlinePlayer, "error.rs_integration.thaumcraft.insufficient_essentia",
                        TcResearchHelper.formatMissingAspects(missing));
                return false;
            }
            thaumatorium.setChanged();
            level.sendBlockUpdated(machinePos, thaumatorium.getBlockState(), thaumatorium.getBlockState(), 3);
        } else {
            return false;
        }

        if (catalyst.hasCraftingRemainingItem()) {
            ItemStack rem = catalyst.getCraftingRemainingItem();
            this.pendingCatalystRemainder = rem.isEmpty() ? ItemStack.EMPTY : scaledCopy(rem, executions);
        } else {
            this.pendingCatalystRemainder = ItemStack.EMPTY;
        }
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
        if (!pendingCatalystRemainder.isEmpty()) {
            returnPhysicalItem(player, pendingCatalystRemainder);
            pendingCatalystRemainder = ItemStack.EMPTY;
        }
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        resetLocalState();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        resetLocalState();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        resetLocalState();
        resetState();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        resetLocalState();
        resetState();
    }

    @Override
    public BlockPos getMachinePos() {
        return machinePos;
    }

    // ── Pure helpers ────────────────────────────────────────────

    static int computeEssentiaBatchLimit(Map<AspectId, Long> available,
                                         Map<AspectId, Integer> perCraft,
                                         int maxBatch) {
        int limit = Math.max(1, maxBatch);
        if (perCraft == null || perCraft.isEmpty()) return limit;
        for (Map.Entry<AspectId, Integer> entry : perCraft.entrySet()) {
            Integer need = entry.getValue();
            if (need == null || need <= 0) continue;
            long have = available == null ? 0L : Math.max(0L, available.getOrDefault(entry.getKey(), 0L));
            long batches = have / need;
            limit = (int) Math.min(limit, batches);
        }
        return Math.max(1, limit);
    }

    static Map<AspectId, Integer> scaleAspectMap(Map<AspectId, Integer> perCraft, int executions) {
        Map<AspectId, Integer> out = new LinkedHashMap<>();
        if (perCraft == null || perCraft.isEmpty()) return out;
        long mult = Math.max(1, executions);
        for (Map.Entry<AspectId, Integer> entry : perCraft.entrySet()) {
            Integer amt = entry.getValue();
            if (amt == null || amt <= 0) continue;
            out.put(entry.getKey(), (int) Math.min(Integer.MAX_VALUE, amt * mult));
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
        pendingResult = ItemStack.EMPTY;
        pendingCatalystRemainder = ItemStack.EMPTY;
        craftDone = false;
        resetInstantBatch();
    }
}
