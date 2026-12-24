package com.huanghuang.rsintegration.storage.service;

import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageBackendRuntime;
import com.huanghuang.rsintegration.storage.StorageDiscoveryResult;
import com.huanghuang.rsintegration.storage.StorageDiscoveryStatus;
import com.huanghuang.rsintegration.storage.StorageNetworkDescriptor;
import com.huanghuang.rsintegration.storage.StorageOperationResult;
import com.huanghuang.rsintegration.storage.StorageOperationStatus;
import com.huanghuang.rsintegration.storage.StoragePermission;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.StorageResolutionResult;
import com.huanghuang.rsintegration.storage.StorageResolutionStatus;

import com.huanghuang.rsintegration.crafting.endpoint.CraftStorageEndpoint;
import com.huanghuang.rsintegration.crafting.endpoint.SessionCraftStorageEndpoint;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.RSIntegrationNetwork;
import com.huanghuang.rsintegration.reflection.probes.BeyondDimensionsReflection;
import com.huanghuang.rsintegration.util.CuriosAccess;
import com.huanghuang.rsintegration.util.ItemStackUtils;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.function.BiPredicate;

/** 界面补货共用的提取工具，不依赖具体存储后端。 */
public final class StorageRestockSupport {
    private static final StorageBackendId BEYOND_DIMENSIONS = StorageBackendDescriptors.BEYOND_DIMENSIONS.backendId();
    private static final ResourceLocation BEYOND_DIMENSIONS_TERMINAL =
            ResourceLocation.fromNamespaceAndPath(
                    ModIds.BEYOND_DIMENSIONS, ModIds.BEYOND_DIMENSIONS_TERMINAL_ITEM_PATH);

    private StorageRestockSupport() {}

    public static Optional<CraftStorageEndpoint> resolve(ServerPlayer player) {
        return resolveForRetrieval(player).session().map(SessionCraftStorageEndpoint::new);
    }

    /** 保留原生网络选择顺序；无法选定存储端点时保留失败原因。 */
    public static StorageResolutionResult resolveForRetrieval(ServerPlayer player) {        var registry = StorageBackendRuntime.global().registry();
        StorageResolutionStatus failure = StorageResolutionStatus.NOT_FOUND;
        // 手持超越维度终端表示玩家明确选网，避免操作被默认优先的 RS 网络截走。
        OptionalInt heldNetwork = beyondDimensionsNetworkId(player.getMainHandItem());
        if (heldNetwork.isEmpty()) {
            heldNetwork = beyondDimensionsNetworkId(player.getOffhandItem());
        }
        // 饰品栏中的超越维度终端同样是访问凭据，优先于默认网络。
        if (heldNetwork.isEmpty()) {
            for (ItemStack stack : CuriosAccess.stacks(player)) {
                heldNetwork = beyondDimensionsNetworkId(stack);
                if (heldNetwork.isPresent()) break;
            }
        }
        if (heldNetwork.isPresent()) {
            StorageResolutionResult held = registry.resolve(
                    new StorageReference(BEYOND_DIMENSIONS,
                            Integer.toString(heldNetwork.getAsInt())), player);
            if (held.resolved()) return held;
            failure = preferFailure(failure, held.status());
        }
        if (isBeyondDimensionsTerminalMenu(player)) {
            for (StorageNetworkDescriptor descriptor : registry.discoverNetworksForPlayer(player)) {
                if (!BEYOND_DIMENSIONS.equals(descriptor.reference().backendId())) continue;
                StorageResolutionResult result = registry.resolve(descriptor.reference(), player);
                if (result.resolved()) return result;
                failure = preferFailure(failure, result.status());
            }
        }
        for (var candidate : registry.resolveDefaultResultsForPlayer(player)) {
            StorageResolutionResult result = candidate.result();
            if (result.resolved()) return result;
            failure = preferFailure(failure, result.status());
        }
        for (var candidate : registry.discoverAllNetworksForPlayer(player)) {
            StorageDiscoveryResult discovery = candidate.result();
            if (discovery.status() == StorageDiscoveryStatus.FAILED) failure = StorageResolutionStatus.FAILED;
            if (discovery.status() == StorageDiscoveryStatus.DENIED) {
                failure = preferFailure(failure, StorageResolutionStatus.DENIED);
            }
            for (StorageNetworkDescriptor descriptor : discovery.networks()) {
                // 发现 RS 网络坐标不等于玩家具备该网络的访问凭据。
                if ("refinedstorage".equals(descriptor.reference().backendId().value())
                        && !RSIntegrationNetwork
                                .hasCurrentNetworkAccess(player, descriptor.reference())) continue;
                StorageResolutionResult result = registry.resolve(descriptor.reference(), player);
                if (result.resolved()) return result;
                failure = preferFailure(failure, result.status());
            }
        }
        return StorageResolutionResult.failure(failure);
    }

    private static StorageResolutionStatus preferFailure(StorageResolutionStatus current,
                                                          StorageResolutionStatus candidate) {
        if (candidate == StorageResolutionStatus.FAILED || current == StorageResolutionStatus.FAILED) {
            return StorageResolutionStatus.FAILED;
        }
        if (candidate == StorageResolutionStatus.DENIED) return candidate;
        return current;
    }

    private static boolean isBeyondDimensionsTerminalMenu(ServerPlayer player) {
        return player.containerMenu != null
                && isBeyondDimensionsTerminalMenuClass(player.containerMenu.getClass().getName());
    }

    /** 识别 BD 0.7（DimensionsCraftMenuTerminal）与 0.8/0.9（DimensionsNetMenu / DimensionsNetTerminalMenu）终端菜单。 */
    public static boolean isBeyondDimensionsTerminalMenuClass(String className) {
        if (className == null || !className.startsWith("com.wintercogs.beyonddimensions.common.menu.")) {
            return false;
        }
        return className.endsWith("DimensionsCraftMenuTerminal")
                || className.endsWith("DimensionsNetMenu")
                || className.endsWith("DimensionsNetTerminalMenu");
    }

    private static OptionalInt beyondDimensionsNetworkId(ItemStack stack) {
        if (!isBeyondDimensionsTerminal(stack)) return OptionalInt.empty();
        return beyondDimensionsBoundNetworkId(stack);
    }

    /** 判断物品是否为超越维度网络终端。 */
    public static boolean isBeyondDimensionsTerminal(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && BEYOND_DIMENSIONS_TERMINAL.equals(ForgeRegistries.ITEMS.getKey(stack.getItem()));
    }

    /** 通过超越维度的接口读取绑定网络编号，避免依赖内部 NBT 格式。 */
    public static OptionalInt beyondDimensionsBoundNetworkId(ItemStack stack) {
        return BeyondDimensionsReflection.boundNetworkId(stack);
    }

    public static boolean canExtract(CraftStorageEndpoint endpoint, ServerPlayer player) {
        return endpoint != null && endpoint.session().hasPermission(player, StoragePermission.EXTRACT);
    }

    public static ItemStack extract(CraftStorageEndpoint endpoint, ServerPlayer player,
                                    ItemStack template, int amount) {
        return extractOutcome(endpoint, player, template, amount).stack();
    }

    /** 补入同一个槽位时，后端键相同的返回物品也必须能与模板正常堆叠。 */
    public static ItemStack extractStackable(CraftStorageEndpoint endpoint, ServerPlayer player,
                                             ItemStack template, int amount) {
        return extractOutcome(endpoint, player, template, amount, true).stack();
    }

    public record Extraction(ItemStack stack, boolean confirmedMissing, boolean failed) {
        public Extraction(ItemStack stack, boolean confirmedMissing) {
            this(stack, confirmedMissing, false);
        }
    }

    public static Extraction extractOutcome(CraftStorageEndpoint endpoint, ServerPlayer player,
                                            ItemStack template, int amount) {
        return extractOutcome(endpoint, player, template, amount, false);
    }

    private static Extraction extractOutcome(CraftStorageEndpoint endpoint, ServerPlayer player,
                                             ItemStack template, int amount, boolean requireStackable) {
        if (endpoint == null || template == null || template.isEmpty() || amount <= 0) {
            return new Extraction(ItemStack.EMPTY, false, true);
        }
        StorageOperationResult result = endpoint.extractExact(player, template, amount, false);
        refund(endpoint, player, result.recoveryStacks(), "recovery");
        List<ItemStack> extracted = result.extractedStacks();
        ItemStack merged = mergeExactStacks(template, extracted,
                (left, right) -> (!requireStackable || ItemStack.isSameItemSameTags(left, right))
                        && endpoint.session().itemKey(left)
                        .equals(endpoint.session().itemKey(right)));
        if (merged.isEmpty() && !extracted.isEmpty()) {
            refund(endpoint, player, extracted, "invalid exact extraction");
        }
        boolean missing = confirmedMissing(result);
        boolean failed = !missing && (merged.isEmpty() || !(result.complete()
                || result.status() == StorageOperationStatus.PARTIAL));
        return new Extraction(merged, missing, failed);
    }

    public static boolean confirmedMissing(StorageOperationResult result) {
        return result.kind() == StorageOperationResult.Kind.EXTRACT
                && result.status() == StorageOperationStatus.NOT_FOUND
                && result.transferredAmount().orElse(-1L) == 0L
                && result.recoveryStacks().isEmpty();
    }

    public static ItemStack mergeExactStacks(ItemStack template, List<ItemStack> stacks,                                      BiPredicate<ItemStack, ItemStack> sameIdentity) {
        if (template == null || template.isEmpty() || stacks == null || sameIdentity == null) {
            return ItemStack.EMPTY;
        }
        ItemStack merged = ItemStack.EMPTY;
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) continue;
            if (!sameIdentity.test(template, stack)) return ItemStack.EMPTY;
            if (merged.isEmpty()) merged = stack.copy();
            else merged.grow(stack.getCount());
        }
        return merged;
    }

    public static boolean refund(CraftStorageEndpoint endpoint, ServerPlayer player,                          List<ItemStack> stacks, String reason) {
        boolean known = true;
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) continue;
            StorageOperationResult result;
            try {
                result = CraftStorageEndpoint.insertInternal(endpoint, player, stack, false);
            } catch (RuntimeException | LinkageError failure) {
                RsiCore.LOGGER.error("[RSI-Restock] {} refund failed for {}", reason, stack, failure);
                known = false;
                continue;
            }
            Optional<ItemStack> knownRemainder = result.remainder();
            if (knownRemainder.isEmpty()) {
                RsiCore.LOGGER.error(
                        "[RSI-Restock] {} refund became indeterminate for {} x{}",
                        reason, ItemStackUtils.registryId(stack), stack.getCount());
                known = false;
                continue;
            }
            ItemStack remainder = knownRemainder.orElse(ItemStack.EMPTY);
            if (!remainder.isEmpty()) {
                RsiCore.LOGGER.error(
                        "[RSI-Restock] {} refund left {} x{}; dropping remainder",
                        reason, ItemStackUtils.registryId(remainder), remainder.getCount());
                player.drop(remainder, false);
            }
        }
        return known;
    }
}
