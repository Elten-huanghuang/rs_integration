package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskSummary;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable.DuplicateRepair;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore.Limits;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Manifest;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Saved;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternCheckpoint;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.refinedmods.refinedstorage.apiimpl.API;
import net.minecraft.ChatFormatting;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import javax.annotation.Nullable;

/** 每服务器一个管理器；只有一份冻结快照在后台保存，队列不会无限增长。 */
public final class UnifiedDiskManager implements UnifiedDiskHost {
    static {
        registerItemHooks();
    }

    public static void registerItemHooks() {
        UnifiedDiskItem.registerDiskInitializer((item, stack, level, owner) -> {
            UnifiedDiskManager manager = get(level);
            if (!manager.enabled()) return false;
            try {
                UnifiedDiskRoot root = manager.create(owner);
                com.refinedmods.refinedstorage.apiimpl.API.instance().getStorageDiskManager(level).set(root.id(), root);
                com.refinedmods.refinedstorage.apiimpl.API.instance().getStorageDiskManager(level).markForSaving();
                item.setIdentity(stack, root.id(), manager.worldId());
                return true;
            } catch (IOException e) {
                LOGGER.error("[RSI] 统一盘初始化失败，保留未初始化物品", e);
                return false;
            }
        });
    }

    @Override
    @Nullable
    public UnifiedDiskCore core(UUID id) {
        Entry e = entry(id);
        return e == null ? null : e.core;
    }
    private static final Logger LOGGER = LogManager.getLogger(UnifiedDiskManager.class);
    private static final Map<MinecraftServer, UnifiedDiskManager> SERVERS = new IdentityHashMap<>();
    /** 只保留本次样板关闭涉及的盘身份；归墟管理器先销毁时仍能拒绝最后保存失败的旧水位。 */
    private static final class PatternStopWitness {
        final Set<PatternDisk> watched;
        final Set<PatternDisk> rejected = new HashSet<>();
        boolean finished;
        PatternStopWitness(Set<PatternDisk> disks) { watched = Set.copyOf(disks); }
    }
    private static final Map<MinecraftServer, PatternStopWitness> PATTERN_STOP = new IdentityHashMap<>();
    public static final class Entry {
        public final UUID id;
        public UnifiedDiskCore core;
        public Manifest manifest;
        public String error;
        private boolean recoveredCheckpoint;
        private UnifiedDiskFailure failure;
        private UnifiedDiskSummary summary;
        Entry(UUID id) { this.id = id; }
    }
    private record Pending(Entry entry, Snapshot snapshot, CompletableFuture<Saved> result) {}
    private final MinecraftServer server;
    private final DiskFileStore files;
    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "RSI unified disk writer");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<UUID, Entry> entries = new HashMap<>();
    private final Map<UUID, Integer> tooltipRequests = new HashMap<>();
    private final Map<UUID, Set<UUID>> failureNotifications = new HashMap<>();
    private final UnifiedMountCoordinator mounts = new UnifiedMountCoordinator();
    private Pending pending;
    private int activeBackups;
    private CompletableFuture<Void> backupsFinished = CompletableFuture.completedFuture(null);
    private final UUID worldId;
    private final boolean enabled;
    private final String identityError;
    private final UnifiedDiskFailure identityFailure;

    private UnifiedDiskManager(MinecraftServer server) {
        this.server = server;
        files = new DiskFileStore(server.getWorldPath(LevelResource.ROOT).resolve("data/rs_integration/unified_disks"));
        UUID identity = null;
        String failure = null;
        UnifiedDiskFailure diagnostic = null;
        try { identity = files.worldIdentity(); }
        catch (IOException e) {
            failure = e.getMessage(); diagnostic = UnifiedDiskFailure.from(e);
            LOGGER.error("[RSI] 统一盘世界身份不可用，禁用挂载并保留全部文件", e);
        }
        worldId = identity; identityError = failure;
        identityFailure = diagnostic;
        enabled = identity != null && RSStorageConfig.enabled(RSStorageConfig.UNIFIED_DISK);
    }

    public static UnifiedDiskManager get(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (!server.isSameThread()) throw new IllegalStateException("统一盘管理器必须在服务器主线程访问");
        return SERVERS.computeIfAbsent(server, UnifiedDiskManager::new);
    }

    public static UnifiedDiskManager existing(MinecraftServer server) { return SERVERS.get(server); }
    public UUID worldId() { return worldId; }
    public boolean enabled() { return enabled; }

    /** 原生样板源只接受当前管理器持有的同一核心，绝不借此入口加载库存或改变挂载。 */
    boolean ownsPatternCore(UnifiedDiskCore core) {
        if (!enabled || core == null || !worldId.equals(core.worldId)) return false;
        Entry entry = entries.get(core.diskId);
        return entry != null && entry.core == core && entry.error == null;
    }

    /** 已有真实归墟核心的薄标识。调用方还必须独立验证当前实际物理挂载。 */
    public boolean ownsPatternDisk(PatternDisk disk) {
        if (!enabled || !worldId.equals(disk.world())) return false;
        Entry entry = entries.get(disk.disk());
        return entry != null && entry.error == null && entry.core != null
                && disk.world().equals(entry.core.worldId) && disk.disk().equals(entry.core.diskId);
    }
    public UnifiedMountCoordinator mounts() { return mounts; }
    public Map<UUID, Entry> entries() { return Collections.unmodifiableMap(entries); }

    /** 只暂停文件提交，游戏中的存取继续更新内存；备份线程关闭凭据即可解除暂停。 */
    public final class BackupLease implements AutoCloseable {
        private boolean closed;

        private BackupLease() {}

        public void prepareFiles() throws IOException { files.prepareBackup(); }

        @Override public void close() {
            synchronized (UnifiedDiskManager.this) {
                if (closed) return;
                closed = true;
                if (--activeBackups == 0) backupsFinished.complete(null);
            }
        }
    }

    public synchronized BackupLease beginBackup() throws IOException {
        if (!server.isSameThread()) throw new IllegalStateException("备份检查点必须在服务器主线程冻结");
        if (identityError != null) throw new IOException(identityError);
        if (activeBackups == 0) {
            flush();
            for (Entry entry : entries.values()) {
                if (needsSave(entry)) throw new IOException("统一盘保存失败，不能创建不完整备份: " + entry.id);
            }
            backupsFinished = new CompletableFuture<>();
        }
        activeBackups++;
        return new BackupLease();
    }

    private synchronized boolean backingUp() { return activeBackups > 0; }

    private boolean needsSave(Entry entry) {
        return entry.core != null && (entry.recoveredCheckpoint || entry.core.dirty()
                || !entry.manifest.limits().equals(entry.core.limits));
    }

    public List<UUID> savedDiskIds() throws IOException {
        if (identityError != null) throw new IOException(identityError);
        return files.savedDiskIds();
    }

    /** 找回原库存的物理凭据；不创建空库存、不更换 UUID、不复制库存。 */
    public void restoreIdentity(UUID id, ItemStack replacement) throws IOException {
        if (!enabled()) throw new IOException("统一盘已关闭或世界身份不可用");
        if (!(replacement.getItem() instanceof UnifiedDiskItem item) || replacement.getCount() != 1
                || replacement.hasTag()) throw new IOException("找回必须使用新的空白归墟盘");
        Entry known = entry(id);
        if (known.core == null) throw new IOException("原库存不可用：" + known.error);
        if (!id.equals(known.core.diskId) || !worldId().equals(known.core.worldId)) {
            throw new IOException("原库存身份不匹配");
        }
        item.setIdentity(replacement, id, worldId());
    }

    public boolean allowTooltipRequest(UUID player) {
        int tick = server.getTickCount();
        Integer previous = tooltipRequests.get(player);
        if (previous != null && tick - previous < 10) return false;
        tooltipRequests.put(player, tick);
        return true;
    }

    public void forgetTooltipPlayer(UUID player) {
        tooltipRequests.remove(player);
        for (Set<UUID> notified : failureNotifications.values()) notified.remove(player);
    }

    public UnifiedDiskFailure failure(UUID id) {
        if (identityFailure != null) return identityFailure;
        if (!enabled()) return UnifiedDiskFailure.disabled();
        Entry known = entries.get(id);
        return known == null ? entry(id).failure : known.failure;
    }

    /** 每次登录、每张盘只提醒一次；离线拥有者在后续 tick 中补发。 */
    public void notifyFailure(UUID id, UUID recipient) {
        if (id == null || recipient == null) return;
        UnifiedDiskFailure failure = failure(id);
        if (failure == null) return;
        if (failureNotifications.getOrDefault(id, Set.of()).contains(recipient)) return;
        ServerPlayer player = server.getPlayerList().getPlayer(recipient);
        if (player == null) return;
        Entry entry = entries.get(id);
        boolean quarantined = identityFailure == null && enabled() && entry != null && entry.error == null;
        var severity = quarantined ? RsiChatNotifier.Level.WARN : RsiChatNotifier.Level.ERROR;
        if (RsiChatNotifier.sendFormatted(player,
                RsiChatNotifier.formatBody(severity, quarantined
                        ? "rsi.unified_disk.quarantine.notice" : "rsi.unified_disk.failure.notice", id.toString())
                        .withStyle(ChatFormatting.BOLD),
                failure.reason().copy().withStyle(severity.color()),
                failure.action().copy().withStyle(RsiChatNotifier.Level.WARN.color()),
                RsiChatNotifier.formatBody(RsiChatNotifier.Level.INFO, quarantined
                        ? "item.rs_integration.unified_storage_disk.failure.quarantine_preserved"
                        : "item.rs_integration.unified_storage_disk.failure.preserved"))) {
            failureNotifications.computeIfAbsent(id, ignored -> new HashSet<>()).add(recipient);
        }
    }

    public UnifiedDiskSummary summary(UUID id) {
        Entry known = entries.get(id);
        if (known != null && known.core == null && known.error == null && known.summary != null) return known.summary;
        Entry entry = entry(id);
        if (entry.core == null) return null;
        entry.summary = UnifiedDiskSummary.from(entry.core);
        return entry.summary;
    }

    public Entry entry(UUID id) {
        Entry entry = entries.computeIfAbsent(id, Entry::new);
        if (identityError != null) { entry.error = identityError; entry.failure = identityFailure; return entry; }
        if (entry.core != null || entry.error != null) return entry;
        try {
            var checkpoint = files.loadCheckpoint(worldId, id,
                    RSStorageConfig.diskLimit(RSStorageConfig.DISK_ITEM_ENTRIES),
                    RSStorageConfig.diskLimit(RSStorageConfig.DISK_FLUID_ENTRIES));
            entry.manifest = checkpoint.manifest();
            entry.recoveredCheckpoint = checkpoint.recovered();
            UnifiedDiskCore loaded = checkpoint.core();
            if (!entry.manifest.limits().equals(loaded.limits) && !backingUp()) {
                // 先原子提交容量描述，再对外开放扩容库存；复用原页，不复制库存。
                entry.manifest = files.save(Snapshot.freeze(loaded), entry.manifest, entry.recoveredCheckpoint).manifest();
                entry.recoveredCheckpoint = false;
            }
            entry.core = loaded;
            logDuplicateRepairs(id, loaded);
            entry.failure = UnifiedDiskFailure.quarantined(loaded);
            if (entry.failure != null) {
                LOGGER.warn("[RSI] 统一盘 {} 已隔离 {} 项缺失或不兼容物品、{} 项缺失或不兼容流体，正常库存仍可使用",
                        id, loaded.items.quarantinedSize(), loaded.fluids.quarantinedSize());
                LOGGER.warn("[RSI] 隔离物品注册名（最多 16 项）: {}；隔离流体注册名（最多 16 项）: {}",
                        loaded.items.quarantinedIds().stream().limit(16).toList(),
                        loaded.fluids.quarantinedIds().stream().limit(16).toList());
            }
        } catch (Exception e) {
            if (entry.manifest == null) {
                // 清单可能仍可读；保留盘主身份供故障通知使用。
                try { entry.manifest = files.manifest(id); }
                catch (IOException ignored) { }
            }
            entry.error = e.getMessage();
            entry.failure = UnifiedDiskFailure.from(e);
            entry.summary = null;
            LOGGER.error("[RSI] 统一盘 {} 不可用，保留原始文件，拒绝创建空库存", id, e);
        }
        return entry;
    }

    private void logDuplicateRepairs(UUID id, UnifiedDiskCore core) {
        List<DuplicateRepair> repairs = Stream.concat(core.items.duplicateRepairs().stream(),
                core.fluids.duplicateRepairs().stream()).toList();
        if (repairs.isEmpty()) return;
        LOGGER.warn("[RSI] 统一盘 {} 已自动合并 {} 条重复资源记录，库存数量和原始文件均已保留",
                id, repairs.size());
        repairs.stream().limit(16).forEach(repair -> LOGGER.warn(
                "[RSI] 重复资源已合并: kind={} resource={} keptSlot={} mergedSlot={}",
                repair.kind(), repair.resource(), repair.keptSlot(), repair.mergedSlot()));
    }

    public UnifiedDiskRoot create(UUID owner) throws IOException {
        if (!enabled) throw new IOException("统一盘已关闭");
        if (backingUp()) throw new IOException("正在备份存档，请稍后初始化统一盘");
        UUID id = UUID.randomUUID();
        Limits limits = new Limits(RSStorageConfig.diskLimit(RSStorageConfig.DISK_ITEM_ENTRIES),
                RSStorageConfig.diskLimit(RSStorageConfig.DISK_FLUID_ENTRIES),
                RSStorageConfig.diskLimit(RSStorageConfig.DISK_ENTRY_BYTES),
                RSStorageConfig.diskLimit(RSStorageConfig.DISK_PAYLOAD_BYTES));
        UnifiedDiskCore core = new UnifiedDiskCore(worldId, id, owner, limits);
        Saved saved = files.save(Snapshot.freeze(core), null);
        Entry entry = new Entry(id);
        entry.core = core;
        entry.manifest = saved.manifest();
        entries.put(id, entry);
        return new UnifiedDiskRoot(this, id, worldId, owner);
    }

    public UnifiedDiskRoot resolve(ItemStack stack, ServerLevel level) {
        if (!enabled || !(stack.getItem() instanceof UnifiedDiskItem item) || !item.isValid(stack)
                || stack.getTag().getInt("Format") != 1 || !worldId.equals(item.worldId(stack))) return null;
        UUID id = item.getId(stack);
        var disk = API.instance().getStorageDiskManager(level).get(id);
        if (disk instanceof UnifiedDiskRoot root) {
            return root.compatible() && id.equals(root.id()) && worldId.equals(root.worldId()) ? root : null;
        }
        if (disk != null) {
            LOGGER.warn("[RSI] 统一盘 {} 在 RS 管理器中存在错误类型代理: {}", id, disk.getFactoryId());
            return null;
        }
        Entry entry = entry(id);
        if (entry.core == null) return null;
        UnifiedDiskRoot root = new UnifiedDiskRoot(this, id, worldId, entry.core.owner);
        API.instance().getStorageDiskManager(level).set(id, root);
        API.instance().getStorageDiskManager(level).markForSaving();
        return root;
    }

    public void tick() {
        mounts.sweep();
        if (server.getTickCount() % 100 == 0) {
            for (Entry entry : entries.values()) {
                if (entry.failure != null && entry.manifest != null) notifyFailure(entry.id, entry.manifest.owner());
            }
        }
        if (pending != null && pending.result.isDone()) finish();
        if (!backingUp() && pending == null && server.getTickCount() % 100 == 0) {
            for (Entry entry : entries.values()) {
                if (needsSave(entry)) { schedule(entry); break; }
            }
        }
        // 非挂载的干净核心可逐出；UUID 代理及磁盘文件继续保留。
        if (server.getTickCount() % 1200 == 0) {
            for (Entry entry : entries.values()) {
                if (entry.core != null && !needsSave(entry) && !mounts.mounted(entry.id)
                        && (pending == null || pending.entry != entry)) {
                    entry.summary = UnifiedDiskSummary.from(entry.core);
                    entry.core = null;
                }
            }
        }
    }

    private void schedule(Entry entry) {
        Snapshot snapshot = Snapshot.freeze(entry.core);
        Manifest previous = entry.manifest;
        boolean recovered = entry.recoveredCheckpoint;
        pending = new Pending(entry, snapshot, CompletableFuture.supplyAsync(() -> {
            try { return files.save(snapshot, previous, recovered); }
            catch (IOException e) { throw new IllegalStateException(e); }
        }, writer));
    }

    private void finish() {
        Pending completed = pending;
        pending = null;
        try {
            Saved saved = completed.result.join();
            completed.entry.manifest = saved.manifest();
            completed.entry.recoveredCheckpoint = false;
            completed.entry.core.items.acknowledge(completed.snapshot.items());
            completed.entry.core.fluids.acknowledge(completed.snapshot.fluids());
            completed.entry.core.acknowledgeMagic(completed.snapshot.coreMagic());
            completed.entry.core.acknowledgeEssentia(completed.snapshot.essentia());
        } catch (RuntimeException e) {
            LOGGER.error("[RSI] 统一盘 {} 保存失败，保留 dirty 与旧检查点，等待重试", completed.entry.id, e);
        }
    }

    public void flush() {
        if (backingUp()) return;
        if (pending != null) finish();
        for (Entry entry : entries.values()) {
            if (needsSave(entry)) { schedule(entry); finish(); }
        }
    }

    /**
     * 父图终止后、正常关闭水位冻结前，仅提交实际涉及的归墟盘。失败的盘不返回凭据；
     * 即使稍后通常的 Level.Save/ServerStopped 再保存，也不得据此补造旧水位。
     */
    public static Map<PatternDisk, PatternCheckpoint> capturePatternCheckpoints(
            MinecraftServer server, Set<PatternDisk> disks) {
        PATTERN_STOP.remove(server);
        UnifiedDiskManager manager = existing(server);
        if (disks.isEmpty() || manager == null || !server.isSameThread() || manager.backingUp()) return Map.of();
        if (manager.pending != null) manager.finish();
        Map<PatternDisk, PatternCheckpoint> result = new HashMap<>();
        for (PatternDisk disk : disks) {
            Entry entry = manager.entries.get(disk.disk());
            // 已拔出的干净盘仍可验证旧持久身份；不可重新加载成另一份库存。
            if (!manager.enabled || !manager.worldId.equals(disk.world()) || entry == null
                    || entry.error != null || entry.manifest == null) continue;
            try {
                if (manager.needsSave(entry)) {
                    manager.schedule(entry);
                    manager.finish();
                }
                if (entry.recoveredCheckpoint || manager.needsSave(entry)) continue;
                result.put(disk, manager.files.capturePatternCheckpoint(disk, entry.manifest));
            } catch (IOException | RuntimeException failure) {
                LOGGER.warn("[RSI] 归墟盘 {} 样板正常关闭水位未核验，保留托管证据", disk.disk(), failure);
            }
        }
        if (!result.isEmpty()) PATTERN_STOP.put(server, new PatternStopWitness(result.keySet()));
        return Map.copyOf(result);
    }

    /**
     * 关闭的最终检查和重启验证都直接读取 current 并校验内容地址；
     * 不依赖归墟管理器的 ServerStopped 监听先后或 commit 数字。
     */
    public static boolean verifyPatternCheckpoints(MinecraftServer server, Collection<PatternCheckpoint> proofs) {
        return verifyPatternCheckpoints(server, proofs, false);
    }

    public static boolean verifyPatternCheckpoints(MinecraftServer server, Collection<PatternCheckpoint> proofs,
                                                   boolean stopping) {
        if (proofs.isEmpty()) return true;
        long started = System.nanoTime();
        UnifiedDiskManager manager = existing(server);
        DiskFileStore files = manager != null ? manager.files : new DiskFileStore(
                server.getWorldPath(LevelResource.ROOT).resolve("data/rs_integration/unified_disks"));
        PatternStopWitness witness = stopping ? PATTERN_STOP.get(server) : null;
        for (PatternCheckpoint proof : proofs) {
            try {
                PatternDisk disk = proof.disk();
                if (stopping && (witness == null || !witness.finished || !witness.watched.contains(disk)
                        || witness.rejected.contains(disk))) return false;
                Entry entry = manager == null ? null : manager.entries.get(disk.disk());
                if (entry != null && (entry.error != null || entry.recoveredCheckpoint
                        || entry.manifest == null || stopping && manager.needsSave(entry))) return false;
                if (!files.verifyPatternCheckpoint(proof, entry == null ? null : entry.manifest)) return false;
            } catch (IOException | RuntimeException failure) {
                LOGGER.warn("[RSI] 归墟盘样板检查点无法核验，拒绝自动恢复: {}", proof.disk().disk(), failure);
                return false;
            }
        }
        if (!stopping) LOGGER.info("[RSI-Pattern] 跨进程归墟检查点核验：盘数={}，耗时毫秒={}",
                proofs.size(), (System.nanoTime() - started) / 1_000_000L);
        return true;
    }

    /** OwnedPatternTasks 最终消费后清除；若它先结束，后续 stop 不会重新创建该记录。 */
    public static void releasePatternStopWitness(MinecraftServer server) { PATTERN_STOP.remove(server); }

    public static void stop(MinecraftServer server) {
        UnifiedDiskManager manager = SERVERS.get(server);
        if (manager == null) return;
        CompletableFuture<Void> backups;
        synchronized (manager) { backups = manager.backupsFinished; }
        // 备份凭据由后台线程直接释放，不依赖已停止的服务器任务队列。
        backups.join();
        manager.flush();
        PatternStopWitness witness = PATTERN_STOP.get(server);
        if (witness != null) {
            for (PatternDisk disk : witness.watched) {
                Entry entry = manager.entries.get(disk.disk());
                if (!manager.worldId.equals(disk.world()) || entry == null || entry.error != null
                        || entry.manifest == null || entry.recoveredCheckpoint || manager.needsSave(entry)) {
                    witness.rejected.add(disk);
                }
            }
        }
        manager.writer.shutdown();
        manager.mounts.clear();
        SERVERS.remove(server);
        if (witness != null) witness.finished = true;
    }

    public String diagnostic(UUID id) {
        Entry entry = entry(id);
        if (entry.core == null) return "盘=" + id + "，不可用=" + entry.error;
        return "盘=" + id + "，世界=" + worldId + "，物品种类=" + entry.core.items.size()
                + "，流体种类=" + entry.core.fluids.size() + "，载荷=" + entry.core.payloadBytes()
                + "，dirty=" + entry.core.dirty() + "，保存中=" + (pending != null && pending.entry == entry)
                + "，隔离物品=" + entry.core.items.quarantinedSize() + "，隔离流体=" + entry.core.fluids.quarantinedSize()
                + "，提交=" + entry.manifest.commit() + "，挂载=" + mounts.location(id);
    }
}
