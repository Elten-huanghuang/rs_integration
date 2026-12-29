package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.ModItems;

import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.core.UnifiedDiskCore;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskManager;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.FluidStorageDisk;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.blockentity.FluidStorageBlockEntity;
import com.refinedmods.refinedstorage.blockentity.StorageBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.UUID;

/** 只在隔离真 Forge 世界中验证每个实际物品/流体来源的全量与短取，以及未知来源拒绝。 */
@GameTestHolder("rs_integration_pattern_stage4")
@PrefixGameTestTemplate(false)
public final class NativePatternSourceGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void multipleRealSourcesKeepRawIdentityAndUnifiedPartialRefundConservesLongQuantity(GameTestHelper test) {
        PatternTestCleanup.enable(test);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSISourceStage4"));
        var admission = new NativePatternGameTestAdmission(test, player);
        var controllerPos = new BlockPos(1, 1, 1);
        var drivePos = new BlockPos(2, 1, 1);
        var crafterPos = new BlockPos(3, 1, 1);
        var storagePos = new BlockPos(1, 1, 0);
        var fluidPos = new BlockPos(1, 2, 1);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
        test.setBlock(storagePos, RSBlocks.STORAGE_BLOCKS.get(ItemStorageType.ONE_K).get());
        test.setBlock(fluidPos, RSBlocks.FLUID_STORAGE_BLOCKS.get(FluidStorageType.SIXTY_FOUR_K).get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        var crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
        var storage = (StorageBlockEntity) test.getBlockEntity(storagePos);
        var fluidStorage = (FluidStorageBlockEntity) test.getBlockEntity(fluidPos);
        storage.getNode().loadStorage(player);
        fluidStorage.getNode().loadStorage(player);
        var itemDisk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        for (int i = 0; i < 2; i++) {
            var stack = new ItemStack(itemDisk);
            itemDisk.inventoryTick(stack, test.getLevel(), player, i, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(i, stack, false).isEmpty(), "实际标准盘装入失败");
        }
        var fluidDisk = RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get();
        var fluidDiskStack = new ItemStack(fluidDisk);
        fluidDisk.inventoryTick(fluidDiskStack, test.getLevel(), player, 2, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(2, fluidDiskStack, false).isEmpty(), "实际流体盘装入失败");

        var aa = new ItemStack(Items.REDSTONE, 5);
        aa.getOrCreateTag().putInt("Aa", 1);
        var bb = new ItemStack(Items.REDSTONE, 7);
        bb.getOrCreateTag().putInt("BB", 1);
        var water = new FluidStack(Fluids.WATER, 150);
        test.assertTrue(PatternTarget.of(aa).hashCode() == PatternTarget.of(bb).hashCode()
                        && !PatternTarget.of(aa).equals(PatternTarget.of(bb)), "同哈希精确变体前提不成立");
        var processing = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(processing);
        PatternItem.setProcessing(processing, true);
        PatternItem.setExact(processing, true);
        PatternItem.setInputSlot(processing, 0, aa);
        PatternItem.setFluidInputSlot(processing, 0, water);
        PatternItem.setOutputSlot(processing, 0, new ItemStack(Items.GOLD_INGOT));
        test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, processing, false).isEmpty(), "真实加工样板装入失败");

        var expected = Map.of(FrozenKey.item(aa), 5L, FrozenKey.fluid(water), 150L);
        var target = PatternTarget.of(new ItemStack(Items.GOLD_INGOT));
        RefinedStorageSession[] session = new RefinedStorageSession[1];
        PatternLeaf[] leaf = new PatternLeaf[1];
        Claim[] claim = new Claim[1];
        ItemStack[] parentHeld = new ItemStack[1];
        var unifiedCore = new UnifiedDiskCore[1];
        var sequence = test.startSequence().thenIdle(60).thenExecute(() -> {
            INetwork network = controller.getNetwork();
            test.assertTrue(network.canRun() && network instanceof NativePatternSourceHookMarker
                            && network instanceof NativePatternWriteHookMarker
                            && storage.getNode().getNetwork() == network && fluidStorage.getNode().getNetwork() == network,
                    "真实原生来源网络或见证 hook 未就绪");
            @SuppressWarnings("unchecked") IStorageDisk<ItemStack> itemA = drive.getNode().getItemDisks()[0];
            @SuppressWarnings("unchecked") IStorageDisk<ItemStack> itemB = drive.getNode().getItemDisks()[1];
            @SuppressWarnings("unchecked") IStorageDisk<FluidStack> liquid = drive.getNode().getFluidDisks()[2];
            var itemWrapper = storage.getNode().getStorage();
            var liquidWrapper = fluidStorage.getNode().getStorage();
            var driveItemParent = NativePatternExtractionFence.physicalSource(itemA, aa);
            var driveFluidParent = NativePatternExtractionFence.physicalSource(liquid, water);
            var storageItemParent = NativePatternExtractionFence.physicalSource(itemWrapper, aa);
            var storageFluidParent = NativePatternExtractionFence.physicalSource(liquidWrapper, water);
            test.assertTrue(driveItemParent != null && driveItemParent.getClass() == ItemStorageDisk.class
                            && driveItemParent != itemA
                            && driveFluidParent != null && driveFluidParent.getClass() == FluidStorageDisk.class
                            && driveFluidParent != liquid
                            && storageItemParent != null && storageItemParent.getClass() == ItemStorageDisk.class
                            && storageItemParent != itemWrapper && driveItemParent != storageItemParent
                            && storageFluidParent != null && storageFluidParent.getClass() == FluidStorageDisk.class
                            && storageFluidParent != liquidWrapper && driveFluidParent != storageFluidParent,
                    "原版驱动器和储存方块均须通过各自真实标准父盘证明，不得按包装类推定");
            test.assertTrue(itemA.insert(aa.copy(), 2, Action.PERFORM).isEmpty()
                            && itemWrapper.insert(aa.copy(), 3, Action.PERFORM).isEmpty()
                            && itemB.insert(bb.copy(), 7, Action.PERFORM).isEmpty()
                            && itemB.insert(new ItemStack(Items.GOLD_NUGGET), 1, Action.PERFORM).isEmpty(),
                    "实际物品分别预置失败");
            test.assertTrue(liquid.insert(water.copy(), 60, Action.PERFORM).isEmpty()
                            && liquidWrapper.insert(water.copy(), 90, Action.PERFORM).isEmpty(),
                    "实际液体分别预置失败");
            network.getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
            network.getFluidStorageCache().invalidate(InvalidateCause.UNKNOWN);
            session[0] = (RefinedStorageSession) new RefinedStorageBackend().openSession(network);
            long stamp = session[0].patternVersion(player);
            test.assertTrue(expected.equals(session[0].simulatePatternStock(player, expected, stamp)),
                    "真实多来源联合物品/流体无法完成逐来源模拟");
            test.assertTrue(expected.equals(session[0].readPatternStock(player, expected.keySet(), stamp))
                            && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7,
                    "实际多来源模拟改变真实库存或混淆同哈希变体");
            // 含委托父图的普通物料只能让原账本消费真实受保护 PERFORM 的回执。
            var taken = session[0].takePatternItem(player, aa, 4, stamp);
            test.assertTrue(taken.complete() && taken.transferredAmount().orElseThrow() == 4
                            && taken.extractedStacks().size() == 1
                            && PatternTarget.of(taken.extractedStacks().get(0)).equals(PatternTarget.of(aa))
                            && network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 1
                            && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7,
                    "真实跨两标准来源的父图取料不能被归一化或合并错误身份");
            var returned = session[0].returnPatternItem(player, taken.extractedStacks().get(0), stamp);
            test.assertTrue(returned != null && returned.isEmpty()
                            && network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 5,
                    "真实父图持有的已证实物须原样只退一次");
            var parentTake = session[0].takePatternItem(player, new ItemStack(Items.GOLD_NUGGET), 1, stamp);
            test.assertTrue(parentTake.complete() && parentTake.extractedStacks().size() == 1,
                    "应取得真实父图持有物用于未知目的拒写对照");
            parentHeld[0] = parentTake.extractedStacks().get(0);
            var stale = session[0].takePatternItem(player, aa, 1, -1);
            test.assertTrue(stale.status() == StorageOperationStatus.UNAVAILABLE
                            && stale.transferredAmount().orElseThrow() == 0
                            && network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 5,
                    "无原网代次的父图不得实际领取或伪造已取");
            test.assertTrue(session[0].previewPattern(player, target.toStack(), 1, stamp).status()
                            == NativePatternPreview.Status.UNSUPPORTED,
                    "有效样板没有真实全局准入时仍不得 create");
        });
        admission.append(sequence, () -> {
            long stamp = session[0].patternVersion(player);
            var preview = session[0].previewPattern(player, target.toStack(), 1, stamp);
            test.assertTrue(preview.status() == NativePatternPreview.Status.OK && preview.externalVerified()
                            && preview.external().equals(expected), "真实混合来源原生计算未证实外料");
            return new PatternLeaf(new PatternStamp(session[0].reference(), player.getUUID(),
                    PatternStamp.Mode.AUTHORIZED, stamp, PatternConfigRevision.current()), target, 1,
                    preview.external(), preview.planFingerprint());
        }, prepared -> leaf[0] = prepared);
        admission.append(sequence, () -> {
            var owner = new OwnerKey(player.getUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    leaf[0].stamp().reference(), target, 1);
            var started = session[0].startPatternTask(player, leaf[0], owner);
            test.assertTrue(started != null && !started.unknown() && !started.cancelRequested(),
                    "实际多物品/流体来源未形成可核验初始私盘");
            var network = controller.getNetwork();
            test.assertTrue(network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 0
                            && network.getFluidStorageCache().getList().getCount(water, IComparer.COMPARE_NBT) == 0
                            && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7,
                    "标准盘+真实储存方块未恰好扣取本单两种资源");
            return started;
        }, started -> claim[0] = started);
        sequence.thenWaitUntil(() -> test.assertTrue(claim[0].isRegistered(), "等待实际原生注册"))
                .thenExecute(() -> {
                    // 在真实自有任务取料之后挂上归墟，并用其真实长数量上限制造部分拒收。
                    var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
                    var stack = new ItemStack(disk);
                    test.assertTrue(disk.initialize(stack, test.getLevel(), player.getUUID()), "独立测试归墟盘初始化失败");
                    test.assertTrue(drive.getNode().getDisks().insertItem(3, stack, false).isEmpty(), "真实归墟盘装入失败");
                }).thenWaitUntil(() -> {
                    var wrapper = drive.getNode().getItemDisks()[3];
                    test.assertTrue(wrapper instanceof PatternItemWrapperAccessor access
                                    && access.rsi$getPatternParent() instanceof UnifiedBoundDisk<?> bound
                                    && bound.verifiedPatternMount(controller.getNetwork(), wrapper, FrozenKey.Kind.ITEM),
                            "等待真实归墟唯一原网挂载");
                    var bound = (UnifiedBoundDisk<?>) ((PatternItemWrapperAccessor) wrapper).rsi$getPatternParent();
                    unifiedCore[0] = UnifiedDiskManager.existing(player.server).core(bound.patternDiskId());
                    test.assertTrue(unifiedCore[0] != null, "真实归墟账本缺失");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    var core = unifiedCore[0];
                    var material = new ItemStack(Items.NETHERITE_INGOT);
                    var nugget = new ItemStack(Items.GOLD_NUGGET);
                    var filler = new ItemStack(Items.DIRT);
                    test.assertTrue(core.insertItem(material, 4, true) == 4
                                    && core.insertItem(aa, Long.MAX_VALUE - 2L, true) == Long.MAX_VALUE - 2L
                                    && core.insertItem(nugget, Long.MAX_VALUE, true) == Long.MAX_VALUE,
                            "实际归墟部分可写 aa 只余2，另一资源完全满");
                    // 空标签不能因原有归一化规则成为无标签实物。
                    var emptyTag = new ItemStack(Items.IRON_INGOT, 2);
                    emptyTag.setTag(new CompoundTag());
                    var refused = NativePatternWriteFence.item(network, emptyTag, 2, Action.PERFORM,
                            () -> { throw new AssertionError("未证空标签不得实际写入"); });
                    test.assertTrue(refused.getCount() == 2 && refused.getTag() != null && refused.getTag().isEmpty(),
                            "空标签必须精确保留为未写余量");
                    for (var source : network.getItemStorageCache().getStorages()) {
                        // 两参数入口仅识别真实标准来源；归墟有自己独立的长数量上限。
                        if (NativePatternExtractionFence.physicalSource(source, filler) == null) continue;
                        source.insert(filler, 1000, Action.PERFORM);
                        test.assertTrue(source.getStored() == 1000, "原版物品目的盘必须实际填满");
                    }
                    network.getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
                    // 归墟真实余额足够也必须由已归属入口显式登记；模拟及已证零余额不得登记。
                    assertUnifiedUseGate(test, network, core, material);
                    long stamp = session[0].patternVersion(player);
                    var simulated = session[0].simulatePatternStock(player, Map.of(FrozenKey.item(material), 3L), stamp);
                    test.assertTrue(Map.of(FrozenKey.item(material), 3L).equals(simulated),
                            "真实归墟当前有效来源应精确模拟，不再默认拒绝");
                    var take = session[0].takePatternItem(player, material, 3, stamp);
                    test.assertTrue(take.complete() && take.transferredAmount().orElseThrow() == 3
                                    && core.items.amount(FrozenKey.item(material)) == 1,
                            "真实归墟必须实际扣除3而非从缓存伪造转移量");
                    var rest = session[0].returnPatternItem(player, take.extractedStacks().get(0), stamp);
                    test.assertTrue(rest != null && rest.isEmpty() && core.items.amount(FrozenKey.item(material)) == 4,
                            "实际归墟领取和归还守恒");
                    var parentRest = session[0].returnPatternItem(player, parentHeld[0], stamp);
                    test.assertTrue(parentRest != null && parentRest.getCount() == 1 && parentRest.is(Items.GOLD_NUGGET)
                                    && core.items.amount(FrozenKey.item(nugget)) == Long.MAX_VALUE,
                            "标准盘满且归墟该资源到真实长上限，拒收必须保留实物");
                    parentHeld[0] = parentRest;
                    test.assertTrue(session[0].cancelPatternTask(player, claim[0]), "只取消本单 UUID");
                }).thenWaitUntil(() -> {
                    var network = controller.getNetwork();
                    var core = unifiedCore[0];
                    test.assertTrue(claim[0].cancelled() && !claim[0].unknown()
                                    && network.getCraftingManager().getTask(claim[0].taskId()) == null
                                    && core.items.amount(FrozenKey.item(aa)) == Long.MAX_VALUE
                                    && network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == Integer.MAX_VALUE
                                    && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7
                                    && network.getFluidStorageCache().getList().getCount(water, IComparer.COMPARE_NBT) == 150,
                            "实际取消只允许真实接受2个aa，另3个仍托管，流体原样回网");
                    var row = claim[0].save();
                    test.assertTrue(row.getList("refundItems", Tag.TAG_COMPOUND).getCompound(0)
                            .getInt("amount") == 3, "仅保留归墟真实拒收余量3");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    test.assertTrue(network.extractItem(aa, 3, IComparer.COMPARE_NBT, Action.PERFORM).getCount() == 3
                                    && unifiedCore[0].items.amount(FrozenKey.item(aa)) == Long.MAX_VALUE - 3L,
                            "真实归墟腾出3单位后才允许退款重试");
                }).thenWaitUntil(() -> test.assertTrue(
                        unifiedCore[0].items.amount(FrozenKey.item(aa)) == Long.MAX_VALUE,
                        "独立实际退款重试须全数归还且不超长上限"))
                .thenExecute(() -> {
                    var network = controller.getNetwork();
                    var nugget = new ItemStack(Items.GOLD_NUGGET);
                    test.assertTrue(network.extractItem(nugget, 1, Action.PERFORM).getCount() == 1,
                            "为实际父图余物单独腾出归墟容量");
                    var parentRest = session[0].returnPatternItem(player, parentHeld[0], session[0].patternVersion(player));
                    test.assertTrue(parentRest != null && parentRest.isEmpty()
                                    && unifiedCore[0].items.amount(FrozenKey.item(nugget)) == Long.MAX_VALUE,
                            "父图保留的真实拒收物只返原网一次");
                    parentHeld[0] = parentRest;
                }).thenIdle(40)
                .thenExecute(() -> {
                    test.assertTrue(unifiedCore[0].items.amount(FrozenKey.item(aa)) == Long.MAX_VALUE
                                    && unifiedCore[0].items.amount(FrozenKey.item(bb)) == 0
                                    && controller.getNetwork().getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7
                                    && claim[0].save().getList("refundItems", Tag.TAG_COMPOUND).isEmpty(),
                            "真实归墟部分退款不得重发或串同哈希变体");
                }).thenSucceed();
    }
    private static void assertUnifiedUseGate(GameTestHelper test, INetwork network,
                                             UnifiedDiskCore core, ItemStack material) {
        var resource = material.copyWithCount(1);
        var key = FrozenKey.item(resource);
        long before = core.items.amount(key);
        try (var scope = NativePatternExtractionFence.open(network, Action.PERFORM)) {
            test.assertTrue(scope != null && scope.expect(resource, 1),
                    "真实取料见证未启用");
            var denied = network.extractItem(resource, 1, IComparer.COMPARE_NBT, Action.PERFORM);
            test.assertTrue(denied.isEmpty() && scope.stopped() && !scope.uncertain()
                            && core.items.amount(key) == before,
                    "缺少归属登记回调不能实际取出归墟物料");
        }
        int[] rejected = {0};
        try (var scope = NativePatternExtractionFence.open(network, Action.PERFORM,
                (actualNetwork, worldId, diskId) -> {
                    test.assertTrue(actualNetwork == network && core.diskId.equals(diskId)
                                    && core.worldId.equals(worldId) && core.items.amount(key) == before,
                            "必须先用当前真盘和原网登记，后实际扣除");
                    rejected[0]++;
                    return false;
                })) {
            test.assertTrue(scope != null && scope.expect(resource, 1), "真实取料见证未启用");
            var denied = network.extractItem(resource, 1, IComparer.COMPARE_NBT, Action.PERFORM);
            test.assertTrue(denied.isEmpty() && scope.stopped() && rejected[0] == 1
                            && core.items.amount(key) == before,
                    "恢复账本拒绝归属登记时必须保留归墟库存");
        }
        NativePatternDiskUse mustNotRecord = (n, w, d) -> {
            throw new AssertionError("模拟或已知零余额不应记录归墟持久化依赖");
        };
        try (var scope = NativePatternExtractionFence.open(network, Action.SIMULATE, mustNotRecord)) {
            test.assertTrue(scope != null && scope.expect(resource, 1), "真实模拟见证未启用");
            var simulated = network.extractItem(resource, 1, IComparer.COMPARE_NBT, Action.SIMULATE);
            test.assertTrue(simulated.getCount() == 1 && scope.simulated(resource, 1)
                            && core.items.amount(key) == before,
                    "真实归墟模拟不得写恢复账本或扣料");
        }
        var absent = new ItemStack(Items.IRON_INGOT);
        try (var scope = NativePatternExtractionFence.open(network, Action.PERFORM, mustNotRecord)) {
            test.assertTrue(scope != null && scope.expect(absent, 1), "实际零余额见证未启用");
            var result = network.extractItem(absent, 1, IComparer.COMPARE_NBT, Action.PERFORM);
            test.assertTrue(result.isEmpty() && scope.returned(absent, result) && !scope.stopped()
                            && core.items.amount(FrozenKey.item(absent)) == 0,
                    "精确余额为零不是未知来源，也不属于本次实物恢复依赖");
        }

        boolean failedClosed = false;
        try {
            NativePatternWriteFence.item(network, resource, 1, Action.PERFORM,
                    () -> network.insertItem(resource, 1, Action.PERFORM));
        } catch (IllegalStateException expected) {
            failedClosed = true;
        }
        test.assertTrue(failedClosed && core.items.amount(key) == before,
                "缺少归属登记回调不能实际归入归墟物料");
    }

}
