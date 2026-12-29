package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.util.ServerLevelLookup;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import java.util.ArrayList;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.CraftChatNotifier;
import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.graph.TaskFluidAccess;
import com.huanghuang.rsintegration.util.ForcedChunkTicketManager;
import com.huanghuang.rsintegration.magic.MagicResourceTaskReservation;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.items.ItemHandlerHelper;
import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/** 机器委托的公共生命周期。子类通过完成检查和清理钩子接入，区块检查及失败结算由基类负责。 */
public abstract class AbstractBatchDelegate implements IBatchDelegate, MachineOperation {
    @Override public MachineOperation machineOperation() { return this; }

    private MaterialAccess materialAccess = MaterialAccess.EXTERNAL;

    public final void setMaterialAccess(MaterialAccess access) {
        this.materialAccess = Objects.requireNonNull(access);
    }

    protected final MaterialAccess materialAccess() { return materialAccess; }

    @Nullable private TaskFluidAccess nodeFluidAccess;

    public final void setNodeFluidAccess(TaskFluidAccess access) {
        nodeFluidAccess = Objects.requireNonNull(access);
    }

    @Nullable
    protected final TaskFluidAccess nodeFluidAccess() { return nodeFluidAccess; }

    private boolean plannedDurabilityReturn;

    public final void setPlannedDurabilityReturn(boolean planned) { plannedDurabilityReturn = planned; }

    protected final boolean hasPlannedDurabilityReturn() { return plannedDurabilityReturn; }

    /** 只退还已确认取回的输入；产物发布仍使用存储端点。 */
    protected final ItemStack refundMaterial(@Nullable ServerPlayer player, ItemStack stack) {
        CraftStorageEndpoint endpoint = storageEndpoint();
        if (endpoint == null || player == null) return stack.copy();
        return materialAccess.refund(player, endpoint, stack).remainder().orElse(stack);
    }

    /** 私有账本只领取已分配材料。启动器明确拒绝前须撤回投放，不自行退款；异常时不猜测实物归属。 */
    protected final boolean startPrivateMaterialOperation(ServerPlayer player, @Nullable List<IngredientSpec> specs,
            @Nullable ResourceKey<Level> dimension, @Nullable BlockPos pos,
            BiPredicate<ServerPlayer, List<ItemStack>> starter, boolean retainLedger) {
        if (specs == null || specs.isEmpty()) return false;
        List<ItemStack> materials = new ArrayList<>(specs.size());
        try (ExtractionLedger privateLedger = materialAccess().newLedger()) {
            CraftStorageEndpoint endpoint = storageEndpoint();
            if (endpoint == null) return false;
            privateLedger.setStorageEndpoint(endpoint);
            for (IngredientSpec spec : specs) {
                if (spec == null || spec.isEmpty()) continue;
                ItemStack reserved = privateLedger.usesTaskAccount()
                        ? privateLedger.reserveAssigned(spec.ingredient(), spec.count(), player, endpoint)
                        : privateLedger.reserve(spec.ingredient(), spec.count(), endpoint, player, dimension, pos);
                if (reserved.isEmpty()) {
                    privateLedger.cancelUncommittedReservations();
                    return false;
                }
                materials.add(reserved.copy());
            }
            if (!privateLedger.commitToEndpoint(endpoint, player)) return false;
            this.usingSharedLedger = false;
            if (privateLedger.committedMatchesSlots(materials) && starter.test(player, materials)) {
                if (retainLedger) ledger = privateLedger;
                return true;
            }
            // 预留返回的单个代表栈可能合并了多种材料，只能按实际扣料明细原路退回。
            privateLedger.refundCommittedToEndpoint(endpoint, player);
            return false;
        }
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

    /** 每个委托只负责一次操作；终结标记不能随本次清理重置。 */
    private boolean terminalCleanupDone;
    /** 只有已加载的机器确实执行过失败清理钩子，才置为真。 */
    private boolean physicalFailureCleanupCompleted;
    @Nullable
    private List<ItemStack> failureRecoveredInputs;

    /** 区块票据归本次操作所有。即使方块实体消失，失败清理仍需用保存的身份释放票据。 */
    @Nullable
    private ServerLevel forcedChunkLevel;
    @Nullable
    private BlockPos forcedChunkOwner;
    private boolean machineChunkForced;

    @Nullable
    protected ResourceLocation machineDim;

    /** 玩家离线时用此服务端引用解析机器所在维度。 */
    @Nullable
    protected MinecraftServer machineServer;

    /** 玩家在 JEI 点击的具体产物，用于区分共用配方 ID 的不同 NBT 结果；客户端未传时为 null。 */
    @Nullable
    protected ItemStack targetOutput;
    protected boolean plannedOutput;

    private final Set<String> seenWarnStates = new HashSet<>();

    /** 每个状态键在一次批处理内最多告警一次，即使多个错误交替出现。 */
    protected void warnOnce(String state, String format, Object... args) {
        if (seenWarnStates.add(state)) {
            RsiCore.LOGGER.warn(format, args);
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

    /** 用于运行时会移除或替换方块实体的机器。 */
    @Nonnull
    protected CraftObservation observeMissingMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockPos pos) {
        return failObservation("machine block entity missing");
    }

    /** 按槽位跟踪加工阶段的委托应覆盖此钩子。 */
    @Nonnull
    protected CraftObservation observeMachineCraft(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        // 发料后首次观察只确认机器出现，避免旧产物或已空的输入槽在进入工作阶段前被判为完成。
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

    /** 调用时区块已加载，方块实体存在且未被移除。 */
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel level, @Nonnull BlockEntity be) {
        return false;
    }

    /**
     * 玩家离线时，按机器所在维度把退款掉在世界中。
     * 链路账本负责退款；委托仍须清理机器中的实体物料，并避免二次退款。
     */
    @Override
    public final void recover(@Nullable ServerPlayer player, String reason) {
        // 清理会重置共享账本标记，重复调用会再次退还链路已覆盖的实体物料。
        if (!markTerminalCleanup()) {
            RsiCore.LOGGER.warn(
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
            // 虚拟委托也可能持有临时产物或准备状态，但清理钩子不能接管外层账本。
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
                RsiCore.LOGGER.warn(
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

    /** 优先使用机器所在维度。无物理机器时用玩家维度；玩家离线时用保存的服务端解析。 */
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

    protected ServerLevel resolveMachineLevel(@Nullable ServerPlayer player) {
        return resolveMachineLevel(player != null ? player.serverLevel() : null);
    }

    @Nullable
    public ResourceLocation getMachineDim() {
        return machineDim;
    }

    public final void useSharedLedger(@Nonnull ExtractionLedger sharedLedger) {
        this.sharedLedger = sharedLedger;
        CraftStorageEndpoint selected = sharedLedger.storageEndpoint();
        if (selected != null) setStorageEndpoint(selected);
        this.usingSharedLedger = true;
    }

    protected void onStorageEndpointChanged() {}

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

    /** 复用整条递归链的魔力预留。 */
    public void setMagicResourceTaskReservation(
            @Nullable MagicResourceTaskReservation reservation) {
        this.magicResourceTaskReservation = reservation;
    }

    @Nullable
    protected final MagicResourceTaskReservation magicResourceTaskReservation() {
        return magicResourceTaskReservation;
    }

    public void setMachineDim(@Nonnull ResourceLocation dim) {
        this.machineDim = dim;
    }

    public void setMachineServer(@Nonnull MinecraftServer server) {
        this.machineServer = server;
    }

    /** 默认捕获范围是机器中心附近。拦截器按位置匹配新生成的掉落物；有固定产物偏移的机器应覆盖此范围。虚拟委托返回 null。 */
    @Override
    public AABB getOutputCaptureRegion() {
        BlockPos pos = getMachinePos();
        return pos == null ? null : new AABB(pos).inflate(1.5);
    }

    public void setTargetOutput(@Nullable ItemStack target) {
        this.plannedOutput = false;
        this.targetOutput = target != null && !target.isEmpty() ? target.copy() : null;
    }

    public final void setTargetOutput(@Nullable ItemStack target, boolean planned) {
        setTargetOutput(target);
        this.plannedOutput = planned;
    }

    public void setTargetResource(
            @Nullable IntegrationResourceKey target
    ) {
        // 旧执行器只支持物品目标，需要流体目标的适配器自行覆盖。
    }

    @Nullable
    public ItemStack getTargetOutput() {
        return targetOutput;
    }

    protected void clearMachineState(BlockEntity be, ServerPlayer player) {
    }

    /** 判断本次清理是否已回收或作废共享账本将退款的所有实体输入。槽内缺少预期材料时应返回 false。 */
    protected boolean isFailureRefundSafe() {
        return false;
    }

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

    /** 已准备的方块实体消失时，释放委托自身持有的状态。 */
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
    }

    /**
     * 世界或主机器区块不可用时，仅认领仍由 delegate 持有或可验证取回的材料。
     * 可审计的适配器可以使用 OperationInputRecovery；不得强制加载区块，
     * 也不得把暂时读不到的机器输入视为已取回。
     */
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
    }

    protected void clearVirtualState(@Nullable ServerPlayer player) {
    }

    /** 尝试标记首次结算。失败回收由基类统一防重；成功清理若非幂等，子类也须先调用此方法。 */
    protected final boolean markTerminalCleanup() {
        if (terminalCleanupDone) return false;
        terminalCleanupDone = true;
        return true;
    }

    protected final boolean isTerminalCleanupDone() {
        return terminalCleanupDone;
    }

    @Nullable
    protected final CraftStorageEndpoint storageEndpoint() {
        return storageEndpoint;
    }

    protected final boolean hasStorageAccess() {
        return storageEndpoint() != null;
    }

    /** 返回插入后剩余的物品。 */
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

    /** 用于区分已执行库存清理和区块不可用；后者的材料可能仍留在机器里。 */
    public final boolean physicalFailureCleanupCompleted() {
        return physicalFailureCleanupCompleted;
    }

    /** 重复获取或释放均幂等；释放使用获取时记录的维度和所有者。 */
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

        // 票据只能维持已加载的机器区块，不得用它唤醒尚未加载的区块。
        if (!level.hasChunkAt(owner)) return;
        if (ForcedChunkTicketManager.retain(level, owner)) {
            forcedChunkLevel = level;
            forcedChunkOwner = owner.immutable();
            machineChunkForced = true;
        }
    }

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
        ServerLevel level = ServerLevelLookup.resolveLevel(player.server, dim, player);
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
