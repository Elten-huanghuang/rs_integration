package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.ModItems;
import com.huanghuang.rsintegration.storage.rs.PatternTestCleanup;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;

import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.mixin.refinedstorage.accessor.PatternItemWrapperAccessor;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedBoundDisk;
import com.huanghuang.rsintegration.storage.disk.rs.UnifiedDiskItem;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.InvalidateCause;
import com.refinedmods.refinedstorage.api.storage.disk.IStorageDisk;
import com.refinedmods.refinedstorage.api.util.Action;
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
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 阶段4真实同网多原生组、共享材料竞争、两玩家确认竞争与全服准入。 */
@GameTestHolder("rs_integration_pattern_stage4")
@PrefixGameTestTemplate(false)
public final class NativePatternConcurrentGameTest {
    private static final long PREVIEW_ID = 41;
    private static final long CONFIRM_ID = 42;
    private static final ResourceLocation FENCE = ResourceLocation.fromNamespaceAndPath("minecraft", "oak_fence");
    private static final ResourceLocation SANDSTONE = ResourceLocation.fromNamespaceAndPath("minecraft", "sandstone");
    private static final PlanningPreferences NETWORK_ONLY = new PlanningPreferences(Map.of(), Map.of(), Set.of(),
            new MaterialSourceSelection(false, true, false));
    private static final PlanningPreferences ALL_SELECTED = new PlanningPreferences(Map.of(), Map.of(), Set.of(),
            MaterialSourceSelection.ALL);

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void twoRealNativeGroupsShareFiveLogsAndDeliverOneOrdinaryOrder(GameTestHelper test) {
        var world = new World(test, true, "RSIK2Good");
        var peer = world.first;
        test.startSequence().thenIdle(80)
                .thenWaitUntil(world::assertReady)
                .thenExecute(() -> {
                    world.seed(Items.OAK_LOG, 5);
                    world.seed(Items.GRANITE, 3);
                    world.preview(peer, FENCE, Items.OAK_FENCE, 3, 4);
                })
                .thenWaitUntil(() -> world.assertTwoGroupPreview(peer))
                .thenExecute(() -> {
                    var confirm = world.request(FENCE, Items.OAK_FENCE, 3, 4, false);
                    CraftRequestCoordinator.accept(peer.player, confirm, false);
                    CraftRequestCoordinator.accept(peer.player, confirm, false);
                })
                .thenWaitUntil(() -> world.assertFenceDelivered(peer))
                .thenExecute(() -> CraftRequestCoordinator.accept(peer.player,
                        world.request(FENCE, Items.OAK_FENCE, 3, 4, false), false))
                .thenIdle(30)
                .thenExecute(() -> {
                    world.assertFenceDelivered(peer);
                    var receipts = world.receipts(peer);
                    test.assertTrue(receipts.size() == 2 && world.completeReceiptAmounts(receipts).equals(Set.of(16, 8))
                            && world.nativeIds.size() == 2 && peer.parents.size() == 1,
                            "两个独立精确原生组须各有唯一实际登记和完整交付回执：" + receipts);
                    world.verifyAdmission();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1200)
    public static void individuallyOkNativeGroupsCannotDoubleSpendFourLogs(GameTestHelper test) {
        var world = new World(test, true, "RSIK2Blocked");
        var peer = world.first;
        test.startSequence().thenIdle(80)
                .thenWaitUntil(world::assertReady)
                .thenExecute(() -> {
                    world.seed(Items.OAK_LOG, 4);
                    world.seed(Items.GRANITE, 3);
                    world.preview(peer, FENCE, Items.OAK_FENCE, 3, 4);
                })
                .thenWaitUntil(() -> {
                    PlanResponse plan = world.published(peer);
                    test.assertTrue(plan != null && !plan.canConfirmExecution(), "共享原料冲突应只读");
                    var groups = plan.diagnostics().stream().map(d -> d.arguments())
                            .filter(a -> a.size() >= 9 && a.get(1).equals("native_group")
                                    && a.get(6).equals("OK") && a.get(8).equals("verified")).count();
                    boolean deficit = plan.diagnostics().stream().map(d -> d.arguments())
                            .anyMatch(a -> a.size() == 7 && a.get(1).equals("native_conflict")
                                    && a.get(4).equals("minecraft:oak_log") && a.get(6).equals("1"));
                    test.assertTrue(groups == 2 && deficit, "两个原生预览各自OK却联合欠原木1：" + plan.diagnostics());
                    test.assertTrue(world.count(Items.OAK_LOG) == 4 && world.network().getCraftingManager().getTasks().isEmpty()
                                    && !AsyncCraftManager.getInstance().hasActiveChainFor(peer.player.getUUID()),
                            "冲突预览不得扣料或创建任务");
                })
                .thenExecute(() -> CraftRequestCoordinator.accept(peer.player,
                        world.request(FENCE, Items.OAK_FENCE, 3, 4, false), false))
                .thenIdle(80)
                .thenExecute(() -> {
                    world.observe();
                    test.assertTrue(world.count(Items.OAK_LOG) == 4 && world.count(Items.OAK_FENCE) == 0
                                    && world.count(Items.OAK_PLANKS) == 0 && world.count(Items.STICK) == 0
                                    && world.count(Items.GRANITE) == 3 && world.nativeIds.isEmpty()
                                    && peer.parents.isEmpty() && world.network().getCraftingManager().getTasks().isEmpty(),
                            "不可确认的联合物料冲突不得偷偷退化为普通或原生派单");
                    world.verifyAdmission();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void concurrentPlayersCannotBothSpendTheLastFourSand(GameTestHelper test) {
        race(test, false);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void concurrentPlayersCannotBothSpendLastRealUnifiedDiskMaterials(GameTestHelper test) {
        race(test, true);
    }

    private static void race(GameTestHelper test, boolean unified) {
        var world = new World(test, false, "RSIRaceA", ALL_SELECTED, unified);
        var a = world.first;
        var b = world.addPeer("RSIRaceB");
        test.startSequence().thenIdle(80)
                .thenWaitUntil(world::assertReady)
                .thenExecute(() -> {
                    world.seed(Items.SAND, 4);
                    world.seed(Items.GRANITE, 3);
                    a.player.getInventory().setItem(1, new ItemStack(Items.SAND, 7));
                    b.player.getInventory().setItem(1, new ItemStack(Items.SAND, 9));
                    world.preview(a, SANDSTONE, Items.SANDSTONE, 1, 1);
                    world.preview(b, SANDSTONE, Items.SANDSTONE, 1, 1);
                })
                .thenWaitUntil(() -> {
                    world.assertSingleGroupPreview(a);
                    world.assertSingleGroupPreview(b);
                    test.assertTrue(world.count(Items.SAND) == 4 && world.count(Items.SANDSTONE) == 0
                                    && world.network().getCraftingManager().getTasks().isEmpty(),
                            "两玩家独立真实成功预览都不能提前抽料");
                })
                .thenExecute(() -> {
                    var request = world.request(SANDSTONE, Items.SANDSTONE, 1, 1, false);
                    CraftRequestCoordinator.accept(a.player, request, false);
                    CraftRequestCoordinator.accept(b.player, request, false);
                })
                .thenWaitUntil(() -> world.assertRaceSettled())
                .thenIdle(60)
                .thenExecute(() -> {
                    world.assertRaceSettled();
                    if (unified) {
                        test.assertTrue(world.unifiedAmount(0, Items.SAND) == 0
                                        && world.unifiedAmount(0, Items.SANDSTONE) == 1,
                                "归墟实际有限库存只能给两玩家之一");
                    }
                    test.assertTrue(a.player.getInventory().countItem(Items.SAND) == 7
                                    && b.player.getInventory().countItem(Items.SAND) == 9,
                            "两位玩家勾选随身且各自足量，竞争失败者仍不能偷偷将私人实物注入原网");
                    var all = new ArrayList<OwnedPatternTasks.Receipt>();
                    all.addAll(world.receipts(a));
                    all.addAll(world.receipts(b));
                    long registered = all.stream().filter(OwnedPatternTasks.Receipt::registered).count();
                    long complete = all.stream().filter(r -> r.registered() && r.nativeCompleted()
                            && !r.unknown() && !r.cancelled() && r.confirmed() == 1 && r.published() == 1).count();
                    test.assertTrue(registered == 1 && complete == 1 && world.nativeIds.size() == 1
                                    && all.stream().filter(r -> !r.registered()).allMatch(r -> r.confirmed() == 0 && r.published() == 0),
                            "两个真实玩家竞争最终只允许一个注册并产出原生单：" + all);
                    world.verifyAdmission();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void ownParentCancelStopsStillQueuedSecondNativeGroup(GameTestHelper test) {
        cancelSecond(test, false);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1600)
    public static void cancellingRealUnifiedDiskParentRefundsOnlyActualSameNetworkMaterials(GameTestHelper test) {
        cancelSecond(test, true);
    }

    private static void cancelSecond(GameTestHelper test, boolean unified) {
        var world = new World(test, true, "RSIK2Cancel", ALL_SELECTED, unified);
        var peer = world.first;
        test.startSequence().thenIdle(80)
                .thenWaitUntil(world::assertReady)
                .thenExecute(() -> {
                    world.seed(Items.OAK_LOG, 5);
                    world.seed(Items.GRANITE, 3);
                    peer.player.getInventory().setItem(1, new ItemStack(Items.OAK_LOG, 6));
                    world.preview(peer, FENCE, Items.OAK_FENCE, 3, 4);
                })
                .thenWaitUntil(() -> world.assertTwoGroupPreview(peer))
                .thenExecute(() -> CraftRequestCoordinator.accept(peer.player,
                        world.request(FENCE, Items.OAK_FENCE, 3, 4, false), false))
                .thenWaitUntil(() -> {
                    world.observe();
                    var receipts = world.receipts(peer);
                    test.assertTrue(peer.parents.size() == 1 && receipts.size() == 1 && world.count(Items.OAK_LOG) < 5,
                            "等待第一个原生组真实取料、第二组尚无任务归属的同tick窗口：" + receipts);
                })
                .thenExecute(() -> {
                    var receipts = world.receipts(peer);
                    test.assertTrue(receipts.size() == 1 && peer.parents.size() == 1,
                            "不得取消未知或已非单组启动窗口");
                    var claim = receipts.get(0);
                    RsiCore.LOGGER.info("[RSI-Stage4CancelWindow] firstConfirmed={} firstPublished={} registered={}",
                            claim.confirmed(), claim.published(), claim.registered());
                    var chain = AsyncCraftManager.getInstance().getCraft(peer.parents.iterator().next());
                    test.assertTrue(chain != null && chain.belongsTo(peer.player.getUUID()), "必须取消真实玩家自己的父单");
                    chain.cancel("GameTest owner cancel", Component.translatable("rsi.async.abort.player_cancelled"));
                })
                .thenWaitUntil(() -> {
                    world.observe();
                    // 1原木=4板=8棍，原网容量足，允许已发生的正常生产但全量回原网；无普通末端栅栏。
                    int logEquivalent8 = world.count(Items.OAK_LOG) * 8
                            + world.count(Items.OAK_PLANKS) * 2 + world.count(Items.STICK);
                    test.assertTrue(logEquivalent8 == 40 && world.count(Items.OAK_FENCE) == 0
                                    && world.count(Items.GRANITE) == 3
                                    && !AsyncCraftManager.getInstance().hasActiveChainFor(peer.player.getUUID())
                                    && world.network().getCraftingManager().getTasks().isEmpty(),
                            "取消后真实已生产/未消费原料必须仅退原网并守恒，等待实际结算：" + logEquivalent8);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    world.observe();
                    var receipts = world.receipts(peer);
                    if (unified) {
                        test.assertTrue(world.unifiedAmount(0, Items.OAK_LOG) * 8
                                        + world.unifiedAmount(0, Items.OAK_PLANKS) * 2
                                        + world.unifiedAmount(0, Items.STICK) == 40,
                                "真实归墟原木等价量守恒，不以缓存数字替代退款证明");
                    }
                    test.assertTrue(receipts.size() == 1 && world.nativeIds.size() <= 1
                                    && world.count(Items.OAK_FENCE) == 0
                                    && peer.player.getInventory().countItem(Items.OAK_LOG) == 6
                                    && peer.player.getInventory().countItem(Items.OAK_PLANKS) == 0
                                    && peer.player.getInventory().countItem(Items.STICK) == 0,
                            "取消必须移除未来准入，不能另派第二组、借用随身原木或向个人退款：" + receipts);
                    world.verifyAdmission();
                }).thenSucceed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1200)
    public static void ordinaryParentUsesVerifiedUnifiedPhysicalSourceWithStandardNativeDisk(GameTestHelper test) {
        var world = new World(test, true, "RSIOrdinarySource", ALL_SELECTED);
        var peer = world.first;
        var lever = ResourceLocation.fromNamespaceAndPath("minecraft", "lever");
        test.startSequence().thenIdle(80)
                .thenWaitUntil(world::assertReady)
                .thenExecute(() -> {
                    world.seed(Items.OAK_LOG, 1);
                    var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
                    var stack = new ItemStack(disk);
                    test.assertTrue(disk.initialize(stack, test.getLevel(), peer.player.getUUID()),
                            "真实隔离归墟盘应完成初始化");
                    test.assertTrue(world.drive.getNode().getDisks().insertItem(1, stack, false).isEmpty(),
                            "真实归墟盘装入失败");
                })
                .thenWaitUntil(() -> world.unifiedDisk(1))
                .thenExecute(() -> {
                    @SuppressWarnings("unchecked") IStorageDisk<ItemStack> source =
                            world.drive.getNode().getItemDisks()[1];
                    var cobble = new ItemStack(Items.COBBLESTONE);
                    test.assertTrue(source.insert(cobble, 8, Action.PERFORM).isEmpty(),
                            "普通后继用的8圆石仅在实际归墟盘预置");
                    world.network().getItemStorageCache().invalidate(InvalidateCause.UNKNOWN);
                    test.assertTrue(world.unifiedAmount(1, Items.COBBLESTONE) == 8
                                    && world.count(Items.OAK_LOG) == 1 && world.count(Items.COBBLESTONE) == 8,
                            "混合标准/归墟原网实际余额须准确");
                    peer.player.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, 9));
                    world.preview(peer, lever, Items.LEVER, 1, 8);
                })
                .thenWaitUntil(() -> {
                    var leaves = world.certifiedLeaves(peer);
                    test.assertTrue(leaves.size() == 1 && leaves.get(0).target().item() == Items.STICK
                                    && leaves.get(0).amount() == 8 && world.unifiedAmount(1, Items.COBBLESTONE) == 8,
                            "标准原生外料及实际归墟普通初料均须经原网认证且预览不扣料");
                })
                .thenExecute(() -> CraftRequestCoordinator.accept(peer.player,
                        world.request(lever, Items.LEVER, 1, 8, false), false))
                .thenWaitUntil(() -> {
                    world.observe();
                    test.assertTrue(world.count(Items.OAK_LOG) == 0 && world.count(Items.COBBLESTONE) == 0
                                    && world.unifiedAmount(1, Items.COBBLESTONE) == 0
                                    && world.count(Items.STICK) == 0 && world.count(Items.LEVER) == 8
                                    && world.network().getCraftingManager().getTasks().isEmpty()
                                    && !AsyncCraftManager.getInstance().hasActiveChainFor(peer.player.getUUID()),
                            "普通父图真实从归墟扣8圆石，最终交付8拉杆且无剩余木棍");
                })
                .thenExecute(() -> {
                    var receipts = world.receipts(peer);
                    test.assertTrue(receipts.size() == 1 && receipts.get(0).nativeCompleted()
                                    && !receipts.get(0).unknown() && receipts.get(0).confirmed() == 8
                                    && receipts.get(0).published() == 8
                                    && peer.player.getInventory().countItem(Items.COBBLESTONE) == 9,
                            "同网归墟供料、唯一原生归属与私人圆石守恒");
                    world.verifyAdmission();
                }).thenSucceed();
    }

    private static final class World {
        private final GameTestHelper test;
        private final boolean fence;
        private final boolean unified;
        private final PlanningPreferences preferences;
        private final ControllerBlockEntity controller;
        private final DiskDriveBlockEntity drive;
        private final CrafterBlockEntity crafter;
        private final BlockPos anchor;
        private final ResourceLocation dim;
        private final BlockPos absoluteController;
        private final Peer first;
        private final List<Peer> peers = new ArrayList<>();
        private final Set<UUID> nativeIds = new HashSet<>();
        private final NativeCounter counter;

        World(GameTestHelper test, boolean fence, String playerName) {
            this(test, fence, playerName, NETWORK_ONLY);
        }

        World(GameTestHelper test, boolean fence, String playerName, PlanningPreferences preferences) {
            this(test, fence, playerName, preferences, false);
        }

        World(GameTestHelper test, boolean fence, String playerName, PlanningPreferences preferences, boolean unified) {
            this.test = test; this.fence = fence;
            this.preferences = preferences; this.unified = unified;
            PatternTestCleanup.enable(test);
            BlockPos c = new BlockPos(1, 1, 1);
            BlockPos d = new BlockPos(2, 1, 1);
            BlockPos p = new BlockPos(3, 1, 1);
            BlockPos a = new BlockPos(1, 1, 2);
            test.setBlock(c, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
            test.setBlock(d, RSBlocks.DISK_DRIVE.get());
            test.setBlock(p, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
            test.setBlock(a, Blocks.FURNACE);
            controller = (ControllerBlockEntity) test.getBlockEntity(c);
            drive = (DiskDriveBlockEntity) test.getBlockEntity(d);
            crafter = (CrafterBlockEntity) test.getBlockEntity(p);
            dim = test.getLevel().dimension().location();
            absoluteController = test.absolutePos(c);
            anchor = test.absolutePos(a);
            first = addPeer(playerName);
            ItemStack diskStack;
            if (unified) {
                var disk = (UnifiedDiskItem) ModItems.UNIFIED_STORAGE_DISK.get();
                diskStack = new ItemStack(disk);
                test.assertTrue(disk.initialize(diskStack, test.getLevel(), first.player.getUUID()), "真实归墟盘初始化失败");
            } else {
                var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
                diskStack = new ItemStack(disk);
                disk.inventoryTick(diskStack, test.getLevel(), first.player, 0, false);
            }
            test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(),
                    "真实原网存储盘未装入");
            var primary = pattern();
            if (fence) {
                PatternItem.setInputSlot(primary, 0, new ItemStack(Items.OAK_LOG));
                var sticks = pattern();
                PatternItem.setInputSlot(sticks, 0, new ItemStack(Items.OAK_PLANKS));
                PatternItem.setInputSlot(sticks, 3, new ItemStack(Items.OAK_PLANKS));
                test.assertTrue(crafter.getNode().getPatternInventory().insertItem(1, sticks, false).isEmpty(),
                        "真实木棍嵌套样板未装");
            } else {
                for (int slot : new int[]{0,1,3,4}) PatternItem.setInputSlot(primary, slot, new ItemStack(Items.SAND));
            }
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, primary, false).isEmpty(),
                    "真实主样板未装");
            counter = new NativeCounter(test);
            MinecraftForge.EVENT_BUS.register(counter);
            PatternTestCleanup.after(test, () -> MinecraftForge.EVENT_BUS.unregister(counter));
        }

        private ItemStack pattern() {
            var p = new ItemStack(RSItems.PATTERN.get());
            PatternItem.setToCurrentVersion(p);
            PatternItem.setExact(p, true);
            return p;
        }

        Peer addPeer(String name) {
            var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), name));
            var connection = new Connection(PacketFlow.SERVERBOUND);
            var channel = new EmbeddedChannel(connection);
            PatternTestCleanup.trackPlayer(test, player, channel);
            connection.setProtocol(ConnectionProtocol.PLAY);
            player.server.getPlayerList().placeNewPlayer(connection, player);
            player.moveTo(anchor.getX(), anchor.getY(), anchor.getZ(), 0, 0);
            var terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
            var tag = terminal.getOrCreateTag();
            tag.putString("Dimension", dim.toString());
            tag.putInt("NodeX", absoluteController.getX());
            tag.putInt("NodeY", absoluteController.getY());
            tag.putInt("NodeZ", absoluteController.getZ());
            player.getInventory().setItem(0, terminal);
            PatternTestCleanup.after(test, () -> BindingStorage.removeBinding(player.server, terminal, dim, anchor));
            test.assertTrue(BindingStorage.addBinding(player.server, terminal, dim, anchor,
                    "vanilla_furnace||block.minecraft.furnace", "minecraft:furnace",
                    new ItemStack(Blocks.FURNACE), player.getUUID()), "应登记真实终端绑定");
            var peer = new Peer(player, channel, terminal);
            peers.add(peer);
            return peer;
        }

        private INetwork network() { return controller.getNetwork(); }

        void assertReady() {
            var n = network();
            test.assertTrue(RecipeIndex.isReady(test.getLevel()) && n.canRun() && drive.getNode().getNetwork() == n
                            && crafter.getNode().getNetwork() == n,
                    "真实配方目录和存储网络须就绪");
            test.assertTrue(n.getCraftingManager().getPattern(new ItemStack(fence ? Items.OAK_PLANKS : Items.SANDSTONE)) != null
                            && (!fence || n.getCraftingManager().getPattern(new ItemStack(Items.STICK)) != null),
                    "真实精确原生样板须已注册");
            if (unified) unifiedDisk(0);
        }

        UnifiedBoundDisk<?> unifiedDisk(int slot) {
            var wrapper = drive.getNode().getItemDisks()[slot];
            test.assertTrue(wrapper instanceof PatternItemWrapperAccessor
                            && ((PatternItemWrapperAccessor) wrapper).rsi$getPatternParent() instanceof UnifiedBoundDisk<?>,
                    "真实归墟视图尚未挂载");
            var bound = (UnifiedBoundDisk<?>) ((PatternItemWrapperAccessor) wrapper).rsi$getPatternParent();
            test.assertTrue(bound.verifiedPatternMount(network(), wrapper, FrozenKey.Kind.ITEM), "归墟当前唯一原网身份未获证明");
            return bound;
        }

        long unifiedAmount(int slot, Item item) {
            return unifiedDisk(slot).table().amount(FrozenKey.item(new ItemStack(item)));
        }

        void seed(Item item, int amount) {
            test.assertTrue(network().insertItem(new ItemStack(item, amount), amount, Action.PERFORM).isEmpty(),
                    "隔离真实库存预置失败");
        }

        int count(Item item) {
            return network().getItemStorageCache().getList().getCount(new ItemStack(item));
        }

        private CraftRequestCoordinator.Request request(ResourceLocation recipe, Item item, int resultAmount,
                                                        int repeats, boolean preview) {
            StorageReference storage = CraftStorageEndpoints.fromResolvedNetwork(network()).session().reference();
            return new CraftRequestCoordinator.Request(recipe, preview, Map.of(), null, null, repeats,
                    false, null, new ItemStack(item, resultAmount), preview ? PREVIEW_ID : CONFIRM_ID,
                    preview ? 0 : PREVIEW_ID, OutputDestination.RS_NETWORK, storage, false,
                    MachineSelectionMode.AUTO, Map.of(), preferences);
        }

        void preview(Peer peer, ResourceLocation recipe, Item item, int resultAmount, int repeats) {
            CraftRequestCoordinator.accept(peer.player, request(recipe, item, resultAmount, repeats, true), false);
        }

        PlanResponse published(Peer peer) {
            var found = CraftPlanningRuntime.publishedPlan(peer.player.getUUID(), PREVIEW_ID);
            return found == null ? null : found.plan();
        }

        List<PatternLeaf> certifiedLeaves(Peer peer) {
            PlanResponse plan = published(peer);
            test.assertTrue(plan != null && plan.canConfirmExecution(), "实际预览须经服务器证书授权："
                    + (plan == null ? "未发布" : plan.outcome() + " " + plan.diagnostics()));
            var entry = CraftPlanningRuntime.planCache().peekCertifiedPattern(peer.player.getUUID(), PREVIEW_ID, System.nanoTime());
            test.assertTrue(entry != null && entry.resolvedGraph() != null, "真实服务端冻结DAG/确认租约缺失");
            return entry.resolvedGraph().nodes().stream().map(node -> node.patternLeaf())
                    .filter(Objects::nonNull).toList();
        }

        void assertTwoGroupPreview(Peer peer) {
            var leaves = certifiedLeaves(peer);
            test.assertTrue(leaves.size() == 2, "真实同网两个独立原生分组不应重复展开");
            test.assertTrue(leaves.stream().allMatch(PatternLeaf::certified), "原生证书必须全部准确");
            test.assertTrue(leaves.stream().anyMatch(leaf -> leaf.target().item() == Items.OAK_PLANKS
                                    && leaf.amount() == 16
                                    && leaf.external().equals(Map.of(FrozenKey.item(new ItemStack(Items.OAK_LOG)), 4L)))
                            && leaves.stream().anyMatch(leaf -> leaf.target().item() == Items.STICK
                                    && leaf.amount() == 8
                                    && leaf.external().equals(Map.of(FrozenKey.item(new ItemStack(Items.OAK_LOG)), 1L))),
                    "联合精确原料必须是四原木+一原木，真实原生两组各自只持自身子树");
            test.assertTrue(count(Items.OAK_LOG) == 5 && count(Items.OAK_FENCE) == 0
                            && network().getCraftingManager().getTasks().isEmpty(),
                    "可确认预览仍不可提前扣实际物料");
        }

        void assertSingleGroupPreview(Peer peer) {
            var leaves = certifiedLeaves(peer);
            test.assertTrue(leaves.size() == 1 && leaves.get(0).certified() && leaves.get(0).amount() == 1
                            && leaves.get(0).target().item() == Items.SANDSTONE
                            && leaves.get(0).external().equals(Map.of(FrozenKey.item(new ItemStack(Items.SAND)), 4L)),
                    "两人各有真实准确根预览，均未实际扣料");
        }

        void observe() {
            for (var task : network().getCraftingManager().getTasks()) nativeIds.add(task.getId());
            for (var peer : peers) {
                for (var parent : AsyncCraftManager.getInstance().activeCraftsFor(peer.player.getUUID())) {
                    peer.parents.add(parent.getCraftId());
                }
            }
        }

        List<OwnedPatternTasks.Receipt> receipts(Peer peer) {
            var receipts = new ArrayList<OwnedPatternTasks.Receipt>();
            for (UUID parent : peer.parents) {
                receipts.addAll(OwnedPatternTasks.receipts(peer.player.server, peer.player.getUUID(), parent));
            }
            for (var receipt : receipts) if (receipt.registered()) nativeIds.add(receipt.taskId());
            return receipts;
        }

        Set<Integer> completeReceiptAmounts(List<OwnedPatternTasks.Receipt> receipts) {
            Set<Integer> amounts = new HashSet<>();
            for (var receipt : receipts) {
                test.assertTrue(receipt.registered() && receipt.nativeCompleted() && !receipt.unknown()
                                && !receipt.cancelled() && receipt.confirmed() == receipt.published(),
                        "原生归属实际完整收货证明缺失：" + receipt);
                amounts.add(receipt.published());
            }
            return amounts;
        }

        void assertFenceDelivered(Peer peer) {
            observe();
            test.assertTrue(count(Items.OAK_LOG) == 0 && count(Items.OAK_FENCE) == 12
                            && count(Items.OAK_PLANKS) == 0 && count(Items.STICK) == 0
                            && count(Items.GRANITE) == 3
                            && network().getCraftingManager().getTasks().isEmpty()
                            && !AsyncCraftManager.getInstance().hasActiveChainFor(peer.player.getUUID())
                            && peer.player.getInventory().countItem(Items.OAK_FENCE) == 0,
                    "实际多组与普通后继尚未守恒结算：原木=" + count(Items.OAK_LOG)
                            + " 板=" + count(Items.OAK_PLANKS) + " 棍=" + count(Items.STICK)
                            + " 栅栏=" + count(Items.OAK_FENCE) + " 归属=" + receipts(peer));
        }

        void assertRaceSettled() {
            observe();
            test.assertTrue(count(Items.SAND) == 0 && count(Items.SANDSTONE) == 1
                            && count(Items.GRANITE) == 3 && network().getCraftingManager().getTasks().isEmpty()
                            && peers.stream().noneMatch(p -> AsyncCraftManager.getInstance().hasActiveChainFor(p.player.getUUID()))
                            && peers.stream().allMatch(p -> p.player.getInventory().countItem(Items.SANDSTONE) == 0),
                    "同网两玩家仅允许精确交付一砂岩，不得重试/私人退货：sand=" + count(Items.SAND)
                            + " sandstone=" + count(Items.SANDSTONE) + " native=" + nativeIds.size());
        }

        void verifyAdmission() {

            test.assertTrue(counter.samples > 0 && counter.sampledCreates > 0 && counter.maxDelta == 1 && !counter.invalid,
                    "实际全服RSI native create每tick至多1（与其他真实测试并发共享计数）：max=" + counter.maxDelta);
            RsiCore.LOGGER.info("[RSI-Stage4NativeAdmission] samples={} observedCreates={} maxCreateDelta={} invalid={}",
                    counter.samples, counter.sampledCreates, counter.maxDelta, counter.invalid);

        }
    }

    private record Peer(FakePlayer player, EmbeddedChannel channel, ItemStack terminal, Set<UUID> parents) {
        Peer(FakePlayer player, EmbeddedChannel channel, ItemStack terminal) {
            this(player, channel, terminal, new HashSet<>());
        }
    }

    /** 实际服务端END tick采样全局真实manager.create计数，而非计划组估计值。 */
    public static final class NativeCounter {
        private final GameTestHelper test;
        private int previousTick = -1;
        private long previousCalls;
        private int samples;
        private long maxDelta;
        private long sampledCreates;
        private boolean invalid;

        NativeCounter(GameTestHelper test) { this.test = test; }

        @SubscribeEvent(priority = EventPriority.LOWEST)
        public void onTick(TickEvent.ServerTickEvent event) {
            if (event.phase != TickEvent.Phase.END || event.getServer() != test.getLevel().getServer()) return;
            int tick = event.getServer().getTickCount();
            long calls = PerformanceMonitor.planningLatency(PerformanceMonitor.PlanningLatencyPhase.NATIVE_PATTERN_CREATE).calls();
            if (previousTick >= 0 && tick == previousTick + 1) {
                samples++;
                long delta = calls - previousCalls;
                if (delta < 0) invalid = true;
                maxDelta = Math.max(maxDelta, delta);
                sampledCreates += Math.max(0, delta);
            }
            previousTick = tick;
            previousCalls = calls;
        }
    }
}
