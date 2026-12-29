package com.huanghuang.rsintegration.crafting.batch;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePagePacket;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundCustomPayloadPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class RecursiveFurnaceOrderGameTest {
    private static final ResourceLocation RECIPE = ResourceLocation.fromNamespaceAndPath("minecraft", "smooth_stone");
    private static final long PREVIEW_ID = 1;
    private static final ResourceLocation RESPONSE_CHANNEL = ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "main");

    @GameTest(template = "infinite_water", timeoutTicks = 720)
    public static void ordinaryPreviewConfirmsAndDeliversRecursiveFurnaceOrder(GameTestHelper test) {
        setup(test, true);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 360, batch = "missing_furnace_preview")
    public static void ordinaryPreviewReportsMissingRawMaterialWithoutGrantingExecution(GameTestHelper test) {
        setup(test, false);
    }

    private static void setup(GameTestHelper test, boolean supplied) {
        var furnacePos = new BlockPos(1, 1, 1);
        var controllerPos = new BlockPos(2, 1, 1);
        var drivePos = new BlockPos(3, 1, 1);
        test.setBlock(furnacePos, Blocks.FURNACE);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(furnacePos);
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
        furnace.setItem(1, new ItemStack(Items.COAL));

        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), supplied ? "RSIRealOrder" : "RSIMissingOrder"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        var players = test.getLevel().getServer().getPlayerList();
        players.placeNewPlayer(connection, player);
        var machine = test.absolutePos(furnacePos);
        player.moveTo(machine.getX(), machine.getY(), machine.getZ(), 0, 0);
        var dimension = test.getLevel().dimension().location();
        var controllerLocation = test.absolutePos(controllerPos);
        var terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
        var tag = terminal.getOrCreateTag();
        tag.putString("Dimension", dimension.toString());
        tag.putInt("NodeX", controllerLocation.getX());
        tag.putInt("NodeY", controllerLocation.getY());
        tag.putInt("NodeZ", controllerLocation.getZ());
        player.getInventory().setItem(0, terminal);
        test.assertTrue(BindingStorage.addBinding(player.server, terminal, dimension, machine,
                "vanilla_furnace||block.minecraft.furnace", "minecraft:furnace",
                new ItemStack(Blocks.FURNACE), player.getUUID()), "应登记真实熔炉绑定");

        var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
        var diskStack = new ItemStack(disk);
        disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(), "应装入实际物品盘");

        test.startSequence().thenIdle(80).thenWaitUntil(() -> test.assertTrue(
                RecipeIndex.isReady(test.getLevel()) && controller.getNetwork().canRun()
                        && drive.getNode().getNetwork() == controller.getNetwork(),
                "配方目录和存储网络应就绪"))
                .thenExecute(() -> {
                    Runnable cleanup = () -> {
                        BindingStorage.removeBinding(player.server, terminal, dimension, machine);
                        players.remove(player);
                        channel.finishAndReleaseAll();
                    };
                    if (supplied) runOrder(test, controller.getNetwork(), furnace, player, cleanup);
                    else runMissingPreview(test, controller.getNetwork(), furnace, player, channel, cleanup);
                });
    }

    private static void runMissingPreview(GameTestHelper test, INetwork network, FurnaceBlockEntity furnace,
                                          FakePlayer player, EmbeddedChannel channel, Runnable cleanup) {
        test.assertTrue(network.insertItem(new ItemStack(Items.GRANITE, 3), 3, Action.PERFORM).isEmpty(),
                "应预置真实无关库存，唯一必需圆石无供给");
        var storage = CraftStorageEndpoints.fromResolvedNetwork(network).session().reference();
        var received = new AtomicReference<PlanResponse>();
        CraftRequestCoordinator.accept(player, request(true, storage), false);
        test.startSequence().thenWaitUntil(() -> {
            // 缺料方案可能不进入执行缓存，必须检查玩家实际收到的 Forge 响应包。
            for (Object outbound; (outbound = channel.readOutbound()) != null;) {
                try {
                    if (!(outbound instanceof ClientboundCustomPayloadPacket custom)
                            || !RESPONSE_CHANNEL.equals(custom.getIdentifier())) continue;
                    var data = custom.getData();
                    try {
                        if (!data.isReadable() || data.readUnsignedByte() != NetworkPacketIds.PLAN_RESPONSE_PAGE) continue;
                        var page = PlanResponsePagePacket.decode(data);
                        if (page.requestId() != PREVIEW_ID) continue;
                        test.assertTrue(page.pageCount() == 1 && page.pageIndex() == 0, "简单缺料预览应是一页完整响应");
                        var packet = PlanResponsePacket.decodePayload(page.payload());
                        test.assertTrue(packet.requestId() == PREVIEW_ID && received.compareAndSet(null, packet.plan()),
                                "同一请求只能收到一个终态预览");
                    } finally {
                        data.release();
                    }
                } finally {
                    ReferenceCountUtil.release(outbound);
                }
            }
            test.assertTrue(received.get() != null, "等待实际普通缺料预览包");
        }).thenExecute(() -> {
            var plan = received.get();
            test.assertTrue(plan.outcome() == PlanOutcome.MISSING_INPUTS && !plan.success()
                            && !plan.canConfirmExecution() && plan.recipeId().equals(RECIPE.toString())
                            && plan.targetResult().is(Items.SMOOTH_STONE),
                    "必须确认真正缺料，不是预算耗尽：" + plan.outcome() + " " + plan.diagnostics());
            // 模组可能为圆石注册额外的机器配方，未绑定时诊断须明确指向这份缺料。
            var raw = ResourceLocation.parse("minecraft:cobblestone");
            test.assertTrue(plan.diagnostics().stream().anyMatch(d -> d.code() == IntegrationDiagnosticCode.MISSING_MATERIALS
                            || raw.equals(d.blockedMaterial()) && !d.arguments().get(2).isBlank())
                            && plan.diagnostics().stream().noneMatch(d -> d.code() == IntegrationDiagnosticCode.COMPLEXITY_LIMIT)
                            && plan.steps().size() == 2 && plan.steps().get(0).output().is(Items.STONE)
                            && plan.steps().get(1).recipeId().equals(RECIPE)
                            && plan.materials().values().stream().filter(row -> row.missingCount() > 0).count() == 1
                            && plan.materials().entrySet().stream().anyMatch(entry ->
                            entry.getKey().item() == Items.COBBLESTONE && entry.getValue().missingCount() == 1L),
                    "必须显示唯一缺少的一块圆石：" + plan.materials().entrySet().stream()
                            .map(e -> e.getKey().item() + " " + e.getValue()).toList()
                            + " " + plan.diagnostics() + " " + plan.steps().stream().map(step -> step.recipeId()).toList());
            var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
            test.assertTrue((published == null || !published.plan().canConfirmExecution())
                            && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID())
                            && count(network, Items.GRANITE) == 3 && count(network, Items.COBBLESTONE) == 0
                            && furnace.getItem(0).isEmpty(), "缺料预览不得签发执行资格、扣料或开工");
            CraftRequestCoordinator.accept(player, request(false, storage), false);
        }).thenIdle(20).thenExecute(() -> {
            test.assertTrue(!AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID())
                            && count(network, Items.GRANITE) == 3 && count(network, Items.STONE) == 0
                            && count(network, Items.SMOOTH_STONE) == 0 && furnace.getItem(0).isEmpty(),
                    "确认缺料预览也不得扣料、开工或交付");
            cleanup.run();
        }).thenSucceed();
    }

    private static void runOrder(GameTestHelper test, INetwork network, FurnaceBlockEntity furnace,
                                 FakePlayer player, Runnable cleanup) {
        test.assertTrue(network.insertItem(new ItemStack(Items.COBBLESTONE), 1, Action.PERFORM).isEmpty()
                        && network.insertItem(new ItemStack(Items.GRANITE, 3), 3, Action.PERFORM).isEmpty(),
                "应存入一块原料和三块无关库存");
        var storage = CraftStorageEndpoints.fromResolvedNetwork(network).session().reference();
        var trace = new OrderTrace(test, player);
        trace.counters("before");
        trace.mark("request");
        // GameTest 以注册玩家进入普通服务端入口，跳过需真实客户端的网络接入检查。
        CraftRequestCoordinator.accept(player, request(true, storage), false);
        test.startSequence()
                .thenWaitUntil(() -> {
                    var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
                    test.assertTrue(published != null, "应发布普通预览");
                })
                .thenExecute(() -> {
                    trace.mark("preview_published");
                    trace.counters("preview");
                    var plan = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID).plan();
                    test.assertTrue(plan.canConfirmExecution() && plan.graph() != null
                            && plan.graph().nodes().size() == 2, "预览应包含可确认的两段冶炼：" + plan.outcome());
                    test.assertTrue(count(network, Items.COBBLESTONE) == 1
                            && count(network, Items.SMOOTH_STONE) == 0 && furnace.getItem(0).isEmpty(),
                            "预览不能提前扣料或开工");
                    trace.mark("confirm");
                    CraftRequestCoordinator.accept(player, request(false, storage), false);
                })
                .thenWaitUntil(() -> test.assertTrue(furnace.getItem(0).is(Items.COBBLESTONE),
                        "第一段必须实际向熔炉投入圆石"))
                .thenExecute(() -> {
                    var chains = AsyncCraftManager.getInstance().activeCraftsFor(player.getUUID());
                    test.assertTrue(chains.size() == 1, "确认应只创建一个合成任务");
                    trace.craft = chains.get(0).getCraftId();
                    trace.mark("upstream_started");
                    test.assertTrue(furnace.getItem(0).getCount() == 1 && count(network, Items.COBBLESTONE) == 0
                            && count(network, Items.STONE) == 0 && count(network, Items.SMOOTH_STONE) == 0,
                            "开工时应从磁盘恰好扣一块圆石，且尚无产物");
                })
                .thenWaitUntil(() -> test.assertTrue(furnace.getItem(0).is(Items.STONE),
                        "第二段必须使用第一段真实产出的石头"))
                .thenExecute(() -> {
                    trace.mark("terminal_started");
                    test.assertTrue(furnace.getItem(0).getCount() == 1 && count(network, Items.STONE) == 0,
                            "中间产物应恰好投入一次");
                })
                .thenWaitUntil(() -> test.assertTrue(count(network, Items.SMOOTH_STONE) == 1,
                        "最终产物必须真实回到磁盘"))
                .thenExecute(() -> {
                    trace.mark("delivered");
                    trace.counters("delivered");
                    assertSettled(test, network, furnace, player);
                })
                .thenIdle(5)
                .thenExecute(() -> {
                    assertSettled(test, network, furnace, player);
                    cleanup.run();
                }).thenSucceed();
    }

    private static CraftRequestCoordinator.Request request(boolean preview, StorageReference storage) {
        return new CraftRequestCoordinator.Request(RECIPE, preview, Map.of(), null, null, 1,
                false, null, ItemStack.EMPTY, preview ? PREVIEW_ID : PREVIEW_ID + 1,
                preview ? 0 : PREVIEW_ID, OutputDestination.RS_NETWORK, storage, false,
                MachineSelectionMode.AUTO, Map.of(), PlanningPreferences.empty());
    }

    private static void assertSettled(GameTestHelper test, INetwork network, FurnaceBlockEntity furnace,
                                      FakePlayer player) {
        test.assertTrue(count(network, Items.COBBLESTONE) == 0 && count(network, Items.STONE) == 0
                        && count(network, Items.SMOOTH_STONE) == 1 && count(network, Items.GRANITE) == 3
                        && furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty()
                        && player.getInventory().countItem(Items.SMOOTH_STONE) == 0
                        && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID()),
                "应只交付一次、保留无关库存，且不残留中间产物或活动任务");
    }

    private static int count(INetwork network, Item item) {
        return network.getItemStorageCache().getList().getCount(new ItemStack(item));
    }

    private static final class OrderTrace {
        private final GameTestHelper test;
        private final FakePlayer player;
        private final long origin = System.nanoTime();
        private UUID craft;

        private OrderTrace(GameTestHelper test, FakePlayer player) {
            this.test = test;
            this.player = player;
        }

        private void mark(String phase) {
            RSIntegrationMod.LOGGER.info("[RSI-OrderProbe] player={} preview={} craft={} phase={} worldTick={} elapsedUs={}",
                    player.getUUID(), PREVIEW_ID, craft, phase, test.getLevel().getGameTime(),
                    (System.nanoTime() - origin) / 1000);
        }

        private void counters(String phase) {
            RSIntegrationMod.LOGGER.info("[RSI-OrderProbe] player={} preview={} phase={} globalCounters {}",
                    player.getUUID(), PREVIEW_ID, phase, PerformanceMonitor.snapshot());
        }
    }
}
