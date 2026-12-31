package com.huanghuang.rsintegration.mods.thaumcraft;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery;
import com.huanghuang.rsintegration.crafting.service.OperationInputRecovery.Input;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import dev.tc4port.thaumcraft.api.aspect.AspectId;
import dev.tc4port.thaumcraft.api.machine.InfusionMatrixApi;
import dev.tc4port.thaumcraft.api.machine.InfusionRunState;
import dev.tc4port.thaumcraft.api.research.ResearchKey;
import dev.tc4port.thaumcraft.block.entity.InfusionMatrixBlockEntity;
import dev.tc4port.thaumcraft.recipe.InfusionRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Async batch delegate for Thaumcraft 4R's Infusion Altar ({@link InfusionMatrixBlockEntity}).
 *
 * <p>Places the central item on {@code matrixPos.below(2)} and each component on a distinct
 * surrounding pedestal ({@code #thaumcraft:infusion_pedestals}), invokes
 * {@link InfusionMatrixBlockEntity#startCrafting(net.minecraft.world.entity.player.Player)}
 * (zero wand Vis cost), polls {@link InfusionMatrixApi#state(Level, BlockPos)} until completion,
 * extracts the replaced central output + any component remainders on tracked pedestals, and
 * safely recovers surviving items via {@link OperationInputRecovery} on failure or cancel.</p>
 */
public final class TcInfusionBatchDelegate extends AbstractBatchDelegate {
    private static final int ESSENTIA_SEARCH_RANGE = 12;
    private static final long CRAFT_TIMEOUT_TICKS = 20L * 60L * 5L;

    private ResourceKey<Level> dimension;
    private BlockPos machinePos;
    private InfusionRecipe recipe;
    private ItemStack expectedOutput = ItemStack.EMPTY;
    private List<IngredientSpec> requiredMaterials = List.of();
    private TcInfusionPedestalLayout pedestalLayout;

    private final List<BlockPos> trackedPedestals = new ArrayList<>();
    private OperationInputRecovery inputRecovery = new OperationInputRecovery();
    private boolean craftStarted;
    private long craftStartTick;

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
            return PreparationResult.retry("Infusion Matrix chunk is not loaded");
        }

        BlockEntity be = level.getBlockEntity(pos);
        if (!(be instanceof InfusionMatrixBlockEntity matrix)) {
            return PreparationResult.fatal("Bound block is not an Infusion Matrix");
        }

        Recipe<?> candidate = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (!(candidate instanceof InfusionRecipe infusion) || infusion.result().isEmpty()) {
            return PreparationResult.fatal("Recipe is not a static Infusion recipe: " + recipeId);
        }

        Optional<ResearchKey> requiredResearch = TcResearchHelper.requiredKey(infusion);
        if (requiredResearch.isPresent()
                && !TcResearchHelper.isComplete(player, level.getServer(), player.getUUID(), requiredResearch.get())) {
            return PreparationResult.fatal(
                    "Player lacks required research: " + requiredResearch.get().serialized(),
                    Component.translatable(
                            "error.rs_integration.thaumcraft.missing_research",
                            TcResearchHelper.displayName(requiredResearch.get())));
        }

        if (!matrix.validLocation()) {
            return PreparationResult.fatal(
                    "Infusion Altar multiblock structure is invalid at " + pos.toShortString(),
                    Component.translatable("error.rs_integration.thaumcraft.infusion_not_ready"));
        }

        Optional<InfusionRunState> stateOpt = InfusionMatrixApi.state(level, pos);
        if (stateOpt.isEmpty() || !stateOpt.get().active()) {
            return PreparationResult.fatal(
                    "Infusion Matrix is not activated at " + pos.toShortString(),
                    Component.translatable("error.rs_integration.thaumcraft.infusion_not_ready"));
        }
        if (stateOpt.get().crafting()) {
            return PreparationResult.waiting(
                    "Infusion Matrix is currently busy",
                    Component.translatable("error.rs_integration.thaumcraft.infusion_busy"));
        }

        TcInfusionPedestalLayout layout = TcInfusionPedestalLayout.scan(level, pos);
        if (!layout.hasCentralPedestal()) {
            return PreparationResult.fatal(
                    "Infusion Altar is missing central pedestal at " + layout.centralPedestalPos().toShortString(),
                    Component.translatable("error.rs_integration.thaumcraft.infusion_not_ready"));
        }
        if (!TcInfusionPedestalLayout.readStack(level, layout.centralPedestalPos()).isEmpty()) {
            return PreparationResult.waiting(
                    "Infusion central pedestal is occupied",
                    Component.translatable("error.rs_integration.thaumcraft.infusion_busy"));
        }

        int requiredPedestals = infusion.pedestalComponents().size();
        int emptyPedestals = layout.emptySurroundingPedestals(level).size();
        if (emptyPedestals < requiredPedestals) {
            return PreparationResult.fatal(
                    "Insufficient empty surrounding pedestals: need " + requiredPedestals + ", found " + emptyPedestals,
                    Component.translatable(
                            "error.rs_integration.thaumcraft.infusion_insufficient_pedestals",
                            requiredPedestals, emptyPedestals));
        }

        if (!infusion.aspects().isEmpty()) {
            // InfusionMatrixBlockEntity pulls exclusively from physical EssentiaCapabilities.SOURCE
            // blocks in range 12; pass null for rsNetwork to prevent false-positive remote RS fluid counts.
            Map<AspectId, Long> available = TcEssentiaProbe.scanAvailable(
                    level, pos, ESSENTIA_SEARCH_RANGE, null, null);
            if (!TcEssentiaProbe.hasAll(available, infusion.aspects())) {
                Map<AspectId, Integer> missing = TcEssentiaProbe.missing(available, infusion.aspects());
                return PreparationResult.waiting(
                        "Insufficient Essentia for Infusion recipe: " + recipeId,
                        Component.translatable(
                                "error.rs_integration.thaumcraft.insufficient_essentia",
                                TcResearchHelper.formatMissingAspects(missing)));
            }
        }

        return initInternal(player, level, pos, infusion, layout)
                ? PreparationResult.ready()
                : PreparationResult.fatal("Failed to initialize Infusion Altar recipe: " + recipeId);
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
                                 InfusionRecipe infusion,
                                 TcInfusionPedestalLayout layout) {
        List<IngredientSpec> specs = TcRecipeHandler.extractInfusionIngredients(infusion);
        if (specs == null || specs.isEmpty()) return false;

        this.dimension = level.dimension();
        this.machineDim = dimension.location();
        this.machineServer = player.server;
        this.machinePos = pos.immutable();
        this.recipe = infusion;
        this.expectedOutput = infusion.result();
        this.requiredMaterials = specs;
        this.pedestalLayout = layout;
        this.trackedPedestals.clear();
        this.inputRecovery = new OperationInputRecovery();
        this.craftStarted = false;
        this.craftStartTick = 0L;
        return true;
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        // InfusionMatrixBlockEntity#startCrafting(Player) requires a non-null online Player
        // to start; once started, the infusion can run and settle cleanly even if offline.
        if (craftStarted) return true;
        return player != null && !player.hasDisconnected();
    }

    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(requiredMaterials);
    }

    @Nullable
    @Override
    public ItemStack getExpectedOutput() {
        return expectedOutput.isEmpty() ? null : expectedOutput.copy();
    }

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        return false;
    }

    @Override
    public boolean startPreparedOperation(@Nonnull ServerPlayer player,
                                          @Nonnull List<ItemStack> materials,
                                          @Nonnull ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        List<Input> ownedInputs = new ArrayList<>(materials.size());
        for (ItemStack mat : materials) {
            ownedInputs.add(inputRecovery.hold(mat));
        }

        ServerLevel level = resolveMachineLevel(player);
        if (level == null || machinePos == null || recipe == null
                || !level.isLoaded(machinePos) || player.hasDisconnected()) {
            recoverOwnedInputs(player);
            return false;
        }

        if (materials.size() != requiredMaterials.size()) {
            recoverOwnedInputs(player);
            return false;
        }

        BlockEntity be = level.getBlockEntity(machinePos);
        if (!(be instanceof InfusionMatrixBlockEntity matrix)
                || !matrix.validLocation()
                || !matrix.active()
                || matrix.crafting()) {
            recoverOwnedInputs(player);
            return false;
        }

        TcInfusionPedestalLayout freshLayout = TcInfusionPedestalLayout.scan(level, machinePos);
        this.pedestalLayout = freshLayout;
        BlockPos centralPos = freshLayout.centralPedestalPos();
        if (!freshLayout.hasCentralPedestal()
                || !TcInfusionPedestalLayout.readStack(level, centralPos).isEmpty()) {
            recoverOwnedInputs(player);
            return false;
        }

        int componentCount = materials.size() - 1;
        List<BlockPos> emptyPedestals = freshLayout.emptySurroundingPedestals(level);
        if (emptyPedestals.size() < componentCount) {
            CraftChatNotifier.sendError(player, "error.rs_integration.thaumcraft.infusion_insufficient_pedestals",
                    componentCount, emptyPedestals.size());
            recoverOwnedInputs(player);
            return false;
        }

        // Place central item first.
        BlockEntity centralBe = level.getBlockEntity(centralPos);
        if (centralBe == null || !TcInfusionPedestalLayout.placeSingleItem(level, centralPos, materials.get(0))) {
            recoverOwnedInputs(player);
            return false;
        }
        ownedInputs.get(0).place(
                centralBe,
                () -> TcInfusionPedestalLayout.readStack(level, centralPos),
                amount -> TcInfusionPedestalLayout.extractItem(level, centralPos));

        // Place surrounding pedestal components (1 item per pedestal).
        trackedPedestals.clear();
        for (int i = 0; i < componentCount; i++) {
            BlockPos pedPos = emptyPedestals.get(i);
            BlockEntity pedBe = level.getBlockEntity(pedPos);
            ItemStack compStack = materials.get(i + 1);
            if (pedBe == null || !TcInfusionPedestalLayout.placeSingleItem(level, pedPos, compStack)) {
                recoverOwnedInputs(player);
                return false;
            }
            ownedInputs.get(i + 1).place(
                    pedBe,
                    () -> TcInfusionPedestalLayout.readStack(level, pedPos),
                    amount -> TcInfusionPedestalLayout.extractItem(level, pedPos));
            trackedPedestals.add(pedPos);
        }

        boolean started = matrix.startCrafting(player);
        if (!started) {
            RsiCore.LOGGER.warn("[RSI-TC-Infusion] InfusionMatrix.startCrafting rejected recipe {} at {}",
                    recipe.getId(), machinePos);
            CraftChatNotifier.sendError(player, "error.rs_integration.thaumcraft.infusion_failed");
            recoverOwnedInputs(player);
            return false;
        }

        this.craftStarted = true;
        this.craftStartTick = level.getGameTime();
        forceMachineChunk(level, machinePos, true);
        markCraftStarted();
        return true;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        if (!(be instanceof InfusionMatrixBlockEntity)) {
            return failObservation("Infusion Matrix disappeared");
        }
        if (!craftStarted) {
            return failObservation("Infusion craft was not started");
        }

        Optional<InfusionRunState> stateOpt = InfusionMatrixApi.state(level, machinePos);
        if (stateOpt.isPresent() && stateOpt.get().crafting()) {
            long elapsed = level.getGameTime() - craftStartTick;
            if (elapsed > CRAFT_TIMEOUT_TICKS) {
                return failObservation("Infusion Altar craft timed out");
            }
            return workingObservation();
        }

        // Matrix stopped crafting: verify the central pedestal now holds the expected output.
        BlockPos centralPos = pedestalLayout != null
                ? pedestalLayout.centralPedestalPos()
                : machinePos.offset(0, TcInfusionPedestalLayout.CENTRAL_Y_OFFSET, 0);
        if (!level.isLoaded(centralPos)) {
            return failObservation("Infusion central pedestal chunk unloaded");
        }
        ItemStack centralStack = TcInfusionPedestalLayout.readStack(level, centralPos);
        if (matchesExpectedOutput(centralStack)) {
            return doneObservation();
        }
        return failObservation("Infusion finished without expected output on central pedestal");
    }

    @Override
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        if (!craftStarted || !(be instanceof InfusionMatrixBlockEntity)) return false;
        Optional<InfusionRunState> stateOpt = InfusionMatrixApi.state(level, machinePos);
        if (stateOpt.isPresent() && stateOpt.get().crafting()) return false;
        BlockPos centralPos = pedestalLayout != null
                ? pedestalLayout.centralPedestalPos()
                : machinePos.offset(0, TcInfusionPedestalLayout.CENTRAL_Y_OFFSET, 0);
        return level.isLoaded(centralPos) && matchesExpectedOutput(TcInfusionPedestalLayout.readStack(level, centralPos));
    }

    @Override
    public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(@Nonnull ServerPlayer player) {
        ServerLevel level = resolveMachineLevel(player);
        if (level == null || machinePos == null) return ItemStack.EMPTY;

        BlockPos centralPos = pedestalLayout != null
                ? pedestalLayout.centralPedestalPos()
                : machinePos.offset(0, TcInfusionPedestalLayout.CENTRAL_Y_OFFSET, 0);
        ItemStack result = TcInfusionPedestalLayout.extractItem(level, centralPos);

        // Return any retained/transformed component remainders left on tracked pedestals.
        for (BlockPos pedPos : List.copyOf(trackedPedestals)) {
            if (!level.isLoaded(pedPos)) continue;
            ItemStack remainder = TcInfusionPedestalLayout.extractItem(level, pedPos);
            if (!remainder.isEmpty()) {
                returnPhysicalItem(player, remainder);
            }
        }
        trackedPedestals.clear();
        inputRecovery.release();
        releaseMachineChunk();
        return result;
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        recoverOwnedInputs(player);
        releaseMachineChunk();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        recoverOwnedInputs(player);
        releaseMachineChunk();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        recoverOwnedInputs(player);
        releaseMachineChunk();
    }

    private void recoverOwnedInputs(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(inputRecovery.recover(resolveMachineLevel(player)), player);
        trackedPedestals.clear();
        craftStarted = false;
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        inputRecovery.release();
        trackedPedestals.clear();
        craftStarted = false;
        releaseMachineChunk();
        resetState();
    }

    @Nonnull
    @Override
    public BlockPos getMachinePos() {
        return machinePos;
    }

    @Nullable
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        List<BlockPos> offsets = pedestalLayout != null ? pedestalLayout.supportOffsets() : List.of();
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.MACHINE_SLOT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.MACHINE_LOCAL,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                offsets);
    }

    private boolean matchesExpectedOutput(ItemStack actual) {
        if (actual == null || actual.isEmpty() || expectedOutput.isEmpty()) return false;
        return expectedOutput.hasTag()
                ? ItemStack.isSameItemSameTags(actual, expectedOutput)
                : ItemStack.isSameItem(actual, expectedOutput);
    }
}
