package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternDisk;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.PatternCheckpoint;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.autocrafting.ICraftingManager;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 自有归属的真实单文件写前证据与异常重启负例；真实双进程存档另由 Forge 测试验证。 */
class OwnedPatternJournalRecoveryTest extends BootstrapTest {
    @TempDir Path directory;

    private MinecraftServer server() throws Exception {
        Files.createDirectories(directory.resolve("data"));
        MinecraftServer server = mock(MinecraftServer.class);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(directory);
        return server;
    }

    private CompoundTag disk() throws Exception {
        return NbtIo.readCompressed(directory.resolve("data/rs_integration_owned_patterns.dat").toFile())
                .getCompound("data");
    }

    private static CompoundTag task(UUID task, UUID owner, UUID parent, UUID nonce, UUID anchor, UUID epoch) {
        CompoundTag tag = new CompoundTag();
        tag.putUUID("task", task); tag.putUUID("owner", owner); tag.putUUID("parent", parent);
        tag.putUUID("nonce", nonce); tag.putUUID("lifetime", anchor); tag.putUUID("checkpoint", epoch);
        tag.putBoolean("checkpointReady", true);
        return tag;
    }

    private record UnifiedSaved(DiskFileStore files, Path root, PatternDisk disk,
                                DiskFileStore.Manifest before, DiskFileStore.Manifest after,
                                PatternCheckpoint proof) {}

    /** 使用真实页面、清单和资源变动，不用伪造 commit 或库存摘要。 */
    private UnifiedSaved unifiedWithSixExtracted() throws Exception {
        Path root = directory.resolve("data/rs_integration/unified_disks");
        var files = new DiskFileStore(root);
        var disk = new PatternDisk(files.worldIdentity(), UUID.randomUUID());
        var core = new UnifiedDiskCore(disk.world(), disk.disk(), null,
                new UnifiedDiskCore.Limits(512, 512, 64 * 1024, 1024 * 1024));
        ItemStack material = new ItemStack(Items.IRON_INGOT);
        assertEquals(600, core.insertItem(material, 600, true));
        var before = files.save(Snapshot.freeze(core), null).manifest();
        // 从真正的前一检查点重新加载，保证脏页和保存代次也实际生效。
        core = files.load(disk.world(), disk.disk());
        assertEquals(6, core.extract(FrozenKey.Kind.ITEM, core.items.exactSlot(material), 6, true));
        var after = files.save(Snapshot.freeze(core), before).manifest();
        assertEquals(594, files.load(disk.world(), disk.disk()).items.total());
        return new UnifiedSaved(files, root, disk, before, after, files.capturePatternCheckpoint(disk, after));
    }

    @Test void incompleteDiskSetAndMalformedDuplicateBlockOnlyTheirOwnNetworks() throws Exception {
        var server = server();
        var first = unifiedWithSixExtracted();
        var second = unifiedWithSixExtracted();
        UUID partial = UUID.randomUUID(), duplicate = UUID.randomUUID(), intact = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.sealCleanCheckpoint(server, Set.of(partial, duplicate, intact), epoch,
                Map.of(partial, List.of(first.proof(), second.proof()), intact, List.of(first.proof())));
        var saved = disk();
        var rows = saved.getList("cleanNetworks", Tag.TAG_COMPOUND);
        for (var raw : rows) {
            var row = (CompoundTag) raw;
            if (partial.equals(row.getUUID("anchor"))) {
                row.getList("unifiedDisks", Tag.TAG_COMPOUND).remove(1);
            }
        }
        var broken = new CompoundTag();
        broken.putUUID("anchor", duplicate);
        rows.add(broken);

        var reopened = new OwnedPatternJournal(saved);
        assertNull(reopened.openRecovery(server, partial));
        assertNull(reopened.openRecovery(server, duplicate));
        assertEquals(epoch, reopened.openRecovery(server, intact));
        assertEquals(2, disk().getList("rejectedUnifiedCheckpoints", Tag.TAG_COMPOUND).size());
    }

    @Test void verifiedUnifiedDiskPermitsOnlyOriginalNetworkExactlyOnce() throws Exception {
        var server = server();
        var unified = unifiedWithSixExtracted();
        UUID anchor = UUID.randomUUID(), other = UUID.randomUUID(), epoch = UUID.randomUUID();
        UUID owner = UUID.randomUUID(), taskId = UUID.randomUUID(), parent = UUID.randomUUID();
        UUID nonce = UUID.randomUUID(), oldRuntime = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        var task = task(taskId, owner, parent, nonce, anchor, epoch);
        task.putBoolean("checkpointUnifiedRequired", true);
        assertTrue(journal.add(taskId, owner, parent, nonce, task::copy, task::copy));
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), anchor, oldRuntime, owner, 6));
        journal.checkpointEscrow(anchor, oldRuntime, epoch, true);
        journal.sealCleanCheckpoint(server, Set.of(anchor, other), epoch, Map.of(anchor, List.of(unified.proof())));
        var reopened = new OwnedPatternJournal(disk());
        assertEquals(epoch, reopened.openRecovery(server, other));
        assertNull(reopened.recoveryRecord(taskId, other, epoch));
        assertNull(reopened.recoveryRecord(taskId, anchor, epoch));
        assertEquals(epoch, reopened.openRecovery(server, anchor));
        assertEquals(List.of(unified.proof()), reopened.acceptedUnifiedCheckpoints(anchor));
        assertNotNull(reopened.recoveryRecord(taskId, anchor, epoch));
        assertEquals(6, reopened.nextEscrow(anchor, UUID.randomUUID(), epoch).getInt("amount"));
        assertNull(new OwnedPatternJournal(disk()).openRecovery(server, anchor));
    }

    @Test void sameCommitDifferentContentAndCorruptPagesNeverRecoverSixExtraMaterials() throws Exception {
        var server = server();
        var unified = unifiedWithSixExtracted();
        UUID anchor = UUID.randomUUID(), other = UUID.randomUUID(), epoch = UUID.randomUUID();
        UUID owner = UUID.randomUUID(), taskId = UUID.randomUUID(), parent = UUID.randomUUID();
        UUID nonce = UUID.randomUUID(), oldRuntime = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        var task = task(taskId, owner, parent, nonce, anchor, epoch);
        task.putBoolean("checkpointUnifiedRequired", true);
        assertTrue(journal.add(taskId, owner, parent, nonce, task::copy, task::copy));
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), anchor, oldRuntime, owner, 6));
        journal.checkpointEscrow(anchor, oldRuntime, epoch, true);
        journal.sealCleanCheckpoint(server, Set.of(anchor, other), epoch, Map.of(anchor, List.of(unified.proof())));
        Path diskPath = unified.root().resolve(unified.disk().disk().toString());
        Path current = diskPath.resolve("manifest.bin");
        Path amounts = diskPath.resolve(unified.after().items().get(0).amounts());
        byte[] originalPage = Files.readAllBytes(amounts);
        byte[] savedJournal = Files.readAllBytes(directory.resolve("data/rs_integration_owned_patterns.dat"));
        try {
            Files.write(amounts, new byte[]{1, 2, 3});
            var corrupt = new OwnedPatternJournal(disk());
            assertNull(corrupt.openRecovery(server, anchor), "清单没改但其页面损坏，不能复活任务");
            assertNull(corrupt.recoveryRecord(taskId, anchor, epoch));
            assertNull(corrupt.nextEscrow(anchor, UUID.randomUUID(), epoch));
        } finally {
            Files.write(amounts, originalPage);
        }
        // 独立恢复相同初始文件，再模拟回退后复用 commit 数字且实际库存不同。
        Files.write(directory.resolve("data/rs_integration_owned_patterns.dat"), savedJournal);
        Files.copy(diskPath.resolve("manifest.previous.bin"), current, StandardCopyOption.REPLACE_EXISTING);
        var reverted = unified.files().load(unified.disk().world(), unified.disk().disk());
        assertEquals(600, reverted.items.total());
        assertEquals(1, reverted.insertItem(new ItemStack(Items.IRON_INGOT), 1, true));
        var replay = unified.files().save(Snapshot.freeze(reverted), unified.before()).manifest();
        assertEquals(unified.after().commit(), replay.commit());
        assertNotEquals(unified.proof(), unified.files().capturePatternCheckpoint(unified.disk(), replay));
        var reloaded = new OwnedPatternJournal(disk());
        assertEquals(epoch, reloaded.openRecovery(server, other), "仅使用普通 RS 原版盘的网络不被连带冻结");
        assertNull(reloaded.openRecovery(server, anchor));
        assertNull(reloaded.recoveryRecord(taskId, anchor, epoch));
        assertNull(reloaded.nextEscrow(anchor, UUID.randomUUID(), epoch));
        assertEquals(601, unified.files().load(unified.disk().world(), unified.disk().disk()).items.total());
        var evidence = disk();
        assertEquals(6, evidence.getList("networkOnly", Tag.TAG_COMPOUND).getCompound(0).getInt("amount"));
        assertEquals(1, evidence.getList("rejectedUnifiedCheckpoints", Tag.TAG_COMPOUND).size());
        assertNull(new OwnedPatternJournal(evidence).openRecovery(server, anchor));
    }

    @Test void mismatchedRsNetworkCheckpointCannotRenewOldUnifiedEscrowAtNextStop() throws Exception {
        var server = server();
        var unified = unifiedWithSixExtracted();
        UUID anchor = UUID.randomUUID(), epoch = UUID.randomUUID(), runtime = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), anchor, runtime, UUID.randomUUID(), 6));
        journal.checkpointEscrow(anchor, runtime, epoch, true);
        journal.sealCleanCheckpoint(server, Set.of(anchor), epoch, Map.of(anchor, List.of(unified.proof())));
        var boot = new OwnedPatternJournal(disk());
        assertNull(boot.openRecovery(server, anchor, UUID.randomUUID()));
        assertTrue(boot.acceptedUnifiedCheckpoints(anchor).isEmpty());
        var next = UUID.randomUUID();
        boot.checkpointEscrow(anchor, UUID.randomUUID(), next, false);
        boot.sealCleanCheckpoint(server, Set.of(anchor), next);
        var reopened = new OwnedPatternJournal(disk());
        assertEquals(next, reopened.openRecovery(server, anchor, next));
        assertNull(reopened.nextEscrow(anchor, UUID.randomUUID(), next));
        assertEquals(6, disk().getList("networkOnly", Tag.TAG_COMPOUND).getCompound(0).getInt("amount"));
    }

    @Test void unverifiedSeparateDiskSaveLeavesSixEscrowSealedDespiteNormalRsCheckpoint() throws Exception {
        var server = server();
        var unified = unifiedWithSixExtracted();
        // 原生 RS 与归墟分别持久化；归墟回退到抽取前，RS 文件正常保留实物六件。
        Path diskPath = unified.root().resolve(unified.disk().disk().toString());
        Files.copy(diskPath.resolve("manifest.previous.bin"), diskPath.resolve("manifest.bin"),
                StandardCopyOption.REPLACE_EXISTING);
        UUID anchor = UUID.randomUUID(), other = UUID.randomUUID(), epoch = UUID.randomUUID();
        UUID owner = UUID.randomUUID(), taskId = UUID.randomUUID(), parent = UUID.randomUUID();
        UUID nonce = UUID.randomUUID(), oldRuntime = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        var task = task(taskId, owner, parent, nonce, anchor, epoch);
        task.putBoolean("checkpointUnifiedRequired", true);
        // 正常关闭虽有 RS 凭据，归墟保存失败则不得授予该锚的新的 clean checkpoint。
        task.putBoolean("checkpointReady", false);
        assertTrue(journal.add(taskId, owner, parent, nonce, task::copy, task::copy));
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), anchor, oldRuntime, owner, 6));
        journal.sealCleanCheckpoint(server, Set.of(other), epoch);
        var reloaded = new OwnedPatternJournal(disk());
        assertEquals(epoch, reloaded.openRecovery(server, other));
        assertNull(reloaded.openRecovery(server, anchor));
        assertNull(reloaded.recoveryRecord(taskId, anchor, epoch));
        assertNull(reloaded.nextEscrow(anchor, UUID.randomUUID(), epoch));
        assertEquals(600, unified.files().load(unified.disk().world(), unified.disk().disk()).items.total());
        assertEquals(6, disk().getList("networkOnly", Tag.TAG_COMPOUND).getCompound(0).getInt("amount"));
        assertTrue(reloaded.pendingNotice(owner) > 0);
    }

    @Test void checkpointIgnoresOnlyResourceOrderAndRetainsMultiplicity() {
        CompoundTag a = new CompoundTag(), b = new CompoundTag();
        a.putInt("Aa", 1);
        b.putInt("BB", 1);
        ListTag rows = new ListTag();
        rows.add(a); rows.add(b); rows.add(a.copy());
        CompoundTag saved = new CompoundTag();
        saved.put("ToExtractInitial", rows);
        CompoundTag live = saved.copy();
        ListTag other = live.getList("ToExtractInitial", Tag.TAG_COMPOUND);
        other.set(0, b.copy()); other.set(1, a.copy());
        assertTrue(NativePatternCheckpoint.matches(saved, live));
        other.set(2, b.copy());
        assertFalse(NativePatternCheckpoint.matches(saved, live));
        saved.put("Crafts", rows.copy());
        live.put("ToExtractInitial", rows.copy());
        live.put("Crafts", other.copy());
        assertFalse(NativePatternCheckpoint.matches(saved, live));

        ListTag slot0 = new ListTag(), slot0Reordered = new ListTag(), slot1 = new ListTag();
        slot0.add(a.copy()); slot0.add(b.copy());
        slot0Reordered.add(b.copy()); slot0Reordered.add(a.copy());
        slot1.add(a.copy());
        ListTag reqLeft = new ListTag(), reqRight = new ListTag(), reqSwapped = new ListTag();
        reqLeft.add(slot0); reqLeft.add(slot1);
        reqRight.add(slot0Reordered); reqRight.add(slot1.copy());
        reqSwapped.add(slot1.copy()); reqSwapped.add(slot0.copy());
        CompoundTag nodeLeft = new CompoundTag(), nodeRight = new CompoundTag(), nodeSwapped = new CompoundTag();
        nodeLeft.put("ItemsToUse", reqLeft);
        nodeRight.put("ItemsToUse", reqRight);
        nodeSwapped.put("ItemsToUse", reqSwapped);
        ListTag craftsLeft = new ListTag(), craftsRight = new ListTag(), craftsSwapped = new ListTag();
        craftsLeft.add(nodeLeft); craftsRight.add(nodeRight); craftsSwapped.add(nodeSwapped);
        CompoundTag nestedSaved = new CompoundTag(), nestedLive = new CompoundTag(), nestedSwapped = new CompoundTag();
        nestedSaved.put("Crafts", craftsLeft);
        nestedLive.put("Crafts", craftsRight);
        nestedSwapped.put("Crafts", craftsSwapped);
        assertTrue(NativePatternCheckpoint.matches(nestedSaved, nestedLive));
        assertFalse(NativePatternCheckpoint.matches(nestedSaved, nestedSwapped));
    }

    @Test void unopenedNetworkSurvivesAnotherNetworksCleanStop() throws Exception {
        var server = server();
        var journal = new OwnedPatternJournal();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        assertEquals(0, journal.pendingNotice(owner));
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), b, UUID.randomUUID(), owner, 7));
        assertEquals(1, journal.pendingNotice(owner));
        journal.sealCleanCheckpoint(server, Set.of(a, b), first);
        var boot2 = new OwnedPatternJournal(disk());
        assertEquals(first, boot2.openRecovery(server, a));
        boot2.sealCleanCheckpoint(server, Set.of(a), second);
        var boot3 = new OwnedPatternJournal(disk());
        assertEquals(first, boot3.openRecovery(server, b));
        assertEquals(second, boot3.openRecovery(server, a));
        assertNull(new OwnedPatternJournal(disk()).openRecovery(server, b));
    }

    @Test void verifiedCleanCheckpointIsConsumedOnDiskBeforeAnyRecovery() throws Exception {
        MinecraftServer server = server();
        UUID task = UUID.randomUUID(), owner = UUID.randomUUID(), parent = UUID.randomUUID(), nonce = UUID.randomUUID();
        UUID anchor = UUID.randomUUID(), checkpoint = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        var saved = task(task, owner, parent, nonce, anchor, checkpoint);
        assertTrue(journal.add(task, owner, parent, nonce, saved::copy, saved::copy));
        journal.sealCleanCheckpoint(server, Set.of(anchor), checkpoint);
        assertEquals(checkpoint, disk().getList("cleanNetworks", Tag.TAG_COMPOUND).getCompound(0).getUUID("checkpoint"));
        var reloaded = new OwnedPatternJournal(disk());
        assertEquals(checkpoint, reloaded.openRecovery(server, anchor));
        assertTrue(disk().getList("cleanNetworks", Tag.TAG_COMPOUND).isEmpty());
        assertTrue(reloaded.recoveryRecord(task, anchor, checkpoint).getBoolean("unknown"),
                "读取未终态记录时必须先标待核对，证据并不自动派单");
        assertNull(reloaded.recoveryRecord(task, UUID.randomUUID(), checkpoint));
        assertNull(reloaded.recoveryRecord(task, anchor, UUID.randomUUID()));
        var crashAfterConsume = new OwnedPatternJournal(disk());
        assertNull(crashAfterConsume.openRecovery(server, anchor));
        assertFalse(crashAfterConsume.add(UUID.randomUUID(), owner, parent, nonce, saved::copy, saved::copy));
    }

    @Test void uncheckedTaskAndOtherOwnerNeverReceiveSuccessfulRecoveryOrNotice() throws Exception {
        var server = server();
        UUID task = UUID.randomUUID(), owner = UUID.randomUUID(), parent = UUID.randomUUID(), nonce = UUID.randomUUID();
        UUID anchor = UUID.randomUUID(), epoch = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        var saved = task(task, owner, parent, nonce, anchor, epoch);
        saved.putBoolean("checkpointReady", false);
        assertTrue(journal.add(task, owner, parent, nonce, saved::copy, saved::copy));
        journal.sealCleanCheckpoint(server, Set.of(anchor), epoch);
        var reload = new OwnedPatternJournal(disk());
        assertEquals(epoch, reload.openRecovery(server, anchor));
        assertNull(reload.recoveryRecord(task, anchor, epoch));
        assertEquals(0, reload.pendingNotice(UUID.randomUUID()));
        assertEquals(1, reload.pendingNotice(owner));
        assertEquals(0, reload.pendingNotice(owner));
    }

    private static CompoundTag escrow(UUID id, UUID anchor, UUID runtime, UUID owner, int amount) {
        CompoundTag receipt = new CompoundTag();
        receipt.putUUID("receipt", id); receipt.putUUID("anchor", anchor);
        receipt.putUUID("runtime", runtime); receipt.putUUID("owner", owner);
        ItemStack raw = new ItemStack(Items.IRON_INGOT);
        raw.setTag(new CompoundTag());
        receipt.put("stack", raw.save(new CompoundTag()));
        receipt.putInt("amount", amount);
        return receipt;
    }

    @Test void unopenedCleanEscrowDoesNotHideLaterManualNotice() throws Exception {
        MinecraftServer server = server();
        UUID owner = UUID.randomUUID(), anchor = UUID.randomUUID(), runtime = UUID.randomUUID(), epoch = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(UUID.randomUUID(), anchor, runtime, owner, 7));
        journal.checkpointEscrow(anchor, runtime, epoch);
        journal.sealCleanCheckpoint(server, Set.of(anchor), epoch);
        var restored = new OwnedPatternJournal(disk());
        assertEquals(0, restored.pendingNotice(owner));
        var failed = escrow(UUID.randomUUID(), anchor, runtime, owner, 3);
        failed.putBoolean("manual", true);
        restored.retainNetworkOnly(failed);
        assertEquals(1, restored.pendingNotice(owner));
    }

    @Test void exactEscrowPartialReceiptOnlyRemovesActualAcceptedAndCannotReplayFinal() {
        UUID id = UUID.randomUUID(), anchor = UUID.randomUUID(), runtime = UUID.randomUUID(), owner = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(id, anchor, runtime, owner, 511));
        assertNull(journal.nextEscrow(UUID.randomUUID(), runtime, null));
        CompoundTag actual = journal.nextEscrow(anchor, runtime, null);
        assertEquals(511, actual.getInt("amount"));
        assertTrue(actual.getCompound("stack").contains("tag", Tag.TAG_COMPOUND));
        journal.finishEscrow(anchor, id, 3, false);
        assertEquals(508, journal.nextEscrow(anchor, runtime, null).getInt("amount"));
        journal.finishEscrow(anchor, id, 508, false);
        assertFalse(journal.hasAnchoredEscrow(anchor));
        journal.finishEscrow(anchor, id, 508, false);
        assertTrue(journal.save(new CompoundTag()).getList("networkOnly", Tag.TAG_COMPOUND).isEmpty());
    }

    @Test void oldRuntimeWithoutRealCheckpointRetainsEvidenceButNeverBecomesWritable() {
        UUID id = UUID.randomUUID(), anchor = UUID.randomUUID(), oldRuntime = UUID.randomUUID(), owner = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(id, anchor, oldRuntime, owner, 7));
        assertNull(journal.nextEscrow(anchor, UUID.randomUUID(), null));
        assertFalse(journal.hasAnchoredEscrow(anchor));
        assertEquals(7, journal.save(new CompoundTag()).getList("networkOnly", Tag.TAG_COMPOUND)
                .getCompound(0).getInt("amount"));
        assertEquals(1, journal.pendingNotice(owner));
        assertEquals(0, journal.pendingNotice(UUID.randomUUID()));
    }

    @Test void normalCheckpointOnlyAllowsOriginalAnchorAndUnknownReceiptStaysSealed() throws Exception {
        var server = server();
        UUID id = UUID.randomUUID(), anchor = UUID.randomUUID(), oldRuntime = UUID.randomUUID(), owner = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(id, anchor, oldRuntime, owner, 107));
        journal.checkpointEscrow(anchor, oldRuntime, epoch);
        journal.sealCleanCheckpoint(server, Set.of(anchor), epoch);
        var reopened = new OwnedPatternJournal(disk());
        var acceptedEpoch = reopened.openRecovery(server, anchor);
        assertEquals(epoch, acceptedEpoch);
        UUID runtime = UUID.randomUUID();
        assertNull(reopened.nextEscrow(UUID.randomUUID(), runtime, acceptedEpoch));
        assertEquals(107, reopened.nextEscrow(anchor, runtime, acceptedEpoch).getInt("amount"));
        reopened.finishEscrow(anchor, id, 0, true);
        assertNull(reopened.nextEscrow(anchor, runtime, acceptedEpoch));
        assertTrue(reopened.save(new CompoundTag()).getList("networkOnly", Tag.TAG_COMPOUND)
                .getCompound(0).getBoolean("unknown"));
    }
    @Test void sameNetworkObjectWithChangedAnchorIsNotOriginalAuthority() {
        INetwork actual = mock(INetwork.class, withSettings().extraInterfaces(PatternNetworkIdentity.class));
        PatternNetworkIdentity identity = (PatternNetworkIdentity) actual;
        UUID original = UUID.randomUUID();
        UUID changed = UUID.randomUUID();
        when(identity.rsi$patternAnchor()).thenReturn(original, changed, null);
        assertTrue(OwnedPatternTasks.matchesAnchor(actual, original));
        assertFalse(OwnedPatternTasks.matchesAnchor(actual, original));
        assertFalse(OwnedPatternTasks.matchesAnchor(actual, original));
        assertFalse(OwnedPatternTasks.matchesAnchor(mock(INetwork.class), original));
    }
    @Test void unfinishedRealRefundIsUnknownEvenIfNormalCheckpointIsAttempted() throws Exception {
        var server = server();
        UUID id = UUID.randomUUID(), anchor = UUID.randomUUID(), runtime = UUID.randomUUID(), owner = UUID.randomUUID();
        UUID epoch = UUID.randomUUID();
        var journal = new OwnedPatternJournal();
        journal.retainNetworkOnly(escrow(id, anchor, runtime, owner, 17));
        assertTrue(journal.nextEscrow(anchor, runtime, null).getBoolean("moving"));
        assertNull(journal.nextEscrow(anchor, runtime, null));
        journal.checkpointEscrow(anchor, runtime, epoch);
        journal.sealCleanCheckpoint(server, Set.of(anchor), epoch);
        var stored = disk().getList("networkOnly", Tag.TAG_COMPOUND).getCompound(0);
        assertTrue(stored.getBoolean("moving"));
        assertFalse(stored.hasUUID("checkpoint"));
        var loaded = new OwnedPatternJournal(disk());
        assertEquals(epoch, loaded.openRecovery(server, anchor));
        assertNull(loaded.nextEscrow(anchor, UUID.randomUUID(), epoch));
        var pending = loaded.save(new CompoundTag()).getList("networkOnly", Tag.TAG_COMPOUND).getCompound(0);
        assertTrue(pending.getBoolean("unknown"));
        assertEquals(17, pending.getInt("amount"));
    }

    private static INetwork ownedNetwork(UUID anchor) {
        var network = mock(INetwork.class, withSettings().extraInterfaces(PatternNetworkIdentity.class));
        var identity = (PatternNetworkIdentity) network;
        when(identity.rsi$ensurePatternAnchor()).thenReturn(anchor);
        when(identity.rsi$patternAnchor()).thenReturn(anchor);
        ICraftingManager manager = mock(ICraftingManager.class);
        when(network.getCraftingManager()).thenReturn(manager);
        return network;
    }

    private record Prepared(ICraftingTask task, OwnedPatternTasks.Claim claim) {}

    private static OwnedPatternTasks.Claim prepare(MinecraftServer server, OwnedPatternJournal journal, INetwork network) {
        return prepared(server, journal, network).claim();
    }

    private static Prepared prepared(MinecraftServer server, OwnedPatternJournal journal, INetwork network) {
        var nativeTask = mock(ICraftingTask.class, withSettings().extraInterfaces(OwnedPatternMarker.class));
        UUID task = UUID.randomUUID();
        when(nativeTask.getId()).thenReturn(task);
        when(nativeTask.writeToNbt(any(CompoundTag.class))).thenAnswer(invocation -> {
            CompoundTag nativeEvidence = invocation.getArgument(0);
            nativeEvidence.putUUID("actualTask", task);
            return nativeEvidence;
        });
        var reference = new StorageReference(RefinedStorageIds.BACKEND, "v1|minecraft:overworld@0,0,0");
        var key = new OwnedPatternTasks.OwnerKey(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), reference,
                PatternTarget.of(new ItemStack(Items.IRON_INGOT)), 1);
        var claim = OwnedPatternTasks.claimPrepared(key, nativeTask, network, server, journal);
        assertNotNull(claim);
        var marker = (OwnedPatternMarker) nativeTask;
        when(marker.rsi$patternNonce()).thenReturn(key.nonce());
        when(marker.rsi$patternOwner()).thenReturn(key.owner());
        when(marker.rsi$patternParent()).thenReturn(key.parent());
        UUID anchor = ((PatternNetworkIdentity) network).rsi$patternAnchor();
        when(marker.rsi$patternNetwork()).thenReturn(anchor);
        when(network.getCraftingManager().getTask(task)).thenReturn(nativeTask);
        return new Prepared(nativeTask, claim);
    }

    private static Prepared registered(MinecraftServer server, OwnedPatternJournal journal, INetwork network) {
        var prepared = prepared(server, journal, network);
        assertTrue(prepared.claim().markStartAttempted());
        prepared.claim().startReturned(true);
        prepared.claim().registered();
        assertTrue(prepared.claim().isRegistered());
        return prepared;
    }

    @Test void unloadingFreezesEntireBatchInOneVerifiedWriteAndRetainsLaterEvidence() throws Exception {
        var server = server();
        when(server.isSameThread()).thenReturn(true);
        var journal = spy(new OwnedPatternJournal());
        UUID anchor = UUID.randomUUID();
        var network = ownedNetwork(anchor);
        var claims = new ArrayList<OwnedPatternTasks.Claim>();
        try {
            for (int i = 0; i < 8; i++) claims.add(prepare(server, journal, network));
            assertTrue(journal.recoveryTasks(anchor).isEmpty());
            assertTrue(OwnedPatternTasks.hasTrackedOwners(network));
            clearInvocations(journal);

            OwnedPatternTasks.networkRemoved(network);

            verify(journal, times(1)).persist(server);
            assertFalse(journal.isDirty(), "冻结后的账本必须真实持久确认");
            assertFalse(OwnedPatternTasks.hasTrackedOwners(network));
            var archived = journal.recoveryTasks(anchor);
            assertEquals(8, archived.size(), "活任务方法引用必须全数转成纯 NBT 封存记录");
            var frozen = disk().getList("entries", Tag.TAG_COMPOUND);
            assertEquals(8, frozen.size());
            for (int i = 0; i < frozen.size(); i++) {
                var row = frozen.getCompound(i);
                assertTrue(row.getBoolean("unknown"));
                assertFalse(row.getBoolean("settled"));
                assertFalse(row.getBoolean("checkpointReady"));
                assertEquals(row.getUUID("task"), row.getCompound("nativeEvidence").getUUID("actualTask"));
                assertTrue(archived.contains(row.getUUID("task")));
            }
            assertTrue(claims.stream().allMatch(OwnedPatternTasks.Claim::unknown));

            // 原生 start 尚在回调栈中时，可能先收到卸载通知，随后才拿到真实来源异常证据。
            var claim = claims.get(0);
            CompoundTag late = new CompoundTag();
            late.putInt("actualObserved", 37);
            claim.startThrew(late);
            var further = new CompoundTag();
            further.putInt("actualObserved", 38);
            claim.startThrew(further);
            claim.parentSettled();
            assertTrue(journal.persist(server));
            var reloaded = new OwnedPatternJournal(disk());
            assertNull(reloaded.recoveryRecord(claim.taskId(), anchor, UUID.randomUUID()));
            assertFalse(reloaded.add(UUID.randomUUID(), claim.key().owner(), claim.key().parent(),
                    claim.key().nonce(), CompoundTag::new, CompoundTag::new));
            CompoundTag row = disk().getList("entries", Tag.TAG_COMPOUND).stream().map(tag -> (CompoundTag) tag)
                    .filter(entry -> claim.taskId().equals(entry.getUUID("task"))).findFirst().orElseThrow();
            assertTrue(row.getBoolean("parentDone"));
            assertEquals(late, row.getCompound("sourceEvidence"));
            assertEquals(further, row.getList("additionalSourceEvidence", Tag.TAG_COMPOUND).getCompound(0));
            assertEquals(claim.taskId(), row.getCompound("nativeEvidence").getUUID("actualTask"));
        } finally {
            OwnedPatternTasks.finishNormalStop(server);
        }
    }

    @Test void matchedStartHoldingAfterSynchronousUnloadStillPersistsFinalSourceEvidence() throws Exception {
        for (boolean unloaded : List.of(true, false)) for (int observed : List.of(2, 4)) {
            var server = server();
            when(server.isSameThread()).thenReturn(true);
            var journal = spy(new OwnedPatternJournal());
            var network = ownedNetwork(UUID.randomUUID());
            try (var fence = new NativePatternExtractionFence.Scope(network, Action.PERFORM)) {
                var claim = prepare(server, journal, network);
                assertTrue(claim.markStartAttempted());
                var item = new ItemStack(Items.RAW_IRON, 4);
                var source = new ItemStorageDisk(mock(ServerLevel.class), 1000, UUID.randomUUID());
                assertTrue(fence.expect(item, 4));
                assertTrue(fence.beforeSource(source, item, 4, IComparer.COMPARE_NBT, Action.PERFORM));
                if (unloaded) OwnedPatternTasks.networkRemoved(network);
                assertTrue(fence.afterSource(source, item, 4, item.copyWithCount(observed)));
                assertFalse(fence.uncertain());
                assertTrue(fence.holdingMatches(Map.of(FrozenKey.item(item), (long) observed)));
                assertEquals(observed == 4, fence.complete());
                clearInvocations(journal);

                NativePatternTaskCommands.finishObservedStart(claim, fence, observed == 4);

                if (unloaded) {
                    verify(journal, times(1)).persist(server);
                    var row = disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0);
                    assertTrue(row.getBoolean("unknown"));
                    assertFalse(row.getBoolean("startReturned"));
                    assertFalse(claim.markStartAttempted());
                    assertFalse(OwnedPatternTasks.canCancel(claim));
                    var evidence = row.getCompound("sourceEvidence").getList("observed", Tag.TAG_COMPOUND);
                    assertEquals(1, evidence.size());
                    assertEquals(observed, evidence.getCompound(0).getInt("observed"));
                    assertEquals(4, evidence.getCompound(0).getInt("expected"));
                    assertEquals(claim.taskId(), row.getCompound("nativeEvidence").getUUID("actualTask"));
                } else {
                    verify(journal, never()).persist(server);
                    var row = journal.save(new CompoundTag()).getList("entries", Tag.TAG_COMPOUND).getCompound(0);
                    assertTrue(row.getBoolean("startReturned"));
                    assertFalse(row.getBoolean("unknown"));
                    assertEquals(observed < 4, row.getBoolean("cancelRequested"));
                    assertFalse(row.contains("sourceEvidence"));
                }
            } finally {
                OwnedPatternTasks.finishNormalStop(server);
            }
        }
    }

    @Test void stagedRootCapturedBeforeUnloadRemainsInFrozenEvidenceOnBothOuterOutcomes() throws Exception {
        for (boolean success : List.of(true, false)) {
            var server = server();
            when(server.isSameThread()).thenReturn(true);
            var journal = new OwnedPatternJournal();
            var network = ownedNetwork(UUID.randomUUID());
            try {
                var prepared = registered(server, journal, network);
                Runnable receive = () -> OwnedPatternTasks.trackedIngress(network, () -> {
                    assertEquals(1, OwnedPatternTasks.captureRoot(prepared.task(), network,
                            new ItemStack(Items.IRON_INGOT), 1, Action.PERFORM));
                    OwnedPatternTasks.networkRemoved(network);
                    if (!success) throw new IllegalStateException("外层回件异常");
                    return true;
                });
                if (success) receive.run(); else assertThrows(IllegalStateException.class, receive::run);

                var row = disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0);
                assertTrue(row.getBoolean("unknown"));
                assertEquals(0, row.getInt("confirmed"));
                assertEquals(0, row.getInt("published"));
                assertEquals(1, row.getList("held", Tag.TAG_COMPOUND).getCompound(0).getInt("amount"));
                assertEquals(prepared.claim().taskId(), row.getCompound("nativeEvidence").getUUID("actualTask"));
                assertFalse(prepared.claim().hasPending());
            } finally {
                OwnedPatternTasks.finishNormalStop(server);
            }
        }
    }

    @Test void cancellationReceiptsFormedAfterUnloadStayWithExactOldTaskEvenWhenOuterCallThrows() throws Exception {
        for (boolean success : List.of(true, false)) {
            var server = server();
            when(server.isSameThread()).thenReturn(true);
            var journal = new OwnedPatternJournal();
            var network = ownedNetwork(UUID.randomUUID());
            try {
                var prepared = registered(server, journal, network);
                var offered = new ItemStack(Items.IRON_INGOT, 3);
                var water = new FluidStack(Fluids.WATER, 100);
                var other = ownedNetwork(UUID.randomUUID());
                OwnedPatternTasks.nativeCancel(prepared.task(), network, () -> {
                    OwnedPatternTasks.networkRemoved(network);
                    assertFalse(OwnedPatternTasks.canWriteOwned(prepared.task(), network));
                    OwnedPatternTasks.rejectedItem(prepared.task(), other, offered, 3, offered.copyWithCount(3));
                    OwnedPatternTasks.rejectedItem(prepared.task(), network, offered, 3, offered.copyWithCount(2));
                    OwnedPatternTasks.rejectedFluid(prepared.task(), network, water, 100, new FluidStack(water, 80));
                    if (!success) throw new IllegalStateException("真实取消外层异常");
                });

                // 调用栈已退出，迟来的无归属回调也不得往已封存任务添加实物。
                OwnedPatternTasks.rejectedItem(prepared.task(), network, offered, 3, offered);
                var row = disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0);
                assertTrue(row.getBoolean("unknown"));
                assertFalse(prepared.claim().cancelled());
                assertFalse(OwnedPatternTasks.canCancel(prepared.claim()));
                var items = row.getList("refundItems", Tag.TAG_COMPOUND);
                assertEquals(1, items.size());
                assertEquals(2, items.getCompound(0).getInt("amount"));
                var fluids = row.getList("refundFluids", Tag.TAG_COMPOUND);
                assertEquals(1, fluids.size());
                assertEquals(80, fluids.getCompound(0).getInt("Amount"));
                assertEquals(prepared.claim().taskId(), row.getCompound("nativeEvidence").getUUID("actualTask"));
                assertFalse(journal.isDirty());
            } finally {
                OwnedPatternTasks.finishNormalStop(server);
            }
        }
    }

    @Test void batchPersistenceFailureRetainsUnknownEvidenceAndBlocksNonceUntilRealRetry() throws Exception {
        var server = server();
        when(server.isSameThread()).thenReturn(true);
        UUID anchor = UUID.randomUUID();
        var network = ownedNetwork(anchor);
        var journal = spy(new OwnedPatternJournal());
        try {
            var claim = prepare(server, journal, network);
            assertTrue(claim.markStartAttempted());
            doReturn(false).when(journal).persist(server);
            clearInvocations(journal);
            OwnedPatternTasks.networkRemoved(network);
            verify(journal, times(1)).persist(server);
            assertTrue(journal.isDirty());
            assertTrue(claim.unknown());
            assertFalse(claim.markStartAttempted());
            assertFalse(OwnedPatternTasks.hasTrackedOwners(network));
            assertEquals(List.of(claim.taskId()), journal.recoveryTasks(anchor));
            assertFalse(journal.add(UUID.randomUUID(), claim.key().owner(), claim.key().parent(),
                    claim.key().nonce(), CompoundTag::new, CompoundTag::new));
            assertTrue(disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0).getBoolean("startAttempted"));
            doCallRealMethod().when(journal).persist(server);
            assertTrue(journal.persist(server));
            var row = disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0);
            assertTrue(row.getBoolean("unknown"));
            assertEquals(claim.taskId(), row.getCompound("nativeEvidence").getUUID("actualTask"));
        } finally {
            OwnedPatternTasks.finishNormalStop(server);
        }
    }

    @Test void startExceptionWritesOnlyOnceUnlessFirstDurabilityAttemptFails() throws Exception {
        var server = server();
        when(server.isSameThread()).thenReturn(true);
        var journal = spy(new OwnedPatternJournal());
        var network = ownedNetwork(UUID.randomUUID());
        try {
            var claim = prepare(server, journal, network);
            assertTrue(claim.markStartAttempted());
            clearInvocations(journal);
            var evidence = new CompoundTag();
            evidence.putInt("observed", 4);
            claim.startThrew(evidence);
            assertTrue(claim.unknown());
            verify(journal, times(1)).persist(server);
            assertEquals(evidence, disk().getList("entries", Tag.TAG_COMPOUND).getCompound(0).getCompound("sourceEvidence"));
            claim.startThrew(evidence);
            verify(journal, times(1)).persist(server);

            var another = prepare(server, journal, network);
            assertTrue(another.markStartAttempted());
            clearInvocations(journal);
            doReturn(false).doCallRealMethod().when(journal).persist(server);
            another.startThrew(evidence);
            verify(journal, times(2)).persist(server);
            assertFalse(journal.isDirty());
            var stored = disk().getList("entries", Tag.TAG_COMPOUND).getCompound(1);
            assertTrue(stored.getBoolean("unknown"));
            assertTrue(stored.getBoolean("startAttempted"));
            assertEquals(evidence, stored.getCompound("sourceEvidence"));
        } finally {
            OwnedPatternTasks.finishNormalStop(server);
        }
    }

    @Test void expiredTerminalRecordsArePrunedBelowLimitButPendingEvidenceAndUnexpiredNoncesSurvive() {
        UUID owner = UUID.randomUUID(), parent = UUID.randomUUID(), anchor = UUID.randomUUID(), epoch = UUID.randomUUID();
        long now = System.currentTimeMillis();
        var expired = new ArrayList<UUID>();
        var retained = new ArrayList<UUID>();
        var records = new ListTag();
        for (int i = 0; i < 100; i++) {
            UUID nonce = UUID.randomUUID();
            expired.add(nonce);
            var terminal = task(UUID.randomUUID(), owner, parent, nonce, anchor, epoch);
            terminal.putBoolean("settled", true);
            terminal.putLong("updated", now - 180_000L);
            records.add(terminal);
        }
        for (String flag : Set.of("unknown", "moving", "held", "recent", "malformed")) {
            UUID nonce = UUID.randomUUID();
            retained.add(nonce);
            var entry = task(UUID.randomUUID(), owner, parent, nonce, anchor, epoch);
            entry.putBoolean("settled", true);
            entry.putLong("updated", now - 180_000L);
            if (flag.equals("recent")) entry.putLong("updated", now);
            else if (flag.equals("held")) {
                var held = new ListTag();
                var actual = new CompoundTag();
                actual.putInt("amount", 5);
                held.add(actual);
                entry.put("held", held);
            } else if (flag.equals("malformed")) entry.putString("refundItems", "无法解释的旧实物字段");
            else entry.putBoolean(flag, true);
            records.add(entry);
        }
        var tag = new CompoundTag();
        tag.put("entries", records);
        var journal = new OwnedPatternJournal(tag);
        var remaining = journal.save(new CompoundTag()).getList("entries", Tag.TAG_COMPOUND);
        assertTrue(remaining.size() < 100 + retained.size() && remaining.size() > retained.size(),
                "不必等到 2048 条才清理，也不能在一次保存中扫描并移除全部终态");
        assertEquals(remaining.size(), journal.recoveryTasks(anchor).size());
        for (int i = 0; i < 4; i++) journal.save(new CompoundTag());
        assertEquals(retained.size(), journal.save(new CompoundTag()).getList("entries", Tag.TAG_COMPOUND).size());
        assertEquals(retained.size(), journal.recoveryTasks(anchor).size());
        assertEquals(retained.size(), journal.receipts(owner, parent).size());
        for (UUID nonce : retained) {
            assertFalse(journal.add(UUID.randomUUID(), owner, parent, nonce, CompoundTag::new, CompoundTag::new));
        }
        assertTrue(journal.add(UUID.randomUUID(), owner, parent, expired.get(0), CompoundTag::new, CompoundTag::new));
    }

}
