package com.huanghuang.rsintegration.storage.rs;

import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.CraftingManager;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import net.minecraft.world.item.ItemStack;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** RS 1.12.4 完成样板重建时会 reAttachListeners；这里只记代次，不枚举目录或库存。 */
final class NativePatternRevision implements IStorageCacheListener<ItemStack> {
    private static final AtomicLong NEXT = new AtomicLong();
    // 弱引用使全局代次表不延长服务器、网络或缓存的生命周期。
    private static final Map<INetwork, NativePatternRevision> REVISIONS = new WeakHashMap<>();

    private final WeakReference<INetwork> network;
    private final WeakReference<ICraftingManager> manager;
    private final WeakReference<IStorageCache<ItemStack>> cache;
    private final WeakReference<Object> list;
    private volatile long version = NEXT.incrementAndGet();

    private NativePatternRevision(INetwork network, ICraftingManager manager,
                                  IStorageCache<ItemStack> cache, Object list) {
        this.network = new WeakReference<>(network);
        this.manager = new WeakReference<>(manager);
        this.cache = new WeakReference<>(cache);
        this.list = new WeakReference<>(list);
    }

    static synchronized long current(INetwork network) {
        var manager = network.getCraftingManager();
        var cache = network.getItemStorageCache();
        var list = cache == null ? null : cache.getList();
        if (manager == null || manager.getClass() != CraftingManager.class || cache == null || list == null) {
            invalidate(network);
            return 0;
        }
        var revision = REVISIONS.get(network);
        if (revision == null || revision.network.get() != network || revision.manager.get() != manager
                || revision.cache.get() != cache || revision.list.get() != list) {
            if (revision != null) revision.detach();
            revision = new NativePatternRevision(network, manager, cache, list);
            try {
                cache.addListener(revision);
            } catch (RuntimeException | LinkageError failure) {
                revision.detach();
                REVISIONS.remove(network);
                throw failure;
            }
            REVISIONS.put(network, revision);
        }
        return revision.version;
    }

    static synchronized void invalidate(INetwork network) {
        var previous = REVISIONS.remove(network);
        if (previous != null) previous.detach();
    }

    private void detach() {
        var previous = cache.get();
        if (previous != null) {
            try {
                previous.removeListener(this);
            } catch (RuntimeException | LinkageError ignored) {
                // 缓存已经卸载时无须继续保留监听。
            }
        }
        changed();
    }

    private synchronized void changed() { version = NEXT.incrementAndGet(); }

    @Override public void onAttached() { changed(); }
    @Override public void onInvalidated() { changed(); }
    @Override public void onChanged(StackListResult<ItemStack> result) {}
    @Override public void onChangedBulk(List<StackListResult<ItemStack>> results) {}
}