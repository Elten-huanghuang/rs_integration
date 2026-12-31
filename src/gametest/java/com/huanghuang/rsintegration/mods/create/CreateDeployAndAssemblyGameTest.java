package com.huanghuang.rsintegration.mods.create;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.mods.create.assembly.MechanicalCrafterTopology;
import com.huanghuang.rsintegration.mods.create.common.CreateModIds;
import com.huanghuang.rsintegration.mods.create.deploy.CreateDeployerSupport;
import com.huanghuang.rsintegration.mods.create.deploy.CreateSpecialCraftingSupport;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.equipment.toolbox.ToolboxDyeingRecipe;
import com.simibubi.create.content.kinetics.base.DirectionalAxisKineticBlock;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.base.HorizontalKineticBlock;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlock;
import com.simibubi.create.content.kinetics.crafter.MechanicalCrafterBlockEntity;
import com.simibubi.create.content.kinetics.deployer.DeployerBlockEntity;
import com.simibubi.create.foundation.recipe.ItemCopyingRecipe;
import net.createmod.catnip.math.Pointing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * 机械动力 6.0.8 机械手、砂纸打磨、动力合成器（含 5x5 粉碎轮与出口箱无关物保护）、
 * 序列装配（坚固板与列车轨道完整多机真实流水线）及特殊合成（工具箱染色 NBT / 物品复制）真实 GameTest。
 */
@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class CreateDeployAndAssemblyGameTest {

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 600)
    public static void copperCasingNeedsAnEmptyBoundDeployer(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICopperHand",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));
        var first = new BlockPos(4, 3, 3);
        var second = first.south(2);
        for (var pos : new BlockPos[]{first, second}) {
            test.setBlock(pos.below(2), AllBlocks.DEPOT.getDefaultState());
            test.setBlock(pos, AllBlocks.DEPLOYER.getDefaultState()
                    .setValue(DirectionalKineticBlock.FACING, Direction.DOWN)
                    .setValue(DirectionalAxisKineticBlock.AXIS_ALONG_FIRST_COORDINATE, true));
            CreateGameTestHarness.placeMotor(test, pos.east(), Direction.WEST, 256);
            session.bind(pos, CreateModIds.ID_DEPLOYER, AllBlocks.DEPLOYER.get());
        }
        CreateGameTestHarness.waitReadyThen(session, () -> {
            var axe = CreateDeployerSupport.itemHandler((DeployerBlockEntity) test.getBlockEntity(first));
            var wax = CreateDeployerSupport.itemHandler((DeployerBlockEntity) test.getBlockEntity(second));
            axe.set(new ItemStack(Items.IRON_AXE));
            wax.set(new ItemStack(Items.HONEYCOMB, 3));
            session.putItem(Items.STRIPPED_OAK_WOOD, 1);
            session.putItem(Items.COPPER_INGOT, 1);
            var recipe = ResourceLocation.fromNamespaceAndPath("create",
                    "item_application/copper_casing_from_wood_using_deployer");
            long id = CreateGameTestHarness.nextRequestId();
            CraftRequestCoordinator.accept(session.player, CreateGameTestHarness.request(
                    recipe, true, id, 1, session.storageRef(), null, ItemStack.EMPTY), false);
            test.startSequence().thenWaitUntil(() -> test.assertTrue(
                    CraftPlanningRuntime.publishedPlan(session.player.getUUID(), id) != null, "应收到铜机壳预览"))
                    .thenExecute(() -> {
                        var plan = CraftPlanningRuntime.publishedPlan(session.player.getUUID(), id).plan();
                        test.assertTrue(!plan.canConfirmExecution() && plan.modWarnings().contains(
                                Component.translatable("rsi.create.deploy.error.deployer_hand_occupied")),
                                "两台都占用时应明确提示主手占用并阻止下单");
                        test.assertTrue(axe.getHeld().is(Items.IRON_AXE) && wax.getHeld().getCount() == 3
                                && session.itemCount(Items.STRIPPED_OAK_WOOD) == 1
                                && session.itemCount(Items.COPPER_INGOT) == 1, "阻断不能动手持物或原料");
                        wax.set(ItemStack.EMPTY);
                        CreateGameTestHarness.previewAndConfirm(session, recipe, 1, null, ItemStack.EMPTY, null, () ->
                                test.startSequence().thenWaitUntil(() -> test.assertTrue(
                                        session.itemCount(AllBlocks.COPPER_CASING.asItem()) == 1
                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                        "清空第二台后应完成铜机壳并回存"))
                                        .thenExecute(() -> {
                                            test.assertTrue(axe.getHeld().is(Items.IRON_AXE) && wax.getHeld().isEmpty()
                                                    && session.itemCount(Items.STRIPPED_OAK_WOOD) == 0
                                                    && session.itemCount(Items.COPPER_INGOT) == 0, "仅第二台可接料");
                                            session.cleanup();
                                        }).thenSucceed());
                    });
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 600)
    public static void deployerCogwheelAndSandpaperPolishingEndToEnd(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateDeploy",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        BlockPos depotPos = new BlockPos(4, 1, 4);
        BlockPos deployerPos = new BlockPos(4, 3, 4);
        BlockPos motorPos = new BlockPos(5, 3, 4);
        test.setBlock(depotPos, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(deployerPos, AllBlocks.DEPLOYER.getDefaultState()
                .setValue(DirectionalKineticBlock.FACING, Direction.DOWN)
                .setValue(DirectionalAxisKineticBlock.AXIS_ALONG_FIRST_COORDINATE, true));
        CreateGameTestHarness.placeMotor(test, motorPos, Direction.WEST, 256);
        session.bind(deployerPos, CreateModIds.ID_DEPLOYER, AllBlocks.DEPLOYER.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            var deployer = (DeployerBlockEntity) test.getBlockEntity(deployerPos);
            test.assertTrue(Math.abs(deployer.getSpeed()) >= 64f, "机械手必须获得真实旋转动力");
            session.putItem(AllBlocks.SHAFT.asItem(), 1);
            session.putItem(Items.OAK_PLANKS, 1);
            session.putItem(AllItems.ROSE_QUARTZ.get(), 1);
            session.putItem(AllItems.SAND_PAPER.get(), 1);

            ResourceLocation deployCog = ResourceLocation.fromNamespaceAndPath("create", "deploying/cogwheel");
            CreateGameTestHarness.previewAndConfirm(session, deployCog, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(AllBlocks.COGWHEEL.asItem()) == 1
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "机械手应真实装配 1 齿轮并回存 RS"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(AllBlocks.SHAFT.asItem()) == 0
                                        && session.itemCount(Items.OAK_PLANKS) == 0, "传动杆与木板应精确消耗");
                                // 真实砂纸打磨：玫瑰石英 -> 磨制玫瑰石英 + 砂纸损耗 1 点耐久后归还
                                ResourceLocation polish = ResourceLocation.fromNamespaceAndPath("create", "sandpaper_polishing/rose_quartz");
                                CreateGameTestHarness.previewAndConfirm(session, polish, 1, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        session.itemCount(AllItems.POLISHED_ROSE_QUARTZ.get()) == 1
                                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "砂纸打磨应产出 1 磨制玫瑰石英"))
                                                .thenExecute(() -> {
                                                    ItemStack wornSandpaper = new ItemStack(AllItems.SAND_PAPER.get());
                                                    wornSandpaper.setDamageValue(1);
                                                    test.assertTrue(session.itemCount(AllItems.ROSE_QUARTZ.get()) == 0
                                                            && session.itemCountExact(wornSandpaper) == 1,
                                                            "砂纸应精确磨损 1 点耐久并归还 RS");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 700)
    public static void mechanicalCrafter5x5CrushingWheelAndExternalChestProtection(GameTestHelper test) {
        runCrushingWheelCraft(test, true);
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 700)
    public static void mechanicalCrafter5x5OpenAirReturnsBothWheels(GameTestHelper test) {
        runCrushingWheelCraft(test, false);
    }

    private static void runCrushingWheelCraft(GameTestHelper test, boolean useChest) {
        var session = CreateGameTestHarness.createSession(test, useChest ? "RSICreateCrafter" : "RSICrafterAir",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        // 搭建 5x5 粉碎轮专用 21 格动力合成器阵列（面向 NORTH：+col=WEST, +row=DOWN，所有格汇入底行中心 (4,1,5) 指向 DOWN 至 (4,0,5) 出口空箱）
        // 模板 Y=1..5 放 5 行合成器，出口箱放 (4,1,4) 前置或将阵列抬高至 Y=2..6、出口箱放 (4,1,5)。
        String[] pattern = {
                " AAA ",
                "AAPAA",
                "APSPA",
                "AAPAA",
                " AAA "
        };
        Direction facing = Direction.NORTH;
        // col = 0..4 对应 x = 6,5,4,3,2 (+col = facing.getCounterClockWise() = WEST)
        // row = 0..4 对应 y = 6,5,4,3,2 (+row = DOWN)
        // 终端在 row=4, col=2 => (4, 2, 5)，指向 DOWN 吐入 (4, 1, 5) 空箱
        BlockPos outputChestPos = new BlockPos(4, 1, 5);
        test.setBlock(outputChestPos, useChest ? Blocks.CHEST.defaultBlockState() : Blocks.AIR.defaultBlockState());
        BlockPos terminalPos = new BlockPos(4, 2, 5);

        for (int row = 0; row < 5; row++) {
            for (int col = 0; col < 5; col++) {
                if (pattern[row].charAt(col) == ' ') continue;
                int x = 6 - col;
                int y = 6 - row;
                BlockPos cell = new BlockPos(x, y, 5);
                Direction targetDir;
                if (row == 4 && col == 2) {
                    targetDir = Direction.DOWN;
                } else if (col == 2) {
                    targetDir = Direction.DOWN;
                } else if (col < 2) {
                    // facing=NORTH 时，col=0(x=6) -> col=2(x=4) 需要向 WEST 传递
                    targetDir = Direction.WEST;
                } else {
                    // facing=NORTH 时，col=4(x=2) -> col=2(x=4) 需要向 EAST 传递
                    targetDir = Direction.EAST;
                }
                // Create pointingFromFacing 第 1 参数为被点击的面（即输出方向的反面 targetDir.getOpposite()）
                Pointing pointing = MechanicalCrafterBlock.pointingFromFacing(targetDir.getOpposite(), facing);
                test.setBlock(cell, AllBlocks.MECHANICAL_CRAFTER.getDefaultState()
                        .setValue(HorizontalKineticBlock.HORIZONTAL_FACING, facing)
                        .setValue(MechanicalCrafterBlock.POINTING, pointing));
            }
        }
        // MechanicalCrafter 自身为 Z 轴小齿轮（不带轴），放在 5x5 空角 (6,2,5)（row=4,col=0 为空），
        // 既不覆盖任何合成格，又与侧邻 (5,2,5) 和 (6,3,5) 同轴 Z 小齿轮棋盘格奇偶一致啮合驱动整阵！
        BlockPos cogPos = new BlockPos(6, 2, 5);
        test.setBlock(cogPos, AllBlocks.COGWHEEL.getDefaultState()
                .setValue(RotatedPillarKineticBlock.AXIS, Direction.Axis.Z));
        CreateGameTestHarness.placeMotor(test, new BlockPos(6, 2, 6), Direction.NORTH, 256);

        session.bind(terminalPos, CreateModIds.ID_MECHANICAL_CRAFTER, AllBlocks.MECHANICAL_CRAFTER.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            session.putItem(AllItems.ANDESITE_ALLOY.get(), 16);
            session.putItem(Items.OAK_PLANKS, 4);
            session.putItem(Items.STONE, 1);

            ResourceLocation crushingWheelRecipe = ResourceLocation.fromNamespaceAndPath("create", "mechanical_crafting/crushing_wheel");
            CreateGameTestHarness.previewAndConfirm(session, crushingWheelRecipe, 1, null, ItemStack.EMPTY, null, () -> {
                var sequence = test.startSequence();
                if (useChest) {
                    var terminal = (MechanicalCrafterBlockEntity) test.getBlockEntity(terminalPos);
                    var chest = (ChestBlockEntity) test.getBlockEntity(outputChestPos);
                    // 确认订单后仍可能排队，须等阵列实际启动，再验证外来物品保护。
                    sequence.thenWaitUntil(() -> test.assertTrue(
                                    MechanicalCrafterTopology.PHASE_CRAFTING.equals(MechanicalCrafterTopology.readPhase(terminal)),
                                    "动力合成器应进入合成阶段"))
                            .thenExecute(() -> chest.setItem(10, new ItemStack(Items.DIAMOND, 64)));
                }
                sequence.thenWaitUntil(() -> test.assertTrue(
                                session.itemCount(AllBlocks.CRUSHING_WHEEL.asItem()) == 2
                                        && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                "5x5 动力合成器应真实合成并交付 2 粉碎轮"))
                        .thenExecute(() -> {
                            if (useChest) {
                                var chest = (ChestBlockEntity) test.getBlockEntity(outputChestPos);
                                test.assertTrue(session.itemCount(Items.DIAMOND) == 0,
                                        "绝不得从出口箱误取外部放入的钻石进入 RS");
                                test.assertTrue(chest.getItem(10).is(Items.DIAMOND) && chest.getItem(10).getCount() == 64,
                                        "出口箱内 64 颗无关钻石必须完好保留");
                            }
                            test.assertTrue(session.itemCount(AllItems.ANDESITE_ALLOY.get()) == 0
                                    && session.itemCount(Items.OAK_PLANKS) == 0
                                    && session.itemCount(Items.STONE) == 0, "21 格原料应全部精确消耗");
                            session.cleanup();
                        })
                        .thenSucceed();
            });
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 900)
    public static void sequencedAssemblySturdySheetAndTrackMultiMachinePipeline(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreateSeq",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        // 搭建真实 3 机序列装配流水线：注液器+置物台、辊压机+置物台、机械手+置物台
        // 1) Spout + Depot
        BlockPos spoutDepot = new BlockPos(3, 1, 4);
        BlockPos spoutPos = new BlockPos(3, 3, 4);
        test.setBlock(spoutDepot, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(spoutPos, AllBlocks.SPOUT.getDefaultState());
        session.bind(spoutPos, CreateModIds.ID_SPOUT, AllBlocks.SPOUT.get());

        // 2) Press + Depot + Motor
        BlockPos pressDepot = new BlockPos(5, 1, 4);
        BlockPos pressPos = new BlockPos(5, 3, 4);
        test.setBlock(pressDepot, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(pressPos, AllBlocks.MECHANICAL_PRESS.getDefaultState()
                .setValue(HorizontalKineticBlock.HORIZONTAL_FACING, Direction.SOUTH));
        CreateGameTestHarness.placeMotor(test, new BlockPos(5, 3, 5), Direction.NORTH, 256);
        session.bind(pressPos, CreateModIds.ID_PRESS, AllBlocks.MECHANICAL_PRESS.get());

        // 3) Deployer + Depot + Motor
        BlockPos depDepot = new BlockPos(7, 1, 4);
        BlockPos depPos = new BlockPos(7, 3, 4);
        test.setBlock(depDepot, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(depPos, AllBlocks.DEPLOYER.getDefaultState()
                .setValue(DirectionalKineticBlock.FACING, Direction.DOWN)
                .setValue(DirectionalAxisKineticBlock.AXIS_ALONG_FIRST_COORDINATE, false));
        CreateGameTestHarness.placeMotor(test, new BlockPos(7, 3, 5), Direction.NORTH, 256);
        session.bind(depPos, CreateModIds.ID_DEPLOYER, AllBlocks.DEPLOYER.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            // 坚固板材料：1 黑曜石粉 + 500mB 岩浆
            session.putItem(AllItems.POWDERED_OBSIDIAN.get(), 1);
            session.putFluid(new FluidStack(Fluids.LAVA, 500));
            // 列车轨道材料：1 石台阶 + 2 铁粒
            session.putItem(Items.STONE_SLAB, 1);
            session.putItem(Items.IRON_NUGGET, 2);

            ResourceLocation sturdySheet = ResourceLocation.fromNamespaceAndPath("create", "sequenced_assembly/sturdy_sheet");
            CreateGameTestHarness.previewAndConfirm(session, sturdySheet, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    session.itemCount(AllItems.STURDY_SHEET.get()) == 1
                                            && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                    "坚固板序列装配（注液500mB岩浆 + 2次压制）应真实完成交付"))
                            .thenExecute(() -> {
                                test.assertTrue(session.itemCount(AllItems.POWDERED_OBSIDIAN.get()) == 0
                                        && session.fluidAmount(Fluids.LAVA) == 0,
                                        "坚固板材料与 500mB 岩浆应精确清零");

                                ResourceLocation track = ResourceLocation.fromNamespaceAndPath("create", "sequenced_assembly/track");
                                CreateGameTestHarness.previewAndConfirm(session, track, 1, null, ItemStack.EMPTY, null, () ->
                                        test.startSequence()
                                                .thenWaitUntil(() -> test.assertTrue(
                                                        session.itemCount(AllBlocks.TRACK.asItem()) == 1
                                                                && !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID()),
                                                        "列车轨道序列装配（2次机械手 + 1次压制）应真实完成交付"))
                                                .thenExecute(() -> {
                                                    test.assertTrue(session.itemCount(Items.STONE_SLAB) == 0
                                                            && session.itemCount(Items.IRON_NUGGET) == 0,
                                                            "轨道材料应精确消耗");
                                                    session.cleanup();
                                                })
                                                .thenSucceed());
                            }));
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 1200)
    public static void precisionMechanism5Loop15StepRealSequencedAssembly(GameTestHelper test) {
        var session = CreateGameTestHarness.createSession(test, "RSICreatePrec",
                new BlockPos(1, 1, 1), new BlockPos(2, 1, 1));

        // 精密构件（5 轮 × 3 机械手 = 15 步，80% 主产物 + 8 种废料加权择一池，终步由 Create 真实掷骰）
        BlockPos depDepot = new BlockPos(4, 1, 4);
        BlockPos depPos = new BlockPos(4, 3, 4);
        test.setBlock(depDepot, AllBlocks.DEPOT.getDefaultState());
        test.setBlock(depPos, AllBlocks.DEPLOYER.getDefaultState()
                .setValue(DirectionalKineticBlock.FACING, Direction.DOWN)
                .setValue(DirectionalAxisKineticBlock.AXIS_ALONG_FIRST_COORDINATE, false));
        CreateGameTestHarness.placeMotor(test, new BlockPos(4, 3, 5), Direction.NORTH, 256);
        session.bind(depPos, CreateModIds.ID_DEPLOYER, AllBlocks.DEPLOYER.get());

        CreateGameTestHarness.waitReadyThen(session, () -> {
            // 1 金板 + 5 小齿轮 + 5 大齿轮 + 5 铁粒
            session.putItem(AllItems.GOLDEN_SHEET.get(), 1);
            session.putItem(AllBlocks.COGWHEEL.asItem(), 5);
            session.putItem(AllBlocks.LARGE_COGWHEEL.asItem(), 5);
            session.putItem(Items.IRON_NUGGET, 5);

            ResourceLocation precRecipe = ResourceLocation.fromNamespaceAndPath("create", "sequenced_assembly/precision_mechanism");
            CreateGameTestHarness.previewAndConfirm(session, precRecipe, 1, null, ItemStack.EMPTY, null, () ->
                    test.startSequence()
                            .thenWaitUntil(() -> test.assertTrue(
                                    !AsyncCraftManager.getInstance().hasActiveChainFor(session.player.getUUID())
                                            && session.itemCount(AllBlocks.LARGE_COGWHEEL.asItem()) == 0
                                            && session.itemCount(Items.IRON_NUGGET) == 0,
                                    "精密构件 5 轮 15 步应消耗全部非废料原料并完成任务"))
                            .thenExecute(() -> {
                                // 注意：8 种废料池包含 golden_sheet(8/150) 与 cogwheel(5/150)，终步真实掷骰命中这 2 种废料时
                                // 对应废料会合法入库；因此对所有 9 种合法结果求和严格校验 == 1（绝不吞物或双重产出），
                                // 且绝不残留半成品 incomplete_precision_mechanism。
                                int totalOutcome = session.itemCount(AllItems.PRECISION_MECHANISM.get())
                                        + session.itemCount(AllItems.GOLDEN_SHEET.get())
                                        + session.itemCount(AllItems.ANDESITE_ALLOY.get())
                                        + session.itemCount(AllBlocks.COGWHEEL.asItem())
                                        + session.itemCount(Items.GOLD_NUGGET)
                                        + session.itemCount(AllBlocks.SHAFT.asItem())
                                        + session.itemCount(AllItems.CRUSHED_GOLD.get())
                                        + session.itemCount(Items.IRON_INGOT)
                                        + session.itemCount(Items.CLOCK);
                                test.assertTrue(totalOutcome == 1,
                                        "精密构件 15 步终步必须精确交付 1 件合法真实结果（精密构件或 8 种废料之一），实际=" + totalOutcome);
                                test.assertTrue(session.itemCount(AllItems.INCOMPLETE_PRECISION_MECHANISM.get()) == 0,
                                        "终步完成后不得残留半成品 incomplete_precision_mechanism");
                                session.cleanup();
                            })
                            .thenSucceed());
        });
    }

    @GameTest(template = "create_arena", batch = "create", timeoutTicks = 200)
    public static void toolboxDyeingPreservesNbtAndItemCopyingMatchesCreate608(GameTestHelper test) {
        var level = test.getLevel();
        // 1) 工具箱染色（真实 Create 6.0.8 ToolboxDyeingRecipe）
        var dyeRecipe = (ToolboxDyeingRecipe) level.getRecipeManager()
                .byKey(ResourceLocation.fromNamespaceAndPath("create", "crafting/curiosities/toolbox_dyeing"))
                .orElseThrow();
        ItemStack sourceToolbox = new ItemStack(AllBlocks.TOOLBOXES.get(DyeColor.BROWN).get());
        sourceToolbox.getOrCreateTag().putString("UniqueId", "rsi-gametest-toolbox-nbt");
        var dyeResult = CreateSpecialCraftingSupport.verifyAndAssembleToolboxDyeing(
                dyeRecipe, new ItemStack[]{sourceToolbox, new ItemStack(Items.BLUE_DYE)}, level);
        test.assertTrue(dyeResult.matched()
                && dyeResult.output().is(AllBlocks.TOOLBOXES.get(DyeColor.BLUE).asItem())
                && "rsi-gametest-toolbox-nbt".equals(dyeResult.output().getOrCreateTag().getString("UniqueId")),
                "工具箱染色必须通过真实 Create 配方并保留源 NBT");

        // 2) 物品复制（真实 Create 6.0.8 ItemCopyingRecipe，含 6.0 新增 PackageFilterItem）
        var copyRecipe = (ItemCopyingRecipe) level.getRecipeManager()
                .byKey(ResourceLocation.fromNamespaceAndPath("create", "crafting/curiosities/item_copying"))
                .orElseThrow();
        ItemStack srcFilter = new ItemStack(AllItems.PACKAGE_FILTER.get());
        srcFilter.getOrCreateTag().putString("Address", "factory-line-1");
        srcFilter.enchant(Enchantments.UNBREAKING, 1);
        ItemStack blankFilter = new ItemStack(AllItems.PACKAGE_FILTER.get());
        var copyResult = CreateSpecialCraftingSupport.verifyAndAssembleItemCopying(
                copyRecipe, new ItemStack[]{srcFilter, blankFilter}, level);
        test.assertTrue(copyResult.matched()
                && copyResult.output().getCount() == 2
                && "factory-line-1".equals(copyResult.output().getOrCreateTag().getString("Address"))
                && !copyResult.output().isEnchanted()
                && copyResult.remainders().isEmpty(),
                "物品复制必须支持 PackageFilter、剥离附魔、产出 N+1 且剩余物为空");
        test.succeed();
    }
}
