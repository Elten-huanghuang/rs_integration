package com.huanghuang.rsintegration.feature.machinebinding;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.binding.BindingEventHandler;
import com.huanghuang.rsintegration.network.binding.MachineBindingService;
import com.huanghuang.rsintegration.network.binding.MachineBindingService.PlayerEndpoint;
import com.huanghuang.rsintegration.network.binding.MachineBindingSavedData;
import com.huanghuang.rsintegration.network.binding.MachineBindingSyncBridge;
import com.huanghuang.rsintegration.network.binding.MachineUnbindService;
import com.huanghuang.rsintegration.network.binding.NearbyBindingService.CompletedEvent;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.util.PlayerRateLimiter;
import com.huanghuang.rsintegration.util.RsiChatNotifier;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStoppedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.network.PacketDistributor;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 批量绑定结果与聊天交互，所有操作始终由服务端验证。 */
@Mod.EventBusSubscriber(modid = RsiCore.MOD_ID)
public final class NearbyBindingResults {
    private static final int PAGE_SIZE = 8;
    private static final Map<UUID, LinkedHashMap<UUID, Batch>> RESULTS = new HashMap<>();
    private static final PlayerRateLimiter CLICKS = new PlayerRateLimiter();

    private NearbyBindingResults() {}

    @SubscribeEvent
    public static void onScanCompleted(CompletedEvent event) {
        publish(event.player(), event.connector(), event.dimension(), event.positions());
    }

    private static void publish(ServerPlayer player, ItemStack connector,
                               ResourceLocation dimension, Set<BlockPos> positions) {
        UUID book = MachineBindingService.bookId(connector);
        MachineBindingSavedData data = MachineBindingSavedData.peek(player.server);
        // 取消扫描时终端可能已离身，仍展示已经写入的结果，解绑时再验证随身端点。
        List<PlayerEndpoint> endpoints = data == null || book == null ? List.of() : data.endpoints(book).stream()
                .filter(e -> e.entry().dim().equals(dimension) && positions.contains(e.entry().pos()))
                .map(e -> new PlayerEndpoint(book, null, e.endpointId(), e.entry(), e.revision())).toList();
        Batch batch = new Batch(endpoints);
        UUID id = UUID.randomUUID();
        var batches = RESULTS.computeIfAbsent(player.getUUID(), ignored -> new LinkedHashMap<>());
        batches.put(id, batch);
        while (batches.size() > 8) batches.remove(batches.keySet().iterator().next());
        send(player, id, batch, true);
    }

    @SubscribeEvent
    public static void registerCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("rsi_nearby")
                .requires(source -> source.getEntity() instanceof ServerPlayer)
                .then(Commands.argument("batch", UuidArgument.uuid())
                        .then(Commands.literal("toggle").executes(context ->
                                interact(context.getSource().getPlayerOrException(),
                                        UuidArgument.getUuid(context, "batch"), "toggle", 0)))
                        .then(Commands.literal("page")
                                .then(Commands.argument("page", IntegerArgumentType.integer(0))
                                        .executes(context -> interact(context.getSource().getPlayerOrException(),
                                                UuidArgument.getUuid(context, "batch"), "page",
                                                IntegerArgumentType.getInteger(context, "page")))))
                        .then(Commands.literal("unbind")
                                .then(Commands.argument("index", IntegerArgumentType.integer(0))
                                        .executes(context -> interact(context.getSource().getPlayerOrException(),
                                                UuidArgument.getUuid(context, "batch"), "unbind",
                                                IntegerArgumentType.getInteger(context, "index")))))));
    }

    static int interact(ServerPlayer player, UUID id, String action, int value) {
        if (CLICKS.isRateLimited(player.getUUID(), 100)) return 0;
        Map<UUID, Batch> batches = RESULTS.get(player.getUUID());
        Batch batch = batches == null ? null : batches.get(id);
        if (batch == null) {
            RsiChatNotifier.sendWarn(player, RsiChatNotifier.Channel.MACHINE, "rsi.binding.nearby.expired");
            return 0;
        }
        if (!batch.interact(player, action, value)) return 0;
        send(player, id, batch, false);
        return 1;
    }

    private static void send(ServerPlayer player, UUID id, Batch batch, boolean initial) {
        NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new NearbyBindingResultPacket(id, RsiChatNotifier.format(RsiChatNotifier.Channel.MACHINE,
                        RsiChatNotifier.Level.INFO, batch.message(id)), initial));
    }

    private static MutableComponent link(String key, String command) {
        return Component.translatable(key).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
    }

    @SubscribeEvent
    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        RESULTS.remove(event.getEntity().getUUID());
        CLICKS.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void onServerStopped(ServerStoppedEvent event) {
        RESULTS.clear();
        CLICKS.clear();
    }

    private enum State { BOUND, REMOVED, UNAVAILABLE }

    static final class Batch {
        private final List<PlayerEndpoint> entries;
        private final State[] states;
        private boolean expanded;
        private int page;

        Batch(List<PlayerEndpoint> entries) {
            this.entries = List.copyOf(entries);
            states = new State[entries.size()];
            Arrays.fill(states, State.BOUND);
        }

        boolean interact(ServerPlayer player, String action, int value) {
            switch (action) {
                case "toggle" -> expanded = !expanded;
                case "page" -> page = Math.max(0, Math.min(value, lastPage()));
                case "unbind" -> {
                    if (value < 0 || value >= entries.size() || states[value] != State.BOUND) return false;
                    PlayerEndpoint endpoint = entries.get(value);
                    var entry = endpoint.entry();
                    // 坐标相同的新绑定拥有不同端点 ID，旧聊天链接不能删除重新绑定的机器。
                    if (MachineBindingService.findCarriedConnector(player, endpoint.bookId(), endpoint.endpointId(),
                            entry.dim(), entry.pos()).isEmpty()) {
                        states[value] = State.UNAVAILABLE;
                    } else {
                        MachineUnbindService.Result result = MachineUnbindService.unbind(player, entry.dim(), entry.pos());
                        states[value] = result.success() ? State.REMOVED : State.UNAVAILABLE;
                        MachineBindingSyncBridge.send(player);
                    }
                }
                default -> { return false; }
            }
            return true;
        }

        private int lastPage() {
            return Math.max(0, (entries.size() - 1) / PAGE_SIZE);
        }

        Component message(UUID id) {
            MutableComponent body = Component.translatable("rsi.binding.nearby.finished", entries.size());
            if (entries.isEmpty()) return body;
            String command = "/rsi_nearby " + id + " ";
            body.append(" ").append(link("rsi.binding.nearby." + (expanded ? "collapse" : "expand"), command + "toggle"));
            if (!expanded) return body;
            int end = Math.min(entries.size(), (page + 1) * PAGE_SIZE);
            for (int i = page * PAGE_SIZE; i < end; i++) {
                var entry = entries.get(i).entry();
                Component name = entry.customName().isBlank()
                        ? BindingEventHandler.resolveBlockName(entry.blockKey(), entry.blockRegKey(), entry.displayStack())
                        : Component.literal(entry.customName());
                body.append("\n  ").append(name).append(" (" + entry.pos().toShortString() + ") ");
                if (states[i] == State.BOUND) {
                    body.append(link("rsi.binding.nearby.remove", command + "unbind " + i)
                            .withStyle(style -> style.withColor(ChatFormatting.RED).withHoverEvent(
                                    new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                            Component.translatable("rsi.binding.nearby.remove_hint")))));
                } else {
                    body.append(Component.translatable(states[i] == State.REMOVED
                            ? "rsi.binding.nearby.removed" : "rsi.binding.nearby.unavailable")
                            .withStyle(ChatFormatting.DARK_GRAY));
                }
            }
            if (lastPage() > 0) {
                body.append("\n  ");
                if (page > 0) body.append(link("rsi.binding.nearby.previous", command + "page " + (page - 1))).append(" ");
                body.append(Component.translatable("rsi.binding.nearby.page", page + 1, lastPage() + 1));
                if (page < lastPage()) body.append(" ").append(link("rsi.binding.nearby.next", command + "page " + (page + 1)));
            }
            return body;
        }
    }
}
