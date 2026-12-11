package com.huanghuang.rsintegration.network.machine;

import com.huanghuang.rsintegration.machine.actions.MachineManualActions;
import com.huanghuang.rsintegration.machine.bd.BeyondDimensionsMachineOperations;
import com.huanghuang.rsintegration.network.binding.MachineBindingService;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.network.gui.MachineInteractionAccess;
import com.huanghuang.rsintegration.storage.rs.RefinedStorageMachineOutput;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.network.NetworkEvent;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * 统一的快捷机器收货请求（RS 与 Beyond Dimensions 共用，服务端按绑定来源自动路由）。
 */
public record MachineCollectPacket(ResourceLocation dim, BlockPos pos, UUID bookId,
                                   MachineEndpointId endpointId, boolean toNetwork) {

    public void encode(FriendlyByteBuf buf) {
        buf.writeResourceLocation(dim);
        buf.writeBlockPos(pos);
        buf.writeUUID(bookId);
        endpointId.encode(buf);
        buf.writeBoolean(toNetwork);
    }

    public static MachineCollectPacket decode(FriendlyByteBuf buf) {
        return new MachineCollectPacket(
            buf.readResourceLocation(),
            buf.readBlockPos(),
            buf.readUUID(),
            MachineEndpointId.decode(buf),
            buf.readBoolean()
        );
    }

    public static void handle(MachineCollectPacket packet, Supplier<NetworkEvent.Context> ctx) {
        NetworkEvent.Context context = ctx.get();
        ServerPlayer player = context.getSender();
        if (player != null && !(player instanceof FakePlayer)) {
            context.enqueueWork(() -> packet.collect(player));
        }
        context.setPacketHandled(true);
    }

    private void collect(ServerPlayer player) {
        ItemStack connector = MachineBindingService.findCarriedConnector(player, bookId, endpointId, dim, pos);
        if (connector.isEmpty()) {
            MachineInteractionAccess.sendError(player, MachineInteractionAccess.Error.NOT_BOUND);
            return;
        }
        if (ModList.get().isLoaded(ModIds.BEYOND_DIMENSIONS) && BeyondDimensionsMachineOperations.isTerminal(connector)) {
            MachineManualActions.collect(player, dim, pos, toNetwork,
                    MachineManualActions.CollectionPolicy.BOUND_NETWORK,
                    () -> BeyondDimensionsMachineOperations.resolveOutput(player, connector));
        } else if (ModList.get().isLoaded(ModIds.REFINED_STORAGE)) {
            MachineManualActions.collect(player, dim, pos, toNetwork,
                    MachineManualActions.CollectionPolicy.CURRENT_NETWORK,
                    () -> RefinedStorageMachineOutput.resolve(player));
        } else {
            MachineManualActions.collect(player, dim, pos, toNetwork,
                    MachineManualActions.CollectionPolicy.BOUND_NETWORK, Optional::empty);
        }
    }
}
