package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable;
import com.huanghuang.rsintegration.storage.disk.rs.DiskManipulatorTransferSession.Step;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskmanipulator.DiskManipulatorNetworkNode;
import com.refinedmods.refinedstorage.inventory.fluid.FluidInventory;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.IItemHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** 磁盘操纵器受时间预算约束的分片批处理协作者。 */
public final class DiskManipulatorBatchController {
    private DiskManipulatorTransferSession<ItemStack> itemInsert;
    private DiskManipulatorTransferSession<ItemStack> itemExtract;
    private DiskManipulatorTransferSession<FluidStack> fluidInsert;
    private DiskManipulatorTransferSession<FluidStack> fluidExtract;

    public void clearSessions() {
        itemInsert = null;
        itemExtract = null;
        fluidInsert = null;
        fluidExtract = null;
    }

    public void clearItemInsert() {
        itemInsert = null;
    }

    public void clearItemExtract() {
        itemExtract = null;
    }

    public void clearFluidInsert() {
        fluidInsert = null;
    }

    public void clearFluidExtract() {
        fluidExtract = null;
    }

    public void batchInsertItems(DiskManipulatorNetworkNode node, IStorageDisk<ItemStack> disk) {
        MinecraftServer server = node.getLevel().getServer();
        INetwork network = node.getNetwork();
        if (server == null || network == null) return;
        DiskManipulatorTransferSession<ItemStack> session = itemInsert;
        if (session == null || session.disk != disk) {
            session = new DiskManipulatorTransferSession<>(disk, -1);
            itemInsert = session;
        }
        DiskManipulatorTransferSession<ItemStack> active = session;
        runBudgetLoop(server, active, () -> insertItemStep(node, disk, active, network), false, -1, null, null);
    }

    public void batchExtractItems(DiskManipulatorNetworkNode node, IStorageDisk<ItemStack> disk,
                                  int slot, IntConsumer moveDriveToOutput) {
        MinecraftServer server = node.getLevel().getServer();
        INetwork network = node.getNetwork();
        if (server == null || network == null) return;
        DiskManipulatorTransferSession<ItemStack> session = itemExtract;
        if (session == null || session.disk != disk || session.slot != slot) {
            session = new DiskManipulatorTransferSession<>(disk, slot);
            itemExtract = session;
        }
        DiskManipulatorTransferSession<ItemStack> active = session;
        runBudgetLoop(server, active, () -> extractItemStep(node, disk, active, network),
                true, slot, moveDriveToOutput, this::clearItemExtract);
    }

    public void batchInsertFluids(DiskManipulatorNetworkNode node, IStorageDisk<FluidStack> disk,
                                  int slot, IntConsumer moveDriveToOutput) {
        MinecraftServer server = node.getLevel().getServer();
        INetwork network = node.getNetwork();
        if (server == null || network == null) return;
        DiskManipulatorTransferSession<FluidStack> session = fluidInsert;
        if (session == null || session.disk != disk || session.slot != slot) {
            session = new DiskManipulatorTransferSession<>(disk, slot);
            fluidInsert = session;
        }
        DiskManipulatorTransferSession<FluidStack> active = session;
        runBudgetLoop(server, active, () -> insertFluidStep(node, disk, active, network),
                true, slot, moveDriveToOutput, this::clearFluidInsert);
    }

    public void batchExtractFluids(DiskManipulatorNetworkNode node, IStorageDisk<FluidStack> disk,
                                   int slot, IntConsumer moveDriveToOutput) {
        MinecraftServer server = node.getLevel().getServer();
        INetwork network = node.getNetwork();
        if (server == null || network == null) return;
        DiskManipulatorTransferSession<FluidStack> session = fluidExtract;
        if (session == null || session.disk != disk || session.slot != slot) {
            session = new DiskManipulatorTransferSession<>(disk, slot);
            fluidExtract = session;
        }
        DiskManipulatorTransferSession<FluidStack> active = session;
        runBudgetLoop(server, active, () -> extractFluidStep(node, disk, active, network),
                true, slot, moveDriveToOutput, this::clearFluidExtract);
    }

    private static void runBudgetLoop(MinecraftServer server, DiskManipulatorTransferSession<?> session,
                                      Supplier<Step> stepAction, boolean finishDriveOnStop, int slot,
                                      IntConsumer moveDriveToOutput, Runnable clearSession) {
        long now = server.getTickCount();
        if (now < session.cooldownUntil) return;
        boolean progressed = false;
        int executed = 0;
        int maxOps = RSStorageConfig.diskManipulatorMaxOperationsPerTick();
        for (int op = 0; op < maxOps && DiskManipulatorBudget.hasTime(server); op++) {
            Step step = stepAction.get();
            executed++;
            if (step == Step.STOP) {
                if (finishDriveOnStop) {
                    moveDriveToOutput.accept(slot);
                    clearSession.run();
                    return;
                }
                break;
            }
            if (step == Step.PROGRESS) progressed = true;
        }
        if (executed > 0) {
            session.cooldownUntil = progressed ? 0L
                    : now + RSStorageConfig.diskManipulatorNoProgressCooldownTicks();
        }
    }

    private Step insertItemStep(DiskManipulatorNetworkNode node, IStorageDisk<ItemStack> disk,
                                DiskManipulatorTransferSession<ItemStack> session, INetwork network) {
        int compare = node.getCompare();
        MinecraftServer server = node.getLevel().getServer();
        UUID owner = node.getOwner() != null ? node.getOwner() : disk.getOwner();
        int maxItems = RSStorageConfig.diskManipulatorMaxItemsPerOperation();
        if (disk instanceof UnifiedBoundDisk<?> unified) {
            if (!unified.ready()) return Step.STOP;
            ResourceTable table = unified.table();
            int size = table.size();
            if (size == 0) return Step.STOP;
            if (session.livePosition >= size) {
                if (session.passProgress) {
                    session.livePosition = 0;
                    session.passProgress = false;
                    return Step.SKIP;
                }
                session.livePosition = 0;
                return Step.STOP;
            }
            int position = session.livePosition;
            int slot = table.liveSlot(position);
            FrozenKey key = table.key(slot);
            long amount = table.amount(slot);
            if (key == null || amount <= 0) {
                session.livePosition++;
                return Step.SKIP;
            }
            int request = Math.min(SaturatingLongMath.clampToInt(amount), maxItems);
            int moved = DiskManipulatorMove.item(server, owner, disk, network, key.itemStack(request), request, compare, false);
            if (table.exactSlot(key) < 0) {
                // 删除会把末尾槽位顶到当前位置，下一轮应继续检查同一位置。
            } else if (moved <= 0) {
                session.livePosition++;
            }
            return moved > 0 ? Step.PROGRESS : Step.SKIP;
        }
        if (session.sources == null) session.sources = new ArrayList<>(disk.getStacks());
        if (session.cursor >= session.sources.size()) {
            session.sources = null;
            session.cursor = 0;
            return Step.STOP;
        }
        ItemStack source = session.sources.get(session.cursor);
        if (source.isEmpty()) {
            session.cursor++;
            return Step.SKIP;
        }
        int request = Math.min(source.getCount(), maxItems);
        int moved = DiskManipulatorMove.item(server, owner, disk, network, source, request, compare, false);
        if (source.isEmpty() || moved <= 0) session.cursor++;
        return moved > 0 ? Step.PROGRESS : Step.SKIP;
    }

    private Step extractItemStep(DiskManipulatorNetworkNode node, IStorageDisk<ItemStack> disk,
                                 DiskManipulatorTransferSession<ItemStack> session, INetwork network) {
        int compare = node.getCompare();
        MinecraftServer server = node.getLevel().getServer();
        UUID owner = node.getOwner() != null ? node.getOwner() : disk.getOwner();
        if (session.sources == null) {
            session.sources = itemSources(node, network);
            session.cursor = 0;
            if (session.sources.isEmpty()) return Step.STOP;
        }
        if (session.cursor >= session.sources.size()) {
            boolean progressed = session.passProgress;
            session.sources = null;
            session.cursor = 0;
            session.passProgress = false;
            return progressed ? Step.SKIP : Step.STOP;
        }
        ItemStack source = session.sources.get(session.cursor++);
        if (source.isEmpty()) return Step.SKIP;
        int request = RSStorageConfig.diskManipulatorMaxItemsPerOperation();
        int capacity = disk.getCapacity();
        if (capacity >= 0) {
            int free = capacity - disk.getStored();
            if (free <= 0) return Step.STOP;
            request = Math.min(request, free);
        }
        int moved = DiskManipulatorMove.item(server, owner, disk, network, source, request, compare, true);
        if (moved > 0) session.passProgress = true;
        return moved > 0 ? Step.PROGRESS : Step.SKIP;
    }

    private static List<ItemStack> itemSources(DiskManipulatorNetworkNode node, INetwork network) {
        IItemHandler filters = node.getItemFilters();
        List<ItemStack> filtered = new ArrayList<>();
        for (int slot = 0; slot < filters.getSlots(); slot++) {
            ItemStack stack = filters.getStackInSlot(slot);
            if (!stack.isEmpty()) filtered.add(stack.copy());
        }
        if (!filtered.isEmpty()) return filtered;
        List<ItemStack> result = new ArrayList<>();
        for (StackListEntry<ItemStack> entry : network.getItemStorageCache().getList().getStacks()) {
            ItemStack stack = entry.getStack();
            if (!stack.isEmpty()) result.add(stack);
        }
        return result;
    }

    private Step insertFluidStep(DiskManipulatorNetworkNode node, IStorageDisk<FluidStack> disk,
                                 DiskManipulatorTransferSession<FluidStack> session, INetwork network) {
        int compare = node.getCompare();
        MinecraftServer server = node.getLevel().getServer();
        UUID owner = node.getOwner() != null ? node.getOwner() : disk.getOwner();
        int maxItems = RSStorageConfig.diskManipulatorMaxItemsPerOperation();
        if (disk instanceof UnifiedBoundDisk<?> unified) {
            if (!unified.ready()) return Step.STOP;
            ResourceTable table = unified.table();
            int size = table.size();
            if (size == 0) return Step.STOP;
            if (session.livePosition >= size) {
                session.livePosition = 0;
                return Step.STOP;
            }
            int position = session.livePosition;
            int slot = table.liveSlot(position);
            FrozenKey key = table.key(slot);
            long amount = table.amount(slot);
            if (key == null || amount <= 0) {
                session.livePosition++;
                return Step.SKIP;
            }
            int request = Math.min(SaturatingLongMath.clampToInt(amount), maxItems);
            int moved = DiskManipulatorMove.fluid(server, owner, disk, network, key.fluidStack(request), request, compare, false);
            if (moved > 0) session.passProgress = true;
            if (table.exactSlot(key) < 0) {
                // 删除会把末尾槽位顶到当前位置。
            } else if (moved <= 0) {
                session.livePosition++;
            }
            return moved > 0 ? Step.PROGRESS : Step.SKIP;
        }
        if (session.sources == null) session.sources = new ArrayList<>(disk.getStacks());
        if (session.cursor >= session.sources.size()) {
            if (session.passProgress) {
                session.passProgress = false;
                session.sources = null;
                session.cursor = 0;
                return Step.SKIP;
            }
            session.sources = null;
            session.cursor = 0;
            return Step.STOP;
        }
        FluidStack source = session.sources.get(session.cursor);
        if (source.isEmpty()) {
            session.cursor++;
            return Step.SKIP;
        }
        int request = Math.min(source.getAmount(), maxItems);
        int moved = DiskManipulatorMove.fluid(server, owner, disk, network, source, request, compare, false);
        if (moved > 0) session.passProgress = true;
        if (source.isEmpty() || moved <= 0) session.cursor++;
        return moved > 0 ? Step.PROGRESS : Step.SKIP;
    }

    private Step extractFluidStep(DiskManipulatorNetworkNode node, IStorageDisk<FluidStack> disk,
                                  DiskManipulatorTransferSession<FluidStack> session, INetwork network) {
        int compare = node.getCompare();
        MinecraftServer server = node.getLevel().getServer();
        UUID owner = node.getOwner() != null ? node.getOwner() : disk.getOwner();
        if (session.sources == null) {
            session.sources = fluidSources(node, network);
            session.cursor = 0;
            if (session.sources.isEmpty()) return Step.STOP;
        }
        if (session.cursor >= session.sources.size()) {
            boolean progressed = session.passProgress;
            session.sources = null;
            session.cursor = 0;
            session.passProgress = false;
            return progressed ? Step.SKIP : Step.STOP;
        }
        FluidStack source = session.sources.get(session.cursor++);
        if (source.isEmpty()) return Step.SKIP;
        int request = RSStorageConfig.diskManipulatorMaxItemsPerOperation();
        int capacity = disk.getCapacity();
        if (capacity >= 0) {
            int free = capacity - disk.getStored();
            if (free <= 0) return Step.STOP;
            request = Math.min(request, free);
        }
        int moved = DiskManipulatorMove.fluid(server, owner, disk, network, source, request, compare, true);
        if (moved > 0) session.passProgress = true;
        return moved > 0 ? Step.PROGRESS : Step.SKIP;
    }

    private static List<FluidStack> fluidSources(DiskManipulatorNetworkNode node, INetwork network) {
        FluidInventory filters = node.getFluidFilters();
        List<FluidStack> filtered = new ArrayList<>();
        for (int slot = 0; slot < filters.getSlots(); slot++) {
            FluidStack stack = filters.getFluid(slot);
            if (!stack.isEmpty()) filtered.add(stack.copy());
        }
        if (!filtered.isEmpty()) return filtered;
        List<FluidStack> result = new ArrayList<>();
        for (StackListEntry<FluidStack> entry : network.getFluidStorageCache().getList().getStacks()) {
            FluidStack stack = entry.getStack();
            if (!stack.isEmpty()) result.add(stack);
        }
        return result;
    }
}
