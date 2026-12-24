package com.huanghuang.rsintegration.crafting.endpoint.resolver;
import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import com.huanghuang.rsintegration.storage.StorageBackendRuntime;

import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.binding.RSAltarBindingResolver;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.storage.StorageSession;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageBackend;
import com.huanghuang.rsintegration.util.ModIds;

import javax.annotation.Nonnull;
import java.util.List;
import java.util.Optional;
import com.refinedmods.refinedstorage.api.network.INetwork;
import net.minecraftforge.fml.ModList;
import javax.annotation.Nullable;
import com.huanghuang.rsintegration.network.binding.AltarBindingRegistry;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;

/** Resolves the backend-selected storage endpoint for recursive crafting. */
public final class CraftStorageEndpoints {
    public static void registerRuntimeHooks() {
        AltarBindingRegistry.registerStorageAvailabilityCheck(
                (reference, player) -> resolve(reference, player).isPresent());
    }

    /** 仅在确认 Refined Storage 存在后调用，避免无 RS 环境解析 INetwork 方法引用。 */
    public static void registerRefinedStorageHooks() {
        PlayerUtils.registerNetworkEndpointResolver(
                CraftStorageEndpoints::fromResolvedNetwork);
    }

    private CraftStorageEndpoints() {}

    /**
     * 把已经由 RS 原生入口解析出的网络接入正式后端会话。
     *
     * <p>该方法不会创建第二套存储实现；所有快照、权限和操作都归
     * {@link RefinedStorageBackend} 创建的 {@link StorageSession} 所有。</p>
     */
    public static CraftStorageEndpoint fromResolvedNetwork(@Nonnull INetwork network) {
        return new SessionCraftStorageEndpoint(new RefinedStorageBackend().openSession(network));
    }

    /** 判断结构化端点是否代表 Refined Storage，而不暴露其原生网络对象。 */
    public static boolean isRefinedStorage(@Nullable CraftStorageEndpoint endpoint) {
        if (endpoint == null || endpoint.session() == null) return false;
        try {
            return "refinedstorage".equals(
                    endpoint.session().reference().backendId().value());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 判断结构化端点是否代表 Beyond Dimensions。 */
    public static boolean isBeyondDimensions(@Nullable CraftStorageEndpoint endpoint) {
        if (endpoint == null || endpoint.session() == null) return false;
        try {
            return "beyonddimensions".equals(
                    endpoint.session().reference().backendId().value());
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
    }

    /** 从正式端点提取并合并同一运行时片段，供原生 GUI 兼容逻辑使用。 */
    @Nonnull
    public static ItemStack extractExact(@Nonnull CraftStorageEndpoint endpoint,
                                         @Nonnull ServerPlayer player,
                                         @Nonnull ItemStack template,
                                         int amount,
                                         boolean simulate) {
        var result = endpoint.extractExact(player, template, amount, simulate);
        return result.extractedStacks().stream().reduce(ItemStack.EMPTY, (left, right) -> {
            if (left.isEmpty()) return right.copy();
            ItemStack merged = left.copy();
            if (ItemStack.isSameItemSameTags(merged, right)) merged.grow(right.getCount());
            return merged;
        });
    }

    /**
     * Returns the first backend-default session in registry order. Backend
     * selection remains centralized in StorageBackendRegistry; this helper does
     * not inspect or reference any native storage implementation.
     */
    public static Optional<CraftStorageEndpoint> resolveDefault(@Nonnull ServerPlayer player) {
        List<StorageSession> sessions =
                StorageBackendRuntime.global().registry().resolveDefaultSessionsForPlayer(player);
        if (!sessions.isEmpty()) {
            return Optional.of(new SessionCraftStorageEndpoint(sessions.get(0)));
        }

        // Some backends (notably BD) distinguish a player's primary network
        // from networks the player can access.  A player can therefore have
        // a valid network while no primary network is selected.  Resolve the
        // first authorized discovery descriptor rather than treating that
        // state as "no storage".
        for (var descriptor : StorageBackendRuntime.global().registry()
                .discoverNetworksForPlayer(player)) {
            Optional<CraftStorageEndpoint> resolved = resolve(descriptor.reference(), player);
            if (resolved.isPresent()) return resolved;
        }
        return Optional.empty();
    }

    /** Resolves an explicit machine binding without leaking its native storage type. */
    public static Optional<CraftStorageEndpoint> resolveBinding(
            @Nonnull ServerPlayer player,
            @Nullable ResourceKey<Level> dimension,
            @Nullable BlockPos position) {
        if (!isRefinedStorageLoaded()
                || dimension == null || position == null) return Optional.empty();
        INetwork network = RSAltarBindingResolver.resolveNetworkForAltar(
                player, dimension, position);
        return network == null ? Optional.empty()
                : Optional.of(fromResolvedNetwork(network));
    }

    /** Resolves a persisted backend-qualified reference without exposing native backend types. */
    public static Optional<CraftStorageEndpoint> resolve(@Nonnull StorageReference reference,
                                                          @Nonnull ServerPlayer player) {
        // A persisted RS coordinate is a locator, not an authorization token.
        // Require the same network to be authenticated by a current terminal,
        // active grid, side-panel listener, or explicit machine binding.
        boolean refinedStorage = "refinedstorage".equals(reference.backendId().value());
        if (refinedStorage && !isRefinedStorageLoaded()) {
            return Optional.empty();
        }
        if (refinedStorage) {
            boolean currentAccess = RSIntegrationNetwork.hasCurrentNetworkAccess(player, reference);
            if (!currentAccess) {
                // Packets created by pre-v1 builds may still carry the old
                // raw BlockPos reference. It is not safe to parse that value
                // as a locator, but a currently authenticated RS terminal is
                // an explicit credential and can refresh it to the canonical
                // session reference. Do not use a retained side-panel value
                // or another backend as this recovery source.
                INetwork current = RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(player);
                if (current != null && !reference.networkId().startsWith("v1|")) {
                    CraftStorageEndpoint refreshed = fromResolvedNetwork(current);
                    RsiCore.LOGGER.info(
                            "[RSI-Storage] refreshed legacy RS reference player={} old={} new={}",
                            player.getGameProfile().getName(), reference.networkId(),
                            refreshed.session().reference().networkId());
                    return Optional.of(refreshed);
                }
                RsiCore.LOGGER.debug(
                        "[RSI-Storage] rejected RS reference without current access player={} id={}",
                        player.getGameProfile().getName(), reference.networkId());
                return Optional.empty();
            }
        }
        Optional<CraftStorageEndpoint> resolved = StorageBackendRuntime.global().registry().resolve(reference, player)
                .session()
                .map(SessionCraftStorageEndpoint::new);
        if (resolved.isPresent()) return resolved;

        // A legacy reference may still survive in an old client packet even
        // when the first access check did not run (for example during a
        // protocol upgrade). Refresh that form from the current RS credential
        // only. Canonical v1 references remain strict to preserve selection
        // between multiple RS networks.
        if (refinedStorage
                && !reference.networkId().startsWith("v1|")) {
            INetwork current = RSIntegrationNetwork.resolveCurrentNetworkFromPlayer(player);
            if (current != null) {
                CraftStorageEndpoint refreshed = fromResolvedNetwork(current);
                RsiCore.LOGGER.info(
                        "[RSI-Storage] refreshed unavailable RS reference from current credential player={} old={} new={}",
                        player.getGameProfile().getName(), reference.networkId(),
                        refreshed.session().reference().networkId());
                return Optional.of(refreshed);
            }
        }
        return Optional.empty();
    }

    private static boolean isRefinedStorageLoaded() {
        ModList mods = ModList.get();
        return mods != null && mods.isLoaded(ModIds.REFINED_STORAGE);
    }
}
