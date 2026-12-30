package com.huanghuang.rsintegration.storage.disk.rs;

import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.storage.disk.core.ResourceTable.PageSnapshot;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskSummary;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore.Snapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnifiedDiskFailureTest extends BootstrapTest {
    @TempDir Path world;
    private MinecraftServer server;

    private byte[] missingPayload(FrozenKey.Kind kind) throws Exception {
        CompoundTag tag = new CompoundTag();
        if (kind == FrozenKey.Kind.ITEM) {
            tag.putString("id", "cthulhu_creatures:flesh_altar"); tag.putByte("Count", (byte) 1);
        } else {
            tag.putString("FluidName", "removed_mod:fluid"); tag.putInt("Amount", 1);
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        NbtIo.write(tag, new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    @ParameterizedTest @EnumSource(FrozenKey.Kind.class)
    void missingResourcesKeepKindAndRegistryIdForLocalizedAdvice(FrozenKey.Kind kind) throws Exception {
        var missing = assertThrows(FrozenKey.MissingResourceException.class, () -> FrozenKey.load(kind, missingPayload(kind)));
        assertEquals(kind, missing.kind());
        assertEquals(new ResourceLocation(kind == FrozenKey.Kind.ITEM ? "cthulhu_creatures:flesh_altar" : "removed_mod:fluid"),
                missing.resource());
        UnifiedDiskFailure failure = UnifiedDiskFailure.from(missing);
        TranslatableContents reason = (TranslatableContents) failure.reason().getContents();
        assertEquals("item.rs_integration.unified_storage_disk.failure." + (kind == FrozenKey.Kind.ITEM
                ? "missing_item" : "missing_fluid"), reason.getKey());
        assertEquals(missing.resource().toString(), reason.getArgs()[0]);
        assertEquals(missing.resource().getNamespace(), ((TranslatableContents) failure.action().getContents()).getArgs()[0]);
    }

    @Test void missingItemIsQuarantinedWithoutDisablingHealthyInventoriesAndNotifiesOwnerOncePerLogin() throws Exception {
        DiskFileStore files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        UUID worldId = files.worldIdentity(), disk = UUID.randomUUID(), owner = UUID.randomUUID();
        UnifiedDiskCore core = new UnifiedDiskCore(worldId, disk, owner, new UnifiedDiskCore.Limits(
                RSStorageConfig.diskLimit(RSStorageConfig.DISK_ITEM_ENTRIES),
                RSStorageConfig.diskLimit(RSStorageConfig.DISK_FLUID_ENTRIES), 1048576, 268435456));
        core.insertItem(new ItemStack(Items.STONE), 2, true);
        core.insertItem(new ItemStack(Items.DIAMOND), 5, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 548000, true);
        Snapshot snapshot = Snapshot.freeze(core);
        PageSnapshot page = snapshot.items().get(0);
        byte[][] keys = page.keys().clone(); keys[0] = missingPayload(FrozenKey.Kind.ITEM);
        PageSnapshot missingPage = new PageSnapshot(page.index(), page.keyRevision(), page.amountRevision(), keys,
                page.generations(), page.orders(), page.amounts());
        files.save(new Snapshot(worldId, disk, owner, core.limits, snapshot.itemPages(), snapshot.fluidPages(),
                List.of(missingPage), snapshot.fluids(), snapshot.coreMagic()), null);
        Path directory = world.resolve("data/rs_integration/unified_disks").resolve(disk.toString());
        List<Path> paths;
        try (var stream = Files.list(directory)) { paths = stream.sorted().toList(); }
        List<byte[]> original = paths.stream().map(path -> {
            try { return Files.readAllBytes(path); } catch (Exception e) { throw new AssertionError(e); }
        }).toList();

        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        ServerLevel level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        PlayerList players = mock(PlayerList.class); when(server.getPlayerList()).thenReturn(players);
        ServerPlayer player = mock(ServerPlayer.class);
        UnifiedDiskManager manager = UnifiedDiskManager.get(level);
        assertEquals(7, manager.summary(disk).items());
        assertEquals(548000, manager.summary(disk).fluids());
        assertNull(manager.entry(disk).error);
        assertEquals(1, manager.entry(disk).core.items.quarantinedSize());
        assertEquals(5, manager.entry(disk).core.items.total());
        assertEquals("item.rs_integration.unified_storage_disk.failure.quarantined",
                ((TranslatableContents) manager.failure(disk).reason().getContents()).getKey());
        assertEquals("cthulhu_creatures",
                ((TranslatableContents) manager.failure(disk).action().getContents()).getArgs()[0]);
        manager.tick();
        verifyNoInteractions(player);
        when(players.getPlayer(owner)).thenReturn(player);
        when(player.hasDisconnected()).thenReturn(true);
        manager.tick();
        when(player.hasDisconnected()).thenReturn(false);
        when(player.isRemoved()).thenReturn(true);
        manager.tick();
        verify(player, never()).sendSystemMessage(any(Component.class));
        when(player.isRemoved()).thenReturn(false);
        manager.tick(); manager.tick(); manager.notifyFailure(disk, owner);
        ArgumentCaptor<Component> messages = ArgumentCaptor.forClass(Component.class);
        verify(player, times(4)).sendSystemMessage(messages.capture());
        var lines = messages.getAllValues();
        assertTrue(lines.get(0).getStyle().isBold());
        assertEquals(List.of(ChatFormatting.YELLOW.getColor(), ChatFormatting.YELLOW.getColor(),
                        ChatFormatting.YELLOW.getColor(), ChatFormatting.GRAY.getColor()),
                lines.stream().map(line -> line.getStyle().getColor().getValue()).toList());
        assertEquals(manager.failure(disk).reason().getContents(), lines.get(1).getContents());
        assertEquals(manager.failure(disk).action().getContents(), lines.get(2).getContents());
        assertEquals("rsi.unified_disk.quarantine.notice",
                ((TranslatableContents) messages.getAllValues().get(0).getContents()).getKey());
        assertEquals("item.rs_integration.unified_storage_disk.failure.quarantine_preserved",
                ((TranslatableContents) messages.getAllValues().get(3).getContents()).getKey());
        manager.forgetTooltipPlayer(owner);
        manager.tick();
        verify(player, times(8)).sendSystemMessage(any(Component.class));
        manager.flush();
        UnifiedDiskManager.stop(server);
        for (int i = 0; i < paths.size(); i++) assertArrayEquals(original.get(i), Files.readAllBytes(paths.get(i)));
    }

    @Test void failureQueriesKeepEvictedHealthySummaryWithoutReloadingInventory() throws Exception {
        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        when(server.getTickCount()).thenReturn(1200);
        ServerLevel level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        UnifiedDiskManager manager = UnifiedDiskManager.get(level);
        UUID id = manager.create(UUID.randomUUID()).id();
        UnifiedDiskSummary summary = manager.summary(id);
        manager.tick();
        Files.delete(world.resolve("data/rs_integration/unified_disks").resolve(id.toString()).resolve("manifest.bin"));
        assertNull(manager.failure(id));
        assertEquals(summary, manager.summary(id));
        assertNull(manager.entry(id).core);
        assertNotNull(manager.failure(id));
        assertNull(manager.summary(id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"manifest", "item_key", "item_amount", "fluid_key", "fluid_amount"})
    void incompleteRestoreNamesMissingFileAndPreservesRemainingInventory(String missingPart) throws Exception {
        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        ServerLevel level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        UnifiedDiskManager manager = UnifiedDiskManager.get(level);
        UUID id = manager.create(null).id();
        manager.entry(id).core.insertItem(new ItemStack(Items.DIAMOND), 7, true);
        manager.entry(id).core.insertFluid(new FluidStack(Fluids.WATER, 1), 34000, true);
        UnifiedDiskManager.stop(server);
        DiskFileStore files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        var manifest = files.manifest(id);
        String name = switch (missingPart) {
            case "item_key" -> manifest.items().get(0).keys().get(0);
            case "item_amount" -> manifest.items().get(0).amounts();
            case "fluid_key" -> manifest.fluids().get(0).keys().get(0);
            case "fluid_amount" -> manifest.fluids().get(0).amounts();
            default -> "manifest.bin";
        };
        Path directory = world.resolve("data/rs_integration/unified_disks").resolve(id.toString());
        Path missing = directory.resolve(name);
        Files.delete(missing);
        // 此处验证没有任何完整检查点时，仍报告当前缺失文件。
        Files.delete(directory.resolve("manifest.previous.bin"));
        List<Path> remaining;
        try (var paths = Files.list(directory)) { remaining = paths.sorted().toList(); }
        List<byte[]> original = new ArrayList<>();
        for (Path path : remaining) original.add(Files.readAllBytes(path));

        manager = UnifiedDiskManager.get(level);
        assertNull(manager.entry(id).core);
        UnifiedDiskFailure failure = manager.failure(id);
        TranslatableContents reason = (TranslatableContents) failure.reason().getContents();
        assertEquals("item.rs_integration.unified_storage_disk.failure.missing_file_named", reason.getKey());
        assertEquals(name, reason.getArgs()[0]);
        assertEquals("item.rs_integration.unified_storage_disk.failure.restore_disk_backup",
                ((TranslatableContents) failure.action().getContents()).getKey());
        UnifiedDiskManager.stop(server);
        assertFalse(Files.exists(missing));
        for (int i = 0; i < remaining.size(); i++) assertArrayEquals(original.get(i), Files.readAllBytes(remaining.get(i)));
    }

    @AfterEach void stop() { if (server != null) UnifiedDiskManager.stop(server); }
}
