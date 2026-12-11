package com.huanghuang.rsintegration.machine.bd;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.storage.StorageBackendDescriptors;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.service.StorageRestockSupport;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.util.Optional;
import java.util.function.UnaryOperator;

/** BD 绑定机器的服务端操作。 */
public final class BeyondDimensionsMachineOperations {
    private BeyondDimensionsMachineOperations() {}

    public static boolean isTerminal(ItemStack stack) {
        return StorageRestockSupport.isBeyondDimensionsTerminal(stack);
    }

    /** 检查玩家随身携带的 BD 终端是否绑定了目标机器。 */
    public static boolean hasBinding(ServerPlayer player, ResourceLocation dim, BlockPos pos) {
        for (ItemStack stack : PlayerUtils.allCarriedStacks(player)) {
            if (isTerminal(stack) && BindingStorage.hasBinding(player.server, stack, dim, pos)) return true;
        }
        return false;
    }

    /** 通过已验证的 BD 终端会话入库。 */
    public static Optional<UnaryOperator<ItemStack>> resolveOutput(
            ServerPlayer player, ItemStack terminal) {
        int networkId = StorageRestockSupport.beyondDimensionsBoundNetworkId(terminal).orElse(-1);
        if (networkId < 0) return Optional.empty();
        return CraftStorageEndpoints.resolve(new StorageReference(
                        StorageBackendDescriptors.BEYOND_DIMENSIONS.backendId(),
                        Integer.toString(networkId)), player)
                .map(endpoint -> output -> endpoint.insert(player, output, false).remainder().orElse(output));
    }
}
