package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.feature.resonance.disk.ResonanceDiskWrapper;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.InfiniteDisk;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.AccessType;
import com.refinedmods.refinedstorage.api.storage.IStorage;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.FluidStorageDisk;
import com.refinedmods.refinedstorage.apiimpl.storage.disk.ItemStorageDisk;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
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

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 独立真实普通/创造盘网络；只在实际 GameTest 世界挂载特殊盘和热换实物盘。 */
@GameTestHolder("rs_integration_pattern_stage4")
@PrefixGameTestTemplate(false)
public final class NativePatternSourceIsolationGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void isolatedFiniteDiskThenSpecialSourcesAndHotSwap(GameTestHelper test) {
        run(test, ItemStorageType.ONE_K, ItemStorageType.CREATIVE);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void isolatedCreativeDiskThenSpecialSourcesAndHotSwap(GameTestHelper test) {
        run(test, ItemStorageType.CREATIVE, ItemStorageType.ONE_K);
    }

    private static void run(GameTestHelper test, ItemStorageType initial, ItemStorageType replacement) {
        PatternTestCleanup.enable(test);
        BlockPos controllerPos = new BlockPos(1, 1, 1);
        BlockPos drivePos = new BlockPos(2, 1, 1);
        BlockPos crafterPos = new BlockPos(3, 1, 1);
        // 空盘仓从一开始直接接在控制器旁，先验证原网图和唯一物理来源，再热插特殊盘。
        BlockPos specialPos = new BlockPos(1, 1, 0);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
        test.setBlock(specialPos, RSBlocks.DISK_DRIVE.get());
        var special = (DiskDriveBlockEntity) test.getBlockEntity(specialPos);
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        var crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSISourceIsolate"));
        var admission = new NativePatternGameTestAdmission(test, player);
        var planks = new ItemStack(Items.OAK_PLANKS);
        var stairs = new ItemStack(Items.OAK_STAIRS);
        var water = new FluidStack(Fluids.WATER, 1);
        var woodKey = FrozenKey.item(planks);
        var waterKey = FrozenKey.fluid(water);
        var six = Map.of(woodKey, 6L);
        var seven = Map.of(woodKey, 7L);
        var pattern = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(pattern);
        PatternItem.setExact(pattern, true);
        for (int slot : new int[]{0, 3, 4, 6, 7, 8}) PatternItem.setInputSlot(pattern, slot, planks.copy());
        test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, pattern, false).isEmpty(),
                "真实6木板→4楼梯样板安装失败");
        insertItemDisk(test, drive, player, initial);

        var sessions = new RefinedStorageSession[1];
        var old = new ItemStorageDisk[1];
        var resonance = new ResonanceDiskWrapper[1];
        var claim = new OwnedPatternTasks.Claim[1];
        var leaf = new PatternLeaf[1];
        var sequence = test.startSequence().thenIdle(60).thenExecute(() -> {
            INetwork network = controller.getNetwork();
            test.assertTrue(network.canRun() && drive.getNode().getNetwork() == network
                            && crafter.getNode().getNetwork() == network
                            && NativePatternExtractionFence.supportedNetwork(network),
                    "原生孤立网络或来源 hook 不可用");
            test.assertTrue(special.getNode().getNetwork() == network && special.getNode().isActive()
                            && special.getNode().getDisks().getStackInSlot(0).isEmpty()
                            && special.getNode().getDisks().getStackInSlot(1).isEmpty(),
                    "预置空盘仓没有加入同一原版活网络");
            old[0] = itemParent(test, drive, planks);
            test.assertTrue(old[0].getCapacity() == initial.getCapacity()
                            && network.getItemStorageCache().getStorages().size() == 1
                            && network.getFluidStorageCache().getStorages().isEmpty(),
                    "独立测试必须只存在一个指定原版物品盘");
            test.assertTrue(network.insertItem(planks, 6, Action.PERFORM).isEmpty(), "初始木板入库失败");
            sessions[0] = (RefinedStorageSession) new RefinedStorageBackend().openSession(network);
            var stamp = sessions[0].patternVersion(player);
            test.assertTrue(six.equals(sessions[0].simulatePatternStock(player, six, stamp)),
                    "单原版盘独立精确模拟失败: " + initial);
            test.assertTrue(Map.of(woodKey, 6L).equals(sessions[0].simulatePatternStock(player, seven, stamp)),
                    "没有未知盘时，真实短取必须仍可明确知道库存数量");
        });
        admission.append(sequence, () -> {
            var session = sessions[0];
            return session.previewPattern(player, stairs, 4, session.patternVersion(player));
        }, preview -> test.assertTrue(preview.status() == NativePatternPreview.Status.OK
                        && preview.externalVerified() && preview.external().equals(six),
                "孤立原版盘真实楼梯计算未认证"));
        sequence.thenExecute(() -> {
            var resonanceItem = ModItems.RESONANCE_STORAGE_DISK.get();
            var resonanceStack = new ItemStack(resonanceItem);
            resonanceItem.inventoryTick(resonanceStack, test.getLevel(), player, 0, false);
            test.assertTrue(special.getNode().getDisks().insertItem(0, resonanceStack, false).isEmpty()
                            && special.getNode().getDisks().insertItem(1, new ItemStack(ModItems.INFINITY_WATER_DISK.get()), false).isEmpty(),
                    "真实共振盘与无限水盘挂载失败");
            special.getNode().setPriority(100);
        }).thenWaitUntil(() -> {
            var network = controller.getNetwork();
            var specialDisk = special.getNode().getItemDisks()[0];
            test.assertTrue(special.getNode().getNetwork() == network && special.getNode().isActive(),
                    "热插特殊盘后空盘仓未保持原网活连接");
            test.assertTrue(specialDisk instanceof PatternItemWrapperAccessor access
                            && access.rsi$getPatternParent() instanceof ResonanceDiskWrapper,
                    "等待真实共振盘父实例，当前槽位=" + (specialDisk == null ? "null" : specialDisk.getClass().getName()));
            var virtual = special.getNode().getFluidDisks()[1];
            test.assertTrue(virtual instanceof InfiniteDisk<?>, "等待真实无限水盘流体适配器");
            test.assertTrue(network.getItemStorageCache().getStorages().stream().anyMatch(s -> s == specialDisk),
                    "真实共振盘未加入原网物品来源缓存");
            test.assertTrue(network.getFluidStorageCache().getStorages().stream().anyMatch(s -> s == virtual)
                            && ((InfiniteDisk<?>) virtual).online(network),
                    "真实无限水盘未加入原网流体来源缓存或未在线");
        }).thenExecute(() -> {
            var network = controller.getNetwork();
            var specialDisk = special.getNode().getItemDisks()[0];
            resonance[0] = (ResonanceDiskWrapper) ((PatternItemWrapperAccessor) specialDisk).rsi$getPatternParent();
            // 私有逻辑槽不是普通 RS 仓库，即使有相同物品也不能作为样板物资。
            test.assertTrue(resonance[0].manualInsert(0, planks, 1, Action.PERFORM).isEmpty(),
                    "共振盘私有逻辑槽未预置");
            network.getItemStorageCache().sort();
            test.assertTrue(network.getItemStorageCache().getStorages().get(0) == specialDisk,
                    "必须让未知共振盘排在实际原版盘前");
            assertScopeAndOrdinary(test, network, sessions[0], player, planks, six, seven);
            var stamp = sessions[0].patternVersion(player);
            test.assertTrue(sessions[0].simulatePatternStock(player, Map.of(waterKey, 1L), stamp) == null,
                    "仅无限水盘提供的虚拟水不能被当作原生实物来源");
            test.assertTrue(network.extractFluid(water, 10, Action.SIMULATE).getAmount() == 10,
                    "普通非自有无限水供应必须不变");
            // 额外挂载真正有限流体盘，测试同网高优先级虚拟流体不会挡住真实物料。
            var fluidItem = RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get();
            var disk = new ItemStack(fluidItem);
            fluidItem.inventoryTick(disk, test.getLevel(), player, 1, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(1, disk, false).isEmpty(), "真实流体盘未挂载");
        }).thenWaitUntil(() -> test.assertTrue(drive.getNode().getFluidDisks()[1] != null,
                "等待真实流体盘挂载"))
          .thenExecute(() -> {
              var network = controller.getNetwork();
              @SuppressWarnings("unchecked")
              var fluidDisk = (IStorage<FluidStack>) drive.getNode().getFluidDisks()[1];
              test.assertTrue(NativePatternExtractionFence.physicalSource(fluidDisk, water) instanceof FluidStorageDisk,
                      "真实流体盘身份未核验");
              test.assertTrue(fluidDisk.insert(water, 100, Action.PERFORM).isEmpty(), "物理水入库失败");
              network.getFluidStorageCache().invalidate(InvalidateCause.UNKNOWN);
              network.getFluidStorageCache().sort();
              test.assertTrue(network.getFluidStorageCache().getStorages().get(0) instanceof InfiniteDisk<?>,
                      "虚拟流体盘须排在物理流体盘前");
              var stamp = sessions[0].patternVersion(player);
              test.assertTrue(Map.of(waterKey, 50L).equals(sessions[0].simulatePatternStock(player, Map.of(waterKey, 50L), stamp))
                              && sessions[0].simulatePatternStock(player, Map.of(waterKey, 150L), stamp) == null,
                      "已证实物理水足量才认证，不能用虚拟水填充短缺");

              special.getNode().setPriority(-100);
              network.getItemStorageCache().sort();
              network.getFluidStorageCache().sort();
              test.assertTrue(network.getItemStorageCache().getStorages().get(0) == drive.getNode().getItemDisks()[0]
                              && six.equals(sessions[0].simulatePatternStock(player, six, stamp)),
                      "特殊盘低优先级也不应影响认证");
              // 确认真正派单时仍以高优先级未知盘在前，且后续原版盘有足量。
              special.getNode().setPriority(100);
              network.getItemStorageCache().sort();
          });
        admission.append(sequence, () -> {
            var session = sessions[0];
            long version = session.patternVersion(player);
            var preview = session.previewPattern(player, stairs, 4, version);
            test.assertTrue(preview.status() == NativePatternPreview.Status.OK && preview.externalVerified()
                            && preview.external().equals(six) && !preview.planFingerprint().isEmpty(),
                    "特殊盘共存后真实原生规划应仍然认证");
            return new PatternLeaf(new PatternStamp(session.reference(), player.getUUID(),
                    PatternStamp.Mode.AUTHORIZED, version, PatternConfigRevision.current()),
                    PatternTarget.of(stairs), 4, six, preview.planFingerprint());
        }, prepared -> leaf[0] = prepared);
        admission.append(sequence, () -> {
            var chosen = leaf[0];
            var key = new OwnedPatternTasks.OwnerKey(player.getUUID(), UUID.randomUUID(), UUID.randomUUID(),
                    chosen.stamp().reference(), chosen.target(), chosen.amount());
            var started = sessions[0].startPatternTask(player, chosen, key);
            test.assertTrue(started != null && !started.unknown() && !started.cancelRequested(),
                    "特殊盘共存不应阻止已足额证明的真实原生派单");
            return started;
        }, started -> claim[0] = started);
        sequence.thenWaitUntil(() -> test.assertTrue(claim[0].nativeCompleted() && claim[0].confirmed() == 4
                        && !claim[0].unknown(), "期待真实4楼梯根产物"))
                .thenExecute(() -> {
                    int[] delivered = {0};
                    while (claim[0].hasPending()) {
                        test.assertTrue(claim[0].publishNext(stack -> {
                            test.assertTrue(stack.is(Items.OAK_STAIRS), "回件身份不符");
                            delivered[0] += stack.getCount();
                        }), "真实楼梯未交付");
                    }
                    test.assertTrue(delivered[0] == 4 && old[0].getStored() == 0
                                    && resonance[0].getInternalStacks().stream().mapToInt(ItemStack::getCount).sum() == 1,
                            "只能消费标准盘6木板，不能动共振盘的私有逻辑槽");

                    // 热拔已重新装入实物的旧盘并换入空盘，验证见证绝不继续使用旧父盘实物。
                    test.assertTrue(old[0].insert(planks, 6, Action.PERFORM).isEmpty(), "热换前旧盘预置失败");
                    controller.getNetwork().getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
                    test.assertTrue(!drive.getNode().getDisks().extractItem(0, 1, false).isEmpty(), "旧盘热拔失败");
                    insertItemDisk(test, drive, player, replacement);
                }).thenWaitUntil(() -> {
                    var current = drive.getNode().getItemDisks()[0];
                    test.assertTrue(current != null && NativePatternExtractionFence.physicalSource(current, planks) != old[0],
                            "等待实际新父盘替换");
                }).thenExecute(() -> {
                    var network = controller.getNetwork();
                    var current = itemParent(test, drive, planks);
                    test.assertTrue(current.getStored() == 0 && old[0].getStored() == 6,
                            "热拔旧盘真实库存与空新盘必须相互独立");
                    var stamp = sessions[0].patternVersion(player);
                    test.assertTrue(sessions[0].simulatePatternStock(player, six, stamp) == null,
                            "空新盘不得借旧父盘或未知共振盘伪造足量");
                    test.assertTrue(current.insert(planks, 6, Action.PERFORM).isEmpty(), "新盘补木板失败");
                    network.getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
                    stamp = sessions[0].patternVersion(player);
                    test.assertTrue(six.equals(sessions[0].simulatePatternStock(player, six, stamp))
                                    && old[0].getStored() == 6 && current.getStored() == 6,
                            "新盘当前来源须独立认证，不能消费仍在热拔旧盘中的实物");
                }).thenSucceed();
    }

    private static void assertScopeAndOrdinary(GameTestHelper test, INetwork network, RefinedStorageSession session,
                                              FakePlayer player, ItemStack planks, Map<FrozenKey, Long> six,
                                              Map<FrozenKey, Long> seven) {
        // 使用真实 Network 的实时储存列表，加入可计数的未知源作为调用边界探针。
        // 不依赖其模拟回执或 getStored；在同一调用栈清理，避免影响后续原生 cache 生命周期。
        var unknown = new UnknownItemSource();
        var storages = network.getItemStorageCache().getStorages();
        storages.add(0, unknown);
        try {
            test.assertTrue(network.extractItem(planks, 1, Action.SIMULATE).getCount() == 1
                            && unknown.access == 1 && unknown.extract == 1,
                    "普通非自有原生取料仍须询问并调用未知源");
            unknown.access = 0;
            unknown.extract = 0;
            long stamp = session.patternVersion(player);
            test.assertTrue(six.equals(session.simulatePatternStock(player, six, stamp))
                            && session.simulatePatternStock(player, seven, stamp) == null,
                    "未知盘只可跳过：足量可证、短缺仍未知");
            var taken = session.takePatternItem(player, planks, 1, stamp);
            test.assertTrue(taken.complete() && taken.extractedStacks().size() == 1
                            && taken.extractedStacks().get(0).getCount() == 1,
                    "实际原版盘 PERFORM 不应受未知源阻塞");
            var remainder = session.returnPatternItem(player, taken.extractedStacks().get(0), stamp);
            test.assertTrue(remainder != null && remainder.isEmpty(), "已证真实原版实物仅归还一次");
            test.assertTrue(unknown.access == 0 && unknown.extract == 0 && unknown.other == 0,
                    "本方见证和实际退款不得调用未知盘的权限、提取、容量、缓存或插入方法");
        } finally {
            storages.remove(unknown);
        }
    }

    private static void insertItemDisk(GameTestHelper test, DiskDriveBlockEntity drive, FakePlayer player,
                                       ItemStorageType type) {
        var item = RSItems.ITEM_STORAGE_DISKS.get(type).get();
        var stack = new ItemStack(item);
        item.inventoryTick(stack, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, stack, false).isEmpty(), "指定原版盘装入失败");
    }

    private static ItemStorageDisk itemParent(GameTestHelper test, DiskDriveBlockEntity drive, ItemStack probe) {
        var parent = NativePatternExtractionFence.physicalSource(drive.getNode().getItemDisks()[0], probe);
        test.assertTrue(parent instanceof ItemStorageDisk && parent.getClass() == ItemStorageDisk.class,
                "应为已核验真实原版物品父盘");
        return (ItemStorageDisk) parent;
    }

    private static final class UnknownItemSource implements IStorage<ItemStack> {
        int access;
        int extract;
        int other;
        @Override public Collection<ItemStack> getStacks() { other++; return List.of(); }
        @Override public ItemStack insert(ItemStack stack, int size, Action action) {
            other++; return stack.copyWithCount(size);
        }
        @Override public ItemStack extract(ItemStack stack, int size, int flags, Action action) {
            extract++; return ItemStack.EMPTY;
        }
        @Override public int getStored() { other++; return 0; }
        @Override public int getPriority() { other++; return 1000; }
        @Override public AccessType getAccessType() { access++; return AccessType.EXTRACT; }
        @Override public int getCacheDelta(int stored, int size, ItemStack remainder) { other++; return 0; }
    }
}
