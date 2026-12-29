package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternConfigRevision;
import com.huanghuang.rsintegration.feature.pattern.guard.PatternExecutionGate;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.Claim;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks.OwnerKey;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.blockentity.ImporterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.config.IWhitelistBlacklist;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.UUID;

/** 独立 Stage3 GameTest server 内才允许启动原生自有任务，绝不使用玩家实际存档。 */
@GameTestHolder("rs_integration_pattern_stage3")
@PrefixGameTestTemplate(false)
public final class NativePatternExecutionGameTest {
    @GameTest(template = "infinite_water", timeoutTicks = 800)
    public static void ownedRootUsesExactNativeIdentityAndRealFurnaceChain(GameTestHelper test) {
        RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.set(true);
        RSIntegrationConfig.ENABLE_AUTO_CRAFTING.set(true);
        PatternConfigRevision.configChanged();

        var fixture = new Fixture(test);
        fixture.install(0, ordinary(new ItemStack(Items.OAK_LOG)));
        fixture.install(1, ordinary(new ItemStack(Items.RAW_IRON_BLOCK)));
        var furnacePattern = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(furnacePattern);
        PatternItem.setProcessing(furnacePattern, true);
        PatternItem.setExact(furnacePattern, true);
        PatternItem.setInputSlot(furnacePattern, 0, new ItemStack(Items.RAW_IRON));
        PatternItem.setOutputSlot(furnacePattern, 0, new ItemStack(Items.IRON_INGOT));
        fixture.install(2, furnacePattern);

        Claim[] owned = new Claim[2];
        UUID[] ordinary = new UUID[1];
        PatternLeaf[] leaves = new PatternLeaf[2];
        OwnerKey[] firstKey = new OwnerKey[1];
        var sequence = test.startSequence().thenIdle(60).thenExecute(() -> {
            test.assertTrue(PatternExecutionGate.enabled(fixture.player), "隔离专用启用门未开启");
            INetwork network = fixture.network();
            test.assertTrue(network.getCraftingManager() instanceof PatternManagerGuard
                            && network instanceof NativePatternSourceHookMarker,
                    "实际原生管理器和逐来源守卫未加载");
            test.assertTrue(network.insertItem(new ItemStack(Items.OAK_LOG), 2, Action.PERFORM).isEmpty(),
                    "隔离测试原木未预置");
            test.assertTrue(network.insertItem(new ItemStack(Items.RAW_IRON_BLOCK), 1, Action.PERFORM).isEmpty(),
                    "隔离测试原铁块未预置");
        });
        fixture.admission.append(sequence,
                () -> fixture.leaf(fixture.session(fixture.network()), new ItemStack(Items.OAK_PLANKS), 3),
                leaf -> { leaves[0] = leaf; firstKey[0] = fixture.key(leaf); });
        fixture.admission.append(sequence, () -> {
            var leaf = leaves[0];
            var invalid = new PatternLeaf(leaf.stamp(), leaf.target(), leaf.amount(),
                    leaf.external(), "0".repeat(64));
            return fixture.session(fixture.network()).startPatternTask(fixture.player, invalid, fixture.key(invalid));
        }, rejected -> {
            var network = fixture.network();
            test.assertTrue(rejected == null, "同外料但不同证书不得启动");
            test.assertTrue(network.getCraftingManager().getTasks().isEmpty()
                            && stock(network, new ItemStack(Items.OAK_LOG)) == 2,
                    "错误证书不得扣料或启动");
        });
        fixture.admission.append(sequence, () -> {
            var network = fixture.network();
            var claim = fixture.session(network).startPatternTask(fixture.player, leaves[0], firstKey[0]);
            test.assertTrue(claim != null && !claim.unknown(), "自有普通根未建立精确原生归属");
            // 必须在真正 start 同一调用栈核对，而不是等到下一服务器 tick。
            test.assertTrue(network.getCraftingManager().getTask(claim.taskId()) == null,
                    "原生 start 当下尚未登记任务，不能把短暂查不到误作失败");
            test.assertTrue(stock(network, new ItemStack(Items.OAK_LOG)) == 1, "自有原生普通任务应只扣一次原木");
            return claim;
        }, claim -> owned[0] = claim);
        fixture.admission.append(sequence,
                () -> fixture.session(fixture.network()).startPatternTask(fixture.player, leaves[0], firstKey[0]),
                rejected -> test.assertTrue(rejected == null && stock(fixture.network(), new ItemStack(Items.OAK_LOG)) == 1,
                        "重复 nonce 不得启动第二份任务"));
        fixture.admission.appendOracle(sequence,
                () -> fixture.network().getCraftingManager().create(new ItemStack(Items.OAK_PLANKS), 4),
                normal -> {
                    test.assertTrue(normal.isOk() && normal.getTask() != null, "独立普通原生订单无法创建");
                    ordinary[0] = normal.getTask().getId();
                    test.assertTrue(!ordinary[0].equals(owned[0].taskId()), "两笔原生同目标订单不得共享UUID");
                    fixture.network().getCraftingManager().start(normal.getTask());
                });
        sequence.thenWaitUntil(() -> {
            var claim = owned[0];
            var network = fixture.network();
            test.assertTrue(!claim.unknown() && claim.nativeCompleted() && claim.confirmed() == 3
                            && network.getCraftingManager().getTask(ordinary[0]) == null
                            && stock(network, new ItemStack(Items.OAK_PLANKS)) == 5,
                    "自有普通根应交付3木板，原生批次余量1+无归属普通订单4回原网");
        }).thenExecute(() -> {
            int delivered = fixture.publish(owned[0], Items.OAK_PLANKS);
            test.assertTrue(delivered == 3 && owned[0].published() == 3, "实际普通根收货必须只发布一次且精确三件");
        });
        fixture.admission.append(sequence,
                () -> fixture.leaf(fixture.session(fixture.network()), new ItemStack(Items.IRON_INGOT), 1),
                leaf -> leaves[1] = leaf);
        // 标准普通工作台先分解原铁块，再由真实RS加工样板投料到原版熔炉。
        fixture.admission.append(sequence,
                () -> fixture.session(fixture.network()).startPatternTask(fixture.player, leaves[1], fixture.key(leaves[1])),
                claim -> {
                    owned[1] = claim;
                    test.assertTrue(claim != null && !claim.unknown()
                                    && !claim.taskId().equals(owned[0].taskId()), "混合树自有原生子单未启动或复用了旧UUID");
                    test.assertTrue(stock(fixture.network(), new ItemStack(Items.RAW_IRON_BLOCK)) == 0,
                            "混合链只应扣其真实原始一块原铁");
                });
        sequence.thenWaitUntil(() -> {
            var claim = owned[1];
            var network = fixture.network();
            test.assertTrue(!claim.unknown() && claim.nativeCompleted() && claim.confirmed() == 1
                            && network.getCraftingManager().getTask(claim.taskId()) == null,
                    "真实熔炉加工与根产物归属尚未完成: confirmed=" + claim.confirmed()
                            + " completed=" + claim.nativeCompleted() + " unknown=" + claim.unknown()
                            + " rawIron=" + stock(network, new ItemStack(Items.RAW_IRON))
                            + " publicIron=" + stock(network, new ItemStack(Items.IRON_INGOT))
                            + " furnaceSlots=" + fixture.furnace.getItem(0) + "/"
                            + fixture.furnace.getItem(1) + "/" + fixture.furnace.getItem(2));
        }).thenExecute(() -> {
            INetwork network = fixture.network();
            Claim mixed = owned[1];
            test.assertTrue(fixture.publish(mixed, Items.IRON_INGOT) == 1 && mixed.published() == 1, "真实熔炉根只交付一次");
            test.assertTrue(stock(network, new ItemStack(Items.IRON_INGOT)) == 0
                            && stock(network, new ItemStack(Items.RAW_IRON)) == 8,
                    "根产物应归自有账户，非根中间产物批次余量应回原生网络");
            test.assertTrue(fixture.furnace.getItem(0).isEmpty() && fixture.furnace.getItem(2).isEmpty()
                            && fixture.furnace.getItem(1).is(Items.COAL) && fixture.furnace.getItem(1).getCount() == 3,
                    "真实熔炉应消费一次燃料并实际导回其唯一产物");
            test.assertTrue(network.getCraftingManager().getTasks().isEmpty(), "实际原生任务未正常结束");
            fixture.admission.close();
        }).thenSucceed();
    }

    private static int stock(INetwork network, ItemStack stack) {
        return network.getItemStorageCache().getList().getCount(stack, IComparer.COMPARE_NBT);
    }

    private static ItemStack ordinary(ItemStack ingredient) {
        var pattern = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(pattern);
        PatternItem.setExact(pattern, true);
        PatternItem.setInputSlot(pattern, 0, ingredient);
        return pattern;
    }

    private static final class Fixture {
        final GameTestHelper test;
        final FakePlayer player;
        final NativePatternGameTestAdmission admission;
        final ControllerBlockEntity controller;
        final DiskDriveBlockEntity drive;
        final CrafterBlockEntity crafter;
        final ImporterBlockEntity importer;
        final AbstractFurnaceBlockEntity furnace;

        Fixture(GameTestHelper test) {
            this.test = test;
            BlockPos controllerPos = new BlockPos(1, 1, 1);
            BlockPos drivePos = new BlockPos(0, 1, 1);
            BlockPos crafterPos = new BlockPos(3, 2, 1);
            BlockPos furnacePos = new BlockPos(3, 1, 1);
            BlockPos importerPos = new BlockPos(3, 0, 1);
            test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
            test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
            test.setBlock(new BlockPos(2, 0, 1), RSBlocks.CABLE.get());
            test.setBlock(new BlockPos(2, 1, 1), RSBlocks.CABLE.get());
            test.setBlock(new BlockPos(2, 2, 1), RSBlocks.CABLE.get());
            var crafterBlock = RSBlocks.CRAFTER.get(DyeColor.WHITE).get();
            test.setBlock(crafterPos, crafterBlock.defaultBlockState().setValue(crafterBlock.getDirection().getProperty(), Direction.DOWN));
            test.setBlock(furnacePos, Blocks.FURNACE);
            var importerBlock = RSBlocks.IMPORTER.get();
            test.setBlock(importerPos, importerBlock.defaultBlockState().setValue(importerBlock.getDirection().getProperty(), Direction.UP));
            controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
            drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
            crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
            crafter.getNode().onDirectionChanged(Direction.DOWN);
            importer = (ImporterBlockEntity) test.getBlockEntity(importerPos);
            importer.getNode().onDirectionChanged(Direction.UP);
            // 原生导入器默认为黑名单；本夹具只导回熔炉产物。
            importer.getNode().setWhitelistBlacklistMode(IWhitelistBlacklist.WHITELIST);
            importer.getNode().getItemFilters().setStackInSlot(0, new ItemStack(Items.IRON_INGOT));
            furnace = (AbstractFurnaceBlockEntity) test.getBlockEntity(furnacePos);
            furnace.setItem(1, new ItemStack(Items.COAL, 4));

            player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIOwnedStage3"));
            admission = new NativePatternGameTestAdmission(test, player);
            var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
            var stack = new ItemStack(disk);
            disk.inventoryTick(stack, test.getLevel(), player, 0, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(0, stack, false).isEmpty(),
                    "隔离原生测试物品盘未装入");
        }

        void install(int index, ItemStack pattern) {
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(index, pattern, false).isEmpty(),
                    "隔离原生测试样板未装入");
        }

        INetwork network() {
            var network = controller.getNetwork();
            test.assertTrue(network.canRun() && drive.getNode().getNetwork() == network
                    && crafter.getNode().getNetwork() == network
                    && crafter.getNode().getDirection() == Direction.DOWN
                    && importer.getNode().getNetwork() == network && importer.getNode().isActive()
                    && importer.getNode().getDirection() == Direction.UP
                    && importer.getNode().getWhitelistBlacklistMode() == IWhitelistBlacklist.WHITELIST,
                    "隔离原生测试网络或物理机器方向/导入模式不正确");
            return network;
        }

        RefinedStorageSession session(INetwork network) {
            return (RefinedStorageSession) new RefinedStorageBackend().openSession(network);
        }

        PatternLeaf leaf(RefinedStorageSession session, ItemStack target, int quantity) {
            long version = session.patternVersion(player);
            test.assertTrue(version > 0, "隔离原生测试无权限或代次");
            var preview = session.previewPattern(player, target, quantity, version);
            test.assertTrue(preview.status() == NativePatternPreview.Status.OK && preview.externalVerified()
                            && !preview.planFingerprint().isEmpty(), "正确原生方案未取得宽证书: " + preview);
            var stamp = new PatternStamp(session.reference(), player.getUUID(), PatternStamp.Mode.AUTHORIZED,
                    version, PatternConfigRevision.current());
            return new PatternLeaf(stamp, PatternTarget.of(target), quantity, preview.external(), preview.planFingerprint());
        }

        OwnerKey key(PatternLeaf leaf) {
            return new OwnerKey(player.getUUID(), UUID.randomUUID(), UUID.randomUUID(), leaf.stamp().reference(),
                    leaf.target(), leaf.amount());
        }

        int publish(Claim claim, Item expected) {
            int[] delivered = {0};
            while (claim.hasPending()) {
                test.assertTrue(claim.publishNext(stack -> {
                    test.assertTrue(stack.getItem() == expected && stack.getTag() == null, "自有根物料身份错误");
                    delivered[0] += stack.getCount();
                }), "实际托管产物未能发布");
            }
            test.assertTrue(!claim.publishNext(ignored -> { throw new AssertionError("同一实物不得重复发布"); }),
                    "已结算的任务不得再次发布");
            return delivered[0];
        }
    }
}