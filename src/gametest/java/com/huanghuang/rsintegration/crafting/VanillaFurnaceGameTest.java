package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSICraftingMaterialSources;
import com.huanghuang.rsintegration.api.RSIPlanExtensions;
import com.huanghuang.rsintegration.api.consumer.ConsumerCraftabilityStatus;
import com.huanghuang.rsintegration.api.consumer.ConsumerDiagnosticCode;
import com.huanghuang.rsintegration.api.consumer.ConsumerExternalRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionOptions;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPage;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPageState;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionTicketId;
import com.huanghuang.rsintegration.api.consumer.ConsumerMachineSelector;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderState;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputDestination;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanningPreferences;
import com.huanghuang.rsintegration.api.consumer.ConsumerRecipeKey;
import com.huanghuang.rsintegration.api.consumer.ConsumerRequestAmount;
import com.huanghuang.rsintegration.api.consumer.ConsumerServiceState;
import com.huanghuang.rsintegration.api.consumer.ConsumerStorageSelector;
import com.huanghuang.rsintegration.api.consumer.RSICraftConsumerApi;
import com.huanghuang.rsintegration.api.diagnostic.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.batch.InputBufferPlan;
import com.huanghuang.rsintegration.crafting.batch.OperationStartContext;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.mods.vanilla.CookingMachineBatchDelegate;
import com.huanghuang.rsintegration.mods.vanilla.FurnaceOutputHook;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.RSBlocks;
import com.refinedmods.refinedstorage.RSItems;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.Connection;
import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.FurnaceBlockEntity;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

@GameTestHolder(RSIntegrationMod.MOD_ID)
@PrefixGameTestTemplate(false)
public final class VanillaFurnaceGameTest {
    @GameTest(template = "infinite_water")
    public static void rejectsLateFurnaceInputConflictBeforeTakingReservedMaterials(GameTestHelper test) {
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.FURNACE);
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(pos);
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSISlot"));
        var delegate = new CookingMachineBatchDelegate();
        var recipeId = ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot_from_smelting_raw_iron");
        test.assertTrue(delegate.validateAndInit(player, recipeId, test.getLevel().dimension().location(),
                test.absolutePos(pos)), "空炉应允许准入");
        var existing = new ItemStack(Items.RAW_GOLD, 2);
        var planned = new ItemStack(Items.RAW_IRON, 4);
        planned.getOrCreateTag().putString("rsi_test_variant", "A");
        var ledger = ExtractionLedger.external();
        player.getInventory().setItem(0, planned.copy());
        test.assertTrue(!ledger.reserveBoundSlotInput(planned, 4, null, player).isEmpty(), "必须能预留锁定的材料");
        test.assertTrue(ledger.commitToEndpoint(null, player), "必须能提交锁定材料");
        test.assertTrue(player.getInventory().getItem(0).isEmpty(), "预留提交时应把材料转入账本");
        furnace.setItem(0, existing.copy());
        var operation = OperationStartContext.chainReserved(player, ledger, delegate.materialPlan(),
                List.of(new OperationStartContext.ReservedMaterial("slot:0", planned)), InputBufferPlan.none());
        test.assertTrue(!delegate.start(operation),
                "准入后槽位变化必须拒绝发料");
        test.assertTrue(delegate.rejectedStartLeavesInputsUntouched(), "执行组应能按原来源退回预留输入");
        test.assertTrue(ItemStack.matches(existing, furnace.getItem(0)), "不得覆盖或混入炉内材料");
        test.assertTrue(furnace.getItem(2).isEmpty(), "未发料不能产生副作用");
        ledger.refundCommittedMaterials(List.of(planned), null, player);
        ledger.refundCommittedMaterials(List.of(planned), null, player);
        test.assertTrue(ItemStack.matches(planned, player.getInventory().getItem(0)), "精确材料应退还一次且保留 NBT");
        test.succeed();
    }

    @GameTest(template = "infinite_water")
    public static void boundInventoryInputCannotBeSubstitutedAfterReservation(GameTestHelper test) {
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIBound"));
        var planned = new ItemStack(Items.RAW_IRON, 4);
        planned.getOrCreateTag().putString("rsi_test_variant", "A");
        var replacement = planned.copy();
        replacement.getOrCreateTag().putString("rsi_test_variant", "B");
        player.getInventory().setItem(0, planned.copy());
        var ledger = ExtractionLedger.external();
        test.assertTrue(!ledger.reserveBoundSlotInput(planned, 4, null, player).isEmpty(), "必须能预留变体 A");
        player.getInventory().setItem(0, replacement.copy());
        test.assertTrue(!ledger.commitToEndpoint(null, player), "变体 B 不能兑现变体 A");
        test.assertTrue(ItemStack.matches(replacement, player.getInventory().getItem(0)), "变体 B 不得被扣取");
        test.succeed();
    }

    @GameTest(template = "infinite_water", timeoutTicks = 260)
    public static void receivesNativeFurnaceOutputInTheCookingTick(GameTestHelper test) {
        var pos = new BlockPos(1, 1, 1);
        test.setBlock(pos, Blocks.FURNACE);
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(pos);
        var hook = (FurnaceOutputHook) furnace;
        hook.rsi$setAfterCooking(() -> {
            var result = furnace.getItem(2);
            if (result.isEmpty()) return;
            test.assertTrue(result.is(Items.IRON_INGOT) && result.getCount() == 1, "应正好冶炼出一个铁锭");
            test.assertTrue(furnace.getItem(0).isEmpty(), "回调应发生在材料扣取之后");
            furnace.setItem(2, ItemStack.EMPTY);
            hook.rsi$setAfterCooking(null);
            test.succeed();
        });
        furnace.setItem(0, new ItemStack(Items.RAW_IRON));
        furnace.setItem(1, new ItemStack(Items.COAL));
    }

    @GameTest(template = "infinite_water", timeoutTicks = 780)
    public static void publicConsumerChecksSubmitsAndExpiresPlans(GameTestHelper test) {
        var api = RSICraftConsumerApi.get().orElseThrow();
        if (api.state() != ConsumerServiceState.READY) {
            test.runAfterDelay(1, () -> publicConsumerChecksSubmitsAndExpiresPlans(test));
            return;
        }
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIConsumer"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        var players = test.getLevel().getServer().getPlayerList();
        players.placeNewPlayer(connection, player);
        var position = test.absolutePos(new BlockPos(1, 1, 1));
        player.moveTo(position.getX(), position.getY(), position.getZ(), 0, 0);
        var consumer = ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "consumer_gametest");
        var stick = ResourceLocation.fromNamespaceAndPath("minecraft", "stick");
        var recipe = test.getLevel().getRecipeManager().byKey(stick).orElseThrow();
        var ingredient = recipe.getIngredients().stream().filter(input -> !input.isEmpty()).findFirst().orElseThrow();
        var locked = new ConsumerPlanningPreferences(Map.of(), Map.of(MaterialLocks.key(stick, ingredient),
                IntegrationResourceKey.item(new ItemStack(Items.OAK_PLANKS))), Set.of());
        var one = new ConsumerRequestAmount.Executions(1);
        var lockedRecipe = new ConsumerRecipeKey(stick, null, one, locked);
        var unrestricted = new ConsumerRecipeKey(stick, null, one, ConsumerPlanningPreferences.empty());
        var overLimit = new ConsumerRecipeKey(stick, null,
                new ConsumerRequestAmount.Executions(api.capabilities().maxRepeatCount() + 1), locked);
        player.getInventory().setItem(0, new ItemStack(Items.BIRCH_PLANKS, 2));
        player.getInventory().setItem(1, new ItemStack(Items.OAK_LOG));
        var request = new ConsumerInspectionRequest(consumer, new ConsumerInspectionRequestId(UUID.randomUUID()),
                List.of(lockedRecipe, unrestricted, overLimit), new ConsumerMachineSelector.AutomaticBound(),
                new ConsumerStorageSelector.PlayerInventoryOnly(), ConsumerOutputDestination.PLAYER_INVENTORY,
                new ConsumerInspectionOptions(3, true));
        var opened = api.openInspection(player, request);
        test.assertTrue(opened.successful(), "应打开检查会话：" + opened.diagnostics());
        var replayed = api.openInspection(player, request);
        test.assertTrue(replayed.idempotentReplay() && replayed.value().equals(opened.value()), "重复打开应返回原检查票据");
        var ticket = opened.value().ticketId();
        awaitConsumerPage(test, api, player, ticket, page -> {
            var plan = page.results().get(0);
            var expiring = page.results().get(1);
            var limited = page.results().get(2);
            test.assertTrue(plan.status() == ConsumerCraftabilityStatus.READY, "材料锁应允许从原木补造：" + plan);
            test.assertTrue(expiring.status() == ConsumerCraftabilityStatus.READY, "应保留第二份计划：" + expiring);
            test.assertTrue(limited.status() == ConsumerCraftabilityStatus.PLAN_LIMIT_REACHED
                    && limited.diagnostics().get(0).code() == IntegrationDiagnosticCode.UNKNOWN
                    && "typed execution count exceeds the server limit".equals(
                            limited.diagnostics().get(0).attributes().get("detail")),
                    "超执行数量应报告批量限制：" + limited);
            var order = new ConsumerOrderRequest(consumer, new ConsumerExternalRequestId(UUID.randomUUID()), plan.planId());
            var submitted = api.submit(player, order);
            test.assertTrue(submitted.successful(), "应提交执行图：" + submitted.diagnostics());
            var duplicate = api.submit(player, order);
            test.assertTrue(duplicate.idempotentReplay() && duplicate.value().orderId().equals(submitted.value().orderId()),
                    "重复提交必须返还原订单");
            var closed = api.closeInspection(player, ticket);
            test.assertTrue(closed.successful(), "应允许关闭检查会话");
            test.assertTrue(!api.nextInspectionPage(player, ticket).successful(), "关闭后不能再次取页");
            test.runAfterDelay(20, () -> {
                var status = api.status(player, consumer, submitted.value().orderId());
                test.assertTrue(status.successful() && status.value().state() == ConsumerOrderState.SUCCEEDED,
                        "订单应完成：" + status);
                test.assertTrue(player.getInventory().countItem(Items.STICK) == 4
                                && player.getInventory().countItem(Items.BIRCH_PLANKS) == 2
                                && player.getInventory().countItem(Items.OAK_LOG) == 0,
                        "只应从指定橡木原木补料一次，并保留白桦木板");
                var finished = api.cancel(player, consumer, submitted.value().orderId(),
                        new ConsumerExternalRequestId(UUID.randomUUID()));
                test.assertTrue(!finished.successful()
                                && finished.diagnostics().get(0).code() == ConsumerDiagnosticCode.ORDER_NOT_CANCELLABLE,
                        "已交付的订单不能取消：" + finished);
                assertConsumerMachineSlot(test, api, player, consumer);
                var missing = api.openInspection(player, new ConsumerInspectionRequest(consumer,
                        new ConsumerInspectionRequestId(UUID.randomUUID()),
                        List.of(new ConsumerRecipeKey(stick, null, new ConsumerRequestAmount.Executions(32), locked)),
                        request.machineSelector(), request.storageSelector(), request.outputDestination(),
                        new ConsumerInspectionOptions(1, true)));
                test.assertTrue(missing.successful(), "应接受缺料检查");
                awaitConsumerPage(test, api, player, missing.value().ticketId(), shortagePage -> {
                    var shortage = shortagePage.results().get(0);
                    test.assertTrue(shortage.status() == ConsumerCraftabilityStatus.MISSING_MATERIALS
                                    && !shortage.shortages().isEmpty(), "应保留缺料状态和材料明细：" + shortage);
                });
            });
            test.runAfterDelay(api.capabilities().planTtlTicks() + 5, () -> {
                var expired = api.submit(player, new ConsumerOrderRequest(consumer,
                        new ConsumerExternalRequestId(UUID.randomUUID()), expiring.planId()));
                test.assertTrue(!expired.successful()
                                && expired.diagnostics().get(0).code() == ConsumerDiagnosticCode.PLAN_EXPIRED,
                        "过期计划必须拒绝：" + expired);
                players.remove(player);
                channel.finishAndReleaseAll();
                test.succeed();
            });
        });
    }

    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void publicConsumerCancelsBoundFurnaceOrder(GameTestHelper test) {
        var api = RSICraftConsumerApi.get().orElseThrow();
        if (api.state() != ConsumerServiceState.READY) {
            test.runAfterDelay(1, () -> publicConsumerCancelsBoundFurnaceOrder(test));
            return;
        }
        var furnacePos = new BlockPos(1, 1, 1);
        var controllerPos = new BlockPos(2, 1, 1);
        test.setBlock(furnacePos, Blocks.FURNACE);
        test.setBlock(controllerPos, RSBlocks.CREATIVE_CONTROLLER.get(DyeColor.WHITE).get());
        var furnace = (FurnaceBlockEntity) test.getBlockEntity(furnacePos);
        furnace.setItem(1, new ItemStack(Items.COAL));
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSICancel"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        var players = test.getLevel().getServer().getPlayerList();
        players.placeNewPlayer(connection, player);
        var position = test.absolutePos(furnacePos);
        player.moveTo(position.getX(), position.getY(), position.getZ(), 0, 0);
        var dimension = test.getLevel().dimension().location();
        var controller = test.absolutePos(controllerPos);
        var terminal = new ItemStack(RSItems.CREATIVE_WIRELESS_GRID.get());
        var tag = terminal.getOrCreateTag();
        tag.putString("Dimension", dimension.toString());
        tag.putInt("NodeX", controller.getX());
        tag.putInt("NodeY", controller.getY());
        tag.putInt("NodeZ", controller.getZ());
        test.assertTrue(BindingStorage.addBinding(player.server, terminal, dimension, position,
                "vanilla_furnace||block.minecraft.furnace", "minecraft:furnace",
                new ItemStack(Blocks.FURNACE), player.getUUID()), "应登记真实熔炉绑定");
        var rawIron = new ItemStack(Items.RAW_IRON);
        rawIron.getOrCreateTag().putString("rsi_test_variant", "cancel");
        player.getInventory().setItem(0, rawIron.copy());
        player.getInventory().setItem(1, terminal);
        var consumer = ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "consumer_cancel_gametest");
        var recipe = new ConsumerRecipeKey(ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot_from_smelting_raw_iron"),
                null, new ConsumerRequestAmount.Executions(1), ConsumerPlanningPreferences.empty());
        test.runAfterDelay(20, () -> awaitConsumerPage(test, api, player,
                openPublicInspection(test, api, player, consumer, recipe), page -> {
            var plan = page.results().get(0);
            test.assertTrue(plan.status() == ConsumerCraftabilityStatus.READY, "待取消计划应可提交：" + plan);
            var submitted = api.submit(player, new ConsumerOrderRequest(consumer,
                    new ConsumerExternalRequestId(UUID.randomUUID()), plan.planId()));
            test.assertTrue(submitted.successful(), "应接受待取消订单：" + submitted);
            var id = submitted.value().orderId();
            test.startSequence().thenWaitUntil(() -> test.assertTrue(ItemStack.matches(rawIron, furnace.getItem(0)),
                    "取消前应确认带标签的原料已经发给熔炉"))
                    .thenExecute(() -> {
                        var requestId = new ConsumerExternalRequestId(UUID.randomUUID());
                        var cancelled = api.cancel(player, consumer, id, requestId);
                        test.assertTrue(cancelled.successful() && cancelled.value().state() == ConsumerOrderState.CANCELLED,
                                "运行中的熔炉订单应能取消：" + cancelled);
                        var replay = api.cancel(player, consumer, id, requestId);
                        test.assertTrue(replay.idempotentReplay() && replay.value().equals(cancelled.value()),
                                "重复取消必须返回原结果：" + replay);
                    }).thenIdle(10).thenExecute(() -> {
                        var status = api.status(player, consumer, id);
                        test.assertTrue(status.successful() && status.value().state() == ConsumerOrderState.CANCELLED
                                        && player.getInventory().countItem(Items.IRON_INGOT) == 0
                                        && player.getInventory().countItem(Items.RAW_IRON) == 1
                                        && ItemStack.matches(rawIron, player.getInventory().getItem(0))
                                        && furnace.getItem(0).isEmpty() && furnace.getItem(2).isEmpty(),
                                "取消应原样退还一份原料且不交付产物：" + status);
                        BindingStorage.removeBinding(player.server, terminal, dimension, position);
                        players.remove(player);
                        channel.finishAndReleaseAll();
                    }).thenSucceed();
        }));
    }

    private static void assertConsumerMachineSlot(GameTestHelper test, RSICraftConsumerApi api,
            FakePlayer player, ResourceLocation consumer) {
        var first = new ItemStack(Items.RAW_IRON);
        first.getOrCreateTag().putString("rsi_test_variant", "A");
        var second = new ItemStack(Items.RAW_IRON);
        second.getOrCreateTag().putString("rsi_test_variant", "B");
        player.getInventory().setItem(4, first);
        player.getInventory().setItem(5, second);
        var recipe = new ConsumerRecipeKey(ResourceLocation.fromNamespaceAndPath("minecraft", "iron_ingot_from_smelting_raw_iron"),
                null, new ConsumerRequestAmount.Executions(2), new ConsumerPlanningPreferences(
                        Map.of("minecraft:raw_iron", RecipeChoice.NO_RECIPE_ID), Map.of(), Set.of()));
        awaitConsumerPage(test, api, player, openPublicInspection(test, api, player, consumer, recipe), page -> {
            var result = page.results().get(0);
            test.assertTrue(result.status() == ConsumerCraftabilityStatus.MISSING_MATERIALS && result.planId() == null,
                    "两种 NBT 变体不能合并供应同一个炉槽：" + result);
            test.assertTrue(player.getInventory().countItem(Items.RAW_IRON) == 2, "检查不能扣料");
        });
    }

    @GameTest(template = "infinite_water", timeoutTicks = 400)
    public static void publicConsumerSharesExternalBudgetAndRevalidatesQuote(GameTestHelper test) {
        var api = RSICraftConsumerApi.get().orElseThrow();
        if (api.state() != ConsumerServiceState.READY) {
            test.runAfterDelay(1, () -> publicConsumerSharesExternalBudgetAndRevalidatesQuote(test));
            return;
        }
        var player = new FakePlayer(test.getLevel(), new GameProfile(UUID.randomUUID(), "RSIQuote"));
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        connection.setProtocol(ConnectionProtocol.PLAY);
        var players = test.getLevel().getServer().getPlayerList();
        players.placeNewPlayer(connection, player);
        var consumer = ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "consumer_quote_gametest");
        var pool = ResourceLocation.fromNamespaceAndPath(RSIntegrationMod.MOD_ID, "consumer_quote_pool");
        var recipe = new ConsumerRecipeKey(ResourceLocation.fromNamespaceAndPath("minecraft", "iron_pickaxe"), null,
                new ConsumerRequestAmount.Executions(1), new ConsumerPlanningPreferences(
                        Map.of("minecraft:iron_ingot", RecipeChoice.NO_RECIPE_ID, "minecraft:stick", RecipeChoice.NO_RECIPE_ID),
                        Map.of(), Set.of()));
        var budget = new AtomicInteger(4);
        var price = new AtomicInteger(1);
        var reserves = new AtomicInteger();
        test.assertTrue(RSICraftingMaterialSources.register(consumer, RSIPlanExtensions.Source.INVENTORY,
                new RSICraftingMaterialSources.Source() {
                    @Override
                    public RSICraftingMaterialSources.Snapshot snapshot(RSICraftingMaterialSources.Context context) {
                        if (context.player() != player) return RSICraftingMaterialSources.Snapshot.EMPTY;
                        var cost = BigInteger.valueOf(price.get());
                        return new RSICraftingMaterialSources.Snapshot(Map.of(pool, BigInteger.valueOf(budget.get())),
                                List.of(new RSICraftingMaterialSources.Offer(new ItemStack(Items.IRON_INGOT), 8, pool, cost),
                                        new RSICraftingMaterialSources.Offer(new ItemStack(Items.STICK), 8, pool, cost)));
                    }

                    @Override
                    public Optional<RSICraftingMaterialSources.Reservation> reserve(RSICraftingMaterialSources.Context context,
                            RSICraftingMaterialSources.Allocation requested, List<RSICraftingMaterialSources.Allocation> earlier) {
                        reserves.incrementAndGet();
                        return Optional.empty();
                    }
                }), "应注册测试报价来源");
        awaitConsumerPage(test, api, player, openPublicInspection(test, api, player, consumer, recipe), shortage -> {
            test.assertTrue(shortage.results().get(0).status() == ConsumerCraftabilityStatus.MISSING_MATERIALS,
                    "铁锭和木棍共用余额 4，不足以支付总价 5：" + shortage.results());
            budget.set(5);
            awaitConsumerPage(test, api, player, openPublicInspection(test, api, player, consumer, recipe), ready -> {
                var plan = ready.results().get(0);
                test.assertTrue(plan.status() == ConsumerCraftabilityStatus.READY, "共用余额 5 应恰好可用：" + plan);
                budget.set(20);
                price.set(2);
                var submission = api.submit(player, new ConsumerOrderRequest(consumer,
                        new ConsumerExternalRequestId(UUID.randomUUID()), plan.planId()));
                test.assertTrue(!submission.successful()
                                && submission.diagnostics().get(0).code() == ConsumerDiagnosticCode.PLAN_STALE
                                && submission.diagnostics().get(0).detail().endsWith(": QUOTE_CHANGED")
                                && reserves.get() == 0,
                        "即使新额度足够，重报价也应在预留前拒绝：" + submission);
                players.remove(player);
                channel.finishAndReleaseAll();
                test.succeed();
            });
        });
    }

    private static ConsumerInspectionTicketId openPublicInspection(GameTestHelper test, RSICraftConsumerApi api,
            FakePlayer player, ResourceLocation consumer, ConsumerRecipeKey recipe) {
        var request = new ConsumerInspectionRequest(consumer, new ConsumerInspectionRequestId(UUID.randomUUID()),
                List.of(recipe), new ConsumerMachineSelector.AutomaticBound(),
                new ConsumerStorageSelector.PlayerInventoryOnly(), ConsumerOutputDestination.PLAYER_INVENTORY,
                new ConsumerInspectionOptions(1, true));
        var result = api.openInspection(player, request);
        test.assertTrue(result.successful(), "应打开公开检查：" + result.diagnostics());
        return result.value().ticketId();
    }

    private static void awaitConsumerPage(GameTestHelper test, RSICraftConsumerApi api, FakePlayer player,
                                          ConsumerInspectionTicketId ticket, Consumer<ConsumerInspectionPage> callback) {
        var result = api.nextInspectionPage(player, ticket);
        test.assertTrue(result.successful(), "检查分页失败：" + result.diagnostics());
        if (result.value().state() == ConsumerInspectionPageState.COMPLETE) {
            callback.accept(result.value());
        } else {
            test.runAfterDelay(1, () -> awaitConsumerPage(test, api, player, ticket, callback));
        }
    }

}
