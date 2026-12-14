package com.huanghuang.rsintegration.feature.sidepanel;

import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;

/** 回调只标记发生变化的身份，主线程在 tick 边界分片读取最终状态。 */
final class SidePanelChangeBuffer {
    /** 标记条目仍在存储列表中，主线程解析时直接从缓存读取，不在回调瞬间深拷贝。 */
    private static final Object IN_CACHE = new Object();
    /** 防止异常情况下脏表无界膨胀的硬上限，远高于常规数万级库存。 */
    static final int MAX_DIRTY_ENTRIES = 131_072;

    private Map<UUID, Object> dirty = new LinkedHashMap<>();
    private boolean overflowed;

    synchronized void mark(UUID id, ItemStack template) {
        if (id == null || template == null) return;
        Object existing = dirty.get(id);
        if (existing != null && existing != IN_CACHE) return;
        if (existing == null && dirty.size() >= MAX_DIRTY_ENTRIES) {
            overflowed = true;
            return;
        }
        // RS 回调栈可变，归零后也需要身份。仅当确实需要保留模板时才固定一次。
        dirty.put(id, freezeTemplate(template));
    }

    /** 记录仍在存储缓存中的变化 ID，避免大批量变更时的无效深拷贝。 */
    synchronized void markInCache(UUID id) {
        if (id == null) return;
        if (dirty.containsKey(id)) return;
        if (dirty.size() >= MAX_DIRTY_ENTRIES) {
            overflowed = true;
            return;
        }
        dirty.put(id, IN_CACHE);
    }

    /** 批量标记仍在缓存中的变化，减少大批量回调时的锁开销。 */
    synchronized void markBulkInCache(List<UUID> ids) {
        if (ids == null || ids.isEmpty()) return;
        for (int i = 0; i < ids.size(); i++) {
            UUID id = ids.get(i);
            if (id == null || dirty.containsKey(id)) continue;
            if (dirty.size() >= MAX_DIRTY_ENTRIES) {
                overflowed = true;
                return;
            }
            dirty.put(id, IN_CACHE);
        }
    }

    /** 若同轮内先增后删且没有任何玩家追踪该条目，直接撤回缓存脏标记。 */
    synchronized void unmarkIfInCache(UUID id) {
        if (id != null && dirty.get(id) == IN_CACHE) {
            dirty.remove(id);
        }
    }

    synchronized boolean hasPending() {
        return !dirty.isEmpty() || overflowed;
    }

    synchronized boolean consumeOverflowed() {
        boolean result = overflowed;
        overflowed = false;
        return result;
    }

    synchronized int size() {
        return dirty.size();
    }

    /** 从缓冲头部取出至多 {@code maxEntries} 条交由主线程解析，剩余条目保留到后续 tick。 */
    int drainSlice(int maxEntries, BiConsumer<UUID, ItemStack> visitor) {
        if (maxEntries <= 0) return 0;
        List<UUID> ids;
        List<ItemStack> templates;
        synchronized (this) {
            if (dirty.isEmpty()) return 0;
            int take = Math.min(maxEntries, dirty.size());
            ids = new ArrayList<>(take);
            templates = new ArrayList<>(take);
            Iterator<Map.Entry<UUID, Object>> it = dirty.entrySet().iterator();
            while (it.hasNext() && ids.size() < take) {
                Map.Entry<UUID, Object> entry = it.next();
                ids.add(entry.getKey());
                Object val = entry.getValue();
                templates.add(val == IN_CACHE ? null : (ItemStack) val);
                it.remove();
            }
            if (dirty.isEmpty() && take >= 256) {
                dirty = new LinkedHashMap<>();
            }
        }
        for (int i = 0; i < ids.size(); i++) {
            visitor.accept(ids.get(i), templates.get(i));
        }
        return ids.size();
    }

    List<RSSidePanelDeltaPacket.Entry> drain(
            BiFunction<UUID, ItemStack, RSSidePanelDeltaPacket.Entry> resolver) {
        Map<UUID, Object> batch;
        synchronized (this) {
            if (dirty.isEmpty()) return List.of();
            batch = dirty;
            dirty = new LinkedHashMap<>();
        }
        List<RSSidePanelDeltaPacket.Entry> entries = new ArrayList<>(batch.size());
        batch.forEach((id, value) -> {
            ItemStack template = value == IN_CACHE ? null : (ItemStack) value;
            RSSidePanelDeltaPacket.Entry entry = resolver.apply(id, template);
            if (entry != null) entries.add(entry);
        });
        return entries;
    }

    synchronized void clear() {
        dirty.clear();
        overflowed = false;
    }

    private static ItemStack freezeTemplate(ItemStack template) {
        if (!template.isEmpty()) return template.copyWithCount(1);
        ItemStack copy = new ItemStack(template.getItem(), 1);
        if (template.getTag() != null) copy.setTag(template.getTag().copy());
        return copy;
    }
}
