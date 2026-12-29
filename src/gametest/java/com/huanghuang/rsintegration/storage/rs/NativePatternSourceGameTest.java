package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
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
    public static void multipleRealSourcesKeepRawIdentityAndUnprovedDiskCannotSupplyOwnedTask(GameTestHelper test) {
        RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.set(true);
        RSIntegrationConfig.ENABLE_AUTO_CRAFTING.set(true);
        PatternConfigRevision.configChanged();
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
                    // 在真实自有任务取料之后才挂上未知目的盘，并把原版物品目的盘填满。
                    var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
                    var stack = new ItemStack(disk);
                    test.assertTrue(disk.initialize(stack, test.getLevel(), player.getUUID()), "独立测试归墟盘初始化失败");
                    test.assertTrue(drive.getNode().getDisks().insertItem(3, stack, false).isEmpty(), "真实归墟盘装入失败");
                }).thenWaitUntil(() -> {
                    var unknownDisk = drive.getNode().getItemDisks()[3];
                    test.assertTrue(unknownDisk instanceof PatternItemWrapperAccessor wrapper
                                    && wrapper.rsi$getPatternParent() instanceof UnifiedBoundDisk<?> bound && bound.ready(), "等待真实归墟盘挂载");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    @SuppressWarnings("unchecked") IStorageDisk<ItemStack> unknownDisk = drive.getNode().getItemDisks()[3];
                    var material = new ItemStack(Items.NETHERITE_INGOT);
                    var filler = new ItemStack(Items.DIRT);
                    test.assertTrue(unknownDisk.insert(material, 4, Action.PERFORM).isEmpty(), "真实归墟盘预置失败");

                    // 空标签不能因正常RSI写入的压平规则被变成另一变体。此写回保护必须返回原始实物而不尝试写入。
                    var emptyTag = new ItemStack(Items.IRON_INGOT, 2);
                    emptyTag.setTag(new CompoundTag());
                    var refused = NativePatternWriteFence.item(network, emptyTag, 2, Action.PERFORM,
                            () -> { throw new AssertionError("未证空标签不得实际写入"); });
                    test.assertTrue(refused.getCount() == 2 && refused.getTag() != null && refused.getTag().isEmpty(),
                            "空标签实物必须精确保留为未写余量");

                    for (var source : network.getItemStorageCache().getStorages()) {
                        if (NativePatternExtractionFence.physicalSource(source, filler) == null) continue;
                        source.insert(filler, 1000, Action.PERFORM);
                        test.assertTrue(source.getStored() == 1000, "原版物品目的盘必须实际填满");
                    }
                    network.getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
                    long stamp = session[0].patternVersion(player);
                    test.assertTrue(network.extractItem(material, 3, Action.SIMULATE).getCount() == 3
                                    && session[0].simulatePatternStock(player, Map.of(FrozenKey.item(material), 3L), stamp) == null,
                            "已有普通RS归墟模拟应保持，未证来源不能变成自有样板可提凭据");
                    var unknownTake = session[0].takePatternItem(player, material, 3, stamp);
                    test.assertTrue(unknownTake.status() == StorageOperationStatus.UNAVAILABLE
                                    && unknownTake.transferredAmount().orElseThrow() == 0
                                    && unknownTake.extractedStacks().isEmpty()
                                    && network.extractItem(material, 4, Action.SIMULATE).getCount() == 4,
                            "父图真实PERFORM不能从未证归墟取料，也不能伪造持有量");
                    var parentRest = session[0].returnPatternItem(player, parentHeld[0], stamp);
                    test.assertTrue(parentRest != null && parentRest.getCount() == 1 && parentRest.is(Items.GOLD_NUGGET)
                                    && unknownDisk.extract(parentHeld[0], 1, IComparer.COMPARE_NBT, Action.SIMULATE).isEmpty(),
                            "满已证目的盘时父图实际拥有实物只能保留未写余量，不能写进未知归墟");
                    parentHeld[0] = parentRest;
                    test.assertTrue(session[0].cancelPatternTask(player, claim[0]), "只取消本单 UUID");
                }).thenWaitUntil(() -> {
                    var network = controller.getNetwork();
                    @SuppressWarnings("unchecked") IStorageDisk<ItemStack> unknownDisk = drive.getNode().getItemDisks()[3];
                    test.assertTrue(claim[0].cancelled() && !claim[0].unknown()
                                    && network.getCraftingManager().getTask(claim[0].taskId()) == null
                                    && network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 0
                                    && unknownDisk.extract(aa, 5, IComparer.COMPARE_NBT, Action.SIMULATE).isEmpty()
                                    && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7
                                    && network.getFluidStorageCache().getList().getCount(water, IComparer.COMPARE_NBT) == 150,
                            "挂入未知目的盘后实际取消必须保留未写入物品，已证液体按实际退回");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    var material = new ItemStack(Items.NETHERITE_INGOT);
                    test.assertTrue(network.extractItem(material, 1, Action.PERFORM).getCount() == 1
                                    && network.extractItem(material, 4, Action.SIMULATE).getCount() == 3,
                            "普通真实RS归墟操作不能被自有写回/来源scope污染");
                    test.assertTrue(network.extractItem(new ItemStack(Items.DIRT), 5, Action.PERFORM).getCount() == 5,
                            "为原网专属实际余料腾出标准盘空间");
                }).thenWaitUntil(() -> {
                    var network = controller.getNetwork();
                    @SuppressWarnings("unchecked") IStorageDisk<ItemStack> unknownDisk = drive.getNode().getItemDisks()[3];
                    test.assertTrue(network.getItemStorageCache().getList().getCount(aa, IComparer.COMPARE_NBT) == 5
                                    && unknownDisk.extract(aa, 5, IComparer.COMPARE_NBT, Action.SIMULATE).isEmpty()
                                    && network.getItemStorageCache().getList().getCount(bb, IComparer.COMPARE_NBT) == 7,
                            "实际未写余料只能在已证原网目的盘恢复，不得串变体/归墟");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    @SuppressWarnings("unchecked") IStorageDisk<ItemStack> unknownDisk = drive.getNode().getItemDisks()[3];
                    test.assertTrue(network.extractItem(new ItemStack(Items.DIRT), 1, Action.PERFORM).getCount() == 1,
                            "为实际父图余物单独腾出标准盘空间");
                    var parentRest = session[0].returnPatternItem(player, parentHeld[0], session[0].patternVersion(player));
                    test.assertTrue(parentRest != null && parentRest.isEmpty()
                                    && network.getItemStorageCache().getList().getCount(new ItemStack(Items.GOLD_NUGGET)) == 1
                                    && unknownDisk.extract(new ItemStack(Items.GOLD_NUGGET), 1, IComparer.COMPARE_NBT, Action.SIMULATE).isEmpty(),
                            "父图实物只能按已知真实回执返还原网标准目的盘一次");
                    parentHeld[0] = parentRest;
                    admission.close();
                }).thenSucceed();
    }
}
