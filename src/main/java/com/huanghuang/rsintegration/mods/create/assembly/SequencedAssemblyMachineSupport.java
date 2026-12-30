package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateMultiMachineLifecycle;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry.BoundMachine;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.registry.ModType;
import com.simibubi.create.AllRecipeTypes;
import com.simibubi.create.content.equipment.sandPaper.SandPaperItem;
import com.simibubi.create.content.equipment.sandPaper.SandPaperPolishingRecipe;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.fluids.transfer.FillingRecipe;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.belt.behaviour.BeltProcessingBehaviour;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.press.PressingRecipe;
import com.simibubi.create.content.kinetics.saw.CuttingRecipe;
import com.simibubi.create.content.kinetics.saw.SawBlock;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.funnel.AbstractFunnelBlock;
import com.simibubi.create.content.processing.sequenced.SequencedAssemblyRecipe;
import com.simibubi.create.content.processing.sequenced.SequencedRecipe;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * 序列装配真实机器发现、结构/权限/空闲探测与 3 大干扰守卫（动力锯过滤槽、机械手过滤/模式/砂纸抢占、
 * Step 0 多序列首步冲突）。
 *
 * <p>严格服务端安全：绝不引用任何客户端类（不调用 {@code DeployerBlockEntity#getHandPose()}），
 * 绝不强加载未加载区块；预览/候选检查与状态规则已拆分至 {@link SequencedAssemblyPreviewChecks}。</p>
 */
public final class SequencedAssemblyMachineSupport {
    public static final String DEPLOYER_MODE_USE = "USE";
    public static final String DEPLOYER_STATE_WAITING = "WAITING";
    public static final String DEPLOYER_STATE_EXPANDING = "EXPANDING";
    public static final String DEPLOYER_STATE_RETRACTING = "RETRACTING";

    private SequencedAssemblyMachineSupport() {}

    public record DeployerState(String mode, String state, int timer, boolean redstoneLocked) {}

    public record MachineAddress(ResourceLocation dim, BlockPos pos) {
        public MachineAddress {
            Objects.requireNonNull(dim, "dim");
            Objects.requireNonNull(pos, "pos");
            pos = pos.immutable();
        }
    }

    public record ResolvedStepMachine(
            AssemblyStepKind kind,
            ServerLevel level,
            ResourceLocation dim,
            BlockPos machinePos,
            @Nullable BlockPos depotPos) {
        public ResolvedStepMachine {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(level, "level");
            Objects.requireNonNull(dim, "dim");
            Objects.requireNonNull(machinePos, "machinePos");
            machinePos = machinePos.immutable();
            depotPos = depotPos == null ? null : depotPos.immutable();
        }

        public List<BlockPos> lockPositions() {
            return depotPos == null ? List.of(machinePos) : List.of(machinePos, depotPos);
        }
    }

    public enum ProbeStatus {
        READY,
        UNLOADED,
        UNPOWERED,
        BUSY,
        INVALID_STRUCTURE,
        FILTER_CONFLICT,
        MODE_CONFLICT
    }

    public record ProbeOutcome(ProbeStatus status, @Nullable Component reason) {
        public boolean ready() {
            return status == ProbeStatus.READY;
        }
    }

    // -------------------------------------------------------------------------
    // 锚点机器识别（零反射、客户端/服务端通用）
    // -------------------------------------------------------------------------

    public static boolean isSequencedAssemblyBlockKey(@Nullable String blockKey) {
        if (blockKey == null || blockKey.isBlank()) return false;
        return blockKey.toLowerCase(Locale.ROOT).startsWith(CreateModIds.ID_SEQUENCED_ASSEMBLY + "||");
    }

    @Nullable
    public static AssemblyStepKind stepKindFromBlockKey(@Nullable String blockKey) {
        if (blockKey == null || blockKey.isBlank()) return null;
        String lower = blockKey.toLowerCase(Locale.ROOT);
        if (lower.startsWith(CreateModIds.ID_DEPLOYER + "||") || lower.contains("block.create.deployer")) {
            return AssemblyStepKind.DEPLOYING;
        }
        if (lower.startsWith(CreateModIds.ID_PRESS + "||") || lower.contains("block.create.mechanical_press")) {
            return AssemblyStepKind.PRESSING;
        }
        if (lower.startsWith(CreateModIds.ID_SPOUT + "||") || lower.contains("block.create.spout")) {
            return AssemblyStepKind.FILLING;
        }
        if (lower.startsWith(CreateModIds.ID_SAW + "||") || lower.contains("block.create.mechanical_saw")) {
            return AssemblyStepKind.CUTTING;
        }
        return null;
    }

    @Nullable
    public static AssemblyStepKind stepKindFromBlockEntity(@Nullable BlockEntity be) {
        if (be instanceof DeployerBlockEntity) return AssemblyStepKind.DEPLOYING;
        if (be instanceof MechanicalPressBlockEntity) return AssemblyStepKind.PRESSING;
        if (be instanceof SpoutBlockEntity) return AssemblyStepKind.FILLING;
        if (be instanceof SawBlockEntity) return AssemblyStepKind.CUTTING;
        return null;
    }

    /**
     * 提供给 {@code AltarBindingRegistry.registerDynamicTypeMatcher(ID_SEQUENCED_ASSEMBLY, ...)} 的锚点判定：
     * 复用玩家已绑定的 4 类真实 Create 机器（机械手、压机、注液器、动力锯），不虚构新方块。
     */
    public static boolean isAnchorBindingEntry(@Nullable BindingStorage.BindingEntry entry) {
        if (entry == null) return false;
        if (isSequencedAssemblyBlockKey(entry.blockKey())) return true;
        if (stepKindFromBlockKey(entry.blockKey()) != null) return true;
        String regKey = entry.blockRegKey();
        if (regKey == null || regKey.isBlank()) return false;
        return CreateModIds.BLOCK_DEPLOYER.toString().equals(regKey)
                || CreateModIds.BLOCK_MECHANICAL_PRESS.toString().equals(regKey)
                || CreateModIds.BLOCK_SPOUT.toString().equals(regKey)
                || CreateModIds.BLOCK_MECHANICAL_SAW.toString().equals(regKey);
    }

    // -------------------------------------------------------------------------
    // 服务端安全机械手 NBT 状态读取（严禁调用 getHandPose()）
    // -------------------------------------------------------------------------

    public static DeployerState readDeployerState(DeployerBlockEntity deployer) {
        CompoundTag tag = new CompoundTag();
        deployer.write(tag, false);
        String mode = tag.getString("Mode");
        String state = tag.getString("State");
        int timer = tag.getInt("Timer");
        boolean powered = tag.getBoolean("Powered");
        return new DeployerState(
                mode.isEmpty() ? DEPLOYER_MODE_USE : mode,
                state.isEmpty() ? DEPLOYER_STATE_WAITING : state,
                timer,
                powered);
    }

    @Nullable
    public static DeployerItemHandler resolveDeployerHandler(DeployerBlockEntity deployer) {
        IItemHandler raw = deployer.getCapability(ForgeCapabilities.ITEM_HANDLER, null).orElse(null);
        return raw instanceof DeployerItemHandler dih ? dih : null;
    }

    // -------------------------------------------------------------------------
    // 动态发现玩家已绑定的真实参与机器
    // -------------------------------------------------------------------------

    public static List<MachineAddress> discoverBoundMachines(
            ServerPlayer player,
            AssemblyStepKind kind,
            @Nullable ResourceLocation anchorDim,
            @Nullable BlockPos anchorPos) {
        Set<MachineAddress> ordered = new LinkedHashSet<>();
        var server = player.getServer() != null ? player.getServer() : player.server;

        // 优先使用本次触发的锚点机器（若其类型匹配）。
        if (anchorDim != null && anchorPos != null && server != null) {
            ServerLevel anchorLevel = server.getLevel(ResourceKey.create(Registries.DIMENSION, anchorDim));
            if (CreateKineticSupport.isPosLoaded(anchorLevel, anchorPos)
                    && stepKindFromBlockEntity(anchorLevel.getBlockEntity(anchorPos)) == kind) {
                ordered.add(new MachineAddress(anchorDim, anchorPos));
            }
        }

        ModType kindModType = ModType.findById(kind.modTypeId());
        if (kindModType != null && kindModType != ModType.GENERIC) {
            for (BoundMachine bound : AltarBindingRegistry.getBoundMachinesForType(player, kindModType)) {
                ordered.add(new MachineAddress(bound.dim(), bound.pos()));
            }
        }

        ModType assemblyType = ModType.findById(CreateModIds.ID_SEQUENCED_ASSEMBLY);
        if (assemblyType != null && assemblyType != ModType.GENERIC) {
            for (BoundMachine bound : AltarBindingRegistry.getBoundMachinesForType(player, assemblyType)) {
                AssemblyStepKind inferred = stepKindFromBlockKey(bound.blockKey());
                if (inferred == kind) {
                    ordered.add(new MachineAddress(bound.dim(), bound.pos()));
                } else if (inferred == null && server != null) {
                    ServerLevel lvl = server.getLevel(ResourceKey.create(Registries.DIMENSION, bound.dim()));
                    if (CreateKineticSupport.isPosLoaded(lvl, bound.pos())
                            && stepKindFromBlockEntity(lvl.getBlockEntity(bound.pos())) == kind) {
                        ordered.add(new MachineAddress(bound.dim(), bound.pos()));
                    }
                }
            }
        }

        return List.copyOf(ordered);
    }

    // -------------------------------------------------------------------------
    // 真实机器结构、权限、动力、空闲与干扰守卫探测
    // -------------------------------------------------------------------------

    /** 向后兼容重载（不传玩家时跳过领地权限校验，用于既有无玩家单测）。 */
    public static ProbeOutcome probeMachine(
            ServerLevel level,
            BlockPos pos,
            AssemblyStepKind kind,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks) {
        return probeMachine(level, pos, kind, assembly, lockOwner, checkIdleAndLocks, null);
    }

    /** 完整探测（当 {@code player != null} 时同时校验机器与置物台底座的领地交互权限）。 */
    public static ProbeOutcome probeMachine(
            ServerLevel level,
            BlockPos pos,
            AssemblyStepKind kind,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks,
            @Nullable ServerPlayer player) {
        return probeMachine(level, pos, kind, assembly, lockOwner, checkIdleAndLocks, player, null);
    }

    /** 同包带权限策略重载（支持单测注入权限拒绝策略与运行时复核）。 */
    static ProbeOutcome probeMachine(
            ServerLevel level,
            BlockPos pos,
            AssemblyStepKind kind,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks,
            @Nullable ServerPlayer player,
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride) {
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        if (player != null && !checkInteract(permissionOverride, player, level, pos)) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved() || stepKindFromBlockEntity(be) != kind) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }

        return switch (kind) {
            case DEPLOYING -> probeDeployer(level, (DeployerBlockEntity) be, assembly, lockOwner, checkIdleAndLocks, player, permissionOverride);
            case PRESSING -> probePress(level, (MechanicalPressBlockEntity) be, lockOwner, checkIdleAndLocks, player, permissionOverride);
            case FILLING -> probeSpout(level, (SpoutBlockEntity) be, assembly, lockOwner, checkIdleAndLocks, player, permissionOverride);
            case CUTTING -> probeSaw(level, (SawBlockEntity) be, assembly, lockOwner, checkIdleAndLocks);
        };
    }

    private static boolean checkInteract(
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride,
            ServerPlayer player,
            ServerLevel level,
            BlockPos pos) {
        if (player.hasDisconnected()) return false;
        return permissionOverride != null
                ? permissionOverride.canInteract(player, level, pos)
                : CreateMultiMachineLifecycle.canPlayerInteract(player, level, pos);
    }

    private static ProbeOutcome probeDeployer(
            ServerLevel level,
            DeployerBlockEntity deployer,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks,
            @Nullable ServerPlayer player,
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride) {
        BlockPos pos = deployer.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        if (player != null && !checkInteract(permissionOverride, player, level, depotPos)) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }
        BlockState state = deployer.getBlockState();
        if (!state.hasProperty(DirectionalKineticBlock.FACING)
                || state.getValue(DirectionalKineticBlock.FACING) != Direction.DOWN) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.assembly_deployer_facing"));
        }
        DepotBlockEntity depotBe = validateDepotBelow(level, pos);
        if (depotBe == null) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.assembly_depot_missing"));
        }
        DeployerState ds = readDeployerState(deployer);
        if (!DEPLOYER_MODE_USE.equals(ds.mode())) {
            return new ProbeOutcome(ProbeStatus.MODE_CONFLICT,
                    Component.translatable("rsi.create.error.assembly_deployer_mode"));
        }
        if (ds.redstoneLocked()) {
            return new ProbeOutcome(ProbeStatus.MODE_CONFLICT,
                    Component.translatable("rsi.create.error.assembly_deployer_redstone"));
        }
        if (!CreateKineticSupport.isPowered(deployer, false)) {
            return new ProbeOutcome(ProbeStatus.UNPOWERED,
                    Component.translatable("rsi.create.error.no_power"));
        }
        if (deployer.getPlayer() == null) {
            return new ProbeOutcome(ProbeStatus.BUSY,
                    Component.translatable("rsi.create.error.workstation_busy"));
        }

        // 干扰守卫：机械手过滤槽必须放行全部机械手步骤所需的手持物，否则会被弹出到 overflowItems 死锁。
        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(deployer);
        if (filter != null && filter.isActive() && !filter.getFilter().isEmpty()) {
            for (AnalyzedStep step : assembly.sequenceSteps()) {
                if (step.kind() != AssemblyStepKind.DEPLOYING || step.extraItemIngredient() == null) continue;
                boolean matchesAny = false;
                for (ItemStack candidate : step.extraItemIngredient().getItems()) {
                    if (!candidate.isEmpty() && filter.test(candidate)) {
                        matchesAny = true;
                        break;
                    }
                }
                if (!matchesAny) {
                    return new ProbeOutcome(ProbeStatus.FILTER_CONFLICT,
                            Component.translatable("rsi.create.error.assembly_deployer_filter"));
                }
            }
        }

        if (checkIdleAndLocks) {
            ResourceLocation dim = level.dimension().location();
            if (isLockedByOther(dim, pos, lockOwner) || isLockedByOther(dim, depotPos, lockOwner)) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.workstation_busy"));
            }
            DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
            DeployerItemHandler handler = resolveDeployerHandler(deployer);
            // 注意 Create 6.0.8 真实行为：当机械手空手对着空置物台通电时，DeployerHandler.shouldActivate(EMPTY)
            // 返回 true，导致机械手周期性空手自动伸手再收回（256 RPM 下 80% 时间处于 EXPANDING/RETRACTING）。
            // 若强要求 prepare 期必须命中 WAITING，重试退避可能持续错过 1-tick WAITING 窗口而假性超时。
            // 当且仅当置物台为空、主手为空、无溢出项（getSlots()==1）时，空手空拍属于合法空闲态，
            // 允许通过 prepare 并由 SequencedAssemblyStepExecutor 在回到 WAITING 时再正式投料！
            if (depot == null || !depot.isEmpty()
                    || handler == null || handler.getSlots() != 1
                    || !handler.getHeld().isEmpty()) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }
        }
        return new ProbeOutcome(ProbeStatus.READY, null);
    }

    private static ProbeOutcome probePress(
            ServerLevel level,
            MechanicalPressBlockEntity press,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks,
            @Nullable ServerPlayer player,
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride) {
        BlockPos pos = press.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        if (player != null && !checkInteract(permissionOverride, player, level, depotPos)) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }
        DepotBlockEntity depotBe = validateDepotBelow(level, pos);
        if (depotBe == null) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.assembly_depot_missing"));
        }
        if (!CreateKineticSupport.isPowered(press, false)) {
            return new ProbeOutcome(ProbeStatus.UNPOWERED,
                    Component.translatable("rsi.create.error.no_power"));
        }
        if (checkIdleAndLocks) {
            ResourceLocation dim = level.dimension().location();
            if (isLockedByOther(dim, pos, lockOwner) || isLockedByOther(dim, depotPos, lockOwner)) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.workstation_busy"));
            }
            DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
            if (depot == null || !depot.isEmpty() || press.getPressingBehaviour().running) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }
        }
        return new ProbeOutcome(ProbeStatus.READY, null);
    }

    private static ProbeOutcome probeSpout(
            ServerLevel level,
            SpoutBlockEntity spout,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks,
            @Nullable ServerPlayer player,
            @Nullable CreateMultiMachineLifecycle.InteractionPolicy permissionOverride) {
        BlockPos pos = spout.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        if (player != null && !checkInteract(permissionOverride, player, level, depotPos)) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }
        DepotBlockEntity depotBe = validateDepotBelow(level, pos);
        if (depotBe == null) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.assembly_depot_missing"));
        }
        SmartFluidTankBehaviour tankBehaviour = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        if (tankBehaviour == null) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }
        SmartFluidTank tank = tankBehaviour.getPrimaryHandler();
        FluidStack present = tank.getFluid();

        // 校验注液器储罐能够容纳全部注液步骤所需流体，绝不覆盖玩家预存异种流体。
        for (AnalyzedStep step : assembly.sequenceSteps()) {
            if (step.kind() != AssemblyStepKind.FILLING || step.extraFluidIngredient() == null) continue;
            if (step.requiredFluidMb() > tank.getCapacity()) {
                return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                        Component.translatable("rsi.create.error.assembly_spout_tank"));
            }
            if (!present.isEmpty()) {
                if (!step.extraFluidIngredient().test(present) || tank.getSpace() < step.requiredFluidMb()) {
                    return new ProbeOutcome(ProbeStatus.BUSY,
                            Component.translatable("rsi.create.error.assembly_spout_tank"));
                }
            }
        }

        if (checkIdleAndLocks) {
            ResourceLocation dim = level.dimension().location();
            if (isLockedByOther(dim, pos, lockOwner) || isLockedByOther(dim, depotPos, lockOwner)) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.workstation_busy"));
            }
            DepotBehaviour depot = depotBe.getBehaviour(DepotBehaviour.TYPE);
            if (depot == null || !depot.isEmpty() || spout.processingTicks != -1) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }
        }
        return new ProbeOutcome(ProbeStatus.READY, null);
    }

    private static ProbeOutcome probeSaw(
            ServerLevel level,
            SawBlockEntity saw,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks) {
        BlockPos pos = saw.getBlockPos();
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        BlockState state = saw.getBlockState();
        if (!state.hasProperty(SawBlock.FACING) || state.getValue(SawBlock.FACING) != Direction.UP) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.assembly_saw_facing"));
        }
        if (!CreateKineticSupport.isPowered(saw, false)) {
            return new ProbeOutcome(ProbeStatus.UNPOWERED,
                    Component.translatable("rsi.create.error.no_power"));
        }

        // 干扰守卫 #1：SawBlockEntity.getRecipes() 会用过滤槽校验过渡产物是否被允许。
        FilteringBehaviour filter = CreateKineticSupport.filteringBehaviour(saw);
        if (filter != null && filter.isActive() && !filter.getFilter().isEmpty()) {
            for (AnalyzedStep step : assembly.sequenceSteps()) {
                if (step.kind() != AssemblyStepKind.CUTTING) continue;
                if (!filter.test(step.declaredStepResult())) {
                    return new ProbeOutcome(ProbeStatus.FILTER_CONFLICT,
                            Component.translatable("rsi.create.error.assembly_saw_filter"));
                }
            }
        }

        if (checkIdleAndLocks) {
            ResourceLocation dim = level.dimension().location();
            if (isLockedByOther(dim, pos, lockOwner)) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.workstation_busy"));
            }
            if (!saw.inventory.isEmpty()) {
                return new ProbeOutcome(ProbeStatus.BUSY,
                        Component.translatable("rsi.create.error.inputs_occupied"));
            }
        }
        return new ProbeOutcome(ProbeStatus.READY, null);
    }

    @Nullable
    public static DepotBlockEntity validateDepotBelow(Level level, BlockPos machinePos) {
        BlockPos mid = machinePos.below(1);
        BlockPos depotPos = machinePos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, mid, depotPos)) return null;
        BlockEntity be = level.getBlockEntity(depotPos);
        if (!(be instanceof DepotBlockEntity depotBe) || depotBe.isRemoved()) return null;
        if (depotBe.getBehaviour(DepotBehaviour.TYPE) == null) return null;
        if (BeltProcessingBehaviour.isBlocked(level, depotPos)) return null;
        if (AbstractFunnelBlock.isFunnel(level.getBlockState(mid))) return null;
        return depotBe;
    }

    private static boolean isLockedByOther(ResourceLocation dim, BlockPos pos, @Nullable Object owner) {
        return owner == null
                ? CreateWorkstationLocks.isLocked(dim, pos)
                : CreateWorkstationLocks.isLockedByOther(dim, pos, owner);
    }

    // -------------------------------------------------------------------------
    // Create 6.0.8 干扰守卫
    // -------------------------------------------------------------------------

    /**
     * 干扰守卫 #2：Create 6.0.8 中 {@code DeployerBlockEntity#getRecipe} 在触发
     * {@code DeployerRecipeSearchEvent} 之前先检查手持 {@link SandPaperItem} 是否命中打磨配方。
     */
    public static boolean isPreemptedBySandpaperPolishing(
            Level level, ItemStack currentItem, ItemStack heldItem) {
        if (level == null || currentItem.isEmpty() || heldItem.isEmpty()) return false;
        if (!(heldItem.getItem() instanceof SandPaperItem)) return false;
        try {
            SandPaperPolishingRecipe.SandPaperInv inv = new SandPaperPolishingRecipe.SandPaperInv(currentItem.copy());
            return level.getRecipeManager()
                    .getRecipeFor(AllRecipeTypes.SANDPAPER_POLISHING.getType(), inv, level)
                    .isPresent();
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /**
     * 干扰守卫 #3：Step 0（尚未携带 {@code SequencedAssembly} NBT 的基础物品）在 Create 中会命中
     * {@code RecipeManager} 中排在前面的同名首步序列；提前检测并阻止抢占。
     */
    public static boolean hasStepZeroSequenceConflict(
            Level level,
            SequencedAssemblyRecipe target,
            AnalyzedStep stepZero,
            ItemStack baseItem,
            @Nullable ItemStack stepZeroHeld,
            @Nullable FluidStack stepZeroFluid) {
        if (level == null || target == null || stepZero == null || baseItem.isEmpty()) return false;
        List<SequencedAssemblyRecipe> allSequences;
        try {
            allSequences = level.getRecipeManager().getAllRecipesFor(AllRecipeTypes.SEQUENCED_ASSEMBLY.getType());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        return findConflictingStepZeroRecipe(allSequences, target, stepZero.kind(), baseItem, stepZeroHeld, stepZeroFluid)
                != null;
    }

    /** 纯函数版本的 Step 0 多序列冲突判定，便于直接单测。 */
    @Nullable
    public static ResourceLocation findConflictingStepZeroRecipe(
            List<SequencedAssemblyRecipe> allSequences,
            SequencedAssemblyRecipe target,
            AssemblyStepKind stepZeroKind,
            ItemStack baseItem,
            @Nullable ItemStack stepZeroHeld,
            @Nullable FluidStack stepZeroFluid) {
        if (allSequences == null || target == null || baseItem == null || baseItem.isEmpty()) return null;
        for (SequencedAssemblyRecipe other : allSequences) {
            if (other == null) continue;
            if (other.getId().equals(target.getId())) {
                return null;
            }
            if (other.getIngredient() == null || !other.getIngredient().test(baseItem)) continue;
            List<SequencedRecipe<?>> seq = other.getSequence();
            if (seq == null || seq.isEmpty()) continue;
            var firstSub = seq.get(0).getRecipe();
            if (firstSub == null) continue;

            boolean matchesKind = switch (stepZeroKind) {
                case PRESSING -> firstSub instanceof PressingRecipe;
                case CUTTING -> firstSub instanceof CuttingRecipe;
                case DEPLOYING -> firstSub instanceof DeployerApplicationRecipe dar
                        && stepZeroHeld != null && !stepZeroHeld.isEmpty()
                        && dar.getRequiredHeldItem().test(stepZeroHeld);
                case FILLING -> firstSub instanceof FillingRecipe fr
                        && stepZeroFluid != null && !stepZeroFluid.isEmpty()
                        && fr.getRequiredFluid().test(stepZeroFluid);
            };
            if (matchesKind) {
                return other.getId();
            }
        }
        return null;
    }
}
