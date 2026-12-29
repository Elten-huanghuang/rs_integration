package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternCheckpoint;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import javax.annotation.Nullable;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/** 归属意图和实际托管回执。不是独立库存账户；恢复的实物默认待核对。 */
final class OwnedPatternJournal extends SavedData {
    private static final String NAME = "rs_integration_owned_patterns";
    private static final int LIMIT = 2048;
    // 确认租约过期后才允许压缩已结算且无实物的旧 nonce。
    private static final long TERMINAL_RETENTION_MS = 120_000L;
    private static final int PRUNE_BUDGET = 32;
    /** 活记录通过所属任务提供保存及回执视图；失联冻结后必须转存纯 NBT。 */
    private record Live(UUID owner, UUID nonce, Supplier<CompoundTag> snapshot, Supplier<CompoundTag> receipt) {}
    private final Map<UUID, CompoundTag> detached = new LinkedHashMap<>();
    private record Terminal(UUID task, long updated) {}
    // 只索引可退休的终态；不让大量未结算或人工核查记录参与每次清理。
    private final TreeSet<Terminal> terminals = new TreeSet<>(
            Comparator.comparingLong(Terminal::updated).thenComparing(Terminal::task));
    private final Map<UUID, Live> live = new LinkedHashMap<>();
    private final Set<UUID> nonces = new LinkedHashSet<>();
    private final Map<UUID, Set<UUID>> children = new LinkedHashMap<>();
    private final Map<UUID, Set<UUID>> byAnchor = new LinkedHashMap<>();
    private final Map<UUID, UUID> clean = new LinkedHashMap<>();
    private final Map<UUID, UUID> accepted = new LinkedHashMap<>();
    private final Map<UUID, List<PatternCheckpoint>> cleanUnified = new LinkedHashMap<>();
    private final Map<UUID, List<PatternCheckpoint>> acceptedUnified = new LinkedHashMap<>();
    // 坏的水位只禁止该网络恢复；原始证据留档，不能阻止其它网络的正常任务。
    private final ListTag rejectedUnifiedCheckpoints = new ListTag();
    static final int MAX_UNIFIED_DISKS_PER_ANCHOR = 4096;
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
            indexTerminal(entry.getUUID("task"), restored);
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
        for (Tag raw : tag.getList("rejectedUnifiedCheckpoints", Tag.TAG_COMPOUND)) {
            rejectedUnifiedCheckpoints.add(raw.copy());
        }
        // 兼容旧仅含 RS 水位的记录；新记录的归墟凭据无法解析时，绝不能降级为旧格式。
        var explicit = new LinkedHashSet<UUID>();
        for (Tag raw : tag.getList("cleanNetworks", Tag.TAG_COMPOUND)) {
            CompoundTag row = (CompoundTag) raw;
            if (!row.hasUUID("anchor")) {
                rejectedUnifiedCheckpoints.add(row.copy());
                continue;
            }
            UUID anchor = row.getUUID("anchor");
            try {
                // 先登记网络再检查水位，损坏行不能让同网的另一行或旧格式凭据继续授权。
                if (!explicit.add(anchor)) throw new IllegalArgumentException("重复网络水位");
                if (!row.hasUUID("checkpoint")) throw new IllegalArgumentException("网络水位缺失");
                List<PatternCheckpoint> proofs = readUnifiedProofs(row);
                clean.put(anchor, row.getUUID("checkpoint"));
                if (!proofs.isEmpty()) cleanUnified.put(anchor, proofs);
            } catch (IllegalArgumentException invalid) {
                clean.remove(anchor);
                cleanUnified.remove(anchor);
                rejectedUnifiedCheckpoints.add(row.copy());
            }
        }
    }

    private static List<PatternCheckpoint> readUnifiedProofs(CompoundTag row) {
        if (!row.contains("unifiedDisks") && !row.contains("unifiedRequired")
                && !row.contains("unifiedDiskCount")) return List.of();
        if (!row.contains("unifiedRequired", Tag.TAG_BYTE) || !row.getBoolean("unifiedRequired")
                || !row.contains("unifiedDisks", Tag.TAG_LIST)) {
            throw new IllegalArgumentException("归墟盘水位缺失");
        }
        ListTag saved = row.getList("unifiedDisks", Tag.TAG_COMPOUND);
        if (saved.isEmpty() || saved.size() > MAX_UNIFIED_DISKS_PER_ANCHOR
                || !row.contains("unifiedDiskCount", Tag.TAG_INT) || row.getInt("unifiedDiskCount") != saved.size()) {
            throw new IllegalArgumentException("归墟盘水位大小非法");
        }
        List<PatternCheckpoint> proofs = new ArrayList<>(saved.size());
        var disks = new LinkedHashSet<PatternDisk>();
        for (Tag raw : saved) {
            CompoundTag disk = (CompoundTag) raw;
            if (!disk.hasUUID("world") || !disk.hasUUID("disk")) throw new IllegalArgumentException("归墟盘身份缺失");
            PatternDisk identity = new PatternDisk(disk.getUUID("world"), disk.getUUID("disk"));
            if (!disks.add(identity)) throw new IllegalArgumentException("归墟盘水位重复");
            proofs.add(new PatternCheckpoint(identity, disk.getString("manifest")));
        }
        return List.copyOf(proofs);
    }

    private static void putUnifiedProofs(CompoundTag row, List<PatternCheckpoint> proofs) {
        if (proofs == null || proofs.isEmpty()) return;
        row.putBoolean("unifiedRequired", true);
        row.putInt("unifiedDiskCount", proofs.size());
        ListTag disks = new ListTag();
        for (PatternCheckpoint proof : proofs) {
            CompoundTag disk = new CompoundTag();
            disk.putUUID("world", proof.disk().world()); disk.putUUID("disk", proof.disk().disk());
            disk.putString("manifest", proof.manifestHash());
            disks.add(disk);
        }
        row.put("unifiedDisks", disks);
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
        prune();
        if (!malformed.isEmpty() || live.size() + detached.size() >= LIMIT
                || live.containsKey(task) || detached.containsKey(task) || !nonces.add(nonce)) return false;
        live.put(task, new Live(owner, nonce, snapshot, receipt));
        byOwner.computeIfAbsent(owner, ignored -> new LinkedHashSet<>()).add(task);
        children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(task);
        setDirty();
        return true;
    }

    boolean detach(UUID task, UUID nonce) {
        Live current = live.get(task);
        if (current == null || !current.nonce().equals(nonce)) return false;
        CompoundTag snapshot = current.snapshot().get();
        detached.put(task, snapshot);
        indexTerminal(task, snapshot);
        indexAnchor(task, snapshot);
        live.remove(task);
        setDirty();
        return true;
    }

    /** 仅允许同一 nonce 更新 UNKNOWN 封存证据，不重建活任务或库存归属。 */
    void refreshFrozen(UUID task, UUID nonce, Supplier<CompoundTag> snapshot) {
        CompoundTag previous = detached.get(task);
        if (previous == null || !previous.getBoolean("unknown") || !nonce.equals(previous.getUUID("nonce"))) return;
        CompoundTag replacement = snapshot.get();
        if (!replacement.getBoolean("unknown")) return;
        for (String key : List.of("task", "nonce", "owner", "parent", "lifetime", "network")) {
            if (!Objects.equals(previous.get(key), replacement.get(key))) return;
        }
        // 第一次冻结的原生快照及首次真实来源回执不得被后续的父单状态覆盖。
        for (String key : List.of("nativeEvidence", "sourceEvidence")) {
            if (previous.contains(key) && !Objects.equals(previous.get(key), replacement.get(key))) return;
        }
        detached.put(task, replacement);
        setDirty();
    }

    private static boolean prunable(CompoundTag entry) {
        return entry.getBoolean("settled") && !entry.getBoolean("unknown") && !entry.getBoolean("moving")
                && !entry.getBoolean("refundManual") && entry.contains("updated", Tag.TAG_LONG)
                && entry.getLong("updated") > 0L && emptyReceipts(entry, "held")
                && emptyReceipts(entry, "refundItems") && emptyReceipts(entry, "refundFluids");
    }

    private static boolean emptyReceipts(CompoundTag entry, String key) {
        Tag receipts = entry.get(key);
        // 损坏或非预期的实物字段不能等价为无实物。
        return receipts == null || receipts instanceof ListTag list && list.isEmpty();
    }

    private void indexTerminal(UUID task, CompoundTag snapshot) {
        if (prunable(snapshot)) terminals.add(new Terminal(task, snapshot.getLong("updated")));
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
        List<PatternCheckpoint> proofs = cleanUnified.remove(anchor);
        if (previous == null) return accepted.get(anchor);
        // 先一次性消费水位；若当前独立归墟盘回退/损坏，旧凭据不能被再次利用。
        if (!persist(server)) return null;
        if (proofs != null && !UnifiedDiskManager.verifyPatternCheckpoints(server, proofs)) {
            CompoundTag rejected = new CompoundTag();
            rejected.putUUID("anchor", anchor); rejected.putUUID("checkpoint", previous);
            putUnifiedProofs(rejected, proofs);
            rejectedUnifiedCheckpoints.add(rejected);
            persist(server);
            return null;
        }
        accepted.put(anchor, previous);
        if (proofs != null) acceptedUnified.put(anchor, proofs);
        return previous;
    }

    /** 原生实际网络文件的水位不一致时，不能在随后的正常关闭重新授权旧专属托管。 */
    @Nullable UUID openRecovery(MinecraftServer server, UUID anchor, @Nullable UUID nativeEpoch) {
        UUID epoch = openRecovery(server, anchor);
        if (epoch == null || epoch.equals(nativeEpoch)) return epoch;
        accepted.remove(anchor, epoch);
        List<PatternCheckpoint> proofs = acceptedUnified.remove(anchor);
        if (proofs != null) {
            CompoundTag rejected = new CompoundTag();
            rejected.putUUID("anchor", anchor); rejected.putUUID("checkpoint", epoch);
            putUnifiedProofs(rejected, proofs);
            rejectedUnifiedCheckpoints.add(rejected);
            persist(server);
        }
        return null;
    }

    boolean hasUnopenedCheckpoint(UUID anchor) {
        return clean.containsKey(anchor);
    }

    List<PatternCheckpoint> acceptedUnifiedCheckpoints(UUID anchor) {
        return acceptedUnified.getOrDefault(anchor, List.of());
    }

    void sealCleanCheckpoint(MinecraftServer server, Set<UUID> anchors, UUID epoch) {
        sealCleanCheckpoint(server, anchors, epoch, Map.of());
    }

    void sealCleanCheckpoint(MinecraftServer server, Set<UUID> anchors, UUID epoch,
                             Map<UUID, List<PatternCheckpoint>> unifiedProofs) {
        for (UUID anchor : anchors) {
            clean.put(anchor, epoch);
            List<PatternCheckpoint> proofs = unifiedProofs.getOrDefault(anchor, List.of());
            if (proofs.isEmpty()) cleanUnified.remove(anchor);
            else cleanUnified.put(anchor, List.copyOf(proofs));
        }
        if (!persist(server)) {
            for (UUID anchor : anchors) {
                clean.remove(anchor, epoch);
                cleanUnified.remove(anchor);
            }
            setDirty();
        }
    }

    @Nullable CompoundTag recoveryRecord(UUID task, UUID anchor, UUID epoch) {
        CompoundTag entry = detached.get(task);
        return entry != null && entry.hasUUID("lifetime") && anchor.equals(entry.getUUID("lifetime"))
                && entry.getBoolean("checkpointReady") && entry.hasUUID("checkpoint")
                && epoch.equals(entry.getUUID("checkpoint"))
                && (!entry.getBoolean("checkpointUnifiedRequired") || epoch.equals(accepted.get(anchor))
                && !acceptedUnifiedCheckpoints(anchor).isEmpty())
                ? entry.copy() : null;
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
        terminals.remove(new Terminal(task, entry.getLong("updated")));
        unindexAnchor(task, entry);
        live.put(task, new Live(owner, nonce, snapshot, receipt));
        setDirty();
        return true;
    }

    private void prune() {
        if (terminals.isEmpty()) return;
        long cutoff = System.currentTimeMillis() - TERMINAL_RETENTION_MS;
        for (int i = 0; i < PRUNE_BUDGET && !terminals.isEmpty() && terminals.first().updated() <= cutoff; i++) {
            Terminal terminal = terminals.pollFirst();
            CompoundTag entry = detached.get(terminal.task());
            if (entry == null || !prunable(entry) || entry.getLong("updated") != terminal.updated()) continue;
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
            detached.remove(terminal.task());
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
                && savedCheckpoint.equals(entry.getUUID("checkpoint"))
                && (!entry.getBoolean("checkpointUnifiedRequired") || savedCheckpoint.equals(accepted.get(anchor))
                && !acceptedUnifiedCheckpoints(anchor).isEmpty()))) {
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
        checkpointEscrow(anchor, runtime, checkpoint, false);
    }

    void checkpointEscrow(UUID anchor, UUID runtime, UUID checkpoint, boolean requiresUnified) {
        var pending = escrowByAnchor.get(anchor);
        if (pending == null) return;
        for (UUID receipt : pending) {
            CompoundTag entry = networkOnly.get(receipt);
            if (entry != null && !entry.getBoolean("unknown") && !entry.getBoolean("moving") && entry.hasUUID("runtime")
                    && (runtime.equals(entry.getUUID("runtime")) || entry.hasUUID("checkpoint")
                    && entry.getUUID("checkpoint").equals(accepted.get(anchor))
                    && (!entry.getBoolean("checkpointUnifiedRequired") || !acceptedUnifiedCheckpoints(anchor).isEmpty()))) {
                entry.putUUID("checkpoint", checkpoint);
                entry.putBoolean("checkpointUnifiedRequired", requiresUnified);
            }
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
        prune();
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
            putUnifiedProofs(row, cleanUnified.get(anchor));
            checkpoints.add(row);
        });
        tag.put("cleanNetworks", checkpoints);
        if (!rejectedUnifiedCheckpoints.isEmpty()) tag.put("rejectedUnifiedCheckpoints", rejectedUnifiedCheckpoints.copy());
        return tag;
    }
}
