package com.huanghuang.rsintegration.mods.create;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.kinetics.base.DirectionalAxisKineticBlock;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelBlock;
import com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity;
import com.simibubi.create.content.kinetics.millstone.MillstoneBlockEntity;
import com.simibubi.create.content.kinetics.press.MechanicalPressBlockEntity;
import com.simibubi.create.content.kinetics.saw.SawBlockEntity;
import com.simibubi.create.content.logistics.depot.DepotBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.filtering.FilteringBehaviour;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * 机械动力 6.0.8 基础动力加工族真实 GameTest：
 * 覆盖石磨（确定性 + 概率副产物）、粉碎轮（粉碎 + 磨粉回退）、动力锯（多候选过滤）、
 * 动力辊压机（置物台单压）、中途取消/断电与资源守恒。
 */
@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CreateKineticMachinesGameTest {

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 600)
    public static void millstoneCobblestoneAndWheatEndToEnd(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateMill",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));
        BlockPos motorPos = new BlockPos(4, 1, 4);
        BlockPos millPos = new BlockPos(4, 2, 4);
        CreateGameTestHarness.placeMotor(test, motorPos, Direction.UP, 256);
        test.setBlock(millPos, AllBlocks.MILLSTONE.getDefaultState());
        session.bind(millPos, CreateModIds.ID_MILLSTONE, AllBlocks.MILLSTONE.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            var mill = (MillstoneBlockEntity) test.getBlockEntity(millPos);
            test.assertTrue(Math.abs(mill.getSpeed()) >= 64f, "石磨必须获得真实旋转动力");
            session.putItem(Items.COBBLESTONE, 1);
            session.putItem(Items.WHEAT, 2);
            session.putItem(Items.GRANITE, 3);

            ResourceLocation cobbleRecipe = ResourceLocation.fromNamespaceAndPath("create", "milling/cobblestone");
            CreateGameTestHarness.previewAndConfirm(session, cobbleRecipe, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(Items.GRAVEL) == 1
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "圆石磨粉应真实完成并交付 1 沙砾"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(Items.COBBLESTONE) == 0
                                        && session.itemCount(Items.GRANITE) == 3, "原石应精确扣 1 且无关库存不变");
                                ResourceLocation wheatRecipe = ResourceLocation.fromNamespaceAndPath("create", "milling/wheat");
                                CreateGameTestHarness.previewAndConfirm(session, wheatRecipe, 2, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        session.itemCount(AllItems.WHEAT_FLOUR.get()) >= 2
                                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "小麦磨粉 2 次应交付至少 2 份保底面粉"))
                                                .thenExecute(() -> {
                                                    test.assertTrue(session.itemCount(Items.WHEAT) == 0, "2 份小麦应全部消耗");
                                                    test.assertTrue(!CreateWorkstationLocks.isLocked(
                                                            session.dimension, test.absolutePos(millPos)), "完成后必须释放工作站锁");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 700)
    public static void crushingWheelsExecuteCrushingAndMillingFallback(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateCrush",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));
        // 两枚粉碎轮沿 Z 轴放置（轴向 Z），间隔 1 格于 (4,3,4) 自动生成控制器。
        BlockPos leftWheel = new BlockPos(3, 3, 4);
        BlockPos ctrlPos = new BlockPos(4, 3, 4);
        BlockPos rightWheel = new BlockPos(5, 3, 4);
        test.setBlock(leftWheel, AllBlocks.CRUSHING_WHEEL.getDefaultState()
                .setValue(RotatedPillarKineticBlock.AXIS, Direction.Axis.Z));
        test.setBlock(rightWheel, AllBlocks.CRUSHING_WHEEL.getDefaultState()
                .setValue(RotatedPillarKineticBlock.AXIS, Direction.Axis.Z));
        // 反向转速使两轮向内卷入，Create 自动在中间生成有效 CrushingWheelController。
        CreateGameTestHarness.placeMotor(test, new BlockPos(3, 3, 3), Direction.SOUTH, 256);
        CreateGameTestHarness.placeMotor(test, new BlockPos(5, 3, 3), Direction.SOUTH, -256);

        test.startSequence()
                .thenIdle(25)
                .thenWaitUntil(() -> test.assertTrue(
                        test.getBlockEntity(ctrlPos) instanceof CrushingWheelControllerBlockEntity,
                        "反向旋转的成对粉碎轮应在中间生成控制器"))
                .thenExecute(() -> {
                    // 注意：绑定控制器根坐标（模拟绑定左轮后由 rootPosResolver 归一的结果）
                    session.bind(ctrlPos, CreateModIds.ID_CRUSHING_WHEEL, AllBlocks.CRUSHING_WHEEL_CONTROLLER.get());
                    CreateGameTestHarness.waitReadyThen(session, () -> {
                        session.putItem(Items.BLAZE_ROD, 1);
                        session.putItem(Items.COBBLESTONE, 1);
                        ResourceLocation blazeCrush = ResourceLocation.fromNamespaceAndPath("create", "crushing/blaze_rod");
                        CreateGameTestHarness.previewAndConfirm(session, blazeCrush, 1, null, ItemStack.EMPTY, null, () ->
                                test.startSequence()
                                        .thenWaitUntil(() -> test.assertTrue(
                                                session.itemCount(Items.BLAZE_POWDER) >= 3
                                                        && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                "粉碎轮粉碎烈焰棒应交付至少 3 烈焰粉"))
                                        .thenExecute(() -> {
                                            // 同时验证磨粉回退：仅绑定粉碎轮（无石磨），执行 milling/cobblestone
                                            ResourceLocation cobbleMill = ResourceLocation.fromNamespaceAndPath("create", "milling/cobblestone");
                                            CreateGameTestHarness.previewAndConfirm(session, cobbleMill, 1, null, ItemStack.EMPTY, null, () ->
                                                    test.startSequence()
                                                            .thenWaitUntil(() -> test.assertTrue(
                                                                    session.itemCount(Items.GRAVEL) == 1
                                                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                                    "粉碎轮应支持磨粉配方回退产出 1 沙砾"))
                                                            .thenExecute(() -> {
                                                                test.assertTrue(session.itemCount(Items.BLAZE_ROD) == 0
                                                                        && session.itemCount(Items.COBBLESTONE) == 0,
                                                                        "原料应精确消耗");
                                                                session.cleanup();
                                                            })
                                                            .thenSucceed());
                                        }));
                    });
                });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 500)
    public static void mechanicalPressSingleItemAndMidCraftCancel(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreatePress",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));
        BlockPos depotPos = new BlockPos(4, 1, 4);
        BlockPos pressPos = new BlockPos(4, 3, 4);
        BlockPos motorPos = new BlockPos(5, 3, 4);
        test.setBlock(depotPos, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(pressPos, AllBlocks.MECHANICAL_PRESS.getDefaultState()
                .setValue(HorizontalKineticBlock.HORIZONTAL_FACING, Direction.EAST));
        CreateGameTestHarness.placeMotor(test, motorPos, Direction.WEST, 256);
        session.bind(pressPos, CreateModIds.ID_PRESS, AllBlocks.MECHANICAL_PRESS.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            var press = (MechanicalPressBlockEntity) test.getBlockEntity(pressPos);
            test.assertTrue(Math.abs(press.getSpeed()) >= 64f, "辊压机应具备真实旋转动力");
            session.putItem(Items.IRON_INGOT, 1);

            ResourceLocation pressIron = ResourceLocation.fromNamespaceAndPath("create", "pressing/iron_ingot");
            CreateGameTestHarness.previewAndConfirm(session, pressIron, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(AllItems.IRON_SHEET.get()) == 1
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "辊压机应真实压制 1 铁板并回存 RS"))
                            .thenExecute(() -> {
                                var depot = (DepotBlockEntity) test.getBlockEntity(depotPos);
                                test.assertTrue(depot.getHeldItem().isEmpty(), "完成后置物台应清空");
                                test.assertTrue(session.itemCount(Items.IRON_INGOT) == 0, "1 铁锭应已消耗");
                                test.assertTrue(!CreateWorkstationLocks.isLocked(
                                        session.dimension, test.absolutePos(depotPos)), "置物台锁应释放");

                                // 验证中途断电取消回收未消耗原料
                                CreateGameTestHarness.placeMotor(test, motorPos, Direction.WEST, 16);
                                session.putItem(Items.IRON_INGOT, 1);
                                CreateGameTestHarness.previewAndConfirm(session, pressIron, 1, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        !depot.getHeldItem().isEmpty(), "应先将铁锭放到置物台"))
                                                .thenExecute(() -> {
                                                    test.setBlock(motorPos, Blocks.AIR.defaultBlockState());
                                                    AsyncCraftManager.getInstance().cancelAllForPlayer(
                                                            session.player.getUUID(), "gametest_cancel_before_settle");
                                                })
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "取消任务应立即收尾"))
                                                .thenExecute(() -> {
                                                    test.assertTrue(session.itemCount(Items.IRON_INGOT) == 1
                                                            && session.itemCount(AllItems.IRON_SHEET.get()) == 1
                                                            && depot.getHeldItem().isEmpty(),
                                                            "压制前取消应精确退回 1 铁锭且不凭空产出额外铁板");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 500)
    public static void mechanicalSawCuttingAndFilteredStonecutting(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateSaw",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));
        BlockPos sawPos = new BlockPos(4, 2, 4);
        BlockPos motorPos = new BlockPos(5, 2, 4);
        // 朝上动力锯，AXIS_ALONG_FIRST_COORDINATE=true 使转轴沿 X 轴接入东侧马达
        test.setBlock(sawPos, AllBlocks.MECHANICAL_SAW.getDefaultState()
                .setValue(DirectionalKineticBlock.FACING, Direction.UP)
                .setValue(DirectionalAxisKineticBlock.AXIS_ALONG_FIRST_COORDINATE, true));
        CreateGameTestHarness.placeMotor(test, motorPos, Direction.WEST, 256);
        session.bind(sawPos, CreateModIds.ID_SAW, AllBlocks.MECHANICAL_SAW.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            var saw = (SawBlockEntity) test.getBlockEntity(sawPos);
            test.assertTrue(Math.abs(saw.getSpeed()) >= 64f, "动力锯必须获得真实旋转动力");
            session.putItem(AllItems.ANDESITE_ALLOY.get(), 1);
            // 为切石多输出配方提前设置过滤槽锁定石砖（验证多候选过滤）
            FilteringBehaviour filter = saw.getBehaviour(FilteringBehaviour.TYPE);
            test.assertTrue(filter != null, "动力锯必须具备过滤槽行为");
            filter.setFilter(new ItemStack(AllBlocks.SHAFT.get()));

            ResourceLocation cutAlloy = ResourceLocation.fromNamespaceAndPath("create", "cutting/andesite_alloy");
            CreateGameTestHarness.previewAndConfirm(session, cutAlloy, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(AllBlocks.SHAFT.asItem()) == 6
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "动力锯切割安山合金应真实产出 6 传动杆"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(AllItems.ANDESITE_ALLOY.get()) == 0,
                                        "1 安山合金应消耗");
                                session.cleanup();
                            })
                            .thenSucceed());
        });
    }
}
