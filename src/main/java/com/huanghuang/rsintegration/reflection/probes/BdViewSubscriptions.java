package com.huanghuang.rsintegration.reflection.probes;

import com.google.common.collect.MapMaker;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener.ReadOnlyView;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.util.Arrays;
import java.util.Map;

/** 仅服务端线程使用。共享一次原生事件的读取，不保存库存数量或玩家的权限。 */
final class BdViewSubscriptions implements ReadOnlyView {
    // 使用弱身份键：编号可重用，不同存档或对象不能因为编号相同而混入旧窗口。
    private static final Map<Object, BdViewSubscriptions> ACTIVE =
            new MapMaker().weakKeys().weakValues().makeMap();
    private final Object network;
    private final Object storage;
    private final String id;
    private final BdNativeChanges nativeChanges;
    private View[] views = {};
    private boolean expired;
    private boolean dispatching;

    private BdViewSubscriptions(Object network, Object storage, String id, ReadOnlyView first) throws Exception {
        this.network = network;
        this.storage = storage;
        this.id = id;
        this.nativeChanges = BdNativeChanges.open(network, storage, id, first);
    }

    static StorageItemSubscription open(Object network, Object storage, String id, ReadOnlyView listener) throws Exception {
        var set = ACTIVE.get(network);
        if (set == null || set.storage != storage || !id.equals(set.id) || set.expired || !set.nativeChanges.isValid()) {
            set = new BdViewSubscriptions(network, storage, id, listener);
            ACTIVE.put(network, set);
        }
        View added = new View(set, listener);
        var next = Arrays.copyOf(set.views, set.views.length + 1);
        next[next.length - 1] = added;
        set.views = next;
        if (next.length == 2) set.nativeChanges.replaceListener(set);
        return added;
    }

    @Override public void onChanged(ItemStack stack, long amount) { deliver(stack, null, amount); }
    @Override public void onFluidChanged(FluidStack stack, long amount) { deliver(null, stack, amount); }

    private void deliver(ItemStack item, FluidStack fluid, long amount) {
        // 开关窗口只修改下一次通知的数组。回调内关闭的窗口则立即跳过。
        dispatching = true;
        try {
            for (View view : views) {
                if (expired) break;
                ReadOnlyView target = view.target;
                if (target == null) continue;
                if (fluid == null) target.onChanged(item, amount);
                else target.onFluidChanged(fluid, amount);
            }
        } finally {
            dispatching = false;
            selectSingleton();
        }
    }

    @Override public void onInvalidated() {
        if (expired) return;
        expired = true;
        for (View view : views) {
            if (view.target == null) continue;
            try {
                view.target.onInvalidated();
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.debug("[RSI-BD] 通知窗口重新读取库存失败", failure);
            }
        }
    }

    private void selectSingleton() {
        if (!expired && !dispatching && views.length == 1) nativeChanges.replaceListener(views[0].target);
    }

    private void remove(View closed) {
        if (views.length == 1) {
            expired = true;
            ACTIVE.remove(network, this);
            nativeChanges.close();
            return;
        }
        View[] remaining = new View[views.length - 1];
        int i = 0;
        for (View member : views) if (member != closed) remaining[i++] = member;
        views = remaining;
        selectSingleton();
    }

    private static final class View implements StorageItemSubscription.GuardedView {
        private BdViewSubscriptions owner;
        private ReadOnlyView target;

        View(BdViewSubscriptions owner, ReadOnlyView target) {
            this.owner = owner;
            this.target = target;
        }
        @Override public boolean isValid() { return owner != null && !owner.expired && owner.nativeChanges.isValid(); }

        @Override public void close() {
            var previous = owner;
            if (previous == null) return;
            owner = null;
            target = null;
            previous.remove(this);
        }
    }
}
