package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.TaskOutputReception;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskAmountResolver;
import com.huanghuang.rsintegration.storage.disk.rs.IndexedStackList;
import com.huanghuang.rsintegration.storage.disk.rs.InfiniteDisk;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidSupport;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fluids.FluidStack;
import java.util.Set;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Production RS driver. All native RS types stop at this class. */
final class NativeRefinedStorageDriver implements RefinedStorageDriver {
    private final INetwork network;

    NativeRefinedStorageDriver(INetwork network) {
        this.network = Objects.requireNonNull(network, "network");
    }

    @Override
    public void bindOutputReception(TaskOutputReception.Session reception) {
        reception.bindNetwork(network, this::isAvailable);
    }

    @Override
    public boolean isAvailable() {
        try {
            // The handle was already authenticated by NetworkItem/container
            // resolution (or by resolveNetworkStrict for an explicit storage
            // reference). Do not require a second coordinate lookup to return
            // the identical INetwork instance: creative controllers and some
            // wireless terminal paths legitimately expose a handle whose
            // position is transient or whose wrapper is recreated by RS.
            if (!network.canRun() || network.getLevel() == null
                    || network.getItemStorageCache() == null
                    || network.getItemStorageCache().getList() == null) {
                RSIntegrationMod.LOGGER.debug(
                        "[RSI-Storage] RS session unavailable: running={} level={} cache={} list={}",
                        network.canRun(), network.getLevel() != null,
                        network.getItemStorageCache() != null,
                        network.getItemStorageCache() != null
                                && network.getItemStorageCache().getList() != null);
                return false;
            }
            return true;
        } catch (RuntimeException | LinkageError e) {
            RSIntegrationMod.LOGGER.debug("[RSI-Storage] RS session availability probe failed", e);
            return false;
        }
    }

    @Override
    public List<FluidStack> snapshotFluids() {
        requireAvailable();
        var cache = network.getFluidStorageCache();
        List<FluidStack> fluids = new ArrayList<>();
        if (cache != null && cache.getList() != null) {
            for (var entry : cache.getList().getStacks()) {
                FluidStack stack = entry.getStack();
                if (stack == null || stack.isEmpty()) continue;
                fluids.add(stack.copy());
            }
        }
        appendMissingDiskFluids(fluids,
                UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.FLUID));
        return List.copyOf(fluids);
    }

    static void appendMissingDiskFluids(List<FluidStack> fluids, Map<FrozenKey, Long> diskAmounts) {
        Set<FrozenKey> nativeKeys = new HashSet<>();
        for (FluidStack stack : fluids) {
            if (stack == null || stack.isEmpty()) continue;
            try {
                nativeKeys.add(FrozenKey.queryFluid(stack));
            } catch (RuntimeException ignored) {
                // 单个无法冻结的缓存项仍交给后续快照转换处理。
            }
        }
        diskAmounts.forEach((key, amount) -> {
            if (amount == null || amount <= 0L || key.kind() != FrozenKey.Kind.FLUID
                    || nativeKeys.contains(key)) return;
            // 这里只补齐身份，实际数量通过精确 long 库存读取，不能塞入 FluidStack。
            FluidStack stack = key.fluidStack(1);
            if (!stack.isEmpty()) fluids.add(stack);
        });
    }

    private void requireAvailable() {
        if (!isAvailable()) throw new RefinedStorageUnavailableException();
    }

    @Override
    public RefinedStorageSnapshotRead snapshotItems() {
        return snapshotItems(null);
    }

    @Override
    public RefinedStorageSnapshotRead snapshotItems(Set<Item> itemTypes) {
        requireAvailable();
        var cache = network.getItemStorageCache();
        if (cache == null || cache.getList() == null) return RefinedStorageSnapshotRead.unavailable();
        List<ItemStack> items = new ArrayList<>();
        var list = cache.getList();
        // RS's single-item bucket contains every NBT variant in native order.
        // Preserve full traversal for multi-type queries and unknown implementations:
        // concatenating multiple buckets would change which variant ANY selects first.
        var candidates = itemTypes != null && itemTypes.size() == 1
                && list.getClass() == com.refinedmods.refinedstorage.apiimpl.util.ItemStackList.class
                ? list.getStacks(new ItemStack(itemTypes.iterator().next()))
                : list.getStacks();
        for (var entry : candidates) {
            ItemStack stack = entry.getStack();
            if (!stack.isEmpty() && stack.getCount() > 0
                    && (itemTypes == null || itemTypes.contains(stack.getItem()))) items.add(stack);
        }
        appendMissingDiskItems(items,
                UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.ITEM), itemTypes);
        items.addAll(InkFluidSupport.snapshot(network, itemTypes));
        // The response takes defensive copies before these native references leave the driver.
        return RefinedStorageSnapshotRead.available(items);
    }

    static void appendMissingDiskItems(List<ItemStack> items,
                                       Map<FrozenKey, Long> diskAmounts,
                                       Set<Item> itemTypes) {
        Set<FrozenKey> nativeKeys = new HashSet<>();
        for (ItemStack stack : items) {
            if (stack.isEmpty()) continue;
            try {
                nativeKeys.add(FrozenKey.queryItem(stack));
            } catch (RuntimeException ignored) {
                // 单个无法冻结的缓存项仍交给后续原生 mapper 处理。
            }
        }
        diskAmounts.forEach((key, amount) -> {
            if (amount == null || amount <= 0L || nativeKeys.contains(key)
                    || !(key.type() instanceof Item item) || item == Items.AIR) {
                return;
            }
            if (itemTypes != null && !itemTypes.contains(item)) return;
            ItemStack stack = key.itemStack(1);
            if (!stack.isEmpty()) items.add(stack);
        });
    }

    @Override
    public long exactStoredAmount(ItemStack stack, long nativeAmount) {
        // 共振下单通过流体凭据查询可提取量，实际取料仍走网络和任务账本。
        if (FluidTokenItem.isToken(stack)) {
            return availableFluidAmount(FluidTokenItem.fluid(stack), nativeAmount);
        }
        if (nativeAmount == Integer.MAX_VALUE && InfiniteDisk.supplies(network, stack)) return Long.MAX_VALUE;
        return UnifiedDiskAmountResolver.itemAmount(network, stack, nativeAmount);
    }

    @Override
    public List<FluidStack> infiniteFluids() {
        return InfiniteDisk.onlineFluids(network);
    }

    private long availableFluidAmount(FluidStack stack, long nativeAmount) {
        return InfiniteDisk.supplies(network, stack) ? Long.MAX_VALUE : exactStoredFluidAmount(stack, nativeAmount);
    }

    @Override
    public long exactStoredFluidAmount(FluidStack stack, long nativeAmount) {
        IStorageCache<FluidStack> cache = network.getFluidStorageCache();
        if (cache != null && cache.getList() instanceof IndexedStackList<FluidStack> indexed) {
            nativeAmount = indexed.finiteCount(stack);
        }
        return UnifiedDiskAmountResolver.fluidAmount(network, stack, nativeAmount);
    }

    @Override
    public Optional<StorageItemSubscription> subscribeItemChanges(StorageItemChangeListener listener) {
        Objects.requireNonNull(listener, "listener");
        requireAvailable();
        IStorageCache<ItemStack> cache = network.getItemStorageCache();
        if (cache == null) return Optional.empty();
        IStorageCacheListener<ItemStack> nativeListener = new IStorageCacheListener<>() {
            @Override public void onAttached() {}

            @Override
            public void onInvalidated() {
                listener.onInvalidated();
            }

            private void publish(StackListResult<ItemStack> result) {
                if (result == null || result.getStack() == null || result.getStack().isEmpty()) return;
                ItemStack changed = result.getStack();
                long absolute = 0L;
                try {
                    var list = cache.getList();
                    if (list != null) {
                        ItemStack cached = result.getId() == null ? null : list.get(result.getId());
                        if (cached == null || cached.isEmpty()) {
                            var entry = list.getEntry(changed, IComparer.COMPARE_NBT);
                            cached = entry == null ? null : entry.getStack();
                        }
                        if (cached != null && !cached.isEmpty()) {
                            absolute = exactStoredAmount(cached,
                                    SaturatingLongMath.clampToInt(cached.getCount()));
                        }
                    }
                    listener.onChanged(changed.copyWithCount(1), absolute);
                } catch (RuntimeException | LinkageError failure) {
                    listener.onInvalidated();
                }
            }

            @Override public void onChanged(StackListResult<ItemStack> result) { publish(result); }
            @Override public void onChangedBulk(List<StackListResult<ItemStack>> results) {
                if (results != null) results.forEach(this::publish);
            }
        };
        cache.addListener(nativeListener);
        // 流体数量和缓存重建是两种事件，持续泵送不应反复解绑并扫描全部库存。
        IStorageCache<FluidStack> fluidCache = network.getFluidStorageCache();
        IStorageCacheListener<FluidStack> fluidListener = new IStorageCacheListener<>() {
            @Override public void onAttached() {}
            @Override public void onInvalidated() { listener.onInvalidated(); }
            @Override public void onChanged(StackListResult<FluidStack> result) {
                if (result == null || result.getStack() == null || result.getStack().isEmpty()) return;
                FluidStack changed = result.getStack().copy();
                changed.setAmount(1);
                try {
                    var list = fluidCache.getList();
                    var entry = list == null ? null : list.getEntry(changed, IComparer.COMPARE_NBT);
                    FluidStack cached = entry == null ? null : entry.getStack();
                    long amount = availableFluidAmount(changed, cached == null ? 0L : cached.getAmount());
                    listener.onFluidChanged(changed, Math.max(0L, amount));
                } catch (RuntimeException | LinkageError failure) {
                    listener.onInvalidated();
                }
            }
            @Override public void onChangedBulk(List<StackListResult<FluidStack>> results) {
                if (results != null) results.forEach(this::onChanged);
            }
        };
        try {
            if (fluidCache != null) fluidCache.addListener(fluidListener);
        } catch (RuntimeException | LinkageError failure) {
            cache.removeListener(nativeListener);
            throw failure;
        }
        return Optional.of(new StorageItemSubscription() {
            private boolean closed;

            @Override
            public boolean isValid() {
                if (closed) return false;
                try {
                    return network.canRun() && network.getItemStorageCache() == cache
                            && cache.getList() != null && network.getFluidStorageCache() == fluidCache;
                } catch (RuntimeException | LinkageError ignored) {
                    return false;
                }
            }

            @Override
            public void close() {
                if (closed) return;
                closed = true;
                try {
                    cache.removeListener(nativeListener);
                } catch (RuntimeException | LinkageError ignored) {
                    // The cache may already have been invalidated and detached.
                }
                try {
                    if (fluidCache != null) fluidCache.removeListener(fluidListener);
                } catch (RuntimeException | LinkageError ignored) {
                    // 流体缓存可能已经失效并解绑。
                }
            }
        });
    }

    @Override
    public boolean hasPermission(ServerPlayer player, StoragePermission permission) {
        requireAvailable();
        var security = network.getSecurityManager();
        if (security == null) return true;
        if (permission == StoragePermission.VIEW) {
            return RefinedStoragePermissionRules.canView(
                    () -> security.hasPermission(Permission.INSERT, player),
                    () -> security.hasPermission(Permission.EXTRACT, player),
                    () -> security.hasPermission(Permission.AUTOCRAFTING, player));
        }
        Permission nativePermission = permission == StoragePermission.INSERT
                ? Permission.INSERT : Permission.EXTRACT;
        return security.hasPermission(nativePermission, player);
    }

    @Override
    public ItemStack extract(ItemStack template, int amount, boolean simulate) {
        requireAvailable();
        if (FluidTokenItem.isToken(template)) return InkFluidSupport.extract(network, template, amount, simulate);
        return network.extractItem(template, amount, simulate ? Action.SIMULATE : Action.PERFORM);
    }

    @Override
    public ItemStack insert(ItemStack stack, boolean simulate) {
        requireAvailable();
        if (FluidTokenItem.isToken(stack)) return InkFluidSupport.insert(network, stack, simulate);
        return network.insertItem(stack, stack.getCount(), simulate ? Action.SIMULATE : Action.PERFORM);
    }

    @Override
    public ItemStack insertInternal(ItemStack stack, boolean simulate) {
        if (FluidTokenItem.isToken(stack)) return InkFluidSupport.insert(network, stack, simulate);
        return network.insertItem(stack, stack.getCount(), simulate ? Action.SIMULATE : Action.PERFORM);
    }

    @Override
    public FluidStack extractFluid(
            FluidStack template,
            int amount,
            boolean simulate
    ) {
        requireAvailable();
        return network.extractFluid(
                template,
                amount,
                simulate ? Action.SIMULATE : Action.PERFORM
        );
    }

    @Override
    public FluidStack insertFluid(FluidStack stack, boolean simulate) {
        requireAvailable();
        return network.insertFluid(
                stack,
                stack.getAmount(),
                simulate ? Action.SIMULATE : Action.PERFORM
        );
    }

    @Override
    public void recordFluidInsertion(
            ServerPlayer player,
            FluidStack accepted
    ) {
        requireAvailable();
        var tracker = network.getFluidStorageTracker();
        if (tracker != null) tracker.changed(player, accepted);
    }

    @Override
    public void recordInsertion(ServerPlayer player, ItemStack accepted) {
        requireAvailable();
        if (FluidTokenItem.isToken(accepted)) {
            var tracker = network.getFluidStorageTracker();
            if (tracker != null) tracker.changed(player, FluidTokenItem.fluid(accepted));
            return;
        }
        var tracker = network.getItemStorageTracker();
        if (tracker != null) tracker.changed(player, accepted);
    }
}
