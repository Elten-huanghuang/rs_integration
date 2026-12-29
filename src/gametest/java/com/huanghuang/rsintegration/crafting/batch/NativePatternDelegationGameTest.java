package com.huanghuang.rsintegration.crafting.batch;

import com.huanghuang.rsintegration.config.RSIntegrationConfig;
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
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.feature.pattern.model.PatternLeaf;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.storage.rs.OwnedPatternTasks;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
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
import net.minecraft.network.protocol.PacketFlow;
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

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 真实服务端预览／确认、实际原生子任务和普通工作台后继；仅专用隔离 GameTest 世界。 */
@GameTestHolder("rs_integration_pattern_stage3")
@PrefixGameTestTemplate(false)
public final class NativePatternDelegationGameTest {
    private static final long PREVIEW_ID = 1;
    private static final long CONFIRM_ID = 2;
    private static final PlanningPreferences NETWORK_ONLY = new PlanningPreferences(Map.of(),
            Map.of(), Set.of(), new MaterialSourceSelection(false, true, false));

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void rootPreviewConfirmsOneFreshNativeOrderDespiteExistingStock(GameTestHelper test) {
        run(test, true);
    }

    @GameTest(template = "infinite_water", timeoutTicks = 1000)
    public static void ownedNativeLeafSuppliesRealOrdinaryWorkbenchWithoutDuplicateDelivery(GameTestHelper test) {
        run(test, false);
    }

    private static void run(GameTestHelper test, boolean root) {
        // 配置文件只位于专用 GameTest run 目录；生产 gate 仍要求真实 GameTestServer。
        if (!RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.get()) {
            RSIntegrationConfig.ENABLE_NATIVE_PATTERN_PREVIEW.set(true);
            PatternRequest.configChanged();
        }
        RSIntegrationConfig.ENABLE_AUTO_CRAFTING.set(true);
        var fixture = new Fixture(test, root);
        test.startSequence()
                .thenIdle(80)
                .thenWaitUntil(fixture::assertReady)
                .thenExecute(fixture::seedAndPreview)
                .thenWaitUntil(fixture::assertPreview)
                .thenExecute(fixture::confirmTwice)
                .thenWaitUntil(fixture::assertDelivered)
                .thenExecute(fixture::replayConfirm)
                .thenIdle(20)
                .thenExecute(() -> {
                    fixture.assertDelivered();
                    fixture.assertActualOwnershipObserved();
                    fixture.cleanup();
                })
                .thenSucceed();
    }

    private static final class Fixture {
        private final GameTestHelper test;
        private final boolean root;
        private final ControllerBlockEntity controller;
        private final DiskDriveBlockEntity drive;
        private final CrafterBlockEntity crafter;
        private final FurnaceBlockEntity unusedBinding;
        private final FakePlayer player;
        private final EmbeddedChannel channel;
        private final ItemStack terminal;
        private final BlockPos bindingPos;
        private final ResourceLocation dim;
        private final ResourceLocation recipeId;
        private final Item output;
        private final Item nativeTarget;
        private final Item nativeExternal;
        private final int nativeExternalUnits;
        private final int repeats;
        private final int nativeAmount;
        private final int finalAmount;
        private final Set<UUID> nativeIds = new HashSet<>();
        private final Set<UUID> parentIds = new HashSet<>();
        private StorageReference storage;

        Fixture(GameTestHelper test, boolean root) {
            this.test = test;
            this.root = root;
            this.recipeId = ResourceLocation.fromNamespaceAndPath("minecraft",
                    root ? "sandstone" : "lever");
            this.output = root ? Items.SANDSTONE : Items.LEVER;
            this.nativeTarget = root ? Items.SANDSTONE : Items.STICK;
            this.nativeExternal = root ? Items.SAND : Items.OAK_LOG;
            this.nativeAmount = root ? 1 : 8;
            this.nativeExternalUnits = root ? 4 : 1;
            this.repeats = root ? 1 : 8;
            this.finalAmount = root ? 2 : 8;
            BlockPos controllerPos = new BlockPos(1, 1, 1);
            BlockPos drivePos = new BlockPos(2, 1, 1);
            BlockPos crafterPos = new BlockPos(3, 1, 1);
            BlockPos anchor = new BlockPos(1, 1, 2);
            test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
            test.setBlock(drivePos, RSBlocks.DISK_DRIVE.get());
            test.setBlock(crafterPos, RSBlocks.CRAFTER.get(DyeColor.WHITE).get());
            // 复用既有绑定入口，普通工作台合成不应动用这台未装燃料的炉。
            test.setBlock(anchor, Blocks.FURNACE);
            this.controller = (ControllerBlockEntity) test.getBlockEntity(controllerPos);
            this.drive = (DiskDriveBlockEntity) test.getBlockEntity(drivePos);
            this.crafter = (CrafterBlockEntity) test.getBlockEntity(crafterPos);
            this.unusedBinding = (FurnaceBlockEntity) test.getBlockEntity(anchor);
            this.player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(),
                    root ? "RSIRootPattern" : "RSIChildPattern"));
            Connection connection = new Connection(PacketFlow.SERVERBOUND);
            this.channel = new EmbeddedChannel(connection);
            connection.setProtocol(ConnectionProtocol.PLAY);
            player.server.getPlayerList().placeNewPlayer(connection, player);
            bindingPos = test.absolutePos(anchor);
            player.moveTo(bindingPos.getX(), bindingPos.getY(), bindingPos.getZ(), 0, 0);
            dim = test.getLevel().dimension().location();
            BlockPos controllerLocation = test.absolutePos(controllerPos);
            terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
            var tag = terminal.getOrCreateTag();
            tag.putString("Dimension", dim.toString());
            tag.putInt("NodeX", controllerLocation.getX());
            tag.putInt("NodeY", controllerLocation.getY());
            tag.putInt("NodeZ", controllerLocation.getZ());
            player.getInventory().setItem(0, terminal);
            test.assertTrue(BindingStorage.addBinding(player.server, terminal, dim, bindingPos,
                    "vanilla_furnace||block.minecraft.furnace", "minecraft:furnace",
                    new ItemStack(Blocks.FURNACE), player.getUUID()), "应登记既有真实绑定");

            var disk = RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.ONE_K).get();
            ItemStack diskStack = new ItemStack(disk);
            disk.inventoryTick(diskStack, test.getLevel(), player, 0, false);
            test.assertTrue(drive.getNode().getDisks().insertItem(0, diskStack, false).isEmpty(),
                    "应装入实际原生物品盘");
            ItemStack pattern = new ItemStack(RSItems.PATTERN.get());
            PatternItem.setToCurrentVersion(pattern);
            PatternItem.setExact(pattern, true);
            if (root) {
                for (int slot : new int[]{0, 1, 3, 4}) {
                    PatternItem.setInputSlot(pattern, slot, new ItemStack(Items.SAND));
                }
            } else {
                // 原木→木板→木棍，两个内部原生节点；8 木棍恰好消费 4 板，无额外中间物。
                PatternItem.setInputSlot(pattern, 0, new ItemStack(Items.OAK_LOG));
                ItemStack sticks = new ItemStack(RSItems.PATTERN.get());
                PatternItem.setToCurrentVersion(sticks);
                PatternItem.setExact(sticks, true);
                PatternItem.setInputSlot(sticks, 0, new ItemStack(Items.OAK_PLANKS));
                PatternItem.setInputSlot(sticks, 3, new ItemStack(Items.OAK_PLANKS));
                test.assertTrue(crafter.getNode().getPatternInventory().insertItem(1, sticks, false).isEmpty(),
                        "应装入真实原生第二层木棍样板");
            }
            test.assertTrue(crafter.getNode().getPatternInventory().insertItem(0, pattern, false).isEmpty(),
                    "应装入真正的原生标准合成样板");
        }

        private INetwork network() { return controller.getNetwork(); }

        void assertReady() {
            var network = network();
            test.assertTrue(RecipeIndex.isReady(test.getLevel()) && network.canRun()
                    && drive.getNode().getNetwork() == network && crafter.getNode().getNetwork() == network
                    && network.getCraftingManager().getPattern(new ItemStack(nativeTarget)) != null
                    && (root || network.getCraftingManager().getPattern(new ItemStack(Items.OAK_PLANKS)) != null),
                    "普通配方目录、原生网络和精确样板须先真实就绪");
        }

        void seedAndPreview() {
            var network = network();
            test.assertTrue(network.insertItem(new ItemStack(nativeExternal, nativeExternalUnits),
                    nativeExternalUnits, Action.PERFORM).isEmpty(), "应预置原生子树真实初料");
            if (!root) {
                test.assertTrue(network.insertItem(new ItemStack(Items.COBBLESTONE, 8), 8, Action.PERFORM).isEmpty(),
                        "普通拉杆工作台分支需同一原生网络另支付 8 圆石");
            }
            test.assertTrue(network.insertItem(new ItemStack(Items.GRANITE, 3), 3, Action.PERFORM).isEmpty(),
                    "应预置无关库存");
            if (root) {
                test.assertTrue(network.insertItem(new ItemStack(Items.SANDSTONE), 1, Action.PERFORM).isEmpty(),
                        "根新制作负证应预置一件已有成品");
            }
            storage = CraftStorageEndpoints.fromResolvedNetwork(network).session().reference();
            CraftRequestCoordinator.accept(player, request(true), false);
        }

        private CraftRequestCoordinator.Request request(boolean preview) {
            return new CraftRequestCoordinator.Request(recipeId, preview, Map.of(), null, null, repeats,
                    false, null, new ItemStack(output), preview ? PREVIEW_ID : CONFIRM_ID,
                    preview ? 0 : PREVIEW_ID, OutputDestination.RS_NETWORK, storage, false,
                    MachineSelectionMode.AUTO, Map.of(), NETWORK_ONLY);
        }

        void assertPreview() {
            var published = CraftPlanningRuntime.publishedPlan(player.getUUID(), PREVIEW_ID);
            PlanResponse plan = published == null ? null : published.plan();
            test.assertTrue(plan != null && plan.canConfirmExecution() && plan.graph() != null,
                    "真实预览未取得可确认证据：" + (plan == null ? "未发布" : plan.outcome() + " " + plan.diagnostics()));
            var certified = CraftPlanningRuntime.planCache()
                    .peekCertifiedPattern(player.getUUID(), PREVIEW_ID, System.nanoTime());
            test.assertTrue(certified != null && certified.resolvedGraph() != null,
                    "必须存在真实服务端一次性确认租约和冻结执行图，客户端展示不能充当证书");
            var execution = certified.resolvedGraph();
            var leaves = execution.nodes().stream().map(node -> node.patternLeaf())
                    .filter(Objects::nonNull).toList();
            test.assertTrue(leaves.size() == 1, "真实规划必须只有一个原生委托叶");
            PatternLeaf leaf = leaves.get(0);
            test.assertTrue(leaf.certified() && leaf.target().item() == nativeTarget
                    && leaf.amount() == nativeAmount
                    && leaf.external().equals(Map.of(FrozenKey.item(new ItemStack(nativeExternal)),
                    (long) nativeExternalUnits)),
                    "原生委托叶须含真实同网精确外料和新制作净额");
            test.assertTrue(root ? execution.nodes().size() == 1
                            : execution.nodes().size() >= 2 && execution.nodes().stream()
                            .filter(node -> node.patternLeaf() == null)
                            .allMatch(node -> recipeId.equals(node.recipeId())),
                    "不能展开已委托木板/木棍子树；混合计划只能包含普通拉杆后继");
            test.assertTrue(count(nativeExternal) == nativeExternalUnits && count(Items.GRANITE) == 3
                    && count(Items.COBBLESTONE) == (root ? 0 : 8)
                    && count(Items.OAK_PLANKS) == 0 && count(Items.STICK) == 0
                    && count(output) == (root ? 1 : 0)
                    && network().getCraftingManager().getTasks().isEmpty()
                    && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID()),
                    "预览期间禁止扣料、制造或注册原生任务");
        }

        void confirmTwice() {
            var request = request(false);
            CraftRequestCoordinator.accept(player, request, false);
            CraftRequestCoordinator.accept(player, request, false);
            observeActualOwnership();
        }

        void replayConfirm() {
            // 原已成功消费的同一确认请求必须不能重新派单或走普通后备。
            CraftRequestCoordinator.accept(player, request(false), false);
        }

        void observeActualOwnership() {
            for (var t : network().getCraftingManager().getTasks()) nativeIds.add(t.getId());
            for (var parent : AsyncCraftManager.getInstance().activeCraftsFor(player.getUUID())) {
                parentIds.add(parent.getCraftId());
            }
        }

        void assertDelivered() {
            observeActualOwnership();
            test.assertTrue(count(nativeExternal) == 0 && count(output) == finalAmount
                    && count(Items.SANDSTONE) == (root ? 2 : 0)
                    && count(Items.OAK_PLANKS) == 0 && count(Items.STICK) == 0
                    && count(Items.COBBLESTONE) == 0
                    && count(Items.GRANITE) == 3
                    && network().getCraftingManager().getTasks().isEmpty()
                    && !AsyncCraftManager.getInstance().hasActiveChainFor(player.getUUID()),
                    "实际订单尚未守恒结算：原料=" + count(nativeExternal)
                            + " 木板=" + count(Items.OAK_PLANKS) + " 木棍=" + count(Items.STICK)
                            + " 圆石=" + count(Items.COBBLESTONE) + " 砂岩=" + count(Items.SANDSTONE)
                            + " 目标=" + count(output) + " 原生UUID=" + nativeIds.size()
                            + " 父单=" + parentIds.size());
            test.assertTrue(player.getInventory().countItem(output) == 0
                    && player.getInventory().countItem(nativeTarget) == 0
                    && player.getInventory().countItem(Items.OAK_PLANKS) == 0
                    && player.getInventory().countItem(Items.COBBLESTONE) == 0
                    && unusedBinding.getItem(0).isEmpty()
                    && unusedBinding.getItem(2).isEmpty(),
                    "禁止将原网实物退给玩家或把工作台后继改为其它机器");
        }

        void assertActualOwnershipObserved() {
            test.assertTrue(parentIds.size() == 1, "真实确认必须仅创建一个父单");
            UUID parent = parentIds.iterator().next();
            var receipts = OwnedPatternTasks.receipts(player.server, player.getUUID(), parent);
            test.assertTrue(receipts.size() == 1, "父单必须恰好有一个本方真实原生UUID的托管回执：" + receipts);
            var receipt = receipts.get(0);
            test.assertTrue(receipt.registered() && receipt.nativeCompleted() && !receipt.unknown()
                    && !receipt.cancelled() && receipt.confirmed() == nativeAmount
                    && receipt.published() == nativeAmount,
                    "只有真实完成、根写回归属、全部实收且一次移交才允许结算：" + receipt);
            nativeIds.add(receipt.taskId());
            test.assertTrue(nativeIds.size() == 1,
                    "观测任务与实际根输出托管必须同一UUID，禁止重复派单、普通后备或冒领奖货");
        }

        private int count(Item item) {
            return network().getItemStorageCache().getList().getCount(new ItemStack(item));
        }

        void cleanup() {
            BindingStorage.removeBinding(player.server, terminal, dim, bindingPos);
            player.server.getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }
}
