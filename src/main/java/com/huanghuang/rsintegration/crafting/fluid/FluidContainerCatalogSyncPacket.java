package com.huanghuang.rsintegration.crafting.fluid;

import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.network.CraftClientPacketBridge;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** 服务端生成的容器目录分块同步包。 */
public final class FluidContainerCatalogSyncPacket {
    private static final int MAX_RECIPES_PER_CHUNK = 64;
    private static final int MAX_CHUNKS = 4_096;

    private final UUID transferId;
    private final int chunkIndex;
    private final int chunkCount;
    private final List<FluidContainerRecipe> recipes;

    private FluidContainerCatalogSyncPacket(UUID transferId,
                                            int chunkIndex, int chunkCount,
                                            List<FluidContainerRecipe> recipes) {
        this.transferId = transferId;
        this.chunkIndex = chunkIndex;
        this.chunkCount = chunkCount;
        this.recipes = List.copyOf(recipes);
    }

    static FluidContainerCatalogSyncPacket snapshot(UUID transferId, int chunkIndex,
                                                     int chunkCount,
                                                     List<FluidContainerRecipe> recipes) {
        return new FluidContainerCatalogSyncPacket(transferId, chunkIndex, chunkCount, recipes);
    }

    public UUID transferId() {
        return transferId;
    }

    public int chunkIndex() {
        return chunkIndex;
    }

    public int chunkCount() {
        return chunkCount;
    }

    public List<FluidContainerRecipe> recipes() {
        return recipes;
    }

    public static void encode(FluidContainerCatalogSyncPacket packet, FriendlyByteBuf buffer) {
        buffer.writeUUID(packet.transferId);
        buffer.writeVarInt(packet.chunkIndex);
        buffer.writeVarInt(packet.chunkCount);
        buffer.writeVarInt(packet.recipes.size());
        for (FluidContainerRecipe recipe : packet.recipes) {
            buffer.writeResourceLocation(recipe.getId());
            buffer.writeBoolean(recipe.filling());
            buffer.writeItem(recipe.emptyContainer());
            buffer.writeItem(recipe.filledContainer());
            recipe.fluid().writeToPacket(buffer);
        }
    }

    public static FluidContainerCatalogSyncPacket decode(FriendlyByteBuf buffer) {
        UUID transferId = buffer.readUUID();
        int chunkIndex = buffer.readVarInt();
        int chunkCount = buffer.readVarInt();
        int size = buffer.readVarInt();
        if (chunkCount < 1 || chunkCount > MAX_CHUNKS
                || chunkIndex < 0 || chunkIndex >= chunkCount
                || size < 0 || size > MAX_RECIPES_PER_CHUNK) {
            throw new IllegalArgumentException("流体目录同步分块无效");
        }
        List<FluidContainerRecipe> recipes = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            var id = buffer.readResourceLocation();
            boolean filling = buffer.readBoolean();
            var empty = buffer.readItem();
            var filled = buffer.readItem();
            FluidStack fluid = FluidStack.readFromPacket(buffer);
            if (!"rs_integration".equals(id.getNamespace())
                    || !id.getPath().startsWith("fluid_container/")
                    || empty.isEmpty() || filled.isEmpty() || fluid.isEmpty()) {
                throw new IllegalArgumentException("流体目录配方无效：" + id);
            }
            recipes.add(new FluidContainerRecipe(id, filling, empty, filled, fluid,
                    FluidTokenItem.token(fluid)));
        }
        return snapshot(transferId, chunkIndex, chunkCount, recipes);
    }

    public static void handle(FluidContainerCatalogSyncPacket packet,
                              Supplier<NetworkEvent.Context> supplier) {
        CraftClientPacketBridge.enqueue(packet, supplier);
    }

    public static void register() {
        FluidContainerCatalog.setPublishBroadcaster(FluidContainerCatalogSyncPacket::broadcast);
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.FLUID_CONTAINER_CATALOG_SYNC,
                FluidContainerCatalogSyncPacket.class,
                FluidContainerCatalogSyncPacket::encode,
                FluidContainerCatalogSyncPacket::decode,
                FluidContainerCatalogSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        MinecraftForge.EVENT_BUS.addListener(FluidContainerCatalogSyncPacket::onPlayerLoggedIn);
    }

    public static void broadcast(MinecraftServer server, List<FluidContainerRecipe> recipes) {
        if (server.getPlayerList() == null) return;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) sendTo(player, recipes);
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) sendTo(player);
    }

    private static void sendTo(ServerPlayer player) {
        var recipes = FluidContainerCatalog.publishedRecipes(player.serverLevel());
        if (recipes != null) sendTo(player, recipes);
    }

    private static void sendTo(ServerPlayer player, List<FluidContainerRecipe> recipes) {
        if (player.connection.connection.isMemoryConnection()) return;
        UUID transferId = UUID.randomUUID();
        int chunkCount = Math.max(1, (recipes.size() + MAX_RECIPES_PER_CHUNK - 1) / MAX_RECIPES_PER_CHUNK);
        if (chunkCount > MAX_CHUNKS) {
            throw new IllegalStateException("流体容器目录分块数超出上限：" + chunkCount);
        }
        for (int chunk = 0; chunk < chunkCount; chunk++) {
            int from = chunk * MAX_RECIPES_PER_CHUNK;
            int to = Math.min(from + MAX_RECIPES_PER_CHUNK, recipes.size());
            var packet = snapshot(transferId, chunk, chunkCount, recipes.subList(from, to));
            NetworkHandler.CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), packet);
        }
    }
}
