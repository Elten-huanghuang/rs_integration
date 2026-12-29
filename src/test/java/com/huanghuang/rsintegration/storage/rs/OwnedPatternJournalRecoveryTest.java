package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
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
}
