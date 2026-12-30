package com.huanghuang.rsintegration.mods.create;

import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.OutputDestination;
import com.huanghuang.rsintegration.crafting.catalog.RecipeIndex;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.crafting.planning.PlanCache;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.runtime.AsyncCraftManager;
import com.huanghuang.rsintegration.crafting.service.CraftPlanningRuntime;
import com.huanghuang.rsintegration.crafting.service.CraftRequestCoordinator;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.apiimpl.storage.FluidStorageType;
import com.refinedmods.refinedstorage.apiimpl.storage.ItemStorageType;
import com.refinedmods.refinedstorage.blockentity.ControllerBlockEntity;
import com.refinedmods.refinedstorage.blockentity.DiskDriveBlockEntity;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllItems;
import com.simibubi.create.content.kinetics.base.DirectionalKineticBlock;
import com.simibubi.create.content.kinetics.motor.CreativeMotorBlockEntity;
import com.simibubi.create.content.processing.burner.BlazeBurnerBlock;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 机械动力 6.0.8 真实 GameTest 公共脚手架：搭建真实 RS 存储网络、在线玩家会话、
 * 无线终端绑定、创造马达与烈焰人燃烧室，严格经由 RSI 正常预览 → 确认 → 真实机器加工链验证。
 */
final class CreateGameTestHarness {
    private static final AtomicLong NEXT_REQUEST_ID = new AtomicLong(10_000L);

    private CreateGameTestHarness() {}

    static long nextRequestId() {
        return NEXT_REQUEST_ID.getAndAdd(10L);
    }

    static final class Session {
        final GameTestHelper test;
        final ControllerBlockEntity controller;
        final DiskDriveBlockEntity drive;
        final FakePlayer player;
        final EmbeddedChannel channel;
        final ItemStack terminal;
        final ResourceLocation dimension;
        final List<BlockPos> boundPositions = new ArrayList<>();

        private Session(GameTestHelper test, ControllerBlockEntity controller, DiskDriveBlockEntity drive,
                        FakePlayer player, EmbeddedChannel channel, ItemStack terminal, ResourceLocation dimension) {
            this.test = test;
            this.controller = controller;
            this.drive = drive;
            this.player = player;
            this.channel = channel;
            this.terminal = terminal;
            this.dimension = dimension;
        }

        INetwork network() {
            return controller.getNetwork();
        }

        StorageReference storageRef() {
            return CraftStorageEndpoints.fromResolvedNetwork(network()).session().reference();
        }

        void bind(BlockPos relPos, String modTypePrefix, Block block) {
            BlockPos abs = test.absolutePos(relPos);
            String blockKey = modTypePrefix + "||" + block.getDescriptionId();
            String blockId = ForgeRegistries.BLOCKS.getKey(block).toString();
            test.assertTrue(BindingStorage.addBinding(player.server, terminal, dimension, abs,
                    blockKey, blockId, new ItemStack(block), player.getUUID()),
                    "应登记真实机械动力机器绑定: " + blockKey + " @ " + abs);
            boundPositions.add(abs);
        }

        void putItem(ItemStack stack) {
            test.assertTrue(network().insertItem(stack.copy(), stack.getCount(), Action.PERFORM).isEmpty(),
                    "应向 RS 物品盘存入材料: " + stack);
        }

        void putItem(Item item, int count) {
            putItem(new ItemStack(item, count));
        }

        void putFluid(FluidStack fluid) {
            test.assertTrue(network().insertFluid(fluid.copy(), fluid.getAmount(), Action.PERFORM).isEmpty(),
                    "应向 RS 流体盘存入流体: " + fluid.getFluid() + " x" + fluid.getAmount());
        }

        int itemCount(Item item) {
            return network().getItemStorageCache().getList().getCount(new ItemStack(item));
        }

        int itemCountExact(ItemStack stack) {
            return network().getItemStorageCache().getList().getCount(stack);
        }

        int fluidAmount(Fluid fluid) {
            return network().getFluidStorageCache().getList().getCount(new FluidStack(fluid, 1));
        }

        int fluidAmountExact(FluidStack stack) {
            return network().getFluidStorageCache().getList().getCount(stack);
        }

        void cleanup() {
            AsyncCraftManager.getInstance().cancelAllForPlayer(player.getUUID(), "gametest_cleanup");
            for (BlockPos abs : boundPositions) {
                BindingStorage.removeBinding(player.server, terminal, dimension, abs);
            }
            boundPositions.clear();
            test.getLevel().getServer().getPlayerList().remove(player);
            channel.finishAndReleaseAll();
        }
    }

    static Session createSession(GameTestHelper test, String playerName, BlockPos controllerRel, BlockPos driveRel) {
        test.setBlock(controllerRel, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        test.setBlock(driveRel, RSBlocks.DISK_DRIVE.get());
        var controller = (ControllerBlockEntity) test.getBlockEntity(controllerRel);
        var drive = (DiskDriveBlockEntity) test.getBlockEntity(driveRel);

        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), playerName));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        test.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player);
        BlockPos absCtrl = test.absolutePos(controllerRel);
        player.moveTo(absCtrl.getX() + 0.5, absCtrl.getY() + 1.0, absCtrl.getZ() + 0.5, 0, 0);

        ResourceLocation dimension = test.getLevel().dimension().location();
        ItemStack terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
        var tag = terminal.getOrCreateTag();
        tag.putString("Dimension", dimension.toString());
        tag.putInt("NodeX", absCtrl.getX());
        tag.putInt("NodeY", absCtrl.getY());
        tag.putInt("NodeZ", absCtrl.getZ());
        player.getInventory().setItem(0, terminal);

        ItemStack itemDisk = new ItemStack(RSItems.ITEM_STORAGE_DISKS.get(ItemStorageType.SIXTY_FOUR_K).get());
        itemDisk.getItem().inventoryTick(itemDisk, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(0, itemDisk, false).isEmpty(), "应装入 64k 物品盘");

        ItemStack fluidDisk = new ItemStack(RSItems.FLUID_STORAGE_DISKS.get(FluidStorageType.SIXTY_FOUR_K).get());
        fluidDisk.getItem().inventoryTick(fluidDisk, test.getLevel(), player, 0, false);
        test.assertTrue(drive.getNode().getDisks().insertItem(1, fluidDisk, false).isEmpty(), "应装入 64k 流体盘");

        return new Session(test, controller, drive, player, channel, terminal, dimension);
    }

    static CreativeMotorBlockEntity placeMotor(GameTestHelper test, BlockPos relPos, Direction facing, int rpm) {
        BlockState state = AllBlocks.CREATIVE_MOTOR.getDefaultState()
                .setValue(DirectionalKineticBlock.FACING, facing);
        test.setBlock(relPos, state);
        var motor = (CreativeMotorBlockEntity) test.getBlockEntity(relPos);
        motor.generatedSpeed.setValue(rpm);
        return motor;
    }

    static void placeKindledBurner(GameTestHelper test, BlockPos relPos) {
        BlockState state = AllBlocks.BLAZE_BURNER.getDefaultState()
                .setValue(BlazeBurnerBlock.HEAT_LEVEL, BlazeBurnerBlock.HeatLevel.KINDLED);
        test.setBlock(relPos, state);
        BlockPos abs = test.absolutePos(relPos);
        // 通过真实燃料喂食（创造烈焰蛋糕）让燃烧室方块实体进入持久燃烧态，防止 tick 重置回 SMOULDERING。
        BlazeBurnerBlock.tryInsert(state, test.getLevel(), abs,
                new ItemStack(AllItems.CREATIVE_BLAZE_CAKE.get()), false, false, false);
    }

    static CraftRequestCoordinator.Request request(ResourceLocation recipeId, boolean preview,
                                                   long previewId, int repeatCount, StorageReference storage,
                                                   ItemStack baseItem, ItemStack targetOutput) {
        return new CraftRequestCoordinator.Request(
                recipeId, preview, Map.of(), null, null, repeatCount,
                false, baseItem, targetOutput == null ? ItemStack.EMPTY : targetOutput,
                preview ? previewId : previewId + 1,
                preview ? 0 : previewId,
                OutputDestination.RS_NETWORK, storage, false,
                MachineSelectionMode.AUTO, Map.of(), PlanningPreferences.empty());
    }

    static void waitReadyThen(Session session, Runnable action) {
        // 错开与原版同步备料 GameTest（tick 60）重叠启动的峰值，避免并发大规划拉长单 tick 窗口。
        session.test.startSequence()
                .thenIdle(90)
                .thenWaitUntil(() -> session.test.assertTrue(
                        RecipeIndex.isReady(session.test.getLevel())
                                && session.controller.getNetwork().canRun()
                                && session.drive.getNode().getNetwork() == session.controller.getNetwork(),
                        "RS 网络与配方目录应就绪"))
                .thenExecute(action);
    }

    static void previewAndConfirm(Session session, ResourceLocation recipeId, int repeatCount,
                                  ItemStack baseItem, ItemStack targetOutput,
                                  Consumer<PlanCache.PublishedPlan> onPublished,
                                  Runnable afterConfirm) {
        long previewId = nextRequestId();
        StorageReference storage = session.storageRef();
        CraftRequestCoordinator.accept(session.player,
                request(recipeId, true, previewId, repeatCount, storage, baseItem, targetOutput), false);
        session.test.startSequence()
                .thenWaitUntil(() -> {
                    var published = CraftPlanningRuntime.publishedPlan(session.player.getUUID(), previewId);
                    session.test.assertTrue(published != null, "应发布合成预览: " + recipeId);
                })
                .thenExecute(() -> {
                    var published = CraftPlanningRuntime.publishedPlan(session.player.getUUID(), previewId);
                    session.test.assertTrue(published.plan().canConfirmExecution(),
                            "预览必须可确认执行 (" + recipeId + "): " + published.plan().outcome());
                    if (onPublished != null) {
                        onPublished.accept(published);
                    }
                    CraftRequestCoordinator.accept(session.player,
                            request(recipeId, false, previewId, repeatCount, storage, baseItem, targetOutput), false);
                    if (afterConfirm != null) {
                        afterConfirm.run();
                    }
                });
    }
}
