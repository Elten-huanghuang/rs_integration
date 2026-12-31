package com.huanghuang.rsintegration.mods.thaumcraft;

import dev.tc4port.thaumcraft.api.ThaumcraftTags;
import dev.tc4port.thaumcraft.api.machine.InfusionPedestalApi;
import dev.tc4port.thaumcraft.block.entity.ArcanePedestalBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraftforge.common.capabilities.ForgeCapabilities;
import net.minecraftforge.items.IItemHandler;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Chunk-safe pedestal scanner & item accessor for Thaumcraft 4R's Infusion Altar.
 *
 * <p>Matches {@code InfusionMatrixBlockEntity}'s exact geometry:
 * central pedestal at {@code matrixPos.below(2)}, surrounding {@code #thaumcraft:infusion_pedestals}
 * within {@code dx, dz in [-8..+8]} and {@code dy in [-10..-1]}, excluding the central column
 * {@code (0, *, 0)}. Never force-loads chunks.</p>
 */
public final class TcInfusionPedestalLayout {
    public static final int CENTRAL_Y_OFFSET = -2;
    public static final int HORIZONTAL_RADIUS = 8;
    public static final int MIN_Y_OFFSET = -10;
    public static final int MAX_Y_OFFSET = -1;

    private final BlockPos matrixPos;
    private final BlockPos centralPedestalPos;
    private final boolean hasCentralPedestal;
    private final List<BlockPos> surroundingPedestals;

    TcInfusionPedestalLayout(BlockPos matrixPos,
                             BlockPos centralPedestalPos,
                             boolean hasCentralPedestal,
                             List<BlockPos> surroundingPedestals) {
        this.matrixPos = matrixPos.immutable();
        this.centralPedestalPos = centralPedestalPos.immutable();
        this.hasCentralPedestal = hasCentralPedestal;
        this.surroundingPedestals = List.copyOf(surroundingPedestals);
    }

    /** Pure coordinate check for surrounding pedestal bounds relative to the Runic Matrix. */
    public static boolean isWithinSurroundingBounds(int dx, int dy, int dz) {
        if (dx == 0 && dz == 0) return false;
        return Math.abs(dx) <= HORIZONTAL_RADIUS
                && Math.abs(dz) <= HORIZONTAL_RADIUS
                && dy >= MIN_Y_OFFSET
                && dy <= MAX_Y_OFFSET;
    }

    /** Scans loaded pedestals around {@code matrixPos} without force-loading any chunk. */
    public static TcInfusionPedestalLayout scan(Level level, BlockPos matrixPos) {
        BlockPos centralPos = matrixPos.offset(0, CENTRAL_Y_OFFSET, 0);
        boolean hasCentral = isUsablePedestal(level, centralPos);

        List<BlockPos> surrounding = new ArrayList<>();
        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        int mx = matrixPos.getX();
        int my = matrixPos.getY();
        int mz = matrixPos.getZ();

        for (int dy = MAX_Y_OFFSET; dy >= MIN_Y_OFFSET; dy--) {
            for (int dx = -HORIZONTAL_RADIUS; dx <= HORIZONTAL_RADIUS; dx++) {
                for (int dz = -HORIZONTAL_RADIUS; dz <= HORIZONTAL_RADIUS; dz++) {
                    if (!isWithinSurroundingBounds(dx, dy, dz)) continue;
                    cursor.set(mx + dx, my + dy, mz + dz);
                    if (!level.isLoaded(cursor)) continue;
                    if (isUsablePedestal(level, cursor)) {
                        surrounding.add(cursor.immutable());
                    }
                }
            }
        }
        return new TcInfusionPedestalLayout(matrixPos, centralPos, hasCentral, surrounding);
    }

    public static boolean isUsablePedestal(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        if (!state.is(ThaumcraftTags.INFUSION_PEDESTALS)) return false;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return false;
        if (InfusionPedestalApi.findWriteAccess(level, pos) != null) return true;
        return resolveItemHandler(be) != null || be instanceof Container;
    }

    public BlockPos matrixPos() { return matrixPos; }
    public BlockPos centralPedestalPos() { return centralPedestalPos; }
    public boolean hasCentralPedestal() { return hasCentralPedestal; }
    public List<BlockPos> surroundingPedestals() { return surroundingPedestals; }

    public List<BlockPos> emptySurroundingPedestals(Level level) {
        List<BlockPos> empty = new ArrayList<>();
        for (BlockPos pos : surroundingPedestals) {
            if (!level.isLoaded(pos)) continue;
            if (isUsablePedestal(level, pos) && readStack(level, pos).isEmpty()) {
                empty.add(pos);
            }
        }
        return empty;
    }

    public List<BlockPos> supportOffsets() {
        List<BlockPos> offsets = new ArrayList<>(surroundingPedestals.size() + 1);
        offsets.add(centralPedestalPos.subtract(matrixPos));
        for (BlockPos pos : surroundingPedestals) {
            offsets.add(pos.subtract(matrixPos));
        }
        return List.copyOf(offsets);
    }

    public static ItemStack readStack(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return ItemStack.EMPTY;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return ItemStack.EMPTY;
        if (be instanceof ArcanePedestalBlockEntity pedestal) {
            return pedestal.item().copy();
        }
        IItemHandler handler = resolveItemHandler(be);
        if (handler != null && handler.getSlots() > 0) {
            return handler.getStackInSlot(0).copy();
        }
        if (be instanceof Container container && container.getContainerSize() > 0) {
            return container.getItem(0).copy();
        }
        return ItemStack.EMPTY;
    }

    public static boolean placeSingleItem(Level level, BlockPos pos, ItemStack stack) {
        if (level == null || pos == null || stack == null || stack.isEmpty() || !level.isLoaded(pos)) {
            return false;
        }
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return false;
        ItemStack single = stack.copyWithCount(1);

        InfusionPedestalApi.Access access = InfusionPedestalApi.findWriteAccess(level, pos);
        if (access != null && readStack(level, pos).isEmpty()) {
            if (access.replace(ItemStack.EMPTY, single)) {
                be.setChanged();
                return true;
            }
        }

        IItemHandler handler = resolveItemHandler(be);
        if (handler != null && handler.getSlots() > 0 && handler.getStackInSlot(0).isEmpty()) {
            ItemStack remainder = handler.insertItem(0, single, false);
            if (remainder.isEmpty()) {
                be.setChanged();
                return true;
            }
            return false;
        }

        if (be instanceof Container container && container.getContainerSize() > 0
                && container.getItem(0).isEmpty()) {
            container.setItem(0, single);
            be.setChanged();
            return true;
        }
        return false;
    }

    public static ItemStack extractItem(Level level, BlockPos pos) {
        if (level == null || pos == null || !level.isLoaded(pos)) return ItemStack.EMPTY;
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null || be.isRemoved()) return ItemStack.EMPTY;

        ItemStack existing = readStack(level, pos);
        if (existing.isEmpty()) return ItemStack.EMPTY;

        InfusionPedestalApi.Access access = InfusionPedestalApi.findWriteAccess(level, pos);
        if (access != null && access.replace(existing.copy(), ItemStack.EMPTY)) {
            be.setChanged();
            return existing.copy();
        }

        IItemHandler handler = resolveItemHandler(be);
        if (handler != null && handler.getSlots() > 0) {
            ItemStack taken = handler.extractItem(0, existing.getCount(), false);
            if (!taken.isEmpty()) {
                be.setChanged();
                return taken;
            }
        }

        if (be instanceof Container container && container.getContainerSize() > 0) {
            ItemStack taken = container.removeItem(0, existing.getCount());
            if (!taken.isEmpty()) {
                be.setChanged();
                return taken;
            }
        }
        return ItemStack.EMPTY;
    }

    @Nullable
    public static IItemHandler resolveItemHandler(@Nullable BlockEntity be) {
        if (be == null || be.isRemoved()) return null;
        IItemHandler direct = be.getCapability(ForgeCapabilities.ITEM_HANDLER, null).resolve().orElse(null);
        if (direct != null) return direct;
        return be.getCapability(ForgeCapabilities.ITEM_HANDLER, net.minecraft.core.Direction.UP).resolve().orElse(null);
    }
}
