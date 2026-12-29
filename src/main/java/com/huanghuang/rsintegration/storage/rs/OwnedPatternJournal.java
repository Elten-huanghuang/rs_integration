package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** 归属意图和实际托管回执。不是独立库存账户；恢复的实物默认待核对。 */
final class OwnedPatternJournal extends SavedData {
    private static final String NAME = "rs_integration_owned_patterns";
    private static final int LIMIT = 2048;
    // 确认租约过期后才允许压缩已结算且无实物的旧 nonce。
    private static final long TERMINAL_RETENTION_MS = 120_000L;
    /** 活记录只保存序列化视图，不持有第二份实物或执行组件类型。 */
    private record Live(UUID owner, UUID nonce, Supplier<CompoundTag> snapshot, Supplier<CompoundTag> receipt) {}
    private final Map<UUID, CompoundTag> detached = new LinkedHashMap<>();
    private final Map<UUID, Live> live = new LinkedHashMap<>();
    private final Set<UUID> nonces = new LinkedHashSet<>();
    private final Map<UUID, Set<UUID>> children = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> byAnchor = new LinkedHashMap<>();
    private final Map<UUID, UUID> clean = new LinkedHashMap<>();
    private final Map<UUID, UUID> accepted = new LinkedHashMap<>();
    private final ListTag malformed = new ListTag();
    private final Map<UUID, CompoundTag> networkOnly = new LinkedHashMap<>();
    private final Map<UUID, ArrayDeque<UUID>> escrowByAnchor = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> byOwner = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> escrowOwners = new LinkedHashMap<>();
    private final Set<UUID> notified = new LinkedHashSet<>();

    OwnedPatternJournal() {}

    OwnedPatternJournal(CompoundTag tag) {

        for (Tag raw : tag.getList("entries", Tag.TAG_COMPOUND)) {
            CompoundTag entry = (CompoundTag) raw;
            if (!entry.hasUUID("task") || !entry.hasUUID("nonce")
                    || detached.containsKey(entry.getUUID("task"))
                    || !nonces.add(entry.getUUID("nonce"))) {
                malformed.add(entry.copy());
                continue;
            }
            CompoundTag restored = entry.copy();
            if (!restored.getBoolean("settled") || restored.getBoolean("moving")) {
                restored.putBoolean("unknown", true);
                restored.putString("recoveryDetail", "跨存档水位未核实");
            }
            detached.put(entry.getUUID("task"), restored);
            indexAnchor(entry.getUUID("task"), restored);
            if (entry.hasUUID("owner")) byOwner.computeIfAbsent(entry.getUUID("owner"), ignored -> new LinkedHashSet<>()).add(entry.getUUID("task"));
            if (entry.hasUUID("parent")) {
                children.computeIfAbsent(entry.getUUID("parent"), ignored -> new LinkedHashSet<>()).add(entry.getUUID("task"));
            }
        }
        for (Tag raw : tag.getList("malformed", Tag.TAG_COMPOUND)) malformed.add(raw.copy());
        for (Tag raw : tag.getList("networkOnly", Tag.TAG_COMPOUND)) addEscrow(((CompoundTag) raw).copy());
        if (tag.hasUUID("cleanCheckpoint")) {
            // 旧格式只迁移确有相同水位记录的网络。
            UUID legacy = tag.getUUID("cleanCheckpoint");
            for (CompoundTag entry : detached.values()) migrate(entry, "lifetime", legacy);
            for (CompoundTag entry : networkOnly.values()) migrate(entry, "anchor", legacy);
        }
        for (Tag raw : tag.getList("cleanNetworks", Tag.TAG_COMPOUND)) {
            CompoundTag row = (CompoundTag) raw;
            if (row.hasUUID("anchor") && row.hasUUID("checkpoint")) {
                clean.put(row.getUUID("anchor"), row.getUUID("checkpoint"));
            }
        }
    }

    private void migrate(CompoundTag entry, String key, UUID legacy) {
        if (entry.hasUUID(key) && entry.hasUUID("checkpoint") && legacy.equals(entry.getUUID("checkpoint"))) {
            clean.put(entry.getUUID(key), legacy);
        }
    }

    static OwnedPatternJournal get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                OwnedPatternJournal::new, OwnedPatternJournal::new, NAME);
    }

    boolean add(UUID task, UUID owner, UUID parent, UUID nonce,
                Supplier<CompoundTag> snapshot, Supplier<CompoundTag> receipt) {
        if (live.size() + detached.size() >= LIMIT) prune();
        if (!malformed.isEmpty() || live.size() + detached.size() >= LIMIT
                || live.containsKey(task) || detached.containsKey(task) || !nonces.add(nonce)) return false;
        live.put(task, new Live(owner, nonce, snapshot, receipt));
        byOwner.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(task);
        children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(task);
        setDirty();
        return true;
    }

    void detach(UUID task, UUID nonce) {
        Live current = live.get(task);
        if (current != null && current.nonce().equals(nonce)) {
            CompoundTag snapshot = current.snapshot().get();
            detached.put(task, snapshot);
            indexAnchor(task, snapshot);
            live.remove(task);
            setDirty();
        }
    }

    private void indexAnchor(UUID task, CompoundTag snapshot) {
        if (snapshot.hasUUID("lifetime")) {
            byAnchor.computeIfAbsent(snapshot.getUUID("lifetime"), ignored -> new LinkedHashSet<>()).add(task);
        }
    }

    private void unindexAnchor(UUID task, CompoundTag snapshot) {
        if (!snapshot.hasUUID("lifetime")) return;
        UUID anchor = snapshot.getUUID("lifetime");
        Set<UUID> tasks = byAnchor.get(anchor);
        if (tasks != null) {
            tasks.remove(task);
            if (tasks.isEmpty()) byAnchor.remove(anchor);
        }
    }

    /** 已完成的正常关闭凭据只能消费一次；失败不进行任何自动恢复。 */
    @Nullable UUID openRecovery(MinecraftServer server, UUID anchor) {
        UUID previous = clean.remove(anchor);
        if (previous == null) return accepted.get(anchor);
        if (!persist(server)) return null;
        accepted.put(anchor, previous);
        return previous;
    }

    boolean hasUnopenedCheckpoint(UUID anchor) {
        return clean.containsKey(anchor);
    }

    void sealCleanCheckpoint(MinecraftServer server, Set<UUID> anchors, UUID epoch) {
        for (UUID anchor : anchors) clean.put(anchor, epoch);
        if (!persist(server)) {
            for (UUID anchor : anchors) clean.remove(anchor, epoch);
            setDirty();
        }
    }

    @Nullable CompoundTag recoveryRecord(UUID task, UUID anchor, UUID epoch) {
        CompoundTag entry = detached.get(task);
        return entry != null && entry.hasUUID("lifetime") && anchor.equals(entry.getUUID("lifetime"))
                && entry.getBoolean("checkpointReady") && entry.hasUUID("checkpoint")
                && epoch.equals(entry.getUUID("checkpoint")) ? entry.copy() : null;
    }

    List<UUID> recoveryTasks(UUID anchor) {
        return List.copyOf(byAnchor.getOrDefault(anchor, Set.of()));
    }

    boolean reattach(UUID task, UUID owner, UUID nonce, Supplier<CompoundTag> snapshot,
                     Supplier<CompoundTag> receipt) {
        CompoundTag entry = detached.get(task);
        if (entry == null || !entry.hasUUID("nonce") || !nonce.equals(entry.getUUID("nonce"))
                || !entry.hasUUID("owner") || !owner.equals(entry.getUUID("owner")) || live.containsKey(task)) return false;
        detached.remove(task);
        unindexAnchor(task, entry);
        live.put(task, new Live(owner, nonce, snapshot, receipt));
        setDirty();
        return true;
    }

    private void prune() {
        long now = System.currentTimeMillis();
        var iterator = detached.entrySet().iterator();
        while (iterator.hasNext()) {
            CompoundTag entry = iterator.next().getValue();
            if (!entry.getBoolean("settled") || !entry.getList("held", Tag.TAG_COMPOUND).isEmpty()
                    || !entry.getList("refundItems", Tag.TAG_COMPOUND).isEmpty()
                    || !entry.getList("refundFluids", Tag.TAG_COMPOUND).isEmpty()
                    || now - entry.getLong("updated") < TERMINAL_RETENTION_MS) continue;
            nonces.remove(entry.getUUID("nonce"));
            unindexAnchor(entry.getUUID("task"), entry);
            if (entry.hasUUID("owner")) {
                Set<UUID> owned = byOwner.get(entry.getUUID("owner"));
                if (owned != null) { owned.remove(entry.getUUID("task")); if (owned.isEmpty()) byOwner.remove(entry.getUUID("owner")); }
            }
            if (entry.hasUUID("parent")) {
                Set<UUID> siblings = children.get(entry.getUUID("parent"));
                if (siblings != null) {
                    siblings.remove(entry.getUUID("task"));
                    if (siblings.isEmpty()) children.remove(entry.getUUID("parent"));
                }
            }
            iterator.remove();
            setDirty();
        }
    }

    /** 只返回计数回执，不访问或复制活任务的实际托管物。 */
    List<CompoundTag> receipts(UUID owner, UUID parent) {
        List<CompoundTag> result = new ArrayList<>();
        for (UUID task : children.getOrDefault(parent, Set.of())) {
            Live current = live.get(task);
            if (current != null) {
                if (owner.equals(current.owner())) result.add(current.receipt().get());
                continue;
            }
            CompoundTag entry = detached.get(task);
            if (entry != null && entry.hasUUID("owner") && owner.equals(entry.getUUID("owner"))) {
                CompoundTag receipt = new CompoundTag();
                receipt.putUUID("task", task);
                receipt.putInt("confirmed", entry.getInt("confirmed"));
                receipt.putInt("published", entry.getInt("published"));
                receipt.putBoolean("registered", entry.getBoolean("registered"));
                receipt.putBoolean("nativeCompleted", entry.getBoolean("nativeCompleted"));
                receipt.putBoolean("cancelled", entry.getBoolean("cancelled") || entry.getBoolean("aborted"));
                receipt.putBoolean("unknown", entry.getBoolean("unknown"));
                result.add(receipt);
            }
        }
        return List.copyOf(result);
    }

    private void addEscrow(CompoundTag receipt) {
        UUID id = receipt.hasUUID("receipt") ? receipt.getUUID("receipt") : UUID.randomUUID();
        if (networkOnly.containsKey(id)) {
            id = UUID.randomUUID();
            receipt.putBoolean("unknown", true);
        }
        receipt.putUUID("receipt", id);
        if (receipt.getBoolean("moving")) receipt.putBoolean("unknown", true);
        networkOnly.put(id, receipt);
        if (receipt.hasUUID("owner")) escrowOwners.computeIfAbsent(receipt.getUUID("owner"),
                ignored -> new LinkedHashSet<>()).add(id);
        if (!receipt.getBoolean("unknown") && !receipt.getBoolean("manual") && receipt.hasUUID("anchor")) {
            escrowByAnchor.computeIfAbsent(receipt.getUUID("anchor"), ignored -> new ArrayDeque<>()).addLast(id);
        }
    }

    void retainNetworkOnly(CompoundTag receipt) {
        addEscrow(receipt.copy());
        setDirty();
    }

    boolean hasAnchoredEscrow(UUID anchor) {
        var pending = escrowByAnchor.get(anchor);
        return pending != null && !pending.isEmpty();
    }

    /** 只读一项本 anchor 实物；未经本进程证明或正常关机凭据的条目仍封存。 */
    @Nullable CompoundTag nextEscrow(UUID anchor, UUID runtime, @Nullable UUID savedCheckpoint) {
        var pending = escrowByAnchor.get(anchor);
        if (pending == null || pending.isEmpty()) return null;
        UUID id = pending.peekFirst();
        CompoundTag entry = networkOnly.get(id);
        if (entry != null && entry.getBoolean("moving")) return null;
        if (entry == null || entry.getBoolean("unknown") || entry.getBoolean("manual") || !entry.hasUUID("anchor")
                || !anchor.equals(entry.getUUID("anchor"))
                || !(entry.hasUUID("runtime") && runtime.equals(entry.getUUID("runtime"))
                || savedCheckpoint != null && entry.hasUUID("checkpoint")
                && savedCheckpoint.equals(entry.getUUID("checkpoint")))) {
            pending.removeFirst();
            if (pending.isEmpty()) escrowByAnchor.remove(anchor);
            return null;
        }
        entry.putUUID("runtime", runtime);
        entry.putBoolean("moving", true);
        setDirty();
        return entry.copy();
    }

    /** 已确定真实保管但该身份暂不能原样写回；封存原始量，不把已知物当未知转移。 */
    void sealKnownEscrow(UUID anchor, UUID receipt, String reason) {
        CompoundTag entry = networkOnly.get(receipt);
        var pending = escrowByAnchor.get(anchor);
        if (entry == null || pending == null || !receipt.equals(pending.peekFirst()) || !entry.getBoolean("moving")) return;
        pending.removeFirst();
        if (pending.isEmpty()) escrowByAnchor.remove(anchor);
        entry.putBoolean("manual", true);
        entry.putBoolean("moving", false);
        entry.putString("detail", reason);
        setDirty();
    }

    void finishEscrow(UUID anchor, UUID receipt, int accepted, boolean unknown) {
        CompoundTag entry = networkOnly.get(receipt);
        var pending = escrowByAnchor.get(anchor);
        if (entry == null || pending == null || !receipt.equals(pending.peekFirst()) || !entry.getBoolean("moving")) return;
        pending.removeFirst();
        entry.putBoolean("moving", false);
        if (unknown || accepted < 0 || accepted > entry.getInt("amount")) {
            entry.putBoolean("unknown", true);
        } else if (accepted == entry.getInt("amount")) {
            networkOnly.remove(receipt);
            if (entry.hasUUID("owner")) escrowOwners.computeIfPresent(entry.getUUID("owner"), (owner, ids) -> {
                ids.remove(receipt);
                return ids.isEmpty() ? null : ids;
            });
        } else {
            entry.putInt("amount", entry.getInt("amount") - accepted);
            pending.addLast(receipt);
        }
        if (pending.isEmpty()) escrowByAnchor.remove(anchor);
        setDirty();
    }

    void checkpointEscrow(UUID anchor, UUID runtime, UUID checkpoint) {
        var pending = escrowByAnchor.get(anchor);
        if (pending == null) return;
        for (UUID receipt : pending) {
            CompoundTag entry = networkOnly.get(receipt);
            if (entry != null && !entry.getBoolean("unknown") && !entry.getBoolean("moving") && entry.hasUUID("runtime")
                    && (runtime.equals(entry.getUUID("runtime")) || entry.hasUUID("checkpoint")
                    && entry.getUUID("checkpoint").equals(accepted.get(anchor)))) entry.putUUID("checkpoint", checkpoint);
        }
        setDirty();
    }

    int pendingNotice(UUID owner) {
        if (notified.contains(owner)) return 0;
        int count = 0;
        for (UUID id : escrowOwners.getOrDefault(owner, Set.of())) {
            var receipt = networkOnly.get(id);
            if (receipt == null) continue;
            // 尚未首次加载原网的正常停服托管可自动恢复，不提前提示手动处理。
            if (!receipt.getBoolean("unknown") && !receipt.getBoolean("manual") && receipt.hasUUID("anchor")
                    && receipt.hasUUID("checkpoint") && receipt.getUUID("checkpoint").equals(clean.get(receipt.getUUID("anchor")))) continue;
            count++;
        }
        for (UUID child : byOwner.getOrDefault(owner, Set.of())) {
            Live current = live.get(child);
            if (current != null) {
                CompoundTag receipt = current.receipt().get();
                if (receipt.getBoolean("unknown") || receipt.getBoolean("refundPending")) count++;
            } else {
                CompoundTag saved = detached.get(child);
                if (saved != null && saved.hasUUID("lifetime") && saved.getBoolean("checkpointReady")
                        && saved.hasUUID("checkpoint") && saved.getUUID("checkpoint").equals(clean.get(saved.getUUID("lifetime")))) continue;
                if (saved != null && (saved.getBoolean("unknown") || !saved.getBoolean("settled"))) count++;
            }
        }
        if (count > 0) notified.add(owner);
        return count;
    }

    /** 独立文件先验证再换名；并不承诺与原生盘和世界区块的跨文件原子性。 */
    boolean persist(MinecraftServer server) {
        setDirty();
        VerifiedDataWriter.save(this, server.getWorldPath(LevelResource.ROOT)
                .resolve("data").resolve(NAME + ".dat").toFile());
        return !isDirty();
    }

    @Override public CompoundTag save(CompoundTag tag) {
        ListTag entries = new ListTag();
        detached.values().forEach(entry -> entries.add(entry.copy()));
        live.values().forEach(entry -> entries.add(entry.snapshot().get()));
        tag.put("entries", entries);
        tag.put("malformed", malformed.copy());
        ListTag escrow = new ListTag();
        networkOnly.values().forEach(entry -> escrow.add(entry.copy()));
        tag.put("networkOnly", escrow);
        ListTag checkpoints = new ListTag();
        clean.forEach((anchor, epoch) -> {
            CompoundTag row = new CompoundTag();
            row.putUUID("anchor", anchor);
            row.putUUID("checkpoint", epoch);
            checkpoints.add(row);
        });
        tag.put("cleanNetworks", checkpoints);
        return tag;
    }
}
