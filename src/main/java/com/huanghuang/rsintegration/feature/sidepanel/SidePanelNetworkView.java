package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.core.RsiCore;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import net.minecraft.world.item.ItemStack;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

/** 同一原生缓存只有一个监听器、一个完整目录和一份有界日志。 */
final class SidePanelNetworkView {
    final INetwork network;
    final IStorageCache<ItemStack> cache;
    final Set<UUID> subscribers = new HashSet<>();
    final SidePanelResumeHistory history = new SidePanelResumeHistory();
    long processedChanges;
    final SidePanelCatalog<RSSidePanelDeltaPacket.Entry> catalog = new SidePanelCatalog<>(8192);
    final SidePanelChangeBuffer changes = new SidePanelChangeBuffer();
    final IStorageCacheListener<ItemStack> listener;
    final Set<UUID> oversized = new HashSet<>();
    private final Map<Integer, SidePanelBytePages> plans = new LinkedHashMap<>();
    long lastFloorTick = Long.MIN_VALUE;
    private Iterator<StackListEntry<ItemStack>> initial;
    private int initialSize;
    private final List<UUID> firstIds = new ArrayList<>(RSSidePanelSyncPacket.SHELF_ROWS);
    private RSSidePanelSyncPacket earlyShelf;
    private static final int SHELF_BYTES = 2 * 1024;
    boolean hasEarlyRows() { return !firstIds.isEmpty(); }
    boolean ready;
    boolean needsReload;
    private volatile boolean closed;
    private final AtomicBoolean patternsChanged = new AtomicBoolean();
    private volatile boolean attached;
    private Iterator<UUID> recheck;
    private boolean auxiliaryTurn;
    private SidePanelCatalog.Snapshot<RSSidePanelDeltaPacket.Entry> pageSnapshot;
    private final Map<Long, RSSidePanelSyncPacket> pages = new LinkedHashMap<>(16, .75f, true);

    SidePanelNetworkView(INetwork network, IStorageCache<ItemStack> cache, Consumer<IStorageCache<ItemStack>> invalidated) {
        this.network = network;
        this.cache = cache;
        listener = new IStorageCacheListener<>() {
            @Override public void onAttached() {
                // 首次挂载靠首次捕获；RS 重建样板后 reAttachListeners 才触发重新核对。
                if (attached) patternsChanged.set(true);
            }
            @Override public void onInvalidated() { invalidated.accept(cache); }
            @Override public void onChanged(StackListResult<ItemStack> result) { queue(result); }
            @Override public void onChangedBulk(List<StackListResult<ItemStack>> batch) {
                if (batch != null) for (var result : batch) queue(result);
            }
        };
        cache.addListener(listener);
        attached = true;
    }

    private void queue(StackListResult<ItemStack> result) {
        if (result == null || closed) return;
        UUID id = result.getId();
        if (id == null && result.getStack() != null) {
            var list = cache.getList();
            var entry = list == null ? null : list.getEntry(result.getStack(), IComparer.COMPARE_NBT);
            if (entry != null) id = entry.getId();
        }
        if (id != null) changes.markInCache(id);
    }

    private void resolve(UUID id, boolean seed) {
        var list = cache.getList();
        var live = list == null ? null : list.get(id);
        var previous = catalog.get(id);
        if (live == null || live.isEmpty()) {
            if (firstIds.remove(id)) earlyShelf = null;
            oversized.remove(id);
            if (!seed && previous != null) {
                var remove = new RSSidePanelDeltaPacket.Entry(id, ItemStack.EMPTY, 0L, false);
                publish(id, remove, true, remove);
            }
            return;
        }
        var tracker = network.getItemStorageTracker();
        var tracked = tracker == null ? null : tracker.get(live);
        boolean craft = isCraftable(live);
        boolean sameIdentity = previous != null && ItemStack.isSameItemSameTags(previous.stack, live);
        boolean sameStack = sameIdentity && previous.count() == live.getCount();
        long time = tracked == null ? 0 : Math.max(0, tracked.getTime());
        if (time == 0 && !seed) time = sameStack ? previous.timestamp : System.currentTimeMillis();
        if (sameStack && previous.timestamp == time && previous.craftable == craft) return;
        var row = sameIdentity ? previous.withMetadata(live.getCount(), time, craft)
                : new RSSidePanelDeltaPacket.Entry(id, live, time, craft);
        if (row.wireSize() > SidePanelWireLimits.MAX_ROW_BYTES) {
            if (firstIds.remove(id)) earlyShelf = null;
            oversized.add(id);
            if (previous != null && !seed) {
                var removal = new RSSidePanelDeltaPacket.Entry(id, ItemStack.EMPTY, 0L, false);
                publish(id, removal, true, removal);
            }
            return;
        }
        oversized.remove(id);
        if (!seed && firstIds.contains(id)) earlyShelf = null;
        if (seed && firstIds.size() < RSSidePanelSyncPacket.SHELF_ROWS && row.wireSize() <= SHELF_BYTES) {
            firstIds.add(id);
            earlyShelf = null;
        }
        if (seed) catalog.seed(id, row);
        else publish(id, row, false, sameIdentity
                ? RSSidePanelDeltaPacket.Entry.quantity(id, live.getCount(), time, craft, 0L) : row);
    }

    boolean outstanding() { return !ready || changes.hasPending() || patternsChanged.get() || recheck != null; }

    int advance(int limit, long deadline) {
        if (needsReload || limit <= 0) return 0;
        int used = 0;
        // RS 原生集合会失效：每个网络只浅捕获一次引用，绝不在此循环拷贝 NBT 或查询 Tracker。
        if (!ready && initial == null) {
            var list = cache.getList();
            if (list == null) { needsReload = true; return 1; }
            var captured = new ArrayList<>(list.getStacks());
            initialSize = captured.size();
            initial = captured.iterator();
        }
        while (!ready && used < limit && (used == 0 || System.nanoTime() < deadline)) {
            if (!initial.hasNext()) { ready = true; initial = null; break; }
            var entry = initial.next();
            if (entry != null && entry.getId() != null) resolve(entry.getId(), true);
            used++;
        }
        if (!ready) return used;
        if (changes.consumeOverflowed()) { needsReload = true; return Math.max(used, 1); }
        while (used < limit && (used == 0 || System.nanoTime() < deadline)) {
            auxiliaryTurn = !auxiliaryTurn;
            if (auxiliaryTurn && patternStep()) { used++; continue; }
            int take = Math.min(8, Math.min(limit - used, catalog.remaining()));
            int drained = changes.drainSlice(take, (id, ignored) -> resolve(id, false));
            processedChanges += drained;
            used += drained;
            if (drained == 0) {
                if (auxiliaryTurn || !patternStep()) break;
                used++;
            }
        }
        return used;
    }

    private boolean isCraftable(ItemStack stack) {
        var manager = network.getCraftingManager();
        // RS 1.12.4 用物品和完整 NBT 的映射查输出，而不是按注册名匹配所有变体。
        return manager != null && manager.getPattern(stack) != null;
    }

    private boolean patternStep() {
        if (recheck == null) {
            if (!patternsChanged.getAndSet(false)) return false;
            recheck = catalog.ids().iterator();
        }
        if (!recheck.hasNext()) { recheck = null; return false; }
        UUID id = recheck.next();
        var row = catalog.get(id);
        if (row != null && row.craftable != isCraftable(row.stack)) changes.markInCache(id);
        return true;
    }

    private void publish(UUID id, RSSidePanelDeltaPacket.Entry row, boolean remove, RSSidePanelDeltaPacket.Entry delta) {
        catalog.publish(id, row, remove, delta);
        history.record(catalog.sequence(), delta);
    }

    void releasePages() {
        pages.clear();
        plans.clear();
        pageSnapshot = null;
        catalog.releaseSnapshot();
    }

    SidePanelBytePages plan(SidePanelCatalog.Snapshot<RSSidePanelDeltaPacket.Entry> snapshot, int width) {
        if (snapshot != pageSnapshot) { pages.clear(); plans.clear(); pageSnapshot = snapshot; }
        return plans.computeIfAbsent(width, key -> new SidePanelBytePages(snapshot.rows(), key));
    }

    RSSidePanelSyncPacket page(SidePanelCatalog.Snapshot<RSSidePanelDeltaPacket.Entry> snapshot,
                               int chunk, SidePanelBytePages plan, String name, long generation, boolean quick) {
        long key = ((long) ((plan.width << 1) | (quick ? 1 : 0)) << 32) | Integer.toUnsignedLong(chunk);
        var page = pages.get(key);
        if (page == null) {
            int total = snapshot.rows().size();
            int from = plan.from(chunk), n = plan.end(chunk) - from;
            var ids = new ArrayList<UUID>(n);
            var stacks = new ArrayList<ItemStack>(n);
            var timestamps = new ArrayList<Long>(n);
            var flags = new ArrayList<Boolean>(n);
            for (var row : snapshot.rows().subList(from, from + n)) {
                ids.add(row.stackId); stacks.add(row.snapshotStack());
                timestamps.add(row.timestamp); flags.add(row.craftable);
            }
            page = new RSSidePanelSyncPacket(ids, stacks, timestamps, flags,
                    total, true, name, chunk, plan.declaredCount(chunk), generation, quick);
            if (subscribers.size() == 1) return page;
            if (pages.size() == 8) pages.remove(pages.keySet().iterator().next());
            pages.put(key, page);
        }
        return page.forGeneration(generation);
    }

    boolean benefitsFromShelf(int width) { return (ready ? catalog.size() : initialSize) > width; }

    RSSidePanelSyncPacket earlyShelf() {
        if (earlyShelf != null) return earlyShelf;
        // 最初八个资源都用完时不能永远只剩空栏；只检查前32个已验证身份，不为快取重扫全网。
        if (ready && firstIds.size() < RSSidePanelSyncPacket.SHELF_ROWS) {
            int checked = 0;
            for (UUID id : catalog.firstIds()) {
                if (++checked > 32 || firstIds.size() == RSSidePanelSyncPacket.SHELF_ROWS) break;
                var row = catalog.get(id);
                if (row != null && row.wireSize() <= SHELF_BYTES && !firstIds.contains(id)) firstIds.add(id);
            }
        }
        if (firstIds.isEmpty()) return null;
        var ids = new ArrayList<UUID>();
        var stacks = new ArrayList<ItemStack>();
        var times = new ArrayList<Long>();
        var flags = new ArrayList<Boolean>();
        int bytes = 0;
        for (UUID id : firstIds) {
            var row = catalog.get(id);
            if (row == null || row.wireSize() > SHELF_BYTES - bytes) continue;
            ids.add(id); stacks.add(row.snapshotStack());
            times.add(row.timestamp); flags.add(row.craftable); bytes += row.wireSize();
        }
        if (!ids.isEmpty()) earlyShelf = new RSSidePanelSyncPacket(List.copyOf(ids), stacks, times, flags,
                ids.size(), true, networkName(), 0, RSSidePanelSyncPacket.EARLY_SHELF, 0);
        return earlyShelf;
    }

    boolean alreadyEncoded(int page, SidePanelBytePages plan, boolean quick) {
        long key = ((long) ((plan.width << 1) | (quick ? 1 : 0)) << 32) | Integer.toUnsignedLong(page);
        var packet = pages.get(key);
        return packet != null && SidePanelWireCache.contains(packet);
    }

    String networkName() {
        try {
            var level = network.getLevel();
            var pos = network.getPosition();
            if (level != null && pos != null) return level.getBlockState(pos).getBlock().getName().getString();
        } catch (RuntimeException ignored) {}
        return "";
    }

    void close() {
        closed = true;
        try { cache.removeListener(listener); }
        catch (RuntimeException e) { RsiCore.LOGGER.debug("[RSI] Listener removal failed", e); }
        changes.clear();
    }
}
