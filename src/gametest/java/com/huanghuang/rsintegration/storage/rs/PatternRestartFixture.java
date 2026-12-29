package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.util.FakePlayer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;
import java.util.Map;

/** 只在指定的两次独立测试服使用固定、与结构测试隔离的两个真实网络。 */
final class PatternRestartFixture {
    static final BlockPos POSITIVE = new BlockPos(96, 80, 96);
    static final BlockPos REPLACEMENT = new BlockPos(112, 80, 96);
    static final BlockPos UNIFIED_OK = new BlockPos(128, 80, 96);
    static final BlockPos UNIFIED_FAILED = new BlockPos(144, 80, 96);
    static final UUID OWNER = id("owner");
    static final UUID ACTIVE = id("active");
    static final UUID ESCROW = id("escrow");
    static final UUID OLD_NETWORK = id("oldNetwork");
    static final UUID UNIFIED_POSITIVE = id("unified-positive");
    static final UUID UNIFIED_UNCERTAIN = id("unified-uncertain");

    record Fixture(ControllerBlockEntity controller, DiskDriveBlockEntity drive,
                   CrafterBlockEntity crafter, FakePlayer player) {
        INetwork network() { return controller.getNetwork(); }
        void ready(GameTestHelper test) {
            test.assertTrue(network().canRun() && crafter.getNode().getNetwork() == network()
                    && drive.getNode().getNetwork() == network(), "固定世界原网未上线");
        }
    }

    record Running(ICraftingTask task, OwnedPatternTasks.Claim claim) {}

    private static UUID id(String label) {
        return UUID.nameUUIDFromBytes(("rsi-stage4-restart:" + label).getBytes(StandardCharsets.UTF_8));
    }

    static Fixture install(GameTestHelper test, BlockPos pos, boolean processing) {
        ServerLevel level = test.getLevel();
        // 此坐标只属于隔离世界，强制加载以确保正常关闭保存及下次真实重开。
        level.setChunkForced(pos.getX() >> 4, pos.getZ() >> 4, true);
        level.getChunkAt(pos);
        level.setBlockAndUpdate(pos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get().defaultBlockState());
        level.setBlockAndUpdate(pos.east(), RSBlocks.DISK_DRIVE.get().defaultBlockState());
        var block = RSBlocks.CRAFTER.get(DyeColor.WHITE).get();
        level.setBlockAndUpdate(pos.east(2), block.defaultBlockState().setValue(block.getDirection().getProperty(), Direction.SOUTH));
        Fixture fixture = loaded(test, pos);
        var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, level, fixture.player(), 0, false);
        test.assertTrue(fixture.drive().getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "真实盘装入失败");
        ItemStack wooden = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(wooden);
        PatternItem.setExact(wooden, true);
        PatternItem.setInputSlot(wooden, 0, new ItemStack(Items.OAK_LOG));
        test.assertTrue(fixture.crafter().getNode().getPatternInventory().insertItem(0, wooden, false).isEmpty(), "普通样板安装失败");
        if (processing) {
            ItemStack ore = new ItemStack(RSItems.PATTERN.get());
            PatternItem.setToCurrentVersion(ore);
            PatternItem.setExact(ore, true);
            PatternItem.setProcessing(ore, true);
            PatternItem.setInputSlot(ore, 0, new ItemStack(Items.RAW_IRON));
            // 两种外料确保跨 JVM 恢复确实经过多键库存快照比对。
            PatternItem.setInputSlot(ore, 1, new ItemStack(Items.COAL));
            PatternItem.setOutputSlot(ore, 0, new ItemStack(Items.IRON_INGOT));
            test.assertTrue(fixture.crafter().getNode().getPatternInventory().insertItem(1, ore, false).isEmpty(),
                    "待外部机的加工样板安装失败");
        }
        return fixture;
    }

    static Fixture installUnified(GameTestHelper test, BlockPos pos) {
        Fixture fixture = install(test, pos, true);
        var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
        var stack = new ItemStack(disk);
        test.assertTrue(disk.initialize(stack, test.getLevel(), OWNER), "真实归墟盘初始化失败");
        test.assertTrue(fixture.drive().getNode().getDisks().insertItem(1, stack, false).isEmpty(),
                "真实归墟盘装入失败");
        return fixture;
    }

    static void unifiedReady(GameTestHelper test, Fixture fixture) {
        fixture.ready(test);
        var disk = fixture.drive().getNode().getItemDisks()[1];
        test.assertTrue(disk instanceof PatternItemWrapperAccessor accessor
                && accessor.rsi$getPatternParent() instanceof UnifiedBoundDisk<?> bound && bound.ready(),
                "等待真实归墟盘挂载");
    }

    static void seedUnified(GameTestHelper test, Fixture fixture) {
        IStorageDisk<ItemStack> disk = fixture.drive().getNode().getItemDisks()[1];
        test.assertTrue(disk.insert(new ItemStack(Items.RAW_IRON), 600, Action.PERFORM).isEmpty()
                && disk.insert(new ItemStack(Items.COAL), 600, Action.PERFORM).isEmpty(), "归墟实际预置失败");
        fixture.network().getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
        UnifiedDiskManager.existing(test.getLevel().getServer()).flush();
    }

    static UUID unifiedDiskId(Fixture fixture) {
        ItemStack stack = fixture.drive().getNode().getDisks().getStackInSlot(1);
        return ((UnifiedDiskItem) stack.getItem()).getId(stack);
    }

    static Path unifiedDirectory(GameTestHelper test, Fixture fixture) {
        return test.getLevel().getServer().getWorldPath(LevelResource.ROOT)
                .resolve("data/rs_integration/unified_disks").resolve(unifiedDiskId(fixture).toString());
    }

    static int held(ICraftingTask task, Item item) {
        return ((PatternTaskAccessor) task).rsi$getInitialHoldingItems().getStacks().stream()
                .filter(stack -> stack.getItem() == item).mapToInt(ItemStack::getCount).sum();
    }

    static Fixture loaded(GameTestHelper test, BlockPos pos) {
        ServerLevel level = test.getLevel();
        level.getChunkAt(pos);
        test.assertTrue(level.getBlockEntity(pos) instanceof ControllerBlockEntity, "上次真实controller未保存/读入");
        test.assertTrue(level.getBlockEntity(pos.east()) instanceof DiskDriveBlockEntity, "上次真实磁盘驱动未读入");
        test.assertTrue(level.getBlockEntity(pos.east(2)) instanceof CrafterBlockEntity, "上次真实合成器未读入");
        return new Fixture((ControllerBlockEntity) level.getBlockEntity(pos), (DiskDriveBlockEntity) level.getBlockEntity(pos.east()),
                (CrafterBlockEntity) level.getBlockEntity(pos.east(2)),
                new FakePlayer(level, new GameProfile(OWNER, "RSIPatternRestartOwner")));
    }

    static void add(GameTestHelper test, Fixture fixture, Item item, int amount) {
        test.assertTrue(fixture.network().insertItem(new ItemStack(item), amount, Action.PERFORM).isEmpty(), "真实存储未接收入料");
    }

    static int count(Fixture fixture, Item item) {
        return fixture.network().getItemStorageCache().getList().getCount(new ItemStack(item));
    }

    static Running begin(GameTestHelper test, Fixture fixture, UUID parent, Item item, int quantity) {
        return begin(test, fixture, parent, item, quantity, false);
    }

    static Running beginUnified(GameTestHelper test, Fixture fixture, UUID parent) {
        return begin(test, fixture, parent, Items.IRON_INGOT, 6, true);
    }

    private static Running begin(GameTestHelper test, Fixture fixture, UUID parent, Item item, int quantity,
                                 boolean verifyUnifiedSource) {
        var network = fixture.network();
        var manager = network.getCraftingManager();
        var target = new ItemStack(item);
        // 这是原生所有权边界的同版本直接对照，非生产请求/计算准入的替代路径。
        var result = manager.create(target, quantity);
        test.assertTrue(result.isOk() && result.getTask() != null, "真实原生预览失败");
        ICraftingTask task = result.getTask();
        var claim = OwnedPatternTasks.prepare(new OwnedPatternTasks.OwnerKey(OWNER, parent,
                id("nonce:" + parent), RefinedStorageReference.fromNetwork(network), PatternTarget.of(target), quantity), task, network);
        test.assertTrue(claim != null, "持久归属意图失败");
        test.assertTrue(claim.markStartAttempted(), "持久可能副作用围栏失败");
        var accessor = (PatternTaskAccessor) task;
        if (verifyUnifiedSource) {
            var expected = Map.of(FrozenKey.item(new ItemStack(Items.RAW_IRON)), (long) quantity,
                    FrozenKey.item(new ItemStack(Items.COAL)), (long) quantity);
            test.assertTrue(expected.equals(NativePatternPreviewReader.simulateStock(network, expected)),
                    "真实归墟源模拟取料未完成证明");
            // 真实生产逐源 scope，绝不人工标记归墟盘；钩子须在实际 PERFORM 前自行登记。
            var fence = NativePatternExtractionFence.initial(network, accessor, expected, OwnedPatternTasks::noteUnifiedDiskUse);
            test.assertTrue(fence != null, "真实归墟初始取料 scope 不可建立");
            try (fence) { manager.start(task); }
            var actualHolding = NativePatternPreviewReader.initialHolding(accessor);
            test.assertTrue(!fence.uncertain() && fence.complete() && actualHolding != null
                    && fence.holdingMatches(actualHolding) && expected.equals(actualHolding), "实际归墟源回执未证实");
            NativePatternTaskCommands.finishObservedStart(claim, fence, accessor.rsi$getToExtractInitial().isEmpty()
                    && accessor.rsi$getToExtractInitialFluids().isEmpty());
            test.assertTrue(!claim.unknown(), "实际归墟初始物料不得进入未知状态");
        } else {
            manager.start(task);
            claim.startReturned(accessor.rsi$getToExtractInitial().isEmpty() && accessor.rsi$getToExtractInitialFluids().isEmpty());
        }
        return new Running(task, claim);
    }
}
