package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoints;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.CraftPacketUtils;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.DrivenMachineDelegate;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.reflection.probes.EmbersReflection;
import com.huanghuang.rsintegration.util.Reflect;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

public final class EreAlchemyInferDelegate
extends DrivenMachineDelegate {
    @Override
    public MaterialPlan materialPlan() {
        return firstAttemptMaterials == null ? MaterialPlan.privateExtraction() : firstAttemptMaterials;
    }

    private static final int MINIMAX_THRESHOLD = 1024;
    private static final int MAX_COMBINATIONS = 50000;
    private ServerLevel level;
    private BlockPos machinePos;
    private Object recipe;
    private List<Ingredient> aspects;
    private List<Ingredient> inputs;
    private int aspectsSize;
    private int inputsSize;
    private Object tablet;
    private List<EreAlchemyBatchDelegate.PedestalInfo> pedestals;
    @Nullable
    private ServerPlayer player;
    @Nullable
    private EreAlchemyLock.Lease lockLease;
    private Phase phase = Phase.INIT;
    private List<int[]> allCombinations;
    private List<int[]> candidates;
    private int[] currentGuess;
    private int attemptCount;
    private int consecutiveZeroBlackPins;
    private int waitStartTick;
    private long emberWaitDeadline;
    private ItemStack successResult = ItemStack.EMPTY;
    private boolean succeeded;
    private MaterialPlan firstAttemptMaterials;
    private int[] aspectEquivClasses;
    private final List<ItemStack> retainedAspects = new ArrayList<>();

    private void saveProgress(UUID playerId) {
        if (this.level == null || this.recipe == null || playerId == null) {
            return;
        }
        ResourceLocation rid = ((Recipe<?>) this.recipe).getId();
        if (rid == null) {
            return;
        }
        EreAlchemyProgressSavedData.get(this.level).putProgress(
                playerId,
                rid.toString(),
                new EreAlchemyProgressSavedData.Progress(
                        this.candidates,
                        this.currentGuess,
                        this.attemptCount,
                        this.consecutiveZeroBlackPins,
                        this.aspectsSize,
                        this.inputsSize));
        RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Saved progress for {}: {} candidates, {} attempts", (Object)rid, (Object)this.candidates.size(), (Object)this.attemptCount);
    }

    private void clearSavedProgress() {
        if (this.level == null || this.player == null || this.recipe == null) return;
        ResourceLocation rid = ((Recipe<?>) this.recipe).getId();
        if (rid != null) {
            EreAlchemyProgressSavedData.get(this.level).removeProgress(
                    this.player.getUUID(), rid.toString());
        }
    }

    /**
     * 猜配方会读取并回写同一玩家/同一配方的候选集与尝试进度；两个 worker
     * 同时猜会互相覆盖。这里显式声明为推断类副作用，由策略层拒绝并行。
     */
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return new BatchConcurrencyCapabilities(
                BatchConcurrencyCapabilities.MaterialOwnership.CHAIN_RESERVED,
                BatchConcurrencyCapabilities.OutputOwnership.DELEGATE_RESULT,
                BatchConcurrencyCapabilities.CleanupContract.SEPARABLE_OFFLINE,
                BatchConcurrencyCapabilities.SideEffects.INFER,
                BatchConcurrencyCapabilities.PreparationContract.RETRY_SAFE,
                List.of());
    }

    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId, @Nullable ResourceLocation dim, BlockPos pos) {
        if (!EmbersReflection.isAvailable()) {
            player.sendSystemMessage(Component.translatable("rsi.batch.error.mod_missing", "Embers"));
            return false;
        }
        this.player = player;
        ServerLevel lvl = CraftPacketUtils.resolveLevel((MinecraftServer)player.server, (ResourceLocation)dim, (ServerPlayer)player);
        if (lvl == null) {
            player.sendSystemMessage(Component.translatable("rsi.generic.error.dim_not_found"));
            return false;
        }
        this.level = lvl;
        this.machinePos = pos;
        if (!lvl.hasChunkAt(pos)) {
            player.sendSystemMessage(Component.translatable("rsi.error.chunk_unloaded"));
            return false;
        }
        if (!EreAlchemyBatchDelegate.isAlchemyTabletBlock(lvl, pos)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] No Alchemy Tablet block at {}", pos);
            player.sendSystemMessage(Component.translatable("rsi.embers.error.not_tablet"));
            return false;
        }
        BlockEntity be = lvl.getBlockEntity(pos);
        if (!EreAlchemyBatchDelegate.isAlchemyTabletBlockEntity(be)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Alchemy Tablet block found at {}, but its block entity is unavailable", pos);
            player.sendSystemMessage(Component.translatable("rsi.embers.error.tablet_data_unavailable"));
            return false;
        }
        this.tablet = be;
        Recipe r = lvl.getRecipeManager().byKey(recipeId).orElse(null);
        if (r == null || !EmbersReflection.alchemyRecipeClass.isInstance(r)) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Recipe {} is not an AlchemyRecipe", (Object)recipeId);
            player.sendSystemMessage(Component.translatable("rsi.embers.error.not_alchemy_recipe", recipeId.toString()));
            return false;
        }
        this.recipe = r;
        this.aspects = EreAlchemyInferDelegate.readIngredientList(this.recipe, "aspects");
        this.inputs = EreAlchemyInferDelegate.readIngredientList(this.recipe, "inputs");
        if (this.aspects == null || this.inputs == null || this.aspects.isEmpty() || this.inputs.isEmpty()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Cannot read aspects/inputs for {}", (Object)recipeId);
            player.sendSystemMessage(Component.translatable("rsi.embers.error.cannot_read_fields"));
            return false;
        }
        this.aspectsSize = this.aspects.size();
        this.inputsSize = this.inputs.size();
        this.aspectEquivClasses = computeAspectEquivClasses(this.aspects);
        this.pedestals = EreAlchemyBatchDelegate.scanPedestals((Level)lvl, pos);
        if (this.pedestals.size() < this.inputsSize) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Need {} pedestals, found {}", (Object)this.inputsSize, (Object)this.pedestals.size());
            player.sendSystemMessage(Component.translatable("rsi.embers.error.pedestals_insufficient", this.inputsSize, this.pedestals.size()));
            return false;
        }
        if (storageEndpoint() == null) {
            setStorageEndpoint(CraftStorageEndpoints.resolveDefault((ServerPlayer)player).orElse(null));
        }
        EreAlchemyBatchDelegate.recycleBlockingItems(lvl, pos, this.pedestals, player, storageEndpoint());
        for (EreAlchemyBatchDelegate.PedestalInfo p : this.pedestals) {
            ItemStack bottomStack;
            Object bottomInv;
            ItemStack topStack;
            Object topInv = Reflect.getField((Object)p.be(), "inventory").orElse(null);
            if (topInv != null && !(topStack = Reflect.invoke(topInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY)).isEmpty()) {
                RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Pedestal top at {} still occupied after recycle: {}", (Object)p.pos(), (Object)topStack.getHoverName().getString());
                player.sendSystemMessage(Component.translatable(
                        "rsi.embers.error.pedestal_top_occupied",
                        p.pos().toShortString(), topStack.getHoverName().getString()));
                return false;
            }
            BlockEntity bottomBE = lvl.getBlockEntity(p.pos().below());
            if (bottomBE == null || !EmbersReflection.alchemyPedestalBEClass.isInstance(bottomBE)) {
                String reason = bottomBE == null ? "missing block entity" : "type=" + bottomBE.getClass().getSimpleName();
                RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Pedestal bottom at {} missing or invalid ({})", (Object)p.pos().below(), (Object)reason);
                player.sendSystemMessage(Component.translatable(
                        "rsi.embers.error.pedestal_bottom_invalid",
                        p.pos().below().toShortString(), reason));
                return false;
            }
            if (bottomBE.isRemoved()) {
                RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Pedestal bottom at {} isRemoved=true but BE type valid \u2014 ignoring spurious flag", (Object)p.pos().below());
            }
            if ((bottomInv = Reflect.getField((Object)bottomBE, "inventory").orElse(null)) == null || (bottomStack = Reflect.invoke(bottomInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY)).isEmpty()) continue;
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Pedestal bottom at {} still occupied after recycle: {}", (Object)p.pos().below(), (Object)bottomStack.getHoverName().getString());
            player.sendSystemMessage(Component.translatable(
                    "rsi.embers.error.pedestal_bottom_occupied",
                    p.pos().below().toShortString(), bottomStack.getHoverName().getString()));
            return false;
        }
        KnownCodeSavedData codes = KnownCodeSavedData.get(player.serverLevel());
        codes.setWorldSeed(lvl.getSeed());
        int[] known = codes.getCode(recipeId.toString());
        if (known != null && known.length == this.inputsSize
                && Arrays.stream(known).allMatch(index -> index >= 0 && index < this.aspectsSize)) {
            this.allCombinations = List.of(known);
            this.candidates = new ArrayList<>(this.allCombinations);
            this.currentGuess = known.clone();
        } else {
            long total = pow(this.aspectsSize, this.inputsSize);
            if (total > MAX_COMBINATIONS) {
                RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] {} combinations exceeds limit {}", total, MAX_COMBINATIONS);
                player.sendSystemMessage(Component.translatable(
                        "rsi.embers.error.too_many_combos", total, MAX_COMBINATIONS));
                return false;
            }
            this.restoreInferenceProgress(player, recipeId);
        }
        this.succeeded = false;
        this.phase = Phase.INIT;
        this.buildFirstAttemptSpecs();
        this.lockLease = EreAlchemyLock.tryAcquire(lvl.dimension(), (BlockPos)pos, player.getUUID());
        if (this.lockLease == null) {
            return false;
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Init OK: recipe={} aspects={} inputs={} combos={} firstGuess={}", (Object)recipeId, (Object)this.aspectsSize, (Object)this.inputsSize, (Object)this.allCombinations.size(), (Object)Arrays.toString(this.currentGuess));
        player.displayClientMessage(Component.translatable("rsi.embers.infer.started", this.allCombinations.size(), RSIntegrationConfig.EMBERS_INFER_MAX_ATTEMPTS.get()), true);
        return true;
    }

    private void restoreInferenceProgress(ServerPlayer player, ResourceLocation recipeId) {
        this.generateAllCombinations();
        EreAlchemyProgressSavedData progressData = EreAlchemyProgressSavedData.get(this.level);
        EreAlchemyProgressSavedData.Progress saved = progressData.getProgress(
                player.getUUID(), recipeId.toString());
        if (saved != null && saved.aspectsSize() == this.aspectsSize && saved.inputsSize() == this.inputsSize) {
            this.candidates = new ArrayList<>(saved.candidates());
            this.currentGuess = saved.currentGuess();
            this.attemptCount = saved.attemptCount();
            this.consecutiveZeroBlackPins = saved.consecutiveZeroBlackPins();
            RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Restored progress for {}: {} candidates remain, {} attempts so far", (Object)recipeId, (Object)this.candidates.size(), (Object)this.attemptCount);
        } else {
            if (saved != null) {
                RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Saved progress mismatch (aspects/inputs size changed), discarding");
                progressData.removeProgress(player.getUUID(), recipeId.toString());
            }
            this.candidates = new ArrayList<>(this.allCombinations);
            this.currentGuess = this.selectInitialGuess();
            this.attemptCount = 0;
            this.consecutiveZeroBlackPins = 0;
        }
    }

    public boolean startSingleOperation(ServerPlayer player) {
        return false;
    }

    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials, ExtractionLedger sharedLedger) {
        ItemStack outputStack;
        BlockEntity current;
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (this.tablet == null || this.pedestals == null || this.currentGuess == null) {
            return false;
        }
        if (this.machinePos != null && this.level != null && this.level.isLoaded(this.machinePos) && ((current = this.level.getBlockEntity(this.machinePos)) == null || current.isRemoved())) {
            player.sendSystemMessage(Component.translatable("rsi.error.machine_missing"));
            if (this.ledger != null && this.ledger.isCommitted()) {
                this.ledger.refundCommittedToEndpoint(storageEndpoint(), player);
            }
            return false;
        }
        Object outHandler = Reflect.getField((Object)this.tablet, "outputHandler").orElse(null);
        if (outHandler != null && !(outputStack = Reflect.invoke(outHandler, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY)).isEmpty()) {
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Tablet output slot not empty");
            player.sendSystemMessage(Component.translatable("rsi.embers.error.tablet_output_occupied"));
            return false;
        }
        if (!this.placeMaterialsAndSpark(materials)) {
            return false;
        }
        ++this.attemptCount;
        this.waitStartTick = this.level.getServer().getTickCount();
        // 后续试错只申请补料，不回滚任务已提交的整批材料。
        RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Attempt {} started: guess={}", (Object)this.attemptCount, (Object)Arrays.toString(this.currentGuess));
        return true;
    }

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (this.phase == Phase.DONE_SUCCESS || this.phase == Phase.DONE_FAILED) {
            warnOnce("already_done", "[RSI-Embers-Infer] isMachineCraftFinished: already done, phase={}", this.phase);
            return true;
        }
        if (this.phase == Phase.INIT) {
            return false;
        }
        if (this.phase == Phase.WAITING_FOR_EMBER) {
            EmbersBeamCannonIgnition.Result ignition = EmbersBeamCannonIgnition.ignite(
                    level, this.machinePos, be);
            if (ignition == EmbersBeamCannonIgnition.Result.STARTED) {
                this.phase = Phase.PLACED;
                this.waitStartTick = level.getServer().getTickCount();
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-Embers-Infer] Beam Cannon reached 1000 Ember; attempt {} started",
                        this.attemptCount);
                return false;
            }
            if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
                if (level.getGameTime() < this.emberWaitDeadline) {
                    return false;
                }
                if (this.player != null) {
                    this.player.sendSystemMessage(Component.translatable(ignition.translationKey()));
                }
                warnOnce("ember_wait_timeout",
                        "[RSI-Embers-Infer] Beam Cannon still below 1000 Ember after 10 seconds");
            } else {
                if (this.player != null) {
                    this.player.sendSystemMessage(Component.translatable(ignition.translationKey()));
                }
                warnOnce("ember_wait_failed",
                        "[RSI-Embers-Infer] Beam Cannon ignition failed while waiting: {}", ignition);
            }
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        if (this.phase == Phase.PLACED || this.phase == Phase.WAITING) {
            var progressOpt = Reflect.getIntField(this.tablet, "progress");
            int progress = progressOpt.orElse(-999);
            int elapsed = level.getServer().getTickCount() - this.waitStartTick;
            warnOnce("progress_poll", "[RSI-Embers-Infer] isMachineCraftFinished: progressOpt={} progress={} elapsed={} waitStart={} tickNow={} phase={}",
                    progressOpt, progress, elapsed,
                    this.waitStartTick, level.getServer().getTickCount(),
                    this.phase);
            if (progress > 0) {
                this.phase = Phase.WAITING;
                return false;
            }
            if (elapsed < 10) {
                return false;
            }
            ItemStack result = this.findResultAnywhere();
            if (result.isEmpty()) {
                if (elapsed > (Integer)RSIntegrationConfig.EMBERS_PROGRESS_TIMEOUT_TICKS.get()) {
                    warnOnce("progress_timeout", "[RSI-Embers-Infer] Timeout waiting for alchemy result");
                    this.phase = Phase.DONE_FAILED;
                    return true;
                }
                return false;
            }
            warnOnce("result_found", "[RSI-Embers-Infer] isMachineCraftFinished: found result={} calling processResult",
                    result.getHoverName().getString());
            return this.processResult(result);
        }
        warnOnce("unexpected_phase", "[RSI-Embers-Infer] isMachineCraftFinished: unexpected phase={}", this.phase);
        return false;
    }

    private ItemStack findResultAnywhere() {
        ItemStack r;
        Object binInv;
        ItemStack r2;
        Object outHandler = Reflect.getField((Object)this.tablet, "outputHandler").orElse(null);
        if (outHandler != null && !(r2 = Reflect.invoke(outHandler, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY)).isEmpty()) {
            return r2;
        }
        BlockPos below = this.machinePos.below();
        if (!this.level.isLoaded(below)) return ItemStack.EMPTY;
        BlockEntity be = this.level.getBlockEntity(below);
        if (EmbersReflection.ibinClass != null && be != null && EmbersReflection.ibinClass.isInstance(be) && (binInv = Reflect.invoke((Object)be, "getInventory").orElse(null)) != null && !(r = Reflect.invoke(binInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY)).isEmpty()) {
            return r;
        }
        return ItemStack.EMPTY;
    }

    private ItemStack extractTabletOrBinResult() {
        Object outHandler = Reflect.getField((Object)this.tablet, "outputHandler").orElse(null);
        if (outHandler != null) {
            ItemStack removed = Reflect.invoke(outHandler, "extractItem", 0, 64, false)
                    .map(o -> (ItemStack)o).orElse(ItemStack.EMPTY);
            if (!removed.isEmpty()) {
                ((BlockEntity) this.tablet).setChanged();
                return removed;
            }
        }
        BlockPos below = this.machinePos.below();
        if (!this.level.isLoaded(below)) return ItemStack.EMPTY;
        BlockEntity be = this.level.getBlockEntity(below);
        if (EmbersReflection.ibinClass == null || be == null
                || !EmbersReflection.ibinClass.isInstance(be)) return ItemStack.EMPTY;
        Object binInv = Reflect.invoke(be, "getInventory").orElse(null);
        if (binInv == null) return ItemStack.EMPTY;
        ItemStack removed = Reflect.invoke(binInv, "extractItem", 0, 64, false)
                .map(o -> (ItemStack)o).orElse(ItemStack.EMPTY);
        if (!removed.isEmpty()) be.setChanged();
        return removed;
    }

    private boolean processResult(ItemStack result) {
        int maxAttempts;
        boolean isSuccess;
        ItemStack expectedOutput = this.getRecipeOutput();
        boolean bl = isSuccess = !expectedOutput.isEmpty() && ItemStack.isSameItem((ItemStack)result, (ItemStack)expectedOutput);
        if (isSuccess) {
            this.successResult = result.copy();
            this.succeeded = true;
            this.phase = Phase.DONE_SUCCESS;
            int[] codeIndices = (int[])this.currentGuess.clone();
            ResourceLocation rid = ((Recipe<?>) this.recipe).getId();
            if (rid != null) {
                KnownCodeSavedData codes = KnownCodeSavedData.get(
                        this.player == null ? this.level : this.player.serverLevel());
                codes.setWorldSeed(this.level.getSeed());
                codes.putCode(rid.toString(), codeIndices);
            }
            this.clearSavedProgress();
            RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] SUCCESS after {} attempts: code={}", (Object)this.attemptCount, (Object)Arrays.toString(codeIndices));
            if (this.player != null) {
                this.player.displayClientMessage(Component.translatable("rsi.embers.infer.success", this.attemptCount), true);
            }
            return true;
        }
        int blackPins = 0;
        int whitePins = 0;
        CompoundTag nbt = result.getTag();
        if (nbt != null) {
            blackPins = nbt.getInt("blackPins");
            whitePins = nbt.getInt("whitePins");
        }
        RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Attempt {} FAIL: blackPins={} whitePins={} guess={}", (Object)this.attemptCount, (Object)blackPins, (Object)whitePins, (Object)Arrays.toString(this.currentGuess));
        if (this.player != null) {
            this.player.displayClientMessage(Component.translatable("rsi.embers.infer.progress", this.attemptCount, blackPins, whitePins, this.candidates.size()), true);
        }
        // Consume the observed failure from whichever output location Embers
        // used. IBin is checked by findResultAnywhere(), so leaving its item
        // there would make every tick process the same failure again and
        // repeatedly refund the next attempt's materials.
        this.extractTabletOrBinResult();
        if (blackPins == 0) {
            ++this.consecutiveZeroBlackPins;
            int zeroLimit = (Integer)RSIntegrationConfig.EMBERS_INFER_ZERO_BLACK_LIMIT.get();
            if (this.consecutiveZeroBlackPins >= zeroLimit) {
                warnOnce("zero_black_pin_limit", "[RSI-Embers-Infer] {} consecutive 0-blackPin, aborting", (Object)this.consecutiveZeroBlackPins);
                if (this.player != null) {
                    this.player.displayClientMessage(Component.translatable("rsi.embers.infer.failed_zero_black", zeroLimit), true);
                }
                this.clearAndRefundSurvivors();
                this.clearSavedProgress();
                this.phase = Phase.DONE_FAILED;
                return true;
            }
        } else {
            this.consecutiveZeroBlackPins = 0;
        }
        if (this.attemptCount >= (maxAttempts = ((Integer)RSIntegrationConfig.EMBERS_INFER_MAX_ATTEMPTS.get()).intValue())) {
            warnOnce("max_attempts_reached", "[RSI-Embers-Infer] Max attempts {} reached", (Object)maxAttempts);
            if (this.player != null) {
                this.player.displayClientMessage(Component.translatable("rsi.embers.infer.failed_max", maxAttempts), true);
            }
            this.clearAndRefundSurvivors();
            this.clearSavedProgress();
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        this.clearAndRefundSurvivors();
        this.filterCandidates(blackPins, whitePins);
        if (this.candidates.isEmpty()) {
            warnOnce("no_candidates_remain", "[RSI-Embers-Infer] No candidates remain after filtering (black={} white={} guess={})",
                    blackPins, whitePins, Arrays.toString(this.currentGuess));
            if (this.player != null) {
                this.player.displayClientMessage(Component.translatable("rsi.embers.infer.failed_no_candidates"), true);
            }
            this.clearAndRefundSurvivors();
            this.clearSavedProgress();
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        this.currentGuess = this.candidates.size() == 1 ? this.candidates.get(0) : this.selectNextGuess();
        if (this.currentGuess == null) {
            this.clearAndRefundSurvivors();
            this.clearSavedProgress();
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        // Save progress BEFORE extractAndSparkNext so attemptCount reflects the
        // number of completed attempts, not the one about to start.  When this
        // state is later restored, startPreparedOperation will ++attemptCount
        // exactly once for the replayed attempt (no double-count).
        if (this.player != null) {
            this.saveProgress(this.player.getUUID());
        }
        if (!this.extractAndSparkNext()) {
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        return false;
    }

    @Override
    public void releasePreparationResources() {
        releaseAlchemyLease();
    }

    private void releaseAlchemyLease() {
        if (this.lockLease == null) return;
        EreAlchemyLock.release(this.lockLease);
        this.lockLease = null;
    }

    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (this.succeeded && !this.successResult.isEmpty()) {
            ItemStack visible = findResultAnywhere();
            ItemStack out = ItemStack.isSameItemSameTags(visible, successResult)
                    ? extractTabletOrBinResult() : ItemStack.EMPTY;
            successResult = ItemStack.EMPTY;
            this.clearAndRefundSurvivors(!out.isEmpty());
            return out;
        }
        return ItemStack.EMPTY;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        releaseAlchemyLease();
        this.clearAndRefundSurvivors();
    }

    @Override
    public boolean transferReusableMaterialsTo(@NotNull IBatchDelegate successor) {
        if (!(successor instanceof EreAlchemyInferDelegate next)
                || this.recipe != next.recipe || this.level != next.level
                || this.machinePos == null || !this.machinePos.equals(next.machinePos)
                || next.firstAttemptMaterials == null || !next.retainedAspects.isEmpty()) return false;
        List<MaterialPlan.Entry> aspects = next.firstAttemptMaterials.supplementalEntries();
        if (this.retainedAspects.size() != aspects.size()) return false;
        for (int i = 0; i < aspects.size(); i++) {
            ItemStack stack = this.retainedAspects.get(i);
            if (stack.getCount() != 1 || !aspects.get(i).spec().ingredient().test(stack)) return false;
        }
        next.retainedAspects.addAll(this.retainedAspects);
        this.retainedAspects.clear();
        return true;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@NotNull ServerPlayer player) {
        return drainRetainedAspects();
    }

    private List<ItemStack> drainRetainedAspects() {
        List<ItemStack> actual = List.copyOf(this.retainedAspects);
        this.retainedAspects.clear();
        return actual;
    }

    @Override
    public void releaseReusableMaterials(@NotNull ServerPlayer player) {
        refundStacks(player, collectReusableMaterials(player));
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        refundStacks(player != null ? player : this.player, drainRetainedAspects());
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        clearUnavailableMachineState(player);
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (this.recipe == null || this.level == null) return null;
        ItemStack output = getRecipeOutput();
        return output.isEmpty() ? null : new ExpectedProduction(output, output.getCount());
    }

    public void cleanup(@NotNull ServerPlayer player) {
        releaseAlchemyLease();
    }

    public BlockPos getMachinePos() {
        return this.machinePos != null ? this.machinePos : BlockPos.ZERO;
    }

    private void generateAllCombinations() {
        this.allCombinations = new ArrayList<int[]>();
        int[] buf = new int[this.inputsSize];
        this.generateRecursive(0, buf);
    }

    private void generateRecursive(int pos, int[] buf) {
        if (pos == this.inputsSize) {
            this.allCombinations.add((int[])buf.clone());
            return;
        }
        int a = 0;
        while (a < this.aspectsSize) {
            buf[pos] = a++;
            this.generateRecursive(pos + 1, buf);
        }
    }

    private int[] selectInitialGuess() {
        int[] guess = new int[this.inputsSize];
        for (int i = 0; i < this.inputsSize; ++i) {
            guess[i] = i % this.aspectsSize;
        }
        EreAlchemyInferDelegate.shuffle(guess);
        return guess;
    }

    private int[] selectNextGuess() {
        if (this.candidates.size() > 1024) {
            return this.candidates.get(new Random().nextInt(this.candidates.size()));
        }
        return this.selectMinimax();
    }

    private int[] selectMinimax() {
        int bestScore = Integer.MAX_VALUE;
        int[] bestCandidate = null;
        for (int[] c : this.candidates) {
            HashMap<Long, Integer> partitions = new HashMap<Long, Integer>();
            for (int[] r : this.candidates) {
                MatchStats s = matchStats(c, r);
                long key = (long)s.correct << 32 | (long)s.valueOnly & 0xFFFFFFFFL;
                partitions.merge(key, 1, Integer::sum);
            }
            int worst = 0;
            Iterator iterator = partitions.values().iterator();
            while (iterator.hasNext()) {
                int v = (Integer)iterator.next();
                if (v <= worst) continue;
                worst = v;
            }
            if (worst >= bestScore) continue;
            bestScore = worst;
            bestCandidate = c;
            if (bestScore != 1) continue;
            break;
        }
        return bestCandidate;
    }

    private MatchStats matchStats(int[] guess, int[] target) {
        int correct = 0;
        int valueOnly = 0;
        boolean[] gu = new boolean[guess.length];
        boolean[] tu = new boolean[target.length];
        for (int i = 0; i < guess.length; i++) {
            if (aspectEquivClasses[guess[i]] == aspectEquivClasses[target[i]]) {
                correct++;
                tu[i] = true;
                gu[i] = true;
            }
        }
        outer: for (int i = 0; i < guess.length; i++) {
            if (gu[i]) continue;
            for (int j = 0; j < target.length; j++) {
                if (tu[j]) continue;
                if (aspectEquivClasses[guess[i]] == aspectEquivClasses[target[j]]) {
                    valueOnly++;
                    tu[j] = true;
                    continue outer;
                }
            }
        }
        return new MatchStats(correct, valueOnly);
    }

    private static int[] computeAspectEquivClasses(List<Ingredient> aspects) {
        int n = aspects.size();
        int[] equiv = new int[n];
        int nextClass = 0;
        for (int i = 0; i < n; i++) {
            boolean found = false;
            for (int j = 0; j < i; j++) {
                if (areIngredientsCompatible(aspects.get(i), aspects.get(j))) {
                    equiv[i] = equiv[j];
                    found = true;
                    break;
                }
            }
            if (!found) {
                equiv[i] = nextClass++;
            }
        }
        return equiv;
    }

    private static boolean areIngredientsCompatible(Ingredient a, Ingredient b) {
        ItemStack[] itemsA = a.getItems();
        ItemStack[] itemsB = b.getItems();
        if (itemsA.length == 0 || itemsB.length == 0) return false;
        return ItemStack.isSameItem(itemsA[0], itemsB[0]);
    }

    private void filterCandidates(int blackPins, int whitePins) {
        ArrayList<int[]> filtered = new ArrayList<int[]>();
        for (int[] c : this.candidates) {
            MatchStats s = matchStats(this.currentGuess, c);
            if (s.correct != blackPins || s.valueOnly != whitePins) continue;
            filtered.add(c);
        }
        int before = this.candidates.size();
        this.candidates = filtered;
        RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Filtered {}->{} (black={} white={})", (Object)before, (Object)this.candidates.size(), (Object)blackPins, (Object)whitePins);
    }

    private void buildFirstAttemptSpecs() {
        Ingredient tabletIng = Reflect.getField((Object)this.recipe, "tablet")
                .filter(Ingredient.class::isInstance).map(Ingredient.class::cast).orElse(null);
        List<Ingredient> guessedAspects = new ArrayList<>(this.inputsSize);
        for (int i = 0; i < this.inputsSize; ++i) {
            guessedAspects.add(this.aspects.get(this.currentGuess[i]));
        }
        this.firstAttemptMaterials = EreAlchemyMaterials.createInference(
                tabletIng, guessedAspects, this.inputs);
    }

    private boolean placeMaterialsAndSpark(List<ItemStack> materials) {
        boolean hasTablet = Reflect.getField((Object)this.recipe, "tablet").map(o -> (Ingredient)o).orElse(null) != null;
        int expectedCount = (hasTablet ? 1 : 0) + 2 * this.inputsSize;
        if (materials.size() < expectedCount) {
            RSIntegrationMod.LOGGER.error("[RSI-Embers-Infer] Material count mismatch: expected >= {}, got {}", (Object)expectedCount, (Object)materials.size());
            if (this.player != null) {
                this.player.sendSystemMessage(Component.translatable("rsi.embers.error.bottom_pedestal_missing"));
            }
            return false;
        }
        boolean reuseAspects = !this.retainedAspects.isEmpty();
        if (reuseAspects && this.retainedAspects.size() != this.inputsSize) return false;
        int idx = 0;
        try {
            Object tabletInv = Reflect.getField((Object)this.tablet, "inventory").orElse(null);
            if (hasTablet && tabletInv != null) {
                Reflect.invoke(tabletInv, "setStackInSlot", 0, materials.get(idx++));
            }
            ((BlockEntity) this.tablet).setChanged();
            for (int i = 0; i < this.inputsSize; ++i) {
                EreAlchemyBatchDelegate.PedestalInfo pi = this.pedestals.get(i);
                BlockPos bottomPos = pi.pos().below();
                BlockEntity be = this.level.isLoaded(bottomPos) ? this.level.getBlockEntity(bottomPos) : null;
                if (be != null && EmbersReflection.alchemyPedestalBEClass != null && EmbersReflection.alchemyPedestalBEClass.isInstance(be)) {
                    Object bottomInv = Reflect.getField((Object)be, "inventory").orElse(null);
                    if (bottomInv != null) {
                        ItemStack aspect = reuseAspects ? this.retainedAspects.get(0) : materials.get(idx);
                        Reflect.invoke(bottomInv, "setStackInSlot", 0, aspect);
                        if (reuseAspects) this.retainedAspects.remove(0);
                    }
                } else {
                    RSIntegrationMod.LOGGER.error("[RSI-Embers-Infer] No bottom pedestal at {}", (Object)bottomPos);
                    if (this.player != null) {
                        this.player.sendSystemMessage(Component.translatable("rsi.embers.error.bottom_pedestal_missing"));
                    }
                    this.clearAndRefundSurvivors();
                    return false;
                }
                idx++;
                be.setChanged();
                Object topInv = Reflect.getField((Object)pi.be(), "inventory").orElse(null);
                if (topInv != null) {
                    Reflect.invoke(topInv, "setStackInSlot", 0, materials.get(idx++));
                }
                ((BlockEntity) pi.be()).setChanged();
            }
            EmbersBeamCannonIgnition.Result ignition = EmbersBeamCannonIgnition.ignite(
                    this.level, this.machinePos, (BlockEntity) this.tablet);
            if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
                this.phase = Phase.WAITING_FOR_EMBER;
                this.emberWaitDeadline = this.level.getGameTime()
                        + EmbersBeamCannonIgnition.ENERGY_WAIT_TICKS;
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-Embers-Infer] Beam Cannon is below 1000 Ember; waiting up to 10 seconds");
                return true;
            }
            if (ignition != EmbersBeamCannonIgnition.Result.STARTED) {
                RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Beam Cannon ignition failed: {}", ignition);
                if (this.player != null) {
                    this.player.sendSystemMessage(Component.translatable(ignition.translationKey()));
                }
                this.clearAndRefundSurvivors();
                return false;
            }
            this.phase = Phase.PLACED;
            return true;
        }
        catch (Exception e) {
            RSIntegrationMod.LOGGER.error("[RSI-Embers-Infer] Placement failed", (Throwable)e);
            if (this.player != null) {
                this.player.sendSystemMessage(Component.translatable("rsi.embers.error.placement_failed"));
            }
            this.clearAndRefundSurvivors();
            return false;
        }
    }

    private boolean extractAndSparkNext() {
        ArrayList<ItemStack> materials = new ArrayList<ItemStack>();
        Ingredient tabletIng = Reflect.getField((Object)this.recipe, "tablet").map(o -> (Ingredient)o).orElse(null);
        if (tabletIng == null) {
            return false;
        }
        ItemStack t = this.extractOne(tabletIng);
        if (t.isEmpty()) {
            return this.pauseForMissingMaterial(
                    "rsi.embers.infer.paused_missing_tablet", tabletIng, materials);
        }
        materials.add(t);
        for (int i = 0; i < this.inputsSize; ++i) {
            ItemStack a = this.extractOne(this.aspects.get(this.currentGuess[i]));
            if (a.isEmpty()) {
                return this.pauseForMissingMaterial(
                        "rsi.embers.infer.paused_missing_aspect",
                        this.aspects.get(this.currentGuess[i]), materials);
            }
            materials.add(a);
            ItemStack in = this.extractOne(this.inputs.get(i));
            if (in.isEmpty()) {
                return this.pauseForMissingMaterial(
                        "rsi.embers.infer.paused_missing_input", this.inputs.get(i), materials);
            }
            materials.add(in);
        }
        boolean ok = this.placeMaterialsAndSpark(materials);
        if (ok) {
            ++this.attemptCount;
            this.waitStartTick = this.level.getServer().getTickCount();
        }
        return ok;
    }

    private boolean pauseForMissingMaterial(String translationKey, Ingredient missing,
                                            List<ItemStack> partialMaterials) {
        refundStacks(this.player, partialMaterials);
        int remainingCandidates = this.candidates != null ? this.candidates.size() : 0;
        RSIntegrationMod.LOGGER.info(
                "[RSI-Embers-Infer] Paused after {} attempts with {} candidates: missing {}",
                this.attemptCount, remainingCandidates,
                CraftPacketUtils.describeIngredient(missing).getString());
        if (this.player != null) {
            this.player.sendSystemMessage(Component.translatable(
                    translationKey,
                    CraftPacketUtils.describeIngredient(missing),
                    this.attemptCount,
                    remainingCandidates));
        }
        return false;
    }

    private ItemStack extractOne(Ingredient ing) {
        if (storageEndpoint() != null) {
            var result = materialAccess().extractMatching(this.player, storageEndpoint(), ing, 1, false);
            return result.extractedStacks().stream().findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
        }
        return ItemStack.EMPTY;
    }

    private void refundStacks(@Nullable ServerPlayer player, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            ItemStack leftover = refundMaterial(player, stack);
            if (leftover.isEmpty()) continue;
            RSIntegrationMod.LOGGER.warn("[RSI-Embers-Infer] Refund leftover: {} x{}",
                    leftover.getHoverName().getString(), leftover.getCount());
            if (player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    private void clearAndRefundSurvivors() {
        clearAndRefundSurvivors(false);
    }

    private void clearAndRefundSurvivors(boolean retainAspects) {
        ArrayList<ItemStack> toRefund = new ArrayList<ItemStack>();
        if (!retainAspects) {
            toRefund.addAll(this.retainedAspects);
            this.retainedAspects.clear();
        }

        // Clear tablet inventory — use direct BlockEntity call, not reflection
        BlockEntity tabletBE = this.level.getBlockEntity(this.machinePos);
        if (tabletBE != null && !tabletBE.isRemoved()) {
            Object tabletInv = Reflect.getField((Object)tabletBE, "inventory").orElse(null);
            if (tabletInv != null) {
                ItemStack s = Reflect.invokeInt(tabletInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY);
                if (!s.isEmpty()) {
                    toRefund.add(s.copy());
                    Reflect.invoke(tabletInv, "setStackInSlot", 0, ItemStack.EMPTY);
                    tabletBE.setChanged();
                }
            }
        }

        // Clear pedestals
        if (this.pedestals != null) {
            for (int i = 0; i < this.pedestals.size(); i++) {
                EreAlchemyBatchDelegate.PedestalInfo top = this.pedestals.get(i);
                // Top pedestal
                BlockEntity topBE = this.level.getBlockEntity(top.pos());
                if (topBE != null && !topBE.isRemoved()) {
                    Object topInv = Reflect.getField((Object)topBE, "inventory").orElse(null);
                    if (topInv != null) {
                        ItemStack as = Reflect.invoke(topInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY);
                        if (!as.isEmpty()) {
                            toRefund.add(as.copy());
                            Reflect.invoke(topInv, "setStackInSlot", 0, ItemStack.EMPTY);
                            topBE.setChanged();
                        }
                    }
                }

                // Bottom pedestal
                BlockPos bp = top.pos().below();
                if (this.level.isLoaded(bp)) {
                    BlockEntity be = this.level.getBlockEntity(bp);
                    if (be != null && !be.isRemoved() && EmbersReflection.alchemyPedestalBEClass != null && EmbersReflection.alchemyPedestalBEClass.isInstance(be)) {
                        Object botInv = Reflect.getField((Object)be, "inventory").orElse(null);
                        if (botInv != null) {
                            ItemStack is = Reflect.invoke(botInv, "getStackInSlot", 0).map(o -> (ItemStack)o).orElse(ItemStack.EMPTY);
                            if (!is.isEmpty()) {
                                // 后续操作只复用真实取回的象征，不再次使用预留模板。
                                if (retainAspects && i < this.inputsSize) this.retainedAspects.add(is.copy());
                                else toRefund.add(is.copy());
                                Reflect.invoke(botInv, "setStackInSlot", 0, ItemStack.EMPTY);
                                be.setChanged();
                            }
                        }
                    }
                }
            }
        }
        refundStacks(this.player, toRefund);
    }

    private ItemStack getRecipeOutput() {
        return ModRecipeHandlers.tryGetResultItem((Recipe)this.recipe, (RegistryAccess)this.level.registryAccess());
    }

    private static List<Ingredient> readIngredientList(Object recipe, String fieldName) {
        try {
            return Reflect.getField((Object)recipe, (String)fieldName).map(o -> (List)o).orElse(null);
        }
        catch (Exception e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Embers-Infer] Cannot read {}", (Object)fieldName, e);
            return null;
        }
    }

    private static long pow(int base, int exp) {
        long r = 1L;
        for (int i = 0; i < exp; ++i) {
            if ((r *= (long)base) <= 50000L) continue;
            return r;
        }
        return r;
    }

    private static void shuffle(int[] arr) {
        Random rng = new Random();
        for (int i = arr.length - 1; i > 0; --i) {
            int j = rng.nextInt(i + 1);
            int tmp = arr[i];
            arr[i] = arr[j];
            arr[j] = tmp;
        }
    }

    private static enum Phase {
        INIT,
        WAITING_FOR_EMBER,
        PLACED,
        WAITING,
        DONE_SUCCESS,
        DONE_FAILED;

    }

    private record MatchStats(int correct, int valueOnly) {
    }
}
