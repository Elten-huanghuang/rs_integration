package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.progress.MachineCycleProgress;
import java.util.ArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.CraftPacketUtils;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.MaterialAccess;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.huanghuang.rsintegration.magic.MagicResourceTaskReservation;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemHandlerHelper;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Shared base for all batch-craft delegates.
 *
 * <p>Provides template methods with lifecycle guards that subclasses must not override:</p>
 * <ul>
 *   <li>{@link #observe(ServerLevel)} — {@code final}, with {@code isLoaded} guard</li>
 *   <li>{@link #recover(ServerPlayer, String)} — {@code final}, with shared-ledger guard</li>
 * </ul>
 *
 * <p>Subclasses override the hook methods instead:</p>
 * <ul>
 *   <li>{@link #isMachineCraftFinished(ServerLevel, BlockEntity)} — completion check</li>
 *   <li>{@link #clearMachineState(BlockEntity, ServerPlayer)} — machine cleanup</li>
 * </ul>
 *
 * <p>{@link #warnOnce(String, String, Object...)} provides tick-safe rate-limited logging
 * via a {@link HashSet} of seen state keys, cleared on {@link #resetState()}.</p>
 */
public abstract class AbstractBatchDelegate implements IBatchDelegate, MachineOperation {
    @Override public MachineOperation machineOperation() { return this; }

    private MaterialAccess materialAccess = MaterialAccess.EXTERNAL;

    public final void setMaterialAccess(MaterialAccess access) {
        this.materialAccess = Objects.requireNonNull(access);
    }

    protected final MaterialAccess materialAccess() { return materialAccess; }

    /** 只退还已确认取回的输入；产物发布仍使用存储端点。 */
    protected final ItemStack refundMaterial(@Nullable ServerPlayer player, ItemStack stack) {
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null || player == null) return stack.copy();
        return materialAccess.refund(player, endpoint, stack).remainder().orElse(stack);
    }

    protected ExtractionLedger ledger;
    protected ExtractionLedger sharedLedger;
    @Nullable
    protected CraftStorageEndpoint storageEndpoint;
    protected boolean usingSharedLedger;
    protected CraftPhase phase = CraftPhase.WAITING_FOR_START;
    protected MachineCycleProgress observedCycle = MachineCycleProgress.UNKNOWN;

    @Override public MachineCycleProgress monitorCycleProgress() {
        return phase == CraftPhase.WORKING ? observedCycle : MachineCycleProgress.UNKNOWN;
    }
    @Nullable
    protected MagicResourceTaskReservation magicResourceTaskReservation;

    /**
     * Set by the first terminal callback ({@code recover} or
     * {@code cleanup}). Deliberately NOT cleared by {@link #resetState()}:
     * a delegate instance owns exactly one operation, so the flag must outlive
     * the state reset that its own cleanup performs.
     */
    private boolean terminalCleanupDone;
    /** True only when a loaded machine was actually given its failure cleanup hook. */
    private boolean physicalFailureCleanupCompleted;
    @Nullable
    private List<ItemStack> failureRecoveredInputs;

    /**
     * A forced-chunk ticket is owned by the delegate operation, not by the
     * machine block entity. Keep its identity here so failure cleanup can
     * release it even when the block entity disappeared.
     */
    @Nullable
    private ServerLevel forcedChunkLevel;
    @Nullable
    private BlockPos forcedChunkOwner;
    private boolean machineChunkForced;

    /** The dimension the target machine lives in. Set by {@link #validateAndInit}. */
    @Nullable
    protected ResourceLocation machineDim;

    /** Fallback server reference for dimension resolution when player is offline. */
    @Nullable
    protected MinecraftServer machineServer;

    /**
     * The concrete output the player asked for, captured from the JEI ghost
     * output slot at click time and threaded through the async chain. Non-null
     * only when the client supplied it. Lets a delegate distinguish between
     * outputs that share one recipe id but differ by NBT — e.g. WR arcane
     * iterator "Curse II" vs "Curse I" both resolve to the same recipe.
     */
    @Nullable
    protected ItemStack targetOutput;

    private final Set<String> seenWarnStates = new HashSet<>();

    /**
     * Rate-limited warning — each distinct {@code state} key is logged at most once
     * per batch lifecycle. The set is cleared in {@link #resetState()}.
     * Safe against alternating error states (e.g. A→B→A won't re-log A).
     */
    protected void warnOnce(String state, String format, Object... args) {
        if (seenWarnStates.add(state)) {
            RSIntegrationMod.LOGGER.warn(format, args);
        }
    }

    @Override
    public final boolean start(@Nonnull OperationStartContext context) {
        Objects.requireNonNull(context, "context");
        if (context.repeatedOperationPlan() != null) return false;
        return startOperationImpl(context);
    }

    /**
     * 子类唯一允许覆盖的启动实现入口。
     *
     * <p>公共入口负责校验操作上下文，子类不得绕过。旧材料入口会在迁移期
     * 继续由此方法转发，全部 delegate 迁移完成后即可删除。</p>
     */
    protected boolean startOperationImpl(@Nonnull OperationStartContext context) {
        if (context.buffered()) {
            return startBufferedOperation(
                    context.player(), context.inputBufferPlan(), context.ledger());
        }
        List<ItemStack> materials = context.inputSlots();
        if (!materials.isEmpty()) {
            return startPreparedOperation(context.player(), materials, context.ledger());
        }
        return context.materialOwnership() == OperationStartContext.MaterialOwnership.DELEGATE_EXTRACTED
                ? startSingleOperation(context.player())
                : startSingleOperation(context.player(), context.ledger());
    }

    /**
     * 启动已经物理布局好的缓冲批次。实现必须按输入槽和输出端口放置材料。
     */
    public boolean startBufferedOperation(
            @Nonnull ServerPlayer player, @Nonnull InputBufferPlan plan,
            @Nonnull ExtractionLedger sharedLedger) {
        return false;
    }

    /**
     * 启动由执行链完成预留和布局的单次操作。
     */
    public boolean startPreparedOperation(
            @Nonnull ServerPlayer player, @Nonnull List<ItemStack> materials,
            @Nonnull ExtractionLedger sharedLedger) {
        return false;
    }

    /**
     * 启动由委托自行提取材料的单次操作。
     */
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        return false;
    }

    /**
     * 启动使用执行链共享账本的单次操作。实现不得自行提交共享账本。
     */
    public boolean startSingleOperation(
            @Nonnull ServerPlayer player, @Nonnull ExtractionLedger sharedLedger) {
        return startSingleOperation(player);
    }

    // ── Template methods (final — subclasses override hooks instead) ──

    @Nonnull
    @Override
    public final CraftObservation observe(@Nonnull ServerLevel playerLevel) {
        observedCycle = MachineCycleProgress.UNKNOWN;
        BlockPos pos = getMachinePos();
        if (pos == null) {
            if (isMachineCraftFinished(null, null)) phase = CraftPhase.DONE;
            else if (phase == CraftPhase.WAITING_FOR_START) phase = CraftPhase.WORKING;
            return new CraftObservation(phase);
        }
        ServerLevel level = resolveMachineLevel(playerLevel);
        if (level == null) return failObservation("machine dimension unavailable");
        if (!level.hasChunkAt(pos)) return failObservation("machine chunk unloaded");
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return observeMissingMachineCraft(level, pos);
        CraftObservation observed = observeMachineCraft(level, be);
        if (observed != null) phase = observed.phase();
        return observed != null ? observed : new CraftObservation(phase);
    }

    /** Machine-specific observation when normal operation removes or replaces the block entity. */
    @Nonnull
    protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return failObservation("machine block entity missing");
    }

    /** Machine-specific phase observation. New slot delegates should override. */
    @Nonnull
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        // The first observation only establishes that the machine was seen after
        // placement. This prevents a pre-existing output or an already-empty input
        // slot from completing a craft before it has entered WORKING.
        if (phase == CraftPhase.WAITING_FOR_START) {
            phase = CraftPhase.WORKING;
            return new CraftObservation(phase);
        }
        if (isMachineCraftFinished(level, be)) phase = CraftPhase.DONE;
        return new CraftObservation(phase);
    }

    protected final void markCraftStarted() {
        phase = CraftPhase.WAITING_FOR_START;
        observedCycle = MachineCycleProgress.UNKNOWN;
    }

    protected final CraftObservation workingObservation() {
        phase = CraftPhase.WORKING;
        return new CraftObservation(phase);
    }

    protected final CraftObservation workingObservation(long completedWork) {
        return workingObservation().withCompletedWork(completedWork);
    }

    protected final CraftObservation doneObservation() {
        phase = CraftPhase.DONE;
        return new CraftObservation(phase);
    }

    protected final CraftObservation failObservation(String detail) {
        phase = CraftPhase.FAILED;
        return new CraftObservation(phase, detail);
    }

    /**
     * Machine-specific completion check. Called by {@link #observe(ServerLevel)}
     * after the chunk-load and null/removed guards. Both {@code level} and {@code be}
     * are guaranteed non-null and loaded.
     */
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        return false;
    }

    /**
     * Batch-failure handler.
     * Subclasses must NOT override this; override {@link #clearMachineState} instead.
     * When {@code player} is null (offline), resolves the machine level via
     * {@link #machineServer} and drops refund items in-world.
     * <p>
     * Always calls {@link #clearMachineState} even for shared-ledger delegates:
     * the chain's abort refunds the ledger, but the physical items on the machine
     * still need to be removed. The {@code clearMachineState} implementations
     * already guard against double-refund via {@code usingSharedLedger} /
     * {@code refundToRS} checks.
     */
    @Override
    public final void recover(@Nullable ServerPlayer player, String reason) {
        // Exactly-once. A second call would be actively harmful, not merely
        // redundant: clearMachineState ends in resetState(), which clears
        // usingSharedLedger, so the repeat would see the shared-ledger guard
        // disarmed and refund physical items the chain ledger already covered.
        if (!markTerminalCleanup()) {
            RSIntegrationMod.LOGGER.warn(
                    "[RSI-Delegate] {} received a repeat terminal callback (recover: {}); ignoring. "
                            + "A delegate instance owns exactly one operation and must be discarded after it settles.",
                    getClass().getSimpleName(), reason);
            return;
        }
        physicalFailureCleanupCompleted = false;
        failureRecoveredInputs = null;
        try {
            releasePreparationResources();
            BlockPos pos = getMachinePos();
            // Virtual delegates may still own transient output or preparation state.
            // Their hook must not claim ownership of the outer transaction ledger.
            if (pos == null) {
                clearVirtualState(player);
                return;
            }
            ServerLevel level = resolveMachineLevel(player != null ? player.serverLevel() : null);
            if (level == null) {
                clearUnavailableMachineState(player);
                physicalFailureCleanupCompleted = failureRecoveredInputs != null;
                return;
            }
            if (!level.hasChunkAt(pos)) {
                RSIntegrationMod.LOGGER.warn(
                        "[RSI-Delegate] Skipping physical cleanup for unloaded machine chunk at {} in {}; "
                                + "the transaction ledger remains authoritative",
                        pos, level.dimension().location());
                clearUnavailableMachineState(player);
                physicalFailureCleanupCompleted = failureRecoveredInputs != null;
                return;
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                clearMachineState(be, player);
                physicalFailureCleanupCompleted = failureRecoveredInputs != null
                        || isFailureRefundSafe();
            } else {
                clearMissingMachineState(player);
                physicalFailureCleanupCompleted = failureRecoveredInputs != null;
            }
        } finally {
            releaseMachineChunk();
        }
    }

    /**
     * Resolve the {@link ServerLevel} where the target machine lives.
     * Falls back to the player's current level when {@link #machineDim} is not set
     * (e.g. virtual delegates like Market that have no physical machine).
     * When {@code playerLevel} is null (player offline), uses {@link #machineServer}.
     */
    protected ServerLevel resolveMachineLevel(@Nullable ServerLevel playerLevel) {
        if (machineDim == null) return playerLevel;
        try {
            MinecraftServer server;
            if (playerLevel != null) {
                server = playerLevel.getServer();
            } else {
                server = this.machineServer;
            }
            if (server == null) return playerLevel;
            var key = ResourceKey.create(Registries.DIMENSION, machineDim);
            ServerLevel resolved = server.getLevel(key);
            return resolved != null ? resolved : playerLevel;
        } catch (Exception e) {
            return playerLevel;
        }
    }

    /** Convenience overload: resolve machine level from a player reference. */
    protected ServerLevel resolveMachineLevel(@Nullable ServerPlayer player) {
        return resolveMachineLevel(player != null ? player.serverLevel() : null);
    }

    /** Exposed for {@code ParallelCraftGroup} and chain-level dimension resolution. */
    @Nullable
    public ResourceLocation getMachineDim() {
        return machineDim;
    }

    /** Mark this delegate as using the chain-owned committed ledger. */
    public final void useSharedLedger(@Nonnull ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        CraftStorageEndpoint selected = sharedLedger.storageEndpoint();
        if (selected != null) setStorageEndpoint(selected);
        this.usingSharedLedger = true;
    }

    protected void onStorageEndpointChanged() {}

    /** Attach the chain-selected storage backend before private-ledger starts. */
    public final void setStorageEndpoint(@Nullable CraftStorageEndpoint endpoint) {
        if (storageEndpoint != endpoint) onStorageEndpointChanged();
        this.storageEndpoint = endpoint;
    }

    /**
     * 保留执行链已经选定的存储端点；仅在缺失时才允许机器自行解析。
     */
    protected final void resolveStorageEndpointIfMissing(
            Supplier<CraftStorageEndpoint> resolver) {
        if (storageEndpoint != null) return;
        setStorageEndpoint(Objects.requireNonNull(resolver, "resolver").get());
    }

    /** Attach the recursion-wide shared magic reservation to this physical node. */
    public void setMagicResourceTaskReservation(
            @Nullable MagicResourceTaskReservation reservation) {
        this.magicResourceTaskReservation = reservation;
    }

    @Nullable
    protected final MagicResourceTaskReservation magicResourceTaskReservation() {
        return magicResourceTaskReservation;
    }

    /** Called by the chain after {@link #validateAndInit} succeeds. */
    public void setMachineDim(@Nonnull ResourceLocation dim) {
        this.machineDim = dim;
    }

    /** Fallback server for dimension resolution when the player is offline. */
    public void setMachineServer(@Nonnull MinecraftServer server) {
        this.machineServer = server;
    }

    /**
     * Default capture box for the output interceptor: a tight cube around the
     * machine centre. The interceptor now uses position-only matching + newborn
     * filtering ({@code tickCount == 0}), so false captures are naturally rare;
     * the AABB just needs to cover the machine's typical output spawn point.
     * Delegates whose output drops at a known offset (e.g. TLM altar 2 blocks
     * up) should override this with a precise box.
     * <p>
     * Returns null for virtual delegates with no physical machine.
     */
    @Override
    public AABB getOutputCaptureRegion() {
        BlockPos pos = getMachinePos();
        return pos == null ? null : new AABB(pos).inflate(1.5);
    }

    /**
     * Set the concrete output the player asked for (from the JEI ghost slot).
     * Called by the chain after {@link #validateAndInit} succeeds, mirroring
     * {@link #setMachineDim}. Delegates that don't need it simply ignore it.
     */
    public void setTargetOutput(@Nullable ItemStack target) {
        this.targetOutput = target != null && !target.isEmpty() ? target.copy() : null;
    }

    public void setTargetResource(
            @Nullable IntegrationResourceKey target
    ) {
        // 旧执行器只支持物品目标，需要流体目标的适配器自行覆盖。
    }

    /** The concrete output the player asked for, or null if none was supplied. */
    @Nullable
    public ItemStack getTargetOutput() {
        return targetOutput;
    }

    /**
     * Machine-specific cleanup. Called by {@link #recover(ServerPlayer, String)}
     * after the shared-ledger and chunk-load guards.
     */
    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
        // no-op; subclasses with inventory-based machines should override
    }

    /**
     * Whether failure cleanup recovered or invalidated every physical input that
     * the shared ledger would refund. Inventory delegates should return false
     * when an expected input disappeared before cleanup.
     */
    protected boolean isFailureRefundSafe() {
        return false;
    }

    /** Record the exact stacks physically removed by an audited cleanup hook. */
    protected final void recordFailureRecoveredInputs(
            @Nonnull List<ItemStack> recovered) {
        ArrayList<ItemStack> copy = new ArrayList<>();
        for (ItemStack stack : recovered) {
            if (stack != null && !stack.isEmpty()) copy.add(stack.copy());
        }
        failureRecoveredInputs = List.copyOf(copy);
    }

    /**
     * 统一发布回收凭据并结算私有账本。共享账本只能由外层执行链结算。
     * 必须传入实际取回物，不能传入原始订单需求量。
     */
    protected final void settleFailureRecoveredInputs(
            @Nonnull List<ItemStack> recovered, @Nullable ServerPlayer player) {
        recordFailureRecoveredInputs(recovered);
        if (!usingSharedLedger && ledger != null && ledger.isCommitted()) {
            ledger.retainCommittedRefunds(recovered);
            ledger.refundCommittedToEndpoint(storageEndpoint(), player);
        }
    }

    @Nullable
    @Override
    public final List<ItemStack> failureRecoveredInputs() {
        return failureRecoveredInputs;
    }

    /** Release delegate-owned state when the prepared block entity no longer exists. */
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
    }

    /**
     * 世界或主机器区块不可用时，仅认领仍由 delegate 持有或可验证取回的材料。
     * 可审计的适配器可以使用 OperationInputRecovery；不得强制加载区块，
     * 也不得把暂时读不到的机器输入视为已取回。
     */
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
    }

    /** Clear delegate-local transient state when there is no physical machine to clean. */
    protected void clearVirtualState(@Nullable ServerPlayer player) {
    }

    // ── Shared state lifecycle ─────────────────────────────────────

    /**
     * Marks this delegate's operation as terminally settled and reports whether
     * the caller is the first to do so.
     *
     * <p>{@code recover} is guarded centrally because it is {@code final}.
     * {@code cleanup} is implemented per subclass, so a subclass whose
     * completion path is not naturally idempotent should gate on this:
     * {@code if (!markTerminalCleanup()) return;}</p>
     */
    protected final boolean markTerminalCleanup() {
        if (terminalCleanupDone) return false;
        terminalCleanupDone = true;
        return true;
    }

    /** True once a terminal callback has run for this operation. */
    protected final boolean isTerminalCleanupDone() {
        return terminalCleanupDone;
    }

    /** Returns the storage boundary for this delegate. */
    @Nullable
    protected final CraftStorageEndpoint storageEndpoint() {
        return storageEndpoint;
    }

    /** True when this operation has a selected backend, RS or otherwise. */
    protected final boolean hasStorageAccess() {
        return storageEndpoint() != null;
    }

    /** Insert into the selected storage backend and return any remainder. */
    @Nonnull
    protected final ItemStack insertIntoStorage(
            @Nullable ServerPlayer player,
            @Nonnull ItemStack stack,
            boolean simulate) {
        if (stack.isEmpty()) return ItemStack.EMPTY;
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null || player == null) return stack.copy();
        return CraftStorageEndpoint.insertInternal(endpoint, player, stack, simulate).remainder().orElse(ItemStack.EMPTY);
    }

    /** 归还已取出的实物；存储放不下的部分交给玩家，不进入任务收货或材料结算。 */
    protected final void returnPhysicalItem(@Nullable ServerPlayer player, @Nonnull ItemStack stack) {
        ItemStack leftover = insertIntoStorage(player, stack, false);
        if (!leftover.isEmpty() && player != null) ItemHandlerHelper.giveItemToPlayer(player, leftover);
    }

    /** Extract an exact item count through the selected storage backend. */
    @Nonnull
    protected final ItemStack extractExactFromStorage(
            @Nullable ServerPlayer player,
            @Nonnull ItemStack template,
            int amount,
            boolean simulate) {
        if (player == null || amount <= 0) return ItemStack.EMPTY;
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null) return ItemStack.EMPTY;
        var result = materialAccess.extractExact(player, endpoint, template, amount, simulate);
        ItemStack combined = ItemStack.EMPTY;
        for (ItemStack extracted : result.extractedStacks()) {
            if (extracted == null || extracted.isEmpty()) continue;
            if (combined.isEmpty()) combined = extracted.copy();
            else if (MaterialMatcher.equivalentRuntimeFragment(combined, extracted)) {
                combined.grow(extracted.getCount());
            }
        }
        return combined;
    }

    /**
     * Whether failure cleanup reached a loaded machine and ran its inventory
     * cleanup hook. Graph execution uses this to distinguish recoverable
     * in-machine inputs from items that may still be inside an unavailable block.
     */
    public final boolean physicalFailureCleanupCompleted() {
        return physicalFailureCleanupCompleted;
    }

    /**
     * Acquire or release this operation's machine chunk ticket. Repeated calls
     * are idempotent, and release uses the exact level/owner captured at
     * acquisition time rather than mutable subclass fields.
     */
    protected final void forceMachineChunk(@Nullable ServerLevel level,
                                           @Nullable BlockPos owner,
                                           boolean load) {
        if (!load) {
            releaseMachineChunk();
            return;
        }
        if (level == null || owner == null) return;
        if (machineChunkForced) {
            if (forcedChunkLevel == level && owner.equals(forcedChunkOwner)) return;
            releaseMachineChunk();
            if (machineChunkForced) return;
        }

        // Never use a Forge ticket to revive an unloaded target. A ticket may
        // only keep an already-loaded machine chunk resident after start.
        if (!level.hasChunkAt(owner)) return;
        if (ForcedChunkTicketManager.retain(level, owner)) {
            forcedChunkLevel = level;
            forcedChunkOwner = owner.immutable();
            machineChunkForced = true;
        }
    }

    /** Release the exact ticket acquired by {@link #forceMachineChunk}. */
    protected final void releaseMachineChunk() {
        if (!machineChunkForced) return;
        ServerLevel level = forcedChunkLevel;
        BlockPos owner = forcedChunkOwner;
        if (level == null || owner == null) {
            clearForcedChunkState();
            return;
        }
        if (ForcedChunkTicketManager.release(level, owner)) {
            clearForcedChunkState();
        }
    }

    private void clearForcedChunkState() {
        machineChunkForced = false;
        forcedChunkLevel = null;
        forcedChunkOwner = null;
    }

    /**
     * 通用机器前置校验：解析目标维度并确认区块已加载，失败时按统一格式提示玩家。
     * 同时记录机器维度与服务端引用，供离线清理与恢复使用。
     */
    @Nullable
    protected final ServerLevel resolveLoadedMachineLevel(
            ServerPlayer player, @Nullable ResourceLocation dim, BlockPos pos) {
        ServerLevel level = CraftPacketUtils.resolveLevel(player.server, dim, player);
        if (level == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.dim_not_found");
            return null;
        }
        if (!level.hasChunkAt(pos)) {
            CraftChatNotifier.sendError(player, "rsi.error.chunk_unloaded");
            return null;
        }
        setMachineDim(level.dimension().location());
        setMachineServer(player.server);
        return level;
    }

    /**
     * 通用配方解析辅助：查找配方并校验类型，缺失或类型不符时通过统一通知口报错。
     */
    @Nullable
    protected final <R extends Recipe<?>> R resolveRecipe(
            ServerPlayer player, ServerLevel level, ResourceLocation recipeId, Class<R> recipeType) {
        Recipe<?> recipe = level.getRecipeManager().byKey(recipeId).orElse(null);
        if (recipe == null) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.recipe_not_found", recipeId.toString());
            return null;
        }
        if (!recipeType.isInstance(recipe)) {
            CraftChatNotifier.sendError(player, "rsi.generic.error.wrong_recipe_type");
            return null;
        }
        return recipeType.cast(recipe);
    }

    /** Call at end of recover and cleanup — resets all shared state. */
    protected void resetState() {
        releaseMachineChunk();
        if (ledger != null) {
            ledger.close();
        }
        ledger = null;
        sharedLedger = null;
        storageEndpoint = null;
        usingSharedLedger = false;
        machineDim = null;
        machineServer = null;
        targetOutput = null;
        phase = CraftPhase.WAITING_FOR_START;
        seenWarnStates.clear();
    }
}
