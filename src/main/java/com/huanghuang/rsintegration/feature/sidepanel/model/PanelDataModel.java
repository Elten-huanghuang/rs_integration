package com.huanghuang.rsintegration.feature.sidepanel.model;

import net.minecraft.world.item.ItemStack;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 所有入口均由客户端主线程调用。库存与预测以稳定的槽位 ID 为准。 */
public final class PanelDataModel {
    private Map<UUID, PanelStack> entries = new LinkedHashMap<>();
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<Long, UUID> operations = new HashMap<>();
    private final Map<UUID, SlotAnim> animations = new HashMap<>();
    private boolean networkAvailable;
    private String networkName = "";
    private int totalSlotCount;
    private long revision;
    private long structureRevision;
    // 按插入次序合并两帧间的变化。true 表示新插入（包含同一帧先删再加）。
    private final Map<UUID, Boolean> dirty = new LinkedHashMap<>();
    private long dirtySince = -1;
    private boolean suspended;

    private record Pending(PanelStack before, long started, boolean requestedSync) {}
    public record SlotAnim(long started, int delta) {
        public static final int DURATION_MS = 400;
    }
    public record Change(UUID target, int delta) {}

    public List<PanelStack> entries() { return suspended ? List.of() : List.copyOf(entries.values()); }
    public Collection<PanelStack> entryValues() { return suspended ? List.of() : entries.values(); }
    public PanelStack getById(UUID id) { return suspended ? null : entries.get(id); }
    public long revision() { return revision; }
    public long structureRevision() { return structureRevision; }
    boolean canPatch(long from) { return from >= 0 && from == dirtySince; }
    Map<UUID, Boolean> dirtyRows() { return dirty; }
    void projected() {
        dirty.clear();
        dirtySince = revision;
    }
    boolean suspended() { return suspended; }
    public boolean networkAvailable() { return !suspended && networkAvailable; }
    public String networkName() { return suspended ? "" : networkName; }
    public int getTotalSlotCount() { return suspended ? 0 : totalSlotCount; }
    public SlotAnim animation(UUID id) { return animations.get(id); }

    /** 保留权威行和排序索引，关闭期间不可见。尚未获确认的本地扣减不能带入下一次会话。 */
    public void suspend() {
        suspended = true;
        pending.forEach((id, prediction) -> {
            entries.put(id, prediction.before);
            dirty.putIfAbsent(id, false);
            revision++;
        });
        pending.clear();
        operations.clear();
        animations.clear();
    }

    public boolean resume(int expectedRows, String name) {
        if (!suspended || entries.size() != expectedRows || totalSlotCount != expectedRows) return false;
        networkName = name;
        suspended = false;
        return true;
    }

    public void fullSync(List<PanelStack> incoming, int slots, boolean available, String name) {
        var snapshot = new LinkedHashMap<UUID, PanelStack>();
        for (PanelStack entry : incoming) snapshot.put(entry.getId(), entry);
        installSnapshot(snapshot, slots, available, name);
    }

    /** 接管已经完整组装的快照。调用者交出该表，之后不能再修改它。 */
    public void installSnapshot(LinkedHashMap<UUID, PanelStack> snapshot, int slots,
                                boolean available, String name) {
        networkAvailable = available;
        networkName = available ? name : "";
        entries = available ? snapshot : new LinkedHashMap<>();
        totalSlotCount = available ? slots : 0;
        pending.clear();
        operations.clear();
        animations.clear();
        dirty.clear();
        dirtySince = -1;
        suspended = false;
        structureRevision++;
        revision++;
    }

    public void predictExtraction(long operation, UUID id, int quantity, long now) {
        if (operation > 0 && deduct(id, quantity, now)) operations.put(operation, id);
    }

    public void predictDistribution(long operation, Collection<UUID> ids, long now) {
        if (operation <= 0) return;
        for (UUID id : ids) {
            if (deduct(id, 1, now)) operations.putIfAbsent(operation, id);
        }
    }

    private boolean deduct(UUID id, int quantity, long now) {
        PanelStack entry = entries.get(id);
        if (suspended || entry == null || entry.getCount() == 0 || quantity <= 0) return false;
        // 连续预测仍以第一次扣减前的库存为恢复依据。
        Pending previous = pending.get(id);
        pending.put(id, new Pending(previous == null ? entry : previous.before, now, false));
        change(entry, Math.max(0, entry.getCount() - quantity), now, entry.craftable, now);
        return true;
    }

    // 成功和失败回执都只结束操作跟踪；库存由 delta、全量同步或超时决定。
    public UUID acknowledge(long operation) { return operations.remove(operation); }

    /** 已知 UUID 的紧凑更新不携带物品身份；未知时必须重新请求目录而不是猜测。 */
    public Change applyQuantity(UUID id, int count, long timestamp, boolean craftable, long now) {
        PanelStack target = entries.get(id);
        if (target == null || count <= 0) return null;
        forgetPrediction(id);
        return change(target, count, timestamp, craftable, now);
    }

    public Change applyDelta(UUID id, ItemStack stack, long timestamp, boolean craftable, long now) {
        if (id == null || stack == null) return null;
        int count = stack.getCount();
        PanelStack target = entries.get(id);
        // 相同物品及文本 NBT 仍可能对应不同 RS 槽位；增删和确认都只按服务端 UUID。
        if (target == null) {
            if (count <= 0) return null;
            PanelStack added = new PanelStack(id, stack, timestamp, craftable);
            entries.put(id, added);
            totalSlotCount++;
            structureRevision++;
            dirty.remove(id);
            dirty.put(id, true);
            return changed(id, count, now);
        }
        UUID targetId = target.getId();
        forgetPrediction(targetId);
        if (count > 0) {
            if (ItemStack.isSameItemSameTags(target.getStackView(), stack)) {
                return change(target, count, timestamp, craftable, now);
            }
            // 完整条目还可能纠正物品身份，名称、模组及 Tooltip 均须失效。
            entries.put(id, new PanelStack(id, stack, timestamp, craftable));
            structureRevision++;
            return changed(id, count - target.getCount(), now);
        }
        entries.remove(targetId);
        totalSlotCount = Math.max(0, totalSlotCount - 1);
        structureRevision++;
        return changed(targetId, -target.getCount(), now);
    }

    private void forgetPrediction(UUID id) {
        pending.remove(id);
        if (!operations.isEmpty()) operations.values().removeIf(id::equals);
    }

    private Change change(PanelStack before, int count, long timestamp, boolean craftable, long now) {
        PanelStack next = before.withQuantity(count, timestamp, craftable);
        entries.put(before.getId(), next);
        if (before.craftable != craftable) structureRevision++;
        return changed(before.getId(), count - before.getCount(), now);
    }

    private Change changed(UUID id, int delta, long now) {
        dirty.putIfAbsent(id, false);
        if (!suspended && delta != 0) animations.put(id, new SlotAnim(now, delta));
        revision++;
        return new Change(id, delta);
    }

    /** 一次全量确认可覆盖本轮所有超时条目，真正的恢复留到下次检查。 */
    public boolean tick(int tick, long now, int timeout) {
        if (tick % 10 == 0) animations.values().removeIf(a -> now - a.started > SlotAnim.DURATION_MS);
        if (tick % 20 != 0) return false;
        boolean requestSync = false;
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var item = it.next();
            Pending p = item.getValue();
            if (now - p.started <= timeout) continue;
            if (!p.requestedSync) {
                item.setValue(new Pending(p.before, p.started, true));
                requestSync = true;
            } else {
                UUID id = item.getKey();
                PanelStack current = entries.put(id, p.before);
                int previousCount = current == null ? 0 : current.getCount();
                structureRevision++;
                changed(id, p.before.getCount() - previousCount, now);
                operations.values().removeIf(id::equals);
                it.remove();
            }
        }
        return requestSync;
    }

    public void clear() {
        fullSync(List.of(), 0, false, "");
    }
}
