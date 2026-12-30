package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.batch.BatchConcurrencyCapabilities;
import com.huanghuang.rsintegration.crafting.batch.IBatchDelegate;
import com.huanghuang.rsintegration.crafting.batch.OutputContract;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.DeployerState;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.MachineAddress;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeOutcome;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ProbeStatus;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyMachineSupport.ResolvedStepMachine;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyStepExecutor.DispatchResult;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyStepExecutor.PipelineCallbacks;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyStepExecutor.StepPollResult;
import com.huanghuang.rsintegration.mods.create.common.CreateAbstractBatchDelegate;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreatePhysicalRecovery;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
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
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Create 6.0.8 序列装配（{@link SequencedAssemblyRecipe}）完整真实多机物理流水线执行器。
 *
 * <p>职责清晰拆分：</p>
 * <ul>
 *     <li>本类聚焦主生命周期：{@code prepare} 多机发现、基于 {@link CreateMultiMachineLifecycle} 的
 *     跨维度/跨区块多机保活票据 + 跨 {@code ModType} 独占锁 + 全步机器/底座 {@code ProtectionChecker}
 *     权限复核、步骤状态机推进、可复用工具/催化剂交接与真实产物交付。</li>
 *     <li>单步物理投料、动画/计时器观测与槽位提取委托给 {@link SequencedAssemblyStepExecutor}。</li>
 *     <li>取消/故障/卸载/离线安全回收与资源守恒核算委托给 {@link SequencedAssemblyRecoveryPlanner}
 *     与 {@link CreatePhysicalRecovery}。</li>
 * </ul>
 */
public final class SequencedAssemblyBatchDelegate extends CreateAbstractBatchDelegate {
    private static final long PER_STEP_STALL_TIMEOUT_TICKS = 1200L;

    /** 可选覆盖的配方解析流体凭据物品（供无注册表单元测试注入）。 */
    @Nullable
    private final Item testFluidTokenOverride;
    /** 同包可选覆盖的领地权限策略（供单元测试验证权限拒绝与权限变更复核）。 */
    @Nullable
    private final CreateMultiMachineLifecycle.InteractionPolicy permissionOverride;

    private final SequencedAssemblyStepExecutor stepExecutor = new SequencedAssemblyStepExecutor();
    private final Map<AssemblyStepKind, ResolvedStepMachine> assignedMachines = new EnumMap<>(AssemblyStepKind.class);

    @Nullable
    private SequencedAssemblyRecipe assemblyRecipe;
    @Nullable
    private AnalyzedAssembly analyzed;
    @Nullable
    private CraftStorageEndpoint reusableReturnEndpoint;

    private int currentStep;
    private boolean pipelineCompleted;
    private boolean stepProgressObserved;

    private ItemStack currentItem = ItemStack.EMPTY;
    private final Map<Integer, ItemStack> reusableHeldStock = new LinkedHashMap<>();
    private final List<ItemStack> collectedByproducts = new ArrayList<>();
    private ItemStack finalPhysicalOutput = ItemStack.EMPTY;
    @Nullable
    private Component customFailureMessage;

    private final PipelineCallbacks stepCallbacks = new PipelineCallbacks() {
        @Override
        public void consumeSlotPartial(int slotIndex, int count) {
            placedPartial(slotIndex, count);
        }

        @Override
        public void onStepSettled() {
            consumed = true;
        }

        @Override
        public void onStepProgressObserved() {
            stepProgressObserved = true;
        }

        @Override
        public void onStepFailure(Component message) {
            customFailureMessage = message;
        }

        @Override
        public void onByproductCollected(ItemStack stack) {
            if (stack != null && !stack.isEmpty()) {
                collectedByproducts.add(stack);
            }
        }

        @Override
        public void onStepCompletedWithOutput(ItemStack nextWorkpiece) {
            currentItem = nextWorkpiece;
        }
    };

    public SequencedAssemblyBatchDelegate() {
        this(null, null);
    }

    /** 同包单元测试构造器：支持注入自定义权限校验策略或流体凭据物品。 */
    SequencedAssemblyBatchDelegate(
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride,
            @Nullable Item testFluidTokenOverride) {
        this.permissionOverride = permissionOverride;
        this.testFluidTokenOverride = testFluidTokenOverride;
    }

    @Override
    protected boolean lockPrimaryMachinePosition() {
        // 锚点机器本身可能并非全部所需类型（或需由 pipelineLifecycle 跨多台/跨维度统一加锁），
        // 关闭基类对单锚点的提前加锁，改由 validateMachinePreconditions 通过 pipelineLifecycle
        // 按实际分配的机器（含锚点本身与底座）统一原子锁定。
        return false;
    }

    @Override
    protected boolean isRecipe(Recipe<?> candidate) {
        return candidate instanceof SequencedAssemblyRecipe;
    }

    @Nullable
    @Override
    protected List<IngredientSpec> resolveRequiredIngredients(Recipe<?> found) {
        if (!(found instanceof SequencedAssemblyRecipe seq)) return null;
        AnalyzedAssembly parsed = SequencedAssemblyRecipeSupport.analyze(seq, testFluidTokenOverride);
        return parsed == null ? null : parsed.aggregatedInputs();
    }

    @Override
    protected boolean bindMachine(ServerLevel currentLevel, BlockEntity root) {
        // 锚点可以是 4 类真实参与机器中的任意一台；完整多机发现、权限与加锁在 validateMachinePreconditions 完成。
        return SequencedAssemblyMachineSupport.stepKindFromBlockEntity(root) != null;
    }

    @Override
    protected PreparationResult validateMachinePreconditions(ServerPlayer player) {
        machineLifecycle().releaseAll();
        assignedMachines.clear();
        reusableReturnEndpoint = storageEndpoint();

        if (!(recipe instanceof SequencedAssemblyRecipe seq)) {
            return PreparationResult.fatal("not a sequenced assembly recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        AnalyzedAssembly parsed = SequencedAssemblyRecipeSupport.analyze(seq, testFluidTokenOverride);
        if (parsed == null) {
            return PreparationResult.fatal("unsupported sequenced assembly recipe",
                    Component.translatable("rsi.create.error.recipe"));
        }
        assemblyRecipe = seq;
        analyzed = parsed;

        if (parsed.hasFluidSteps()
                && (storageEndpoint() == null || !MachineWaterSupply.supportsFluidStorage(storageEndpoint()))) {
            return PreparationResult.fatal("fluid storage required for sequenced assembly filling step",
                    Component.translatable("rsi.create.error.fluid_storage"));
        }

        // 复核锚点坐标权限（若单测注入自定义权限策略则走覆盖策略，否则走默认 ProtectionChecker）。
        if (requiresBlockInteractionPermission() && level != null && pos != null
                && !checkInteraction(player, level, pos)) {
            return PreparationResult.fatal("player lacks protection permission at anchor machine",
                    Component.translatable("rsi.create.error.structure"));
        }

        ResourceLocation anchorDim = level != null ? level.dimension().location() : null;
        Object pipelineOwner = machineLifecycle().lockOwnerToken();

        for (AssemblyStepKind kind : parsed.requiredKinds()) {
            List<MachineAddress> candidates = SequencedAssemblyMachineSupport.discoverBoundMachines(
                    player, kind, anchorDim, pos);
            if (candidates.isEmpty()) {
                machineLifecycle().releaseAll();
                return PreparationResult.fatal(
                        "missing bound machine for sequenced assembly step: " + kind,
                        Component.translatable(
                                "rsi.create.error.assembly_missing_machine",
                                Component.translatable(kind.displayLangKey())));
            }

            ResolvedStepMachine chosen = null;
            ProbeOutcome bestFailure = null;
            for (MachineAddress addr : candidates) {
                var srv = player.getServer() != null ? player.getServer() : player.server;
                ServerLevel machineLevel = srv != null
                        ? srv.getLevel(ResourceKey.create(Registries.DIMENSION, addr.dim()))
                        : (level != null && level.dimension().location().equals(addr.dim()) ? level : null);
                if (machineLevel == null) continue;

                // 探测时传入 player 与权限策略：强制对每台参与机器及底座执行 ProtectionChecker 校验！
                ProbeOutcome probe = SequencedAssemblyMachineSupport.probeMachine(
                        machineLevel, addr.pos(), kind, parsed, pipelineOwner, true,
                        requiresBlockInteractionPermission() ? player : null,
                        permissionOverride);
                if (probe.ready()) {
                    BlockPos depotPos = kind == AssemblyStepKind.CUTTING ? null : addr.pos().below(2);
                    ResolvedStepMachine candidate = new ResolvedStepMachine(
                            kind, machineLevel, addr.dim(), addr.pos(), depotPos);
                    if (acquireCandidateMachineLocks(candidate)) {
                        chosen = candidate;
                        break;
                    } else {
                        bestFailure = new ProbeOutcome(ProbeStatus.BUSY,
                                Component.translatable("rsi.create.error.workstation_busy"));
                    }
                } else {
                    bestFailure = selectMostInformativeFailure(bestFailure, probe);
                }
            }

            if (chosen == null) {
                machineLifecycle().releaseAll();
                if (bestFailure == null) {
                    return PreparationResult.fatal("no valid machine for " + kind,
                            Component.translatable(
                                    "rsi.create.error.assembly_missing_machine",
                                    Component.translatable(kind.displayLangKey())));
                }
                return switch (bestFailure.status()) {
                    case UNPOWERED -> PreparationResult.waiting("assembly step machine unpowered: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason() : unpoweredMessage());
                    case UNLOADED, BUSY -> PreparationResult.retry("assembly step machine busy/unloaded: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason()
                                    : Component.translatable("rsi.create.error.workstation_busy"));
                    default -> PreparationResult.fatal("assembly step machine incompatible: " + kind,
                            bestFailure.reason() != null ? bestFailure.reason()
                                    : Component.translatable("rsi.create.error.structure"));
                };
            }
            assignedMachines.put(kind, chosen);
        }

        return PreparationResult.ready();
    }

    /** 通过基类共享 {@code machineLifecycle()} 原子锁定步骤机器与底座坐标（同 token 重入安全）。 */
    private boolean acquireCandidateMachineLocks(ResolvedStepMachine candidate) {
        return machineLifecycle().acquireLocks(candidate.dim(), candidate.lockPositions());
    }

    @Override
    protected boolean structureValid() {
        if (level == null || pos == null || !CreateKineticSupport.isPosLoaded(level, pos)) {
            return false;
        }
        if (analyzed == null) return true;
        for (Map.Entry<AssemblyStepKind, ResolvedStepMachine> entry : assignedMachines.entrySet()) {
            ResolvedStepMachine m = entry.getValue();
            if (!CreateKineticSupport.isPosLoaded(m.level(), m.machinePos())) return false;
            BlockEntity be = m.level().getBlockEntity(m.machinePos());
            if (be == null || be.isRemoved()
                    || SequencedAssemblyMachineSupport.stepKindFromBlockEntity(be) != entry.getKey()) {
                return false;
            }
            if (m.depotPos() != null
                    && SequencedAssemblyMachineSupport.validateDepotBelow(m.level(), m.machinePos()) == null) {
                return false;
            }
        }
        return !assignedMachines.isEmpty();
    }

    @Override
    protected boolean inputsIdle() {
        // 全部步骤机器的真实空闲检查已在 validateMachinePreconditions 逐台执行。
        return true;
    }

    @Override
    public boolean validateExecutionContext(@Nullable ServerPlayer player) {
        if (!super.validateExecutionContext(player)) return false;
        if (requiresBlockInteractionPermission() && !assignedMachines.isEmpty()) {
            for (ResolvedStepMachine machine : assignedMachines.values()) {
                if (!checkInteractionAll(player, machine.level(), machine.lockPositions())) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    protected boolean isPowered() {
        if (analyzed == null || assignedMachines.isEmpty()) return true;
        if (started && !pipelineCompleted && currentStep < analyzed.totalSteps()) {
            AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
            return isStepMachinePowered(assignedMachines.get(step.kind()));
        }
        for (ResolvedStepMachine m : assignedMachines.values()) {
            if (!isStepMachinePowered(m)) return false;
        }
        return true;
    }

    private boolean isStepMachinePowered(@Nullable ResolvedStepMachine machine) {
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            return false;
        }
        BlockEntity be = machine.level().getBlockEntity(machine.machinePos());
        return switch (machine.kind()) {
            case DEPLOYING -> {
                if (!(be instanceof DeployerBlockEntity d) || !CreateKineticSupport.isPowered(d, false)) {
                    yield false;
                }
                // 复用本 tick 已缓存的机械手状态（零额外 NBT 序列化），红石锁定时暂停停滞计时。
                DeployerState ds = stepExecutor.cachedDeployerState();
                yield ds == null || !ds.redstoneLocked();
            }
            case PRESSING -> be instanceof MechanicalPressBlockEntity p && CreateKineticSupport.isPowered(p, false);
            case CUTTING -> be instanceof SawBlockEntity s && CreateKineticSupport.isPowered(s, false);
            case FILLING -> be instanceof SpoutBlockEntity;
        };
    }

    @Override
    protected boolean placeInputs(List<ItemStack> materials) {
        if (assemblyRecipe == null || analyzed == null || !structureValid()) {
            return false;
        }
        // 再次确认全部步骤机器与底座锁仍归本委托持有（防止在 prepare 与 start 之间被外部释放或抢占）。
        for (ResolvedStepMachine machine : assignedMachines.values()) {
            if (!acquireCandidateMachineLocks(machine)) {
                return false;
            }
        }
        // 启动前为每一台实际参与的步骤机器（含底座，支持跨区块与跨维度）独立申请区块保活票据，
        // 彻底替代旧单票据 forceMachineChunk，保证多机区块票据互不覆盖！
        if (!retainAllPipelineChunks()) {
            machineLifecycle().releaseAllChunks();
            return false;
        }

        currentStep = 0;
        pipelineCompleted = false;
        stepProgressObserved = false;
        currentItem = materials.get(0).copyWithCount(1);
        placed(0);
        stepExecutor.clearActiveStep();
        collectedByproducts.clear();
        finalPhysicalOutput = ItemStack.EMPTY;
        customFailureMessage = null;

        // 记录本次新迁入 reusableHeldStock 的槽位，以便 Step 0 派发失败时完整原子回滚到 remaining！
        Map<Integer, ItemStack> newlySeededReusable = new LinkedHashMap<>();
        for (AnalyzedStep step : analyzed.sequenceSteps()) {
            if (!step.isReusableHeld() || step.aggregatedInputSlot() < 0) continue;
            int slot = step.aggregatedInputSlot();
            if (!reusableHeldStock.containsKey(slot)) {
                ItemStack reserved = materials.get(slot);
                if (reserved == null || reserved.isEmpty()) {
                    rollbackStepZeroSeed(newlySeededReusable);
                    return false;
                }
                ItemStack copy = reserved.copyWithCount(1);
                reusableHeldStock.put(slot, copy);
                newlySeededReusable.put(slot, copy.copy());
                placed(slot);
            } else {
                // 已从前序流水线接力持有的工具/催化剂：仅标记槽位不再二次扣退。
                placed(slot);
            }
        }

        DispatchResult step0 = dispatchCurrentStep();
        if (step0 == DispatchResult.FAILED) {
            rollbackStepZeroSeed(newlySeededReusable);
            return false;
        }
        // WAIT_IDLE 表示空手机械手正在自动空拍收手中：已安全锁定并持有 currentItem，
        // 待下几 tick 回到 WAITING 时由 isProcessingFinished 自动派发 Step 0（不丢料，取消也能全额原样退回）。
        return true;
    }

    /** Step 0 派发失败时的原子回滚：同步恢复基底物品、本次新迁入的催化剂/工具并释放临时区块票据。 */
    private void rollbackStepZeroSeed(Map<Integer, ItemStack> newlySeededReusable) {
        if (!currentItem.isEmpty() && !remaining.isEmpty()) {
            remaining.set(0, currentItem.copy());
            currentItem = ItemStack.EMPTY;
        }
        for (Map.Entry<Integer, ItemStack> entry : newlySeededReusable.entrySet()) {
            int slot = entry.getKey();
            reusableHeldStock.remove(slot);
            if (slot >= 0 && slot < remaining.size()) {
                remaining.set(slot, entry.getValue().copy());
            }
        }
        machineLifecycle().releaseAllChunks();
    }

    private boolean retainAllPipelineChunks() {
        for (ResolvedStepMachine machine : assignedMachines.values()) {
            if (!retainMachineChunks(machine.level(), machine.lockPositions())) {
                return false;
            }
        }
        return true;
    }

    @Override
    protected boolean isProcessingFinished(ServerLevel current, BlockEntity be) {
        if (!started || assemblyRecipe == null || analyzed == null) return false;
        if (pipelineCompleted) return true;

        AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
        ResolvedStepMachine machine = assignedMachines.get(step.kind());
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            customFailureMessage = Component.translatable("rsi.create.error.chunk_unloaded");
            return false;
        }

        // 若本步正等待空拍机械手回到 WAITING 状态（尚未放入机器），在此自动重试派发。
        if (!stepExecutor.isCurrentItemInMachine()) {
            DispatchResult retryDispatch = dispatchCurrentStep();
            if (retryDispatch == DispatchResult.FAILED) {
                if (customFailureMessage == null) {
                    customFailureMessage = Component.translatable("rsi.create.error.assembly_step_dispatch");
                }
            } else if (retryDispatch == DispatchResult.STARTED) {
                stepProgressObserved = true;
            }
            return false;
        }

        StepPollResult poll = stepExecutor.pollActiveStep(step, machine, reusableHeldStock, stepCallbacks);
        if (poll == StepPollResult.FAILED || poll != StepPollResult.STEP_DONE) {
            return false;
        }

        // 真实 Create 机器完成本步：推进步数并清空单步状态。
        currentStep++;
        stepExecutor.clearActiveStep();
        stepProgressObserved = true;
        observedCycle = MachineCycleProgress.of(currentStep, analyzed.totalSteps());

        if (currentStep >= analyzed.totalSteps()) {
            // 终步完成：直接使用 Create 自己 rollResult() 产出的真实成品或废料（绝不二次掷骰）。
            finalPhysicalOutput = currentItem.copy();
            currentItem = ItemStack.EMPTY;
            pipelineCompleted = true;
            consumed = true;
            return true;
        }

        // 校验 Create 产出的真实半成品携带精确的 "SequencedAssembly":{id, Step, Progress} NBT。
        if (!SequencedAssemblyRecipeSupport.isExpectedTransitionalAtStep(
                currentItem, assemblyRecipe, currentStep)) {
            customFailureMessage = Component.translatable("rsi.create.error.assembly_unexpected_output");
            return false;
        }

        DispatchResult nextDispatch = dispatchCurrentStep();
        if (nextDispatch == DispatchResult.FAILED) {
            if (customFailureMessage == null) {
                customFailureMessage = Component.translatable("rsi.create.error.assembly_step_dispatch");
            }
        }
        return false;
    }

    private DispatchResult dispatchCurrentStep() {
        if (assemblyRecipe == null || analyzed == null || currentItem.isEmpty()) return DispatchResult.FAILED;
        AnalyzedStep step = analyzed.stepForGlobalIndex(currentStep);
        ResolvedStepMachine machine = assignedMachines.get(step.kind());
        if (machine == null || !CreateKineticSupport.isPosLoaded(machine.level(), machine.machinePos())) {
            return DispatchResult.FAILED;
        }

        // 每步关键投料前复核当前步骤机器与底座的领地交互权限（若主人在线）。
        if (requiresBlockInteractionPermission() && ownerPlayerId != null) {
            ServerPlayer owner = resolveOwnerPlayer(null);
            if (owner != null
                    && !checkInteractionAll(owner, machine.level(), machine.lockPositions())) {
                customFailureMessage = Component.translatable("rsi.create.error.structure");
                return DispatchResult.FAILED;
            }
        }

        // 干扰守卫 #3：Step 0 提交基础物品前检查是否存在排在前面的同名首步序列抢占。
        if (currentStep == 0) {
            ItemStack previewHeld = peekStepHeldItem(step);
            FluidStack previewFluid = peekStepFluid(step);
            if (SequencedAssemblyMachineSupport.hasStepZeroSequenceConflict(
                    machine.level(), assemblyRecipe, step, currentItem, previewHeld, previewFluid)) {
                customFailureMessage = Component.translatable("rsi.create.error.assembly_step0_conflict");
                return DispatchResult.FAILED;
            }
        }

        return stepExecutor.dispatchStep(
                step, machine, currentItem, remaining, reusableHeldStock, stepCallbacks);
    }

    @Nonnull
    @Override
    protected CraftObservation observeMachineCraft(
            @Nonnull ServerLevel current, @Nonnull BlockEntity be) {
        if (customFailureMessage != null) {
            return failObservation("sequenced assembly step failed");
        }
        CraftObservation baseObs = super.observeMachineCraft(current, be);
        if (customFailureMessage != null && baseObs.phase() != CraftPhase.DONE) {
            return failObservation("sequenced assembly step failed");
        }
        return baseObs;
    }

    @Nullable
    @Override
    public Component craftFailureMessage(@Nonnull CraftObservation observation) {
        return customFailureMessage != null ? customFailureMessage : super.craftFailureMessage(observation);
    }

    @Override
    protected boolean hasProcessingProgress() {
        boolean p = stepProgressObserved;
        stepProgressObserved = false;
        return p;
    }

    @Override
    protected MachineCycleProgress sampleCycleProgress(ServerLevel current, BlockEntity be) {
        if (analyzed == null) return MachineCycleProgress.UNKNOWN;
        return MachineCycleProgress.of(Math.min(currentStep, analyzed.totalSteps()), analyzed.totalSteps());
    }

    @Override
    protected long stallTimeoutTicks() {
        return PER_STEP_STALL_TIMEOUT_TICKS;
    }

    // -------------------------------------------------------------------------
    // 真实产物交接与跨轮可复用材料生命周期
    // -------------------------------------------------------------------------

    @Override
    protected List<ItemStack> collectPhysicalOutputs(ServerPlayer player) {
        List<ItemStack> out = new ArrayList<>();
        if (!finalPhysicalOutput.isEmpty()) {
            out.add(finalPhysicalOutput.copy());
            finalPhysicalOutput = ItemStack.EMPTY;
        }
        for (ItemStack byproduct : collectedByproducts) {
            if (!byproduct.isEmpty()) out.add(byproduct.copy());
        }
        collectedByproducts.clear();

        if (hasPlannedDurabilityReturn() && analyzed != null) {
            for (AnalyzedStep step : analyzed.sequenceSteps()) {
                if (!step.durabilityTool()) continue;
                ItemStack tool = reusableHeldStock.remove(step.aggregatedInputSlot());
                if (tool != null && !tool.isEmpty()) {
                    out.add(tool.copy());
                }
            }
        }
        return out;
    }

    @Override
    public List<ItemStack> collectReusableMaterials(@Nonnull ServerPlayer player) {
        List<ItemStack> out = new ArrayList<>();
        for (ItemStack stack : reusableHeldStock.values()) {
            if (stack != null && !stack.isEmpty()) out.add(stack.copy());
        }
        reusableHeldStock.clear();
        return out;
    }

    @Override
    public void releaseReusableMaterials(@Nonnull ServerPlayer player) {
        CraftStorageEndpoint endpoint = reusableReturnEndpoint != null ? reusableReturnEndpoint : storageEndpoint();
        CreatePhysicalRecovery.returnPhysicalItemsSafely(
                player, machineServer, ownerPlayerId, endpoint, level, pos,
                collectReusableMaterials(player));
        reusableReturnEndpoint = null;
    }

    @Override
    public boolean transferReusableMaterialsTo(@Nonnull IBatchDelegate successor) {
        if (reusableHeldStock.isEmpty()) return true;
        if (!(successor instanceof SequencedAssemblyBatchDelegate next)
                || assemblyRecipe == null || next.assemblyRecipe == null
                || !assemblyRecipe.getId().equals(next.assemblyRecipe.getId())
                || !next.reusableHeldStock.isEmpty()) {
            return false;
        }
        for (Map.Entry<Integer, ItemStack> entry : reusableHeldStock.entrySet()) {
            next.reusableHeldStock.put(entry.getKey(), entry.getValue().copy());
        }
        next.reusableReturnEndpoint = reusableReturnEndpoint;
        reusableHeldStock.clear();
        reusableReturnEndpoint = null;
        return true;
    }

    // -------------------------------------------------------------------------
    // 取消 / 故障 / 拆除 / 卸载 / 离线安全回收（委托给 SequencedAssemblyRecoveryPlanner）
    // -------------------------------------------------------------------------

    /** 纯恢复计划快照（保持公开签名稳定）。 */
    public record CancellationRecoveryPlan(
            boolean inputsConsumed,
            List<ItemStack> unconsumedOriginalInputs,
            List<ItemStack> transformedAndByproductReturns) {
        public CancellationRecoveryPlan {
            unconsumedOriginalInputs = List.copyOf(unconsumedOriginalInputs);
            transformedAndByproductReturns = List.copyOf(transformedAndByproductReturns);
        }
    }

    /** 兼容公开静态入口：委托至 {@link SequencedAssemblyRecoveryPlanner#buildCancellationRecovery}。 */
    public static CancellationRecoveryPlan buildCancellationRecovery(
            int completedSteps,
            boolean activeStepSettled,
            ItemStack recoveredActiveItem,
            ItemStack recoveredActiveHeld,
            boolean activeHeldIsReusable,
            ItemStack recoveredActiveFluidToken,
            List<ItemStack> remainingFutureSlots,
            List<IngredientSpec> requiredSpecs,
            Map<Integer, ItemStack> reusableHeldStock,
            List<ItemStack> byproducts) {
        SequencedAssemblyRecoveryPlanner.RecoveryPlan plan =
                SequencedAssemblyRecoveryPlanner.buildCancellationRecovery(
                        completedSteps, activeStepSettled,
                        recoveredActiveItem, recoveredActiveHeld, activeHeldIsReusable,
                        recoveredActiveFluidToken, remainingFutureSlots, requiredSpecs,
                        reusableHeldStock, byproducts);
        return new CancellationRecoveryPlan(
                plan.inputsConsumed(),
                plan.unconsumedOriginalInputs(),
                plan.transformedAndByproductReturns());
    }

    @Override
    protected List<ItemStack> recoverPhysicalInputs() {
        // 全量恢复统一由 clearMachineState / clearMissingMachineState / clearUnavailableMachineState 处理。
        return List.of();
    }

    @Override
    protected void clearMachineState(BlockEntity be, @Nullable ServerPlayer player) {
        settlePipelineRecovery(player, true);
    }

    @Override
    protected void clearMissingMachineState(@Nullable ServerPlayer player) {
        settlePipelineRecovery(player, true);
    }

    @Override
    protected void clearUnavailableMachineState(@Nullable ServerPlayer player) {
        // 绝不强加载未加载区块；仅回收已在内存或已加载机器中的合法实物。
        settlePipelineRecovery(player, false);
    }

    private void settlePipelineRecovery(@Nullable ServerPlayer player, boolean inspectActiveMachine) {
        CraftStorageEndpoint endpoint = reusableReturnEndpoint != null ? reusableReturnEndpoint : storageEndpoint();
        SequencedAssemblyRecoveryPlanner.SettledRecovery settled =
                SequencedAssemblyRecoveryPlanner.executePipelineRecovery(
                        player,
                        machineServer,
                        ownerPlayerId,
                        endpoint,
                        level,
                        pos,
                        analyzed,
                        assignedMachines,
                        stepExecutor,
                        currentStep,
                        currentItem,
                        finalPhysicalOutput,
                        remaining,
                        required,
                        reusableHeldStock,
                        collectedByproducts,
                        inspectActiveMachine);

        consumed = settled.inputsConsumed();
        settleFailureRecoveredInputs(settled.unconsumedOriginalInputs(), resolveOwnerPlayer(player));

        machineLifecycle().releaseAll();
        resetState();
    }

    @Override
    protected void onResetSubclassState() {
        assemblyRecipe = null;
        analyzed = null;
        assignedMachines.clear();
        currentStep = 0;
        pipelineCompleted = false;
        stepProgressObserved = false;
        currentItem = ItemStack.EMPTY;
        stepExecutor.resetAll();
        reusableHeldStock.clear();
        collectedByproducts.clear();
        finalPhysicalOutput = ItemStack.EMPTY;
        customFailureMessage = null;
        reusableReturnEndpoint = null;
    }

    @Nonnull
    @Override
    public OutputContract outputContract() {
        if (assemblyRecipe == null) return OutputContract.none();
        var declared = CreateProcessingOutputSemantics.declareWeightedPoolOutputs(assemblyRecipe);
        return CreateProcessingOutputSemantics.buildOutputContract(
                assemblyRecipe.getId(), declared, OutputContract.Source.SLOT);
    }

    @Nonnull
    @Override
    public BatchConcurrencyCapabilities concurrencyCapabilities() {
        return BatchConcurrencyCapabilities.machineSlot();
    }

    @Override
    public boolean canCollectResultWithoutWorldCapture() {
        return true;
    }

    // -------------------------------------------------------------------------
    // 内部辅助与同包测试钩子
    // -------------------------------------------------------------------------

    private boolean checkInteraction(
            @Nullable ServerPlayer player, @Nullable ServerLevel targetLevel, @Nullable BlockPos targetPos) {
        if (player == null || player.hasDisconnected() || targetLevel == null || targetPos == null) {
            return false;
        }
        return permissionOverride != null
                ? permissionOverride.canInteract(player, targetLevel, targetPos)
                : machineLifecycle().checkPlayerInteract(player, targetLevel, targetPos);
    }

    private boolean checkInteractionAll(
            @Nullable ServerPlayer player, @Nullable ServerLevel targetLevel, List<BlockPos> positions) {
        for (BlockPos p : positions) {
            if (!checkInteraction(player, targetLevel, p)) return false;
        }
        return true;
    }

    @Nullable
    private ItemStack peekStepHeldItem(AnalyzedStep step) {
        if (step.kind() != AssemblyStepKind.DEPLOYING) return null;
        int slot = step.aggregatedInputSlot();
        if (step.isReusableHeld()) {
            return reusableHeldStock.get(slot);
        }
        return slot >= 0 && slot < remaining.size() ? remaining.get(slot) : null;
    }

    @Nullable
    private FluidStack peekStepFluid(AnalyzedStep step) {
        if (step.kind() != AssemblyStepKind.FILLING) return null;
        int slot = step.aggregatedInputSlot();
        if (slot < 0 || slot >= remaining.size()) return null;
        FluidStack fs = FluidTokenItem.fluid(remaining.get(slot));
        if (fs.isEmpty()) return null;
        FluidStack copy = fs.copy();
        copy.setAmount(step.requiredFluidMb());
        return copy;
    }

    private static ProbeOutcome selectMostInformativeFailure(
            @Nullable ProbeOutcome current, ProbeOutcome candidate) {
        if (current == null) return candidate;
        return failureRank(candidate.status()) > failureRank(current.status()) ? candidate : current;
    }

    private static int failureRank(ProbeStatus status) {
        return switch (status) {
            case READY -> 5;
            case BUSY -> 4;
            case UNPOWERED -> 3;
            case UNLOADED -> 2;
            case FILTER_CONFLICT, MODE_CONFLICT -> 1;
            case INVALID_STRUCTURE -> 0;
        };
    }

    CreateMultiMachineLifecycle pipelineLifecycleForTest() {
        return machineLifecycle();
    }

    Map<AssemblyStepKind, ResolvedStepMachine> assignedMachinesForTest() {
        return Map.copyOf(assignedMachines);
    }

    int currentStepForTest() {
        return currentStep;
    }

    void seedMidwayStateForTest(
            ServerLevel testLevel,
            BlockPos testPos,
            MinecraftServer testServer,
            UUID testOwnerId,
            SequencedAssemblyRecipe testRecipe,
            AnalyzedAssembly testAnalyzed,
            int stepIndex,
            ItemStack halfBuiltItem,
            ItemStack remainingTool) {
        this.level = testLevel;
        this.pos = testPos;
        this.machineServer = testServer;
        this.ownerPlayerId = testOwnerId;
        this.recipe = testRecipe;
        this.assemblyRecipe = testRecipe;
        this.analyzed = testAnalyzed;
        this.required = testAnalyzed.aggregatedInputs();
        this.currentStep = stepIndex;
        this.currentItem = halfBuiltItem.copy();
        this.started = true;
        if (remainingTool != null && !remainingTool.isEmpty()) {
            this.reusableHeldStock.put(1, remainingTool.copy());
        }
    }
}
