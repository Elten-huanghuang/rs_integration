package com.huanghuang.rsintegration.mods.create;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.common.CreateWorkstationLocks;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllFluids;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.fluids.drain.ItemDrainBlockEntity;
import com.simibubi.create.content.fluids.spout.SpoutBlockEntity;
import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.content.kinetics.mixer.MechanicalMixerBlockEntity;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * 机械动力 6.0.8 工作盆与流体处理族真实 GameTest：
 * 覆盖加热黄铜搅拌（30+ RPM + KINDLED 烈焰人燃烧室）、工作盆压实（与单压区分）、
 * 注液器（RS 流体盘 -> 蜂蜜瓶）与分液池（蜂蜜瓶 -> RS 流体盘 + 玻璃瓶）双向流体转换。
 */
@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CreateBasinAndFluidGameTest {

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 600)
    public static void heatedBrassMixingAndBasinCompactingEndToEnd(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateBasin",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        // 1) 动力搅拌器 + 工作盆 + 烈焰人燃烧室（通过侧面小齿轮 + 创造马达提供 128 RPM >= 30 RPM）
        BlockPos burnerPos = new BlockPos(4, 1, 4);
        BlockPos basinPos = new BlockPos(4, 2, 4);
        BlockPos mixerPos = new BlockPos(4, 4, 4);
        BlockPos cogPos = new BlockPos(5, 4, 4);
        BlockPos motorPos = new BlockPos(5, 5, 4);
        CreateGameTestHarness.placeKindledBurner(test, burnerPos);
        test.setBlock(basinPos, AllBlocks.BASIN.getDefaultState());
        test.setBlock(mixerPos, AllBlocks.MECHANICAL_MIXER.getDefaultState());
        test.setBlock(cogPos, AllBlocks.COGWHEEL.getDefaultState()
                .setValue(RotatedPillarKineticBlock.AXIS, Direction.Axis.Y));
        CreateGameTestHarness.placeMotor(test, motorPos, Direction.DOWN, 128);
        session.bind(mixerPos, CreateModIds.ID_MIXER, AllBlocks.MECHANICAL_MIXER.get());

        // 2) 工作盆压实：辊压机正下方 2 格放工作盆（无侧向出料嘴）
        BlockPos compactBasin = new BlockPos(7, 1, 4);
        BlockPos compactPress = new BlockPos(7, 3, 4);
        BlockPos compactMotor = new BlockPos(7, 3, 5);
        test.setBlock(compactBasin, AllBlocks.BASIN.getDefaultState());
        test.setBlock(compactPress, AllBlocks.MECHANICAL_PRESS.getDefaultState()
                .setValue(HorizontalKineticBlock.HORIZONTAL_FACING, Direction.SOUTH));
        CreateGameTestHarness.placeMotor(test, compactMotor, Direction.NORTH, 256);
        // 即使按主绑定前缀 create_press 绑定，动态匹配器也应正确路由工作盆压实至 create_compacting
        session.bind(compactPress, CreateModIds.ID_PRESS, AllBlocks.MECHANICAL_PRESS.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            var mixer = (MechanicalMixerBlockEntity) test.getBlockEntity(mixerPos);
            test.assertTrue(Math.abs(mixer.getSpeed()) >= 30f, "搅拌器转速必须 >= 30 RPM，实际=" + mixer.getSpeed());
            session.putItem(Items.COPPER_INGOT, 1);
            session.putItem(AllItems.ZINC_INGOT.get(), 1);
            session.putItem(Items.EGG, 1);
            session.putItem(Items.SUGAR, 1);
            session.putItem(AllItems.CINDER_FLOUR.get(), 1);

            ResourceLocation brassMix = ResourceLocation.fromNamespaceAndPath("create", "mixing/brass_ingot");
            CreateGameTestHarness.previewAndConfirm(session, brassMix, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(AllItems.BRASS_INGOT.get()) == 2
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "铜+锌加热搅拌应真实产出 2 黄铜锭"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(Items.COPPER_INGOT) == 0
                                        && session.itemCount(AllItems.ZINC_INGOT.get()) == 0, "铜与锌应各扣 1");
                                test.assertTrue(!CreateWorkstationLocks.isLocked(
                                        session.dimension, test.absolutePos(basinPos)), "工作盆锁应释放");

                                ResourceLocation blazeCakeBase = ResourceLocation.fromNamespaceAndPath("create", "compacting/blaze_cake");
                                CreateGameTestHarness.previewAndConfirm(session, blazeCakeBase, 1, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        session.itemCount(AllItems.BLAZE_CAKE_BASE.get()) == 1
                                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "工作盆压实应真实产出 1 烈焰蛋糕胚"))
                                                .thenExecute(() -> {
                                                    var basinBe = (BasinBlockEntity) test.getBlockEntity(compactBasin);
                                                    test.assertTrue(basinBe != null
                                                            && session.itemCount(Items.EGG) == 0
                                                            && session.itemCount(Items.SUGAR) == 0
                                                            && session.itemCount(AllItems.CINDER_FLOUR.get()) == 0,
                                                            "压实原料应全部精确消耗");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 600)
    public static void spoutFillingAndItemDrainEmptyingRoundTripWithRsFluidDisk(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateFluid",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        BlockPos depotPos = new BlockPos(4, 1, 4);
        BlockPos spoutPos = new BlockPos(4, 3, 4);
        BlockPos drainPos = new BlockPos(6, 1, 4);
        test.setBlock(depotPos, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(spoutPos, AllBlocks.SPOUT.getDefaultState());
        test.setBlock(drainPos, AllBlocks.ITEM_DRAIN.getDefaultState());
        session.bind(spoutPos, CreateModIds.ID_SPOUT, AllBlocks.SPOUT.get());
        session.bind(drainPos, CreateModIds.ID_DRAIN, AllBlocks.ITEM_DRAIN.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            test.assertTrue(test.getBlockEntity(spoutPos) instanceof SpoutBlockEntity
                    && test.getBlockEntity(drainPos) instanceof ItemDrainBlockEntity, "注液器与分液池实体应存在");
            FluidStack honey250 = new FluidStack(AllFluids.HONEY.get().getSource(), 250);
            session.putItem(Items.GLASS_BOTTLE, 1);
            session.putFluid(honey250);

            ResourceLocation fillHoney = ResourceLocation.fromNamespaceAndPath("create", "filling/honey_bottle");
            CreateGameTestHarness.previewAndConfirm(session, fillHoney, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(Items.HONEY_BOTTLE) == 1
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "注液器应消耗 250mB 蜂蜜与 1 玻璃瓶产出 1 蜂蜜瓶"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(Items.GLASS_BOTTLE) == 0
                                        && session.fluidAmount(AllFluids.HONEY.get().getSource()) == 0,
                                        "注液后流体盘与玻璃瓶应精确清零");

                                // 反向分液池排液：蜂蜜瓶 -> 250mB 蜂蜜回流体盘 + 1 玻璃瓶回物品盘
                                ResourceLocation emptyHoney = ResourceLocation.fromNamespaceAndPath("create", "emptying/honey_bottle");
                                CreateGameTestHarness.previewAndConfirm(session, emptyHoney, 1, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        session.fluidAmount(AllFluids.HONEY.get().getSource()) == 250
                                                                && session.itemCount(Items.GLASS_BOTTLE) == 1
                                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "分液池应同时回收 250mB 蜂蜜至流体盘与 1 玻璃瓶至物品盘"))
                                                .thenExecute(() -> {
                                                    test.assertTrue(session.itemCount(Items.HONEY_BOTTLE) == 0,
                                                            "蜂蜜瓶应消耗完毕");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }
}
