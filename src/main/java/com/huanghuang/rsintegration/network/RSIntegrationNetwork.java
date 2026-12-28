package com.huanghuang.rsintegration.network;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.crafting.endpoint.InternalStorageWrite;
import com.huanghuang.rsintegration.crafting.matcher.MaterialMatcher;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ModIds;
import com.huanghuang.rsintegration.util.Reflect;
import com.huanghuang.rsintegration.util.metrics.PerformanceMonitor;
import com.refinedmods.refinedstorage.api.network.INetwork;
import com.refinedmods.refinedstorage.api.network.grid.INetworkAwareGrid;
import com.refinedmods.refinedstorage.api.network.node.INetworkNode;
import com.refinedmods.refinedstorage.api.network.node.INetworkNodeProxy;
import com.refinedmods.refinedstorage.api.network.security.Permission;
import com.refinedmods.refinedstorage.api.util.Action;
import com.refinedmods.refinedstorage.blockentity.craftingmonitor.WirelessCraftingMonitor;
import com.refinedmods.refinedstorage.blockentity.grid.WirelessFluidGrid;
import com.refinedmods.refinedstorage.blockentity.grid.WirelessGrid;
import com.refinedmods.refinedstorage.container.CraftingMonitorContainerMenu;
import com.refinedmods.refinedstorage.container.GridContainerMenu;
import com.refinedmods.refinedstorage.item.NetworkItem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;

public final class RSIntegrationNetwork {

    private static final String RS_PKG_PREFIX = "com.refinedmods.refinedstorage.";
    private static final Class<?>[] NO_PARAMS = new Class<?>[0];
    private static final String[] KNOWN_DIM_KEYS = {
            "NetworkDimension", "Dimension", "dim", "dimension", "network_dimension", "world", "level"
    };
    private static final String[][] KNOWN_POS_GROUPS = {
            {"NodeX", "NodeY", "NodeZ"},
            {"X", "Y", "Z"},
            {"x", "y", "z"},
            {"BlockX", "BlockY", "BlockZ"},
            {"ControllerX", "ControllerY", "ControllerZ"},
            {"NetworkX", "NetworkY", "NetworkZ"},
            {"PosX", "PosY", "PosZ"},
    };
    private static final Set<String> HEURISTIC_SIGNALS = Set.of(
            "nodex", "networkdimension", "controllerx", "networkx");

    private static final PlayerNetworkResolutionCache<INetwork> RESOLUTION_CACHE =
            new PlayerNetworkResolutionCache<>(20);
    private static final ConcurrentHashMap<UUID, INetwork> LAST_RESOLVED_NETWORKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<UUID, INetwork> ACTIVE_SIDE_PANEL_NETWORKS = new ConcurrentHashMap<>();
    private static final List<Function<AbstractContainerMenu, INetwork>> MENU_NETWORK_EXTRACTORS =
            new CopyOnWriteArrayList<>();
    private record MenuAccess(Predicate<AbstractContainerMenu> authenticated, BiPredicate<AbstractContainerMenu, INetwork> accepts) {}
    private static final List<MenuAccess> AUTHENTICATED_MENU_CHECKS = new CopyOnWriteArrayList<>();
    private static volatile Function<ServerPlayer, INetwork> bindingFallbackResolver;

    private RSIntegrationNetwork() {}

    public static void registerMenuNetworkExtractor(Function<AbstractContainerMenu, INetwork> extractor) {
        if (extractor != null && !MENU_NETWORK_EXTRACTORS.contains(extractor)) MENU_NETWORK_EXTRACTORS.add(extractor);
    }

    public static void registerAuthenticatedMenuCheck(Predicate<AbstractContainerMenu> check) {
        registerAuthenticatedMenuCheck(check, (menu, network) -> true);
    }

    public static void registerAuthenticatedMenuCheck(Predicate<AbstractContainerMenu> check,
                                                      BiPredicate<AbstractContainerMenu, INetwork> accepts) {
        if (check == null || accepts == null) return;
        var rule = new MenuAccess(check, accepts);
        if (!AUTHENTICATED_MENU_CHECKS.contains(rule)) AUTHENTICATED_MENU_CHECKS.add(rule);
    }

    public static void registerBindingFallback(Function<ServerPlayer, INetwork> resolver) {
        if (resolver != null) bindingFallbackResolver = resolver;
    }

    private static boolean isRsLoaded() {
        return ModList.get().isLoaded(ModIds.REFINED_STORAGE);
    }

    /** 根据 RS 网络物品绑定数据解析网络；不依赖玩家当前所在维度。 */
    @Nullable
    public static INetwork resolveNetworkForBindingData(MinecraftServer server, CompoundTag data) {
        if (server == null || data == null) return null;
        try {
            ResourceLocation id = ResourceLocation.tryParse(data.getString("dim"));
            if (id == null) return null;
            ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, id);
            return resolveNetwork(server, dim, new BlockPos(data.getInt("x"), data.getInt("y"), data.getInt("z")));
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    /**
     * Publishes a network that was already authenticated by an RS UI/container
     * to the common player-resolution cache. The side panel is only a UI
     * consumer; it must not become a separate source of truth for crafting.
     */
    public static void rememberResolvedNetwork(ServerPlayer player, INetwork network) {
        if (player == null || network == null) return;
        UUID playerId = player.getUUID();
        LAST_RESOLVED_NETWORKS.put(playerId, network);
        RESOLUTION_CACHE.put(playerId, player.server, player.level().dimension(),
                player.containerMenu, player.server.getTickCount(), network);
    }

    public static void rememberActiveSidePanelNetwork(UUID playerId, INetwork network) {
        if (playerId != null && network != null) ACTIVE_SIDE_PANEL_NETWORKS.put(playerId, network);
    }

    public static void forgetActiveSidePanelNetwork(UUID playerId) {
        if (playerId != null) ACTIVE_SIDE_PANEL_NETWORKS.remove(playerId);
    }

    @Nullable
    public static INetwork getActiveSidePanelNetwork(UUID playerId) {
        return playerId == null ? null : ACTIVE_SIDE_PANEL_NETWORKS.get(playerId);
    }

    @Nullable
    public static INetwork getRetainedNetwork(UUID playerId) {
        return playerId == null ? null : LAST_RESOLVED_NETWORKS.get(playerId);
    }

    @Nullable
    public static INetwork resolveNetworkFromPlayer(ServerPlayer player) {
        if (player == null || !isRsLoaded()) return null;
        UUID playerId = player.getUUID();
        MinecraftServer server = player.server;
        Object dimension = player.level().dimension();
        AbstractContainerMenu menu = player.containerMenu;
        long tick = server.getTickCount();
        var inv = player.getInventory();
        int invVersion = inv == null ? 0 : inv.getTimesChanged();
        PlayerNetworkResolutionCache.Entry<INetwork> cached =
                RESOLUTION_CACHE.get(playerId, server, dimension, menu, tick, invVersion);
        if (cached != null) {
            if (cached.value() != null) {
                PerformanceMonitor.recordNetworkResolve(true, true);
                LAST_RESOLVED_NETWORKS.put(playerId, cached.value());
                return cached.value();
            }
            // 同刻且背包/菜单均未变动时复用空结果，避免同 tick 内高频被动/战斗混入重复全扫背包与 Curios。
            if (inv != null && cached.tick() == tick) {
                PerformanceMonitor.recordNetworkResolve(true, false);
                return null;
            }
        }

        // Do not treat a cached null as authoritative across ticks: retry the player's own terminal first.
        INetwork network = resolveNetworkFromPlayerUncached(player);
        if (network == null) {
            // Reuse the last live network resolved from this player's own terminal/container
            // after an RS grid closes between preview and execution.
            network = getLiveRetainedNetwork(playerId);
            if (network != null) logResolved("last player terminal session", network);
        } else {
            rememberResolvedNetwork(player, network);
        }
        RESOLUTION_CACHE.put(playerId, server, dimension, menu, tick, invVersion, network);
        PerformanceMonitor.recordNetworkResolve(false, network != null);
        return network;
    }

    /**
     * Resolves only an access context present right now (excluding retained networks
     * after the terminal or side panel has closed).
     */
    @Nullable
    public static INetwork resolveCurrentNetworkFromPlayer(ServerPlayer player) {
        if (player == null || !isRsLoaded()) return null;
        INetwork network = resolveDirectNetwork(player);
        if (network != null) return network;
        network = getActiveSidePanelNetwork(player.getUUID());
        if (network != null) return network;
        Function<ServerPlayer, INetwork> fallback = bindingFallbackResolver;
        return fallback == null ? null : fallback.apply(player);
    }

    /** 侧栏订阅不得把自身或上次合成使用的网络作为凭据。 */
    @Nullable
    public static INetwork resolveSidePanelAccess(ServerPlayer player) {
        if (player == null || !isRsLoaded()) return null;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu != null && !menu.stillValid(player)) return null;
        INetwork current = getNetworkFromContainer(menu);
        // 无线菜单会记住打开时的地址；菜单未关闭，不代表相应终端仍在身上。
        boolean wireless = menu instanceof GridContainerMenu grid
                && (grid.getGrid() instanceof WirelessGrid || grid.getGrid() instanceof WirelessFluidGrid)
                || menu instanceof CraftingMonitorContainerMenu monitor
                && monitor.getCraftingMonitor() instanceof WirelessCraftingMonitor;
        if (wireless && current == null) return null;
        if (current != null && !wireless) return current;
        // 只认仍在玩家身上的真实终端；历史合成网络、祭坛地点和任意物品上的坐标均不是全网凭据。
        MinecraftServer server = player.getServer();
        for (ItemStack carried : PlayerUtils.allCarriedStacks(player)) {
            INetwork network = resolveNativeTerminal(server, carried);
            if (network == null || wireless && network != current) continue;
            // 多终端时，共鸣菜单只能展示同一块磁盘实际所在的网络。
            if (menuAcceptsNetwork(menu, network)) return network;
        }
        return null;
    }

    private static boolean menuAcceptsNetwork(@Nullable AbstractContainerMenu menu, INetwork network) {
        for (var rule : AUTHENTICATED_MENU_CHECKS) {
            if (!rule.accepts().test(menu, network)) return false;
        }
        return true;
    }

    /** Returns whether the supplied RS reference is backed by a current access context. */
    public static boolean hasCurrentNetworkAccess(ServerPlayer player, StorageReference reference) {
        if (player == null || reference == null
                || !"refinedstorage".equals(reference.backendId().value())) return false;
        INetwork network = resolveCurrentNetworkFromPlayer(player);
        if (network == null) return false;
        try {
            if (network.getLevel() == null || network.getPosition() == null) return false;
            BlockPos pos = network.getPosition();
            String id = "v1|" + network.getLevel().dimension().location() + "@"
                    + pos.getX() + "," + pos.getY() + "," + pos.getZ();
            return id.equals(reference.networkId());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    @Nullable
    private static INetwork resolveNetworkFromPlayerUncached(ServerPlayer player) {
        INetwork net = resolveDirectNetwork(player);
        if (net != null) return net;
        net = getRetainedNetwork(player.getUUID());
        if (net != null) {
            logResolved("RS side-panel listener", net);
            return net;
        }
        // Do not guess a network from spatial proximity; only explicit contexts or bindings are accepted.
        Function<ServerPlayer, INetwork> fallback = bindingFallbackResolver;
        return fallback == null ? null : fallback.apply(player);
    }

    @Nullable
    private static INetwork resolveDirectNetwork(ServerPlayer player) {
        INetwork net = resolveAuthenticatedResonanceMenuNetwork(player);
        if (net != null) return net;
        net = getNetworkFromContainer(player.containerMenu);
        if (net != null) return net;
        net = resolveFromPlayerInventory(player);
        return net != null ? net : resolveFromContainerTerminal(player);
    }

    @Nullable
    private static INetwork getLiveRetainedNetwork(UUID playerId) {
        INetwork network = LAST_RESOLVED_NETWORKS.get(playerId);
        if (network == null) return null;
        try {
            if (network.canRun() && network.getItemStorageCache() != null) return network;
        } catch (RuntimeException | LinkageError ignored) {
        }
        LAST_RESOLVED_NETWORKS.remove(playerId, network);
        return null;
    }

    public static void invalidateNetworkResolution(UUID playerId) {
        RESOLUTION_CACHE.invalidate(playerId);
        LAST_RESOLVED_NETWORKS.remove(playerId);
        ACTIVE_SIDE_PANEL_NETWORKS.remove(playerId);
    }

    public static void clearNetworkResolutionCache() {
        RESOLUTION_CACHE.clear();
        LAST_RESOLVED_NETWORKS.clear();
        ACTIVE_SIDE_PANEL_NETWORKS.clear();
    }

    private static void logResolved(String source, INetwork net) {
        if (RsiCore.LOGGER.isDebugEnabled()) {
            RsiCore.LOGGER.debug("[RSI] Resolved network via {}", source);
        }
    }

    @Nullable
    private static INetwork getNetworkFromContainer(AbstractContainerMenu container) {
        if (container == null) return null;
        for (var extractor : MENU_NETWORK_EXTRACTORS) {
            INetwork net = extractor.apply(container);
            if (net != null) return net;
        }
        try {
            for (Class<?> c = container.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                if (!c.getName().startsWith(RS_PKG_PREFIX)) continue;
                if (Reflect.findMethod(c, "getGrid", NO_PARAMS) == null) continue;
                Object grid = Reflect.invoke(container, "getGrid").orElse(null);
                if (grid instanceof INetworkAwareGrid awareGrid) {
                    INetwork net = awareGrid.getNetwork();
                    if (net != null) return net;
                }
                if (grid instanceof INetworkNode node) {
                    INetwork net = node.getNetwork();
                    if (net != null) return net;
                }
                break;
            }
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] getNetworkFromContainer error", e);
        }
        return null;
    }

    @Nullable
    private static INetwork resolveFromPlayerInventory(ServerPlayer player) {
        var inv = player.getInventory();
        for (List<ItemStack> group : List.of(inv.items, inv.offhand, inv.armor)) {
            INetwork net = resolveFromStacks(player, group);
            if (net != null) return net;
        }
        return resolveFromStacks(player, CuriosAccess.stacks(player));
    }

    @Nullable
    private static INetwork resolveFromStacks(ServerPlayer player, List<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            INetwork net = resolveFromNetworkItem(player, stack);
            if (net != null) return net;
        }
        return null;
    }

    @Nullable
    public static INetwork resolveNetwork(MinecraftServer server,
                                          ResourceKey<Level> dimension,
                                          BlockPos controllerPos) {
        if (!isRsLoaded()) return null;
        try {
            return resolveNetworkStrict(server, dimension, controllerPos);
        } catch (Exception e) {
            RsiCore.LOGGER.debug("[RSI] resolveNetwork error", e);
            return null;
        }
    }

    @Nullable
    private static INetwork resolveAuthenticatedResonanceMenuNetwork(ServerPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return null;
        for (var check : AUTHENTICATED_MENU_CHECKS) {
            if (check.authenticated().test(menu)) return getLiveRetainedNetwork(player.getUUID());
        }
        return null;
    }

    /** Resolves an explicit network without collapsing backend failures into a missing network. */
    @Nullable
    public static INetwork resolveNetworkStrict(MinecraftServer server,
                                                ResourceKey<Level> dimension,
                                                BlockPos controllerPos) {
        if (!isRsLoaded() || server == null || dimension == null || controllerPos == null) return null;
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            RsiCore.LOGGER.debug("[RSI] resolveNetwork: null level for dim {}", dimension.location());
            return null;
        }
        if (!level.isLoaded(controllerPos)) {
            RsiCore.LOGGER.debug("[RSI] resolveNetwork: chunk not loaded at pos={} dim={}",
                    controllerPos, dimension.location());
            return null;
        }
        BlockEntity be = level.getBlockEntity(controllerPos);
        if (be == null) {
            RsiCore.LOGGER.debug("[RSI] resolveNetwork: no BlockEntity at pos={} dim={}",
                    controllerPos, dimension.location());
            return null;
        }
        if (be instanceof INetworkNode node) {
            INetwork net = node.getNetwork();
            if (net != null) return net;
            RsiCore.LOGGER.debug("[RSI] resolveNetwork: INetworkNode at {} has null network", controllerPos);
        }
        // 磁盘驱动器等 RS 方块实体通过代理提供节点，终端可以绑定到这些坐标。
        if (be instanceof INetworkNodeProxy<?> proxy) {
            INetworkNode node = proxy.getNode();
            INetwork net = node == null ? null : node.getNetwork();
            if (net != null) return net;
        }
        try {
            Method getNetwork = be.getClass().getMethod("getNetwork");
            if (getNetwork.invoke(be) instanceof INetwork net) return net;
        } catch (NoSuchMethodException e) {
            RsiCore.LOGGER.debug("[RSI] resolveNetwork: getNetwork() not available on {}", be.getClass().getName());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("RS block entity getNetwork() failed", e);
        }
        RsiCore.LOGGER.debug("[RSI] resolveNetwork: BE at {} is {} (no network accessible)",
                controllerPos, be.getClass().getName());
        return null;
    }

    @Nullable
    private static INetwork resolveNativeTerminal(@Nullable MinecraftServer server, ItemStack stack) {
        if (server == null || stack == null || stack.isEmpty() || !(stack.getItem() instanceof NetworkItem terminal)) return null;
        AtomicReference<INetwork> resolved = new AtomicReference<>();
        try {
            terminal.applyNetwork(server, stack, resolved::set, ignored -> {});
            return resolved.get();
        } catch (RuntimeException | LinkageError failure) {
            RsiCore.LOGGER.debug("[RSI] NetworkItem provider resolution failed for {}", terminal, failure);
            return null;
        }
    }

    @Nullable
    private static INetwork resolveFromNetworkItem(ServerPlayer player, ItemStack stack) {
        if (player == null || !isRsLoaded() || stack == null || stack.isEmpty()) return null;

        INetwork nativeNetwork = resolveNativeTerminal(player.server, stack);
        if (nativeNetwork != null) return nativeNetwork;

        if (NetworkItem.isValid(stack)) {
            ResourceKey<Level> dim = NetworkItem.getDimension(stack);
            if (dim != null) {
                INetwork net = resolveNetwork(player.server, dim,
                        new BlockPos(NetworkItem.getX(stack), NetworkItem.getY(stack), NetworkItem.getZ(stack)));
                if (net != null) {
                    logResolved("NetworkItem coordinates", net);
                    return net;
                }
            }
        }

        return stack.hasTag() ? resolveFromNbt(player.server, stack.getTag()) : null;
    }

    @Nullable
    private static INetwork resolveFromNbt(MinecraftServer server, CompoundTag tag) {
        INetwork net = resolveFromKnownKeys(server, tag);
        if (net != null) return net;
        for (String key : tag.getAllKeys()) {
            if (tag.get(key) instanceof CompoundTag child) {
                net = resolveFromNbt(server, child);
                if (net != null) return net;
            }
        }
        return resolveHeuristic(server, tag);
    }

    @Nullable
    private static INetwork resolveFromKnownKeys(MinecraftServer server, CompoundTag tag) {
        ResourceLocation dimId = null;
        for (String key : KNOWN_DIM_KEYS) {
            ResourceLocation parsed = ResourceLocation.tryParse(tag.getString(key));
            if (parsed != null && !parsed.getPath().isEmpty()) {
                dimId = parsed;
                break;
            }
        }
        if (dimId == null) return null;

        for (String[] group : KNOWN_POS_GROUPS) {
            if (tag.contains(group[0]) && tag.contains(group[1]) && tag.contains(group[2])) {
                ResourceKey<Level> dim = ResourceKey.create(Registries.DIMENSION, dimId);
                return resolveNetwork(server, dim,
                        new BlockPos(tag.getInt(group[0]), tag.getInt(group[1]), tag.getInt(group[2])));
            }
        }
        return null;
    }

    @Nullable
    private static INetwork resolveHeuristic(MinecraftServer server, CompoundTag tag) {
        boolean hasRsSignal = false;
        for (String key : tag.getAllKeys()) {
            if (HEURISTIC_SIGNALS.contains(key.toLowerCase(Locale.ROOT))) {
                hasRsSignal = true;
                break;
            }
        }
        if (!hasRsSignal) return null;

        ResourceLocation dimId = null;
        Integer x = null, y = null, z = null;
        for (String key : tag.getAllKeys()) {
            String lk = key.toLowerCase(Locale.ROOT);
            if (dimId == null && (lk.contains("dim") || lk.contains("world") || lk.contains("level"))
                    && tag.get(key) instanceof StringTag st) {
                ResourceLocation parsed = ResourceLocation.tryParse(st.getAsString());
                if (parsed != null && !parsed.getPath().isEmpty()) dimId = parsed;
            }
            if (x == null && matchesAxis(lk, 'x')) x = tag.getInt(key);
            if (y == null && matchesAxis(lk, 'y')) y = tag.getInt(key);
            if (z == null && matchesAxis(lk, 'z')) z = tag.getInt(key);
        }

        if (dimId == null || x == null || y == null || z == null) return null;
        return resolveNetwork(server, ResourceKey.create(Registries.DIMENSION, dimId), new BlockPos(x, y, z));
    }

    private static boolean matchesAxis(String lk, char axis) {
        int len = lk.length();
        if (len == 0 || lk.charAt(len - 1) != axis) return false;
        if (len == 1 || lk.charAt(len - 2) == '_') return true;
        String prefix = lk.substring(0, len - 1);
        return prefix.equals("node") || prefix.equals("pos") || prefix.equals("coord") || prefix.equals("block");
    }

    @Nullable
    private static INetwork resolveFromContainerTerminal(ServerPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null || !menu.getClass().getName().startsWith(RS_PKG_PREFIX)) return null;
        Object grid = Reflect.invoke(menu, "getGrid").orElse(null);
        if (grid == null) return null;
        Object raw = Reflect.invoke(grid, "getItemStack").orElse(null);
        return raw instanceof ItemStack stack ? resolveFromNetworkItem(player, stack) : null;
    }

    public static ItemStack extractFromNetwork(INetwork network, Ingredient ingredient, int count,
                                               @Nullable ServerPlayer player) {
        return extractFromNetwork(network, ingredient, count, player, false);
    }

    /** Extract matching items, optionally without mutating the network. */
    public static ItemStack extractFromNetwork(INetwork network, Ingredient ingredient, int count,
                                               @Nullable ServerPlayer player, boolean simulate) {
        try {
            if (player != null) {
                var sec = network.getSecurityManager();
                if (sec != null && !sec.hasPermission(Permission.EXTRACT, player)) {
                    RsiCore.LOGGER.warn("[RSI] extractFromNetwork: player {} lacks EXTRACT permission",
                            player.getGameProfile().getName());
                    return ItemStack.EMPTY;
                }
            }
            var cache = network.getItemStorageCache();
            var list = cache == null ? null : cache.getList();
            if (list == null) return ItemStack.EMPTY;

            var snapshot = new ArrayList<ItemStack>();
            for (var entry : list.getStacks()) {
                ItemStack stored = entry.getStack();
                if (!stored.isEmpty() && MaterialMatcher.matchesIngredient(ingredient, stored)) {
                    snapshot.add(stored.copy());
                }
            }

            Action action = simulate ? Action.SIMULATE : Action.PERFORM;
            int remaining = count;
            ItemStack result = ItemStack.EMPTY;
            for (ItemStack template : snapshot) {
                if (remaining <= 0) break;
                int take = Math.min(remaining, template.getCount());
                ItemStack extracted = network.extractItem(template.copyWithCount(1), take, action);
                if (!extracted.isEmpty()) {
                    remaining -= extracted.getCount();
                    if (result.isEmpty()) result = extracted;
                    else result.grow(extracted.getCount());
                }
            }

            if (result.getCount() >= count) return result;
            if (!result.isEmpty() && !simulate) {
                RsiCore.LOGGER.warn("[RSI] extractFromNetwork: partial extraction — requested {} but only got {}",
                        count, result.getCount());
                ItemStack refunding = result.copy();
                ItemStack refund = InternalStorageWrite.run(
                        () -> network.insertItem(refunding, refunding.getCount(), Action.PERFORM));
                if (!refund.isEmpty()) {
                    RsiCore.LOGGER.error("[RSI] partial extraction refund was rejected: {} x{}",
                            itemId(refund), refund.getCount());
                }
            }
            return ItemStack.EMPTY;
        } catch (Exception e) {
            RsiCore.LOGGER.error("[RSI] extractFromNetwork error — items may have been lost", e);
            return ItemStack.EMPTY;
        }
    }

    private static String itemId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "empty";
        var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return id != null ? id.toString() : "unknown";
    }
}
