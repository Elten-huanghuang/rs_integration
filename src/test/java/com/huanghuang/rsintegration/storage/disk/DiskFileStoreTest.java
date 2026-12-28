package com.huanghuang.rsintegration.storage.disk;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.magic.model.MagicResourceDiskStore;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DiskFileStoreTest extends BootstrapTest {
    @TempDir Path root;
    @Test void recoveryListsCheckpointIdsWithoutLoadingPagesAndIgnoresTemporaryDirectories() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        files.worldIdentity();
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(8);
        files.save(Snapshot.freeze(core), null);
        Files.createDirectories(root.resolve(UUID.randomUUID().toString()));
        Files.createDirectories(root.resolve("unknown"));
        Files.write(root.resolve("unknown/manifest.bin"), new byte[] {1});
        assertEquals(List.of(core.diskId), files.savedDiskIds());
        assertEquals(0, files.load(core.worldId, core.diskId).items.size());
    }

    @Test void magicAmountsRoundTripAboveIntWithoutLosingPrecision() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(8);
        // 此路径无法被原子替换为文件；新检查点不依赖旧版独立文件。
        Path legacyPath = root.resolve(core.diskId.toString()).resolve(MagicResourceDiskStore.NAME);
        Files.createDirectories(legacyPath);
        Files.write(legacyPath.resolve("occupied"), new byte[] {1});
        long mana = Integer.MAX_VALUE + 12_345L;
        core.insertMagic(MagicResourceKind.MANA, mana, true);
        core.insertMagic(MagicResourceKind.SOUL, 42, true);
        files.save(Snapshot.freeze(core), null);

        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(mana, loaded.magicAmount(MagicResourceKind.MANA));
        assertEquals(42, loaded.magicAmount(MagicResourceKind.SOUL));
        assertFalse(loaded.dirty());
    }
    private void acknowledge(UnifiedDiskCore core, Snapshot snapshot) {
        core.items.acknowledge(snapshot.items()); core.fluids.acknowledge(snapshot.fluids());
    }

    @Test void saturatedTotalsRecoverWhenReloadedSlotsAreDrainedInDifferentOrders() throws Exception {
        var disk = UnifiedDiskCoreTest.core(4);
        ItemStack first = new ItemStack(Items.IRON_INGOT), second = new ItemStack(Items.GOLD_INGOT);
        ItemStack remainder = new ItemStack(Items.STONE);
        FluidStack water = new FluidStack(Fluids.WATER, 1), lava = new FluidStack(Fluids.LAVA, 1);
        disk.insertItem(first, Long.MAX_VALUE, true);
        disk.insertItem(second, Long.MAX_VALUE, true);
        disk.insertItem(remainder, 64, true);
        disk.insertFluid(water, Long.MAX_VALUE, true);
        disk.insertFluid(lava, 64, true);
        DiskFileStore files = new DiskFileStore(root);
        files.save(Snapshot.freeze(disk), null);
        var restored = files.load(disk.worldId, disk.diskId);

        // 物品总量越过无符号 64 位；先取大堆不能把真实余数一并扣掉。
        assertEquals(Long.MAX_VALUE, restored.extract(FrozenKey.Kind.ITEM, restored.items.exactSlot(first), Long.MAX_VALUE, true));
        assertEquals(Long.MAX_VALUE, restored.items.displayTotal());
        assertEquals(Long.MAX_VALUE, restored.extract(FrozenKey.Kind.ITEM, restored.items.exactSlot(second), Long.MAX_VALUE, true));
        assertEquals(64, restored.items.storedTotal());
        assertEquals(64, restored.items.total());
        // 相反顺序：先取小堆后，完整的大堆仍在。
        assertEquals(64, restored.extract(FrozenKey.Kind.FLUID, restored.fluids.exactSlot(lava), 64, true));
        assertEquals(Long.MAX_VALUE, restored.fluids.displayTotal());
        assertEquals(Long.MAX_VALUE, restored.extract(FrozenKey.Kind.FLUID, restored.fluids.exactSlot(water), Long.MAX_VALUE, true));
        assertEquals(0, restored.fluids.storedTotal());
    }

    @Test void staleCheckpointCannotOverwriteRestoredInventory() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        FrozenKey key = UnifiedDiskCoreTest.variant(1);
        core.insert(key, 7, true);
        Snapshot first = Snapshot.freeze(core);
        var saved = files.save(first, null); acknowledge(core, first);
        core.insert(key, 11, true);
        var next = files.save(Snapshot.freeze(core), saved.manifest());
        Path manifest = root.resolve(core.diskId.toString()).resolve("manifest.bin");
        byte[] original = Files.readAllBytes(manifest);
        assertThrows(IOException.class, () -> files.save(Snapshot.freeze(core), saved.manifest()));
        assertThrows(IOException.class, () -> files.save(Snapshot.freeze(core), null));
        assertArrayEquals(original, Files.readAllBytes(manifest));
        assertEquals(next.manifest(), files.manifest(core.diskId));
        assertEquals(18, files.load(core.worldId, core.diskId).items.amount(key));
    }

    @Test void missingReusedKeyPageRejectsCommitAndPreservesManifest() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        FrozenKey key = UnifiedDiskCoreTest.variant(1);
        core.insert(key, 7, true);
        Snapshot first = Snapshot.freeze(core);
        var saved = files.save(first, null); acknowledge(core, first);
        Path directory = root.resolve(core.diskId.toString());
        byte[] original = Files.readAllBytes(directory.resolve("manifest.bin"));
        core.insert(key, 1, true);
        DiskFileStore broken = new DiskFileStore(root, () ->
                Files.delete(directory.resolve(saved.manifest().items().get(0).keys().get(0))));
        assertThrows(IOException.class, () -> broken.save(Snapshot.freeze(core), saved.manifest()));
        assertArrayEquals(original, Files.readAllBytes(directory.resolve("manifest.bin")));
        assertTrue(core.dirty());
    }

    @Test void oldPagesSurviveRecentCheckpointRollbackAndExpireOnlyWhenUnreferenced() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        FrozenKey key = UnifiedDiskCoreTest.variant(1);
        core.insert(key, 7, true);
        Snapshot snapshot = Snapshot.freeze(core);
        var saved = files.save(snapshot, null); acknowledge(core, snapshot);
        Path directory = root.resolve(core.diskId.toString());
        Path oldAmount = directory.resolve(saved.manifest().items().get(0).amounts());
        byte[] oldManifest = Files.readAllBytes(directory.resolve("manifest.bin"));
        for (int i = 0; i < 3; i++) {
            core.insert(key, 1, true);
            snapshot = Snapshot.freeze(core);
            saved = files.save(snapshot, saved.manifest()); acknowledge(core, snapshot);
        }
        assertTrue(Files.exists(oldAmount));
        byte[] latestManifest = Files.readAllBytes(directory.resolve("manifest.bin"));
        Files.write(directory.resolve("manifest.bin"), oldManifest);
        assertEquals(7, files.load(core.worldId, core.diskId).items.amount(key));
        Files.write(directory.resolve("manifest.bin"), latestManifest);
        FileTime expired = FileTime.fromMillis(System.currentTimeMillis() - Duration.ofDays(2).toMillis());
        Files.setLastModifiedTime(oldAmount, expired);
        Path keyPage = directory.resolve(saved.manifest().items().get(0).keys().get(0));
        Files.setLastModifiedTime(keyPage, expired);
        files.save(Snapshot.freeze(core), saved.manifest());
        assertFalse(Files.exists(oldAmount));
        assertTrue(Files.exists(keyPage));
        assertEquals(10, files.load(core.worldId, core.diskId).items.amount(key));
    }

    @Test void incrementalBackupIncludesUnchangedPagesWorldIdentityAndPreviousCheckpoint() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID world = files.worldIdentity();
        UnifiedDiskCore core = new UnifiedDiskCore(world, UUID.randomUUID(), UUID.randomUUID(),
                UnifiedDiskCoreTest.core(512).limits);
        FrozenKey key = UnifiedDiskCoreTest.variant(1);
        FrozenKey water = FrozenKey.fluid(new FluidStack(Fluids.WATER, 1));
        core.insert(key, 7, true); core.insert(water, 34000, true);
        core.insertMagic(MagicResourceKind.MANA, 23000, true);
        Snapshot first = Snapshot.freeze(core);
        var saved = files.save(first, null); acknowledge(core, first);
        core.insert(key, 1, true);
        core.insertMagic(MagicResourceKind.MANA, 1000, true);
        files.save(Snapshot.freeze(core), saved.manifest());
        List<Path> sources;
        try (var paths = Files.walk(root)) { sources = paths.filter(Files::isRegularFile).toList(); }
        for (Path file : sources) Files.setLastModifiedTime(file, FileTime.fromMillis(1));
        long lastBackup = System.currentTimeMillis() - 1000;
        files.prepareBackup();
        Path restored = root.resolve("restored");
        for (Path source : sources) {
            if (Files.getLastModifiedTime(source).toMillis() <= lastBackup) continue;
            Path destination = restored.resolve(root.relativize(source));
            Files.createDirectories(destination.getParent()); Files.copy(source, destination);
        }
        DiskFileStore backup = new DiskFileStore(restored);
        assertEquals(world, backup.worldIdentity());
        assertEquals(8, backup.load(world, core.diskId).items.amount(key));
        assertEquals(34000, backup.load(world, core.diskId).fluids.amount(water));
        assertEquals(24000, backup.load(world, core.diskId).magicAmount(MagicResourceKind.MANA));
        Path directory = restored.resolve(core.diskId.toString());
        Files.copy(directory.resolve("manifest.previous.bin"), directory.resolve("manifest.bin"),
                StandardCopyOption.REPLACE_EXISTING);
        UnifiedDiskCore previous = backup.load(world, core.diskId);
        assertEquals(7, previous.items.amount(key));
        assertEquals(23000, previous.magicAmount(MagicResourceKind.MANA));
    }

    @Test void expandedEntriesReuseSavedPagesPreserveInventoryAndAcceptNewKeys() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(2);
        FrozenKey first = UnifiedDiskCoreTest.variant(1), second = UnifiedDiskCoreTest.variant(2);
        FrozenKey water = FrozenKey.fluid(new FluidStack(Fluids.WATER, 1));
        core.insert(first, Integer.MAX_VALUE, true); core.insert(second, 17, true);
        core.insert(water, 5790, true);
        var old = files.save(Snapshot.freeze(core), null);
        UnifiedDiskCore expanded = files.load(core.worldId, core.diskId, 262144, 262144);
        assertFalse(expanded.dirty());
        assertEquals(262144, expanded.items.capacity()); assertEquals(262144, expanded.fluids.capacity());
        assertEquals(core.diskId, expanded.diskId); assertEquals(core.owner, expanded.owner);
        assertEquals(core.payloadBytes(), expanded.payloadBytes());
        assertEquals(Integer.MAX_VALUE, expanded.items.amount(first)); assertEquals(17, expanded.items.amount(second));
        assertEquals(5790, expanded.fluids.amount(water));
        assertEquals(core.items.exactSlot(first), expanded.items.exactSlot(first));
        var upgraded = files.save(Snapshot.freeze(expanded), old.manifest());
        assertEquals(0, upgraded.keySegmentsWritten()); assertEquals(0, upgraded.amountPagesWritten());
        assertEquals(old.manifest().items(), upgraded.manifest().items());
        assertEquals(old.manifest().fluids(), upgraded.manifest().fluids());
        expanded = files.load(core.worldId, core.diskId, 1, 1);
        assertEquals(262144, expanded.limits.items()); assertEquals(262144, expanded.limits.fluids());
        FrozenKey third = UnifiedDiskCoreTest.variant(3);
        assertEquals(31, expanded.insert(third, 31, true));
        var next = files.save(Snapshot.freeze(expanded), upgraded.manifest());
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(31, loaded.items.amount(third)); assertEquals(Integer.MAX_VALUE, loaded.items.amount(first));
        assertEquals(5790, loaded.fluids.amount(water));
        assertEquals(262144, next.manifest().limits().items());
    }

    @Test void incrementalBackupIncludesLegacySoulsAndAcceptsOlderDisksWithoutMagicFiles() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID world = files.worldIdentity();
        UnifiedDiskCore core = new UnifiedDiskCore(world, UUID.randomUUID(), null, UnifiedDiskCoreTest.core(8).limits);
        files.save(Snapshot.freeze(core), null);
        Path directory = root.resolve(core.diskId.toString());
        downgradeManifestFixture(directory);
        Path souls = directory.resolve(MagicResourceDiskStore.LEGACY_SOULS_NAME);
        writeFixture(souls, ByteBuffer.allocate(Integer.BYTES).putInt(321).array());
        Files.setLastModifiedTime(souls, FileTime.fromMillis(1));
        long lastBackup = System.currentTimeMillis() - 1000;
        files.prepareBackup();
        assertTrue(Files.getLastModifiedTime(souls).toMillis() > lastBackup);
        assertEquals(321, files.load(world, core.diskId).magicAmount(MagicResourceKind.SOUL));
        assertFalse(Files.exists(directory.resolve(MagicResourceDiskStore.NAME)));
        Files.delete(souls);
        assertDoesNotThrow(files::prepareBackup);
        assertEquals(0, files.load(world, core.diskId).magicAmount(MagicResourceKind.SOUL));
    }

    @Test void upgradesLegacyMagicFileAndKeepsItForThePreviousCheckpoint() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID world = files.worldIdentity();
        UnifiedDiskCore core = new UnifiedDiskCore(world, UUID.randomUUID(), null, UnifiedDiskCoreTest.core(8).limits);
        files.save(Snapshot.freeze(core), null);
        Path directory = root.resolve(core.diskId.toString());
        downgradeManifestFixture(directory);
        Path magic = directory.resolve(MagicResourceDiskStore.NAME);
        ByteBuffer data = ByteBuffer.allocate(MagicResourceDiskStore.LEGACY_BYTES);
        for (MagicResourceKind kind : MagicResourceKind.values()) data.putInt(kind == MagicResourceKind.MANA ? 41 : 0);
        writeFixture(magic, data.array());
        UnifiedDiskCore loaded = files.load(world, core.diskId);
        assertEquals(41, loaded.magicAmount(MagicResourceKind.MANA));
        loaded.extractMagic(MagicResourceKind.MANA, 41, true);
        var current = files.save(Snapshot.freeze(loaded), files.manifest(core.diskId));
        assertEquals(0, files.load(world, core.diskId).magicAmount(MagicResourceKind.MANA));
        Files.setLastModifiedTime(magic, FileTime.fromMillis(1));
        files.prepareBackup();
        assertTrue(Files.getLastModifiedTime(magic).toMillis() > 1);

        // 损坏的旧文件只影响依赖它的旧检查点；新检查点不回退到旧数量。
        Files.write(magic, new byte[] {1});
        assertThrows(IOException.class, files::prepareBackup);
        assertEquals(0, files.load(world, core.diskId).magicAmount(MagicResourceKind.MANA));
        files.save(Snapshot.freeze(loaded), current.manifest());
        assertDoesNotThrow(files::prepareBackup);
    }

    private void downgradeManifestFixture(Path directory) throws Exception {
        Path manifest = directory.resolve("manifest.bin");
        byte[] file = Files.readAllBytes(manifest);
        byte[] legacyBody = Arrays.copyOfRange(file, 12, file.length - 32 - MagicResourceDiskStore.MAX_BYTES);
        ByteBuffer.wrap(legacyBody).putInt(DiskFileStore.FORMAT);
        writeFixture(manifest, legacyBody);
    }

    private void writeFixture(Path file, byte[] body) throws Exception {
        byte[] encoded = ByteBuffer.allocate(44 + body.length).putInt(0x52534955).putInt(DiskFileStore.FORMAT)
                .putInt(body.length).put(body).put(MessageDigest.getInstance("SHA-256").digest(body)).array();
        Files.write(file, encoded);
    }

    @Test void failedExpansionCommitKeepsOldCapacityAndInventoryIncludingEmptyDisk() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        for (boolean empty : List.of(false, true)) {
            UnifiedDiskCore core = UnifiedDiskCoreTest.core(65536);
            FrozenKey key = UnifiedDiskCoreTest.variant(1);
            if (!empty) core.insert(key, 447, true);
            var old = files.save(Snapshot.freeze(core), null);
            UnifiedDiskCore expanded = files.load(core.worldId, core.diskId, 262144, 262144);
            DiskFileStore broken = new DiskFileStore(root, () -> { throw new IOException("扩容提交失败"); });
            assertThrows(IOException.class, () -> broken.save(Snapshot.freeze(expanded), old.manifest()));
            UnifiedDiskCore original = files.load(core.worldId, core.diskId);
            assertEquals(65536, original.limits.items()); assertEquals(empty ? 0 : 447, original.items.amount(key));
            files.save(Snapshot.freeze(expanded), old.manifest());
            assertEquals(262144, files.load(core.worldId, core.diskId).limits.items());
        }
    }

    @Test void saveRejectsCapacityReductionAndPayloadLimitChanges() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(1024);
        var saved = files.save(Snapshot.freeze(core), null);
        for (var limits : List.of(new UnifiedDiskCore.Limits(512, 1024, 1048576, 268435456),
                new UnifiedDiskCore.Limits(2048, 2048, 1024, 268435456))) {
            UnifiedDiskCore changed = new UnifiedDiskCore(core.worldId, core.diskId, core.owner, limits);
            assertThrows(IOException.class, () -> files.save(Snapshot.freeze(changed), saved.manifest()));
        }
        assertEquals(core.limits, files.manifest(core.diskId).limits());
    }
    @Test void bothTablesRoundTripWithIntMaxAndAmountOnlyWrites() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(1024);
        FrozenKey stone = FrozenKey.item(new ItemStack(Items.STONE));
        FrozenKey water = FrozenKey.fluid(new FluidStack(Fluids.WATER, 1));
        core.insert(stone, Integer.MAX_VALUE, true); core.insert(water, Integer.MAX_VALUE, true);
        Snapshot first = Snapshot.freeze(core);
        var saved = files.save(first, null); acknowledge(core, first);
        assertEquals(2, saved.keySegmentsWritten()); assertEquals(2, saved.amountPagesWritten());
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(Integer.MAX_VALUE, loaded.items.amount(stone)); assertEquals(Integer.MAX_VALUE, loaded.fluids.amount(water));
        assertFalse(loaded.dirty()); assertEquals(core.payloadBytes(), loaded.payloadBytes());
        assertEquals(loaded.items.exactSlot(stone), loaded.items.exactSlot(new ItemStack(Items.STONE, 64)));
        assertEquals(loaded.fluids.exactSlot(water), loaded.fluids.exactSlot(new FluidStack(Fluids.WATER, 1000)));
        core.extract(FrozenKey.Kind.ITEM, core.items.exactSlot(stone), 3, true);
        Snapshot second = Snapshot.freeze(core);
        var changed = files.save(second, saved.manifest()); acknowledge(core, second);
        assertEquals(0, changed.keySegmentsWritten()); assertEquals(1, changed.amountPagesWritten());
        assertEquals(saved.manifest().items().get(0).keys(), changed.manifest().items().get(0).keys());
        assertEquals(Integer.MAX_VALUE - 3, files.load(core.worldId, core.diskId).items.amount(stone));
    }

    @Test void bothTablesRoundTripAmountsAboveIntAndReadLegacyAmountPages() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(1024);
        FrozenKey stone = FrozenKey.item(new ItemStack(Items.STONE));
        FrozenKey water = FrozenKey.fluid(new FluidStack(Fluids.WATER, 1));
        long itemAmount = Integer.MAX_VALUE + 123L;
        long fluidAmount = Integer.MAX_VALUE + 456L;
        core.insert(stone, itemAmount, true);
        core.insert(water, fluidAmount, true);

        files.save(Snapshot.freeze(core), null);
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);

        assertEquals(itemAmount, loaded.items.amount(stone));
        assertEquals(fluidAmount, loaded.fluids.amount(water));

        ByteArrayOutputStream legacy = new ByteArrayOutputStream();
        ByteArrayOutputStream modern = new ByteArrayOutputStream();
        try (DataOutputStream oldOutput = new DataOutputStream(legacy);
             DataOutputStream newOutput = new DataOutputStream(modern)) {
            for (int index = 0; index < ResourceTable.PAGE_SIZE; index++) {
                oldOutput.writeInt(index + 1);
                newOutput.writeLong(Integer.MAX_VALUE + (long) index + 1L);
            }
        }
        assertEquals(1L, DiskFileStore.readAmounts(legacy.toByteArray())[0]);
        assertEquals(Integer.MAX_VALUE + 1L,
                DiskFileStore.readAmounts(modern.toByteArray())[0]);
    }

    @Test void failedManifestCommitKeepsAllOldAmountsAndAllowsRetry() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(1024);
        FrozenKey stone = UnifiedDiskCoreTest.variant(1), water = FrozenKey.fluid(new FluidStack(Fluids.WATER, 1));
        core.insert(stone, 7, true); core.insert(water, 11, true);
        core.insertMagic(MagicResourceKind.SOURCE, 42, true);
        Snapshot first = Snapshot.freeze(core); var saved = files.save(first, null); acknowledge(core, first);
        core.insert(stone, 4, true); core.insert(water, 8, true);
        core.insertMagic(MagicResourceKind.SOURCE, 10, true);
        DiskFileStore broken = new DiskFileStore(root, () -> { throw new IOException("故障注入"); });
        assertThrows(IOException.class, () -> broken.save(Snapshot.freeze(core), saved.manifest()));
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(7, loaded.items.amount(stone)); assertEquals(11, loaded.fluids.amount(water));
        assertEquals(42, loaded.magicAmount(MagicResourceKind.SOURCE));
        assertTrue(core.dirty());
        files.save(Snapshot.freeze(core), saved.manifest());
        loaded = files.load(core.worldId, core.diskId);
        assertEquals(11, loaded.items.amount(stone)); assertEquals(19, loaded.fluids.amount(water));
        assertEquals(52, loaded.magicAmount(MagicResourceKind.SOURCE));
    }

    @Test void corruptOrMissingPageAndForeignWorldCannotBecomeEmptyStorage() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        core.insert(UnifiedDiskCoreTest.variant(1), 7, true);
        var saved = files.save(Snapshot.freeze(core), null);
        assertThrows(IOException.class, () -> files.load(UUID.randomUUID(), core.diskId));
        assertThrows(IOException.class, () -> files.load(core.worldId, UUID.randomUUID()));
        Path amountPage = root.resolve(core.diskId.toString()).resolve(saved.manifest().items().get(0).amounts());
        byte[] bytes = Files.readAllBytes(amountPage); bytes[30] ^= 1; Files.write(amountPage, bytes);
        assertThrows(IOException.class, () -> files.load(core.worldId, core.diskId));
    }

    @Test void failedCommitAfterRebuildingDamagedPageKeepsRecoveryBaseAndCanRetry() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        FrozenKey key = UnifiedDiskCoreTest.variant(1);
        core.insert(key, 7, true);
        Snapshot first = Snapshot.freeze(core);
        var previous = files.save(first, null);
        acknowledge(core, first);
        core.insert(key, 11, true);
        core.insertMagic(MagicResourceKind.MANA, 250, true);
        var current = files.save(Snapshot.freeze(core), previous.manifest());
        Path amountPage = root.resolve(core.diskId.toString()).resolve(current.manifest().items().get(0).amounts());
        Files.write(amountPage, new byte[]{1});

        var recovered = files.loadCheckpoint(core.worldId, core.diskId, 0, 0);
        recovered.core().insert(key, 11, true);
        var next = Snapshot.freeze(recovered.core());
        DiskFileStore broken = new DiskFileStore(root, () -> { throw new IOException("故障注入"); });
        assertThrows(IOException.class, () -> broken.save(next, recovered.manifest(), recovered.recovered()));
        assertEquals(previous.manifest(), files.manifest(core.diskId));
        assertEquals(7, files.load(core.worldId, core.diskId).items.amount(key));

        files.save(next, recovered.manifest(), recovered.recovered());
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(18, loaded.items.amount(key));
        assertEquals(0, loaded.magicAmount(MagicResourceKind.MANA));
    }

    @Test void deletedSlotReusedAfterReloadPreservesTypeBucketOrder() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        FrozenKey one = UnifiedDiskCoreTest.variant(1), two = UnifiedDiskCoreTest.variant(2), three = UnifiedDiskCoreTest.variant(3);
        core.insert(one, 1, true); core.insert(two, 1, true);
        ResourceTable.Handle old = core.items.handle(one);
        core.extract(FrozenKey.Kind.ITEM, old.slot(), 1, true); core.insert(three, 1, true);
        files.save(Snapshot.freeze(core), null);
        UnifiedDiskCore loaded = files.load(core.worldId, core.diskId);
        assertEquals(two, loaded.items.key(loaded.items.first(Items.STONE)));
        assertFalse(loaded.items.valid(old));
        assertEquals(2, loaded.items.size());
    }

    @Test void largeKeyPagesAreSplitIntoBoundedSegments() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UnifiedDiskCore core = UnifiedDiskCoreTest.core(512);
        for (int i = 0; i < 10; i++) {
            ItemStack stack = new ItemStack(Items.STONE);
            byte[] bytes = new byte[500000]; Arrays.fill(bytes, (byte) i);
            stack.getOrCreateTag().putByteArray("large", bytes);
            core.insert(FrozenKey.item(stack), 1, true);
        }
        var saved = files.save(Snapshot.freeze(core), null);
        assertTrue(saved.manifest().items().get(0).keys().size() >= 2);
        assertEquals(10, files.load(core.worldId, core.diskId).items.size());
    }

    @Test void worldIdentityIsStableAndCorruptionFails() throws Exception {
        DiskFileStore files = new DiskFileStore(root);
        UUID world = files.worldIdentity(); assertEquals(world, files.worldIdentity());
        Files.write(root.resolve("world.bin"), new byte[5]);
        assertThrows(IOException.class, files::worldIdentity);
    }
}
