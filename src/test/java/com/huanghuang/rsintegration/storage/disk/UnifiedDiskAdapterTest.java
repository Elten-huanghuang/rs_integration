package com.huanghuang.rsintegration.storage.disk;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.rs.*;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeProxy;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDiskListener;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.DiskDriveNetworkNode;
import com.refinedmods.refinedstorage.apiimpl.network.node.diskdrive.ItemDriveWrapperStorageDisk;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.items.IItemHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UnifiedDiskAdapterTest extends BootstrapTest {
    @SuppressWarnings("unchecked")
    @Test void fastItemMoveOnlyDebitsSimulatedCapacityAndKeepsTheFailedRefund() {
        var minecraft = mock(MinecraftServer.class);
        var network = mock(INetwork.class);
        IStorageDisk<ItemStack> disk = mock(IStorageDisk.class);
        var owner = UUID.randomUUID();
        var iron = new ItemStack(Items.IRON_INGOT, 10);
        var sourceAmount = new AtomicInteger(10);
        var targetAmount = new AtomicInteger();
        when(network.extractItem(any(), anyInt(), eq(0), any())).thenAnswer(call -> {
            int count = call.getArgument(1);
            if (call.getArgument(3) == Action.PERFORM) sourceAmount.addAndGet(-count);
            return iron.copyWithCount(count);
        });
        when(disk.insert(any(), anyInt(), any())).thenAnswer(call -> {
            int count = call.getArgument(1);
            boolean simulate = call.getArgument(2) == Action.SIMULATE;
            int accepted = simulate ? 6 : 2;
            if (!simulate) targetAmount.addAndGet(accepted);
            return iron.copyWithCount(count - accepted);
        });
        when(network.insertItem(any(), eq(4), eq(Action.PERFORM))).thenAnswer(call -> {
            assertTrue(InternalStorageWrite.active());
            sourceAmount.incrementAndGet();
            return iron.copyWithCount(3);
        });
        var recovery = new CraftItemRecovery();
        try (var store = mockStatic(CraftItemRecovery.class)) {
            store.when(() -> CraftItemRecovery.get(minecraft)).thenReturn(recovery);
            assertEquals(2, DiskManipulatorMove.item(minecraft, owner, disk, network, iron, 10, 0, true));
        }
        verify(network).extractItem(any(), eq(6), eq(0), eq(Action.PERFORM));
        var saved = recovery.save(new CompoundTag()).getList("pending", Tag.TAG_COMPOUND).getCompound(0);
        assertEquals(owner, saved.getUUID("owner"));
        assertEquals(10, sourceAmount.get() + targetAmount.get() + saved.getInt("amount"));
    }

    @SuppressWarnings("unchecked")
    @Test void fastFluidMoveSkipsRejectedDestinationAndPersistsUnreturnedFluid() {
        var minecraft = mock(MinecraftServer.class);
        var network = mock(INetwork.class);
        IStorageDisk<FluidStack> disk = mock(IStorageDisk.class);
        var owner = UUID.randomUUID();
        var water = new FluidStack(Fluids.WATER, 800);
        when(disk.extract(any(), eq(800), eq(0), any())).thenReturn(water);
        when(network.insertFluid(any(), eq(800), eq(Action.SIMULATE))).thenReturn(water);
        assertEquals(0, DiskManipulatorMove.fluid(minecraft, owner, disk, network, water, 800, 0, false));
        verify(disk, never()).extract(any(), anyInt(), anyInt(), eq(Action.PERFORM));

        when(network.insertFluid(any(), eq(800), eq(Action.SIMULATE))).thenReturn(FluidStack.EMPTY);
        when(network.insertFluid(any(), eq(800), eq(Action.PERFORM)))
                .thenReturn(new FluidStack(Fluids.WATER, 500));
        when(disk.insert(any(), eq(500), eq(Action.PERFORM))).thenReturn(new FluidStack(Fluids.WATER, 200));
        var recovery = new FluidRecoveryStore();
        try (var store = mockStatic(FluidRecoveryStore.class)) {
            store.when(() -> FluidRecoveryStore.get(minecraft)).thenReturn(recovery);
            assertEquals(300, DiskManipulatorMove.fluid(minecraft, owner, disk, network, water, 800, 0, false));
        }
        var saved = recovery.save(new CompoundTag()).getList("pending", Tag.TAG_COMPOUND).getCompound(0);
        assertEquals(owner, saved.getUUID("owner"));
        assertEquals(200, saved.getCompound("fluid").getInt("Amount"));
    }

    @TempDir Path world;
    private MinecraftServer server;
    private ServerLevel level;
    private UnifiedDiskManager manager;
    private UnifiedDiskRoot root;
    private ServerChunkCache chunks;
    private LevelChunk chunk;
    private Map<BlockPos, BlockEntity> blocks;
    private DiskDriveNetworkNode node;
    private AtomicReference<ItemStack> current;
    private IStorageDisk<?>[] items, fluids;

    private void setup() {
        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        chunks = mock(ServerChunkCache.class); when(level.getChunkSource()).thenReturn(chunks);
        chunk = mock(LevelChunk.class); when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        blocks = new HashMap<>(); when(chunk.getBlockEntities()).thenReturn(blocks);
        when(level.getBlockEntity(any())).thenThrow(new AssertionError("cannot sync-load chunk"));
        manager = UnifiedDiskManager.get(level);
        try { root = manager.create(UUID.randomUUID()); } catch (Exception e) { throw new AssertionError(e); }
        node = mock(DiskDriveNetworkNode.class); when(node.getLevel()).thenReturn(level); when(node.getPos()).thenReturn(BlockPos.ZERO);
        IItemHandler inv = mock(IItemHandler.class); when(node.getDisks()).thenReturn(inv);
        ItemStack phys = spy(new ItemStack(Items.STONE));
        doReturn(mock(UnifiedDiskItem.class, CALLS_REAL_METHODS)).when(phys).getItem();
        doAnswer(c -> new ItemStack(Items.STONE, c.getArgument(0))).when(phys).copyWithCount(anyInt());
        ((UnifiedDiskItem) phys.getItem()).setIdentity(phys, root.id(), root.worldId());
        current = new AtomicReference<>(phys);
        when(inv.getStackInSlot(0)).thenAnswer(c -> current.get());
        blocks.put(BlockPos.ZERO, nodeBlock(node));
        items = new IStorageDisk<?>[8]; fluids = new IStorageDisk<?>[8];
    }

    private static BlockEntity nodeBlock(DiskDriveNetworkNode n) {
        BlockEntity be = mock(BlockEntity.class, withSettings().extraInterfaces(INetworkNodeProxy.class));
        when(((INetworkNodeProxy<?>) be).getNode()).thenReturn(n); return be;
    }
    private UnifiedMountCoordinator.Lease lease() { return manager.mounts().acquire(root, node, 0, items, fluids, current.get(), () -> {}); }
    private void sweep(int n) { for (int i = 0; i < n; i++) manager.mounts().sweep(); }
    private static CommentedConfig limitsConfig(int limit) {
        CommentedConfig c = CommentedConfig.inMemory();
        c.set("unifiedDisk.maxItemEntries", limit); c.set("unifiedDisk.maxFluidEntries", limit);
        RSStorageConfig.SPEC.setConfig(c); return c;
    }
    private DiskDriveNetworkNode otherDrive(BlockPos pos) {
        DiskDriveNetworkNode o = mock(DiskDriveNetworkNode.class); var disks = node.getDisks();
        when(o.getLevel()).thenReturn(level); when(o.getPos()).thenReturn(pos); when(o.getDisks()).thenReturn(disks); return o;
    }
    private void attachChunk(int cx, BlockPos pos, DiskDriveNetworkNode n) {
        LevelChunk c = mock(LevelChunk.class); var blk = nodeBlock(n); when(c.getBlockEntities()).thenReturn(Map.of(pos, blk)); when(chunks.getChunkNow(cx, 0)).thenReturn(c);
    }

    @AfterEach void shutdown() { if (server != null) UnifiedDiskManager.stop(server); RSStorageConfig.SPEC.setConfig(null); }

    @Test void oldDiskLoadsWithConfiguredCapacityAndSummarySurvivesRestart() throws Exception {
        limitsConfig(65536); setup();
        var orig = manager.entry(root.id()).core;
        orig.insertItem(new ItemStack(Items.DIAMOND), 447, true); orig.insertFluid(new FluidStack(Fluids.WATER, 1), 5790, true);
        UUID diskId = root.id(); UnifiedDiskManager.stop(server);
        var files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        assertEquals(65536, files.manifest(diskId).limits().items());
        limitsConfig(262144); manager = UnifiedDiskManager.get(level);
        var sum = manager.summary(diskId);
        assertEquals(447, sum.items()); assertEquals(5790, sum.fluids());
        assertEquals(262144, sum.itemCapacity()); assertEquals(262144, sum.fluidCapacity());
        assertEquals(262144, files.manifest(diskId).limits().items());
        UnifiedDiskManager.stop(server); limitsConfig(65536); manager = UnifiedDiskManager.get(level);
        assertEquals(sum, manager.summary(diskId));
    }

    @Test void loadingChunkReturnsImmediatelyAndSameWrapperRecoversAfterAttachment() {
        setup(); var core = manager.entry(root.id()).core; core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        var lease = lease(); var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        var wrapper = new ItemDriveWrapperStorageDisk(node, item);
        assertEquals(0, wrapper.getStored()); assertFalse(lease.valid());
        assertEquals(3, item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).getCount());
        assertTrue(item.extract(new ItemStack(Items.DIAMOND), 1, 0, Action.PERFORM).isEmpty()); assertEquals(17, core.items.total());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        assertTrue(lease.valid()); assertEquals(17, wrapper.getStored());
        assertTrue(item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).isEmpty()); assertEquals(20, wrapper.getStored());
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void startupSweepPreservesPendingViewsAndRefreshesBothCachesAfterAttachment(boolean missingChunk) {
        setup(); var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true); core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
        INetwork net = mock(INetwork.class, RETURNS_DEEP_STUBS); when(node.getNetwork()).thenReturn(net);
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        if (missingChunk) when(chunks.getChunkNow(0, 0)).thenReturn(null);
        var lease = lease();
        var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        var fluid = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
        var wrap = new ItemDriveWrapperStorageDisk(node, item); items[0] = wrap; fluids[0] = fluid;
        assertEquals(0, wrap.getStored()); assertEquals(0, fluid.getStored());
        assertTrue(item.getStacks().isEmpty()); assertTrue(fluid.getStacks().isEmpty());
        sweep(25); assertSame(wrap, items[0]); assertSame(fluid, fluids[0]); assertTrue(manager.mounts().mounted(root.id()));
        verify(net.getItemStorageCache(), never()).invalidate(any()); verify(net.getFluidStorageCache(), never()).invalidate(any());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk); blocks.put(BlockPos.ZERO, block);
        assertTrue(lease.valid()); sweep(1);
        assertEquals(17, wrap.getStored()); assertEquals(1000, fluid.getStored());
        assertEquals(17, item.getStacks().iterator().next().getCount()); assertEquals(1000, fluid.getStacks().iterator().next().getAmount());
        assertSame(wrap, items[0]); assertSame(fluid, fluids[0]);
        sweep(25);
        verify(net.getItemStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(net.getFluidStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountSurvivesStartupUntilChunkAndBlockEntityAreReady() {
        setup(); INetwork net = mock(INetwork.class, RETURNS_DEEP_STUBS); when(node.getNetwork()).thenReturn(net);
        BlockEntity block = blocks.remove(BlockPos.ZERO); when(chunks.getChunkNow(0, 0)).thenReturn(null);
        AtomicInteger retries = new AtomicInteger(); manager.mounts().defer(node, 0, retries::incrementAndGet);
        sweep(25); assertEquals(0, retries.get());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk); sweep(1); assertEquals(0, retries.get());
        blocks.put(BlockPos.ZERO, block); sweep(1); assertEquals(1, retries.get()); sweep(1); assertEquals(1, retries.get());
        verify(net.getItemStorageCache()).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(net.getFluidStorageCache()).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void startupCacheRefreshWaitsForNetworkConnection() {
        setup(); BlockEntity block = blocks.remove(BlockPos.ZERO); var lease = lease();
        blocks.put(BlockPos.ZERO, block); sweep(1); assertTrue(lease.valid());
        INetwork net = mock(INetwork.class, RETURNS_DEEP_STUBS); when(node.getNetwork()).thenReturn(net);
        sweep(2);
        verify(net.getItemStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(net.getFluidStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void waitingDuplicateSurvivesStartupAndMountsAfterOriginalIsReleased() {
        setup(); var first = lease(); assertTrue(first.valid());
        BlockPos otherPos = new BlockPos(16, 0, 0); DiskDriveNetworkNode other = otherDrive(otherPos);
        AtomicInteger retries = new AtomicInteger(); var rep = new AtomicReference<UnifiedMountCoordinator.Lease>();
        IStorageDisk<?>[] oI = new IStorageDisk<?>[8], oF = new IStorageDisk<?>[8];
        Runnable retry = () -> { retries.incrementAndGet(); rep.set(manager.mounts().acquire(root, other, 0, oI, oF, current.get(), () -> {})); };
        assertNull(manager.mounts().acquire(root, other, 0, oI, oF, current.get(), retry));
        sweep(1); assertTrue(first.valid()); assertEquals(0, retries.get());
        attachChunk(1, otherPos, other); sweep(1); assertEquals(0, retries.get());
        manager.mounts().releaseSlot(node, 0); sweep(1);
        assertFalse(first.valid()); assertEquals(1, retries.get()); assertNotNull(rep.get()); assertTrue(rep.get().valid());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountSurvivesChunkUnloadAndRetriesWhenNodeReturns() {
        setup(); AtomicInteger retries = new AtomicInteger(); manager.mounts().defer(node, 0, retries::incrementAndGet);
        when(chunks.getChunkNow(0, 0)).thenReturn(null); sweep(1);
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk); sweep(25); assertEquals(1, retries.get());
        sweep(1); assertEquals(1, retries.get()); verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountIsCancelledWhenNodeIsReplacedOrDiskIsRemoved() {
        setup(); AtomicInteger retries = new AtomicInteger(); manager.mounts().defer(node, 0, retries::incrementAndGet);
        BlockEntity block = blocks.get(BlockPos.ZERO); blocks.put(BlockPos.ZERO, mock(BlockEntity.class)); sweep(1);
        blocks.put(BlockPos.ZERO, block); sweep(25); assertEquals(0, retries.get());
        manager.mounts().defer(node, 0, retries::incrementAndGet); current.set(ItemStack.EMPTY); sweep(25);
        assertEquals(0, retries.get()); verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoveredAndMountedViewsPreserveUnavailableItemsAcrossWrites(boolean identityChanged) throws Exception {
        setup(); var orig = manager.entry(root.id()).core;
        FrozenKey missing = FrozenKey.item(new ItemStack(Items.STONE));
        orig.insert(missing, 17, true); orig.insertItem(new ItemStack(Items.DIAMOND), 5, true); orig.insertFluid(new FluidStack(Fluids.WATER, 1), 91, true);
        UnifiedDiskManager.stop(server); byte[] payload = missing.payload();
        try (var keys = mockStatic(FrozenKey.class, CALLS_REAL_METHODS)) {
            ResourceLocation id = ResourceLocation.parse("minecraft:stone");
            keys.when(() -> FrozenKey.load(FrozenKey.Kind.ITEM, payload)).thenThrow(identityChanged
                    ? new FrozenKey.IdentityChangedException(FrozenKey.Kind.ITEM, id, "ForgeCaps")
                    : new FrozenKey.MissingResourceException(FrozenKey.Kind.ITEM, id));
            manager = UnifiedDiskManager.get(level);
            ItemStack rep = spy(new ItemStack(Items.STONE)); UnifiedDiskItem di = (UnifiedDiskItem) current.get().getItem();
            doReturn(di).when(rep).getItem(); manager.restoreIdentity(orig.diskId, rep);
            assertEquals(orig.diskId, di.getId(rep)); assertEquals(orig.worldId, di.worldId(rep)); assertEquals(List.of(orig.diskId), manager.savedDiskIds());
            current.set(rep); root = new UnifiedDiskRoot(manager, orig.diskId, orig.worldId, orig.owner);
            var core = manager.entry(root.id()).core; assertNotNull(core); assertNull(manager.entry(root.id()).error);
            var lease = lease(); var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
            var fluid = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID); items[0] = item; fluids[0] = fluid;
            assertTrue(lease.valid()); assertEquals(5, new ItemDriveWrapperStorageDisk(node, item).getStored());
            assertEquals(1, item.getStacks().size()); assertEquals(Items.DIAMOND, item.getStacks().iterator().next().getItem());
            assertEquals(91, fluid.getStored()); assertEquals(1, fluid.getStacks().size());
            assertTrue(item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).isEmpty());
            assertEquals(2, item.extract(new ItemStack(Items.DIAMOND), 2, IComparer.COMPARE_NBT, Action.PERFORM).getCount());
            assertTrue(fluid.insert(new FluidStack(Fluids.WATER, 1), 1000, Action.PERFORM).isEmpty());
            assertEquals(500, fluid.extract(new FluidStack(Fluids.WATER, 1), 500, IComparer.COMPARE_NBT, Action.PERFORM).getAmount());
            manager.flush(); assertEquals(17, core.items.amount(0)); assertEquals(1, core.items.quarantinedSize());
            assertArrayEquals(payload, core.items.quarantined(0).payload()); UnifiedDiskManager.stop(server);
        }
        var restored = new DiskFileStore(world.resolve("data/rs_integration/unified_disks")).load(orig.worldId, orig.diskId);
        assertEquals(17, restored.items.amount(missing)); assertEquals(6, restored.items.total() - restored.items.amount(missing));
        assertEquals(591, restored.fluids.total()); assertEquals(0, restored.items.quarantinedSize());
    }

    @Test void pendingBlockEntityIsNotRestoredAndRemovedBlockRevokesBothViews() {
        setup(); BlockEntity block = blocks.remove(BlockPos.ZERO); var lease = lease(); var core = manager.entry(root.id()).core;
        items[0] = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        fluids[0] = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
        assertFalse(lease.valid()); blocks.put(BlockPos.ZERO, block); assertTrue(lease.valid());
        blocks.clear(); sweep(1); assertFalse(lease.valid()); assertNull(items[0]); assertNull(fluids[0]);
        assertFalse(manager.mounts().mounted(root.id())); verify(level, never()).getBlockEntity(any());
    }

    @Test void missingBlockEntityAfterMountKeepsRemountEntryAndRecoversWhenNodeReturns() {
        setup(); var core = manager.entry(root.id()).core; core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        AtomicInteger retries = new AtomicInteger(); var rep = new AtomicReference<UnifiedMountCoordinator.Lease>();
        Runnable retry = () -> {
            retries.incrementAndGet(); var r = manager.mounts().acquire(root, level, node, 0, items, fluids, current.get(), () -> {});
            rep.set(r); if (r != null) { items[0] = new UnifiedBoundDisk<ItemStack>(r, core, FrozenKey.Kind.ITEM); fluids[0] = new UnifiedBoundDisk<FluidStack>(r, core, FrozenKey.Kind.FLUID); }
        };
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retry);
        items[0] = new UnifiedBoundDisk<ItemStack>(first, core, FrozenKey.Kind.ITEM); fluids[0] = new UnifiedBoundDisk<FluidStack>(first, core, FrozenKey.Kind.FLUID);
        assertTrue(first.valid()); BlockEntity block = blocks.remove(BlockPos.ZERO); sweep(1);
        assertFalse(first.valid()); assertNull(items[0]); assertNull(fluids[0]); sweep(25); assertEquals(0, retries.get());
        blocks.put(BlockPos.ZERO, block); sweep(25);
        assertEquals(1, retries.get()); assertNotNull(rep.get()); assertTrue(rep.get().valid()); assertEquals(17, items[0].getStored());
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"removed", "replaced", "unloaded", "identity"})
    void mountedViewRejectsAccessAfterSameTickInvalidation(String change) throws Exception {
        setup();
        when(server.getTickCount()).thenReturn(42);
        var core = manager.entry(root.id()).core;
        var diamond = new ItemStack(Items.DIAMOND, 1);
        core.insertItem(diamond, 17, true);
        var disk = new UnifiedBoundDisk<ItemStack>(lease(), core, FrozenKey.Kind.ITEM);
        assertEquals(17, disk.getStored());
        ItemStack original = current.get();
        switch (change) {
            case "removed" -> when(blocks.get(BlockPos.ZERO).isRemoved()).thenReturn(true);
            case "replaced" -> blocks.put(BlockPos.ZERO, mock(BlockEntity.class));
            case "unloaded" -> when(chunks.getChunkNow(0, 0)).thenReturn(null);
            case "identity" -> ((UnifiedDiskItem) original.getItem())
                    .setIdentity(original, UUID.randomUUID(), root.worldId());
            default -> fail(change);
        }
        assertSame(original, current.get());
        assertTrue(disk.extract(diamond, 1, IComparer.COMPARE_NBT, Action.PERFORM).isEmpty());
        assertEquals(1, disk.insert(diamond, 1, Action.PERFORM).getCount());
        assertTrue(disk.getStacks().isEmpty());
        assertEquals(17, core.items.total());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountKeepsGraceForMissingBlockEntityButGivesUpOnRemovedDrive() throws Exception {
        setup();
        AtomicInteger retries = new AtomicInteger();
        BlockEntity block = blocks.get(BlockPos.ZERO);
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        blocks.clear();
        for (int i = 0; i < 100; i++) manager.mounts().sweep();
        blocks.put(BlockPos.ZERO, block);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(1, retries.get());

        // 驱动器被拆掉后区块仍然加载，方块实体永远不会回来：宽容期结束就不再持有旧节点。
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        blocks.clear();
        for (int i = 0; i < 2500; i++) manager.mounts().sweep();
        blocks.put(BlockPos.ZERO, block);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(1, retries.get());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void unloadedLeaseHandsOverToWaitingDiskWithoutRequestingChunks() {
        setup(); var first = lease(); assertTrue(first.valid());
        BlockPos otherPos = new BlockPos(16, 0, 0); DiskDriveNetworkNode other = otherDrive(otherPos);
        attachChunk(1, otherPos, other);
        IStorageDisk<?>[] oI = new IStorageDisk<?>[8], oF = new IStorageDisk<?>[8];
        var rep = new AtomicReference<UnifiedMountCoordinator.Lease>();
        assertNull(manager.mounts().acquire(root, other, 0, oI, oF, current.get(), () -> rep.set(manager.mounts().acquire(root, other, 0, oI, oF, current.get(), () -> {}))));
        when(chunks.getChunkNow(0, 0)).thenReturn(null); sweep(1);
        assertFalse(first.valid()); assertNotNull(rep.get()); assertTrue(rep.get().valid()); verify(level, never()).getBlockEntity(any());
    }

    @Test void unloadedDiskRemountsWhenRsReusesTheSameNodeAfterChunkReload() {
        setup(); var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true); core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
        INetwork net = mock(INetwork.class, RETURNS_DEEP_STUBS); when(node.getNetwork()).thenReturn(net);
        AtomicInteger retries = new AtomicInteger(); var rep = new AtomicReference<UnifiedMountCoordinator.Lease>();
        Runnable retry = () -> {
            retries.incrementAndGet(); var r = manager.mounts().acquire(root, level, node, 0, items, fluids, current.get(), () -> {});
            rep.set(r); if (r != null) { items[0] = new UnifiedBoundDisk<ItemStack>(r, core, FrozenKey.Kind.ITEM); fluids[0] = new UnifiedBoundDisk<FluidStack>(r, core, FrozenKey.Kind.FLUID); }
        };
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retry);
        var oldI = new UnifiedBoundDisk<ItemStack>(first, core, FrozenKey.Kind.ITEM); var oldF = new UnifiedBoundDisk<FluidStack>(first, core, FrozenKey.Kind.FLUID);
        items[0] = oldI; fluids[0] = oldF; assertTrue(first.valid());
        when(chunks.getChunkNow(0, 0)).thenReturn(null); when(node.getLevel()).thenReturn(null); sweep(25);
        assertFalse(first.valid()); assertNull(items[0]); assertNull(fluids[0]); assertEquals(0, retries.get());
        LevelChunk rel = mock(LevelChunk.class); Map<BlockPos, BlockEntity> relMap = new HashMap<>();
        when(rel.getBlockEntities()).thenReturn(relMap); when(chunks.getChunkNow(0, 0)).thenReturn(rel);
        sweep(1); assertEquals(0, retries.get());
        relMap.put(BlockPos.ZERO, nodeBlock(node)); sweep(25);
        assertEquals(1, retries.get()); assertNotNull(rep.get()); assertTrue(rep.get().valid()); assertFalse(first.valid());
        assertEquals(17, items[0].getStored()); assertEquals(1000, fluids[0].getStored());
        assertTrue(oldI.extract(new ItemStack(Items.DIAMOND), 1, 0, Action.PERFORM).isEmpty());
        assertTrue(oldF.extract(new FluidStack(Fluids.WATER, 1), 1, 0, Action.PERFORM).isEmpty());
        assertEquals(17, core.items.total()); assertEquals(1000, core.fluids.total());
        verify(net.getItemStorageCache(), times(2)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(net.getFluidStorageCache(), times(2)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void unloadedDiskRetryDoesNotMountRemovedOrReplacedPhysicalDisk(boolean removed) {
        setup(); AtomicInteger retries = new AtomicInteger();
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retries::incrementAndGet);
        assertTrue(first.valid()); when(chunks.getChunkNow(0, 0)).thenReturn(null); sweep(1);
        if (removed) current.set(ItemStack.EMPTY);
        else ((UnifiedDiskItem) current.get().getItem()).setIdentity(current.get(), UUID.randomUUID(), root.worldId());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk); sweep(25);
        assertEquals(0, retries.get()); assertFalse(first.valid()); assertFalse(manager.mounts().mounted(root.id()));
        assertNull(items[0]); assertNull(fluids[0]); verify(level, never()).getBlockEntity(any());
    }

    @Test void itemAndFluidViewsPreservePermissionsSimulationAndIndependentListeners() {
        setup(); var lease = lease(); assertTrue(lease.valid()); var core = manager.entry(root.id()).core;
        var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        var fluid = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
        IStorageDiskListener iL = mock(IStorageDiskListener.class), fL = mock(IStorageDiskListener.class);
        var acc = new AtomicReference<>(AccessType.INSERT_EXTRACT);
        item.setSettings(iL, acc::get); fluid.setSettings(fL, acc::get);
        ItemStack stone = new ItemStack(Items.STONE); FluidStack water = new FluidStack(Fluids.WATER, 1);
        assertTrue(item.insert(stone, Integer.MAX_VALUE, Action.SIMULATE).isEmpty()); assertEquals(0, item.getStored()); verifyNoInteractions(iL, fL);
        assertTrue(item.insert(stone, Integer.MAX_VALUE, Action.PERFORM).isEmpty()); assertTrue(fluid.insert(water, Integer.MAX_VALUE, Action.PERFORM).isEmpty());
        assertEquals(Integer.MAX_VALUE, item.getStored()); assertEquals(Integer.MAX_VALUE, fluid.getStored());
        verify(iL, times(1)).onChanged(); verify(fL, times(1)).onChanged();
        acc.set(AccessType.INSERT); assertTrue(item.extract(stone, 1, IComparer.COMPARE_NBT, Action.PERFORM).isEmpty()); assertEquals(0, item.getCacheDelta(0, 7, ItemStack.EMPTY));
        acc.set(AccessType.EXTRACT); assertEquals(7, item.insert(stone, 7, Action.PERFORM).getCount()); assertEquals(1, fluid.extract(water, 1, IComparer.COMPARE_NBT, Action.PERFORM).getAmount());
        item.getStacks().iterator().next().setCount(0); assertEquals(Integer.MAX_VALUE, item.getStored());
        acc.set(AccessType.INSERT_EXTRACT); assertTrue(item.insert(current.get(), 1, Action.PERFORM).getCount() > 0);
    }

    @Test void fuzzyExtractionReturnsOneActualVariantAndQuantityFlagIsHonored() {
        setup(); var item = new UnifiedBoundDisk<ItemStack>(lease(), manager.entry(root.id()).core, FrozenKey.Kind.ITEM);
        item.insert(UnifiedDiskCoreTest.variant(1).itemStack(1), 7, Action.PERFORM);
        item.insert(UnifiedDiskCoreTest.variant(2).itemStack(1), 8, Action.PERFORM);
        ItemStack r = item.extract(new ItemStack(Items.STONE), 20, 0, Action.SIMULATE);
        assertEquals(7, r.getCount()); assertEquals(1, r.getTag().getInt("variant")); assertEquals(15, item.getStored());
        r = item.extract(new ItemStack(Items.STONE, 8), 20, IComparer.COMPARE_QUANTITY, Action.PERFORM);
        assertEquals(8, r.getCount()); assertEquals(2, r.getTag().getInt("variant")); assertEquals(7, item.getStored());
    }

    @Test void exactBucketVolumeFluidExtractionSucceeds() {
        setup(); var fluid = new UnifiedBoundDisk<FluidStack>(lease(), manager.entry(root.id()).core, FrozenKey.Kind.FLUID);
        assertTrue(fluid.insert(new FluidStack(Fluids.WATER, 1000), 1000, Action.PERFORM).isEmpty());
        FluidStack ext = fluid.extract(fluid.getStacks().iterator().next(), 1000, IComparer.COMPARE_NBT, Action.PERFORM);
        assertEquals(Fluids.WATER, ext.getFluid()); assertEquals(1000, ext.getAmount()); assertEquals(0, fluid.getStored());
    }

    @Test void duplicateUuidAndStaleWrappersCannotOperate() {
        setup(); var first = lease();
        assertNull(manager.mounts().acquire(root, mock(DiskDriveNetworkNode.class), 0, new IStorageDisk<?>[8], new IStorageDisk<?>[8], current.get(), () -> {}));
        var item = new UnifiedBoundDisk<ItemStack>(first, manager.entry(root.id()).core, FrozenKey.Kind.ITEM);
        item.insert(new ItemStack(Items.DIAMOND), 5, Action.PERFORM); current.set(ItemStack.EMPTY);
        assertTrue(item.extract(new ItemStack(Items.DIAMOND), 5, 0, Action.PERFORM).isEmpty());
        assertEquals(5, manager.entry(root.id()).core.items.total());
        manager.mounts().releaseSlot(node, 0); assertFalse(first.valid());
    }

    @Test void disabledStartupPreservesFilesAndReopeningRestoresSameContents() throws Exception {
        setup(); var entry = manager.entry(root.id()); FrozenKey key = FrozenKey.item(new ItemStack(Items.DIAMOND)); entry.core.insert(key, 17, true);
        UUID diskId = root.id(), worldId = root.worldId(); manager.flush(); UnifiedDiskManager.stop(server);
        CommentedConfig cfg = CommentedConfig.inMemory(); RSStorageConfig.SPEC.correct(cfg); cfg.set("unifiedDisk.enabled", false); RSStorageConfig.SPEC.setConfig(cfg);
        manager = UnifiedDiskManager.get(level); assertFalse(manager.enabled()); assertThrows(Exception.class, () -> manager.create(null));
        assertEquals(17, manager.entry(diskId).core.items.amount(key));
        UnifiedDiskManager.stop(server); RSStorageConfig.SPEC.setConfig(null); manager = UnifiedDiskManager.get(level);
        assertTrue(manager.enabled()); assertEquals(worldId, manager.worldId()); assertEquals(17, manager.entry(diskId).core.items.amount(key));
    }

    @Test void recoveryAfterRestartFindsOriginalItemAndFluidCheckpointWithoutCreatingNewDisk() throws Exception {
        setup(); var orig = manager.entry(root.id()).core; FrozenKey key = UnifiedDiskCoreTest.variant(71);
        orig.insert(key, 123456, true); orig.insertFluid(new FluidStack(Fluids.WATER, 1), 987654, true);
        UUID diskId = root.id(), worldId = root.worldId(); manager.flush(); UnifiedDiskManager.stop(server);
        manager = UnifiedDiskManager.get(level); assertEquals(List.of(diskId), manager.savedDiskIds());
        UnifiedDiskItem item = mock(UnifiedDiskItem.class, CALLS_REAL_METHODS);
        ItemStack rep = spy(new ItemStack(Items.STONE)); doReturn(item).when(rep).getItem();
        manager.restoreIdentity(diskId, rep);
        assertEquals(diskId, item.getId(rep)); assertEquals(worldId, item.worldId(rep));
        assertEquals(123456, manager.entry(diskId).core.items.amount(key)); assertEquals(987654, manager.entry(diskId).core.fluids.total());
        assertEquals(List.of(diskId), manager.savedDiskIds());
        ItemStack miss = spy(new ItemStack(Items.STONE)); doReturn(item).when(miss).getItem();
        assertThrows(Exception.class, () -> manager.restoreIdentity(UUID.randomUUID(), miss));
        assertFalse(miss.hasTag()); assertEquals(List.of(diskId), manager.savedDiskIds());
    }

    @Test void rootProxyIsSmallReadOnlyAndUnknownFormatPreservesOriginal() {
        setup(); assertTrue(root.getStacks().isEmpty());
        assertEquals(10, root.insert(new ItemStack(Items.STONE), 10, Action.PERFORM).getCount());
        assertTrue(root.extract(new ItemStack(Items.STONE), 10, 0, Action.PERFORM).isEmpty());
        CompoundTag fut = root.writeToNbt(); fut.putInt("Format", 200); fut.putString("extra", "preserve");
        UnifiedDiskRoot unsup = new UnifiedDiskRoot(manager, fut); assertFalse(unsup.compatible()); assertEquals(fut, unsup.writeToNbt());
        fut.putString("extra", "changed"); assertEquals("preserve", unsup.writeToNbt().getString("extra"));
    }

    @Test void tooltipSummaryUsesLiveCoreAndCachedSummaryAfterEviction() throws Exception {
        setup(); var entry = manager.entry(root.id()); entry.core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        assertEquals(17, manager.summary(root.id()).items());
        manager.flush(); when(server.getTickCount()).thenReturn(1200); manager.tick();
        assertNull(entry.core); assertEquals(17, manager.summary(root.id()).items()); assertNull(entry.core);
        manager.entry(root.id()).core.insertItem(new ItemStack(Items.DIAMOND), 3, true); assertEquals(20, manager.summary(root.id()).items());
        UUID player = UUID.randomUUID();
        assertTrue(manager.allowTooltipRequest(player)); assertFalse(manager.allowTooltipRequest(player));
        when(server.getTickCount()).thenReturn(1210); assertTrue(manager.allowTooltipRequest(player));
        manager.forgetTooltipPlayer(player); assertTrue(manager.allowTooltipRequest(player));
    }
}
