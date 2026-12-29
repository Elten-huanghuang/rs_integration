package com.huanghuang.rsintegration.feature.foodorder;

import com.huanghuang.rsintegration.api.consumer.ConsumerCraftability;
import com.huanghuang.rsintegration.api.consumer.ConsumerCraftabilityStatus;
import com.huanghuang.rsintegration.api.consumer.ConsumerDiagnostic;
import com.huanghuang.rsintegration.api.consumer.ConsumerDiagnosticCode;
import com.huanghuang.rsintegration.api.consumer.ConsumerExternalRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionOptions;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPage;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionPageState;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionRequestId;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionTicket;
import com.huanghuang.rsintegration.api.consumer.ConsumerInspectionTicketId;
import com.huanghuang.rsintegration.api.consumer.ConsumerMachineSelector;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderId;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderReceipt;
import com.huanghuang.rsintegration.api.consumer.ConsumerOrderRequest;
import com.huanghuang.rsintegration.api.consumer.ConsumerOutputDestination;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanId;
import com.huanghuang.rsintegration.api.consumer.ConsumerPlanningPreferences;
import com.huanghuang.rsintegration.api.consumer.ConsumerRecipeKey;
import com.huanghuang.rsintegration.api.consumer.ConsumerRequestAmount;
import com.huanghuang.rsintegration.api.consumer.ConsumerResult;
import com.huanghuang.rsintegration.api.consumer.ConsumerServiceState;
import com.huanghuang.rsintegration.api.consumer.ConsumerStorageOption;
import com.huanghuang.rsintegration.api.consumer.ConsumerStorageSelector;
import com.huanghuang.rsintegration.api.consumer.RSICraftConsumerApi;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.feature.autoeat.DiversityEligibility;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderEntry;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderKind;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderResultPacket;
import com.huanghuang.rsintegration.feature.foodorder.model.FoodOrderSnapshot;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.SharedText;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.annotation.Nullable;

/**
 * 服务端下单状态机。
 *
 * <p>全部下单保留完整候选队列，分批预检并逐单提交；前一批执行结束后，再以新库存
 * 继续下一批。批次大小与并发限制只影响推进速度，不截断食物总数。
 * 所有 Consumer API 调用都在服务端主线程，每个玩家同一时间只允许一个点餐任务。</p>
 */
public final class FoodOrderService {

    private static final ResourceLocation CONSUMER_ID =
            new ResourceLocation(RsiCore.MOD_ID, "food_order");

    private static final Map<UUID, Job> JOBS = new HashMap<>();
    private static final PlayerRateLimiter ORDER_RATE_LIMITER = new PlayerRateLimiter();

    private FoodOrderService() {}

    public static boolean holding(ServerPlayer player) {
        return FoodOrderListService.holding(player);
    }

    public static void submit(ServerPlayer player, ItemStack target, boolean all,
                              @Nullable ResourceLocation recipeId, long epoch) {
        try {
            submitInternal(player, target, all, recipeId, epoch);
        } catch (Throwable throwable) {
            // 网络线程只负责转交；这里兜底，保证异常时客户端不会一直停在“准备中”。
            RsiCore.LOGGER.error("[RSI-FoodOrder] 下单请求异常", throwable);
            sendFailure(player, "rsi.food_order.error.failed", "");
        }
    }

    private static void submitInternal(ServerPlayer player, ItemStack target, boolean all,
                                       @Nullable ResourceLocation recipeId, long epoch) {
        if (!RSIntegrationConfig.ENABLE_FOOD_ORDER.get()) {
            sendFailure(player, "rsi.food_order.error.disabled", "");
            return;
        }
        if (!holding(player) || player.hasDisconnected()) {
            return;
        }
        if (JOBS.containsKey(player.getUUID())) {
            sendFailure(player, "rsi.food_order.error.busy", "");
            return;
        }
        long now = player.serverLevel().getGameTime();
        int cooldown = Math.max(0, RSIntegrationConfig.FOOD_ORDER_ORDER_COOLDOWN_TICKS.get());
        if (ORDER_RATE_LIMITER.isRateLimited(player.getUUID(), now, cooldown)) {
            return;
        }

        FoodOrderSnapshot snapshot = FoodOrderListService.cached(player);
        if (snapshot == null) {
            snapshot = FoodOrderListService.snapshot(player, true);
        }
        if (snapshot.indexing()) {
            sendFailure(player, "rsi.food_order.error.indexing", "");
            return;
        }
        if (!all && !target.isEmpty()) {
            for (var entry : snapshot.entries()) {
                if (entry.stack().getItem() != target.getItem()) continue;
                if (entry.kind() == FoodOrderKind.NORECIPE) {
                    var stock = FoodOrderStock.takeOne(player, entry.stack(),
                            () -> FoodOrderListService.resolveEndpoint(player));
                    if (stock.delivered()) {
                        send(player, new FoodOrderResultPacket(FoodOrderResultPacket.SUCCESS, 1, 0, stock.key, ""));
                    } else sendFailure(player, stock.key, "");
                    return;
                }
                if (entry.kind() == FoodOrderKind.NO_MACHINE) {
                    sendFailure(player, entry.kind().detailKey(), "");
                    return;
                }
            }
        }
        Optional<RSICraftConsumerApi> maybeApi = RSICraftConsumerApi.get();
        if (maybeApi.isEmpty()) {
            sendFailure(player, "rsi.food_order.error.unavailable", "");
            return;
        }
        RSICraftConsumerApi api = maybeApi.get();
        if (api.state() == ConsumerServiceState.INDEXING) {
            sendFailure(player, "rsi.food_order.error.indexing", "");
            return;
        }
        if (api.state() != ConsumerServiceState.READY) {
            sendFailure(player, "rsi.food_order.error.service", api.state().name());
            return;
        }

        List<FoodOrderEntry> selected = selectEntries(snapshot, target, all, recipeId);
        if (selected.isEmpty()) {
            // 列表尚在分批计算时，没有候选不代表没有可下单的食物。
            sendFailure(player, snapshot.partial() ? "rsi.food_order.loading"
                    : all ? "rsi.food_order.error.nothing" : "rsi.food_order.error.notarget", "");
            return;
        }

        List<ConsumerRecipeKey> keys = new ArrayList<>(selected.size());
        Map<ResourceLocation, Item> targets = new HashMap<>();
        for (FoodOrderEntry entry : selected) {
            if (entry.recipeId() == null || !DiversityEligibility.counts(entry.stack().getItem())
                    || targets.putIfAbsent(entry.recipeId(), entry.stack().getItem()) != null) {
                // 同一条配方可能对应多个展示条目；Consumer 检查会话要求 recipeId 唯一。
                continue;
            }
            keys.add(new ConsumerRecipeKey(entry.recipeId(), null,
                    new ConsumerRequestAmount.Executions(1),
                    ConsumerPlanningPreferences.empty()));
        }
        if (keys.isEmpty()) {
            sendFailure(player, "rsi.food_order.error.notarget", "");
            return;
        }

        Job job = new Job(player.getUUID(), keys, targets, now);
        JOBS.put(player.getUUID(), job);
        // 真正的 openInspection 放到服务端 tick 里串行执行，避免玩家点击瞬间同步 capture。
        send(player, FoodOrderResultPacket.queued(keys.size()));
        RsiCore.LOGGER.debug(
                "[RSI-FoodOrder] 玩家 {} 开始下单：{} 道菜（epoch={}）",
                player.getGameProfile().getName(), keys.size(), epoch);
    }

    static void eaten(ServerPlayer player, Item food) {
        Job job = JOBS.get(player.getUUID());
        if (job != null && RSIntegrationConfig.FOOD_ORDER_SKIP_EATEN.get()) job.eaten.add(food);
    }

    public static void tick(MinecraftServer server) {
        if (JOBS.isEmpty()) {
            return;
        }
        long now = server.overworld().getGameTime();
        int interval = Math.max(1, RSIntegrationConfig.FOOD_ORDER_ORDER_INTERVAL_TICKS.get());
        int timeout = Math.max(20, RSIntegrationConfig.FOOD_ORDER_SESSION_TIMEOUT_TICKS.get());
        boolean stepped = false;
        for (Job job : new ArrayList<>(JOBS.values())) {
            if (JOBS.get(job.playerId) != job) {
                continue;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(job.playerId);
            if (player == null || player.hasDisconnected()) {
                JOBS.remove(job.playerId);
                continue;
            }
            if (now - job.lastProgressAt > timeout + (long) job.plans.size() * interval) {
                // 超时也要关闭检查会话，避免 plan 占着容量直到 TTL 过期。
                finish(job, player, RSICraftConsumerApi.get().orElse(null));
                sendFailure(player, "rsi.food_order.error.timeout", "");
                continue;
            }
            Optional<RSICraftConsumerApi> maybeApi = RSICraftConsumerApi.get();
            if (maybeApi.isEmpty()) {
                finish(job, player, null);
                sendFailure(player, "rsi.food_order.error.unavailable", "");
                continue;
            }
            if (job.stage == Stage.START) {
                // 排队的下单优先启动，且不受 orderIntervalTicks 限制。
                if (stepped) {
                    continue;
                }
                stepped = true;
                job.lastStep = now;
                try {
                    start(player, job, maybeApi.get());
                } catch (Throwable throwable) {
                    RsiCore.LOGGER.warn(
                            "[RSI-FoodOrder] 创建检查会话异常，已取消本次任务", throwable);
                    finish(job, player, maybeApi.get());
                    sendFailure(player, "rsi.food_order.error.failed", "INTERNAL_ERROR");
                }
                continue;
            }
            if (stepped || now - job.lastStep < interval) {
                continue;
            }
            stepped = true;
            job.lastStep = now;
            try {
                step(player, job, maybeApi.get());
            } catch (Throwable throwable) {
                RsiCore.LOGGER.warn(
                        "[RSI-FoodOrder] 下单步骤异常，已取消本次任务", throwable);
                finish(job, player, maybeApi.get());
                sendFailure(player, "rsi.food_order.error.failed", "INTERNAL_ERROR");
            }
        }
    }

    public static void clearPlayer(ServerPlayer player) {
        if (player == null) {
            return;
        }
        Job job = JOBS.remove(player.getUUID());
        ORDER_RATE_LIMITER.remove(player.getUUID());
        if (job != null) {
            finish(job, player, RSICraftConsumerApi.get().orElse(null));
        }
    }

    public static void clearPlayer(UUID playerId) {
        Job job = JOBS.remove(playerId);
        ORDER_RATE_LIMITER.remove(playerId);
        if (job != null) {
            job.plans.clear();
        }
    }

    public static void clear() {
        JOBS.clear();
        ORDER_RATE_LIMITER.clear();
    }

    private static void start(ServerPlayer player, Job job, RSICraftConsumerApi api) {
        var limits = api.capabilities();
        int batchSize = Math.max(1, Math.min(
                RSIntegrationConfig.FOOD_ORDER_MAX_ORDERS_PER_BATCH.get(),
                Math.min(limits.maxOrdersPerBatch(), Math.min(limits.maxRecipesPerSession(),
                        limits.maxConcurrentOrdersPerPlayer()))));
        List<ConsumerRecipeKey> batch = new ArrayList<>(batchSize);
        while (!job.pending.isEmpty() && batch.size() < batchSize) {
            batch.add(job.pending.removeFirst());
        }
        int pageSize = Math.min(batch.size(),
                Math.max(1, Math.min(api.capabilities().maxPageSize(), 64)));
        ConsumerInspectionRequest request = new ConsumerInspectionRequest(
                CONSUMER_ID,
                new ConsumerInspectionRequestId(UUID.randomUUID()),
                batch,
                new ConsumerMachineSelector.AutomaticBound(),
                new ConsumerStorageSelector.Default(),
                outputDestination(player, api),
                new ConsumerInspectionOptions(pageSize, false));
        ConsumerResult<ConsumerInspectionTicket> opened = api.openInspection(player, request);
        if (!opened.successful() || opened.value() == null) {
            finish(job, player, null);
            failWithDiagnostics(player, opened.diagnostics(), "rsi.food_order.error.failed");
            return;
        }
        job.ticket = opened.value().ticketId();
        job.stage = Stage.POLL;
        if (!job.capacityWait) {
            job.lastProgressAt = player.serverLevel().getGameTime();
        }
        if (!job.started) {
            job.started = true;
            send(player, FoodOrderResultPacket.started(job.keys.size()));
        }
    }

    private static void step(ServerPlayer player, Job job, RSICraftConsumerApi api) {
        if (job.stage == Stage.WAIT_ORDERS) {
            if (!job.activeOrders.isEmpty()) {
                ConsumerOrderId orderId = job.activeOrders.removeFirst();
                var status = api.status(player, CONSUMER_ID, orderId);
                if (!status.successful() || status.value() == null || !status.value().terminal()) {
                    job.activeOrders.addLast(orderId);
                }
                if (status.successful()) {
                    // 正常运行的机器可能耗时很长；仍能查询到订单就继续等待，不用总队列时长截断。
                    job.lastProgressAt = player.serverLevel().getGameTime();
                }
            }
            if (job.activeOrders.isEmpty()
                    && player.serverLevel().getGameTime() >= job.retryAt) {
                job.stage = Stage.START;
            }
            return;
        }
        if (job.stage == Stage.POLL) {
            ConsumerResult<ConsumerInspectionPage> pageResult =
                    api.nextInspectionPage(player, job.ticket);
            if (!pageResult.successful() || pageResult.value() == null) {
                failJob(player, job, pageResult.diagnostics());
                return;
            }
            ConsumerInspectionPage page = pageResult.value();
            if (page.state() == ConsumerInspectionPageState.COMPLETE) {
                for (ConsumerCraftability craftability : page.results()) {
                    if (craftability.canSubmit() && craftability.planId() != null) {
                        job.plans.addLast(new PlannedOrder(craftability.recipe(), craftability.planId()));
                    } else {
                        job.machineUnavailable |= craftability.status() == ConsumerCraftabilityStatus.MACHINE_UNAVAILABLE;
                        job.skipped++;
                        job.lastProgressAt = player.serverLevel().getGameTime();
                    }
                }
            }
            if (page.complete()) {
                closeInspection(job, player, api);
                job.stage = Stage.SUBMIT;
            }
            if (page.state() == ConsumerInspectionPageState.COMPLETE && !job.capacityWait) {
                job.lastProgressAt = player.serverLevel().getGameTime();
            }
            return;
        }

        if (job.plans.isEmpty()) {
            nextBatchOrFinish(job, player, api);
            return;
        }

        // 逐单提交：每 orderIntervalTicks 只提交一个 plan，避免整批在同一 tick 同时开链。
        PlannedOrder planned = job.plans.getFirst();
        ConsumerPlanId planId = planned.planId();
        Item target = job.targets.get(planned.recipe().recipeId());
        if (job.eaten.contains(target) || !DiversityEligibility.counts(target)) {
            api.discardPlan(player, CONSUMER_ID, planId);
            job.plans.removeFirst();
            job.skipped++;
            job.lastProgressAt = player.serverLevel().getGameTime();
            return;
        }
        ConsumerOrderRequest order = new ConsumerOrderRequest(CONSUMER_ID,
                new ConsumerExternalRequestId(UUID.randomUUID()), planId);
        ConsumerResult<ConsumerOrderReceipt> submitted = api.submit(player, order);
        if (!submitted.successful() && submitted.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.code() == ConsumerDiagnosticCode.ORDER_LIMIT_REACHED)) {
            // 并发满了，等有名额后用新库存重新预检。
            requeuePlans(job, player, api);
            job.capacityWait = true;
            job.retryAt = player.serverLevel().getGameTime() + 20L;
            waitForOrders(job, player);
            return;
        }
        if (!submitted.successful() && submitted.diagnostics().stream()
                .anyMatch(diagnostic -> diagnostic.retryable()
                        && diagnostic.code() == ConsumerDiagnosticCode.PLAN_STALE)
                && job.lastReplanAtAccepted.getOrDefault(planned.recipe(), -1) != job.success) {
            // 前单可能还持有材料或工具。结算后重新选料；没有新订单获接时只重排一次。
            job.lastReplanAtAccepted.put(planned.recipe(), job.success);
            requeuePlans(job, player, api);
            job.capacityWait = false;
            job.lastProgressAt = player.serverLevel().getGameTime();
            job.retryAt = job.lastProgressAt;
            waitForOrders(job, player);
            return;
        }
        job.plans.removeFirst();
        job.capacityWait = false;
        job.lastProgressAt = player.serverLevel().getGameTime();
        job.submitted++;
        if (submitted.successful()) {
            job.success++;
            job.activeOrders.addLast(submitted.value().orderId());
        } else {
            job.machineUnavailable |= submitted.diagnostics().stream()
                    .anyMatch(d -> d.code() == ConsumerDiagnosticCode.MACHINE_UNAVAILABLE);
            api.discardPlan(player, CONSUMER_ID, planId);
            job.skipped++;
        }
        RsiCore.LOGGER.debug("[RSI-FoodOrder] 提交第 {}/{} 单：{}",
                job.submitted, job.keys.size(), planId);
        if (!job.plans.isEmpty()) {
            return;
        }

        nextBatchOrFinish(job, player, api);
    }

    private static void requeuePlans(Job job, ServerPlayer player, RSICraftConsumerApi api) {
        while (!job.plans.isEmpty()) {
            PlannedOrder remaining = job.plans.removeLast();
            job.pending.addFirst(remaining.recipe());
            api.discardPlan(player, CONSUMER_ID, remaining.planId());
        }
    }

    private static void nextBatchOrFinish(Job job, ServerPlayer player, RSICraftConsumerApi api) {
        if (!job.pending.isEmpty()) {
            waitForOrders(job, player);
            return;
        }
        finish(job, player, api);
        int success = job.success;
        int skipped = job.skipped;
        if (success <= 0) {
            sendFailure(player, job.machineUnavailable ? "rsi.machine.none_available" : "rsi.food_order.error.failed", "");
        } else if (skipped > 0) {
            send(player, FoodOrderResultPacket.partial(success, skipped));
        } else {
            send(player, FoodOrderResultPacket.success(success));
        }
    }

    private static void waitForOrders(Job job, ServerPlayer player) {
        job.stage = Stage.WAIT_ORDERS;
        send(player, FoodOrderResultPacket.waiting(job.pending.size()));
    }

    private static List<FoodOrderEntry> selectEntries(FoodOrderSnapshot snapshot,
                                                      ItemStack target,
                                                      boolean all,
                                                      @Nullable ResourceLocation recipeId) {
        if (all) {
            List<FoodOrderEntry> result = new ArrayList<>();
            for (FoodOrderEntry entry : snapshot.entries()) {
                if (entry.orderable()) {
                    result.add(entry);
                }
            }
            return result;
        }
        if (target.isEmpty()) {
            return List.of();
        }
        FoodOrderEntry fallback = null;
        for (FoodOrderEntry entry : snapshot.entries()) {
            if (!entry.orderable()) {
                continue;
            }
            if (entry.stack().getItem() != target.getItem()) {
                continue;
            }
            // 同一食物可能有多条配方，优先按客户端点中的那一条下单。
            if (recipeId != null && recipeId.equals(entry.recipeId())) {
                return List.of(entry);
            }
            if (fallback == null) {
                fallback = entry;
            }
        }
        return fallback == null ? List.of() : List.of(fallback);
    }

    private static ConsumerOutputDestination outputDestination(ServerPlayer player,
                                                               RSICraftConsumerApi api) {
        try {
            ConsumerResult<List<ConsumerStorageOption>> options = api.storageOptions(player);
            if (options.successful() && options.value() != null
                    && options.value().stream().anyMatch(option -> !option.playerInventoryIncluded())) {
                return ConsumerOutputDestination.RS_NETWORK;
            }
        } catch (Throwable throwable) {
            RsiCore.LOGGER.debug("[RSI-FoodOrder] 读取存储选项失败，回退到玩家背包输出", throwable);
        }
        return ConsumerOutputDestination.PLAYER_INVENTORY;
    }

    private static void failJob(ServerPlayer player, Job job,
                                List<ConsumerDiagnostic> diagnostics) {
        finish(job, player, RSICraftConsumerApi.get().orElse(null));
        failWithDiagnostics(player, diagnostics, "rsi.food_order.error.failed");
    }

    private static void failWithDiagnostics(ServerPlayer player,
                                            List<ConsumerDiagnostic> diagnostics,
                                            String fallbackKey) {
        ConsumerDiagnosticCode code = diagnostics == null || diagnostics.isEmpty()
                ? null : diagnostics.get(0).code();
        String key = fallbackKey;
        if (code == ConsumerDiagnosticCode.CATALOG_NOT_READY) {
            key = "rsi.food_order.error.indexing";
        } else if (code == ConsumerDiagnosticCode.MACHINE_UNAVAILABLE) {
            key = "rsi.machine.none_available";
        } else if (code == ConsumerDiagnosticCode.STORAGE_UNAVAILABLE) {
            key = SharedText.STORAGE_NETWORK_UNAVAILABLE.key();
        } else if (code == ConsumerDiagnosticCode.PLAN_LIMIT_REACHED) {
            key = "rsi.food_order.error.plan_limit";
        } else if (code == ConsumerDiagnosticCode.OUTPUT_UNAVAILABLE) {
            key = "rsi.food_order.error.output";
        }
        sendFailure(player, key, code == null ? "" : code.name());
    }

    private static void finish(Job job, ServerPlayer player,
                               @Nullable RSICraftConsumerApi api) {
        JOBS.remove(job.playerId);
        if (api != null && !player.hasDisconnected()) {
            for (PlannedOrder planned : job.plans) {
                try {
                    api.discardPlan(player, CONSUMER_ID, planned.planId());
                } catch (RuntimeException | LinkageError failure) {
                    RsiCore.LOGGER.debug("[RSI-FoodOrder] 释放未提交的计划失败，等待过期清理", failure);
                }
            }
        }
        job.plans.clear();
        closeInspection(job, player, api);
    }

    private static void closeInspection(Job job, ServerPlayer player,
                                         @Nullable RSICraftConsumerApi api) {
        if (api != null && job.ticket != null && !player.hasDisconnected()) {
            try {
                api.closeInspection(player, job.ticket);
            } catch (Throwable throwable) {
                RsiCore.LOGGER.debug(
                        "[RSI-FoodOrder] 关闭检查会话失败，忽略", throwable);
            }
        }
        job.ticket = null;
    }

    private static void sendFailure(ServerPlayer player, String key, String detail) {
        if (player == null || player.hasDisconnected()) {
            return;
        }
        send(player, FoodOrderResultPacket.failed(key, detail));
    }

    private static void send(ServerPlayer player, FoodOrderResultPacket packet) {
        FoodOrderResultPacket.send(player, packet);
    }

    private enum Stage {
        START,
        POLL,
        SUBMIT,
        WAIT_ORDERS
    }

    private record PlannedOrder(ConsumerRecipeKey recipe, ConsumerPlanId planId) {}

    private static final class Job {
        private final UUID playerId;
        private final List<ConsumerRecipeKey> keys;
        private final Deque<ConsumerRecipeKey> pending;
        @Nullable
        private ConsumerInspectionTicketId ticket;
        private long lastStep;
        private long lastProgressAt;
        private long retryAt;
        private boolean capacityWait;
        private boolean started;
        private Stage stage = Stage.START;
        private final Deque<PlannedOrder> plans = new ArrayDeque<>();
        private final Deque<ConsumerOrderId> activeOrders = new ArrayDeque<>();
        private final Map<ConsumerRecipeKey, Integer> lastReplanAtAccepted = new HashMap<>();
        private boolean machineUnavailable;
        private int submitted;
        private int success;
        private int skipped;

        private final Map<ResourceLocation, Item> targets;
        private final HashSet<Item> eaten = new HashSet<>();

        private Job(UUID playerId, List<ConsumerRecipeKey> keys, Map<ResourceLocation, Item> targets, long startedAt) {
            this.targets = targets;
            this.playerId = playerId;
            this.keys = List.copyOf(keys);
            this.pending = new ArrayDeque<>(keys);
            this.lastProgressAt = startedAt;
            this.lastStep = startedAt;
        }
    }
}
