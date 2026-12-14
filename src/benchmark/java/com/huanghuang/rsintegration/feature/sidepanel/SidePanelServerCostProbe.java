package com.huanghuang.rsintegration.feature.sidepanel;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.mojang.authlib.GameProfile;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCache;
import com.refinedmods.refinedstorage.api.storage.cache.IStorageCacheListener;
import com.refinedmods.refinedstorage.api.util.StackListEntry;
import com.refinedmods.refinedstorage.api.util.StackListResult;
import com.refinedmods.refinedstorage.apiimpl.storage.tracker.ItemStorageTracker;
import com.refinedmods.refinedstorage.apiimpl.util.ItemStackList;
import com.sun.management.ThreadMXBean;
import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.event.TickEvent;
import org.mockito.MockedStatic;

import java.io.PrintWriter;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * 真实 RS ItemStackList、生产监听器、生产协议编码的离线成本探针。
 * 网络和玩家仅作接口替身，不包含真实传输、世界 tick、存储介质和游戏客户端。
 */
public final class SidePanelServerCostProbe extends BootstrapTest {
    private static volatile long sink;
    private static final ThreadMXBean ALLOCATION =
            (ThreadMXBean) ManagementFactory.getThreadMXBean();

    private SidePanelServerCostProbe() {}

    public static void main(String[] args) throws Exception {
        bootstrapMinecraft();
        String mode = args.length > 1 ? args[1] : "current";
        if ("audit".equals(mode)) {
            int unique = args.length > 2 ? Integer.parseInt(args[2]) : 30_000;
            int players = args.length > 3 ? Integer.parseInt(args[3]) : 10;
            runAudit(Path.of(args[0]), unique, players);
            return;
        }
        Class<?> handler = Class.forName("com.huanghuang.rsintegration.feature.sidepanel."
                + ("baseline".equals(mode) ? "BaselineNetworkHandler" : "RSSidePanelNetworkHandler"));
        Method register = handler.getMethod("registerListener", ServerPlayer.class, INetwork.class);
        Method unregister = handler.getMethod("unregisterListener", UUID.class);
        Method drain = handler.getDeclaredMethod("fanOutNetworkDeltas");
        drain.setAccessible(true);
        int unique = args.length > 2 ? Integer.parseInt(args[2]) : 32;
        int[] playerCounts = args.length > 3
                ? new int[]{Integer.parseInt(args[3])} : new int[]{1, 32, 128};
        Path output = Path.of(args[0]);
        Files.createDirectories(output.toAbsolutePath().getParent());
        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8));
             var flag = mockStatic(RSSidePanelFeatureFlag.class);
             var resolution = mockStatic(RSIntegrationNetwork.class)) {
            flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
            csv.println("mode,stage,players,unique,events,nbt,median_ns,p95_ns,allocated_bytes,wire_bytes");
            for (boolean nbt : new boolean[]{false, true}) {
                for (int players : playerCounts) {
                    int[] repeatCounts = unique > 32 ? new int[]{1, 4} : new int[]{1, 100};
                    for (int repeats : repeatCounts) {
                        Fixture fixture = new Fixture(unique, nbt);
                        List<UUID> ids = new ArrayList<>();
                        for (int i = 0; i < players; i++) {
                            ServerPlayer player = mock(ServerPlayer.class);
                            UUID id = new UUID(players, i);
                            when(player.getUUID()).thenReturn(id);
                            register.invoke(null, player, fixture.network);
                            ids.add(id);
                        }
                        try {
                            measure(csv, mode, "listener_fanout", players, unique,
                                    unique * repeats, nbt, unique > 32 ? 8 : 150,
                                    unique > 32 ? 11 : 41, 1, () -> {
                                for (int i = 0; i < repeats; i++) {
                                    for (var event : fixture.events) {
                                        for (IStorageCacheListener<ItemStack> listener : fixture.listeners) {
                                            listener.onChanged(event);
                                        }
                                    }
                                }
                                try {
                                    drain.invoke(null);
                                } catch (Exception failure) {
                                    throw new IllegalStateException(failure);
                                }
                                sink++;
                                return 0L;
                            });
                        } finally {
                            for (UUID id : ids) unregister.invoke(null, id);
                        }
                    }
                    Fixture steady = new Fixture(unique, nbt);
                    List<UUID> steadyIds = registerPlayers(register, steady.network, players);
                    try {
                        var changed = steady.events.get(unique - 1);
                        measure(csv, mode, "single_item_burst", players, unique, 100, nbt,
                                unique > 32 ? 8 : 150, unique > 32 ? 11 : 41, 1, () -> {
                                    for (int i = 0; i < 100; i++) {
                                        for (IStorageCacheListener<ItemStack> listener : steady.listeners) {
                                            listener.onChanged(changed);
                                        }
                                    }
                                    try {
                                        drain.invoke(null);
                                    } catch (Exception failure) {
                                        throw new IllegalStateException(failure);
                                    }
                                    return 0L;
                                });
                        measure(csv, mode, "snapshot_capture", players, unique, players * 256,
                                nbt, unique > 32 ? 8 : 150, unique > 32 ? 11 : 41, 1, () -> {
                                    Collection<StackListEntry<ItemStack>> available = steady.list.getStacks();
                                    int slotLimit = Math.min(256, available.size());
                                    for (int player = 0; player < players; player++) {
                                        List<StackListEntry<ItemStack>> snapshot =
                                                new ArrayList<>(slotLimit);
                                        for (StackListEntry<ItemStack> entry : available) {
                                            if (snapshot.size() >= slotLimit) break;
                                            ItemStack stack = entry.getStack();
                                            if (stack != null && !stack.isEmpty()) {
                                                snapshot.add(new StackListEntry<>(
                                                        entry.getId(), stack.copy()));
                                            }
                                        }
                                        sink += snapshot.size();
                                    }
                                    return 0L;
                                });
                    } finally {
                        unregisterPlayers(unregister, steadyIds);
                    }
                    Fixture encodingFixture = new Fixture(unique, nbt);
                    Collection<StackListResult<ItemStack>> sources = encodingFixture.events;
                    List<StackListResult<ItemStack>> visibleSources = sources.stream()
                            .limit(512).toList();
                    FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
                    try {
                        measure(csv, mode, "encode", players, unique,
                                visibleSources.size(), nbt, unique > 32 ? 8 : 150,
                                unique > 32 ? 11 : 41, 1, () -> {
                            // 侧栏最多编码可见窗口内的更新，不随网络总品种数增长。
                            var entries = visibleSources.stream().map(event -> new RSSidePanelDeltaPacket.Entry(
                                    event.getId(), event.getStack(), 42, false)).toList();
                            RSSidePanelDeltaPacket packet = new RSSidePanelDeltaPacket(entries);
                            long bytes = 0;
                            for (int from = 0; from < entries.size();
                                 from += RSSidePanelDeltaPacket.MAX_ENTRIES) {
                                int to = Math.min(from + RSSidePanelDeltaPacket.MAX_ENTRIES,
                                        entries.size());
                                RSSidePanelDeltaPacket batch = new RSSidePanelDeltaPacket(
                                        entries.subList(from, to));
                                for (int i = 0; i < players; i++) {
                                    buf.clear();
                                    if ("baseline".equals(mode)) {
                                        encodeLegacy(buf, entries.subList(from, to));
                                    } else {
                                        batch.encode(buf);
                                    }
                                    bytes += buf.readableBytes();
                                    sink += buf.getByte(buf.writerIndex() - 1);
                                }
                            }
                            return bytes;
                        });
                    } finally {
                        buf.release();
                    }
                }
            }
        }
    }

    private static List<UUID> registerPlayers(Method register, INetwork network, int count)
            throws Exception {
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            ServerPlayer player = mock(ServerPlayer.class);
            UUID id = new UUID(count, i);
            when(player.getUUID()).thenReturn(id);
            register.invoke(null, player, network);
            ids.add(id);
        }
        return ids;
    }

    private static void unregisterPlayers(Method unregister, List<UUID> ids) throws Exception {
        for (UUID id : ids) unregister.invoke(null, id);
    }

    private static void encodeLegacy(FriendlyByteBuf buf, List<RSSidePanelDeltaPacket.Entry> entries) {
        buf.writeVarInt(entries.size());
        for (var entry : entries) {
            buf.writeUUID(entry.stackId);
            buf.writeItem(entry.stack.copyWithCount(1));
            buf.writeVarInt(entry.stack.getCount());
            buf.writeVarLong(entry.timestamp);
            buf.writeBoolean(entry.craftable);
            buf.writeVarLong(entry.operationId);
        }
    }

    private static void measure(PrintWriter csv, String mode, String stage, int players,
                                int unique, int events, boolean nbt, Supplier<Long> action) {
        measure(csv, mode, stage, players, unique, events, nbt, 150, 41, 5, action);
    }

    private static void measure(PrintWriter csv, String mode, String stage, int players,
                                int unique, int events, boolean nbt, int warmup, int sampleCount,
                                int batches, Supplier<Long> action) {
        // 每个场景独立预热，样本交替运行多个批次，保留分配量和尾部时间。
        for (int i = 0; i < warmup; i++) action.get();
        long[] times = new long[sampleCount], allocations = new long[sampleCount];
        long bytes = 0;
        long thread = Thread.currentThread().getId();
        for (int i = 0; i < times.length; i++) {
            long allocated = ALLOCATION.getThreadAllocatedBytes(thread);
            long start = System.nanoTime();
            for (int batch = 0; batch < batches; batch++) bytes = action.get();
            times[i] = (System.nanoTime() - start) / batches;
            allocations[i] = (ALLOCATION.getThreadAllocatedBytes(thread) - allocated) / batches;
        }
        Arrays.sort(times);
        Arrays.sort(allocations);
        long median = times[times.length / 2];
        long p95 = times[Math.min(times.length - 1, (int) Math.ceil(times.length * 0.95) - 1)];
        long medianAllocation = allocations[allocations.length / 2];
        String line = String.format(Locale.ROOT, "%s,%s,%d,%d,%d,%s,%d,%d,%d,%d",
                mode, stage, players, unique, events, nbt, median, p95, medianAllocation, bytes);
        csv.println(line);
        csv.flush();
        System.out.println(line);
    }

    /** 端到端真实审计：测量回调、网络扇出、flushPlayer（含策略规划）、多玩家同时刷新和 Tracker/NBT 影响。 */
    private static void runAudit(Path output, int unique, int players) throws Exception {
        Files.createDirectories(output.toAbsolutePath().getParent());
        RSIntegrationConfig.SERVER_SPEC.setConfig(CommentedConfig.inMemory());
        RSIntegrationConfig.RS_SIDE_PANEL_MAX_SLOTS.set(256);
        RSSidePanelNetworkHandler.registerRefreshHooks(
                RSSidePanelRequestPacket::advanceRefreshTasks,
                RSSidePanelRequestPacket::refreshOnServerThread,
                RSSidePanelRequestPacket::cancelRefresh,
                RSSidePanelRequestPacket::cancelAllRefreshTasks,
                RSSidePanelRequestPacket::hasRefresh);

        MinecraftServer server = mock(MinecraftServer.class);
        PlayerList playerList = mock(PlayerList.class);
        when(server.getPlayerList()).thenReturn(playerList);
        AtomicInteger tickCounter = new AtomicInteger(1);
        when(server.getTickCount()).thenAnswer(inv -> tickCounter.get());

        try (PrintWriter csv = new PrintWriter(Files.newBufferedWriter(output, StandardCharsets.UTF_8));
             var flag = mockStatic(RSSidePanelFeatureFlag.class);
             var resolution = mockStatic(RSIntegrationNetwork.class)) {
            flag.when(RSSidePanelFeatureFlag::isEnabled).thenReturn(true);
            csv.println("stage,players,unique,nbt,tracker,ticks,total_ns,max_tick_ns,median_tick_ns,allocated_bytes,packets,wire_bytes");

            for (boolean nbt : new boolean[]{false, true}) {
                for (boolean withTracker : new boolean[]{false, true}) {
                    auditDeltaEndToEnd(csv, server, playerList, tickCounter, players, unique, nbt, withTracker);
                }
                auditConcurrentRefresh(csv, server, playerList, tickCounter, players, unique, nbt, true, resolution);
            }
        } finally {
            RSSidePanelNetworkHandler.clearServerState();
            RSIntegrationConfig.SERVER_SPEC.setConfig(null);
        }
    }

    @SuppressWarnings("unchecked")
    private static void auditDeltaEndToEnd(PrintWriter csv, MinecraftServer server, PlayerList playerList,
                                           AtomicInteger tickCounter, int players, int unique,
                                           boolean nbt, boolean withTracker) throws Exception {
        Fixture fixture = new Fixture(unique, nbt, withTracker);
        Map<UUID, ServerPlayer> playerMap = new HashMap<>();
        AtomicLong wireBytes = new AtomicLong();
        AtomicInteger packetCount = new AtomicInteger();
        List<ServerPlayer> playerObjs = createMockPlayers(server, playerList, players, playerMap);
        FriendlyByteBuf encodeBuf = new FriendlyByteBuf(Unpooled.buffer());
        try (var handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS);
             var deltaPkt = mockStatic(RSSidePanelDeltaPacket.class, CALLS_REAL_METHODS)) {
            handler.when(() -> RSSidePanelNetworkHandler.dispatchSyncPackets(
                    any(), any(), any(), any(), any(), anyInt(), anyBoolean(), any())).thenAnswer(inv -> null);
            deltaPkt.when(() -> RSSidePanelDeltaPacket.sendBatch(any(), any())).thenAnswer(inv -> {
                List<RSSidePanelDeltaPacket.Entry> entries = inv.getArgument(1);
                for (int from = 0; from < entries.size(); from += RSSidePanelDeltaPacket.MAX_ENTRIES) {
                    int to = Math.min(from + RSSidePanelDeltaPacket.MAX_ENTRIES, entries.size());
                    encodeBuf.clear();
                    new RSSidePanelDeltaPacket(new ArrayList<>(entries.subList(from, to))).encode(encodeBuf);
                    wireBytes.addAndGet(encodeBuf.readableBytes());
                    packetCount.incrementAndGet();
                }
                return null;
            });

            List<UUID> initIds = new ArrayList<>(256);
            List<ItemStack> initItems = new ArrayList<>(256);
            List<Long> initTs = new ArrayList<>(256);
            List<Boolean> initCraft = new ArrayList<>(256);
            for (int i = 0; i < Math.min(256, unique); i++) {
                var e = fixture.events.get(i);
                initIds.add(e.getId());
                initItems.add(e.getStack().copy());
                initTs.add(100L + i);
                initCraft.add(false);
            }
            for (ServerPlayer sp : playerObjs) {
                RSSidePanelNetworkHandler.registerListener(sp, fixture.network);
                RSSidePanelNetworkHandler.sendSync(sp, initIds, initItems, initTs, initCraft,
                        unique, true, "rs");
            }
            // 预热 3 轮小批量，确保 JIT 热身并让状态稳定
            for (int w = 0; w < 3; w++) {
                tickCounter.addAndGet(2);
                for (int i = 0; i < Math.min(500, unique); i++) {
                    var ev = fixture.events.get(i);
                    for (var l : fixture.listeners) l.onChanged(ev);
                }
                for (int t = 0; t < 20; t++) {
                    tickCounter.incrementAndGet();
                    RSSidePanelNetworkHandler.onServerTickEnd(
                            new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, server));
                }
            }

            long thread = Thread.currentThread().getId();
            int samples = 5;
            long[] totalTimes = new long[samples];
            long[] maxTicks = new long[samples];
            long[] medTicks = new long[samples];
            long[] allocs = new long[samples];
            int lastTicks = 0;
            long lastWire = 0;
            int lastPkts = 0;

            for (int s = 0; s < samples; s++) {
                wireBytes.set(0);
                packetCount.set(0);
                tickCounter.addAndGet(10);
                long allocBefore = ALLOCATION.getThreadAllocatedBytes(thread);
                long startTotal = System.nanoTime();

                long cbStart = System.nanoTime();
                for (var ev : fixture.events) {
                    for (var l : fixture.listeners) l.onChanged(ev);
                }
                long cbElapsed = System.nanoTime() - cbStart;

                List<Long> tickDurations = new ArrayList<>();
                long firstTickStart = System.nanoTime();
                RSSidePanelNetworkHandler.onServerTickEnd(
                        new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, server));
                tickDurations.add(cbElapsed + (System.nanoTime() - firstTickStart));

                int safety = 0;
                while (hasPendingWork() && safety++ < 2000) {
                    tickCounter.incrementAndGet();
                    long t0 = System.nanoTime();
                    RSSidePanelNetworkHandler.onServerTickEnd(
                            new TickEvent.ServerTickEvent(TickEvent.Phase.END, () -> true, server));
                    tickDurations.add(System.nanoTime() - t0);
                }

                totalTimes[s] = System.nanoTime() - startTotal;
                allocs[s] = ALLOCATION.getThreadAllocatedBytes(thread) - allocBefore;
                long maxT = 0;
                for (long d : tickDurations) if (d > maxT) maxT = d;
                maxTicks[s] = maxT;
                long[] sortedT = tickDurations.stream().mapToLong(Long::longValue).sorted().toArray();
                medTicks[s] = sortedT[sortedT.length / 2];
                lastTicks = tickDurations.size();
                lastWire = wireBytes.get();
                lastPkts = packetCount.get();
            }

            Arrays.sort(totalTimes);
            Arrays.sort(maxTicks);
            Arrays.sort(medTicks);
            Arrays.sort(allocs);
            String line = String.format(Locale.ROOT,
                    "e2e_delta_30k,%d,%d,%s,%s,%d,%d,%d,%d,%d,%d,%d",
                    players, unique, nbt, withTracker, lastTicks,
                    totalTimes[samples / 2], maxTicks[samples / 2], medTicks[samples / 2],
                    allocs[samples / 2], lastPkts, lastWire);
            csv.println(line);
            csv.flush();
            System.out.println(line);
        } finally {
            encodeBuf.release();
            for (ServerPlayer sp : playerObjs) RSSidePanelNetworkHandler.unregisterListener(sp.getUUID());
            RSSidePanelNetworkHandler.clearServerState();
        }
    }

    @SuppressWarnings("unchecked")
    private static void auditConcurrentRefresh(PrintWriter csv, MinecraftServer server, PlayerList playerList,
                                               AtomicInteger tickCounter, int players, int unique,
                                               boolean nbt, boolean withTracker,
                                               MockedStatic<RSIntegrationNetwork> networks) throws Exception {
        Fixture fixture = new Fixture(unique, nbt, withTracker);
        Map<UUID, ServerPlayer> playerMap = new HashMap<>();
        AtomicLong wireBytes = new AtomicLong();
        AtomicInteger packetCount = new AtomicInteger();
        List<ServerPlayer> playerObjs = createMockPlayers(server, playerList, players, playerMap);
        FriendlyByteBuf encodeBuf = new FriendlyByteBuf(Unpooled.buffer());
        try (var handler = mockStatic(RSSidePanelNetworkHandler.class, CALLS_REAL_METHODS)) {
            handler.when(() -> RSSidePanelNetworkHandler.dispatchSyncPackets(any(), any(), any(), any(),
                    any(), anyInt(), anyBoolean(), any())).thenAnswer(inv -> {
                List<UUID> ids = inv.getArgument(1);
                List<ItemStack> items = inv.getArgument(2);
                List<Long> ts = inv.getArgument(3);
                List<Boolean> flags = inv.getArgument(4);
                int totalSlots = inv.getArgument(5);
                boolean available = inv.getArgument(6);
                String name = inv.getArgument(7);
                int total = ids.size();
                int totalChunks = Math.max(1, (int) Math.ceil((double) total / RSSidePanelSyncPacket.CHUNK_SIZE));
                for (int i = 0; i < totalChunks; i++) {
                    int from = i * RSSidePanelSyncPacket.CHUNK_SIZE;
                    int to = Math.min(from + RSSidePanelSyncPacket.CHUNK_SIZE, total);
                    encodeBuf.clear();
                    new RSSidePanelSyncPacket(
                            new ArrayList<>(ids.subList(from, to)),
                            new ArrayList<>(items.subList(from, to)),
                            new ArrayList<>(ts.subList(from, to)),
                            new ArrayList<>(flags.subList(from, to)),
                            totalSlots, available, name, i, totalChunks, 1L).encode(encodeBuf);
                    wireBytes.addAndGet(encodeBuf.readableBytes());
                    packetCount.incrementAndGet();
                }
                return null;
            });
            for (ServerPlayer sp : playerObjs) {
                networks.when(() -> RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(sp)).thenReturn(fixture.network);
                RSSidePanelNetworkHandler.registerListener(sp, fixture.network);
            }
            for (int w = 0; w < 2; w++) {
                for (ServerPlayer sp : playerObjs) RSSidePanelRequestPacket.refreshOnServerThread(sp, true);
                int g = 0;
                while (hasAnyActiveRefresh(playerObjs) && g++ < 200) {
                    tickCounter.incrementAndGet();
                    RSSidePanelRequestPacket.advanceRefreshTasks(server);
                }
            }

            long thread = Thread.currentThread().getId();
            int samples = 5;
            long[] totalTimes = new long[samples];
            long[] maxTicks = new long[samples];
            long[] medTicks = new long[samples];
            long[] allocs = new long[samples];
            int lastTicks = 0;
            long lastWire = 0;
            int lastPkts = 0;

            for (int s = 0; s < samples; s++) {
                wireBytes.set(0);
                packetCount.set(0);
                long allocBefore = ALLOCATION.getThreadAllocatedBytes(thread);
                long startTotal = System.nanoTime();
                long startPhase = System.nanoTime();
                for (ServerPlayer sp : playerObjs) {
                    RSSidePanelRequestPacket.refreshOnServerThread(sp, true);
                }
                long setupCost = System.nanoTime() - startPhase;

                List<Long> tickDurations = new ArrayList<>();
                int g = 0;
                boolean first = true;
                while (hasAnyActiveRefresh(playerObjs) && g++ < 200) {
                    tickCounter.incrementAndGet();
                    long t0 = System.nanoTime();
                    RSSidePanelRequestPacket.advanceRefreshTasks(server);
                    long dt = System.nanoTime() - t0;
                    if (first) {
                        dt += setupCost;
                        first = false;
                    }
                    tickDurations.add(dt);
                }
                if (tickDurations.isEmpty()) tickDurations.add(setupCost);

                totalTimes[s] = System.nanoTime() - startTotal;
                allocs[s] = ALLOCATION.getThreadAllocatedBytes(thread) - allocBefore;
                long maxT = 0;
                for (long d : tickDurations) if (d > maxT) maxT = d;
                maxTicks[s] = maxT;
                long[] sortedT = tickDurations.stream().mapToLong(Long::longValue).sorted().toArray();
                medTicks[s] = sortedT[sortedT.length / 2];
                lastTicks = tickDurations.size();
                lastWire = wireBytes.get();
                lastPkts = packetCount.get();
            }

            Arrays.sort(totalTimes);
            Arrays.sort(maxTicks);
            Arrays.sort(medTicks);
            Arrays.sort(allocs);
            String line = String.format(Locale.ROOT,
                    "e2e_refresh_10p,%d,%d,%s,%s,%d,%d,%d,%d,%d,%d,%d",
                    players, unique, nbt, withTracker, lastTicks,
                    totalTimes[samples / 2], maxTicks[samples / 2], medTicks[samples / 2],
                    allocs[samples / 2], lastPkts, lastWire);
            csv.println(line);
            csv.flush();
            System.out.println(line);
        } finally {
            encodeBuf.release();
            RSSidePanelRequestPacket.cancelAllRefreshTasks();
            for (ServerPlayer sp : playerObjs) RSSidePanelNetworkHandler.unregisterListener(sp.getUUID());
            RSSidePanelNetworkHandler.clearServerState();
        }
    }

    private static List<ServerPlayer> createMockPlayers(MinecraftServer server, PlayerList playerList,
                                                        int players, Map<UUID, ServerPlayer> map)
            throws Exception {
        Field serverField = ServerPlayer.class.getField("server");
        serverField.setAccessible(true);
        List<ServerPlayer> list = new ArrayList<>(players);
        for (int i = 0; i < players; i++) {
            ServerPlayer sp = mock(ServerPlayer.class);
            UUID id = new UUID(players, i);
            when(sp.getUUID()).thenReturn(id);
            when(sp.getServer()).thenReturn(server);
            when(sp.getGameProfile()).thenReturn(new GameProfile(id, "p-" + i));
            when(sp.isRemoved()).thenReturn(false);
            when(sp.hasDisconnected()).thenReturn(false);
            serverField.set(sp, server);
            map.put(id, sp);
            list.add(sp);
        }
        when(playerList.getPlayer(any())).thenAnswer(inv -> map.get(inv.getArgument(0)));
        return list;
    }

    private static boolean hasAnyActiveRefresh(List<ServerPlayer> players) {
        for (ServerPlayer sp : players) {
            if (RSSidePanelRequestPacket.hasRefresh(sp.getUUID())) return true;
        }
        return false;
    }

    private static boolean hasPendingWork() {
        return RSSidePanelNetworkHandler.hasPendingWork();
    }

    private static boolean hasAnyPlayerPending() {
        return hasPendingWork();
    }

    private static final class Fixture {
        final ItemStackList list = new ItemStackList();
        final List<StackListResult<ItemStack>> events = new ArrayList<>();
        final List<IStorageCacheListener<ItemStack>> listeners = new ArrayList<>();
        final INetwork network;
        final ItemStorageTracker tracker;

        Fixture(int unique, boolean nbt) {
            this(unique, nbt, false);
        }

        @SuppressWarnings("unchecked")
        Fixture(int unique, boolean nbt, boolean withTracker) {
            this.tracker = withTracker ? new ItemStorageTracker(() -> {}) : null;
            Player trackerPlayer = null;
            if (withTracker) {
                trackerPlayer = mock(Player.class);
                when(trackerPlayer.getName()).thenReturn(Component.literal("probe"));
            }
            for (int i = 0; i < unique; i++) {
                ItemStack stack = new ItemStack(Items.STONE, 16);
                CompoundTag tag = new CompoundTag();
                tag.putInt("identity", i);
                if (nbt) {
                    for (int key = 0; key < 32; key++) {
                        tag.putString("key_" + key, "sidepanel-value-" + i + "-" + key);
                    }
                }
                stack.setTag(tag);
                events.add(list.add(stack));
                if (tracker != null) tracker.changed(trackerPlayer, stack);
            }
            IStorageCache<ItemStack> cache = (IStorageCache<ItemStack>) Proxy.newProxyInstance(
                    IStorageCache.class.getClassLoader(), new Class<?>[]{IStorageCache.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getList" -> list;
                        case "addListener" -> {
                            listeners.add((IStorageCacheListener<ItemStack>) args[0]);
                            yield null;
                        }
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
            network = (INetwork) Proxy.newProxyInstance(INetwork.class.getClassLoader(),
                    new Class<?>[]{INetwork.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getItemStorageCache" -> cache;
                        case "getItemStorageTracker" -> tracker;
                        case "canRun" -> true;
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }
    }
}
