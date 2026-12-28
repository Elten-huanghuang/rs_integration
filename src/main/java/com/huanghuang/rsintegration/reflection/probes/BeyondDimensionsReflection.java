package com.huanghuang.rsintegration.reflection.probes;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageDiscoveryResult;
import com.huanghuang.rsintegration.storage.StorageDiscoveryStatus;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageResolutionResult;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageResolutionStatus;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.StorageItemChangeListener;
import com.huanghuang.rsintegration.storage.StorageItemSubscription;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.minecraftforge.fluids.FluidStack;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import javax.annotation.Nullable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import com.huanghuang.rsintegration.util.ModIds;
import java.util.OptionalInt;
import java.util.function.BiFunction;
import net.minecraftforge.registries.ForgeRegistries;

public final class BeyondDimensionsReflection {
    private static final String NET = BdInventoryAccess.NETWORK;
    private static final String TERMINAL_MENU = "com.wintercogs.beyonddimensions.common.menu.DimensionsNetMenu";
    private static final String KEY = "com.wintercogs.beyonddimensions.api.storage.key.impl.ItemStackKey";
    private static final String FLUID_KEY = "com.wintercogs.beyonddimensions.api.storage.key.impl.FluidStackKey";
    @Nullable
    public static StorageReference terminalReference(ServerPlayer player, int menuId) {
        var menu = player.containerMenu;
        if (menu == null || menu.containerId != menuId) return null;
        try {
            Class<?> type = Class.forName(TERMINAL_MENU);
            if (!type.isInstance(menu) || !menu.stillValid(player)) return null;
            Object storage = type.getField("storage").get(menu);
            Object net = storage == null ? null : storage.getClass().getMethod("getNet").invoke(storage);
            if (net == null) return null;
            int id = ((Number) net.getClass().getMethod("getId").invoke(net)).intValue();
            if (id < 0 || !isCurrentNetwork(net, Integer.toString(id))) return null;
            return new StorageReference(new StorageBackendId("beyonddimensions"), Integer.toString(id));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return null;
        }
    }

    public static StorageResolutionResult resolvePrimary(ServerPlayer player, StorageBackendId id) {
        StorageResolutionResult primary;
        try {
            Object net = invokeStatic(NET, "getPrimaryNetFromPlayer", new Class<?>[]{Player.class}, player);
            primary = session(net, player, id);
        } catch (Exception | LinkageError e) {
            // 旧版 BD 可能没有默认网络接口，此时改用下面的发现流程。
            primary = StorageResolutionResult.failure(StorageResolutionStatus.FAILED);
        }
        if (primary.resolved()) return primary;

        // 默认网络接口只返回玩家的隐式网络，终端可以绑定其他网络，
        // 包括玩家索引中没有登记的网络。
        try {
            StorageDiscoveryResult discovered = discover(player, id);
            if (discovered.successful()) {
                for (StorageNetworkDescriptor descriptor : discovered.networks()) {
                    try {
                        int networkId = Integer.parseInt(descriptor.reference().networkId());
                        StorageResolutionResult resolved = resolveById(networkId, player, id);
                        if (resolved.resolved()) {
                            RsiCore.debug("[RSI-Storage] BD default fallback selected network {} for {}",
                                    networkId, player.getGameProfile().getName());
                            return resolved;
                        }
                    } catch (NumberFormatException ignored) {
                        // 跳过格式错误的描述，继续检查其他候选网络。
                    }
                }
            }
        } catch (Exception | LinkageError ignored) {
            // 发现流程也失败时，保留默认网络的失败原因。
        }
        return primary;
    }

    public static StorageDiscoveryResult discover(ServerPlayer player, StorageBackendId id) {        try {
            Object value = invokeStatic(NET, "getAllNetFromPlayer", new Class<?>[]{Player.class}, player);
            List<StorageNetworkDescriptor> networks = new ArrayList<>();
            if (value instanceof Collection<?> nets) {
                for (Object net : nets) {
                    addNetwork(networks, net, player, id);
                }
            }
            // 绑定物品本身是访问凭据，持有人不一定在网络的玩家索引中。
            for (int networkId : boundNetworkIds(player)) {
                Object net = invokeStatic(NET, "getNetFromId", new Class<?>[]{int.class}, networkId);
                addNetwork(networks, net, player, id);
            }
            RsiCore.debug("[RSI-Storage] BD discovery player={} networks={} refs={}",
                    player.getGameProfile().getName(), networks.size(),
                    networks.stream().map(network -> network.reference().networkId()).toList());
            return StorageDiscoveryResult.success(networks);
        } catch (Exception | LinkageError e) {
            return StorageDiscoveryResult.failure(StorageDiscoveryStatus.FAILED);
        }
    }

    public static StorageResolutionResult resolveById(int id, ServerPlayer player, StorageBackendId backendId) {        try {
            Object net = invokeStatic(NET, "getNetFromId", new Class<?>[]{int.class}, id);
            return session(net, player, backendId);
        } catch (Exception | LinkageError e) {
            return StorageResolutionResult.failure(StorageResolutionStatus.FAILED);
        }
    }

    public static boolean isCurrentNetwork(Object expected, String networkId) {
        return BdInventoryAccess.isCurrentNetwork(expected, networkId);
    }

    private static volatile BiFunction<Object, StorageReference, StorageSession> sessionFactory = (net, ref) -> null;

    public static void registerSessionFactory(BiFunction<Object, StorageReference, StorageSession> factory) {        if (factory != null) sessionFactory = factory;
    }

    private static StorageResolutionResult session(Object net, ServerPlayer player, StorageBackendId id) {
        if (net == null) return StorageResolutionResult.failure(StorageResolutionStatus.NOT_FOUND);
        try {
            int networkId = ((Number) net.getClass().getMethod("getId").invoke(net)).intValue();
            // BD 单独登记拥有者和管理员，他们不一定出现在 getPlayers() 中。
            boolean allowed = hasPlayerAccess(net, player)
                    || hasBoundNetworkItem(player, networkId);
            if (!allowed) return StorageResolutionResult.failure(StorageResolutionStatus.DENIED);
            StorageSession created = sessionFactory.apply(net, new StorageReference(id, Integer.toString(networkId)));
            return created == null ? StorageResolutionResult.failure(StorageResolutionStatus.FAILED)
                    : StorageResolutionResult.resolved(created);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return StorageResolutionResult.failure(StorageResolutionStatus.FAILED);
        }
    }

    public static boolean hasPlayerAccess(Object net, ServerPlayer player) throws ReflectiveOperationException {        Method owner = net.getClass().getMethod("isOwner",
                Player.class);
        Method manager = net.getClass().getMethod("isManager",
                Player.class);
        if (Boolean.TRUE.equals(owner.invoke(net, player))
                || Boolean.TRUE.equals(manager.invoke(net, player))) {
            return true;
        }
        Object members = net.getClass().getMethod("getPlayers").invoke(net);
        return members instanceof Set<?> set && set.contains(player.getUUID());
    }

    private static void addNetwork(List<StorageNetworkDescriptor> networks, Object net,
                                   ServerPlayer player, StorageBackendId id) {
        StorageResolutionResult result = session(net, player, id);
        if (!result.resolved()) return;
        StorageSession session = result.session().orElseThrow();
        StorageReference reference = session.reference();
        if (networks.stream().anyMatch(existing -> existing.reference().equals(reference))) return;
        networks.add(new StorageNetworkDescriptor(reference, reference.networkId(),
                networks.isEmpty(), session.capabilities()));
    }

    private static Set<Integer> boundNetworkIds(ServerPlayer player) {
        Set<Integer> ids = new HashSet<>();
        addBoundNetworkIds(ids, PlayerUtils.allCarriedStacks(player));
        return ids;
    }


    /** ?????????????????? */
    public static OptionalInt boundNetworkId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return OptionalInt.empty();
        var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        if (id == null || !ModIds.BEYOND_DIMENSIONS.equals(id.getNamespace())) {
            return OptionalInt.empty();
        }
        try {
            Class<?> netedItem = Class.forName(
                    "com.wintercogs.beyonddimensions.common.item.NetedItem", false,
                    BeyondDimensionsReflection.class.getClassLoader());
            if (!netedItem.isInstance(stack.getItem())) return OptionalInt.empty();
            Method getNetId = netedItem.getMethod("getNetId", ItemStack.class);
            int networkId = ((Number) getNetId.invoke(null, stack)).intValue();
            return networkId >= 0 ? OptionalInt.of(networkId) : OptionalInt.empty();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return OptionalInt.empty();
        }
    }

    private static void addBoundNetworkIds(Set<Integer> ids, Iterable<ItemStack> stacks) {
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) continue;
            try {
                Class<?> netedItem = Class.forName(
                        "com.wintercogs.beyonddimensions.common.item.NetedItem", false,
                        BeyondDimensionsReflection.class.getClassLoader());
                if (!netedItem.isInstance(stack.getItem())) continue;
                Method getNetId = netedItem.getMethod("getNetId", ItemStack.class);
                int networkId = ((Number) getNetId.invoke(null, stack)).intValue();
                if (networkId >= 0) ids.add(networkId);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
                // Ignore malformed or unrelated stacks and continue scanning
                // the remaining inventory entries.
            }
        }
    }

    public static boolean hasBoundNetworkItem(ServerPlayer player, int networkId) {        return boundNetworkIds(player).contains(networkId);
    }

    public static boolean isAuthorizedNetwork(ServerPlayer player, int networkId) {
        try {
            Object net = invokeStatic(NET, "getNetFromId", new Class<?>[]{int.class}, networkId);
            return net != null && (hasPlayerAccess(net, player) || hasBoundNetworkItem(player, networkId));
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    /** Returns whether BD still has a live network object for this id. */
    public static boolean networkExists(int networkId) {
        if (networkId < 0) return false;
        try {
            return invokeStatic(NET, "getNetFromId", new Class<?>[]{int.class}, networkId) != null;
        } catch (Exception | LinkageError e) {
            return false;
        }
    }

    private static Object invokeStatic(String className, String name, Class<?>[] types, Object... args) throws Exception {
        Class<?> type = Class.forName(className, false, BeyondDimensionsReflection.class.getClassLoader());
        return type.getMethod(name, types).invoke(null, args);
    }

    public static Object itemKey(ItemStack stack) throws Exception {        Class<?> type = Class.forName(KEY, false, BeyondDimensionsReflection.class.getClassLoader());
        Constructor<?> constructor = type.getConstructor(ItemStack.class);
        return constructor.newInstance(stack.copyWithCount(1));
    }

    public static Object fluidKey(Fluid fluid, long amount) throws Exception {        return fluidKey(new FluidStack(fluid, Math.toIntExact(amount)));
    }

    public static Object fluidKey(FluidStack fluid) throws Exception {        if (fluid.isEmpty()) throw new IllegalArgumentException("流体身份不能为空");
        Class<?> type = Class.forName(FLUID_KEY, false, BeyondDimensionsReflection.class.getClassLoader());
        Constructor<?> constructor = type.getConstructor(FluidStack.class);
        FluidStack identity = fluid.copy();
        identity.setAmount(1);
        return constructor.newInstance(identity);
    }

    public static FluidStack fluidStack(Object key) throws Exception {
        return BdInventoryAccess.fluidStack(key);
    }

    public static ItemStack keyStack(Object key) throws Exception {
        return BdInventoryAccess.itemStack(key, null);
    }

    public static ItemStack keyStack(Object key, Set<Item> itemTypes) throws Exception {
        return BdInventoryAccess.itemStack(key, itemTypes);
    }

    public static boolean isItemKey(Object key) {
        return BdInventoryAccess.isKind(key, ItemStack.class);
    }

    public static boolean isFluidKey(Object key) {
        return BdInventoryAccess.isKind(key, FluidStack.class);
    }

    public static long amount(Object keyAmount) throws Exception {
        return BdInventoryAccess.amount(keyAmount);
    }

    public static Object key(Object keyAmount) throws Exception {
        return BdInventoryAccess.key(keyAmount);
    }

    public static StorageItemSubscription subscribeItemChanges(Object network, Object storage, String networkId,
                                                               StorageItemChangeListener listener) throws Exception {
        if (listener instanceof StorageItemChangeListener.ReadOnlyView view) {
            return BdViewSubscriptions.open(network, storage, networkId, view);
        }
        return BdNativeChanges.open(network, storage, networkId, listener);
    }
}
