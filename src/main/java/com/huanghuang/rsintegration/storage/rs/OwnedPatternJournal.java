package com.huanghuang.rsintegration.storage.rs;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;

import java.util.ArrayList;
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
    private final ListTag malformed = new ListTag();
    private final ListTag networkOnly = new ListTag();

    OwnedPatternJournal() {}

    private OwnedPatternJournal(CompoundTag tag) {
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
            if (entry.hasUUID("parent")) {
                children.computeIfAbsent(entry.getUUID("parent"), ignored -> new LinkedHashSet<>()).add(entry.getUUID("task"));
            }
        }
        for (Tag raw : tag.getList("malformed", Tag.TAG_COMPOUND)) malformed.add(raw.copy());
        for (Tag raw : tag.getList("networkOnly", Tag.TAG_COMPOUND)) networkOnly.add(raw.copy());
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
        children.computeIfAbsent(parent, ignored -> new LinkedHashSet<>()).add(task);
        setDirty();
        return true;
    }

    void detach(UUID task, UUID nonce) {
        Live current = live.get(task);
        if (current != null && current.nonce().equals(nonce)) {
            CompoundTag snapshot = current.snapshot().get();
            detached.put(task, snapshot);
            live.remove(task);
            setDirty();
        }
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

    void retainNetworkOnly(CompoundTag receipt) {
        networkOnly.add(receipt.copy());
        setDirty();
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
        tag.put("networkOnly", networkOnly.copy());
        return tag;
    }
}
