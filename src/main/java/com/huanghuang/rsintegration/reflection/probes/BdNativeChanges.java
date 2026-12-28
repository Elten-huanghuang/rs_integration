package com.huanghuang.rsintegration.reflection.probes;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageIdentityChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fluids.FluidStack;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;

/** 一次 BD 原生存储绑定：普通写入按键通知，整体替换使这一代绑定失效。 */
final class BdNativeChanges implements StorageItemSubscription {
    private static final String HANDLER = "com.wintercogs.beyonddimensions.api.storage.handler.impl.AbstractUnorderedStackHandler$";
    private final Object network;
    private final Object storage;
    private final String networkId;
    private StorageItemChangeListener listener;
    private AutoCloseable keyed;
    private AutoCloseable bulk;
    private boolean active = true;
    private boolean readingAmount;

    private BdNativeChanges(Object network, Object storage, String networkId, StorageItemChangeListener listener) {
        this.network = network;
        this.storage = storage;
        this.networkId = networkId;
        this.listener = listener;
    }

    static BdNativeChanges open(Object network, Object storage, String networkId, StorageItemChangeListener listener)
            throws ReflectiveOperationException {
        BdNativeChanges result = new BdNativeChanges(network, storage, networkId, listener);
        ClassLoader loader = BdNativeChanges.class.getClassLoader();
        Class<?> deltaType = Class.forName(HANDLER + "DeltaListener", false, loader);
        Class<?> resetType = Class.forName(HANDLER + "AnyChangeListener", false, loader);
        // 原生端强持有回调、弱持有 owner。回调也只弱引用 owner，避免被遗弃的窗口反向保活。
        WeakReference<BdNativeChanges> weakOwner = new WeakReference<>(result);
        Object callback = Proxy.newProxyInstance(loader, new Class<?>[]{deltaType, resetType}, (proxy, method, args) -> {
            BdNativeChanges owner = weakOwner.get();
            return switch (method.getName()) {
                case "onDelta" -> { if (owner != null) owner.changed(args[0]); yield null; }
                case "onAnyChange" -> { if (owner != null) owner.invalidate(); yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                case "toString" -> "RSI-BD-Changes";
                default -> throw new UnsupportedOperationException(method.getName());
            };
        });
        var keyedMethod = storage.getClass().getMethod("subscribeDelta", Object.class, deltaType);
        var bulkMethod = storage.getClass().getMethod("subscribeAny", Object.class, resetType);
        try {
            result.keyed = (AutoCloseable) keyedMethod.invoke(storage, result, callback);
            result.bulk = (AutoCloseable) bulkMethod.invoke(storage, result, callback);
            return result;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            result.close();
            throw ex;
        }
    }

    void replaceListener(StorageItemChangeListener replacement) {
        listener = replacement;
    }

    private void changed(Object key) {
        if (!active) return;
        if (readingAmount) {
            // 扩展存储可能在读取绝对值或消费该值时同步写回：作废旧值，稍后从最终快照重建。
            invalidate();
            return;
        }
        StorageIdentityChangeListener wakeup = listener instanceof StorageIdentityChangeListener identities
                ? identities : null;
        readingAmount = wakeup == null;
        try {
            if (BdInventoryAccess.isKind(key, ItemStack.class)) {
                ItemStack identity = BdInventoryAccess.itemStack(key, null);
                if (identity.isEmpty()) return;
                identity.setCount(1);
                if (wakeup != null) {
                    if (active) wakeup.onItemIdentityChanged(identity);
                } else {
                    long amount = BdInventoryAccess.changeAmount(storage, key);
                    if (active) listener.onChanged(identity, amount);
                }
            } else if (BdInventoryAccess.isKind(key, FluidStack.class)) {
                FluidStack identity = BdInventoryAccess.fluidStack(key);
                if (identity.isEmpty()) return;
                identity.setAmount(1);
                if (wakeup != null) {
                    if (active) wakeup.onFluidIdentityChanged(identity);
                } else {
                    long amount = BdInventoryAccess.changeAmount(storage, key);
                    if (active) listener.onFluidChanged(identity, amount);
                }
            }
        } catch (Exception | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI] BD 库存通知失效", failure);
            invalidate();
        } finally {
            readingAmount = false;
        }
    }

    private void invalidate() {
        if (!active) return;
        active = false;
        // 原地重载先清空再写入；不能在回调内读取中间的空表。
        listener.onInvalidated();
    }

    @Override public boolean isValid() {
        return active && BdInventoryAccess.stillBound(network, storage, networkId);
    }

    @Override public void close() {
        active = false;
        AutoCloseable oldKeyed = keyed;
        AutoCloseable oldBulk = bulk;
        keyed = bulk = null;
        closeHandle(oldKeyed);
        closeHandle(oldBulk);
    }

    private static void closeHandle(AutoCloseable handle) {
        if (handle == null) return;
        try {
            handle.close();
        } catch (Exception | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI] 关闭 BD 库存通知失败", failure);
        }
    }
}
