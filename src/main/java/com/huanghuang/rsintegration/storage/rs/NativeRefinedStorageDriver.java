package com.huanghuang.rsintegration.storage.rs;

import java.util.UUID;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageOutputReception;
import com.huanghuang.rsintegration.crafting.quantity.SaturatingLongMath;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskAmountResolver;
import com.huanghuang.rsintegration.storage.disk.rs.IndexedStackList;
import com.huanghuang.rsintegration.storage.disk.rs.InfiniteDisk;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationMode;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StorageDiagnosticCode;
import com.huanghuang.rsintegration.storage.StorageIdentityChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraftforge.common.capabilities.CapabilityDispatcher;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fluids.FluidStack;
import java.util.Set;
import net.minecraft.world.item.Item;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.annotation.Nullable;
import java.util.Optional;

/** Production RS driver. All native RS types stop at this class. */
public final class NativeRefinedStorageDriver implements RefinedStorageDriver {
    private final INetwork network;

    NativeRefinedStorageDriver(INetwork network) {
        this.network = Objects.requireNonNull(network, "network");
    }

    @Override
    public void bindOutputReception(StorageOutputReception reception) {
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
                RsiCore.LOGGER.debug(
                        "[RSI-Storage] RS session unavailable: running={} level={} cache={} list={}",
                        network.canRun(), network.getLevel() != null,
                        network.getItemStorageCache() != null,
                        network.getItemStorageCache() != null
                                && network.getItemStorageCache().getList() != null);
                return false;
            }
            return true;
        } catch (RuntimeException | LinkageError e) {
            RsiCore.LOGGER.debug("[RSI-Storage] RS session availability probe failed", e);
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

    @Override
    public void forEachSnapshotFluid(FluidSnapshotConsumer consumer) {
        requireAvailable();
        var cache = network.getFluidStorageCache();
        Map<FrozenKey, Long> diskAmounts = UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.FLUID);
        boolean hasDisks = !diskAmounts.isEmpty();
        Set<FrozenKey> nativeKeys = hasDisks ? new HashSet<>() : null;
        if (cache != null && cache.getList() != null) {
            var list = cache.getList();
            IndexedStackList<FluidStack> indexed = list instanceof IndexedStackList<FluidStack> i ? i : null;
            for (var entry : list.getStacks()) {
                FluidStack stack = entry.getStack();
                if (stack == null || stack.isEmpty()) continue;
                long nativeAmount = indexed != null ? indexed.finiteCount(stack) : stack.getAmount();
                long exact;
                if (!hasDisks) {
                    exact = nativeAmount;
                } else {
                    Long diskTotal = null;
                    try {
                        FrozenKey key = FrozenKey.ephemeralQueryFluid(stack);
                        nativeKeys.add(key);
                        diskTotal = diskAmounts.get(key);
                    } catch (RuntimeException ignored) {
                        // 单个无法冻结的缓存项沿用原生数量。
                    }
                    exact = UnifiedDiskAmountResolver.mergeWithNative(diskTotal, nativeAmount);
                }
                if (exact > 0L) consumer.accept(stack, exact);
            }
        }
        if (hasDisks) {
            for (var entry : diskAmounts.entrySet()) {
                FrozenKey key = entry.getKey();
                Long amount = entry.getValue();
                if (amount == null || amount <= 0L || key.kind() != FrozenKey.Kind.FLUID
                        || nativeKeys.contains(key)) continue;
                FluidStack stack = key.fluidStack(1);
                if (!stack.isEmpty()) consumer.accept(stack, amount);
            }
        }
    }

    static void appendMissingDiskFluids(List<FluidStack> fluids, Map<FrozenKey, Long> diskAmounts) {
        if (diskAmounts == null || diskAmounts.isEmpty()) return;
        Set<FrozenKey> nativeKeys = new HashSet<>(Math.max(16, fluids.size() * 4 / 3 + 1));
        for (FluidStack stack : fluids) {
            if (stack == null || stack.isEmpty()) continue;
            try {
                nativeKeys.add(FrozenKey.ephemeralQueryFluid(stack));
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
                && (list.getClass() == com.refinedmods.refinedstorage.apiimpl.util.ItemStackList.class
                || list instanceof IndexedStackList<?>)
                ? list.getStacks(new ItemStack(itemTypes.iterator().next()))
                : list.getStacks();
        for (var entry : candidates) {
            ItemStack stack = entry.getStack();
            // 旧版留在物品库里的流体凭据不能通过流体提取接口兑现。
            if (!stack.isEmpty() && stack.getCount() > 0 && !FluidTokenItem.isToken(stack)
                    && (itemTypes == null || itemTypes.contains(stack.getItem()))) items.add(stack);
        }
        Map<FrozenKey, Long> diskAmounts = UnifiedDiskAmountResolver.snapshot(network, FrozenKey.Kind.ITEM);
        boolean hasDisks = !diskAmounts.isEmpty();
        int nativeCount = items.size();
        // 复用刚算好的统一盘快照直接产出精确 long 数量，避免 mapper 对全部 N 件物品重扫全服租约和重编 NBT。
        List<ItemStack> owned = new ArrayList<>(nativeCount + (hasDisks ? 16 : 0));
        long[] exactAmounts = new long[nativeCount];
        Set<FrozenKey> nativeKeys = hasDisks ? new HashSet<>(Math.max(16, nativeCount * 4 / 3 + 1)) : null;
        for (int i = 0; i < nativeCount; i++) {
            ItemStack stack = items.get(i);
            ItemStack copy = stack.copy();
            owned.add(copy);
            long nativeAmount = stack.getCount();
            if (nativeAmount == Integer.MAX_VALUE && InfiniteDisk.supplies(network, stack)) {
                exactAmounts[i] = Long.MAX_VALUE;
            } else if (!hasDisks) {
                exactAmounts[i] = nativeAmount;
            } else {
                Long diskTotal = null;
                try {
                    FrozenKey key = FrozenKey.ephemeralQueryItem(stack);
                    nativeKeys.add(key);
                    diskTotal = diskAmounts.get(key);
                } catch (RuntimeException ignored) {
                    // 单个无法冻结的缓存项沿用原生数量。
                }
                exactAmounts[i] = UnifiedDiskAmountResolver.mergeWithNative(diskTotal, nativeAmount);
            }
        }
        List<ItemStack> extraItems = null;
        List<Long> extraAmounts = null;
        if (hasDisks) {
            for (var entry : diskAmounts.entrySet()) {
                FrozenKey key = entry.getKey();
                Long amount = entry.getValue();
                if (amount == null || amount <= 0L || nativeKeys.contains(key)
                        || !(key.type() instanceof Item item) || item == Items.AIR
                        || item instanceof FluidTokenItem) {
                    continue;
                }
                if (itemTypes != null && !itemTypes.contains(item)) continue;
                ItemStack stack = key.itemStack(1);
                if (!stack.isEmpty()) {
                    if (extraItems == null) {
                        extraItems = new ArrayList<>();
                        extraAmounts = new ArrayList<>();
                    }
                    extraItems.add(stack);
                    extraAmounts.add(amount);
                }
            }
        }
        List<ItemStack> inkTokens = RefinedStorageFluidTokens.snapshot(network, itemTypes);
        if (!inkTokens.isEmpty()) {
            if (extraItems == null) {
                extraItems = new ArrayList<>(inkTokens.size());
                extraAmounts = new ArrayList<>(inkTokens.size());
            }
            for (ItemStack token : inkTokens) {
                if (token.isEmpty() || token.getCount() <= 0) continue;
                extraItems.add(token.copy());
                // 快照里的凭据只由实际流体生成，数量统一按 mB。
                extraAmounts.add(availableFluidAmount(FluidTokenItem.fluid(token), token.getCount()));
            }
        }
        if (extraItems != null && !extraItems.isEmpty()) {
            int total = owned.size() + extraItems.size();
            long[] combined = Arrays.copyOf(exactAmounts, total);
            for (int i = 0; i < extraItems.size(); i++) {
                combined[owned.size()] = extraAmounts.get(i);
                owned.add(extraItems.get(i));
            }
            exactAmounts = combined;
        }
        return RefinedStorageSnapshotRead.availableWithExactAmounts(owned, exactAmounts);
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
            FluidStack fluid = FluidTokenItem.fluid(stack);
            return fluid.isEmpty() ? 0L : availableFluidAmount(fluid, cachedFluidAmount(fluid));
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

    private long cachedFluidAmount(FluidStack stack) {
        var cache = network.getFluidStorageCache();
        var list = cache == null ? null : cache.getList();
        var entry = list == null ? null : list.getEntry(stack, IComparer.COMPARE_NBT);
        FluidStack cached = entry == null ? null : entry.getStack();
        return cached == null ? 0L : cached.getAmount();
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
                if (FluidTokenItem.isToken(changed)) return; // 流体增量由流体缓存单独发布。
                try {
                    if (listener instanceof StorageIdentityChangeListener identities) {
                        identities.onItemIdentityChanged(changed.copyWithCount(1));
                        return;
                    }
                    long absolute = 0L;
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
                    if (listener instanceof StorageIdentityChangeListener identities) {
                        identities.onFluidIdentityChanged(changed);
                        return;
                    }
                    long amount = availableFluidAmount(changed, cachedFluidAmount(changed));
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
    public long patternVersion(ServerPlayer player) {
        if (!isAvailable()) {
            NativePatternRevision.invalidate(network);
            return -1;
        }
        var security = network.getSecurityManager();
        if (security != null && !security.hasPermission(Permission.AUTOCRAFTING, player)) return 0;
        long version = NativePatternRevision.current(network);
        return version > 0 ? version : -1;
    }

    @Override
    public boolean isPatternDirectoryKnownEmpty() {
        var manager = network.getCraftingManager();
        // 此版本标准管理器直接返回内部 List；只判断为空，其他实现不可假定 O(1)。
        return manager != null && manager.getClass() == CraftingManager.class
                && manager.getPatterns().isEmpty();
    }

    @Override
    @Nullable
    public Boolean probePattern(ItemStack target) {
        var manager = network.getCraftingManager();
        if (manager == null) return null;
        var pattern = manager.getPattern(target);
        if (pattern == null) return false;
        return pattern.isValid() ? Boolean.TRUE : null;
    }

    @Override
    public NativePatternPreview previewPattern(ItemStack target, long amount) {
        return NativePatternPreviewReader.calculate(network, target, amount);
    }

    @Override
    public NativePatternPreview previewPattern(ItemStack target, long amount, boolean captureRoutes) {
        return NativePatternPreviewReader.calculate(network, target, amount, captureRoutes);
    }

    @Override
    @Nullable
    public Map<FrozenKey, Long> readPatternStock(Set<FrozenKey> keys) {
        return NativePatternPreviewReader.readStock(network, keys);
    }

    @Override
    @Nullable
    public Map<FrozenKey, Long> simulatePatternStock(Map<FrozenKey, Long> required) {
        return NativePatternPreviewReader.simulateStock(network, required);
    }

    @Override
    public boolean registerPatternParent(ServerPlayer player, UUID parent, StorageReference reference, long version) {
        return patternTransferCurrent(player, reference, version)
                && OwnedPatternTasks.registerParent(network, player.getUUID(), parent, reference);
    }

    @Override
    @Nullable
    public Claim startPatternTask(ServerPlayer player, PatternLeaf leaf, OwnerKey key) {
        return NativePatternTaskCommands.start(network, () -> patternTransferCurrent(player, key.network(), leaf.stamp().version()), player, leaf, key);
    }

    @Override
    public boolean cancelPatternTask(ServerPlayer player, Claim claim) {
        return NativePatternTaskCommands.cancel(network, player, claim);
    }

    /** 只用于委托父图：核对真实仍加载的同一个控制器网络，而非仅比较可重用坐标。 */
    private boolean patternTransferCurrent(ServerPlayer player, StorageReference original, long expectedVersion) {
        try {
            if (expectedVersion <= 0 || player.server == null || !player.server.isSameThread()
                    || player.hasDisconnected() || player.isRemoved()
                    || player.server.getPlayerList().getPlayer(player.getUUID()) != player
                    || !(network.getLevel() instanceof ServerLevel level) || level.getServer() != player.server
                    || network.getPosition() == null || !level.isLoaded(network.getPosition())
                    || !(level.getBlockEntity(network.getPosition()) instanceof ControllerBlockEntity controller)
                    || controller.getNetwork() != network
                    || !original.equals(RefinedStorageReference.fromNetwork(network))) return false;
            return NativePatternWriteFence.supported(network) && patternVersion(player) == expectedVersion
                    && hasPermission(player, StoragePermission.EXTRACT)
                    && hasPermission(player, StoragePermission.INSERT);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static boolean exactPatternParentItem(ItemStack stack) {
        return !stack.isEmpty() && !FluidTokenItem.isToken(stack)
                && stack.areCapsCompatible((CapabilityDispatcher) null)
                && (stack.getTag() == null || !stack.getTag().isEmpty());
    }

    @Override
    @Nullable
    public ItemStack returnPatternItem(ServerPlayer player, StorageReference original, ItemStack exact,
                                       long expectedPatternVersion) {
        if (!exactPatternParentItem(exact) || !patternTransferCurrent(player, original, expectedPatternVersion)) {
            return exact.copy();
        }
        ItemStack offered = exact.copy();
        if (!NativePatternExtractionFence.exact(exact, offered)) return exact.copy();
        ItemStack rest = NativePatternWriteFence.item(network, offered, offered.getCount(), Action.PERFORM,
                OwnedPatternTasks::noteUnifiedDiskUse, () -> InternalStorageWrite.run(() -> network.insertItem(offered, offered.getCount(), Action.PERFORM)));
        // 已经过实际目的盘逐项核对的余量仍真实有效，即使回调使下一次授权失效也不能丢弃。
        if (!patternTransferCurrent(player, original, expectedPatternVersion)) {
            RsiCore.LOGGER.debug("[RSI-Pattern] 父图实物写回后原网授权变化，保留实际回执");
        }
        return rest;
    }

    @Override
    public StorageOperationResult takePatternItem(ServerPlayer player, StorageReference original, ItemStack exact,
                                                  int amount, long expectedPatternVersion) {
        if (!exactPatternParentItem(exact)) {
            return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                    StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        }
        if (!patternTransferCurrent(player, original, expectedPatternVersion)) return patternUnavailable(amount, List.of());
        ItemStack template = exact.copyWithCount(1);
        if (!NativePatternExtractionFence.exact(exact, template)) {
            return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                    StorageOperationStatus.INVALID_REQUEST, List.of(), List.of());
        }
        NativePatternExtractionFence.Scope fence;
        try {
            fence = NativePatternExtractionFence.open(network, Action.PERFORM, OwnedPatternTasks::noteUnifiedDiskUse);
        } catch (RuntimeException | LinkageError unavailable) {
            return patternUnavailable(amount, List.of());
        }
        if (fence == null) return patternUnavailable(amount, List.of());
        try (fence) {
            if (!fence.expect(template, amount)) return patternUnavailable(amount, List.of());
            ItemStack actual;
            try {
                actual = network.extractItem(template, amount, Action.PERFORM);
            } catch (RuntimeException | LinkageError unknown) {
                return StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                        StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
            }
            if (!fence.returned(template, actual)) {
                return StorageOperationResult.indeterminateExtraction(amount, List.of(), List.of(),
                        StorageDiagnosticCode.INVALID_NATIVE_RESPONSE);
            }
            // 只有实际 Network 返回且与逐来源见证相等的实物进入原账本，不根据模拟或模板补造。
            List<ItemStack> confirmed = actual.isEmpty() ? List.of() : List.of(actual);
            if (fence.uncertain()) return StorageOperationResult.indeterminateExtraction(amount, confirmed, List.of(),
                    StorageDiagnosticCode.NATIVE_OPERATION_FAILED_AFTER_MUTATION);
            if (fence.stopped() || !patternTransferCurrent(player, original, expectedPatternVersion)) {
                return patternUnavailable(amount, confirmed);
            }
            return StorageOperationResult.extracted(StorageOperationMode.PERFORM, amount, confirmed);
        }
    }

    private static StorageOperationResult patternUnavailable(int amount, List<ItemStack> confirmed) {
        return StorageOperationResult.failedExtraction(StorageOperationMode.PERFORM, amount,
                StorageOperationStatus.UNAVAILABLE, confirmed, List.of());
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
        if (FluidTokenItem.isToken(template)) return RefinedStorageFluidTokens.extract(network, template, amount, simulate);
        return network.extractItem(template, amount, simulate ? Action.SIMULATE : Action.PERFORM);
    }

    @Override
    public ItemStack insert(ItemStack stack, boolean simulate) {
        requireAvailable();
        if (FluidTokenItem.isToken(stack)) return RefinedStorageFluidTokens.insert(network, stack, simulate);
        return network.insertItem(stack, stack.getCount(), simulate ? Action.SIMULATE : Action.PERFORM);
    }

    @Override
    public ItemStack insertInternal(ItemStack stack, boolean simulate) {
        if (FluidTokenItem.isToken(stack)) return RefinedStorageFluidTokens.insert(network, stack, simulate);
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
