package com.huanghuang.rsintegration.mods.create.fluid;

import com.huanghuang.rsintegration.mods.create.common.CreateKineticSupport;
import com.simibubi.create.api.behaviour.spouting.BlockSpoutingBehaviour;
import com.simibubi.create.content.fluids.drain.ItemDrainBlockEntity;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.belt.BeltBlockEntity;
import com.simibubi.create.content.kinetics.belt.behaviour.BeltProcessingBehaviour;
import com.simibubi.create.content.kinetics.belt.behaviour.DirectBeltInputBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBehaviour;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.content.logistics.funnel.AbstractFunnelBlock;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour;
import com.simibubi.create.foundation.fluid.SmartFluidTank;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.capability.IFluidHandler;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;

/**
 * Chunk-safe, reflection-free physical topology, tank, and capability access helpers for
 * Create 6.0.8 {@link SpoutBlockEntity} (+ {@link DepotBlockEntity}) and
 * {@link ItemDrainBlockEntity}.
 *
 * <p>Strictly adheres to Create 6.0.8 public APIs:
 * <ul>
 *     <li>Spout/Drain internal tanks are read via
 *         {@code getBehaviour(SmartFluidTankBehaviour.TYPE).getPrimaryHandler()} (never touching
 *         package-private fields).</li>
 *     <li>Spout strictly requires {@link DepotBlockEntity} at {@code pos.below(2)}; open Belts
 *         and world blocks (including {@link BlockSpoutingBehaviour} targets) are rejected before
 *         consuming any materials.</li>
 *     <li>Item Drain {@code ITEM_HANDLER} is accessed exclusively on horizontal faces
 *         ({@code NORTH/SOUTH/EAST/WEST}) and {@code FLUID_HANDLER} strictly excludes
 *         {@code Direction.UP}.</li>
 * </ul>
 */
public final class CreateFluidStructureSupport {
    private static final Direction[] HORIZONTAL_SIDES = {
            Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST
    };

    private CreateFluidStructureSupport() {}

    public enum SpoutStructureStatus {
        VALID,
        CHUNK_UNLOADED,
        NOT_SPOUT,
        BELT_NOT_SUPPORTED,
        MISSING_DEPOT,
        MIDDLE_BLOCKED,
        FUNNEL_INTERFERENCE,
        BLOCK_SPOUTING_CONFLICT
    }

    public record SpoutStructure(
            SpoutStructureStatus status,
            @Nullable SpoutBlockEntity spout,
            @Nullable DepotBlockEntity depot,
            @Nullable DepotBehaviour depotBehaviour,
            @Nullable BlockPos depotPos,
            @Nullable Component errorMessage) {
        public boolean isValid() {
            return status == SpoutStructureStatus.VALID
                    && spout != null && depot != null && depotBehaviour != null && depotPos != null;
        }
    }

    public enum TankCompatibility {
        COMPATIBLE,
        EXCEEDS_CAPACITY,
        FLUID_CONFLICT,
        INSUFFICIENT_SPACE
    }

    // -------------------------------------------------------------------------
    // Spout + Depot structure inspection & binding validation
    // -------------------------------------------------------------------------

    public static SpoutStructure inspectSpoutStructure(@Nullable Level level, @Nullable BlockPos spoutPos) {
        if (level == null || spoutPos == null) {
            return invalidSpout(SpoutStructureStatus.NOT_SPOUT, Component.translatable("rsi.create.error.structure"));
        }
        BlockPos midPos = spoutPos.below();
        BlockPos depotPos = spoutPos.below(2);
        if (!CreateKineticSupport.arePositionsLoaded(level, spoutPos, midPos, depotPos)) {
            return invalidSpout(SpoutStructureStatus.CHUNK_UNLOADED,
                    Component.translatable("rsi.create.error.chunk_unloaded"));
        }

        BlockEntity root = level.getBlockEntity(spoutPos);
        if (!(root instanceof SpoutBlockEntity spout) || spout.isRemoved()) {
            return invalidSpout(SpoutStructureStatus.NOT_SPOUT, Component.translatable("rsi.create.error.structure"));
        }

        BlockEntity base = level.getBlockEntity(depotPos);
        if (base instanceof BeltBlockEntity) {
            return invalidSpout(SpoutStructureStatus.BELT_NOT_SUPPORTED,
                    Component.translatable("rsi.create.fluid.error.spout_use_depot"));
        }
        if (!(base instanceof DepotBlockEntity depot) || depot.isRemoved()) {
            return invalidSpout(SpoutStructureStatus.MISSING_DEPOT,
                    Component.translatable("rsi.create.fluid.error.spout_needs_depot"));
        }

        DepotBehaviour depotBehaviour = depot.getBehaviour(DepotBehaviour.TYPE);
        if (depotBehaviour == null) {
            return invalidSpout(SpoutStructureStatus.MISSING_DEPOT,
                    Component.translatable("rsi.create.fluid.error.spout_needs_depot"));
        }

        BlockState midState = level.getBlockState(midPos);
        if (midState != null && AbstractFunnelBlock.isFunnel(midState)) {
            return invalidSpout(SpoutStructureStatus.FUNNEL_INTERFERENCE,
                    Component.translatable("rsi.create.fluid.error.depot_funnel_blocked"));
        }

        if (isDepotProcessingBlocked(level, depotPos)) {
            return invalidSpout(SpoutStructureStatus.MIDDLE_BLOCKED,
                    Component.translatable("rsi.create.error.structure"));
        }

        // Defense-in-depth: ensure no BlockSpoutingBehaviour hijacks the base block.
        if (hasWorldBlockSpoutingBehaviour(level, depotPos)) {
            return invalidSpout(SpoutStructureStatus.BLOCK_SPOUTING_CONFLICT,
                    Component.translatable("rsi.create.fluid.error.spout_needs_depot"));
        }

        return new SpoutStructure(SpoutStructureStatus.VALID, spout, depot, depotBehaviour, depotPos.immutable(), null);
    }

    @Nullable
    public static Component validateSpoutBinding(Level level, BlockPos spoutPos) {
        SpoutStructure structure = inspectSpoutStructure(level, spoutPos);
        return structure.isValid() ? null : structure.errorMessage();
    }

    @Nullable
    public static Component validateDrainBinding(Level level, BlockPos drainPos) {
        if (!CreateKineticSupport.isPosLoaded(level, drainPos)) {
            return Component.translatable("rsi.create.error.chunk_unloaded");
        }
        BlockEntity be = level.getBlockEntity(drainPos);
        if (!(be instanceof ItemDrainBlockEntity drain) || drain.isRemoved()) {
            return Component.translatable("rsi.create.fluid.error.drain_invalid");
        }
        if (selectSafeHorizontalInsertSide(level, drain, drainPos) == null) {
            return Component.translatable("rsi.create.fluid.error.drain_invalid");
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Reflection-free tank access & strict conservation capacity checks
    // -------------------------------------------------------------------------

    @Nullable
    public static SmartFluidTank spoutPrimaryTank(@Nullable SpoutBlockEntity spout) {
        if (spout == null) return null;
        SmartFluidTankBehaviour behaviour = spout.getBehaviour(SmartFluidTankBehaviour.TYPE);
        return behaviour == null ? null : behaviour.getPrimaryHandler();
    }

    /** Returns Spout's external fluid insertion capability (never {@code Direction.DOWN}). */
    @Nullable
    public static IFluidHandler spoutInsertionHandler(@Nullable SpoutBlockEntity spout) {
        if (spout == null) return null;
        IFluidHandler cap = spout.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.UP).orElse(null);
        if (cap != null) return cap;
        return spoutPrimaryTank(spout);
    }

    @Nullable
    public static SmartFluidTank drainPrimaryTank(@Nullable ItemDrainBlockEntity drain) {
        if (drain == null) return null;
        SmartFluidTankBehaviour behaviour = drain.getBehaviour(SmartFluidTankBehaviour.TYPE);
        return behaviour == null ? null : behaviour.getPrimaryHandler();
    }

    /**
     * Returns Item Drain's fluid extraction capability from a non-{@code UP} side
     * ({@code Direction.DOWN} first, then horizontal faces, falling back to primary tank).
     * Strictly never queries {@code Direction.UP}.
     */
    @Nullable
    public static IFluidHandler drainExtractionHandler(@Nullable ItemDrainBlockEntity drain) {
        if (drain == null) return null;
        IFluidHandler down = drain.getCapability(ForgeCapabilities.FLUID_HANDLER, Direction.DOWN).orElse(null);
        if (down != null) return down;
        for (Direction side : HORIZONTAL_SIDES) {
            IFluidHandler cap = drain.getCapability(ForgeCapabilities.FLUID_HANDLER, side).orElse(null);
            if (cap != null) return cap;
        }
        return drainPrimaryTank(drain);
    }

    /**
     * Evaluates whether a machine tank can accept {@code deltaFluid} with zero fluid conflict
     * and zero partial-injection leakage.
     */
    public static TankCompatibility checkTankCanAccept(
            @Nullable FluidStack currentFluid, int tankCapacity, @Nullable FluidStack deltaFluid) {
        if (deltaFluid == null || deltaFluid.isEmpty() || deltaFluid.getAmount() <= 0) {
            return TankCompatibility.COMPATIBLE;
        }
        if (tankCapacity <= 0 || deltaFluid.getAmount() > tankCapacity) {
            return TankCompatibility.EXCEEDS_CAPACITY;
        }
        if (currentFluid == null || currentFluid.isEmpty()) {
            return TankCompatibility.COMPATIBLE;
        }
        if (!currentFluid.isFluidEqual(deltaFluid)) {
            return TankCompatibility.FLUID_CONFLICT;
        }
        int freeSpace = tankCapacity - currentFluid.getAmount();
        return freeSpace >= deltaFluid.getAmount()
                ? TankCompatibility.COMPATIBLE
                : TankCompatibility.INSUFFICIENT_SPACE;
    }

    // -------------------------------------------------------------------------
    // Item Drain horizontal IO side selection & zero-reflection progress reading
    // -------------------------------------------------------------------------

    /**
     * Selects a horizontal insertion face ({@code NORTH/SOUTH/EAST/WEST} only, never
     * {@code UP}/{@code DOWN}/{@code null}) for {@link ItemDrainBlockEntity}.
     *
     * <p>Prefers a face whose opposite exit neighbor has a sturdy blocking face and no
     * {@link DirectBeltInputBehaviour}, providing defense-in-depth alongside our 4-tick
     * post-processing extraction window so empty containers can never fly out.</p>
     */
    @Nullable
    public static Direction selectSafeHorizontalInsertSide(
            @Nullable Level level, @Nullable ItemDrainBlockEntity drain, @Nullable BlockPos drainPos) {
        if (drain == null) return null;
        Direction fallbackAny = null;
        Direction fallbackNoBelt = null;

        for (Direction side : HORIZONTAL_SIDES) {
            IItemHandler cap = drain.getCapability(ForgeCapabilities.ITEM_HANDLER, side).orElse(null);
            if (cap == null) continue;
            if (fallbackAny == null) fallbackAny = side;

            if (level == null || drainPos == null) continue;
            Direction travelDir = side.getOpposite();
            BlockPos exitPos = drainPos.relative(travelDir);
            if (!CreateKineticSupport.isPosLoaded(level, exitPos)) continue;

            boolean hasBeltReceiver = false;
            try {
                hasBeltReceiver = BlockEntityBehaviour.get(level, exitPos, DirectBeltInputBehaviour.TYPE) != null;
            } catch (RuntimeException | LinkageError ignored) {
                hasBeltReceiver = false;
            }
            if (hasBeltReceiver) continue;

            if (fallbackNoBelt == null) fallbackNoBelt = side;
            BlockState exitState = level.getBlockState(exitPos);
            if (exitState != null && exitState.isFaceSturdy(level, exitPos, side)) {
                return side;
            }
        }
        return fallbackNoBelt != null ? fallbackNoBelt : fallbackAny;
    }

    /** 分液池单次 NBT 快照（合并 {@code ProcessingTicks} 与 {@code HeldItem.Pos}，避免同 tick 重复序列化）。 */
    public record DrainState(int processingTicks, float beltPosition) {
        public static final DrainState EMPTY = new DrainState(0, -1.0F);
    }

    /** 单次调用 {@code drain.write(tag, false)} 读取分液池加工倒计时与传送位置快照。 */
    public static DrainState readDrainState(@Nullable ItemDrainBlockEntity drain) {
        if (drain == null) return DrainState.EMPTY;
        CompoundTag tag = new CompoundTag();
        drain.write(tag, false);
        int ticks = tag.getInt("ProcessingTicks");
        float beltPos = tag.contains("HeldItem") ? tag.getCompound("HeldItem").getFloat("Pos") : -1.0F;
        return new DrainState(ticks, beltPos);
    }

    /** Reads {@code ItemDrainBlockEntity}'s protected {@code processingTicks} via public {@code write}. */
    public static int readDrainProcessingTicks(@Nullable ItemDrainBlockEntity drain) {
        return readDrainState(drain).processingTicks();
    }

    /** Reads {@code ItemDrainBlockEntity}'s {@code heldItem.beltPosition} via public {@code write}. */
    public static float readDrainBeltPosition(@Nullable ItemDrainBlockEntity drain) {
        return readDrainState(drain).beltPosition();
    }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    private static SpoutStructure invalidSpout(SpoutStructureStatus status, Component errorMessage) {
        return new SpoutStructure(status, null, null, null, null, errorMessage);
    }

    private static boolean isDepotProcessingBlocked(Level level, BlockPos depotPos) {
        try {
            return BeltProcessingBehaviour.isBlocked(level, depotPos);
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    private static boolean hasWorldBlockSpoutingBehaviour(Level level, BlockPos pos) {
        try {
            return BlockSpoutingBehaviour.get(level, pos) != null;
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }
}
