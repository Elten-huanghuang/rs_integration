package com.huanghuang.rsintegration.storage.rs;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternTaskAccessor;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.autocrafting.task.ICraftingTask;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.io.IOException;
import java.util.UUID;

/** 真 RS 盘、任务登记、外部取消与实际退款回写边界，不使用用户世界。 */
@GameTestHolder("rs_integration_pattern_stage3")
@PrefixGameTestTemplate(false)
public final class OwnedPatternCustodyGameTest {
    private record Fixture(ControllerBlockEntity controller, DiskDriveBlockEntity drive,
                           CrafterBlockEntity crafter, FakePlayer actor) {
        INetwork network() { return controller.getNetwork(); }
        void ready(GameTestHelper test) {
            test.assertTrue(network().canRun() && drive.getNode().getNetwork() == network()
                    && crafter.getNode().getNetwork() == network(), "实际原生网络未就绪");
        }
        void install(GameTestHelper test, ItemStack pattern) {
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, pattern, false).isEmpty(),
                    "实际样板未安装");
        }
    }

    private record Running(ICraftingTask task, OwnedPatternTasks.Claim claim) {}

    private static Fixture fixture(GameTestHelper test) {
        BlockPos a = new BlockPos(1, 1, 1), b = new BlockPos(2, 1, 1), c = new BlockPos(3, 1, 1);
        test.setBlock(a, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(b, RSBlocks.DISK_DRIVE.get());
        test.setBlock(c, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(a);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(b);
        var crafter = (CrafterBlockEntity) test.getBlockEntity(c);
        var actor = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIPatternCancel"));
        var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, test.getLevel(), actor, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "物品盘未装入");
        var fluid = RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get();
        var fluidStack = new ItemStack(fluid);
        fluid.inventoryTick(fluidStack, test.getLevel(), actor, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(1, fluidStack, false).isEmpty(), "流体盘未装入");
        return new Fixture(controller, drive, crafter, actor);
    }

    private static ItemStack pattern() {
        var stack = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(stack);
        PatternItem.setExact(stack, true);
        return stack;
    }

    private static Running start(GameTestHelper test, Fixture fixture, ItemStack target, int quantity) {
        return start(test, fixture, target, quantity, true);
    }

    private static Running start(GameTestHelper test, Fixture fixture, ItemStack target, int quantity,
                                 boolean cancelImmediately) {
        var network = fixture.network();
        var manager = network.getCraftingManager();
        var result = manager.create(target, quantity);
        test.assertTrue(result.isOk() && result.getTask() != null, "原生实际任务计算失败");
        var task = result.getTask();
        var key = new OwnedPatternTasks.OwnerKey(fixture.actor().getUUID(), UUID.randomUUID(), UUID.randomUUID(),
                RefinedStorageReference.fromNetwork(network), PatternTarget.of(target), quantity);
        long begin = System.nanoTime();
        var claim = OwnedPatternTasks.prepare(key, task, network);
        long intentNanos = System.nanoTime() - begin;
        test.assertTrue(claim != null, "自有归属意图未落盘");
        test.assertTrue(!persisted(test, task.getId()).getBoolean("startAttempted"), "尚未调用 start 的意图水位错误");
        long attemptStart = System.nanoTime();
        test.assertTrue(claim.markStartAttempted(), "真正起单意图未成功持久化");
        long attemptNanos = System.nanoTime() - attemptStart;
        test.assertTrue(persisted(test, task.getId()).getBoolean("startAttempted"), "起单标记必须先于取料实际保存");
        RsiCore.LOGGER.info("[RSI-PatternTest] intent_us={} attempted_us={}", intentNanos / 1_000L, attemptNanos / 1_000L);
        manager.start(task);
        var accessor = (PatternTaskAccessor) task;
        claim.startReturned(accessor.rsi$getToExtractInitial().isEmpty() && accessor.rsi$getToExtractInitialFluids().isEmpty());
        if (cancelImmediately) claim.requestCancel();
        test.assertTrue(manager.getTask(task.getId()) == null && !claim.isRegistered() && !claim.markCancelEnqueued(),
                "待登记不能提前取消或宣称失败重发");
        return new Running(task, claim);
    }

    private static CompoundTag persisted(GameTestHelper test, UUID task) {
        try {
            var file = test.getLevel().getServer().getWorldPath(LevelResource.ROOT)
                    .resolve("data").resolve("rs_integration_owned_patterns.dat").toFile();
            CompoundTag root = NbtIo.readCompressed(file).getCompound("data");
            for (Tag raw : root.getList("entries", Tag.TAG_COMPOUND)) {
                CompoundTag entry = (CompoundTag) raw;
                if (entry.hasUUID("task") && task.equals(entry.getUUID("task"))) return entry;
            }
            throw new IllegalStateException("未实际写入自有任务记录");
        } catch (IOException failure) { throw new IllegalStateException("归属数据文件读取失败", failure); }
    }

    private static void registeredCancel(GameTestHelper test, Fixture fixture, Running running) {
        var claim = running.claim();
        test.assertTrue(claim.isRegistered() && claim.cancelEnqueued(), "等待真实 active 后自主补排己有 UUID");
        test.assertTrue(!claim.markCancelEnqueued(), "补排以后不能重复取消入队");
    }

    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void missingNativeRequirementNeverDuplicatesOrLosesHeldMaterial(GameTestHelper test) {
        var fixture = fixture(test);
        var pattern = pattern();
        PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
        fixture.install(test, pattern);
        var version = ModList.get().getModContainerById("refinedstorage").orElseThrow()
                .getModInfo().getVersion().toString();
        test.assertTrue(NativePatternExtractionFence.supportedVersion(version), "实际原生版本不在已验证名单");
        boolean throwsBadRequirement = "1.12.3".equals(version);
        final Running[] running = {null};
        test.startSequence().thenIdle(80).thenWaitUntil(() -> fixture.ready(test))
                .thenExecute(() -> {
                    var network = fixture.network();
                    test.assertTrue(network.insertItem(new ItemStack(Items.OAK_LOG), 1, Action.PERFORM).isEmpty(),
                            "故障注入前原木未入库");
                    running[0] = start(test, fixture, new ItemStack(Items.OAK_PLANKS), 4, false);
                    var task = (PatternTaskAccessor) running[0].task();
                    var root = task.rsi$getNodes().all().stream().filter(node -> node.isRoot()).findFirst().orElseThrow();
                    // 故意损坏原生“需求声明”，不是从实物私盘提取。真实 1.12.3 此状态抛 Bad!，
                    // 1.12.4 返回 null；两者均不能消耗尚在私盘中的原木或给父图交付虚假木板。
                    var requirements = root.getRequirements();
                    var declared = requirements.getSingleItemRequirementSet(false);
                    test.assertTrue(declared != null && declared.size() == 1
                                    && declared.get(0).is(Items.OAK_LOG) && declared.get(0).getCount() == 1,
                            "应成功制造单槽原生需求不足");
                    try {
                        var missing = requirements.getSingleItemRequirementSet(true);
                        test.assertTrue(!throwsBadRequirement && missing == null,
                                "1.12.4 缺失需求应返回 null，1.12.3 应抛出原生异常");
                    } catch (IllegalStateException failure) {
                        test.assertTrue(throwsBadRequirement && "Bad!".equals(failure.getMessage()),
                                "并非审计确认的原生缺槽异常");
                    }
                }).thenWaitUntil(() -> test.assertTrue(running[0].claim().isRegistered(), "等待真实原生登记"))
                .thenIdle(45)
                .thenExecute(() -> {
                    Running own = running[0];
                    var claim = own.claim();
                    var network = fixture.network();
                    var items = ((PatternTaskAccessor) own.task()).rsi$getInitialHoldingItems().getStacks();
                    test.assertTrue(items.size() == 1 && items.iterator().next().is(Items.OAK_LOG)
                                    && items.iterator().next().getCount() == 1,
                            "真实原木必须仍然在独立私盘，不能转化成需求声明或虚假回件");
                    test.assertTrue(network.getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_LOG)) == 0
                                    && network.getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_PLANKS)) == 0
                                    && claim.confirmed() == 0 && claim.published() == 0 && !claim.hasPending()
                                    && !claim.nativeCompleted() && !claim.markStartAttempted(),
                            "缺槽故障不能生成、交付或重启任务");
                    test.assertTrue(claim.unknown() == throwsBadRequirement,
                            "1.12.3 的原生异常须冻结归属，1.12.4 正常等待不应冻结");
                    if (throwsBadRequirement) {
                        test.assertTrue(persisted(test, own.task().getId()).getBoolean("unknown")
                                        && !OwnedPatternTasks.beforeNativeUpdate(own.task(), network)
                                        && !OwnedPatternTasks.canCancel(claim),
                                "失去原生执行证明时须持久封存，不能重新执行或无证明退料");
                    } else {
                        claim.requestCancel();
                    }
                }).thenIdle(50)
                .thenExecute(() -> {
                    var own = running[0];
                    var network = fixture.network();
                    test.assertTrue(network.getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_PLANKS)) == 0,
                            "失败任务不得在后续 tick 突然交付");
                    if (throwsBadRequirement) {
                        test.assertTrue(own.claim().unknown()
                                        && network.getCraftingManager().getTask(own.task().getId()) == own.task()
                                        && ((PatternTaskAccessor) own.task()).rsi$getInitialHoldingItems().getStacks()
                                            .stream().mapToInt(ItemStack::getCount).sum() == 1,
                                "冻结任务真实私盘不得遗失或重复执行");
                    } else {
                        test.assertTrue(own.claim().cancelled() && !own.claim().unknown()
                                        && network.getCraftingManager().getTask(own.task().getId()) == null
                                        && network.getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_LOG)) == 1,
                                "1.12.4 可确认的普通等待必须能原样取消退款一次");
                    }
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 300)
    public static void ownItemCancellationPreservesOnlyActualRejectedRemainder(GameTestHelper test) {
        var fixture = fixture(test);
        ItemStack pattern = pattern();
        PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
        fixture.install(test, pattern);
        final Running[] running = {null};
        test.startSequence().thenIdle(80).thenWaitUntil(() -> fixture.ready(test))
                .thenExecute(() -> {
                    INetwork network = fixture.network();
                    test.assertTrue(network.insertItem(new ItemStack(Items.OAK_LOG), 3, Action.PERFORM).isEmpty(), "初始原木未入库");
                    running[0] = start(test, fixture, new ItemStack(Items.OAK_PLANKS), 12);
                    test.assertTrue(network.getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_LOG)) == 0,
                            "真实 start 未提取三根原木");
                    int fill = ItemStorageType.ONE_K.getCapacity() - 2;
                    test.assertTrue(network.insertItem(new ItemStack(Items.DIRT), fill, Action.PERFORM).isEmpty(), "盘填充失败");
                })
                .thenWaitUntil(() -> registeredCancel(test, fixture, running[0]))
                .thenWaitUntil(() -> {
                    Running own = running[0];
                    test.assertTrue(fixture.network().getCraftingManager().getTask(own.task().getId()) == null,
                            "拥有的原生任务尚未取消");
                    test.assertTrue(own.claim().cancelled() && !own.claim().unknown(), "真实取消尚未完成或不确定");
                })
                .thenExecute(() -> {
                    Running own = running[0];
                    var disk = persisted(test, own.task().getId());
                    var items = disk.getList("refundItems", Tag.TAG_COMPOUND);
                    test.assertTrue(disk.getBoolean("cancelled") && items.size() == 1
                            && items.getCompound(0).getInt("amount") == 1, "退款仅可托管实际拒收的一根原木");
                    test.assertTrue(fixture.actor().getInventory().countItem(Items.OAK_LOG) == 0
                            && fixture.network().getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_LOG)) == 2,
                            "公共网退款不可进入个人且只应真接收二根");
                    own.claim().parentSettled();
                    test.assertTrue(fixture.network().extractItem(new ItemStack(Items.DIRT), 1, Action.PERFORM).getCount() == 1,
                            "实际腾出盘空间失败");
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.network().getItemStorageCache().getList()
                        .getCount(new ItemStack(Items.OAK_LOG)) == 3, "应将实际拒收余量退回原网"))
                .thenIdle(40)
                .thenExecute(() -> {
                    test.assertTrue(fixture.network().getItemStorageCache().getList().getCount(new ItemStack(Items.OAK_LOG)) == 3
                            && fixture.actor().getInventory().countItem(Items.OAK_LOG) == 0, "不得重复退款或转个人");
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 300)
    public static void ownFluidCancellationPreservesActualRejectedFluid(GameTestHelper test) {
        var fixture = fixture(test);
        ItemStack pattern = pattern();
        PatternItem.setProcessing(pattern, true);
        PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.RAW_IRON));
        var water = new FluidStack(Fluids.WATER, 100);
        PatternItem.setFluidInputSlot(pattern, 0, water);
        PatternItem.setOutputSlot(pattern, 0, new ItemStack(Items.IRON_INGOT));
        fixture.install(test, pattern);
        final Running[] running = {null};
        test.startSequence().thenIdle(80).thenWaitUntil(() -> fixture.ready(test))
                .thenExecute(() -> {
                    INetwork network = fixture.network();
                    test.assertTrue(network.insertItem(new ItemStack(Items.RAW_IRON), 1, Action.PERFORM).isEmpty(), "原矿未入库");
                    test.assertTrue(network.insertFluid(water, 100, Action.PERFORM).isEmpty(), "流体未入库");
                    running[0] = start(test, fixture, new ItemStack(Items.IRON_INGOT), 1);
                    test.assertTrue(network.getFluidStorageCache().getList().getCount(water) == 0, "原生实际流体未提取");
                    int fill = FluidStorageType.SIXTY_FOUR_K.getCapacity() - 20;
                    test.assertTrue(network.insertFluid(new FluidStack(Fluids.LAVA, fill), fill, Action.PERFORM).isEmpty(),
                            "真实填充液盘失败");
                })
                .thenWaitUntil(() -> registeredCancel(test, fixture, running[0]))
                .thenWaitUntil(() -> test.assertTrue(running[0].claim().cancelled()
                        && !running[0].claim().unknown() && fixture.network().getCraftingManager()
                        .getTask(running[0].task().getId()) == null, "等待真流体退款"))
                .thenExecute(() -> {
                    var saved = persisted(test, running[0].task().getId());
                    var fluidEntries = saved.getList("refundFluids", Tag.TAG_COMPOUND);
                    test.assertTrue(fluidEntries.size() == 1 && fluidEntries.getCompound(0).getInt("Amount") == 80,
                            "仅托管未入库的80mB");
                    test.assertTrue(fixture.network().getFluidStorageCache().getList().getCount(water) == 20,
                            "原网实际只接收20mB");
                    running[0].claim().parentSettled();
                    test.assertTrue(fixture.network().extractFluid(new FluidStack(Fluids.LAVA, 80), 80, Action.PERFORM)
                            .getAmount() == 80, "真实腾出液盘空间失败");
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.network().getFluidStorageCache().getList().getCount(water) == 100,
                        "余80mB必须回同一原网"))
                .thenIdle(40)
                .thenExecute(() -> test.assertTrue(fixture.network().getFluidStorageCache().getList().getCount(water) == 100,
                        "流体退款不得重复"))
                .thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void mixedRefundDoesNotStarveFluidBehindFullItemDisk(GameTestHelper test) {
        var fixture = fixture(test);
        ItemStack pattern = pattern();
        PatternItem.setProcessing(pattern, true);
        PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.RAW_IRON));
        var water = new FluidStack(Fluids.WATER, 100);
        PatternItem.setFluidInputSlot(pattern, 0, water);
        PatternItem.setOutputSlot(pattern, 0, new ItemStack(Items.IRON_INGOT));
        fixture.install(test, pattern);
        final Running[] running = {null};
        test.startSequence().thenIdle(80).thenWaitUntil(() -> fixture.ready(test))
                .thenExecute(() -> {
                    INetwork network = fixture.network();
                    test.assertTrue(network.insertItem(new ItemStack(Items.RAW_IRON), 1, Action.PERFORM).isEmpty(), "原矿未入库");
                    test.assertTrue(network.insertFluid(water, 100, Action.PERFORM).isEmpty(), "流体未入库");
                    running[0] = start(test, fixture, new ItemStack(Items.IRON_INGOT), 1);
                    int items = ItemStorageType.ONE_K.getCapacity();
                    int fluids = FluidStorageType.SIXTY_FOUR_K.getCapacity();
                    test.assertTrue(network.insertItem(new ItemStack(Items.DIRT), items, Action.PERFORM).isEmpty(), "物品盘填满失败");
                    test.assertTrue(network.insertFluid(new FluidStack(Fluids.LAVA, fluids), fluids, Action.PERFORM).isEmpty(),
                            "流体盘填满失败");
                })
                .thenWaitUntil(() -> registeredCancel(test, fixture, running[0]))
                .thenWaitUntil(() -> test.assertTrue(running[0].claim().cancelled()
                        && !running[0].claim().unknown() && fixture.network().getCraftingManager()
                        .getTask(running[0].task().getId()) == null, "等待实际混合退料"))
                .thenExecute(() -> {
                    var saved = persisted(test, running[0].task().getId());
                    test.assertTrue(saved.getList("refundItems", Tag.TAG_COMPOUND).getCompound(0).getInt("amount") == 1,
                            "原矿真实拒收");
                    test.assertTrue(saved.getList("refundFluids", Tag.TAG_COMPOUND).getCompound(0).getInt("Amount") == 100,
                            "水真实拒收");
                    running[0].claim().parentSettled();
                    test.assertTrue(fixture.network().extractFluid(new FluidStack(Fluids.LAVA, 100), 100, Action.PERFORM)
                            .getAmount() == 100, "只释放流体空间");
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    var network = fixture.network();
                    test.assertTrue(network.getFluidStorageCache().getList().getCount(water) == 100,
                            "物品盘一直满时，流体仍须在有限时间内全部返还");
                    test.assertTrue(network.getItemStorageCache().getList().getCount(new ItemStack(Items.RAW_IRON)) == 0,
                            "未释放物品空间之前仍保管真实原矿");
                    test.assertTrue(network.extractItem(new ItemStack(Items.DIRT), 1, Action.PERFORM).getCount() == 1,
                            "现在释放物品空间");
                })
                .thenWaitUntil(() -> test.assertTrue(fixture.network().getItemStorageCache().getList()
                        .getCount(new ItemStack(Items.RAW_IRON)) == 1, "原矿仍须归还"))
                .thenIdle(40)
                .thenExecute(() -> {
                    var network = fixture.network();
                    test.assertTrue(network.getItemStorageCache().getList().getCount(new ItemStack(Items.RAW_IRON)) == 1
                            && network.getFluidStorageCache().getList().getCount(water) == 100, "重复返还或物料短缺");
                }).thenSucceed();
    }

}
