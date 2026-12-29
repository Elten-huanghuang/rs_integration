package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.DiskDriveNetworkNode;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDiskContainerContext;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDiskListener;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** 每次挂载创建两个独立 listener/context 的适配器，数量列与模板互不影响。 */
public final class UnifiedBoundDisk<T> implements IStorageDisk<T> {
    private final UnifiedMountCoordinator.Lease lease;
    private final UnifiedDiskCore core;
    private final FrozenKey.Kind kind;
    private IStorageDiskListener listener;
    private IStorageDiskContainerContext context;

    public UnifiedBoundDisk(UnifiedMountCoordinator.Lease lease, UnifiedDiskCore core, FrozenKey.Kind kind) {
        this.lease = lease; this.core = core; this.kind = kind;
    }

    public ResourceTable table() { return core.table(kind); }
    public boolean ready() { core.checkThread(); return lease.valid(); }

    /** 原生委托专用：同时证明原物理槽、唯一租约、wrapper、世界账本和当前网络。 */
    public boolean verifiedPatternMount(INetwork network, IStorage<?> wrapper, FrozenKey.Kind expectedKind) {
        core.checkThread();
        if (kind != expectedKind || network == null || network.getLevel() == null || !network.canRun()
                || !(lease.node instanceof DiskDriveNetworkNode drive) || drive.getClass() != DiskDriveNetworkNode.class
                || drive.getNetwork() != network || !drive.isActive()
                || !(drive.getLevel() instanceof ServerLevel level)
                || level.getServer() != network.getLevel().getServer()
                || !(lease.root.manager() instanceof UnifiedDiskManager manager)
                || UnifiedDiskManager.existing(level.getServer()) != manager
                || !manager.mounts().isCurrent(lease) || !lease.valid()
                || !core.worldId.equals(manager.worldId()) || !core.worldId.equals(lease.root.worldId())
                || !core.diskId.equals(lease.root.id()) || !manager.ownsPatternCore(core)) return false;
        IStorageDisk<?>[] disks = kind == FrozenKey.Kind.ITEM ? drive.getItemDisks() : drive.getFluidDisks();
        return lease.slot >= 0 && lease.slot < disks.length && disks[lease.slot] == wrapper;
    }

    public UUID patternWorldId() { return core.worldId; }
    public UUID patternDiskId() { return core.diskId; }

    /** 实际有限账本的原始精确余额；不走普通库存的空标签兼容查找，也不饱和为 int。 */
    public long patternAmount(Object resource) {
        core.checkThread();
        if (kind == FrozenKey.Kind.ITEM && resource instanceof ItemStack item && !item.isEmpty()
                && item.areCapsCompatible((CapabilityDispatcher) null)
                && (item.getTag() == null || !item.getTag().isEmpty())) {
            return table().amount(FrozenKey.ephemeralQueryItem(item));
        }
        if (kind == FrozenKey.Kind.FLUID && resource instanceof FluidStack fluid && !fluid.isEmpty()
                && (fluid.getTag() == null || !fluid.getTag().isEmpty())) {
            return table().amount(FrozenKey.ephemeralQueryFluid(fluid));
        }
        throw new IllegalArgumentException("归墟原生委托资源身份无法保真");
    }
    /** 仅核验旧存档原始空标签条目的只读存在性，不经过普通兼容匹配。 */
    public long patternRawEmptyTagAmount(ItemStack source) {
        core.checkThread();
        if (kind != FrozenKey.Kind.ITEM || source.isEmpty() || source.getTag() == null || !source.getTag().isEmpty()
                || !source.areCapsCompatible((CapabilityDispatcher) null)) {
            throw new IllegalArgumentException("非原始空标签查询");
        }
        return table().amount(FrozenKey.ephemeralQueryItem(source));
    }

    private int exactSlot(T source) { return kind == FrozenKey.Kind.ITEM ? table().exactSlot((ItemStack) source) : table().exactSlot((FluidStack) source); }
    private Object type(T stack) { return kind == FrozenKey.Kind.ITEM ? ((ItemStack) stack).getItem() : ((FluidStack) stack).getFluid(); }
    private int amount(T stack) { return kind == FrozenKey.Kind.ITEM ? ((ItemStack) stack).getCount() : ((FluidStack) stack).getAmount(); }
    @SuppressWarnings("unchecked") private T stack(FrozenKey key, int amount) { return (T) (kind == FrozenKey.Kind.ITEM ? key.itemStack(amount) : key.fluidStack(amount)); }
    @SuppressWarnings("unchecked") private T empty() { return (T) (kind == FrozenKey.Kind.ITEM ? ItemStack.EMPTY : FluidStack.EMPTY); }
    private T copy(T source, int amount) {
        if (amount <= 0) return empty();
        if (kind == FrozenKey.Kind.ITEM) return cast(((ItemStack) source).copyWithCount(amount));
        FluidStack copy = ((FluidStack) source).copy(); copy.setAmount(amount); return cast(copy);
    }
    @SuppressWarnings("unchecked") private T cast(Object value) { return (T) value; }

    @Override public Collection<T> getStacks() {
        if (!ready()) return List.of();
        List<T> result = new ArrayList<>(table().size());
        table().forEach((key, amount) -> result.add(
                stack(key, SaturatingLongMath.clampToInt(amount))));
        return result;
    }

    @Override public T insert(T source, int size, Action action) {
        if (size <= 0) return empty();
        if (!ready() || getAccessType() == AccessType.EXTRACT || amount(source) <= 0
                || kind == FrozenKey.Kind.ITEM && ((ItemStack) source).getItem() instanceof UnifiedDiskItem) return copy(source, size);
        if (kind == FrozenKey.Kind.ITEM) source = cast(ItemStackUtils.normalizeEmptyTag((ItemStack) source));
        long accepted;
        try { accepted = kind == FrozenKey.Kind.ITEM
                ? core.insertItem((ItemStack) source, size, action == Action.PERFORM)
                : core.insertFluid((FluidStack) source, size, action == Action.PERFORM); }
        catch (IllegalArgumentException e) { return copy(source, size); }
        if (accepted > 0 && action == Action.PERFORM && listener != null) listener.onChanged();
        return copy(source, Math.toIntExact(size - accepted));
    }

    @Override public T extract(T source, int size, int flags, Action action) {
        if (size <= 0 || !ready() || getAccessType() == AccessType.INSERT || amount(source) <= 0) return empty();
        int slot;
        if ((flags & IComparer.COMPARE_NBT) != 0) {
            try { slot = exactSlot(source); }
            catch (IllegalArgumentException e) { return empty(); }
        } else slot = table().first(type(source));
        if ((flags & IComparer.COMPARE_QUANTITY) != 0) {
            if ((flags & IComparer.COMPARE_NBT) != 0) {
                if (slot >= 0 && table().amount(slot) != amount(source)) slot = -1;
            } else {
                while (slot >= 0 && table().amount(slot) != amount(source)) slot = table().next(slot);
            }
        }
        if (slot < 0) return empty();
        FrozenKey key = table().key(slot);
        int taken = Math.toIntExact(core.extract(
                kind, slot, size, action == Action.PERFORM));
        if (taken > 0 && action == Action.PERFORM && listener != null) listener.onChanged();
        return stack(key, taken);
    }

    @Override public int getStored() { return ready() ? table().total() : 0; }
    @Override public int getCapacity() { return -1; }
    @Override public UUID getOwner() { return core.owner; }
    @Override public int getPriority() { return 0; }
    @Override public AccessType getAccessType() { return context == null ? AccessType.INSERT_EXTRACT : context.getAccessType(); }
    @Override public int getCacheDelta(int storedPreInsertion, int size, T remainder) {
        return !ready() || getAccessType() == AccessType.INSERT ? 0 : size - (remainder == null ? 0 : amount(remainder));
    }
    @Override public void setSettings(IStorageDiskListener listener, IStorageDiskContainerContext context) { this.listener = listener; this.context = context; }
    @Override public ResourceLocation getFactoryId() { return UnifiedDiskRoot.FACTORY_ID; }
    @Override public CompoundTag writeToNbt() { return lease.root.writeToNbt(); }
}
