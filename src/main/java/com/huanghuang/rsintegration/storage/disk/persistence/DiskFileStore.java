package com.huanghuang.rsintegration.storage.disk.persistence;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore.Limits;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable.PageSnapshot;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable.QuarantinedResource;
import com.huanghuang.rsintegration.magic.model.MagicResourceDiskStore;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import net.minecraft.resources.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.DirectoryStream;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

/** 不可变页面先落盘，原子替换 manifest 时一起提交物品、流体和魔法资源。 */
public final class DiskFileStore {
    private static final Logger LOGGER = LogManager.getLogger(DiskFileStore.class);
    private static final int MAGIC = 0x52534955;
    public static final int FORMAT = 1;
    private static final int MANIFEST_WITH_MAGIC = 2;
    private static final int MANIFEST_WITH_ESSENTIA = 3;
    private static final String CURRENT_MANIFEST = "manifest.bin";
    private static final String PREVIOUS_MANIFEST = "manifest.previous.bin";
    private static final int SEGMENT_BYTES = 4 * 1024 * 1024;
    private static final int MANIFEST_BYTES = 1048576 + MagicResourceDiskStore.MAX_BYTES + EssentiaDiskCodec.MAX_BYTES;
    private static final long PAGE_RETENTION_MILLIS = Duration.ofDays(1).toMillis();
    public record PageFiles(List<String> keys, String amounts) {
        public PageFiles { keys = List.copyOf(keys); }
    }
    public record Manifest(UUID world, UUID disk, UUID owner, Limits limits, long commit,
                           List<PageFiles> items, List<PageFiles> fluids, List<Long> magic,
                           Map<ResourceLocation, Long> essentia) {
        public Manifest {
            items = List.copyOf(items);
            fluids = List.copyOf(fluids);
            // null 仅表示旧版 manifest；其魔法资源仍从独立文件读取。
            if (magic != null) magic = List.copyOf(magic);
            essentia = essentia == null || essentia.isEmpty()
                    ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(essentia));
        }

        public Manifest(UUID world, UUID disk, UUID owner, Limits limits, long commit,
                        List<PageFiles> items, List<PageFiles> fluids, List<Long> magic) {
            this(world, disk, owner, limits, commit, items, fluids, magic, Map.of());
        }
    }
    public record Snapshot(UUID world, UUID disk, UUID owner, Limits limits,
                           int itemPages, int fluidPages, List<PageSnapshot> items, List<PageSnapshot> fluids,
                           long[] coreMagic, Map<ResourceLocation, Long> essentia) {
        public Snapshot {
            coreMagic = coreMagic.clone();
            essentia = essentia == null || essentia.isEmpty()
                    ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(essentia));
        }

        public Snapshot(UUID world, UUID disk, UUID owner, Limits limits,
                        int itemPages, int fluidPages, List<PageSnapshot> items, List<PageSnapshot> fluids,
                        long[] coreMagic) {
            this(world, disk, owner, limits, itemPages, fluidPages, items, fluids, coreMagic, Map.of());
        }

        @Override public long[] coreMagic() { return coreMagic.clone(); }

        public static Snapshot freeze(UnifiedDiskCore core) {
            core.checkThread();
            return new Snapshot(core.worldId, core.diskId, core.owner, core.limits,
                    core.items.pageCount(), core.fluids.pageCount(), core.items.snapshot(false), core.fluids.snapshot(false),
                    core.magicSnapshot(), core.essentiaSnapshot());
        }
    }
    public record Saved(Manifest manifest, int keySegmentsWritten, int amountPagesWritten) {}
    public record Loaded(Manifest manifest, UnifiedDiskCore core, boolean recovered) {}

    /** 样板归属跨独立存档水位使用的真实盘身份与完整当前清单摘要，不含库存副本。 */
    public record PatternDisk(UUID world, UUID disk) {
        public PatternDisk {
            Objects.requireNonNull(world);
            Objects.requireNonNull(disk);
        }
    }
    public record PatternCheckpoint(PatternDisk disk, String manifestHash) {
        public PatternCheckpoint {
            Objects.requireNonNull(disk);
            if (manifestHash == null || !manifestHash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("归墟盘样板检查点摘要非法");
            }
        }
    }
    @FunctionalInterface public interface BeforeCommit { void run() throws IOException; }
    private final Path root;
    private final BeforeCommit beforeCommit;

    public DiskFileStore(Path root) { this(root, () -> {}); }
    public DiskFileStore(Path root, BeforeCommit beforeCommit) { this.root = root; this.beforeCommit = beforeCommit; }

    public UUID worldIdentity() throws IOException {
        Files.createDirectories(root);
        Path file = root.resolve("world.bin");
        if (Files.exists(file)) {
            try (DataInputStream input = input(readChecked(file, 16))) {
                return uuid(input);
            }
        }
        try (DirectoryStream<Path> existing = Files.newDirectoryStream(root)) {
            if (existing.iterator().hasNext()) throw new IOException("世界身份文件缺失但存在统一盘存档，拒绝重建身份");
        }
        UUID id = UUID.randomUUID();
        writeAtomic(file, bytes(output -> uuid(output, id)));
        return id;
    }

    public Manifest manifest(UUID id) throws IOException {
        return manifest(directory(id).resolve(CURRENT_MANIFEST), id);
    }

    private Manifest manifest(Path file, UUID id) throws IOException {
        return decodeManifest(readChecked(file, MANIFEST_BYTES), id);
    }

    private Manifest decodeManifest(byte[] body, UUID id) throws IOException {
        try (DataInputStream input = input(body)) {
            int format = input.readInt();
            if (format != FORMAT && format != MANIFEST_WITH_MAGIC && format != MANIFEST_WITH_ESSENTIA) {
                throw new IOException("不支持的统一盘格式");
            }
            UUID world = uuid(input), disk = uuid(input), owner = input.readBoolean() ? uuid(input) : null;
            if (!disk.equals(id)) throw new IOException("统一盘 manifest 身份不一致");
            Limits limits;
            try { limits = new Limits(input.readInt(), input.readInt(), input.readInt(), input.readInt()); }
            catch (IllegalArgumentException e) { throw new IOException("统一盘容量非法", e); }
            long commit = input.readLong();
            if (commit < 1) throw new IOException("统一盘提交代数非法");
            List<PageFiles> items = readReferences(input, limits.items());
            List<PageFiles> fluids = readReferences(input, limits.fluids());
            List<Long> magic = null;
            Map<ResourceLocation, Long> essentia = Map.of();
            if (format == MANIFEST_WITH_MAGIC) {
                if (input.available() != MagicResourceDiskStore.MAX_BYTES) {
                    throw new IOException("manifest 魔法资源记录长度非法");
                }
                magic = Arrays.stream(MagicResourceDiskStore.read(input)).boxed().toList();
            } else if (format == MANIFEST_WITH_ESSENTIA) {
                byte[] magicBytes = input.readNBytes(MagicResourceDiskStore.MAX_BYTES);
                if (magicBytes.length != MagicResourceDiskStore.MAX_BYTES) {
                    throw new IOException("manifest 魔法资源记录截断");
                }
                magic = Arrays.stream(MagicResourceDiskStore.read(input(magicBytes))).boxed().toList();
                essentia = EssentiaDiskCodec.read(input);
            }
            if (input.available() != 0) throw new IOException("manifest 尾随字节");
            return new Manifest(world, disk, owner, limits, commit, items, fluids, magic, essentia);
        }
    }

    /**
     * 保存协调器确认库存已无脏页后，绑定实际 current 的完整字节。提交号可在回退后重用，
     * 必须包含所有内容地址及盘/世界身份；不读取或修复 previous 检查点。
     */
    public PatternCheckpoint capturePatternCheckpoint(PatternDisk disk, Manifest expected) throws IOException {
        requirePatternWorld(disk.world());
        byte[] body = readChecked(directory(disk.disk()).resolve(CURRENT_MANIFEST), MANIFEST_BYTES);
        Manifest current = decodeManifest(body, disk.disk());
        checkWorld(disk.world(), current);
        if (!current.equals(expected)) throw new IOException("归墟盘当前检查点与已保存库存不一致");
        return new PatternCheckpoint(disk, HexFormat.of().formatHex(digest(body)));
    }

    /**
     * 正常关闭及跨进程恢复时验证实际当前清单和每个内容寻址页面，不构造第二份库存，
     * 不接受 loadCheckpoint 的回退。清单在读取页面期间变化也必须拒绝。
     */
    public boolean verifyPatternCheckpoint(PatternCheckpoint proof, Manifest expected) throws IOException {
        PatternDisk disk = proof.disk();
        requirePatternWorld(disk.world());
        Path dir = directory(disk.disk());
        Path currentFile = dir.resolve(CURRENT_MANIFEST);
        byte[] body = readChecked(currentFile, MANIFEST_BYTES);
        if (!proof.manifestHash().equals(HexFormat.of().formatHex(digest(body)))) return false;
        Manifest current = decodeManifest(body, disk.disk());
        checkWorld(disk.world(), current);
        if (expected != null && !current.equals(expected)) return false;
        for (Path page : referencedPages(dir, current)) {
            readReferencedPage(dir, page.getFileName().toString(), SEGMENT_BYTES);
        }
        return Arrays.equals(body, readChecked(currentFile, MANIFEST_BYTES));
    }

    private void requirePatternWorld(UUID expected) throws IOException {
        // 恢复验证绝不重建世界身份或进行文件修复。
        try (DataInputStream input = input(readChecked(root.resolve("world.bin"), 16))) {
            if (!expected.equals(uuid(input)) || input.available() != 0) {
                throw new IOException("归墟盘样板检查点世界身份不一致");
            }
        }
    }

    /** 只列出已有检查点的 UUID，不加载库存页面；临时或未知目录不作为可找回磁盘。 */
    public List<UUID> savedDiskIds() throws IOException {
        List<UUID> ids = new ArrayList<>();
        try (DirectoryStream<Path> directories = Files.newDirectoryStream(root)) {
            for (Path directory : directories) {
                String name = directory.getFileName().toString();
                UUID id;
                try { id = UUID.fromString(name); }
                catch (IllegalArgumentException ignored) { continue; }
                if (id.toString().equals(name) && (Files.isRegularFile(directory.resolve(CURRENT_MANIFEST))
                        || Files.isRegularFile(directory.resolve(PREVIOUS_MANIFEST)))) ids.add(id);
            }
        }
        ids.sort(Comparator.comparing(UUID::toString));
        return List.copyOf(ids);
    }

    public Saved save(Snapshot snapshot, Manifest previous) throws IOException {
        return save(snapshot, previous, false);
    }

    public Saved save(Snapshot snapshot, Manifest previous, boolean recovered) throws IOException {
        Path directory = directory(snapshot.disk);
        Files.createDirectories(directory);
        Path current = directory.resolve(CURRENT_MANIFEST);
        Path backup = directory.resolve(PREVIOUS_MANIFEST);
        if (recovered) {
            if (previous == null || !manifest(backup, snapshot.disk).equals(previous)) {
                throw new IOException("统一盘恢复检查点已改变，拒绝覆盖旧库存");
            }
        } else if (previous == null ? !Files.notExists(current) || !Files.notExists(backup)
                : !manifest(snapshot.disk).equals(previous)) {
            throw new IOException("统一盘检查点已改变或缺失，拒绝覆盖旧库存");
        }
        if (previous != null && (!previous.disk.equals(snapshot.disk) || !previous.world.equals(snapshot.world)
                || !previous.limits.expandEntries(snapshot.limits.items(), snapshot.limits.fluids())
                .equals(snapshot.limits))) throw new IOException("提交来源身份或容量不一致");
        if (recovered) restoreRecoveryBase(snapshot, previous, current, backup);
        int[] writes = new int[2];
        List<PageFiles> items = savePages(directory, "item", snapshot.itemPages, snapshot.items,
                previous == null ? List.of() : previous.items, writes, recovered);
        List<PageFiles> fluids = savePages(directory, "fluid", snapshot.fluidPages, snapshot.fluids,
                previous == null ? List.of() : previous.fluids, writes, recovered);
        Manifest result = new Manifest(snapshot.world, snapshot.disk, snapshot.owner, snapshot.limits,
                previous == null ? 1 : Math.addExact(previous.commit, 1), items, fluids,
                Arrays.stream(snapshot.coreMagic).boxed().toList(), snapshot.essentia);
        byte[] encoded = encodeManifest(result);
        if (encoded.length > MANIFEST_BYTES) throw new IOException("manifest 长度越界");
        beforeCommit.run();
        for (Path page : referencedPages(directory, result)) {
            if (!Files.isRegularFile(page)) throw new NoSuchFileException(page.toString());
        }
        // 回退时已验证上一检查点，不能用损坏的当前文件覆盖它。
        if (!recovered && previous != null) writeAtomic(backup, readChecked(current, MANIFEST_BYTES));
        writeAtomic(current, encoded);
        collectPages(directory, result, previous);
        return new Saved(result, writes[0], writes[1]);
    }

    private void restoreRecoveryBase(Snapshot snapshot, Manifest previous, Path current, Path backup) throws IOException {
        Manifest active;
        try {
            active = manifest(snapshot.disk);
        } catch (IOException damagedManifest) {
            active = null;
        }
        if (active != null) {
            if (active.equals(previous)) return; // 上一次保存已回退，继续尝试提交新库存。
            checkWorld(snapshot.world, active);
            boolean readable;
            try {
                load(snapshot.world, snapshot.disk, active, active.limits);
                readable = true;
            } catch (IOException damagedPages) {
                readable = false;
            }
            if (readable) throw new IOException("统一盘当前检查点已可读，拒绝用恢复库存覆盖");
        }
        // 先提交回退；后续重建同名坏页时，不能让损坏的新版检查点意外恢复生效。
        writeAtomic(current, readChecked(backup, MANIFEST_BYTES));
    }

    private static final Pattern PAGE_NAME_PATTERN =
            Pattern.compile("(item|fluid)-[0-9]{1,4}-(key|amount)-[0-9a-f]{64}\\.bin");

    private void collectPages(Path directory, Manifest current, Manifest previous) {
        try {
            Set<Path> keep = referencedPages(directory, current);
            if (previous != null) keep.addAll(referencedPages(directory, previous));
            long cutoff = System.currentTimeMillis() - PAGE_RETENTION_MILLIS;
            // 除备份期间暂停提交外，再延迟回收，给外部复制和历史检查点留下恢复窗口。
            try (DirectoryStream<Path> paths = Files.newDirectoryStream(directory)) {
                int removed = 0;
                for (Path file : paths) {
                    String name = file.getFileName().toString();
                    if (!PAGE_NAME_PATTERN.matcher(name).matches()
                            || keep.contains(file) || Files.getLastModifiedTime(file).toMillis() >= cutoff) continue;
                    Files.delete(file);
                    if (++removed >= 512) break;
                }
            }
        } catch (IOException | DirectoryIteratorException | SecurityException ignored) {
            // 回收失败不能将已提交检查点报成保存失败。
        }
    }

    /** 备份期间暂停提交后调用；让按修改时间筛选的增量备份携带完整检查点依赖。 */
    public void prepareBackup() throws IOException {
        UUID world = worldIdentity();
        Set<Path> dependencies = new HashSet<>();
        dependencies.add(root.resolve("world.bin"));
        for (UUID id : savedDiskIds()) {
            Path directory = directory(id);
            for (String name : List.of(CURRENT_MANIFEST, PREVIOUS_MANIFEST)) {
                Path file = directory.resolve(name);
                if (!Files.exists(file)) continue;
                Manifest manifest = manifest(file, id);
                if (!manifest.world.equals(world)) throw new IOException("备份中的统一盘属于另一个存档: " + id);
                dependencies.add(file);
                for (Path page : referencedPages(directory, manifest)) {
                    readReferencedPage(directory, page.getFileName().toString(), SEGMENT_BYTES);
                    dependencies.add(page);
                }
                if (manifest.magic == null) prepareLegacyMagicBackup(directory, dependencies);
            }
        }
        FileTime timestamp = FileTime.fromMillis(System.currentTimeMillis() + 1);
        for (Path file : dependencies) Files.setLastModifiedTime(file, timestamp);
    }

    private void prepareLegacyMagicBackup(Path directory, Set<Path> dependencies) throws IOException {
        Path magic = directory.resolve(MagicResourceDiskStore.NAME);
        if (Files.isRegularFile(magic)) {
            if (dependencies.add(magic)) {
                try (DataInputStream input = input(readChecked(magic, MagicResourceDiskStore.MAX_BYTES))) {
                    MagicResourceDiskStore.read(input);
                }
            }
            return;
        }
        // 尚未迁移的旧盘仍从独立灵魂文件加载，增量备份也必须携带它。
        Path souls = directory.resolve(MagicResourceDiskStore.LEGACY_SOULS_NAME);
        if (Files.isRegularFile(souls) && dependencies.add(souls)) {
            try (DataInputStream input = input(readChecked(souls, MagicResourceDiskStore.LEGACY_SOULS_BYTES))) {
                MagicResourceDiskStore.readLegacySouls(input);
            }
        }
    }

    private Set<Path> referencedPages(Path directory, Manifest manifest) throws IOException {
        Set<Path> result = new HashSet<>();
        for (List<PageFiles> pages : List.of(manifest.items, manifest.fluids)) {
            for (PageFiles page : pages) {
                for (String name : page.keys) result.add(pagePath(directory, name));
                result.add(pagePath(directory, page.amounts));
            }
        }
        return result;
    }

    public UnifiedDiskCore load(UUID worldId, UUID diskId) throws IOException {
        return loadCheckpoint(worldId, diskId, 0, 0).core;
    }

    /** 按服务端配置扩大条目容量；旧文件仍按其原容量校验，减小配置不缩容。 */
    public UnifiedDiskCore load(UUID worldId, UUID diskId, int itemCapacity, int fluidCapacity) throws IOException {
        return loadCheckpoint(worldId, diskId, itemCapacity, fluidCapacity).core;
    }

    /** 返回实际加载的检查点及库存，供后续保存验证提交来源。 */
    public Loaded loadCheckpoint(UUID worldId, UUID diskId, int itemCapacity, int fluidCapacity) throws IOException {
        Manifest current;
        try {
            current = manifest(diskId);
        } catch (IOException damagedManifest) {
            return recoverPrevious(worldId, diskId, itemCapacity, fluidCapacity, damagedManifest);
        }
        // 当前检查点有明确的异世界身份时，不跨过身份检查回退。
        checkWorld(worldId, current);
        try {
            return loadCheckpoint(worldId, diskId, itemCapacity, fluidCapacity, current, false);
        } catch (IOException damagedPages) {
            return recoverPrevious(worldId, diskId, itemCapacity, fluidCapacity, damagedPages);
        }
    }

    private Loaded recoverPrevious(UUID worldId, UUID diskId, int itemCapacity, int fluidCapacity,
                                   IOException currentFailure) throws IOException {
        try {
            Manifest previous = manifest(directory(diskId).resolve(PREVIOUS_MANIFEST), diskId);
            Loaded recovered = loadCheckpoint(worldId, diskId, itemCapacity, fluidCapacity, previous, true);
            LOGGER.warn("[RSI] 统一盘 {} 当前检查点不可读，已恢复上一检查点（提交 {}）：{}",
                    diskId, previous.commit, currentFailure.getMessage());
            return recovered;
        } catch (IOException previousFailure) {
            currentFailure.addSuppressed(previousFailure);
            throw currentFailure;
        }
    }

    private Loaded loadCheckpoint(UUID worldId, UUID diskId, int itemCapacity, int fluidCapacity,
                                  Manifest manifest, boolean recovered) throws IOException {
        Limits expanded = manifest.limits.expandEntries(itemCapacity, fluidCapacity);
        return new Loaded(manifest, load(worldId, diskId, manifest, expanded), recovered);
    }

    private static void checkWorld(UUID worldId, Manifest manifest) throws IOException {
        if (!manifest.world.equals(worldId)) throw new IOException("磁盘属于另一个存档");
    }

    private UnifiedDiskCore load(UUID worldId, UUID diskId, Manifest manifest, Limits limits) throws IOException {
        checkWorld(worldId, manifest);
        UnifiedDiskCore core = new UnifiedDiskCore(worldId, diskId, manifest.owner, limits);
        int itemBytes = loadPages(core.items, FrozenKey.Kind.ITEM, manifest.items, directory(diskId), manifest.limits);
        int fluidBytes = loadPages(core.fluids, FrozenKey.Kind.FLUID, manifest.fluids, directory(diskId), manifest.limits);
        if (fluidBytes > manifest.limits.payloadBytes() - itemBytes) throw new IOException("磁盘载荷总量超过容量描述");
        core.restorePayloadSize(itemBytes + fluidBytes);
        if (manifest.magic != null) {
            core.restoreMagic(manifest.magic.stream().mapToLong(Long::longValue).toArray());
        } else {
            loadLegacyMagic(core, diskId);
        }
        if (!manifest.essentia.isEmpty()) {
            core.restoreEssentia(manifest.essentia);
        }
        return core;
    }

    private void loadLegacyMagic(UnifiedDiskCore core, UUID diskId) throws IOException {
        Path magic = directory(diskId).resolve(MagicResourceDiskStore.NAME);
        if (Files.isRegularFile(magic)) {
            try (DataInputStream input = input(readChecked(magic, MagicResourceDiskStore.MAX_BYTES))) {
                core.restoreMagic(MagicResourceDiskStore.read(input));
            }
        } else {
            loadLegacySouls(core, diskId);
        }
    }

    /** 1.5.x 及更早的存档只有独立的灵魂记录文件，读入后按新的魔法资源表保存。 */
    private void loadLegacySouls(UnifiedDiskCore core, UUID diskId) throws IOException {
        Path souls = directory(diskId).resolve(MagicResourceDiskStore.LEGACY_SOULS_NAME);
        if (!Files.isRegularFile(souls)) return;
        long[] amounts = new long[MagicResourceKind.values().length];
        try (DataInputStream input = input(
                readChecked(souls, MagicResourceDiskStore.LEGACY_SOULS_BYTES))) {
            amounts[MagicResourceKind.SOUL.ordinal()] =
                    MagicResourceDiskStore.readLegacySouls(input);
        }
        core.restoreMagic(amounts);
    }

    private List<PageFiles> savePages(Path directory, String kind, int pageCount, List<PageSnapshot> changed,
                                     List<PageFiles> previous, int[] writes, boolean recovered) throws IOException {
        List<PageFiles> result = new ArrayList<>(previous);
        while (result.size() < pageCount) result.add(null);
        for (PageSnapshot page : changed) {
            PageFiles old = page.index() < previous.size() ? previous.get(page.index()) : null;
            List<String> keys = old == null ? null : old.keys;
            if (page.keys() != null) {
                keys = new ArrayList<>();
                ByteArrayOutputStream segment = new ByteArrayOutputStream();
                DataOutputStream output = new DataOutputStream(segment);
                for (int slot = 0; slot < ResourceTable.PAGE_SIZE; slot++) {
                    byte[] key = page.keys()[slot];
                    int length = key == null ? 0 : key.length;
                    if (segment.size() + length + 20 > SEGMENT_BYTES) {
                        keys.add(writePage(directory, kind, page.index(), "key", segment.toByteArray(), recovered));
                        writes[0]++;
                        segment.reset();
                    }
                    output.writeInt(slot);
                    output.writeInt(page.generations()[slot]);
                    output.writeLong(page.orders()[slot]);
                    output.writeInt(length);
                    if (key != null) output.write(key);
                }
                keys.add(writePage(directory, kind, page.index(), "key", segment.toByteArray(), recovered));
                writes[0]++;
            }
            if (keys == null) throw new IOException("新页面缺少资源身份");
            String amounts = writePage(directory, kind, page.index(), "amount", bytes(output -> {
                for (long amount : page.amounts()) output.writeLong(amount);
            }), recovered);
            writes[1]++;
            result.set(page.index(), new PageFiles(keys, amounts));
        }
        if (result.size() != pageCount || result.contains(null)) throw new IOException("提交页面不完整");
        return result;
    }

    private record Record(int slot, int generation, long order, FrozenKey key, QuarantinedResource missing, long amount) {}

    private int loadPages(ResourceTable table, FrozenKey.Kind kind, List<PageFiles> pages, Path directory,
                          Limits limits) throws IOException {
        int storedCapacity = kind == FrozenKey.Kind.ITEM ? limits.items() : limits.fluids();
        int slots = Math.min(storedCapacity, pages.size() * ResourceTable.PAGE_SIZE);
        int[] generations = new int[slots];
        List<Record> records = new ArrayList<>();
        Set<FrozenKey> uniqueKeys = new HashSet<>();
        int totalBytes = 0;
        int changedIdentities = 0;
        for (int pageIndex = 0; pageIndex < pages.size(); pageIndex++) {
            PageFiles page = pages.get(pageIndex);
            long[] amounts = readAmounts(readReferencedPage(directory, page.amounts,
                    ResourceTable.PAGE_SIZE * Long.BYTES));
            BitSet seen = new BitSet(ResourceTable.PAGE_SIZE);
            for (String name : page.keys) {
                try (DataInputStream input = input(readReferencedPage(directory, name, SEGMENT_BYTES))) {
                    while (input.available() > 0) {
                        int offset = input.readInt(), generation = input.readInt();
                        long order = input.readLong();
                        int length = input.readInt();
                        if (offset < 0 || offset >= ResourceTable.PAGE_SIZE || seen.get(offset) || generation < 0
                                || length < 0 || length > limits.entryBytes()) throw new IOException("身份页布局非法");
                        seen.set(offset);
                        int slot = pageIndex * ResourceTable.PAGE_SIZE + offset;
                        if (slot < slots) generations[slot] = generation;
                        long amount = amounts[offset];
                        if (length == 0) {
                            if (amount != 0) throw new IOException("无身份的数量记录");
                            continue;
                        }
                        if (slot >= slots || amount <= 0 || generation <= 0 || order <= 0
                                || length > limits.payloadBytes() - totalBytes) throw new IOException("资源数量或载荷越界");
                        byte[] payload = input.readNBytes(length);
                        if (payload.length != length) throw new IOException("资源载荷截断");
                        try {
                            FrozenKey key = FrozenKey.load(kind, payload);
                            if (uniqueKeys.add(key)) totalBytes += length;
                            records.add(new Record(slot, generation, order, key, null, amount));
                        } catch (FrozenKey.UnavailableResourceException unavailable) {
                            // 缺失或身份不兼容不等于文件损坏；不接纳变化后的资源，也不丢弃原始载荷。
                            totalBytes += length;
                            records.add(new Record(slot, generation, order, null,
                                    new QuarantinedResource(kind, unavailable.resource(), payload), amount));
                            // 与管理器的注册名提示一样只展开前 16 项，完整隔离数量仍会汇总。
                            if (unavailable instanceof FrozenKey.IdentityChangedException && changedIdentities++ < 16) {
                                LOGGER.warn("[RSI] 统一盘 {} 已隔离身份变化条目: kind={} resource={} slot={} reason={}",
                                        directory.getFileName(), kind, unavailable.resource(), slot, unavailable.getMessage());
                            }
                        } catch (IOException | RuntimeException invalid) {
                            throw new IOException("资源载荷读取失败: disk=" + directory.getFileName()
                                    + " kind=" + kind + " slot=" + slot + " page=" + name
                                    + "；" + invalid.getMessage(), invalid);
                        }
                    }
                }
            }
            if (seen.cardinality() != ResourceTable.PAGE_SIZE) throw new IOException("身份页缺少槽位");
        }
        records.sort(Comparator.comparingLong(Record::order));
        long previousOrder = 0;
        int restoredBytes = 0;
        try {
            for (Record record : records) {
                if (previousOrder == record.order) throw new IOException("资源插入顺序重复");
                previousOrder = record.order;
                if (record.missing != null) {
                    table.restoreQuarantined(record.slot, record.missing, record.generation, record.order, record.amount);
                    restoredBytes += record.missing.payloadBytes();
                } else if (table.restore(record.slot, record.key, record.generation, record.order, record.amount)) {
                    // 等价耐久标签可能使长度不同的载荷合并，只计入实际保留的条目。
                    restoredBytes += record.key.payloadBytes();
                }
                if (restoredBytes > limits.payloadBytes()) throw new IOException("恢复后的资源载荷总量超过容量描述");
            }
            table.finishRestore(slots, generations);
        } catch (IllegalArgumentException e) {
            throw new IOException("磁盘资源记录非法: " + e.getMessage(), e);
        }
        return restoredBytes;
    }

    public static long[] readAmounts(byte[] body) throws IOException {
        int legacyBytes = ResourceTable.PAGE_SIZE * Integer.BYTES;
        int currentBytes = ResourceTable.PAGE_SIZE * Long.BYTES;
        boolean legacy = body.length == legacyBytes;
        if (!legacy && body.length != currentBytes) throw new IOException("数量页布局非法");
        long[] amounts = new long[ResourceTable.PAGE_SIZE];
        try (DataInputStream input = input(body)) {
            for (int index = 0; index < amounts.length; index++) {
                amounts[index] = legacy ? input.readInt() : input.readLong();
                if (amounts[index] < 0L) throw new IOException("数量页记录非法");
            }
            if (input.available() != 0) throw new IOException("数量页尾部非法");
        }
        return amounts;
    }

    private byte[] encodeManifest(Manifest manifest) throws IOException {
        boolean withEssentia = !manifest.essentia.isEmpty();
        return bytes(output -> {
            output.writeInt(withEssentia ? MANIFEST_WITH_ESSENTIA : MANIFEST_WITH_MAGIC);
            uuid(output, manifest.world); uuid(output, manifest.disk);
            output.writeBoolean(manifest.owner != null);
            if (manifest.owner != null) uuid(output, manifest.owner);
            output.writeInt(manifest.limits.items()); output.writeInt(manifest.limits.fluids());
            output.writeInt(manifest.limits.entryBytes()); output.writeInt(manifest.limits.payloadBytes());
            output.writeLong(manifest.commit);
            writeReferences(output, manifest.items); writeReferences(output, manifest.fluids);
            MagicResourceDiskStore.write(output, manifest.magic.stream().mapToLong(Long::longValue).toArray());
            if (withEssentia) {
                EssentiaDiskCodec.write(output, manifest.essentia);
            }
        });
    }

    private void writeReferences(DataOutputStream output, List<PageFiles> pages) throws IOException {
        output.writeInt(pages.size());
        for (PageFiles page : pages) {
            output.writeInt(page.keys.size());
            for (String name : page.keys) output.writeUTF(name);
            output.writeUTF(page.amounts);
        }
    }

    private List<PageFiles> readReferences(DataInputStream input, int capacity) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > (capacity + ResourceTable.PAGE_SIZE - 1) / ResourceTable.PAGE_SIZE) throw new IOException("manifest 页数越界");
        List<PageFiles> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int segments = input.readInt();
            if (segments < 1 || segments > ResourceTable.PAGE_SIZE) throw new IOException("manifest 段数越界");
            List<String> names = new ArrayList<>();
            for (int j = 0; j < segments; j++) names.add(input.readUTF());
            result.add(new PageFiles(names, input.readUTF()));
        }
        return result;
    }

    private String writePage(Path directory, String kind, int page, String column, byte[] body,
                             boolean recovered) throws IOException {
        byte[] hash = digest(body);
        String name = kind + "-" + page + "-" + column + "-" + HexFormat.of().formatHex(hash) + ".bin";
        Path target = directory.resolve(name);
        if (Files.exists(target)) {
            try {
                if (Arrays.equals(readChecked(target, SEGMENT_BYTES), body)) return name;
            } catch (IOException damagedPage) {
                if (!recovered) throw damagedPage;
                // 回退后允许用重新生成、与原内容地址一致的数据重建损坏页面。
                writeAtomic(target, body, hash);
                return name;
            }
            throw new IOException("已有不可变页面内容与地址不一致");
        }
        writeAtomic(target, body, hash);
        return name;
    }

    /** 单遍读取并校验页面文件与内容寻址摘要，消除 2 次读盘与 3 次 SHA-256。 */
    private byte[] readReferencedPage(Path directory, String name, int limit) throws IOException {
        Path file = pagePath(directory, name);
        long length = Files.size(file);
        if (length < 44 || length > limit + 44L) throw new IOException("存档文件长度越界: " + file.getFileName());
        byte[] body;
        byte[] actualHash;
        try (DataInputStream input = new DataInputStream(Files.newInputStream(file))) {
            if (input.readInt() != MAGIC || input.readInt() != FORMAT) throw new IOException("存档文件格式错误");
            int bodyLength = input.readInt();
            if (bodyLength < 0 || bodyLength != length - 44) throw new IOException("存档文件截断");
            body = input.readNBytes(bodyLength);
            byte[] expected = input.readNBytes(32);
            actualHash = digest(body);
            if (!MessageDigest.isEqual(actualHash, expected)) throw new IOException("存档文件校验失败: " + file.getFileName());
        }
        if (!name.endsWith("-" + HexFormat.of().formatHex(actualHash) + ".bin")) throw new IOException("页面内容地址校验失败");
        return body;
    }

    private Path pagePath(Path directory, String name) throws IOException {
        if (!PAGE_NAME_PATTERN.matcher(name).matches()) throw new IOException("非法页面文件名");
        return directory.resolve(name);
    }

    private Path directory(UUID id) { return root.resolve(id.toString()); }
    private static DataInputStream input(byte[] bytes) { return new DataInputStream(new ByteArrayInputStream(bytes)); }
    private static UUID uuid(DataInputStream input) throws IOException { return new UUID(input.readLong(), input.readLong()); }
    private static void uuid(DataOutputStream output, UUID id) throws IOException { output.writeLong(id.getMostSignificantBits()); output.writeLong(id.getLeastSignificantBits()); }
    @FunctionalInterface private interface Encoder { void write(DataOutputStream output) throws IOException; }
    private static byte[] bytes(Encoder encoder) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        encoder.write(new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static byte[] digest(byte[] body) {
        try { return MessageDigest.getInstance("SHA-256").digest(body); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static byte[] readChecked(Path file, int limit) throws IOException {
        long length = Files.size(file);
        if (length < 44 || length > limit + 44L) throw new IOException("存档文件长度越界: " + file.getFileName());
        try (DataInputStream input = new DataInputStream(Files.newInputStream(file))) {
            if (input.readInt() != MAGIC || input.readInt() != FORMAT) throw new IOException("存档文件格式错误");
            int bodyLength = input.readInt();
            if (bodyLength < 0 || bodyLength != length - 44) throw new IOException("存档文件截断");
            byte[] body = input.readNBytes(bodyLength), expected = input.readNBytes(32);
            if (!MessageDigest.isEqual(digest(body), expected)) throw new IOException("存档文件校验失败: " + file.getFileName());
            return body;
        }
    }

    private static void writeAtomic(Path file, byte[] body) throws IOException {
        writeAtomic(file, body, digest(body));
    }

    private static void writeAtomic(Path file, byte[] body, byte[] bodyDigest) throws IOException {
        Path temporary = file.resolveSibling(file.getFileName() + ".tmp-" + UUID.randomUUID());
        byte[] encoded = bytes(output -> {
            output.writeInt(MAGIC); output.writeInt(FORMAT); output.writeInt(body.length);
            output.write(body); output.write(bodyDigest);
        });
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(encoded);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (!Arrays.equals(encoded, Files.readAllBytes(temporary))) throw new IOException("写后校验失败");
            // 不支持原子替换时拒绝本次提交，保留上一个完整 manifest。
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException e) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException | RuntimeException cleanupFailure) { e.addSuppressed(cleanupFailure); }
            throw e;
        }
    }
}
