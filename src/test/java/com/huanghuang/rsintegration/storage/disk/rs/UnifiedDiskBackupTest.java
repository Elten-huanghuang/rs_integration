package com.huanghuang.rsintegration.storage.disk.rs;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.NoSuchFileException;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnifiedDiskBackupTest extends BootstrapTest {
    @TempDir Path world;
    private MinecraftServer server;
    private ServerLevel level;
    private UnifiedDiskManager manager;
    private DiskFileStore files;

    @BeforeEach void setup() {
        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        when(server.overworld()).thenReturn(level);
        doAnswer(invocation -> { invocation.<Runnable>getArgument(0).run(); return null; })
                .when(server).executeBlocking(any(Runnable.class));
        files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        manager = UnifiedDiskManager.get(level);
    }

    @AfterEach void stop() {
        UnifiedDiskManager.stop(server);
        UnifiedDiskManager.releasePatternStopWitness(server);
        RSStorageConfig.SPEC.setConfig(null);
    }

    @Test void patternCheckpointRejectsDirtyDiskWhenActualManifestReplacementFails() throws Exception {
        UUID id = manager.create(null).id();
        UUID identity = manager.worldId();
        UnifiedDiskCore core = manager.entry(id).core;
        var disk = new PatternDisk(identity, id);
        ItemStack material = new ItemStack(Items.IRON_INGOT);
        assertTrue(manager.ownsPatternCore(core));
        assertTrue(manager.ownsPatternDisk(disk));
        assertFalse(manager.ownsPatternCore(new UnifiedDiskCore(identity, id, null, core.limits)));
        assertFalse(manager.ownsPatternDisk(new PatternDisk(UUID.randomUUID(), id)));
        assertEquals(600, core.insertItem(material, 600, true));
        manager.flush();
        Path backup = world.resolve("data/rs_integration/unified_disks").resolve(id.toString())
                .resolve("manifest.previous.bin");
        Path hidden = backup.resolveSibling("previous-test-held.bin");
        Files.move(backup, hidden);
        Files.createDirectory(backup); // 实际原子替换失败，而不是模拟保存返回值。
        Files.writeString(backup.resolve("block-replace"), "test");
        try {
            assertEquals(6, core.extract(FrozenKey.Kind.ITEM, core.items.exactSlot(material), 6, true));
            assertEquals(594, core.items.total());
            assertTrue(UnifiedDiskManager.capturePatternCheckpoints(server, Set.of(disk)).isEmpty());
            assertTrue(core.dirty());
            assertEquals(600, files.load(identity, id).items.total());
        } finally {
            Files.delete(backup.resolve("block-replace"));
            Files.delete(backup);
            Files.move(hidden, backup);
        }
        // 下一次能成功提交，亦不能给之前失败的关闭补造旧水位。
        var proof = UnifiedDiskManager.capturePatternCheckpoints(server, Set.of(disk)).get(disk);
        assertNotNull(proof);
        assertEquals(594, files.load(identity, id).items.total());
        assertTrue(files.verifyPatternCheckpoint(proof, null));
        assertFalse(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(proof), true),
                "最终关闭尚未完成，不能凭当前清单先授权");
        assertEquals(1, core.insertItem(material, 1, true));
        assertFalse(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(proof), true));
        assertEquals(1, core.extract(FrozenKey.Kind.ITEM, core.items.exactSlot(material), 1, true));
        var finalProof = UnifiedDiskManager.capturePatternCheckpoints(server, Set.of(disk)).get(disk);
        assertNotNull(finalProof);
        UnifiedDiskManager.stop(server);
        assertTrue(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(finalProof), true),
                "管理器确实结束最终保存后才能消费实际关闭见证");
        assertEquals(594, files.load(identity, id).items.total());
    }

    @Test void laterDirtySaveFailureCannotVerifyOldHashAfterManagerHasStopped() throws Exception {
        UUID id = manager.create(null).id(), identity = manager.worldId();
        UnifiedDiskCore core = manager.entry(id).core;
        var disk = new PatternDisk(identity, id);
        ItemStack material = new ItemStack(Items.IRON_INGOT);
        assertEquals(594, core.insertItem(material, 594, true));
        var proof = UnifiedDiskManager.capturePatternCheckpoints(server, Set.of(disk)).get(disk);
        assertNotNull(proof);
        assertTrue(files.verifyPatternCheckpoint(proof, null));
        assertFalse(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(proof), true),
                "最终关闭尚未完成，不能凭当前清单先授权");
        assertEquals(1, core.insertItem(material, 1, true));
        Path backup = world.resolve("data/rs_integration/unified_disks").resolve(id.toString())
                .resolve("manifest.previous.bin");
        Path hidden = backup.resolveSibling("previous-test-held.bin");
        Files.move(backup, hidden);
        Files.createDirectory(backup);
        Files.writeString(backup.resolve("block-replace"), "test");
        try {
            UnifiedDiskManager.stop(server);
            assertNull(UnifiedDiskManager.existing(server));
            assertEquals(594, files.load(identity, id).items.total());
            assertTrue(files.verifyPatternCheckpoint(proof, null), "旧清单确实仍然匹配摘要");
            assertFalse(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(proof), true),
                    "归墟最后写失败且管理器已销毁也不能误认旧摘要为正常关闭");
        } finally {
            Files.delete(backup.resolve("block-replace"));
            Files.delete(backup);
            Files.move(hidden, backup);
        }
        UnifiedDiskManager.releasePatternStopWitness(server);
        assertFalse(UnifiedDiskManager.verifyPatternCheckpoints(server, List.of(proof), true),
                "已经消费的正常关闭见证不能在当前进程重新核发");
    }

    @Test void backupFreezesDiskFilesWhileInventoryKeepsChangingAndSavesAfterRelease() throws Exception {
        UUID id = manager.create(null).id();
        UnifiedDiskCore core = manager.entry(id).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 7, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 34000, true);
        Path restored = world.resolve("restored");
        UnifiedDiskBackup.run(server, () -> {
            core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
            core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
            when(server.getTickCount()).thenReturn(100); manager.tick(); manager.flush();
            assertTrue(core.dirty());
            assertThrows(IOException.class, () -> manager.create(null));
            Path sourceRoot = world.resolve("data/rs_integration/unified_disks");
            List<Path> sources;
            try (var paths = Files.walk(sourceRoot)) { sources = paths.filter(Files::isRegularFile).toList(); }
            for (Path source : sources) {
                Path destination = restored.resolve(sourceRoot.relativize(source));
                Files.createDirectories(destination.getParent()); Files.copy(source, destination);
            }
            return null;
        });
        UnifiedDiskCore backup = new DiskFileStore(restored).load(manager.worldId(), id);
        assertEquals(7, backup.items.total()); assertEquals(34000, backup.fluids.total());
        manager.flush();
        assertFalse(core.dirty());
        assertEquals(18, files.load(manager.worldId(), id).items.total());
        assertEquals(35000, files.load(manager.worldId(), id).fluids.total());
    }

    @Test void failedBackupReleasesPauseAndKeepsDirtyInventoryForNextSave() throws Exception {
        UUID id = manager.create(null).id();
        UnifiedDiskCore core = manager.entry(id).core;
        assertThrows(IOException.class, () -> UnifiedDiskBackup.run(server, () -> {
            core.insertItem(new ItemStack(Items.DIAMOND), 19, true);
            throw new IOException("备份读取失败");
        }));
        manager.flush();
        assertEquals(19, files.load(manager.worldId(), id).items.total());
    }

    @Test void oldFullBackupOverwritesNewSaveAndSurvivesAnotherSaveAndRestart() throws Exception {
        UUID id = manager.create(null).id(), identity = manager.worldId();
        UnifiedDiskCore core = manager.entry(id).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 7, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 34000, true);
        core.insertMagic(MagicResourceKind.MANA, 23000, true);
        Path sourceRoot = world.resolve("data/rs_integration/unified_disks");
        Path archive = world.resolve("old-backup.zip");
        UnifiedDiskBackup.run(server, () -> {
            try (ZipOutputStream output = new ZipOutputStream(Files.newOutputStream(archive));
                 var paths = Files.walk(sourceRoot)) {
                for (Path source : paths.filter(Files::isRegularFile).toList()) {
                    output.putNextEntry(new ZipEntry(world.relativize(source).toString().replace('\\', '/')));
                    Files.copy(source, output);
                    output.closeEntry();
                }
            }
            return null;
        });
        Path directory = sourceRoot.resolve(id.toString());
        Path oldAmount = directory.resolve(files.manifest(id).items().get(0).amounts());
        Files.setLastModifiedTime(oldAmount,
                FileTime.fromMillis(System.currentTimeMillis() - Duration.ofDays(2).toMillis()));
        for (int i = 0; i < 3; i++) {
            core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
            core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
            core.insertMagic(MagicResourceKind.MANA, 100, true);
            manager.flush();
        }
        assertFalse(Files.exists(oldAmount), "确保旧备份所需的页面已在新存档中回收");
        UUID newerDisk = manager.create(null).id();
        UnifiedDiskManager.stop(server);

        // 模拟退出游戏后直接解压覆盖，保留新存档中多出的目录和页面。
        try (ZipFile backup = new ZipFile(archive.toFile())) {
            for (ZipEntry entry : backup.stream().toList()) {
                Path destination = world.resolve(entry.getName());
                Files.createDirectories(destination.getParent());
                try (var input = backup.getInputStream(entry)) {
                    Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        manager = UnifiedDiskManager.get(level);
        assertEquals(identity, manager.worldId());
        assertTrue(Files.exists(sourceRoot.resolve(newerDisk.toString()).resolve("manifest.bin")));
        core = manager.entry(id).core;
        assertNotNull(core);
        assertEquals(7, core.items.total());
        assertEquals(34000, core.fluids.total());
        assertEquals(23000, core.magicAmount(MagicResourceKind.MANA));
        core.insertItem(new ItemStack(Items.DIAMOND), 2, true);
        UnifiedDiskManager.stop(server);
        manager = UnifiedDiskManager.get(level);
        assertEquals(9, manager.entry(id).core.items.total());
        assertEquals(34000, manager.entry(id).core.fluids.total());
        assertEquals(23000, manager.entry(id).core.magicAmount(MagicResourceKind.MANA));
    }

    @Test void corruptManifestFailsBackupBeforeCopyAndReleasesPause() throws Exception {
        UUID id = manager.create(null).id();
        Path manifest = world.resolve("data/rs_integration/unified_disks").resolve(id.toString())
                .resolve("manifest.bin");
        Files.write(manifest, new byte[] {1});
        assertThrows(IOException.class, () -> UnifiedDiskBackup.run(server, () -> {
            fail("不能继续生成检查点损坏的备份"); return null;
        }));
        assertNotNull(manager.create(null));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void damagedCurrentCheckpointRecoversPreviousInventoryAndCanSaveAgain(boolean damagePage) throws Exception {
        UUID id = manager.create(null).id();
        UnifiedDiskCore core = manager.entry(id).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 7, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 34000, true);
        core.insertMagic(MagicResourceKind.MANA, 23000, true);
        manager.flush();
        var previous = files.manifest(id);
        core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
        core.insertMagic(MagicResourceKind.MANA, 100, true);
        manager.flush();
        var current = files.manifest(id);
        UnifiedDiskManager.stop(server);

        Path directory = world.resolve("data/rs_integration/unified_disks").resolve(id.toString());
        Path backup = directory.resolve("manifest.previous.bin");
        byte[] previousBytes = Files.readAllBytes(backup);
        Files.write(directory.resolve(damagePage ? current.items().get(0).amounts() : "manifest.bin"),
                new byte[]{1});

        manager = UnifiedDiskManager.get(level);
        var entry = manager.entry(id);
        assertNull(entry.error);
        assertEquals(previous, entry.manifest);
        assertEquals(7, entry.core.items.total());
        assertEquals(34000, entry.core.fluids.total());
        assertEquals(23000, entry.core.magicAmount(MagicResourceKind.MANA));

        // 页损坏场景再写入相同数量，必须能够重建与坏页同名的内容寻址页。
        entry.core.insertItem(new ItemStack(Items.DIAMOND), damagePage ? 11 : 2, true);
        manager.flush();
        assertFalse(entry.core.dirty());
        assertArrayEquals(previousBytes, Files.readAllBytes(backup));
        assertEquals(damagePage ? 18 : 9, files.load(manager.worldId(), id).items.total());
        assertEquals(34000, files.load(manager.worldId(), id).fluids.total());
        assertEquals(23000, files.load(manager.worldId(), id).magicAmount(MagicResourceKind.MANA));
    }

    @Test void unreadablePreviousCheckpointAlsoRejectsTheDisk() throws Exception {
        UUID id = manager.create(null).id();
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 7, true);
        manager.flush();
        var previous = files.manifest(id);
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
        UnifiedDiskManager.stop(server);
        Path directory = world.resolve("data/rs_integration/unified_disks").resolve(id.toString());
        Path previousAmount = directory.resolve(previous.items().get(0).amounts());
        Path current = directory.resolve("manifest.bin");
        byte[] damaged = {1};
        Files.write(current, damaged);
        Files.delete(previousAmount);

        manager = UnifiedDiskManager.get(level);
        assertNull(manager.entry(id).core);
        assertNotNull(manager.entry(id).error);
        manager.flush();
        assertArrayEquals(damaged, Files.readAllBytes(current));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void freezingBeforeFileEnumerationPreventsMissingThirdAmountPage(boolean freeze) throws Exception {
        UUID id = manager.create(null).id();
        UnifiedDiskCore core = manager.entry(id).core;
        for (int index = 0; index < 1025; index++) {
            ItemStack stack = new ItemStack(Items.DIAMOND);
            stack.getOrCreateTag().putInt("variant", index);
            core.insertItem(stack, 1, true);
        }
        manager.flush();
        ItemStack changed = new ItemStack(Items.DIAMOND);
        changed.getOrCreateTag().putInt("variant", 1024);
        Path sourceRoot = world.resolve("data/rs_integration/unified_disks");
        Path restored = world.resolve("restored");
        UnifiedDiskBackup.Operation<Void> copy = () -> {
            List<Path> sources;
            try (var paths = Files.walk(sourceRoot)) { sources = paths.filter(Files::isRegularFile).toList(); }
            // 复现 FTB 遍历期间的服务器保存：新数量页在枚举之后生成，manifest 却已更新。
            core.insertItem(changed, 11, true);
            manager.flush();
            for (Path source : sources) {
                Path destination = restored.resolve(sourceRoot.relativize(source));
                Files.createDirectories(destination.getParent());
                Files.copy(source, destination);
            }
            return null;
        };
        if (freeze) UnifiedDiskBackup.run(server, copy);
        else copy.run();
        DiskFileStore backup = new DiskFileStore(restored);
        if (freeze) {
            assertEquals(1025, backup.load(manager.worldId(), id).items.total());
        } else {
            NoSuchFileException missing = assertThrows(NoSuchFileException.class, backup::prepareBackup);
            assertEquals(files.manifest(id).items().get(2).amounts(), Path.of(missing.getFile()).getFileName().toString());
            var checkpoint = backup.loadCheckpoint(manager.worldId(), id, 0, 0);
            assertTrue(checkpoint.recovered());
            assertTrue(checkpoint.manifest().commit() < backup.manifest(id).commit());
            assertEquals(1025, checkpoint.core().items.total());
        }
        manager.flush();
        assertEquals(1036, files.load(manager.worldId(), id).items.total());
    }

    @Test void missingPageFailsBackupBeforeCopyAndReleasesPause() throws Exception {
        UUID id = manager.create(null).id();
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 19, true); manager.flush();
        Path page = world.resolve("data/rs_integration/unified_disks").resolve(id.toString())
                .resolve(files.manifest(id).items().get(0).keys().get(0));
        Files.delete(page);
        assertThrows(IOException.class, () -> UnifiedDiskBackup.run(server, () -> {
            fail("不能继续生成缺页备份"); return null;
        }));
        assertNotNull(manager.create(null));
    }

    @Test void nestedBackupsOnlyResumeAfterLastLeaseAndCloseIsIdempotent() throws Exception {
        UUID id = manager.create(null).id();
        UnifiedDiskManager.BackupLease first = manager.beginBackup();
        try (UnifiedDiskManager.BackupLease second = manager.beginBackup()) {
            manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
            first.close(); first.close(); manager.flush();
            assertEquals(0, files.load(manager.worldId(), id).items.total());
        }
        manager.flush();
        assertEquals(11, files.load(manager.worldId(), id).items.total());
    }

    @Test void capacityExpansionIsDeferredDuringBackupAndPersistsAfterwards() throws Exception {
        CommentedConfig config = CommentedConfig.inMemory(); RSStorageConfig.SPEC.correct(config);
        config.set("unifiedDisk.maxItemEntries", 512); config.set("unifiedDisk.maxFluidEntries", 512);
        RSStorageConfig.SPEC.setConfig(config);
        UUID id = manager.create(null).id();
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 11, true);
        UnifiedDiskManager.stop(server);
        config.set("unifiedDisk.maxItemEntries", 262144); config.set("unifiedDisk.maxFluidEntries", 262144);
        RSStorageConfig.SPEC.setConfig(config); manager = UnifiedDiskManager.get(level);
        try (UnifiedDiskManager.BackupLease lease = manager.beginBackup()) {
            assertEquals(262144, manager.entry(id).core.limits.items());
            manager.flush();
            assertEquals(512, files.manifest(id).limits().items());
        }
        manager.flush();
        assertEquals(262144, files.manifest(id).limits().items());
        assertEquals(11, files.load(manager.worldId(), id).items.total());
    }

    @Test void shutdownSavesChangesAfterBackupThreadReleasesWithoutServerQueue() throws Exception {
        UUID id = manager.create(null).id(), identity = manager.worldId();
        UnifiedDiskManager.BackupLease lease = manager.beginBackup();
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 19, true);
        CompletableFuture<Void> release = CompletableFuture.runAsync(lease::close);
        UnifiedDiskManager.stop(server); release.join();
        assertEquals(19, files.load(identity, id).items.total());
    }
}
