package com.huanghuang.rsintegration.mods.create.common;

import com.huanghuang.rsintegration.crafting.ExtractionLedger;
import com.huanghuang.rsintegration.crafting.batch.AbstractBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.MaterialPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationOutputSource;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftEndpointSelection;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.recipe.ModRecipeHandlers;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.util.ServerLevelLookup;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fluids.FluidStack;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

/**
 * Create 6.0.8 机器共享的 {@link AbstractBatchDelegate} 执行基类。
 *
 * <p>核心保障：</p>
 * <ul>
 *     <li>单次合成严格绑定唯一存储端点（RS 与 BD 严格独立，绝不合并库存）。</li>
 *     <li>严禁强制加载区块（全程仅使用 {@link CreateKineticSupport#isPosLoaded} 检查已加载区块）。</li>
 *     <li>{@link #prepare} 先彻底清空前次残留状态，再先写入 {@code level}/{@code pos}/{@code machineDim}/
 *     {@code machineServer}/{@code ownerPlayerId}/{@code recipe}/{@code required}/{@code storageEndpoint}，
 *     最后调用子类 {@code bindMachine}/{@code structureValid}/{@code validateMachinePreconditions}；
 *     任何提前失败或异常路径都会自动释放临时获取的锁与区块票据并清空污染状态。</li>
 *     <li>通过 {@link CreateMultiMachineLifecycle} 统一管理多机器区块保活票据、跨族工作站锁与
 *     {@code ProtectionChecker} 交互权限校验。</li>
 *     <li>通过 {@link CreatePhysicalRecovery} 提供无玩家上下文安全物理物品/流体回收（绝不吞物、绝不泄漏裸
 *     {@link FluidTokenItem}），且在断电/缺热/过载期间暂停停滞计时（{@code unpoweredTicks}）。</li>
 * </ul>
 */
public abstract class CreateAbstractBatchDelegate extends AbstractBatchDelegate {
    private static final long DEFAULT_STALL_TIMEOUT_TICKS = 2400L;

    protected ServerLevel level;
    protected BlockPos pos;
    protected Recipe<?> recipe;
    protected List<IngredientSpec> required = List.of();
    protected final List<ItemStack> remaining = new ArrayList<>();
    protected boolean started;
    protected boolean consumed;
    @Nullable
    protected UUID ownerPlayerId;

    private final CreateMultiMachineLifecycle lifecycle;
    private long startTick;
    private long unpoweredTicks;
    @Nullable
    private Component failureMessage;

    protected CreateAbstractBatchDelegate() {
        this.lifecycle = new CreateMultiMachineLifecycle();
    }

    CreateAbstractBatchDelegate(CreateMultiMachineLifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    // -------------------------------------------------------------------------
    // 子类必须实现的核心钩子
    // -------------------------------------------------------------------------

    protected abstract boolean isRecipe(Recipe<?> candidate);

    protected abstract boolean bindMachine(ServerLevel level, BlockEntity root);

    protected abstract boolean structureValid();

    protected abstract boolean inputsIdle();

    protected abstract boolean isPowered();

    protected abstract boolean placeInputs(List<ItemStack> materials);

    protected abstract boolean isProcessingFinished(ServerLevel current, BlockEntity be);

    protected abstract List<ItemStack> collectPhysicalOutputs(ServerPlayer player);

    protected abstract List<ItemStack> recoverPhysicalInputs();

    // -------------------------------------------------------------------------
    // 子类可选覆写钩子
    // -------------------------------------------------------------------------

    /** 需要跨 ModType 独占锁定的辅助方块坐标（例如工作盆、置物台、多合成器阵列）。 */
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel level, BlockPos machinePos) {
        return List.of();
    }

    /**
     * 是否在 {@link #prepare}/{@link #start} 中默认将主机器坐标 {@code pos} 一并纳入
     * {@link CreateWorkstationLocks} 跨 {@code ModType} 独占锁。
     *
     * <p>默认返回 {@code true}：所有常规单机与多块 Create 机器（含无辅助底座的 {@code create_saw}、
     * {@code create_millstone} 及带底座的 {@code create_press}/{@code create_deployer} 等）均自动锁定
     * {@code [pos, auxiliaryLockPositions...]}，从根源阻断普通机器任务与 {@code create_sequenced_assembly}
     * 跨 {@code ModType} 并发争抢同一台物理机器。</p>
     */
    protected boolean lockPrimaryMachinePosition() {
        return true;
    }

    /** 除主机器坐标外需要一并保活的已加载坐标（默认与辅助锁坐标一致）。 */
    protected List<BlockPos> additionalChunkPositions(ServerLevel level, BlockPos machinePos) {
        return auxiliaryLockPositions(level, machinePos);
    }

    /** 启动前需校验流体存储容量的预期流体产物。 */
    protected List<FluidStack> expectedFluidOutputs() {
        return List.of();
    }

    /** 配方解析钩子：默认查 {@code RecipeManager}，虚拟配方子类可覆写。 */
    @Nullable
    protected Recipe<?> resolveTargetRecipe(ServerLevel currentLevel, ResourceLocation recipeId) {
        return currentLevel.getRecipeManager().byKey(recipeId).orElse(null);
    }

    /** 配方材料提取钩子：默认委托胜出的 {@code ModRecipeHandler}。 */
    @Nullable
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        var handler = ModRecipeHandlers.claimFor(found).winner();
        return handler == null ? null : handler.getIngredients(found);
    }

    /** 机器专属前置校验（如储罐容量、过滤槽、工作盆无侧向出料嘴、序列装配多机解析）。 */
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        return PreparationResult.ready();
    }

    /** 是否在 {@link #prepare} 阶段检查领地交互权限；默认启用，特殊虚拟/测试子类可调整。 */
    protected boolean requiresBlockInteractionPermission() {
        return true;
    }

    protected Component unpoweredMessage() {
        return Component.translatable("rsi.create.error.no_power");
    }

    protected int requiredMaterialCount(IngredientSpec spec) {
        return spec.count();
    }

    protected boolean hasProcessingProgress() {
        return false;
    }

    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        return MachineCycleProgress.UNKNOWN;
    }

    protected boolean detectExternalInputLoss(ServerLevel current, BlockEntity be) {
        return false;
    }

    protected long stallTimeoutTicks() {
        return DEFAULT_STALL_TIMEOUT_TICKS;
    }

    protected void onResetSubclassState() {}

    // -------------------------------------------------------------------------
    // 准备与前置校验（先彻底重置，再完整初始化上下文，任何早退不留污染）
    // -------------------------------------------------------------------------

    @Override
    public PreparationResult prepare(
            @Nonnull ServerPlayer player,
            @Nonnull ResourceLocation recipeId,
            @Nullable ResourceLocation dim,
            @Nonnull BlockPos target) {
        // 先保留外层执行链可能已通过 setStorageEndpoint/useSharedLedger 注入的端点。
        CraftStorageEndpoint preassignedEndpoint = storageEndpoint();
        resetBeforePrepare(preassignedEndpoint);

        boolean ready = false;
        try {
            var server = player.getServer() != null ? player.getServer() : player.server;
            ServerLevel resolvedLevel = ServerLevelLookup.resolveLevel(server, dim, player);
            if (!CreateKineticSupport.isPosLoaded(resolvedLevel, target)) {
                return PreparationResult.retry("create machine chunk unloaded",
                        Component.translatable("rsi.create.error.chunk_unloaded"));
            }

            if (requiresBlockInteractionPermission()
                    && !lifecycle.checkPlayerInteract(player, resolvedLevel, target)) {
                return PreparationResult.fatal("player lacks protection permission at create machine",
                        Component.translatable("rsi.create.error.structure"));
            }

            Recipe<?> found = resolveTargetRecipe(resolvedLevel, recipeId);
            if (found == null || CreateExclusionRules.isExcludedRecipe(found) || !isRecipe(found)) {
                return PreparationResult.fatal("create recipe type mismatch or excluded",
                        Component.translatable("rsi.create.error.recipe"));
            }

            BlockEntity root = resolvedLevel.getBlockEntity(target);
            if (root == null || root.isRemoved()) {
                return PreparationResult.fatal("create machine block entity missing",
                        Component.translatable("rsi.create.error.structure"));
            }

            // 在调用 bindMachine / structureValid / resolveRequiredIngredients / validateMachinePreconditions
            // 之前，先完整初始化全部公共上下文，避免依赖 pos/level/recipe/ownerPlayerId/endpoint 的子类误判失败。
            level = resolvedLevel;
            pos = target.immutable();
            recipe = found;
            machineDim = resolvedLevel.dimension().location();
            machineServer = player.getServer() != null ? player.getServer() : player.server;
            ownerPlayerId = player.getUUID();

            // 保留执行链已选定的存储端点；仅在缺失时唯一解析（严格 RS vs BD 隔离，绝不合并）。
            resolveStorageEndpointIfMissing(() -> CraftEndpointSelection
                    .resolveEndpointForCraft(player, resolvedLevel.dimension(), pos).orElse(null));

            if (!bindMachine(resolvedLevel, root) || !structureValid()) {
                return PreparationResult.fatal("create machine structure invalid",
                        Component.translatable("rsi.create.error.structure"));
            }

            List<BlockPos> auxPositions = auxiliaryLockPositions(resolvedLevel, pos);
            if (auxPositions != null) {
                for (BlockPos aux : auxPositions) {
                    if (aux == null) continue;
                    if (!CreateKineticSupport.isPosLoaded(resolvedLevel, aux)) {
                        return PreparationResult.retry("create auxiliary chunk unloaded",
                                Component.translatable("rsi.create.error.chunk_unloaded"));
                    }
                    if (requiresBlockInteractionPermission()
                            && !lifecycle.checkPlayerInteract(player, resolvedLevel, aux)) {
                        return PreparationResult.fatal("player lacks protection permission at auxiliary block",
                                Component.translatable("rsi.create.error.structure"));
                    }
                }
            }

            List<IngredientSpec> specs = resolveRequiredIngredients(found);
            if (specs == null || specs.isEmpty()) {
                return PreparationResult.fatal("create recipe has no valid ingredients",
                        Component.translatable("rsi.create.error.recipe"));
            }
            required = List.copyOf(specs);

            if (storageEndpoint() == null) {
                return PreparationResult.fatal("storage endpoint unavailable",
                        Component.translatable("rsi.create.error.no_storage"));
            }
            if (!canStoreFluidOutputs(player)) {
                return PreparationResult.fatal("fluid storage unavailable for create output",
                        Component.translatable("rsi.create.error.fluid_storage"));
            }
            List<BlockPos> lockPositions = collectWorkstationLockPositions(pos, auxPositions);
            if (!acquireWorkstationLocks(resolvedLevel.dimension().location(), lockPositions)) {
                return PreparationResult.retry("create workstation busy",
                        Component.translatable("rsi.create.error.workstation_busy"));
            }

            if (!inputsIdle()) {
                return PreparationResult.retry("create machine inputs occupied",
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }
            if (!isPowered()) {
                return PreparationResult.waiting("create machine lacks kinetic power or heat",
                        unpoweredMessage());
            }

            PreparationResult extra = validateMachinePreconditions(player);
            if (extra.state() != PreparationState.READY) {
                return extra;
            }
            ready = true;
            return PreparationResult.ready();
        } finally {
            if (!ready) {
                // 准备未就绪或抛出异常：彻底释放本次临时锁/票据并清除半初始化状态，保留外层预注入存储端点。
                resetBeforePrepare(preassignedEndpoint);
            }
        }
    }

    /**
     * 在新一轮 {@link #prepare} 开始或失败早退时彻底清空本执行器状态，
     * 防止上一次准备或失败的残留字段/锁/区块票据污染本次准备。
     */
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
        unpoweredTicks = 0L;
        failureMessage = null;
        ownerPlayerId = null;
        machineDim = null;
        machineServer = null;
        onResetSubclassState();
        setStorageEndpoint(preservedEndpoint);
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
            ItemStack token = FluidTokenItem.token(fluid);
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
            if (!lifecycle.checkPlayerInteract(player, level, pos)) {
                return false;
            }
            List<BlockPos> auxPositions = auxiliaryLockPositions(level, pos);
            if (auxPositions != null) {
                for (BlockPos aux : auxPositions) {
                    if (aux != null && !lifecycle.checkPlayerInteract(player, level, aux)) {
                        return false;
                    }
                }
            }
        }
        if (started) return true;
        return storageEndpoint() != null
                && inputsIdle()
                && isPowered()
                && canStoreFluidOutputs(player);
    }

    @Nonnull
    @Override
    public MaterialPlan materialPlan() {
        return MaterialPlan.graphSlots(required);
    }

    // -------------------------------------------------------------------------
    // 操作启动与账本提交
    // -------------------------------------------------------------------------

    @Override
    public boolean startSingleOperation(@Nonnull ServerPlayer player) {
        if (!validateExecutionContext(player)) return false;
        ownerPlayerId = player.getUUID();
        ledger = materialAccess().newLedger();
        ledger.setStorageEndpoint(storageEndpoint());
        List<ItemStack> materials = new ArrayList<>(required.size());
        for (IngredientSpec spec : required) {
            ItemStack material = MaterialAccess.ensureMaterialAvailable(
                    player, level.dimension(), pos, spec.ingredient(),
                    requiredMaterialCount(spec), ledger);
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
        ownerPlayerId = player.getUUID();
        useSharedLedger(sharedLedger);
        return start(player, materials);
    }

    private boolean start(ServerPlayer player, List<ItemStack> materials) {
        if (started) return false;
        ownerPlayerId = player.getUUID();
        remaining.clear();
        // 完整留存所有已提交材料副本，确保任何启动前/投料中途失败都能精确按实物退款。
        for (ItemStack material : materials) {
            remaining.add(material == null ? ItemStack.EMPTY : material.copy());
        }
        if (materials.size() != required.size() || !validateExecutionContext(player)) return false;
        for (int i = 0; i < materials.size(); i++) {
            ItemStack material = materials.get(i);
            IngredientSpec spec = required.get(i);
            if (material == null || material.isEmpty()
                    || material.getCount() != requiredMaterialCount(spec)
                    || !IngredientMatcher.test(spec.ingredient(), material)) {
                return false;
            }
        }
        List<BlockPos> lockPositions = collectWorkstationLockPositions(
                pos, auxiliaryLockPositions(level, pos));
        if (!acquireWorkstationLocks(level.dimension().location(), lockPositions)) {
            return false;
        }
        if (!placeInputs(materials)) return false;
        started = true;
        startTick = level.getGameTime();
        unpoweredTicks = 0L;
        markCraftStarted();
        retainMachineChunk(level, pos);
        List<BlockPos> extraChunks = additionalChunkPositions(level, pos);
        if (extraChunks != null && !extraChunks.isEmpty()) {
            lifecycle.retainChunks(level, extraChunks);
        }
        return true;
    }

    /** 标记第 {@code index} 槽材料已实际投入机器。 */
    protected final void placed(int index) {
        if (index >= 0 && index < remaining.size()) {
            remaining.set(index, ItemStack.EMPTY);
        }
    }

    /** 标记第 {@code index} 槽中已有 {@code count} 件实际投入机器。 */
    protected final void placedPartial(int index, int count) {
        if (index < 0 || index >= remaining.size() || count <= 0) return;
        ItemStack stack = remaining.get(index);
        if (stack.isEmpty()) return;
        if (count >= stack.getCount()) {
            remaining.set(index, ItemStack.EMPTY);
        } else {
            stack.shrink(count);
        }
    }

    // -------------------------------------------------------------------------
    // 运行观测、真实进度汇报与断电停滞计时暂停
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
            return failObservation("create machine structure changed");
        }
        if (isMachineCraftFinished(current, be)) {
            return doneObservation();
        }
        if (started && detectExternalInputLoss(current, be)) {
            consumed = true;
            failureMessage = Component.translatable("rsi.create.error.output_removed");
            return failObservation("create machine inputs/outputs disappeared externally");
        }
        observedCycle = sampleCycleProgress(current, be);
        if (hasProcessingProgress()) {
            startTick = current.getGameTime();
            unpoweredTicks = 0L;
        }
        if (!isPowered()) {
            unpoweredTicks++;
        }
        if (current.getGameTime() - startTick - unpoweredTicks > stallTimeoutTicks()) {
            failureMessage = Component.translatable("rsi.create.error.stalled");
            return failObservation("create machine processing stalled");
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

    // -------------------------------------------------------------------------
    // 真实产物移交（严禁凭配方模板伪造产物）
    // -------------------------------------------------------------------------

    @Override
    public OperationOutputSource outputSource() {
        return player -> CreateProcessingOutputSemantics.buildIdentifiedHandoff(
                takeVerifiedResults(player), outputContract(), outputOperations());
    }

    /** 产物端口按单份配方声明，实物归属按本次实际执行次数核算。 */
    protected int outputOperations() {
        return 1;
    }

    private List<ItemStack> takeVerifiedResults(ServerPlayer player) {
        if (!started || level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)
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
    // 无玩家上下文安全物理回收辅助（供所有子类统一调用）
    // -------------------------------------------------------------------------

    /**
     * 安全归还已取出的物理物品或流体凭据（支持 {@code player == null} / 离线）。
     * 绝不静默吞物，也绝不掉落裸 {@link FluidTokenItem}。
     */
    protected final void returnPhysicalItemSafely(
            @Nullable ServerPlayer player,
            @Nullable ItemStack stack,
            @Nullable BlockPos dropPos) {
        CreatePhysicalRecovery.returnPhysicalItemSafely(
                player, machineServer, ownerPlayerId, storageEndpoint(),
                level, dropPos != null ? dropPos : pos, stack);
    }

    protected final void returnPhysicalItemSafely(
            @Nullable ServerPlayer player, @Nullable ItemStack stack) {
        returnPhysicalItemSafely(player, stack, pos);
    }

    protected final void returnPhysicalItemsSafely(
            @Nullable ServerPlayer player,
            @Nullable Collection<ItemStack> stacks,
            @Nullable BlockPos dropPos) {
        CreatePhysicalRecovery.returnPhysicalItemsSafely(
                player, machineServer, ownerPlayerId, storageEndpoint(),
                level, dropPos != null ? dropPos : pos, stacks);
    }

    /** 安全归还已实际抽出的流体（网络满或离线时强制经 {@code CraftFluidRecovery} 持久化恢复）。 */
    protected final void returnPhysicalFluidSafely(
            @Nullable ServerPlayer player, @Nullable FluidStack fluid) {
        CreatePhysicalRecovery.returnPhysicalFluidSafely(
                player, machineServer, ownerPlayerId, storageEndpoint(), fluid);
    }

    @Nullable
    protected final ServerPlayer resolveOwnerPlayer(@Nullable ServerPlayer player) {
        return CreatePhysicalRecovery.resolveOnlinePlayer(player, machineServer, ownerPlayerId);
    }

    // -------------------------------------------------------------------------
    // 多机器区块保活与锁生命周期辅助
    // -------------------------------------------------------------------------

    protected final CreateMultiMachineLifecycle machineLifecycle() {
        return lifecycle;
    }

    /** 为指定已加载机器坐标申请保活票据，不覆盖本委托已持有的其他区块票据。 */
    protected final boolean retainMachineChunk(@Nullable ServerLevel targetLevel, @Nullable BlockPos targetPos) {
        return lifecycle.retainChunk(targetLevel, targetPos);
    }

    protected final boolean retainMachineChunks(
            @Nullable ServerLevel targetLevel, @Nullable Collection<BlockPos> positions) {
        return lifecycle.retainChunks(targetLevel, positions);
    }

    protected final boolean canOwnerInteract(
            @Nullable ServerPlayer player, @Nullable ServerLevel targetLevel, @Nullable BlockPos targetPos) {
        ServerPlayer resolved = resolveOwnerPlayer(player);
        return lifecycle.checkPlayerInteract(resolved, targetLevel, targetPos);
    }

    // -------------------------------------------------------------------------
    // 失败回收、清理与幂等状态重置
    // -------------------------------------------------------------------------

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        List<ItemStack> recovered = collectRemainingInputs();
        if (structureValid() && !consumed && !isMachineCraftFinished(level, be)) {
            List<ItemStack> physical = recoverPhysicalInputs();
            if (physical != null) {
                for (ItemStack stack : physical) {
                    if (stack != null && !stack.isEmpty()) recovered.add(stack.copy());
                }
            }
        }
        settleFailureRecoveredInputs(recovered, resolveOwnerPlayer(player));
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settleFailureRecoveredInputs(collectRemainingInputs(), resolveOwnerPlayer(player));
        lifecycle.releaseAll();
        resetState();
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        // 绝不强加载未加载区块，也绝不把无法核实取回的机器内物品冒充为已回收。
        settleFailureRecoveredInputs(collectRemainingInputs(), resolveOwnerPlayer(player));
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
        level = null;
        pos = null;
        recipe = null;
        required = List.of();
        started = false;
        consumed = false;
        startTick = 0L;
        unpoweredTicks = 0L;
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

    protected final long unpoweredTicks() {
        return unpoweredTicks;
    }

    protected final boolean hasActiveLockAt(@Nullable BlockPos auxPos) {
        return auxPos != null && level != null
                && lifecycle.holdsLock(level.dimension().location(), auxPos);
    }

    private List<ItemStack> collectRemainingInputs() {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : remaining) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        remaining.clear();
        return out;
    }

    private List<BlockPos> collectWorkstationLockPositions(
            @Nullable BlockPos machinePos, @Nullable List<BlockPos> auxPositions) {
        LinkedHashSet<BlockPos> positions = new LinkedHashSet<>();
        if (lockPrimaryMachinePosition() && machinePos != null) {
            positions.add(machinePos.immutable());
        }
        if (auxPositions != null) {
            for (BlockPos aux : auxPositions) {
                if (aux != null) {
                    positions.add(aux.immutable());
                }
            }
        }
        return List.copyOf(positions);
    }

    private boolean acquireWorkstationLocks(ResourceLocation dim, List<BlockPos> positions) {
        return lifecycle.acquireLocks(dim, positions);
    }

    protected final void releaseWorkstationLocks() {
        lifecycle.releaseAllLocks();
    }
}
