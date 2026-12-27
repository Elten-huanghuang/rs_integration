package com.huanghuang.rsintegration.feature.rsdrag;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.refinedmods.refinedstorage.RS;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.items.ItemHandlerHelper;
import net.minecraftforge.items.wrapper.PlayerMainInvWrapper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

/** 侧栏和终端各持有独立队列；仅共享服务端主线程的轮转调度和提取预算。 */
public final class RSDragQueue {
    public static final int MAX_ITEMS = 1024;
    private static final int DRAG_ITEMS_PER_TICK = 128;
    private static final int MAX_GLOBAL_DRAG_ITEMS_PER_TICK = 256;
    private static final long TICK_BUDGET_NANOS = 1_000_000L;
    private static final Map<Key, DragJob> DRAG_JOBS = new LinkedHashMap<>();

    private record Key(RSDragQueue owner, UUID playerId) {}
    public enum Outcome { COMPLETE, PARTIAL, EMPTY, BUSY, DENIED, FAILED }
    public record Result(Outcome outcome, int actual) {}

    private interface Targets {
        int size();
        ItemStack at(INetwork network, int index);
    }

    private record Stacks(List<ItemStack> items) implements Targets {
        public int size() { return items.size(); }
        public ItemStack at(INetwork network, int index) { return items.get(index); }
    }

    /** 侧栏行身份在实际处理该项时解析，收包时不复制上千个带 NBT 的展示栈。 */
    private record Rows(List<UUID> ids) implements Targets {
        public int size() { return ids.size(); }
        public ItemStack at(INetwork network, int index) {
            var cache = network.getItemStorageCache();
            var list = cache == null ? null : cache.getList();
            var row = list == null ? null : list.get(ids.get(index));
            return row == null ? ItemStack.EMPTY : row;
        }
    }

    private static final class DragJob {
        final Key key;
        final INetwork network;
        final Targets items;
        final Function<ServerPlayer, INetwork> resolve;
        final BiConsumer<ServerPlayer, Result> reply;
        int index;
        int actual;

        DragJob(Key key, INetwork network, Targets items,
                Function<ServerPlayer, INetwork> resolve, BiConsumer<ServerPlayer, Result> reply) {
            this.key = key;
            this.network = network;
            this.items = items;
            this.resolve = resolve;
            this.reply = reply;
        }
    }

    public void submit(ServerPlayer player, List<ItemStack> items, Function<ServerPlayer, INetwork> resolve,
                       BiConsumer<ServerPlayer, Result> reply) {
        submit(player, new Stacks(List.copyOf(items)), resolve, reply);
    }

    public void submitRows(ServerPlayer player, List<UUID> rows, Function<ServerPlayer, INetwork> resolve,
                           BiConsumer<ServerPlayer, Result> reply) {
        submit(player, new Rows(List.copyOf(rows)), resolve, reply);
    }

    private void submit(ServerPlayer player, Targets items, Function<ServerPlayer, INetwork> resolve,
                        BiConsumer<ServerPlayer, Result> reply) {
        Key key = new Key(this, player.getUUID());
        if (DRAG_JOBS.containsKey(key)) {
            reply.accept(player, new Result(Outcome.BUSY, 0));
            return;
        }
        if (items.size() == 0 || items.size() > MAX_ITEMS) {
            reply.accept(player, new Result(Outcome.EMPTY, 0));
            return;
        }
        INetwork network = resolve.apply(player);
        if (!canExtract(player, network)) {
            reply.accept(player, new Result(Outcome.DENIED, 0));
            return;
        }
        DRAG_JOBS.put(key, new DragJob(key, network, items, resolve, reply));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            DRAG_JOBS.keySet().removeIf(key -> key.playerId.equals(player.getUUID()));
        }
    }

    @SubscribeEvent
    public static void onStop(ServerStoppedEvent event) {
        DRAG_JOBS.clear();
    }

    @SubscribeEvent
    public static void onTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) advanceDragJobs(event.getServer());
    }

    /** 每个服务器 tick 末尾统一推进拖拽任务，限制单玩家和整服单 tick 的操作数及时间预算。 */
    static void advanceDragJobs(MinecraftServer server) {
        if (DRAG_JOBS.isEmpty() || server == null || server.getPlayerList() == null) return;
        long deadlineNanos = System.nanoTime() + TICK_BUDGET_NANOS;
        int remainingBudgetItems = MAX_GLOBAL_DRAG_ITEMS_PER_TICK;
        var advanced = new HashSet<UUID>();
        for (DragJob job : new ArrayList<>(DRAG_JOBS.values())) {
            if (!advanced.isEmpty() && (remainingBudgetItems <= 0 || System.nanoTime() >= deadlineNanos)) break;
            if (DRAG_JOBS.get(job.key) != job) continue;
            if (!advanced.add(job.key.playerId)) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(job.key.playerId);
            if (player == null || player.isRemoved() || player.hasDisconnected()) {
                DRAG_JOBS.remove(job.key, job);
                continue;
            }
            int maxItems = Math.min(DRAG_ITEMS_PER_TICK, remainingBudgetItems);
            remainingBudgetItems -= continueDrag(player, job, maxItems, deadlineNanos);
            // 只轮转已推进的任务，避免同一玩家的另一来源因预算耗尽而一直排在后面。
            if (DRAG_JOBS.remove(job.key, job)) DRAG_JOBS.put(job.key, job);
        }
    }

    private static int continueDrag(ServerPlayer player, DragJob job, int maxItems, long deadlineNanos) {
        int from = job.index;
        try {
            INetwork network = job.resolve.apply(player);
            if (network != job.network || !canExtract(player, network)) {
                finishDrag(player, job, job.actual);
                return 0;
            }
            int to = Math.min(job.items.size(), from + maxItems);
            processDragSlice(player, network, job, to, deadlineNanos);
            if (job.index >= job.items.size()) {
                finishDrag(player, job, job.actual);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] Drag extraction failed for {}",
                    player.getUUID(), e);
            if (DRAG_JOBS.remove(job.key, job)) {
                job.reply.accept(player, new Result(Outcome.FAILED, job.actual));
            }
        }
        return job.index - from;
    }

    private static void finishDrag(ServerPlayer player, DragJob job, int actual) {
        if (!DRAG_JOBS.remove(job.key, job)) return;
        Outcome outcome = actual == job.items.size() ? Outcome.COMPLETE
                : actual > 0 ? Outcome.PARTIAL : Outcome.EMPTY;
        job.reply.accept(player, new Result(outcome, actual));
    }

    private static boolean canExtract(ServerPlayer player, INetwork network) {
        if (network == null) return false;
        if (network.getSecurityManager() != null
                && !network.getSecurityManager().hasPermission(Permission.EXTRACT, player)) {
            RsiCore.LOGGER.debug("[RSI] Drag-distribute blocked by security manager for {}",
                    player.getUUID());
            return false;
        }
        return network.canRun();
    }

    private static void processDragSlice(ServerPlayer player, INetwork network,
                                         DragJob job, int to, long deadlineNanos) {
        var tracker = network.getItemStorageTracker();
        var inventory = new PlayerMainInvWrapper(player.getInventory());
        var endpoint = CraftStorageEndpoints.fromResolvedNetwork(network);
        int start = job.index;
        while (job.index < to) {
            if (job.index > start && System.nanoTime() >= deadlineNanos) break;
            ItemStack req = job.items.at(network, job.index++).copyWithCount(1);
            if (req.isEmpty()) continue;
            ItemStack sim = CraftStorageEndpoints.extractExact(endpoint, player, req, 1, true);
            if (sim.isEmpty()) continue;
            if (tracker != null) tracker.changed(player, req);
            ItemStack extracted = CraftStorageEndpoints.extractExact(endpoint, player, req, 1, false);
            if (!extracted.isEmpty()) {
                // 以实际提取结果计数，重复身份不会重复累加整网库存，且不会溢出。
                job.actual += extracted.getCount();
                // 只有实际取出的物品才产生能耗，未命中或模拟失败不收费。
                drainDragEnergy(player, network, extracted.getCount());
                ItemStack remainder = ItemHandlerHelper.insertItemStacked(inventory, extracted, false);
                if (!remainder.isEmpty()) player.drop(remainder, false);
            }
        }
    }

    private static void drainDragEnergy(ServerPlayer player, INetwork network, int itemCount) {
        if (itemCount <= 0) return;
        try {
            var nim = network != null ? network.getNetworkItemManager() : null;
            if (nim != null) {
                int extractCost = RS.SERVER_CONFIG
                        .getWirelessGrid().getExtractUsage() * itemCount;
                nim.drainEnergy(player, extractCost);
            }
        } catch (Exception e) {
            RsiCore.LOGGER.warn("[RSI] Energy drain failed after drag-distribute", e);
        }
    }
}
