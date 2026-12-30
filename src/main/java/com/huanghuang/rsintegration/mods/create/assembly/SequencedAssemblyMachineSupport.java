package com.huanghuang.rsintegration.mods.create.assembly;

import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.service.CraftPrerequisiteChecks;
import com.huanghuang.rsintegration.mods.common.MachineWaterSupply;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.GridLayout;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology.TopologyResult;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedAssembly;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AnalyzedStep;
import com.huanghuang.rsintegration.mods.create.assembly.SequencedAssemblyRecipeSupport.AssemblyStepKind;
import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateProcessingOutputSemantics;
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
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.crafter.MechanicalCraftingRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerApplicationRecipe;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerItemHandler;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Real-machine discovery, structural validation, interference guards (Saw filter, Deployer
 * filter/mode/SandPaper preemption, Step 0 recipe ambiguity), {@code RecipeMachineStateRule}s,
 * and {@code CraftPrerequisiteChecks} for both Mechanical Crafter and Sequenced Assembly.
 *
 * <p>Strictly server-safe: NEVER references client classes (never calls
 * {@code DeployerBlockEntity#getHandPose()}) and NEVER force-loads chunks.</p>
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
    // Anchor machine identification (no reflection, works on client & server)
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
     * Predicate for {@code AltarBindingRegistry.registerDynamicTypeMatcher(ID_SEQUENCED_ASSEMBLY, ...)}
     * recognizing any of the 4 participating Create machines (or an explicit assembly binding)
     * as a valid Sequenced Assembly anchor without fabricating any synthetic block.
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
    // Server-safe Deployer NBT state reader (NEVER calls getHandPose())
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
    // Dynamic bound-machine discovery across player's real Create bindings
    // -------------------------------------------------------------------------

    public static List<MachineAddress> discoverBoundMachines(
            ServerPlayer player,
            AssemblyStepKind kind,
            @Nullable ResourceLocation anchorDim,
            @Nullable BlockPos anchorPos) {
        Set<MachineAddress> ordered = new LinkedHashSet<>();

        // Prefer the explicit anchor machine if it matches the requested kind.
        if (anchorDim != null && anchorPos != null && player.server != null) {
            ServerLevel anchorLevel = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, anchorDim));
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
                } else if (inferred == null && player.server != null) {
                    ServerLevel lvl = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, bound.dim()));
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
    // Real machine structure, power, idle, and interference-guard probing
    // -------------------------------------------------------------------------

    public static ProbeOutcome probeMachine(
            ServerLevel level,
            BlockPos pos,
            AssemblyStepKind kind,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks) {
        if (!CreateKineticSupport.isPosLoaded(level, pos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved() || stepKindFromBlockEntity(be) != kind) {
            return new ProbeOutcome(ProbeStatus.INVALID_STRUCTURE,
                    Component.translatable("rsi.create.error.structure"));
        }

        return switch (kind) {
            case DEPLOYING -> probeDeployer(level, (DeployerBlockEntity) be, assembly, lockOwner, checkIdleAndLocks);
            case PRESSING -> probePress(level, (MechanicalPressBlockEntity) be, lockOwner, checkIdleAndLocks);
            case FILLING -> probeSpout(level, (SpoutBlockEntity) be, assembly, lockOwner, checkIdleAndLocks);
            case CUTTING -> probeSaw(level, (SawBlockEntity) be, assembly, lockOwner, checkIdleAndLocks);
        };
    }

    private static ProbeOutcome probeDeployer(
            ServerLevel level,
            DeployerBlockEntity deployer,
            AnalyzedAssembly assembly,
            @Nullable Object lockOwner,
            boolean checkIdleAndLocks) {
        BlockPos pos = deployer.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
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

        // Interference guard: Deployer's FilteringBehaviour must accept EVERY deploying step's held item,
        // otherwise DeployerBlockEntity.tick() kicks our held item into overflowItems and deadlocks!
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
            if (depot == null || !depot.isEmpty()
                    || handler == null || handler.getSlots() != 1
                    || !handler.getHeld().isEmpty()
                    || !DEPLOYER_STATE_WAITING.equals(ds.state())) {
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
            boolean checkIdleAndLocks) {
        BlockPos pos = press.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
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
            boolean checkIdleAndLocks) {
        BlockPos pos = spout.getBlockPos();
        BlockPos mid = pos.below(1);
        BlockPos depotPos = pos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, pos, mid, depotPos)) {
            return new ProbeOutcome(ProbeStatus.UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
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

        // Verify tank can accommodate every filling step's fluid without overwriting unrelated player fluid.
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

        // Interference guard #1 (machine-io-spec.md §10.2):
        // SawBlockEntity.getRecipes() gates SequencedAssemblyRecipe behind filtering.test(resultItem)!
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
        // Reject if an adjacent BeltFunnel sits directly above the Depot and would hijack items.
        if (AbstractFunnelBlock.isFunnel(level.getBlockState(mid))) return null;
        return depotBe;
    }

    private static boolean isLockedByOther(ResourceLocation dim, BlockPos pos, @Nullable Object owner) {
        return owner == null
                ? CreateWorkstationLocks.isLocked(dim, pos)
                : CreateWorkstationLocks.isLockedByOther(dim, pos, owner);
    }

    // -------------------------------------------------------------------------
    // Create 6.0.8 Interference Guards (§10.2)
    // -------------------------------------------------------------------------

    /**
     * Interference Guard #2: In Create 6.0.8, {@code DeployerBlockEntity#getRecipe} checks
     * {@code heldItem instanceof SandPaperItem} and matches {@code SANDPAPER_POLISHING} BEFORE
     * firing {@code DeployerRecipeSearchEvent} (where {@code SequencedAssemblyRecipe} sits at priority 100).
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
     * Interference Guard #3: On Step 0 (untagged base item), Create's 3-arg
     * {@code SequencedAssemblyRecipe.getRecipe(level, stack, type, clazz)} returns the FIRST
     * matching {@link SequencedAssemblyRecipe} in {@code RecipeManager}. If an earlier recipe
     * shares the same base item and first machine type (and held item/fluid where applicable),
     * it would hijack Step 0 and stamp the wrong {@code SequencedAssembly.id}.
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

    /** Pure helper for unit-testing Step 0 multi-sequence collision detection. */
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
                // Reached target first -> Create's stream will pick target cleanly.
                return null;
            }
            if (other.getIngredient() == null || !other.getIngredient().test(baseItem)) continue;
            List<SequencedRecipe<?>> seq = other.getSequence();
            if (seq == null || seq.isEmpty()) continue;
            var firstSub = seq.get(0).getRecipe();
            if (firstSub == null) continue;

            boolean matchesKind = switch (stepZeroKind) {
                case PRESSING -> firstSub instanceof com.simibubi.create.content.kinetics.press.PressingRecipe;
                case CUTTING -> firstSub instanceof com.simibubi.create.content.kinetics.saw.CuttingRecipe;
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

    // -------------------------------------------------------------------------
    // Live RecipeMachineStateRules (AltarBindingRegistry)
    // -------------------------------------------------------------------------

    public static final AltarBindingRegistry.RecipeMachineStateRule CRAFTER_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof MechanicalCraftingRecipe;
                }

                @Override
                public boolean accepts(@Nullable BlockEntity be, Recipe<?> recipe) {
                    if (!(be instanceof MechanicalCrafterBlockEntity crafter) || be.getLevel() == null) {
                        return false;
                    }
                    TopologyResult result = MechanicalCrafterTopology.analyzeChain(be.getLevel(), crafter);
                    if (!result.valid()) return false;
                    var specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(recipe);
                    return MechanicalCrafterTopology.fitRecipe(result.layout(), recipe, specs).isPresent();
                }
            };

    public static final AltarBindingRegistry.RecipeMachineStateRule SEQUENCED_ASSEMBLY_STATE_RULE =
            new AltarBindingRegistry.RecipeMachineStateRule() {
                @Override
                public boolean requiresLiveState(Recipe<?> recipe) {
                    return recipe instanceof SequencedAssemblyRecipe;
                }

                @Override
                public boolean accepts(@Nullable BlockEntity be, Recipe<?> recipe) {
                    if (!(recipe instanceof SequencedAssemblyRecipe seq) || be == null || be.isRemoved()) {
                        return false;
                    }
                    AssemblyStepKind kind = stepKindFromBlockEntity(be);
                    if (kind == null) return false;
                    AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
                    if (analyzed == null || !analyzed.requiredKinds().contains(kind)) return false;
                    Level lvl = be.getLevel();
                    if (lvl == null) return true;
                    return switch (kind) {
                        case DEPLOYING -> be.getBlockState().hasProperty(DirectionalKineticBlock.FACING)
                                && be.getBlockState().getValue(DirectionalKineticBlock.FACING) == Direction.DOWN
                                && validateDepotBelow(lvl, be.getBlockPos()) != null;
                        case PRESSING, FILLING -> validateDepotBelow(lvl, be.getBlockPos()) != null;
                        case CUTTING -> be.getBlockState().hasProperty(SawBlock.FACING)
                                && be.getBlockState().getValue(SawBlock.FACING) == Direction.UP;
                    };
                }
            };

    // -------------------------------------------------------------------------
    // CraftPrerequisiteChecks (Preview & Candidate views)
    // -------------------------------------------------------------------------

    public static CraftPrerequisiteChecks.Preview inspectCrafterPreview(
            CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        if (binding == null || binding.player() == null || binding.recipe() == null) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        Recipe<?> recipe = binding.recipe();
        if (!MechanicalCrafterRecipeHandler.isSupportedByCrafter(recipe)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        MinecraftServer server = binding.player().server;
        if (binding.dimension() != null && binding.position() != null && server != null) {
            ServerLevel lvl = server.getLevel(ResourceKey.create(Registries.DIMENSION, binding.dimension()));
            if (CreateKineticSupport.isPosLoaded(lvl, binding.position())) {
                MechanicalCrafterBlockEntity be = CreateKineticSupport.loadedBlockEntity(
                        lvl, binding.position(), MechanicalCrafterBlockEntity.class);
                if (be != null) {
                    TopologyResult result = MechanicalCrafterTopology.analyzeChain(lvl, be);
                    if (!result.valid()) {
                        warnings.add(MechanicalCrafterTopology.errorComponent(result.error()));
                        blocked = true;
                    } else {
                        GridLayout layout = result.layout();
                        var specs = MechanicalCrafterRecipeHandler.extractNonEmptyIngredients(recipe);
                        if (MechanicalCrafterTopology.fitRecipe(layout, recipe, specs).isEmpty()) {
                            warnings.add(Component.translatable("rsi.create.error.crafter_layout_mismatch"));
                            blocked = true;
                        }
                    }
                }
            }
        }
        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    public static CraftPrerequisiteChecks.Preview inspectSequencedAssemblyPreview(
            CraftPrerequisiteChecks.Binding binding, List<PlanStep> steps) {
        if (binding == null || binding.player() == null
                || !(binding.recipe() instanceof SequencedAssemblyRecipe seq)) {
            return CraftPrerequisiteChecks.Preview.info(List.of());
        }
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
        if (analyzed == null) {
            return CraftPrerequisiteChecks.Preview.of(
                    List.of(Component.translatable("rsi.create.error.recipe")), true);
        }

        List<Component> warnings = new ArrayList<>();
        boolean blocked = false;
        ServerPlayer player = binding.player();

        if (analyzed.hasFluidSteps()
                && (binding.endpoint() == null || !MachineWaterSupply.supportsFluidStorage(binding.endpoint()))) {
            warnings.add(Component.translatable("rsi.create.error.fluid_storage"));
            blocked = true;
        }

        for (AssemblyStepKind kind : analyzed.requiredKinds()) {
            List<MachineAddress> addresses = discoverBoundMachines(
                    player, kind, binding.dimension(), binding.position());
            if (addresses.isEmpty()) {
                warnings.add(Component.translatable(
                        "rsi.create.error.assembly_missing_machine",
                        Component.translatable(kind.displayLangKey())));
                blocked = true;
                continue;
            }
            boolean anyUsable = false;
            Component firstFatal = null;
            for (MachineAddress addr : addresses) {
                ServerLevel lvl = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, addr.dim()));
                if (lvl == null) continue;
                ProbeOutcome outcome = probeMachine(lvl, addr.pos(), kind, analyzed, null, false);
                if (outcome.ready() || outcome.status() == ProbeStatus.UNLOADED
                        || outcome.status() == ProbeStatus.UNPOWERED
                        || outcome.status() == ProbeStatus.BUSY) {
                    anyUsable = true;
                    break;
                }
                if (firstFatal == null && outcome.reason() != null) {
                    firstFatal = outcome.reason();
                }
            }
            if (!anyUsable) {
                warnings.add(firstFatal != null ? firstFatal
                        : Component.translatable(
                                "rsi.create.error.assembly_missing_machine",
                                Component.translatable(kind.displayLangKey())));
                blocked = true;
            }
        }

        if (!CreateProcessingOutputSemantics.isWeightedPoolDeterministic(seq.resultPool)) {
            int pct = (int) Math.round(
                    CreateProcessingOutputSemantics.weightedPoolProbability(seq.resultPool, 0) * 100.0D);
            warnings.add(Component.translatable("rsi.create.warn.assembly_probabilistic", pct));
        }

        return CraftPrerequisiteChecks.Preview.of(warnings, blocked);
    }

    public static CraftPrerequisiteChecks.CandidateResult inspectSequencedAssemblyCandidates(
            CraftPrerequisiteChecks.Binding binding) {
        if (binding == null || binding.player() == null
                || !(binding.recipe() instanceof SequencedAssemblyRecipe seq)) {
            return new CraftPrerequisiteChecks.CandidateResult(List.of(), List.of());
        }
        AnalyzedAssembly analyzed = SequencedAssemblyRecipeSupport.analyze(seq);
        if (analyzed == null) {
            return new CraftPrerequisiteChecks.CandidateResult(List.of(), List.of());
        }

        ServerPlayer player = binding.player();
        Map<MachineAddress, MachineCandidateView> views = new LinkedHashMap<>();
        List<Component> warnings = new ArrayList<>();

        for (AssemblyStepKind kind : analyzed.requiredKinds()) {
            List<MachineAddress> addresses = discoverBoundMachines(
                    player, kind, binding.dimension(), binding.position());
            if (addresses.isEmpty()) {
                warnings.add(Component.translatable(
                        "rsi.create.error.assembly_missing_machine",
                        Component.translatable(kind.displayLangKey())));
                continue;
            }
            for (MachineAddress addr : addresses) {
                if (views.containsKey(addr)) continue;
                ServerLevel lvl = player.server.getLevel(ResourceKey.create(Registries.DIMENSION, addr.dim()));
                if (lvl == null || !CreateKineticSupport.isPosLoaded(lvl, addr.pos())) {
                    views.put(addr, new MachineCandidateView(
                            addr.dim().toString(), addr.pos().getX(), addr.pos().getY(), addr.pos().getZ(),
                            ItemStack.EMPTY, MachineCandidateView.State.TEMPORARY,
                            Component.translatable("rsi.create.error.chunk_unloaded")));
                    continue;
                }
                ItemStack icon = new ItemStack(lvl.getBlockState(addr.pos()).getBlock());
                ProbeOutcome outcome = probeMachine(lvl, addr.pos(), kind, analyzed, null, true);
                MachineCandidateView.State state = switch (outcome.status()) {
                    case READY -> MachineCandidateView.State.READY;
                    case UNLOADED, UNPOWERED, BUSY -> MachineCandidateView.State.TEMPORARY;
                    case INVALID_STRUCTURE, FILTER_CONFLICT, MODE_CONFLICT -> MachineCandidateView.State.INCOMPATIBLE;
                };
                Component statusText = outcome.ready()
                        ? Component.translatable("rsi.machine_candidate.ready")
                        : (outcome.reason() != null
                                ? outcome.reason()
                                : Component.translatable("rsi.machine_candidate.temporary"));
                views.put(addr, new MachineCandidateView(
                        addr.dim().toString(), addr.pos().getX(), addr.pos().getY(), addr.pos().getZ(),
                        icon, state, statusText));
            }
        }
        return new CraftPrerequisiteChecks.CandidateResult(List.copyOf(views.values()), warnings);
    }
}
