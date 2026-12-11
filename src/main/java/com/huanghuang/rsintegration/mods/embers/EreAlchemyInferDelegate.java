package com.huanghuang.rsintegration.mods.embers;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.service.DrivenMachineDelegate;
import com.huanghuang.rsintegration.crafting.support.CraftingText;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.items.ItemHandlerHelper;
import org.jetbrains.annotations.NotNull;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static com.huanghuang.rsintegration.mods.embers.EreAlchemyBatchDelegate.*;

public final class EreAlchemyInferDelegate extends DrivenMachineDelegate {
    private static final String LOG_TAG = "[RSI-Embers-Infer]";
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
    private List<PedestalInfo> pedestals;
    @Nullable private ServerPlayer player;
    @Nullable private EreAlchemyLock.Lease lockLease;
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

    @Override public boolean isInferenceDelegate() { return true; }

    @Override
    public MaterialPlan materialPlan() {
        return firstAttemptMaterials == null ? MaterialPlan.privateExtraction() : firstAttemptMaterials;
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

    @Override
    public boolean validateAndInit(ServerPlayer player, ResourceLocation recipeId,
                                   @Nullable ResourceLocation dim, BlockPos pos) {
        this.player = player;
        this.machinePos = pos;
        TabletValidation valid = validateTabletAndRecipe(player, recipeId, dim, pos, LOG_TAG);
        if (valid == null) return false;
        this.level = valid.level();
        this.tablet = valid.tablet();
        this.recipe = valid.recipe();

        this.aspects = readIngredientList(recipe, "aspects");
        this.inputs = readIngredientList(recipe, "inputs");
        if (aspects == null || inputs == null || aspects.isEmpty() || inputs.isEmpty()) {
            RsiCore.LOGGER.warn("{} Cannot read aspects/inputs for {}", LOG_TAG, recipeId);
            return fail(player, "rsi.embers.error.cannot_read_fields");
        }
        this.aspectsSize = aspects.size();
        this.inputsSize = inputs.size();
        this.aspectEquivClasses = computeAspectEquivClasses(aspects);
        this.pedestals = scanPedestals(level, pos);
        if (pedestals.size() < inputsSize) {
            RsiCore.LOGGER.warn("{} Need {} pedestals, found {}", LOG_TAG, inputsSize, pedestals.size());
            return fail(player, "rsi.embers.error.pedestals_insufficient", inputsSize, pedestals.size());
        }
        if (storageEndpoint() == null) setStorageEndpoint(CraftStorageEndpoints.resolveDefault(player).orElse(null));
        recycleBlockingItems(level, pos, pedestals, player, storageEndpoint());
        if (!verifyPedestalsReady(level, pedestals, player, LOG_TAG)) return false;

        KnownCodeSavedData codes = KnownCodeSavedData.get(player.serverLevel());
        codes.setWorldSeed(level.getSeed());
        int[] known = codes.getCode(recipeId.toString());
        if (known != null && known.length == inputsSize
                && Arrays.stream(known).allMatch(index -> index >= 0 && index < aspectsSize)) {
            this.allCombinations = List.of(known);
            this.candidates = new ArrayList<>(allCombinations);
            this.currentGuess = known.clone();
        } else {
            long total = pow(aspectsSize, inputsSize);
            if (total > MAX_COMBINATIONS) {
                RsiCore.LOGGER.warn("{} {} combinations exceeds limit {}", LOG_TAG, total, MAX_COMBINATIONS);
                return fail(player, "rsi.embers.error.too_many_combos", total, MAX_COMBINATIONS);
            }
            restoreInferenceProgress(player, recipeId);
        }
        this.succeeded = false;
        this.phase = Phase.INIT;
        buildFirstAttemptSpecs();
        this.lockLease = EreAlchemyLock.tryAcquire(level.dimension(), pos, player.getUUID());
        if (lockLease == null) return false;

        RsiCore.LOGGER.debug("{} Init OK: recipe={} aspects={} inputs={} combos={} firstGuess={}",
                LOG_TAG, recipeId, aspectsSize, inputsSize, allCombinations.size(), Arrays.toString(currentGuess));
        player.displayClientMessage(Component.translatable("rsi.embers.infer.started",
                allCombinations.size(), RSIntegrationConfig.EMBERS_INFER_MAX_ATTEMPTS.get()), true);
        return true;
    }

    private void restoreInferenceProgress(ServerPlayer player, ResourceLocation recipeId) {
        generateAllCombinations();
        EreAlchemyProgressSavedData progressData = EreAlchemyProgressSavedData.get(level);
        EreAlchemyProgressSavedData.Progress saved = progressData.getProgress(player.getUUID(), recipeId.toString());
        if (saved != null && saved.aspectsSize() == aspectsSize && saved.inputsSize() == inputsSize) {
            this.candidates = new ArrayList<>(saved.candidates());
            this.currentGuess = saved.currentGuess();
            this.attemptCount = saved.attemptCount();
            this.consecutiveZeroBlackPins = saved.consecutiveZeroBlackPins();
            RsiCore.LOGGER.debug("{} Restored progress for {}: {} candidates, {} attempts",
                    LOG_TAG, recipeId, candidates.size(), attemptCount);
        } else {
            if (saved != null) progressData.removeProgress(player.getUUID(), recipeId.toString());
            this.candidates = new ArrayList<>(allCombinations);
            this.currentGuess = selectInitialGuess();
            this.attemptCount = 0;
            this.consecutiveZeroBlackPins = 0;
        }
    }

    @Override
    public boolean startPreparedOperation(ServerPlayer player, List<ItemStack> materials,
                                          ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        this.usingSharedLedger = true;
        if (tablet == null || pedestals == null || currentGuess == null) return false;
        if (!checkTabletReadyForStart(player, level, machinePos, tablet, ledger, storageEndpoint(), LOG_TAG)) return false;
        if (!placeMaterialsAndSpark(materials)) return false;
        this.attemptCount++;
        this.waitStartTick = level.getServer().getTickCount();
        // 后续试错只申请补料，不回滚任务已提交的整批材料。
        RsiCore.LOGGER.debug("{} Attempt {} started: guess={}", LOG_TAG, attemptCount, Arrays.toString(currentGuess));
        return true;
    }

    @Override
    protected boolean advanceNativeCycle(ServerLevel level, BlockEntity be) {
        if (phase == Phase.DONE_SUCCESS || phase == Phase.DONE_FAILED) {
            warnOnce("already_done", "{} already done, phase={}", LOG_TAG, phase);
            return true;
        }
        if (phase == Phase.INIT) return false;
        if (phase == Phase.WAITING_FOR_EMBER) {
            EmbersBeamCannonIgnition.Result ignition = EmbersBeamCannonIgnition.ignite(level, machinePos, be);
            if (ignition == EmbersBeamCannonIgnition.Result.STARTED) {
                this.phase = Phase.PLACED;
                this.waitStartTick = level.getServer().getTickCount();
                RsiCore.LOGGER.debug("{} Beam Cannon reached 1000 Ember; attempt {} started", LOG_TAG, attemptCount);
                return false;
            }
            if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER && level.getGameTime() < emberWaitDeadline) {
                return false;
            }
            CraftChatNotifier.sendError(player, ignition.translationKey());
            if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
                warnOnce("ember_wait_timeout", "{} Beam Cannon still below 1000 Ember after 10 seconds", LOG_TAG);
            } else {
                warnOnce("ember_wait_failed", "{} Beam Cannon ignition failed while waiting: {}", LOG_TAG, ignition);
            }
            this.phase = Phase.DONE_FAILED;
            return true;
        }
        if (phase == Phase.PLACED || phase == Phase.WAITING) {
            int progress = readIntField(tablet, "progress", -999);
            int elapsed = level.getServer().getTickCount() - waitStartTick;
            warnOnce("progress_poll", "{} progress={} elapsed={} waitStart={} phase={}",
                    LOG_TAG, progress, elapsed, waitStartTick, phase);
            if (progress > 0) { this.phase = Phase.WAITING; return false; }
            if (elapsed < 10) return false;
            ItemStack result = readTabletOrBinResult(tablet, this.level, machinePos, false);
            if (result.isEmpty()) {
                if (elapsed > RSIntegrationConfig.EMBERS_PROGRESS_TIMEOUT_TICKS.get()) {
                    warnOnce("progress_timeout", "{} Timeout waiting for alchemy result", LOG_TAG);
                    this.phase = Phase.DONE_FAILED;
                    return true;
                }
                return false;
            }
            warnOnce("result_found", "{} found result={} calling processResult",
                    LOG_TAG, result.getHoverName().getString());
            return processResult(result);
        }
        warnOnce("unexpected_phase", "{} unexpected phase={}", LOG_TAG, phase);
        return false;
    }

    private boolean processResult(ItemStack result) {
        ItemStack expectedOutput = getRecipeOutput();
        if (!expectedOutput.isEmpty() && ItemStack.isSameItem(result, expectedOutput)) {
            this.successResult = result.copy();
            this.succeeded = true;
            this.phase = Phase.DONE_SUCCESS;
            int[] codeIndices = currentGuess.clone();
            ResourceLocation rid = ((Recipe<?>) recipe).getId();
            if (rid != null) {
                KnownCodeSavedData codes = KnownCodeSavedData.get(player == null ? level : player.serverLevel());
                codes.setWorldSeed(level.getSeed());
                codes.putCode(rid.toString(), codeIndices);
            }
            clearSavedProgress();
            RsiCore.LOGGER.debug("{} SUCCESS after {} attempts: code={}",
                    LOG_TAG, attemptCount, Arrays.toString(codeIndices));
            if (player != null) {
                player.displayClientMessage(Component.translatable("rsi.embers.infer.success", attemptCount), true);
            }
            return true;
        }

        CompoundTag nbt = result.getTag();
        int blackPins = nbt != null ? nbt.getInt("blackPins") : 0;
        int whitePins = nbt != null ? nbt.getInt("whitePins") : 0;
        RsiCore.LOGGER.debug("{} Attempt {} FAIL: blackPins={} whitePins={} guess={}",
                LOG_TAG, attemptCount, blackPins, whitePins, Arrays.toString(currentGuess));
        if (player != null) {
            player.displayClientMessage(Component.translatable("rsi.embers.infer.progress",
                    attemptCount, blackPins, whitePins, candidates.size()), true);
        }
        // Consume the failed item from whichever output slot Embers used so it is not re-processed next tick.
        readTabletOrBinResult(tablet, level, machinePos, true);

        if (blackPins == 0) {
            this.consecutiveZeroBlackPins++;
            int zeroLimit = RSIntegrationConfig.EMBERS_INFER_ZERO_BLACK_LIMIT.get();
            if (consecutiveZeroBlackPins >= zeroLimit) {
                warnOnce("zero_black_pin_limit", "{} {} consecutive 0-blackPin, aborting",
                        LOG_TAG, consecutiveZeroBlackPins);
                return abortInference("rsi.embers.infer.failed_zero_black", zeroLimit);
            }
        } else {
            this.consecutiveZeroBlackPins = 0;
        }
        int maxAttempts = RSIntegrationConfig.EMBERS_INFER_MAX_ATTEMPTS.get();
        if (attemptCount >= maxAttempts) {
            warnOnce("max_attempts_reached", "{} Max attempts {} reached", LOG_TAG, maxAttempts);
            return abortInference("rsi.embers.infer.failed_max", maxAttempts);
        }

        clearAndRefundSurvivors();
        filterCandidates(blackPins, whitePins);
        if (candidates.isEmpty()) {
            warnOnce("no_candidates_remain", "{} No candidates remain (black={} white={} guess={})",
                    LOG_TAG, blackPins, whitePins, Arrays.toString(currentGuess));
            return abortInference("rsi.embers.infer.failed_no_candidates");
        }
        this.currentGuess = candidates.size() == 1 ? candidates.get(0) : selectNextGuess();
        if (currentGuess == null) return abortInference(null);

        // Save progress before extractAndSparkNext so attemptCount reflects completed attempts.
        if (player != null) saveProgress(player.getUUID());
        if (!extractAndSparkNext()) { this.phase = Phase.DONE_FAILED; return true; }
        return false;
    }

    private boolean abortInference(@Nullable String msgKey, Object... args) {
        if (msgKey != null && player != null) {
            player.displayClientMessage(Component.translatable(msgKey, args), true);
        }
        clearAndRefundSurvivors();
        clearSavedProgress();
        this.phase = Phase.DONE_FAILED;
        return true;
    }

    private void saveProgress(UUID playerId) {
        if (level == null || recipe == null || playerId == null) return;
        ResourceLocation rid = ((Recipe<?>) recipe).getId();
        if (rid == null) return;
        EreAlchemyProgressSavedData.get(level).putProgress(playerId, rid.toString(),
                new EreAlchemyProgressSavedData.Progress(
                        candidates, currentGuess, attemptCount, consecutiveZeroBlackPins, aspectsSize, inputsSize));
        RsiCore.LOGGER.debug("{} Saved progress for {}: {} candidates, {} attempts",
                LOG_TAG, rid, candidates.size(), attemptCount);
    }

    private void clearSavedProgress() {
        if (level == null || player == null || recipe == null) return;
        ResourceLocation rid = ((Recipe<?>) recipe).getId();
        if (rid != null) EreAlchemyProgressSavedData.get(level).removeProgress(player.getUUID(), rid.toString());
    }

    // ── Lifecycle, Output & Catalyst Handoff ──────────────────────

    @Override public void releasePreparationResources() { releaseAlchemyLease(); }
    @Override public void cleanup(@NotNull ServerPlayer player) { releaseAlchemyLease(); }
    @Override public BlockPos getMachinePos() { return machinePos != null ? machinePos : BlockPos.ZERO; }
    @Override public OperationOutputSource outputSource() {
        return OperationOutputSource.single(this::takeResult, outputContract());
    }

    private void releaseAlchemyLease() {
        if (lockLease == null) return;
        EreAlchemyLock.release(lockLease);
        lockLease = null;
    }

    private ItemStack takeResult(ServerPlayer player) {
        if (!succeeded || successResult.isEmpty()) return ItemStack.EMPTY;
        ItemStack visible = readTabletOrBinResult(tablet, level, machinePos, false);
        ItemStack out = ItemStack.isSameItemSameTags(visible, successResult)
                ? readTabletOrBinResult(tablet, level, machinePos, true) : ItemStack.EMPTY;
        this.successResult = ItemStack.EMPTY;
        clearAndRefundSurvivors(!out.isEmpty());
        return out;
    }

    @Override
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        releaseAlchemyLease();
        clearAndRefundSurvivors();
    }

    @Override
    public boolean transferReusableMaterialsTo(@NotNull IBatchDelegate successor) {
        if (!(successor instanceof EreAlchemyInferDelegate next)
                || recipe != next.recipe || level != next.level
                || machinePos == null || !machinePos.equals(next.machinePos)
                || next.firstAttemptMaterials == null || !next.retainedAspects.isEmpty()) return false;
        List<MaterialPlan.Entry> aspectEntries = next.firstAttemptMaterials.supplementalEntries();
        if (retainedAspects.size() != aspectEntries.size()) return false;
        for (int i = 0; i < aspectEntries.size(); i++) {
            ItemStack stack = retainedAspects.get(i);
            if (stack.getCount() != 1 || !aspectEntries.get(i).spec().ingredient().test(stack)) return false;
        }
        next.retainedAspects.addAll(retainedAspects);
        retainedAspects.clear();
        return true;
    }

    @Override public List<ItemStack> collectReusableMaterials(@NotNull ServerPlayer player) { return drainRetainedAspects(); }
    @Override public void releaseReusableMaterials(@NotNull ServerPlayer player) { refundStacks(player, collectReusableMaterials(player)); }
    @Override protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        refundStacks(player != null ? player : this.player, drainRetainedAspects());
    }
    @Override protected void clearMissingMachineState(@Nullable ServerPlayer player) { clearUnavailableMachineState(player); }

    private List<ItemStack> drainRetainedAspects() {
        List<ItemStack> actual = List.copyOf(retainedAspects);
        retainedAspects.clear();
        return actual;
    }

    @Nullable
    @Override
    public ExpectedProduction getExpectedProduction() {
        if (recipe == null || level == null) return null;
        ItemStack output = getRecipeOutput();
        return output.isEmpty() ? null : new ExpectedProduction(output, output.getCount());
    }

    // ── Mastermind Inference Solver ───────────────────────────────

    private void generateAllCombinations() {
        this.allCombinations = new ArrayList<>();
        generateRecursive(0, new int[inputsSize]);
    }

    private void generateRecursive(int pos, int[] buf) {
        if (pos == inputsSize) { allCombinations.add(buf.clone()); return; }
        for (int a = 0; a < aspectsSize; a++) { buf[pos] = a; generateRecursive(pos + 1, buf); }
    }

    private int[] selectInitialGuess() {
        int[] guess = new int[inputsSize];
        for (int i = 0; i < inputsSize; i++) guess[i] = i % aspectsSize;
        shuffle(guess);
        return guess;
    }

    private int[] selectNextGuess() {
        return candidates.size() > MINIMAX_THRESHOLD
                ? candidates.get(new Random().nextInt(candidates.size())) : selectMinimax();
    }

    private int[] selectMinimax() {
        int bestScore = Integer.MAX_VALUE;
        int[] bestCandidate = null;
        for (int[] c : candidates) {
            HashMap<Long, Integer> partitions = new HashMap<>();
            for (int[] r : candidates) {
                MatchStats s = matchStats(c, r);
                partitions.merge(((long) s.correct << 32) | (s.valueOnly & 0xFFFFFFFFL), 1, Integer::sum);
            }
            int worst = 0;
            for (int v : partitions.values()) if (v > worst) worst = v;
            if (worst >= bestScore) continue;
            bestScore = worst;
            bestCandidate = c;
            if (bestScore == 1) break;
        }
        return bestCandidate;
    }

    private MatchStats matchStats(int[] guess, int[] target) {
        int correct = 0, valueOnly = 0;
        boolean[] gu = new boolean[guess.length], tu = new boolean[target.length];
        for (int i = 0; i < guess.length; i++) {
            if (aspectEquivClasses[guess[i]] == aspectEquivClasses[target[i]]) {
                correct++;
                gu[i] = tu[i] = true;
            }
        }
        outer: for (int i = 0; i < guess.length; i++) {
            if (gu[i]) continue;
            for (int j = 0; j < target.length; j++) {
                if (!tu[j] && aspectEquivClasses[guess[i]] == aspectEquivClasses[target[j]]) {
                    valueOnly++;
                    tu[j] = true;
                    continue outer;
                }
            }
        }
        return new MatchStats(correct, valueOnly);
    }

    private static int[] computeAspectEquivClasses(List<Ingredient> aspects) {
        int n = aspects.size(), nextClass = 0;
        int[] equiv = new int[n];
        for (int i = 0; i < n; i++) {
            boolean found = false;
            for (int j = 0; j < i; j++) {
                if (areIngredientsCompatible(aspects.get(i), aspects.get(j))) {
                    equiv[i] = equiv[j]; found = true; break;
                }
            }
            if (!found) equiv[i] = nextClass++;
        }
        return equiv;
    }

    private static boolean areIngredientsCompatible(Ingredient a, Ingredient b) {
        ItemStack[] itemsA = a.getItems(), itemsB = b.getItems();
        return itemsA.length > 0 && itemsB.length > 0 && ItemStack.isSameItem(itemsA[0], itemsB[0]);
    }

    private void filterCandidates(int blackPins, int whitePins) {
        List<int[]> filtered = new ArrayList<>();
        for (int[] c : candidates) {
            MatchStats s = matchStats(currentGuess, c);
            if (s.correct == blackPins && s.valueOnly == whitePins) filtered.add(c);
        }
        RsiCore.LOGGER.debug("{} Filtered {}->{} (black={} white={})",
                LOG_TAG, candidates.size(), filtered.size(), blackPins, whitePins);
        this.candidates = filtered;
    }

    // ── Material Placement, Extraction & Recovery ─────────────────

    private void buildFirstAttemptSpecs() {
        Ingredient tabletIng = readField(recipe, "tablet") instanceof Ingredient ing ? ing : null;
        List<Ingredient> guessedAspects = new ArrayList<>(inputsSize);
        for (int i = 0; i < inputsSize; i++) guessedAspects.add(aspects.get(currentGuess[i]));
        this.firstAttemptMaterials = EreAlchemyMaterials.createInference(tabletIng, guessedAspects, inputs);
    }

    private boolean placeMaterialsAndSpark(List<ItemStack> materials) {
        boolean hasTablet = readField(recipe, "tablet") instanceof Ingredient;
        int expectedCount = (hasTablet ? 1 : 0) + 2 * inputsSize;
        if (materials.size() < expectedCount) {
            RsiCore.LOGGER.error("{} Material count mismatch: expected >= {}, got {}",
                    LOG_TAG, expectedCount, materials.size());
            return fail(player, "rsi.embers.error.bottom_pedestal_missing");
        }
        boolean reuseAspects = !retainedAspects.isEmpty();
        if (reuseAspects && retainedAspects.size() != inputsSize) return false;
        EmbersBeamCannonIgnition.Result ignition = placeAndIgnite(
                level, machinePos, tablet, pedestals, inputsSize, hasTablet, materials,
                reuseAspects ? retainedAspects : null, player, this::clearAndRefundSurvivors, LOG_TAG);
        if (ignition == null) return false;
        if (ignition == EmbersBeamCannonIgnition.Result.INSUFFICIENT_EMBER) {
            this.phase = Phase.WAITING_FOR_EMBER;
            this.emberWaitDeadline = level.getGameTime() + EmbersBeamCannonIgnition.ENERGY_WAIT_TICKS;
        } else {
            this.phase = Phase.PLACED;
        }
        return true;
    }

    private boolean extractAndSparkNext() {
        if (!(readField(recipe, "tablet") instanceof Ingredient tabletIng)) return false;
        List<ItemStack> materials = new ArrayList<>();
        ItemStack t = extractOne(tabletIng);
        if (t.isEmpty()) return pauseForMissingMaterial("rsi.embers.infer.paused_missing_tablet", tabletIng, materials);
        materials.add(t);
        for (int i = 0; i < inputsSize; i++) {
            Ingredient aspectIng = aspects.get(currentGuess[i]);
            ItemStack a = extractOne(aspectIng);
            if (a.isEmpty()) return pauseForMissingMaterial("rsi.embers.infer.paused_missing_aspect", aspectIng, materials);
            materials.add(a);
            Ingredient inputIng = inputs.get(i);
            ItemStack in = extractOne(inputIng);
            if (in.isEmpty()) return pauseForMissingMaterial("rsi.embers.infer.paused_missing_input", inputIng, materials);
            materials.add(in);
        }
        if (!placeMaterialsAndSpark(materials)) return false;
        this.attemptCount++;
        this.waitStartTick = level.getServer().getTickCount();
        return true;
    }

    private boolean pauseForMissingMaterial(String translationKey, Ingredient missing,
                                            List<ItemStack> partialMaterials) {
        refundStacks(player, partialMaterials);
        int remainingCandidates = candidates != null ? candidates.size() : 0;
        RsiCore.LOGGER.info("{} Paused after {} attempts with {} candidates: missing {}",
                LOG_TAG, attemptCount, remainingCandidates, CraftingText.describeIngredient(missing).getString());
        CraftChatNotifier.sendError(player, translationKey,
                CraftingText.describeIngredient(missing), attemptCount, remainingCandidates);
        return false;
    }

    private ItemStack extractOne(Ingredient ing) {
        if (storageEndpoint() == null) return ItemStack.EMPTY;
        return materialAccess().extractMatching(player, storageEndpoint(), ing, 1, false)
                .extractedStacks().stream().findFirst().map(ItemStack::copy).orElse(ItemStack.EMPTY);
    }

    private void refundStacks(@Nullable ServerPlayer player, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            ItemStack leftover = refundMaterial(player, stack);
            if (leftover.isEmpty()) continue;
            RsiCore.LOGGER.warn("{} Refund leftover: {} x{}",
                    LOG_TAG, leftover.getHoverName().getString(), leftover.getCount());
            if (player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
        }
    }

    private void clearAndRefundSurvivors() { clearAndRefundSurvivors(false); }

    private void clearAndRefundSurvivors(boolean retainAspects) {
        List<ItemStack> toRefund = new ArrayList<>();
        if (!retainAspects) {
            toRefund.addAll(retainedAspects);
            retainedAspects.clear();
        }
        BlockEntity tabletBE = level.getBlockEntity(machinePos);
        if (tabletBE != null && !tabletBE.isRemoved()) drainSlot0(tabletBE, "inventory", toRefund);
        if (pedestals != null) {
            for (int i = 0; i < pedestals.size(); i++) {
                PedestalInfo top = pedestals.get(i);
                BlockEntity topBE = level.getBlockEntity(top.pos());
                if (topBE != null && !topBE.isRemoved()) drainSlot0(topBE, "inventory", toRefund);
                BlockPos bp = top.pos().below();
                if (!level.isLoaded(bp)) continue;
                BlockEntity be = level.getBlockEntity(bp);
                if (be != null && !be.isRemoved() && isBottomPedestal(be)) {
                    // 后续操作只复用真实取回的象征，不再次使用预留模板。
                    drainSlot0(be, "inventory", retainAspects && i < inputsSize ? retainedAspects : toRefund);
                }
            }
        }
        refundStacks(player, toRefund);
    }

    private ItemStack getRecipeOutput() {
        return ModRecipeHandlers.tryGetResultItem((Recipe<?>) recipe, level.registryAccess());
    }

    @SuppressWarnings("unchecked")
    @Nullable
    private static List<Ingredient> readIngredientList(Object recipe, String fieldName) {
        return readField(recipe, fieldName) instanceof List<?> list ? (List<Ingredient>) list : null;
    }

    private static long pow(int base, int exp) {
        long r = 1L;
        for (int i = 0; i < exp; i++) if ((r *= base) > MAX_COMBINATIONS) return r;
        return r;
    }

    private static void shuffle(int[] arr) {
        Random rng = new Random();
        for (int i = arr.length - 1; i > 0; i--) {
            int j = rng.nextInt(i + 1);
            int tmp = arr[i];
            arr[i] = arr[j];
            arr[j] = tmp;
        }
    }

    private enum Phase { INIT, WAITING_FOR_EMBER, PLACED, WAITING, DONE_SUCCESS, DONE_FAILED }
    private record MatchStats(int correct, int valueOnly) {}
}
