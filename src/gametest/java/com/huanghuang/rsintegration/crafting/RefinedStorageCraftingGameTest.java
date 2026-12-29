package com.huanghuang.rsintegration.crafting;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.graph.MaterialAccess;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.service.CraftExecutionService;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningApplicationService;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.api.util.IComparer;
import com.refinedmods.refinedstorage.apiimpl.API;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.CraftingTask;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.NodeList;
import com.refinedmods.refinedstorage.apiimpl.autocrafting.task.v6.node.ProcessingNode;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.CrafterBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.refinedmods.refinedstorage.item.PatternItem;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RefinedStorageCraftingGameTest {
    // 同步备料必须在一个 tick 内完成，单独成批以免与其他订单共享当刻的执行额度。
    @GameTest(template = "infinite_water", timeoutTicks = 240, batch = "workbench_prefix")
    public static void workbenchPrefixCompletesBeforeIndependentLedgerReservesFromDisk(GameTestHelper test) {
        var controllerPos = new BlockPos(1, 1, 1);
        var drivePos = new BlockPos(2, 1, 1);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSISyncMaterial"));
        var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "物品盘未装入");

        test.startSequence().thenIdle(60).thenWaitUntil(() ->
                test.assertTrue(RecipeIndex.isReady(test.getLevel()), "纯图目录尚未发布"))
                .thenExecute(() -> {
                    INetwork network = controller.getNetwork();
                    test.assertTrue(network.canRun() && drive.getNode().getNetwork() == network, "存储网络未上线");
                    var log = new ItemStack(Items.OAK_LOG);
                    var sticks = new ItemStack(Items.STICK);
                    test.assertTrue(network.insertItem(log.copy(), 1, Action.PERFORM).isEmpty(), "原木未入库");
                    var endpoint = CraftStorageEndpoints.fromResolvedNetwork(network);
                    var connection = new Connection(PacketFlow.SERVERBOUND);
                    var channel = new EmbeddedChannel(connection);
                    connection.setProtocol(ConnectionProtocol.PLAY);
                    var players = test.getLevel().getServer().getPlayerList();
                    players.placeNewPlayer(connection, player);
                    var position = test.absolutePos(controllerPos);
                    player.moveTo(position.getX(), position.getY(), position.getZ(), 0, 0);
                    try {
                        var missing = new ArrayList<String>();
                        var stock = MaterialSources.listAllAvailableFresh(player, endpoint);
                        var prefix = CraftPlanningApplicationService.planImmediateMaterials(
                                List.of(sticks.copyWithCount(4)), stock, test.getLevel(), missing);
                        test.assertTrue(missing.isEmpty() && prefix.nodes().size() == 2,
                                "应先冻结木板和木棍两个工作台节点");
                        test.assertTrue(CraftExecutionService.completeImmediateMaterials(player, prefix, endpoint),
                                "工作台前缀应在返回前完成并交付");
                        test.assertTrue(network.getItemStorageCache().getList().getCount(log) == 0,
                                "工作台前缀应只消耗一根原木");
                        try (var ledger = ExtractionLedger.external()) {
                            var reserved = MaterialAccess.ensureMaterialAvailable(player, null, null,
                                    Ingredient.of(Items.STICK), 4, ledger, endpoint);
                            test.assertTrue(reserved.is(Items.STICK) && reserved.getCount() == 4,
                                    "独立账本应能预留已交付的四根木棍");
                            test.assertTrue(network.getItemStorageCache().getList().getCount(sticks) == 4,
                                    "私有账本提交前不可提取已预留木棍");
                            test.assertTrue(ledger.commitToEndpoint(endpoint, player), "木棍预留应能提交");
                            test.assertTrue(network.getItemStorageCache().getList().getCount(sticks) == 0,
                                    "提交应精确提取四根木棍");
                            ledger.settleAllCommitted();
                        }
                    } finally {
                        players.remove(player);
                        channel.finishAndReleaseAll();
                    }
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 200)
    public static void nativePatternPreviewsAndCompletesThroughGridAndRequester(GameTestHelper test) {
        var controllerPos = new BlockPos(1, 1, 1);
        var drivePos = new BlockPos(2, 1, 1);
        var crafterPos = new BlockPos(3, 1, 1);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        var crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIPattern"));
        var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "物品盘未装入");

        var pattern = new ItemStack(RSItems.PATTERN.get());
        PatternItem.setToCurrentVersion(pattern);
        PatternItem.setExact(pattern, true);
        PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
        test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, pattern, false).isEmpty(), "样板未装入");

        var fluidPattern = new ItemStack(RSItems.PATTERN.get());
        var water = new FluidStack(Fluids.WATER, 100);
        PatternItem.setToCurrentVersion(fluidPattern);
        PatternItem.setProcessing(fluidPattern, true);
        PatternItem.setInputSlot(fluidPattern, 0, new ItemStack(Items.ICE));
        PatternItem.setFluidOutputSlot(fluidPattern, 0, water);
        test.assertTrue(crafter.getNode().getPatternInventory().insertItem(1, fluidPattern, false).isEmpty(),
                "流体样板未装入");

        test.runAfterDelay(60, () -> {
            INetwork network = controller.getNetwork();
            var request = new ItemStack(Items.OAK_PLANKS);
            var manager = network.getCraftingManager();
            test.assertTrue(network.canRun() && crafter.getNode().getNetwork() == network, "合成器未上线");
            test.assertTrue(network.insertItem(new ItemStack(Items.OAK_LOG, 3), 3, Action.PERFORM).isEmpty(), "材料未入库");
            var craftable = network.getItemStorageCache().getCraftablesList().getEntry(request, IComparer.COMPARE_NBT);
            test.assertTrue(craftable != null, "原生终端未发现橡木木板样板");
            var fluids = network.getFluidStorageCache().getCraftablesList();
            var craftableFluid = fluids.getEntry(water, IComparer.COMPARE_NBT);
            test.assertTrue(craftableFluid != null, "原生终端未发现流体样板");
            var preview = manager.create(request, 1);
            test.assertTrue(preview.isOk() && !preview.getPreviewElements().isEmpty(), "原生样板预览失败");

            // 数量窗口已打开，此时刷新样板列表，窗口仍持有旧编号。
            manager.invalidate();
            test.assertTrue(fluids.get(craftableFluid.getId()) != null, "刷新后流体样板编号失效");
            network.getItemGridHandler().onCraftingPreviewRequested(player, craftable.getId(), 1, true);
            test.startSequence().thenWaitUntil(() -> assertStored(test, network, request, 4))
                    .thenExecute(() -> network.getItemGridHandler().onCraftingRequested(player, craftable.getId(), 4))
                    .thenWaitUntil(() -> assertStored(test, network, request, 8))
                    .thenExecute(() -> test.assertTrue(manager.request(crafter.getNode(), request, 4) != null,
                            "原生自动请求未创建任务"))
                    .thenWaitUntil(() -> assertStored(test, network, request, 12))
                    .thenExecute(() -> {
                        crafter.getNode().getPatternInventory().extractItem(1, 1, false);
                        manager.invalidate();
                        test.assertTrue(fluids.get(craftableFluid.getId()) == null, "移除后流体样板编号仍然有效");
                    }).thenSucceed();
        });
    }

    @GameTest(template = "infinite_water", timeoutTicks = 200)
    public static void nativeFluidWritebacksBypassWaitingRsiTask(GameTestHelper test) {
        var controllerPos = new BlockPos(1, 1, 1);
        var drivePos = new BlockPos(2, 1, 1);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIFluidPattern"));
        var disk = RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "流体盘未装入");

        test.runAfterDelay(60, () -> {
            INetwork network = controller.getNetwork();
            var water = new FluidStack(Fluids.WATER, 100);
            var stack = new ItemStack(RSItems.PATTERN.get());
            PatternItem.setToCurrentVersion(stack);
            PatternItem.setProcessing(stack, true);
            PatternItem.setInputSlot(stack, 0, new ItemStack(Items.ICE));
            PatternItem.setFluidOutputSlot(stack, 0, water);
            var pattern = PatternItem.fromCache(test.getLevel(), stack);
            test.assertTrue(pattern.isValid(), "流体样板无效");
            var api = API.instance();
            var key = TaskOutputReception.resource(water);
            try (var waiting = TaskOutputReception.open()) {
                waiting.bindNetwork(network, () -> true);
                waiting.prepare(List.of(new TaskOutputReception.Demand("water", key, 500, 500))).activate();
                for (boolean root : List.of(true, false)) {
                    var nodes = new NodeList();
                    var node = new ProcessingNode(pattern, root);
                    node.addQuantity(1);
                    node.onCalculationFinished();
                    nodes.put(pattern, node);
                    var task = new CraftingTask(network, api.createCraftingRequestInfo(water, 100), 100,
                            pattern, nodes, api.createItemStackList(), api.createFluidStackList());
                    test.assertTrue(task.onTrackedInsert(water, 100) == 0, "原生任务未核销流体");
                    if (!root) {
                        task.onCancelled();
                    }
                }
                test.assertTrue(waiting.received(key) == 0, "原生流体产物或退款被 RSI 任务认领");
                test.assertTrue(network.getFluidStorageCache().getList().getCount(water) == 200, "原生流体回写未入库");
                test.assertTrue(network.insertFluid(water, 100, Action.PERFORM).isEmpty()
                        && waiting.received(key) == 100, "原生任务结束后普通流体入网未恢复分流");
            }
            test.succeed();
        });
    }

    private static void assertStored(GameTestHelper test, INetwork network, ItemStack stack, int expected) {
        test.assertTrue(network.getItemStorageCache().getList().getCount(stack) == expected, "原生合成产物未入库");
        test.assertTrue(network.getCraftingManager().getTasks().isEmpty(), "完成的原生任务未退出队列");
    }
}
