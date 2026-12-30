package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.OutputProbability;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.Cell;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.CrafterState;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementPlan;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.PlacementSlot;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyError;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.huanghuang.rsintegration.recipe.RecipeOutputSpec;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.block.entity.BlockEntity;

import javax.annotation.Nonnull;
import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Create 6.0.8 动力合成器阵列（{@code create:mechanical_crafting} 与 {@code create:automatic_shaped}）
 * 真实物理批量执行器。
 *
 * <p>核心安全与性能不变量：</p>
 * <ul>
 *     <li>通过 {@link CreateMultiMachineLifecycle} 统一锁定并保活整个阵列全部成员坐标与出口容器，
 *     同时在准备期与关键投料前复核每一格合成器与出口容器的 {@code ProtectionChecker} 权限。</li>
 *     <li>逐格直接调用 {@code crafter.getInventory().insertItem(0, ...)} 投料（严禁走
 *     {@code getCapability(ITEM_HANDLER)}，避免 {@code ConnectedInput} 错位）。</li>
 *     <li>输出归属与捕获委托给 {@link MechanicalCrafterOutputCollector}：空置物台 / 专用空容器按
 *     {@code (主产物 ∪ 预期剩余物)} 白名单预算抽取，绝不误取他人/管道放入的无关物品；开放空气出口
 *     严禁通配捕获且关闭捕获区绝不静默丢物。</li>
 *     <li>热路径 NBT 降频：每 tick 最多读取终端 1 次 {@code write(tag, false)} 并复用快照，
 *     {@code sampleCycleProgress()} 使用零 NBT 的 {@code craftingItemPresent()} 估算汇合进度
 *     （5×5 阵列从每 tick ~50 次骤降至 ≤1 次）。</li>
 *     <li>离线与无玩家取消统一通过 {@code returnPhysicalItemsSafely}（{@code CreatePhysicalRecovery}）
 *     安全归还，绝不静默吞物、绝不二次退款。</li>
 * </ul>
 */
public final class MechanicalCrafterBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long TOTAL_CYCLE_TICKS = 3000L;

    private record PlacedCellRecord(int ingredientIndex, ItemStack stack) {}

    private final MechanicalCrafterOutputCollector outputCollector;
    @Nullable
    private final CreateMultiMachineLifecycle.InteractionPolicy permissionOverride;

    public MechanicalCrafterBatchDelegate() {
        this(null, null);
    }

    /** 同包单元测试构造器：支持注入权限校验策略桩验证领地拒绝场景。 */
    MechanicalCrafterBatchDelegate(@Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride) {
        this(permissionOverride, null);
    }

    /** 同包单元测试构造器：支持同时注入权限策略与世界捕获工厂桩。 */
    MechanicalCrafterBatchDelegate(
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride,
            @Nullable MechanicalCrafterOutputCollector.WorldCaptureArmer captureArmer) {
        this.outputCollector = captureArmer != null
                ? new MechanicalCrafterOutputCollector(captureArmer)
                : new MechanicalCrafterOutputCollector();
        this.permissionOverride = permissionOverride;
    }

    @Nullable
    private GridLayout layout;
    @Nullable
    private TopologyError topologyError;
    @Nullable
    private PlacementPlan placementPlan;
    @Nullable
    private MechanicalCrafterBlockEntity terminal;

    private final Map<BlockPos, PlacedCellRecord> placedPerCell = new LinkedHashMap<>();

    private boolean sawNonIdle;
    private CrafterState currentTickTerminalState = new CrafterState(MechanicalCrafterTopology.PHASE_IDLE, 0);
    private String lastTerminalPhase = MechanicalCrafterTopology.PHASE_IDLE;
    private int lastTerminalCountdown;
    private boolean progressObserved;
    @Nullable
    private Component customFailureMessage;

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return MechanicalCrafterRecipeHandler.isSupportedByCrafter(candidate);
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        return MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(found);
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        layout = null;
        topologyError = null;
        placementPlan = null;
        terminal = null;
        outputCollector.reset();

        if (!(root instanceof MechanicalCrafterBlockEntity anchor)) {
            topologyError = TopologyError.EMPTY_CHAIN;
            return false;
        }
        TopologyResult result = MechanicalCrafterTopology.analyzeChain(currentLevel, anchor);
        if (!result.valid()) {
            topologyError = result.error();
            return false;
        }
        layout = result.layout();
        terminal = CreateKineticSupport.loadedBlockEntity(
                currentLevel, layout.terminalPos(), MechanicalCrafterBlockEntity.class);
        if (terminal == null || terminal.isRemoved()) {
            topologyError = TopologyError.NO_TERMINAL;
            return false;
        }

        outputCollector.detectOutputTarget(currentLevel, terminal);
        return true;
    }

    @Override
    protected List<BlockPos> auxiliaryLockPositions(ServerLevel currentLevel, BlockPos machinePos) {
        if (layout == null) return List.of();
        List<BlockPos> locks = new ArrayList<>(layout.cells().size() + 1);
        locks.addAll(layout.allPositions());
        BlockPos outPos = outputCollector.outputPos();
        // 只要存在出口目标（置物台或容器），都纳入跨 ModType 独占锁与领地权限校验。
        if (outPos != null && outputCollector.hasOutputContainer()) {
            locks.add(outPos);
        }
        return locks;
    }

    @Override
    protected List<BlockPos> additionalChunkPositions(ServerLevel currentLevel, BlockPos machinePos) {
        if (layout == null) return List.of();
        List<BlockPos> positions = new ArrayList<>(layout.cells().size() + 1);
        positions.addAll(layout.allPositions());
        BlockPos outPos = outputCollector.outputPos();
        if (outPos != null) {
            positions.add(outPos);
        }
        return positions;
    }

    @Override
    protected boolean structureValid() {
        if (level == null || layout == null || terminal == null || terminal.isRemoved()) {
            return false;
        }
        if (!CreateKineticSupport.isPosLoaded(level, layout.terminalPos())) return false;
        if (level.getBlockEntity(layout.terminalPos()) != terminal) return false;
        for (Cell cell : layout.cells()) {
            if (!CreateKineticSupport.isPosLoaded(level, cell.pos())) return false;
            MechanicalCrafterBlockEntity be = CreateKineticSupport.loadedBlockEntity(
                    level, cell.pos(), MechanicalCrafterBlockEntity.class);
            if (be == null || be.isRemoved()) return false;
        }
        BlockPos outPos = outputCollector.outputPos();
        if (outPos != null && !CreateKineticSupport.isPosLoaded(level, outPos)) {
            return false;
        }
        return true;
    }

    @Override
    protected boolean inputsIdle() {
        if (!structureValid() || layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity be = resolveCellBe(cell);
            if (be == null) return false;
            if (be.craftingItemPresent()) return false;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(be))) {
                return false;
            }
        }
        return outputCollector.isOutputTargetIdle(level);
    }

    @Override
    protected boolean isPowered() {
        if (!structureValid() || layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity be = resolveCellBe(cell);
            if (!CreateKineticSupport.isPowered(be, false)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (!super.validateExecutionContext(player)) return false;
        if (requiresBlockInteractionPermission() && layout != null) {
            if (!checkArrayAndOutputPermissions(player)) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        if (topologyError != null) {
            return PreparationResult.fatal(
                    "mechanical crafter topology invalid: " + topologyError,
                    MechanicalCrafterTopology.errorComponent(topologyError));
        }
        if (layout == null || recipe == null || terminal == null) {
            return PreparationResult.fatal(
                    "mechanical crafter not initialized",
                    Component.translatable("rsi.create.error.crafter_structure"));
        }

        // 重新分析最新拓扑（防止槽盖或连线刚被修改）并适配配方布局。
        TopologyResult fresh = MechanicalCrafterTopology.analyzeChain(level, terminal);
        if (!fresh.valid()) {
            return PreparationResult.fatal(
                    "mechanical crafter topology changed: " + fresh.error(),
                    MechanicalCrafterTopology.errorComponent(fresh.error()));
        }
        layout = fresh.layout();
        placementPlan = MechanicalCrafterTopology.fitRecipe(layout, recipe, required).orElse(null);
        if (placementPlan == null) {
            return PreparationResult.fatal(
                    "mechanical crafter grid cannot fit recipe " + recipe.getId(),
                    Component.translatable("rsi.create.error.crafter_layout_mismatch"));
        }

        // 如果存在出口容器（且不是空置物台），在绑定时先不强制权限（等 prepare 传入 player 后校验）。
        // 但若玩家已经存在且缺少对全阵列或出口容器的交互权限，则立即拒绝。
        if (player != null && requiresBlockInteractionPermission()) {
            if (!checkArrayAndOutputPermissions(player)) {
                return PreparationResult.fatal(
                        "player lacks protection permission on mechanical crafter array",
                        Component.translatable("rsi.create.error.structure"));
            }
        }

        PreparationResult outputCheck = outputCollector.validateOutputPreconditions(
                level, terminal, recipe, required);
        if (outputCheck.state() != PreparationState.READY) {
            return outputCheck;
        }

        BlockPos outPos = outputCollector.outputPos();
        if (outPos != null && outputCollector.hasOutputContainer()) {
            if (player != null && requiresBlockInteractionPermission()
                    && !checkPositionPermission(player, outPos)) {
                return PreparationResult.fatal(
                        "player lacks protection permission on mechanical crafter output container",
                        Component.translatable("rsi.create.error.structure"));
            }
            // 若在 bindMachine 后才新放置出口容器，补锁出口坐标以防并发争用同一输出箱。
            if (!hasActiveLockAt(outPos)
                    && !machineLifecycle().acquireLock(level.dimension().location(), outPos)) {
                return PreparationResult.retry(
                        "mechanical crafter output container busy",
                        Component.translatable("rsi.create.error.workstation_busy"));
            }
        }

        return PreparationResult.ready();
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (!structureValid() || layout == null || placementPlan == null || terminal == null) {
            return false;
        }
        // 关键投料前再次核验领地权限（防御绑定/准备后领地权限变更）。
        if (requiresBlockInteractionPermission() && ownerPlayerId != null) {
            ServerPlayer owner = resolveOwnerPlayer(null);
            if (owner != null && !checkArrayAndOutputPermissions(owner)) {
                return false;
            }
        }

        placedPerCell.clear();
        sawNonIdle = false;
        progressObserved = false;
        customFailureMessage = null;

        // 建立 (主产物 ∪ 预期 craftingRemainingItem) 精确归属预算并拍摄空容器基线。
        List<ItemStack> placedForBudget = new ArrayList<>(placementPlan.slots().size());
        for (PlacementSlot slot : placementPlan.slots()) {
            placedForBudget.add(materials.get(slot.ingredientIndex()));
        }
        if (!outputCollector.prepareForCraftStart(level, recipe, placedForBudget)) {
            return false;
        }

        // 逐格直接调用 crafter.getInventory().insertItem(0, ...)，严禁走 getCapability(ITEM_HANDLER)。
        for (PlacementSlot slot : placementPlan.slots()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, slot.pos(), MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved() || MechanicalCrafterTopology.isCovered(cellBe)) {
                rollbackIdlePlacedCells();
                return false;
            }
            ItemStack single = materials.get(slot.ingredientIndex()).copyWithCount(1);
            ItemStack leftover = cellBe.getInventory().insertItem(0, single, false);
            if (!leftover.isEmpty()) {
                rollbackIdlePlacedCells();
                return false;
            }
            placed(slot.ingredientIndex());
            placedPerCell.put(slot.pos(), new PlacedCellRecord(slot.ingredientIndex(), single.copy()));
            cellBe.setChanged();
            cellBe.sendData();
        }

        // 阵列存在合法未盖槽盖空位时，Create 会停在 IDLE；通过 terminal.checkCompletedRecipe(true)
        // 触发真实红石脉冲以启动原生 EXPORTING / CRAFTING 动画与倒计时。
        if (allCraftersIdle()) {
            terminal.checkCompletedRecipe(true);
        }

        if (allCraftersIdle()) {
            rollbackIdlePlacedCells();
            return false;
        }

        sawNonIdle = true;
        consumed = true;
        CrafterState initial = MechanicalCrafterTopology.readState(terminal);
        currentTickTerminalState = initial;
        lastTerminalPhase = initial.phase();
        lastTerminalCountdown = initial.countDown();
        outputCollector.ensureOpenAirCaptureArmedIfNeeded(level, initial.phase(), initial.countDown());
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || layout == null || terminal == null) return false;

        // 每 tick 仅序列化 1 次终端 NBT 并缓存供 sampleCycleProgress 复用。
        CrafterState termState = MechanicalCrafterTopology.readState(terminal);
        currentTickTerminalState = termState;

        if (!MechanicalCrafterTopology.PHASE_IDLE.equals(termState.phase())) {
            sawNonIdle = true;
            consumed = true;
        }

        if (!termState.phase().equals(lastTerminalPhase)
                || termState.countDown() != lastTerminalCountdown) {
            progressObserved = true;
            lastTerminalPhase = termState.phase();
            lastTerminalCountdown = termState.countDown();
        }

        // 开放空气单产物模式：延迟到 CRAFTING 尾声/INSERTING 才启动精确窄盒世界捕获。
        if (!outputCollector.ensureOpenAirCaptureArmedIfNeeded(
                current, termState.phase(), termState.countDown())) {
            customFailureMessage = Component.translatable("rsi.create.error.workstation_busy");
            return false;
        }

        // INSERTING 阶段按白名单预算持续抽取，确保多产物（主产物 + 空桶/空瓶剩余物）不会堵死 1 格置物台。
        if (MechanicalCrafterTopology.PHASE_INSERTING.equals(termState.phase())) {
            if (outputCollector.drainOutputTargetIntoCollected(current)) {
                progressObserved = true;
            }
            return false;
        }

        // 只要终端还在 EXPORTING / ACCEPTING / CRAFTING / WAITING，绝不遍历全阵列调用 write(tag, false)！
        if (!MechanicalCrafterTopology.PHASE_IDLE.equals(termState.phase())) {
            return false;
        }

        if (!sawNonIdle) {
            if (!allCraftersIdle()) {
                sawNonIdle = true;
                consumed = true;
            }
            return false;
        }

        // 仅在终端已回到 IDLE 的收尾阶段，再做全阵列 IDLE 最终确认。
        if (terminal.craftingItemPresent() || !allCraftersIdle()) {
            return false;
        }

        // 全阵列归位 IDLE -> 按预算最终回收输出目标与窄盒世界捕获物。
        outputCollector.drainOutputTargetIntoCollected(current);
        outputCollector.drainWorldCaptureIntoCollected(
                resolveOwnerPlayer(null), machineServer, ownerPlayerId, storageEndpoint(), current);
        return true;
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(
            @Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (customFailureMessage != null) {
            return failObservation("mechanical crafter capture conflict");
        }
        CraftObservation obs = super.observeMachineCraft(current, be);
        if (customFailureMessage != null && obs.phase() != CraftPhase.DONE) {
            return failObservation("mechanical crafter capture conflict");
        }
        return obs;
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected boolean hasProcessingProgress() {
        boolean progressed = progressObserved;
        progressObserved = false;
        return progressed;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (layout == null || terminal == null) return MachineCycleProgress.UNKNOWN;
        // 直接复用本 tick 在 isProcessingFinished 中已读出的终端快照，零额外 NBT 序列化；
        // 在 EXPORTING 阶段改用零 NBT 的 craftingItemPresent() 估算汇合进度（5x5 阵列每 tick 从 ~50 次降为 ≤1 次）。
        CrafterState termState = currentTickTerminalState;
        long completed;
        switch (termState.phase()) {
            case MechanicalCrafterTopology.PHASE_CRAFTING -> {
                int remainingCd = Math.max(0, Math.min(2000, termState.countDown()));
                completed = 1000L + (2000L - remainingCd);
            }
            case MechanicalCrafterTopology.PHASE_INSERTING -> completed = 2950L;
            case MechanicalCrafterTopology.PHASE_IDLE -> completed = sawNonIdle ? TOTAL_CYCLE_TICKS : 0L;
            default -> {
                int placedCount = Math.max(1, placedPerCell.size());
                int stillHolding = 0;
                for (BlockPos cellPos : placedPerCell.keySet()) {
                    MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                            current, cellPos, MechanicalCrafterBlockEntity.class);
                    if (cellBe != null && cellBe.craftingItemPresent()) {
                        stillHolding++;
                    }
                }
                int converged = Math.max(0, placedCount - stillHolding);
                completed = Math.min(999L, (converged * 950L) / placedCount);
            }
        }
        return MachineCycleProgress.of(completed, TOTAL_CYCLE_TICKS);
    }

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        if (level != null) {
            outputCollector.drainOutputTargetIntoCollected(level);
            outputCollector.drainWorldCaptureIntoCollected(
                    player, machineServer, ownerPlayerId, storageEndpoint(), level);
        }
        return outputCollector.takeCollectedOutputs();
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        // 仅在 !consumed && !isMachineCraftFinished（仍处 IDLE）时被基类调用。
        return extractIdlePlacedCells();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        if (consumed && level != null) {
            // 已进入 EXPORTING/CRAFTING/INSERTING：绝不二次退还原料；
            // 按预算回收全部已产出的真实成品/剩余物并通过 CreatePhysicalRecovery 无玩家安全归还。
            outputCollector.drainOutputTargetIntoCollected(level);
            outputCollector.drainWorldCaptureIntoCollected(
                    player, machineServer, ownerPlayerId, storageEndpoint(), level);
            List<ItemStack> salvaged = outputCollector.takeCollectedOutputs();
            BlockPos dropPos = outputCollector.outputPos() != null ? outputCollector.outputPos() : pos;
            returnPhysicalItemsSafely(player, salvaged, dropPos);
        } else {
            // 尚未消耗或取消早退：严禁丢弃捕获缓冲区内已拦截的任何真实物品！
            outputCollector.closeAndReturnWorldCapture(
                    player, machineServer, ownerPlayerId, storageEndpoint(), level);
        }
        super.clearMachineState(be, player);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        outputCollector.closeAndReturnWorldCapture(
                player, machineServer, ownerPlayerId, storageEndpoint(), level);
        super.clearMissingMachineState(player);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        outputCollector.closeAndReturnWorldCapture(
                player, machineServer, ownerPlayerId, storageEndpoint(), level);
        super.clearUnavailableMachineState(player);
    }

    @Override
    protected void onResetSubclassState() {
        // 若仍有未关闭的世界捕获句柄，先按安全回收兜底再重置，绝不静默丢物。
        if (outputCollector.isWorldCaptureArmed()) {
            outputCollector.closeAndReturnWorldCapture(
                    resolveOwnerPlayer(null), machineServer, ownerPlayerId, storageEndpoint(), level);
        }
        outputCollector.reset();
        layout = null;
        topologyError = null;
        placementPlan = null;
        terminal = null;
        placedPerCell.clear();
        sawNonIdle = false;
        currentTickTerminalState = new CrafterState(MechanicalCrafterTopology.PHASE_IDLE, 0);
        lastTerminalPhase = MechanicalCrafterTopology.PHASE_IDLE;
        lastTerminalCountdown = 0;
        progressObserved = false;
        customFailureMessage = null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (recipe == null || level == null) return OutputContract.none();
        ItemStack result = recipe.getResultItem(level.registryAccess());
        if (result == null || result.isEmpty()) return OutputContract.none();
        int count = result.getCount();
        List<RecipeOutputSpec> declared = List.of(RecipeOutputSpec.item(
                MaterialKey.of(result),
                count,
                count,
                count,
                OutputKind.PRIMARY,
                OutputProbability.guaranteed(),
                false,
                null));
        return CreateProcessingOutputSemantics.buildOutputContract(
                recipe.getId(), declared, OutputContract.Source.SLOT);
    }

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        return outputCollector.canCollectWithoutWorldCapture();
    }

    // -------------------------------------------------------------------------
    // 内部阵列辅助方法
    // -------------------------------------------------------------------------

    private boolean checkPositionPermission(@Nullable ServerPlayer player, @Nullable BlockPos targetPos) {
        if (player == null || player.hasDisconnected() || level == null || targetPos == null) return false;
        return permissionOverride != null
                ? permissionOverride.canInteract(player, level, targetPos)
                : machineLifecycle().checkPlayerInteract(player, level, targetPos);
    }

    private boolean checkArrayAndOutputPermissions(@Nullable ServerPlayer player) {
        if (layout == null) return false;
        for (BlockPos cellPos : layout.allPositions()) {
            if (!checkPositionPermission(player, cellPos)) return false;
        }
        BlockPos outPos = outputCollector.outputPos();
        if (outPos != null && outputCollector.hasOutputContainer()) {
            return checkPositionPermission(player, outPos);
        }
        return true;
    }

    @Nullable
    private MechanicalCrafterBlockEntity resolveCellBe(Cell cell) {
        if (level == null || !CreateKineticSupport.isPosLoaded(level, cell.pos())) return null;
        return CreateKineticSupport.loadedBlockEntity(level, cell.pos(), MechanicalCrafterBlockEntity.class);
    }

    private boolean allCraftersIdle() {
        if (layout == null) return false;
        for (Cell cell : layout.cells()) {
            MechanicalCrafterBlockEntity cellBe = resolveCellBe(cell);
            if (cellBe == null) return false;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                return false;
            }
        }
        return true;
    }

    /**
     * 投料失败时的 IDLE 格子精确回滚：因 Create {@code MechanicalCrafterBlockEntity.Inventory}
     * 调用了 {@code forbidExtraction()}，必须使用 {@code setStackInSlot(0, ItemStack.EMPTY)} 取出，
     * 并按原 {@code ingredientIndex} 精确写回 {@code remaining}。
     */
    private void rollbackIdlePlacedCells() {
        if (level == null) return;
        for (Map.Entry<BlockPos, PlacedCellRecord> entry : placedPerCell.entrySet()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, entry.getKey(), MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved()) continue;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                continue;
            }
            ItemStack present = cellBe.getInventory().getStackInSlot(0);
            if (!present.isEmpty()) {
                cellBe.getInventory().setStackInSlot(0, ItemStack.EMPTY);
                cellBe.setChanged();
                cellBe.sendData();
                restoreIntoRemainingAt(entry.getValue().ingredientIndex(), present.copy());
            }
        }
        placedPerCell.clear();
    }

    private List<ItemStack> extractIdlePlacedCells() {
        List<ItemStack> recovered = new ArrayList<>();
        if (level == null) return recovered;
        for (BlockPos cellPos : placedPerCell.keySet()) {
            MechanicalCrafterBlockEntity cellBe = CreateKineticSupport.loadedBlockEntity(
                    level, cellPos, MechanicalCrafterBlockEntity.class);
            if (cellBe == null || cellBe.isRemoved()) continue;
            if (!MechanicalCrafterTopology.PHASE_IDLE.equals(MechanicalCrafterTopology.readPhase(cellBe))) {
                continue;
            }
            ItemStack present = cellBe.getInventory().getStackInSlot(0);
            if (!present.isEmpty()) {
                recovered.add(present.copy());
                cellBe.getInventory().setStackInSlot(0, ItemStack.EMPTY);
                cellBe.setChanged();
                cellBe.sendData();
            }
        }
        placedPerCell.clear();
        return recovered;
    }

    private void restoreIntoRemainingAt(int ingredientIndex, ItemStack stack) {
        if (stack.isEmpty()) return;
        if (ingredientIndex >= 0 && ingredientIndex < remaining.size()) {
            ItemStack cur = remaining.get(ingredientIndex);
            if (cur.isEmpty()) {
                remaining.set(ingredientIndex, stack);
                return;
            }
            if (ItemStack.isSameItemSameTags(cur, stack)) {
                cur.grow(stack.getCount());
                return;
            }
        }
        for (int i = 0; i < remaining.size(); i++) {
            if (remaining.get(i).isEmpty()) {
                remaining.set(i, stack);
                return;
            }
        }
        remaining.add(stack);
    }

    // -------------------------------------------------------------------------
    // 同包单元测试钩子
    // -------------------------------------------------------------------------

    void initForTest(ServerLevel testLevel, BlockPos testPos, Recipe<?> testRecipe, List<IngredientSpec> testRequired) {
        this.level = testLevel;
        this.pos = testPos;
        this.recipe = testRecipe;
        this.required = List.copyOf(testRequired);
    }

    void addRemainingForTest(ItemStack stack) {
        this.remaining.add(stack);
    }

    List<ItemStack> remainingForTest() {
        return List.copyOf(this.remaining);
    }

    void markStartedForTest() {
        this.started = true;
    }

    MechanicalCrafterOutputCollector outputCollectorForTest() {
        return this.outputCollector;
    }

    CreateMultiMachineLifecycle lifecycleForTest() {
        return machineLifecycle();
    }
}
