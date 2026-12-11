package com.huanghuang.rsintegration.storage.disk;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.crafting.recovery.CraftItemRecovery;
import com.huanghuang.rsintegration.crafting.recovery.FluidRecoveryStore;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.persistence.DiskFileStore;
import com.huanghuang.rsintegration.storage.disk.rs.DiskManipulatorMove;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskRoot;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedMountCoordinator;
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
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerChunkCache;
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
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.UUID;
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

    private void setup() throws Exception {
        server = mock(MinecraftServer.class); when(server.isSameThread()).thenReturn(true);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(world);
        level = mock(ServerLevel.class); when(level.getServer()).thenReturn(server);
        chunks = mock(ServerChunkCache.class); when(level.getChunkSource()).thenReturn(chunks);
        chunk = mock(LevelChunk.class); when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        blocks = new HashMap<>(); when(chunk.getBlockEntities()).thenReturn(blocks);
        // 这些入口会重新请求区块或恢复方块实体，挂载检查绝不能调用。
        when(level.getBlockEntity(any())).thenThrow(new AssertionError("不能同步加载磁盘仓所在区块"));
        manager = UnifiedDiskManager.get(level); root = manager.create(UUID.randomUUID());
        node = mock(DiskDriveNetworkNode.class);
        when(node.getLevel()).thenReturn(level); when(node.getPos()).thenReturn(BlockPos.ZERO);
        IItemHandler inventory = mock(IItemHandler.class); when(node.getDisks()).thenReturn(inventory);
        // 单测注册表已经冻结，模拟新注册的物品类型，NBT/数量仍使用真实 ItemStack。
        ItemStack physical = spy(new ItemStack(Items.STONE));
        doReturn(mock(UnifiedDiskItem.class, CALLS_REAL_METHODS)).when(physical).getItem();
        doAnswer(invocation -> new ItemStack(Items.STONE, invocation.getArgument(0))).when(physical).copyWithCount(anyInt());
        ((UnifiedDiskItem) physical.getItem()).setIdentity(physical, root.id(), root.worldId());
        current = new AtomicReference<>(physical);
        when(inventory.getStackInSlot(0)).thenAnswer(invocation -> current.get());
        BlockEntity block = mock(BlockEntity.class, withSettings().extraInterfaces(INetworkNodeProxy.class));
        when(((INetworkNodeProxy<?>) block).getNode()).thenReturn(node);
        blocks.put(BlockPos.ZERO, block);
        items = new IStorageDisk<?>[8]; fluids = new IStorageDisk<?>[8];
    }

    private UnifiedMountCoordinator.Lease lease() {
        return manager.mounts().acquire(root, node, 0, items, fluids, current.get(), () -> {});
    }
    @AfterEach void shutdown() { if (server != null) UnifiedDiskManager.stop(server); RSStorageConfig.SPEC.setConfig(null); }

    @Test void oldDiskLoadsWithConfiguredCapacityAndSummarySurvivesRestart() throws Exception {
        CommentedConfig config = CommentedConfig.inMemory();
        config.set("unifiedDisk.maxItemEntries", 65536);
        config.set("unifiedDisk.maxFluidEntries", 65536);
        RSStorageConfig.SPEC.setConfig(config);
        setup();
        var original = manager.entry(root.id()).core;
        original.insertItem(new ItemStack(Items.DIAMOND), 447, true);
        original.insertFluid(new FluidStack(Fluids.WATER, 1), 5790, true);
        UUID diskId = root.id();
        UnifiedDiskManager.stop(server);
        var files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        assertEquals(65536, files.manifest(diskId).limits().items());
        config.set("unifiedDisk.maxItemEntries", 262144);
        config.set("unifiedDisk.maxFluidEntries", 262144);
        RSStorageConfig.SPEC.setConfig(config);
        manager = UnifiedDiskManager.get(level);
        var summary = manager.summary(diskId);
        assertEquals(447, summary.items()); assertEquals(5790, summary.fluids());
        assertEquals(262144, summary.itemCapacity()); assertEquals(262144, summary.fluidCapacity());
        assertEquals(262144, files.manifest(diskId).limits().items());
        UnifiedDiskManager.stop(server);
        config.set("unifiedDisk.maxItemEntries", 65536);
        config.set("unifiedDisk.maxFluidEntries", 65536);
        RSStorageConfig.SPEC.setConfig(config);
        manager = UnifiedDiskManager.get(level);
        assertEquals(summary, manager.summary(diskId));
    }

    @Test void loadingChunkReturnsImmediatelyAndSameWrapperRecoversAfterAttachment() throws Exception {
        setup();
        var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        var lease = lease();
        var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        // 原卡死调用链：恢复节点槽位时，RS wrapper 构造器立即读取 getStored()。
        var wrapper = new ItemDriveWrapperStorageDisk(node, item);
        assertEquals(0, wrapper.getStored());
        assertFalse(lease.valid());
        assertEquals(3, item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).getCount());
        assertTrue(item.extract(new ItemStack(Items.DIAMOND), 1, 0, Action.PERFORM).isEmpty());
        assertEquals(17, core.items.total());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        assertTrue(lease.valid());
        assertEquals(17, wrapper.getStored());
        assertTrue(item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).isEmpty());
        assertEquals(20, wrapper.getStored());
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void startupSweepPreservesPendingViewsAndRefreshesBothCachesAfterAttachment(boolean missingChunk) throws Exception {
        setup();
        var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(node.getNetwork()).thenReturn(network);
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        if (missingChunk) when(chunks.getChunkNow(0, 0)).thenReturn(null);
        var lease = lease();
        var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        var fluid = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
        var wrapper = new ItemDriveWrapperStorageDisk(node, item);
        items[0] = wrapper; fluids[0] = fluid;
        assertEquals(0, wrapper.getStored()); assertEquals(0, fluid.getStored());
        assertTrue(item.getStacks().isEmpty()); assertTrue(fluid.getStacks().isEmpty());

        // 进入世界后会先执行服务器 tick，区块和方块实体此时可能仍未恢复。
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertSame(wrapper, items[0]); assertSame(fluid, fluids[0]);
        assertTrue(manager.mounts().mounted(root.id()));
        verify(network.getItemStorageCache(), never()).invalidate(any());
        verify(network.getFluidStorageCache(), never()).invalidate(any());

        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        blocks.put(BlockPos.ZERO, block);
        // 其他 RS 查询先观察到节点恢复，也不能吃掉下一次 tick 的缓存刷新。
        assertTrue(lease.valid());
        manager.mounts().sweep();
        assertEquals(17, wrapper.getStored()); assertEquals(1000, fluid.getStored());
        assertEquals(17, item.getStacks().iterator().next().getCount());
        assertEquals(1000, fluid.getStacks().iterator().next().getAmount());
        assertSame(wrapper, items[0]); assertSame(fluid, fluids[0]);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        verify(network.getItemStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(network.getFluidStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountSurvivesStartupUntilChunkAndBlockEntityAreReady() throws Exception {
        setup();
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(node.getNetwork()).thenReturn(network);
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        AtomicInteger retries = new AtomicInteger();
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(0, retries.get());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        manager.mounts().sweep();
        assertEquals(0, retries.get());
        blocks.put(BlockPos.ZERO, block);
        manager.mounts().sweep();
        assertEquals(1, retries.get());
        manager.mounts().sweep();
        assertEquals(1, retries.get());
        verify(network.getItemStorageCache()).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(network.getFluidStorageCache()).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void startupCacheRefreshWaitsForNetworkConnection() throws Exception {
        setup();
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        var lease = lease();
        blocks.put(BlockPos.ZERO, block);
        manager.mounts().sweep();
        assertTrue(lease.valid());
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(node.getNetwork()).thenReturn(network);
        manager.mounts().sweep();
        manager.mounts().sweep();
        verify(network.getItemStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(network.getFluidStorageCache(), times(1)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void waitingDuplicateSurvivesStartupAndMountsAfterOriginalIsReleased() throws Exception {
        setup();
        var first = lease(); assertTrue(first.valid());
        DiskDriveNetworkNode other = mock(DiskDriveNetworkNode.class);
        BlockPos otherPos = new BlockPos(16, 0, 0);
        when(other.getLevel()).thenReturn(level); when(other.getPos()).thenReturn(otherPos);
        IItemHandler otherInventory = node.getDisks();
        when(other.getDisks()).thenReturn(otherInventory);
        AtomicInteger retries = new AtomicInteger();
        IStorageDisk<?>[] otherItems = new IStorageDisk<?>[8], otherFluids = new IStorageDisk<?>[8];
        AtomicReference<UnifiedMountCoordinator.Lease> replacement = new AtomicReference<>();
        Runnable retry = () -> {
            retries.incrementAndGet();
            replacement.set(manager.mounts().acquire(root, other, 0, otherItems, otherFluids, current.get(), () -> {}));
        };
        assertNull(manager.mounts().acquire(root, other, 0, otherItems, otherFluids, current.get(), retry));
        manager.mounts().sweep();
        assertTrue(first.valid()); assertEquals(0, retries.get());
        LevelChunk otherChunk = mock(LevelChunk.class);
        BlockEntity otherBlock = mock(BlockEntity.class, withSettings().extraInterfaces(INetworkNodeProxy.class));
        when(((INetworkNodeProxy<?>) otherBlock).getNode()).thenReturn(other);
        when(otherChunk.getBlockEntities()).thenReturn(Map.of(otherPos, otherBlock));
        when(chunks.getChunkNow(1, 0)).thenReturn(otherChunk);
        manager.mounts().sweep();
        assertEquals(0, retries.get());
        manager.mounts().releaseSlot(node, 0);
        manager.mounts().sweep();
        assertFalse(first.valid()); assertEquals(1, retries.get());
        assertNotNull(replacement.get()); assertTrue(replacement.get().valid());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountSurvivesChunkUnloadAndRetriesWhenNodeReturns() throws Exception {
        setup();
        AtomicInteger retries = new AtomicInteger();
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        manager.mounts().sweep();
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        // 区块卸载只是暂时不可见；节点回来后待办必须仍然有效，否则磁盘会永久空盘。
        assertEquals(1, retries.get());
        manager.mounts().sweep();
        assertEquals(1, retries.get());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void deferredMountIsCancelledWhenNodeIsReplacedOrDiskIsRemoved() throws Exception {
        setup();
        AtomicInteger retries = new AtomicInteger();
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        BlockEntity block = blocks.get(BlockPos.ZERO);
        blocks.put(BlockPos.ZERO, mock(BlockEntity.class));
        manager.mounts().sweep();
        blocks.put(BlockPos.ZERO, block);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(0, retries.get());

        // 物理盘被拔走后同样不再保留挂载入口。
        manager.mounts().defer(node, 0, retries::incrementAndGet);
        current.set(ItemStack.EMPTY);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(0, retries.get());
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void recoveredAndMountedViewsPreserveUnavailableItemsAcrossWrites(boolean identityChanged) throws Exception {
        setup();
        var original = manager.entry(root.id()).core;
        FrozenKey missing = FrozenKey.item(new ItemStack(Items.STONE));
        original.insert(missing, 17, true);
        original.insertItem(new ItemStack(Items.DIAMOND), 5, true);
        original.insertFluid(new FluidStack(Fluids.WATER, 1), 91, true);
        UnifiedDiskManager.stop(server);
        byte[] payload = missing.payload();
        try (MockedStatic<FrozenKey> keys = mockStatic(FrozenKey.class, CALLS_REAL_METHODS)) {
            ResourceLocation id = new ResourceLocation("minecraft:stone");
            FrozenKey.UnavailableResourceException failure = identityChanged
                    ? new FrozenKey.IdentityChangedException(FrozenKey.Kind.ITEM, id, "ForgeCaps")
                    : new FrozenKey.MissingResourceException(FrozenKey.Kind.ITEM, id);
            keys.when(() -> FrozenKey.load(FrozenKey.Kind.ITEM, payload)).thenThrow(failure);
            manager = UnifiedDiskManager.get(level);
            ItemStack replacement = spy(new ItemStack(Items.STONE));
            UnifiedDiskItem diskItem = (UnifiedDiskItem) current.get().getItem();
            doReturn(diskItem).when(replacement).getItem();
            manager.restoreIdentity(original.diskId, replacement);
            assertEquals(original.diskId, diskItem.getId(replacement));
            assertEquals(original.worldId, diskItem.worldId(replacement));
            assertEquals(List.of(original.diskId), manager.savedDiskIds());
            current.set(replacement);
            root = new UnifiedDiskRoot(manager, original.diskId, original.worldId, original.owner);
            var core = manager.entry(root.id()).core;
            assertNotNull(core); assertNull(manager.entry(root.id()).error);
            var lease = lease();
            var item = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
            var fluid = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
            items[0] = item; fluids[0] = fluid;
            var wrapper = new ItemDriveWrapperStorageDisk(node, item);
            assertTrue(lease.valid());
            assertEquals(5, wrapper.getStored());
            assertEquals(1, item.getStacks().size());
            assertEquals(Items.DIAMOND, item.getStacks().iterator().next().getItem());
            assertEquals(91, fluid.getStored()); assertEquals(1, fluid.getStacks().size());
            assertTrue(item.insert(new ItemStack(Items.DIAMOND), 3, Action.PERFORM).isEmpty());
            assertEquals(2, item.extract(new ItemStack(Items.DIAMOND), 2, IComparer.COMPARE_NBT, Action.PERFORM).getCount());
            assertTrue(fluid.insert(new FluidStack(Fluids.WATER, 1), 1000, Action.PERFORM).isEmpty());
            assertEquals(500, fluid.extract(new FluidStack(Fluids.WATER, 1), 500, IComparer.COMPARE_NBT, Action.PERFORM).getAmount());
            manager.flush();
            assertEquals(17, core.items.amount(0)); assertEquals(1, core.items.quarantinedSize());
            assertArrayEquals(payload, core.items.quarantined(0).payload());
            UnifiedDiskManager.stop(server);
        }
        var files = new DiskFileStore(world.resolve("data/rs_integration/unified_disks"));
        var restored = files.load(original.worldId, original.diskId);
        assertEquals(17, restored.items.amount(missing));
        assertEquals(6, restored.items.total() - restored.items.amount(missing));
        assertEquals(591, restored.fluids.total());
        assertEquals(0, restored.items.quarantinedSize());
    }

    @Test void pendingBlockEntityIsNotRestoredAndRemovedBlockRevokesBothViews() throws Exception {
        setup();
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        var lease = lease();
        var core = manager.entry(root.id()).core;
        items[0] = new UnifiedBoundDisk<ItemStack>(lease, core, FrozenKey.Kind.ITEM);
        fluids[0] = new UnifiedBoundDisk<FluidStack>(lease, core, FrozenKey.Kind.FLUID);
        assertFalse(lease.valid());
        blocks.put(BlockPos.ZERO, block);
        assertTrue(lease.valid());
        blocks.clear();
        manager.mounts().sweep();
        assertFalse(lease.valid());
        assertNull(items[0]); assertNull(fluids[0]);
        assertFalse(manager.mounts().mounted(root.id()));
        verify(level, never()).getBlockEntity(any());
    }

    @Test void missingBlockEntityAfterMountKeepsRemountEntryAndRecoversWhenNodeReturns() throws Exception {
        setup();
        var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        AtomicInteger retries = new AtomicInteger();
        AtomicReference<UnifiedMountCoordinator.Lease> replacement = new AtomicReference<>();
        Runnable retry = () -> {
            retries.incrementAndGet();
            var restored = manager.mounts().acquire(root, level, node, 0, items, fluids, current.get(), () -> {});
            replacement.set(restored);
            if (restored != null) {
                items[0] = new UnifiedBoundDisk<ItemStack>(restored, core, FrozenKey.Kind.ITEM);
                fluids[0] = new UnifiedBoundDisk<FluidStack>(restored, core, FrozenKey.Kind.FLUID);
            }
        };
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retry);
        items[0] = new UnifiedBoundDisk<ItemStack>(first, core, FrozenKey.Kind.ITEM);
        fluids[0] = new UnifiedBoundDisk<FluidStack>(first, core, FrozenKey.Kind.FLUID);
        assertTrue(first.valid());

        // 区块仍可查询，但方块实体在注册过程中短暂缺失：旧逻辑直接撤视图且不排队，导致永久空盘。
        BlockEntity block = blocks.remove(BlockPos.ZERO);
        manager.mounts().sweep();
        assertFalse(first.valid()); assertNull(items[0]); assertNull(fluids[0]);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(0, retries.get());

        blocks.put(BlockPos.ZERO, block);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(1, retries.get()); assertNotNull(replacement.get());
        assertTrue(replacement.get().valid());
        assertEquals(17, items[0].getStored());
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

    @Test void unloadedLeaseHandsOverToWaitingDiskWithoutRequestingChunks() throws Exception {
        setup();
        var first = lease(); assertTrue(first.valid());
        DiskDriveNetworkNode other = mock(DiskDriveNetworkNode.class);
        BlockPos otherPos = new BlockPos(16, 0, 0);
        when(other.getLevel()).thenReturn(level); when(other.getPos()).thenReturn(otherPos);
        IItemHandler otherInventory = node.getDisks();
        when(other.getDisks()).thenReturn(otherInventory);
        LevelChunk otherChunk = mock(LevelChunk.class);
        BlockEntity otherBlock = mock(BlockEntity.class, withSettings().extraInterfaces(INetworkNodeProxy.class));
        when(((INetworkNodeProxy<?>) otherBlock).getNode()).thenReturn(other);
        when(otherChunk.getBlockEntities()).thenReturn(Map.of(otherPos, otherBlock));
        when(chunks.getChunkNow(1, 0)).thenReturn(otherChunk);
        IStorageDisk<?>[] otherItems = new IStorageDisk<?>[8], otherFluids = new IStorageDisk<?>[8];
        AtomicReference<UnifiedMountCoordinator.Lease> replacement = new AtomicReference<>();
        Runnable retry = () -> replacement.set(manager.mounts().acquire(root, other, 0,
                otherItems, otherFluids, current.get(), () -> {}));
        assertNull(manager.mounts().acquire(root, other, 0, otherItems, otherFluids, current.get(), retry));
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        manager.mounts().sweep();
        assertFalse(first.valid());
        assertNotNull(replacement.get()); assertTrue(replacement.get().valid());
        verify(level, never()).getBlockEntity(any());
    }

    @Test void unloadedDiskRemountsWhenRsReusesTheSameNodeAfterChunkReload() throws Exception {
        setup();
        var core = manager.entry(root.id()).core;
        core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        core.insertFluid(new FluidStack(Fluids.WATER, 1), 1000, true);
        INetwork network = mock(INetwork.class, RETURNS_DEEP_STUBS);
        when(node.getNetwork()).thenReturn(network);
        AtomicInteger retries = new AtomicInteger();
        AtomicReference<UnifiedMountCoordinator.Lease> replacement = new AtomicReference<>();
        Runnable retry = () -> {
            retries.incrementAndGet();
            var restored = manager.mounts().acquire(root, level, node, 0, items, fluids, current.get(), () -> {});
            replacement.set(restored);
            if (restored != null) {
                items[0] = new UnifiedBoundDisk<ItemStack>(restored, core, FrozenKey.Kind.ITEM);
                fluids[0] = new UnifiedBoundDisk<FluidStack>(restored, core, FrozenKey.Kind.FLUID);
            }
        };
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retry);
        var oldItem = new UnifiedBoundDisk<ItemStack>(first, core, FrozenKey.Kind.ITEM);
        var oldFluid = new UnifiedBoundDisk<FluidStack>(first, core, FrozenKey.Kind.FLUID);
        items[0] = oldItem; fluids[0] = oldFluid;
        assertTrue(first.valid());
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        when(node.getLevel()).thenReturn(null);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertFalse(first.valid()); assertNull(items[0]); assertNull(fluids[0]);
        assertEquals(0, retries.get());

        // RS 将槽位保留在节点管理器中，区块重载会复用节点，不会再次 read() 或触发插拔。
        LevelChunk reloadedChunk = mock(LevelChunk.class);
        Map<BlockPos, BlockEntity> reloadedBlocks = new HashMap<>();
        when(reloadedChunk.getBlockEntities()).thenReturn(reloadedBlocks);
        when(chunks.getChunkNow(0, 0)).thenReturn(reloadedChunk);
        manager.mounts().sweep();
        assertEquals(0, retries.get());
        BlockEntity reloadedBlock = mock(BlockEntity.class, withSettings().extraInterfaces(INetworkNodeProxy.class));
        when(((INetworkNodeProxy<?>) reloadedBlock).getNode()).thenReturn(node);
        reloadedBlocks.put(BlockPos.ZERO, reloadedBlock);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(1, retries.get()); assertNotNull(replacement.get());
        assertTrue(replacement.get().valid()); assertFalse(first.valid());
        assertEquals(17, items[0].getStored()); assertEquals(1000, fluids[0].getStored());
        assertTrue(oldItem.extract(new ItemStack(Items.DIAMOND), 1, 0, Action.PERFORM).isEmpty());
        assertTrue(oldFluid.extract(new FluidStack(Fluids.WATER, 1), 1, 0, Action.PERFORM).isEmpty());
        assertEquals(17, core.items.total()); assertEquals(1000, core.fluids.total());
        verify(network.getItemStorageCache(), times(2)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(network.getFluidStorageCache(), times(2)).invalidate(InvalidateCause.DISK_INVENTORY_CHANGED);
        verify(level, never()).getBlockEntity(any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void unloadedDiskRetryDoesNotMountRemovedOrReplacedPhysicalDisk(boolean removed) throws Exception {
        setup();
        AtomicInteger retries = new AtomicInteger();
        var first = manager.mounts().acquire(root, node, 0, items, fluids, current.get(), retries::incrementAndGet);
        assertTrue(first.valid());
        when(chunks.getChunkNow(0, 0)).thenReturn(null);
        manager.mounts().sweep();
        if (removed) current.set(ItemStack.EMPTY);
        else ((UnifiedDiskItem) current.get().getItem()).setIdentity(current.get(), UUID.randomUUID(), root.worldId());
        when(chunks.getChunkNow(0, 0)).thenReturn(chunk);
        for (int i = 0; i < 25; i++) manager.mounts().sweep();
        assertEquals(0, retries.get()); assertFalse(first.valid());
        assertFalse(manager.mounts().mounted(root.id()));
        assertNull(items[0]); assertNull(fluids[0]);
        verify(level, never()).getBlockEntity(any());
    }

    @Test void itemAndFluidViewsPreservePermissionsSimulationAndIndependentListeners() throws Exception {
        setup(); var lease = lease(); assertTrue(lease.valid());
        var core = manager.entry(root.id()).core;
        UnifiedBoundDisk<ItemStack> item = new UnifiedBoundDisk<>(lease, core, FrozenKey.Kind.ITEM);
        UnifiedBoundDisk<FluidStack> fluid = new UnifiedBoundDisk<>(lease, core, FrozenKey.Kind.FLUID);
        IStorageDiskListener itemListener = mock(IStorageDiskListener.class), fluidListener = mock(IStorageDiskListener.class);
        AtomicReference<AccessType> access = new AtomicReference<>(AccessType.INSERT_EXTRACT);
        item.setSettings(itemListener, access::get); fluid.setSettings(fluidListener, access::get);
        ItemStack stone = new ItemStack(Items.STONE);
        assertTrue(item.insert(stone, Integer.MAX_VALUE, Action.SIMULATE).isEmpty());
        assertEquals(0, item.getStored()); verifyNoInteractions(itemListener, fluidListener);
        assertTrue(item.insert(stone, Integer.MAX_VALUE, Action.PERFORM).isEmpty());
        FluidStack water = new FluidStack(Fluids.WATER, 1);
        assertTrue(fluid.insert(water, Integer.MAX_VALUE, Action.PERFORM).isEmpty());
        assertEquals(Integer.MAX_VALUE, item.getStored()); assertEquals(Integer.MAX_VALUE, fluid.getStored());
        verify(itemListener, times(1)).onChanged(); verify(fluidListener, times(1)).onChanged();
        access.set(AccessType.INSERT);
        assertTrue(item.extract(stone, 1, IComparer.COMPARE_NBT, Action.PERFORM).isEmpty());
        assertEquals(0, item.getCacheDelta(0, 7, ItemStack.EMPTY));
        access.set(AccessType.EXTRACT);
        assertEquals(7, item.insert(stone, 7, Action.PERFORM).getCount());
        assertEquals(1, fluid.extract(water, 1, IComparer.COMPARE_NBT, Action.PERFORM).getAmount());
        ItemStack returned = item.getStacks().iterator().next(); returned.setCount(0);
        assertEquals(Integer.MAX_VALUE, item.getStored());
        access.set(AccessType.INSERT_EXTRACT);
        assertTrue(item.insert(current.get(), 1, Action.PERFORM).getCount() > 0);
    }

    @Test void fuzzyExtractionReturnsOneActualVariantAndQuantityFlagIsHonored() throws Exception {
        setup(); var lease = lease(); var core = manager.entry(root.id()).core;
        UnifiedBoundDisk<ItemStack> item = new UnifiedBoundDisk<>(lease, core, FrozenKey.Kind.ITEM);
        ItemStack one = UnifiedDiskCoreTest.variant(1).itemStack(1), two = UnifiedDiskCoreTest.variant(2).itemStack(1);
        item.insert(one, 7, Action.PERFORM); item.insert(two, 8, Action.PERFORM);
        ItemStack result = item.extract(new ItemStack(Items.STONE), 20, 0, Action.SIMULATE);
        assertEquals(7, result.getCount()); assertEquals(1, result.getTag().getInt("variant"));
        assertEquals(15, item.getStored());
        result = item.extract(new ItemStack(Items.STONE, 8), 20, IComparer.COMPARE_QUANTITY, Action.PERFORM);
        assertEquals(8, result.getCount()); assertEquals(2, result.getTag().getInt("variant"));
        assertEquals(7, item.getStored());
    }

    @Test void exactBucketVolumeFluidExtractionSucceeds() throws Exception {
        setup(); var lease = lease(); var core = manager.entry(root.id()).core;
        UnifiedBoundDisk<FluidStack> fluid = new UnifiedBoundDisk<>(lease, core, FrozenKey.Kind.FLUID);
        FluidStack water = new FluidStack(Fluids.WATER, 1000);

        assertTrue(fluid.insert(water, 1000, Action.PERFORM).isEmpty());
        FluidStack selected = fluid.getStacks().iterator().next();
        FluidStack extracted = fluid.extract(selected, 1000, IComparer.COMPARE_NBT, Action.PERFORM);

        assertEquals(Fluids.WATER, extracted.getFluid());
        assertEquals(1000, extracted.getAmount());
        assertEquals(0, fluid.getStored());
    }

    @Test void duplicateUuidAndStaleWrappersCannotOperate() throws Exception {
        setup(); var first = lease();
        DiskDriveNetworkNode other = mock(DiskDriveNetworkNode.class);
        var second = manager.mounts().acquire(root, other, 0, new IStorageDisk<?>[8], new IStorageDisk<?>[8], current.get(), () -> {});
        assertNull(second);
        var item = new UnifiedBoundDisk<ItemStack>(first, manager.entry(root.id()).core, FrozenKey.Kind.ITEM);
        item.insert(new ItemStack(Items.DIAMOND), 5, Action.PERFORM);
        current.set(ItemStack.EMPTY);
        assertTrue(item.extract(new ItemStack(Items.DIAMOND), 5, 0, Action.PERFORM).isEmpty());
        assertEquals(5, manager.entry(root.id()).core.items.total());
        manager.mounts().releaseSlot(node, 0); assertFalse(first.valid());
    }

    @Test void disabledStartupPreservesFilesAndReopeningRestoresSameContents() throws Exception {
        setup(); var entry = manager.entry(root.id());
        FrozenKey key = FrozenKey.item(new ItemStack(Items.DIAMOND)); entry.core.insert(key, 17, true);
        UUID diskId = root.id(), worldId = root.worldId();
        manager.flush(); UnifiedDiskManager.stop(server);
        CommentedConfig config = CommentedConfig.inMemory(); RSStorageConfig.SPEC.correct(config);
        config.set("unifiedDisk.enabled", false); RSStorageConfig.SPEC.setConfig(config);
        manager = UnifiedDiskManager.get(level); assertFalse(manager.enabled());
        assertThrows(Exception.class, () -> manager.create(null));
        assertEquals(17, manager.entry(diskId).core.items.amount(key));
        UnifiedDiskManager.stop(server); RSStorageConfig.SPEC.setConfig(null);
        manager = UnifiedDiskManager.get(level); assertTrue(manager.enabled());
        assertEquals(worldId, manager.worldId()); assertEquals(17, manager.entry(diskId).core.items.amount(key));
    }

    @Test void recoveryAfterRestartFindsOriginalItemAndFluidCheckpointWithoutCreatingNewDisk() throws Exception {
        setup(); var original = manager.entry(root.id()).core;
        FrozenKey key = UnifiedDiskCoreTest.variant(71);
        original.insert(key, 123456, true);
        original.insertFluid(new FluidStack(Fluids.WATER, 1), 987654, true);
        UUID diskId = root.id(), worldId = root.worldId();
        manager.flush(); UnifiedDiskManager.stop(server);
        manager = UnifiedDiskManager.get(level);
        assertEquals(List.of(diskId), manager.savedDiskIds());
        ItemStack replacement = spy(new ItemStack(Items.STONE));
        UnifiedDiskItem item = mock(UnifiedDiskItem.class, CALLS_REAL_METHODS);
        doReturn(item).when(replacement).getItem();
        manager.restoreIdentity(diskId, replacement);
        assertEquals(diskId, item.getId(replacement)); assertEquals(worldId, item.worldId(replacement));
        assertEquals(123456, manager.entry(diskId).core.items.amount(key));
        assertEquals(987654, manager.entry(diskId).core.fluids.total());
        assertEquals(List.of(diskId), manager.savedDiskIds());
        ItemStack missing = spy(new ItemStack(Items.STONE));
        doReturn(item).when(missing).getItem();
        assertThrows(Exception.class, () -> manager.restoreIdentity(UUID.randomUUID(), missing));
        assertFalse(missing.hasTag());
        assertEquals(List.of(diskId), manager.savedDiskIds());
    }

    @Test void rootProxyIsSmallReadOnlyAndUnknownFormatPreservesOriginal() throws Exception {
        setup();
        assertTrue(root.getStacks().isEmpty()); assertEquals(10, root.insert(new ItemStack(Items.STONE), 10, Action.PERFORM).getCount());
        assertTrue(root.extract(new ItemStack(Items.STONE), 10, 0, Action.PERFORM).isEmpty());
        CompoundTag future = root.writeToNbt(); future.putInt("Format", 200); future.putString("extra", "preserve");
        UnifiedDiskRoot unsupported = new UnifiedDiskRoot(manager, future);
        assertFalse(unsupported.compatible()); assertEquals(future, unsupported.writeToNbt());
        future.putString("extra", "changed"); assertEquals("preserve", unsupported.writeToNbt().getString("extra"));
    }

    @Test void tooltipSummaryUsesLiveCoreAndCachedSummaryAfterEviction() throws Exception {
        setup(); var entry = manager.entry(root.id());
        entry.core.insertItem(new ItemStack(Items.DIAMOND), 17, true);
        assertEquals(17, manager.summary(root.id()).items());
        manager.flush(); when(server.getTickCount()).thenReturn(1200); manager.tick();
        assertNull(entry.core);
        assertEquals(17, manager.summary(root.id()).items()); assertNull(entry.core);
        manager.entry(root.id()).core.insertItem(new ItemStack(Items.DIAMOND), 3, true);
        assertEquals(20, manager.summary(root.id()).items());
        UUID player = UUID.randomUUID();
        assertTrue(manager.allowTooltipRequest(player)); assertFalse(manager.allowTooltipRequest(player));
        when(server.getTickCount()).thenReturn(1210); assertTrue(manager.allowTooltipRequest(player));
        manager.forgetTooltipPlayer(player); assertTrue(manager.allowTooltipRequest(player));
    }
}
