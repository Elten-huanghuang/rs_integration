package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.service.CraftRecipeResolver;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.common.CreateExclusionRules;
import com.huanghuang.rsintegration.mods.create.common.CreateFluidIngredients;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Create 6.0.8 流体机器族（{@link SpoutBatchDelegate} 与 {@link ItemDrainBatchDelegate}）
 * 的公共批量执行基类。
 *
 * <p>核心契约（与 Wave 1 {@code CreateAbstractBatchDelegate} 保持一致）：</p>
 * <ul>
 *     <li>{@link #prepare} 入口先执行 {@link #resetBeforePrepare}，并在调用子类结构与配方校验前
 *     完整初始化 {@code level}/{@code pos}/{@code recipe}/{@code machineDim}/{@code machineServer}/
 *     {@code ownerPlayerId} 与 {@code storageEndpoint}；任何非 {@code READY} 早退或异常都会原子释放
 *     临时锁与区块票据。</li>
 *     <li>通过 {@link CreateMultiMachineLifecycle} 统一管理领地交互权限校验、跨族主机器+辅助块锁
 *     （始终包含主机器 {@code pos} 防止序列装配并发抢机）以及多区块保活票据（绝不强加载未加载区块）。</li>
 *     <li>通过 {@link CreatePhysicalRecovery} 安全归还取消/离线场景下已取出的物理产物与流体凭据，
 *     严禁静默吞容器或泄漏裸 {@code FluidTokenItem}，严格隔离 RS 与超越维度存储端点。</li>
 * </ul>
 */
abstract class CreateFluidBatchDelegateBase extends AbstractBatchDelegate {
    private static final long DEFAULT_STALL_TIMEOUT_TICKS = 600L;

    protected ServerLevel level;
    protected BlockPos pos;
    protected Recipe<?> recipe;
    protected List<IngredientSpec> required = List.of();
    protected final List<ItemStack> remaining = new ArrayList<>();
    protected boolean started;
    protected boolean consumed;
    @Nullable
    protected UUID ownerPlayerId;

    private final CreateMultiMachineLifecycle lifecycle = new CreateMultiMachineLifecycle();
    private long startTick;
    @Nullable
    private Component failureMessage;

    // -------------------------------------------------------------------------
    // 子类扩展钩子
    // -------------------------------------------------------------------------

    protected abstract boolean isRecipe(Recipe<?> candidate);

    /** 校验机器方块实体与结构，返回 {@link PreparationResult#ready()} 或具体可操作错误提示。 */
    protected abstract PreparationResult bindAndValidateStructure(ServerLevel level, BlockPos target);

    /** 执行服务端权威配方校验（通过 {@link CreateFluidRecipeVerifier}），并在容量预检前缓存预期结果。 */
    protected abstract PreparationResult bindAndVerifyRecipe(ServerLevel level, Recipe<?> found);

    protected abstract boolean structureValid();

    protected abstract boolean inputsIdle();

    protected abstract boolean placeInputs(List<ItemStack> materials);

    protected abstract boolean isProcessingFinished(ServerLevel current, BlockEntity be);

    protected abstract List<ItemStack> collectPhysicalOutputs(ServerPlayer player);

    /** 取消或失败时从机器回收尚未被消耗的物理物品与流体。 */
    protected abstract List<ItemStack> recoverPhysicalInputs();

    /** 若取消发生在机器消耗节点之后，安全交付已经产出的物理产物。 */
    protected void deliverPostConsumptionOutputsOnCancel(@Nullable ServerPlayer player) {}

    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        return List.of();
    }

    /** 除主机器外需要协同保活的额外区块坐标，默认与辅助锁坐标一致。 */
    protected List<BlockPos> additionalChunkPositions(ServerLevel level, BlockPos machinePos) {
        return auxiliaryLockPositions(level, machinePos);
    }

    /** 默认在准备期与执行前强制校验领地交互权限。 */
    protected boolean requiresBlockInteractionPermission() {
        return true;
    }

    protected List<FluidStack> expectedFluidOutputs() {
        return List.of();
    }

    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        var handler = ModRecipeHandlers.claimFor(found).winner();
        return handler == null ? null : handler.getIngredients(found);
    }

    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        return PreparationResult.ready();
    }

    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        return MachineCycleProgress.UNKNOWN;
    }

    protected boolean hasProcessingProgress() {
        return false;
    }

    /**
     * 检测物理原料是否在完成前被外部抽走。
     * 由子类控制是否置 {@code consumed}，以确保注液器 Tick-5 前物品被偷时仍能退回槽内未消耗流体。
     */
    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        return false;
    }

    protected long stallTimeoutTicks() {
        return DEFAULT_STALL_TIMEOUT_TICKS;
    }

    protected void onResetSubclassState() {}

    /** 测试缝隙：注入流体凭据物品而不修改全局注册表。 */
    @Nullable
    protected Item overrideFluidTokenItem() {
        return null;
    }

    protected final ItemStack fluidToToken(@Nullable FluidStack fluid) {
        if (fluid == null || fluid.isEmpty()) return ItemStack.EMPTY;
        Item override = overrideFluidTokenItem();
        return override != null
                ? CreateFluidIngredients.tokenFromFluid(fluid, override)
                : CreateFluidIngredients.tokenFromFluid(fluid);
    }

    // -------------------------------------------------------------------------
    // 准备与前置校验（先彻底重置，再初始化上下文，任何早退零污染）
    // -------------------------------------------------------------------------

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        CraftStorageEndpoint preassignedEndpoint = storageEndpoint();
        resetBeforePrepare(preassignedEndpoint);

        boolean ready = false;
        try {
            var server = player.getServer() != null ? player.getServer() : player.server;
            ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(server, dim, player);
            if (!CreateKineticSupport.isPosLoaded(resolvedLevel, target)) {
                return PreparationResult.retry("create fluid machine chunk unloaded",
                        Component.translatable("rsi.create.error.chunk_unloaded"));
            }

            if (requiresBlockInteractionPermission()
                    && !lifecycle.checkPlayerInteract(player, resolvedLevel, target)) {
                return PreparationResult.fatal("player lacks protection permission at create fluid machine",
                        Component.translatable("rsi.create.error.structure"));
            }

            Recipe<?> found = resolveFluidRecipe(resolvedLevel, recipeId);
            if (found == null || CreateExclusionRules.isExcludedRecipe(found) || !isRecipe(found)) {
                return PreparationResult.fatal("create fluid recipe type mismatch or excluded",
                        Component.translatable("rsi.create.error.recipe"));
            }

            // 在调用子类 bindAndValidateStructure / bindAndVerifyRecipe 前先完成全部公共上下文初始化。
            level = resolvedLevel;
            pos = target.immutable();
            recipe = found;
            machineDim = resolvedLevel.dimension().location();
            machineServer = server;
            ownerPlayerId = player.getUUID();

            // 保留执行链已选定的唯一存储端点；仅在缺失时唯一解析（绝不混用 RS 与 BD）。
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, resolvedLevel.dimension(), pos).orElse(null));

            PreparationResult structureResult = bindAndValidateStructure(resolvedLevel, pos);
            if (structureResult.state() != PreparationState.READY) {
                return structureResult;
            }

            List<BlockPos> auxPositions = auxiliaryLockPositions(resolvedLevel, pos);
            for (BlockPos aux : auxPositions) {
                if (aux == null) continue;
                if (!CreateKineticSupport.isPosLoaded(resolvedLevel, aux)) {
                    return PreparationResult.retry("create fluid auxiliary chunk unloaded",
                            Component.translatable("rsi.create.error.chunk_unloaded"));
                }
                if (requiresBlockInteractionPermission()
                        && !lifecycle.checkPlayerInteract(player, resolvedLevel, aux)) {
                    return PreparationResult.fatal("player lacks protection permission at fluid auxiliary block",
                            Component.translatable("rsi.create.error.structure"));
                }
            }

            PreparationResult verifiedResult = bindAndVerifyRecipe(resolvedLevel, found);
            if (verifiedResult.state() != PreparationState.READY) {
                return verifiedResult;
            }

            List<IngredientSpec> specs = resolveRequiredIngredients(found);
            if (specs == null || specs.isEmpty()) {
                return PreparationResult.fatal("create fluid recipe has no valid ingredients",
                        Component.translatable("rsi.create.error.recipe"));
            }
            required = List.copyOf(specs);

            if (storageEndpoint() == null) {
                return PreparationResult.fatal("storage endpoint unavailable",
                        Component.translatable("rsi.create.error.no_storage"));
            }
            if (!canStoreFluidOutputs(player)) {
                return PreparationResult.fatal("fluid storage unavailable or full for output",
                        Component.translatable("rsi.create.error.fluid_storage"));
            }

            // 始终同时锁定主机器 pos 与辅助工作站，杜绝与序列装配等跨 ModType 任务并发抢机。
            if (!lifecycle.acquireLocks(
                    resolvedLevel.dimension().location(),
                    collectWorkstationLockPositions(pos, auxPositions))) {
                return PreparationResult.retry("create fluid machine or auxiliary workstation busy",
                        Component.translatable("rsi.create.error.workstation_busy"));
            }

            if (!inputsIdle()) {
                return PreparationResult.retry("create fluid machine inputs occupied",
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }

            PreparationResult extra = validateMachinePreconditions(player);
            if (extra.state() != PreparationState.READY) {
                return extra;
            }
            ready = true;
            return PreparationResult.ready();
        } finally {
            if (!ready) {
                resetBeforePrepare(preassignedEndpoint);
            }
        }
    }

    /** 在新一轮 {@link #prepare} 入口或早退时清空残留锁、票据与子类状态，保留外层预注入端点。 */
    protected final void resetBeforePrepare(@Nullable CraftStorageEndpoint preservedEndpoint) {
        lifecycle.releaseAll();
        releaseMachineChunk();
        remaining.clear();
        level = null;
        pos = null;
        recipe = null;
        required = List.of();
        started = false;
        consumed = false;
        startTick = 0L;
        failureMessage = null;
        ownerPlayerId = null;
        machineDim = null;
        machineServer = null;
        onResetSubclassState();
        setStorageEndpoint(preservedEndpoint);
    }

    @Nullable
    protected Recipe<?> resolveFluidRecipe(ServerLevel currentLevel, ResourceLocation recipeId) {
        Recipe<?> direct = currentLevel.getRecipeManager().byKey(recipeId).orElse(null);
        if (direct != null) return direct;
        Recipe<?> fromCatalog = CraftRecipeResolver.resolve(currentLevel, recipeId);
        if (fromCatalog != null) return fromCatalog;
        return CreateFluidDynamicRecipeResolver.resolve(currentLevel, recipeId);
    }

    @Override
    public boolean validateAndInit(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        return prepare(player, recipeId, dim, target).state() == PreparationState.READY;
    }

    protected final boolean canStoreFluidOutputs(@Nullable ServerPlayer player) {
        List<FluidStack> fluids = expectedFluidOutputs();
        if (fluids == null || fluids.isEmpty()) return true;
        if (player == null || storageEndpoint() == null
                || !MachineWaterSupply.supportsFluidStorage(storageEndpoint())) {
            return false;
        }
        for (FluidStack fluid : fluids) {
            if (fluid == null || fluid.isEmpty()) continue;
            ItemStack token = fluidToToken(fluid);
            if (token.isEmpty()) return false;
            if (storageEndpoint().insert(player, token, true).status() != StorageOperationStatus.SUCCESS) {
                return false;
            }
        }
        return true;
    }

    @Nullable
    @Override
    public Component validateOutputStorage(@Nonnull ServerPlayer player) {
        return canStoreFluidOutputs(player) ? null
                : Component.translatable("rsi.create.error.fluid_storage");
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (player == null || level == null || pos == null || !structureValid()) return false;
        if (requiresBlockInteractionPermission()) {
            if (!lifecycle.checkPlayerInteract(player, level, pos)) return false;
            List<BlockPos> auxPositions = auxiliaryLockPositions(level, pos);
            if (!auxPositions.isEmpty() && !lifecycle.checkPlayerInteractAll(player, level, auxPositions)) {
                return false;
            }
        }
        if (started) return true;
        return storageEndpoint() != null && inputsIdle() && canStoreFluidOutputs(player);
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(required);
    }

    // -------------------------------------------------------------------------
    // 启动与账本核算
    // -------------------------------------------------------------------------

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (!validateExecutionContext(player)) return false;
        ledger = materialAccess().newLedger();
        ledger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(required.size());
        for (IngredientSpec spec : required) {
            ItemStack material = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), pos, spec.ingredient(), spec.count(), ledger);
            if (material.isEmpty()) {
                ledger.rollback(player);
                return false;
            }
            materials.add(material.copy());
        }
        if (!ledger.commitToEndpoint(storageEndpoint(), player)) return false;
        return start(player, materials);
    }

    @Override
    public boolean startPreparedOperation(
            @Nonnull ServerPlayer player,
            @Nonnull List<ItemStack> materials,
            @Nonnull ExtractionLedger sharedLedger) {
        useSharedLedger(sharedLedger);
        return start(player, materials);
    }

    private boolean start(ServerPlayer player, List<ItemStack> materials) {
        if (started) return false;
        ownerPlayerId = player.getUUID();
        remaining.clear();
        for (ItemStack material : materials) {
            remaining.add(material == null ? ItemStack.EMPTY : material.copy());
        }
        if (materials.size() != required.size() || !validateExecutionContext(player)) return false;
        for (int i = 0; i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            IngredientSpec spec = required.get(i);
            if (material == null || material.isEmpty()
                    || material.getCount() != spec.count()
                    || !IngredientMatcher.test(spec.ingredient(), material)) {
                return false;
            }
        }
        if (!lifecycle.acquireLocks(
                level.dimension().location(),
                collectWorkstationLockPositions(pos, auxiliaryLockPositions(level, pos)))) {
            return false;
        }
        if (!placeInputs(materials)) return false;
        started = true;
        startTick = level.getGameTime();
        markCraftStarted();
        // 使用多机器生命周期独立保活主机器及辅助块所在区块，互不覆盖且绝不强加载。
        lifecycle.retainChunk(level, pos);
        List<BlockPos> extraChunks = additionalChunkPositions(level, pos);
        if (extraChunks != null && !extraChunks.isEmpty()) {
            lifecycle.retainChunks(level, extraChunks);
        }
        return true;
    }

    protected final void placed(int index) {
        if (index >= 0 && index < remaining.size()) {
            remaining.set(index, ItemStack.EMPTY);
        }
    }

    protected final void restoreRemaining(int index, ItemStack stack) {
        if (index >= 0 && index < remaining.size() && stack != null && !stack.isEmpty()) {
            remaining.set(index, stack.copy());
        }
    }

    // -------------------------------------------------------------------------
    // 运行观测与产物交接
    // -------------------------------------------------------------------------

    @Override
    protected boolean isMachineCraftFinished(@Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (!started || !structureValid()) return false;
        boolean done = isProcessingFinished(current, be);
        if (done) consumed = true;
        return done;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(
            @Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (!structureValid()) {
            failureMessage = Component.translatable("rsi.create.error.structure_changed");
            return failObservation("create fluid machine structure changed");
        }
        if (isMachineCraftFinished(current, be)) {
            return doneObservation();
        }
        if (started && detectExternalInputLoss(current, be)) {
            failureMessage = Component.translatable("rsi.create.error.output_removed");
            return failObservation("create fluid machine inputs/outputs disappeared externally");
        }
        observedCycle = sampleCycleProgress(current, be);
        if (hasProcessingProgress()) {
            startTick = current.getGameTime();
        }
        if (current.getGameTime() - startTick > stallTimeoutTicks()) {
            failureMessage = Component.translatable("rsi.create.error.stalled");
            return failObservation("create fluid machine processing stalled");
        }
        return workingObservation();
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return failureMessage;
    }

    @Override
    public boolean failureConsumesInputs(@Nonnull CraftObservation observation) {
        return consumed;
    }

    @Override
    public OperationOutputSource outputSource() {
        return player -> CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                takeVerifiedResults(player), outputContract());
    }

    private List<ItemStack> takeVerifiedResults(ServerPlayer player) {
        if (!started || level == null || pos == null
                || !CreateKineticSupport.isPosLoaded(level, pos)
                || !structureValid()) {
            return List.of();
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return List.of();
        if (!consumed && !isMachineCraftFinished(level, be)) return List.of();
        List<ItemStack> collected = collectPhysicalOutputs(player);
        return collected == null ? List.of() : collected;
    }

    // -------------------------------------------------------------------------
    // 无玩家上下文安全物理回收与幂等清理
    // -------------------------------------------------------------------------

    /**
     * 安全归还已产出的物理物品或流体凭据（委托 {@link CreatePhysicalRecovery}）：
     * <ul>
     *     <li>流体凭据绝不裸掉或塞入背包，满仓/离线强制走 {@code CraftFluidRecovery}；</li>
     *     <li>普通物品优先写回原存储端点（含离线无玩家写回），满仓/断开时在线给背包、离线安全掉落至机器坐标。</li>
     * </ul>
     */
    protected final void returnPhysicalOutputSafely(@Nullable ServerPlayer player, @Nonnull ItemStack stack) {
        returnPhysicalOutputSafely(player, stack, pos);
    }

    protected final void returnPhysicalOutputSafely(
            @Nullable ServerPlayer player, @Nonnull ItemStack stack, @Nullable BlockPos dropPos) {
        CreatePhysicalRecovery.returnPhysicalItemSafely(
                player, machineServer, ownerPlayerId, storageEndpoint(),
                level, dropPos != null ? dropPos : pos, stack);
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = collectRemainingInputs();
        boolean finished = structureValid() && isMachineCraftFinished(level, be);
        if (structureValid()) {
            if (consumed || finished) {
                consumed = true;
                deliverPostConsumptionOutputsOnCancel(player);
            } else {
                List<ItemStack> physical = recoverPhysicalInputs();
                if (physical != null) {
                    for (ItemStack stack : physical) {
                        if (stack != null && !stack.isEmpty()) recovered.add(stack.copy());
                    }
                }
            }
        }
        settleFailureRecoveredInputs(recovered, player);
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(collectRemainingInputs(), player);
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        // 绝不强加载未加载区块，也不虚报未触达的机器内物品为已回收。
        settleFailureRecoveredInputs(collectRemainingInputs(), player);
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    public void releasePreparationResources() {
        lifecycle.releaseAll();
    }

    @Override
    public void cleanup(@Nullable ServerPlayer player) {
        if (!markTerminalCleanup()) return;
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    protected void resetState() {
        lifecycle.releaseAll();
        remaining.clear();
        started = false;
        consumed = false;
        startTick = 0L;
        failureMessage = null;
        ownerPlayerId = null;
        onResetSubclassState();
        super.resetState();
    }

    @Nonnull
    @Override
    public BlockPos getMachinePos() {
        return pos;
    }

    protected final CreateMultiMachineLifecycle machineLifecycle() {
        return lifecycle;
    }

    protected final boolean hasActiveLockAt(@Nullable BlockPos targetPos) {
        return targetPos != null && level != null
                && lifecycle.holdsLock(level.dimension().location(), targetPos);
    }

    private static Set<BlockPos> collectWorkstationLockPositions(BlockPos primaryPos, List<BlockPos> auxPositions) {
        Set<BlockPos> lockPositions = new LinkedHashSet<>();
        lockPositions.add(primaryPos.immutable());
        if (auxPositions != null) {
            for (BlockPos aux : auxPositions) {
                if (aux != null) lockPositions.add(aux.immutable());
            }
        }
        return lockPositions;
    }

    private List<ItemStack> collectRemainingInputs() {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : remaining) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        remaining.clear();
        return out;
    }
}
