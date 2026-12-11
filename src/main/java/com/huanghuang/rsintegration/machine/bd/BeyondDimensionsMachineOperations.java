package com.huanghuang.rsintegration.machine.bd;

import com.huanghuang.rsintegration.crafting.endpoint.resolver.CraftStorageEndpoints;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.transfer.PlayerUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.Optional;
import java.util.function.UnaryOperator;

/** BD 绑定机器的服务端操作。 */
public final class BeyondDimensionsMachineOperations {
    private static final ResourceLocation BD_TERMINAL =
            ResourceLocation.fromNamespaceAndPath("beyonddimensions", "net_terminal_item");
    private static final StorageBackendId BD_BACKEND = new StorageBackendId("beyonddimensions");

    private BeyondDimensionsMachineOperations() {}

    public static boolean isTerminal(ItemStack stack) {
        return BD_TERMINAL.equals(ForgeRegistries.ITEMS.getKey(stack.getItem()));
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
        int networkId = readNetworkId(terminal);
        if (networkId < 0) return Optional.empty();
        return CraftStorageEndpoints.resolve(new StorageReference(BD_BACKEND, Integer.toString(networkId)), player)
                .map(endpoint -> output -> endpoint.insert(player, output, false).remainder().orElse(output));
    }

    private static int readNetworkId(ItemStack stack) {
        // BD derives the network id through NetedItem#getNetId rather than a
        // stable public NBT contract. Keep the optional class isolated here so
        // RS-only installations never link BD classes.
        try {
            Class<?> netedItem = Class.forName(
                    "com.wintercogs.beyonddimensions.common.item.NetedItem", false,
                    BeyondDimensionsMachineOperations.class.getClassLoader());
            if (!netedItem.isInstance(stack.getItem())) return -1;
            Object value = netedItem.getMethod("getNetId", ItemStack.class).invoke(null, stack);
            return value instanceof Number number ? number.intValue() : -1;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            return -1;
        }
    }

}
