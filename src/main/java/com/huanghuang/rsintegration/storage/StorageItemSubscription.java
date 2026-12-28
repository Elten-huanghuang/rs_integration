package com.huanghuang.rsintegration.storage;

/** Closeable live item-change subscription owned by one resolved storage session. */
public interface StorageItemSubscription extends AutoCloseable {
    /** 发送待发布的库存变化前，须重新核对这个窗口当前的权限及绑定。 */
    interface GuardedView extends StorageItemSubscription {}

    /** Cheap validity probe; it must never scan the complete storage inventory. */
    boolean isValid();

    @Override
    void close();
}
