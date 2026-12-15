package com.huanghuang.rsintegration.feature.worldpick;

import com.huanghuang.rsintegration.api.RSIItemRetrieval;
import com.huanghuang.rsintegration.api.RSIItemRetrieval.*;
import com.huanghuang.rsintegration.core.RsiCore;
import com.huanghuang.rsintegration.network.packet.NetworkPacketIds;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

/** 世界选块走通用存储服务；回执只携带请求编号和交付结果。 */
public record WorldPickPacket(long id, int slot, ItemStack target) {
    public WorldPickPacket {
        target = target.copyWithCount(1);
    }

    public static void register() {
        PacketRegistrar.registerC2S(NetworkPacketIds.WORLD_PICK, WorldPickPacket.class,
                WorldPickPacket::encode, WorldPickPacket::decode, WorldPickPacket::handle);
        PacketRegistrar.registerS2C(NetworkPacketIds.WORLD_PICK_RESULT, Reply.class,
                Reply::encode, Reply::decode);
    }

    void encode(FriendlyByteBuf buf) {
        buf.writeVarLong(id).writeByte(slot);
        buf.writeItem(target);
    }

    static WorldPickPacket decode(FriendlyByteBuf buf) {
        return new WorldPickPacket(buf.readVarLong(), buf.readUnsignedByte(), buf.readItem());
    }

    static void handle(ServerPlayer player, WorldPickPacket packet) {
        Result result;
        try {
            result = packet.retrieve(player);
        } catch (RuntimeException e) {
            RsiCore.LOGGER.warn("[RSI] World pick failed for {}", player.getUUID(), e);
            result = new Result(Status.INDETERMINATE, 0);
        }
        PacketRegistrar.sendToPlayer(player, new Reply(packet.id, result));
    }

    Result retrieve(ServerPlayer player) {
        if (target.isEmpty() || player.isCreative() || player.isSpectator()
                || slot < 0 || slot >= 9 || slot != player.getInventory().selected) {
            return new Result(Status.INVALID_REQUEST, 0);
        }
        // 超越维度可能已处理同一次选块。不要重复提取，也不要覆盖刚切换的手持物。
        ItemStack hand = player.getMainHandItem();
        if (!hand.isEmpty()) {
            return ItemStack.isSameItemSameTags(hand, target) && hand.areCapsCompatible(target)
                    ? new Result(Status.SUCCESS, hand.getCount())
                    : new Result(Status.INVALID_REQUEST, 0);
        }
        return RSIItemRetrieval.retrieve(new Request(player, target, target.getMaxStackSize(),
                Scene.WORLD_PICK, Intent.STACK, new SelectedHotbar(slot), Fallback.REGISTERED));
    }

    public record Reply(long id, Result result) {
        void encode(FriendlyByteBuf buf) {
            buf.writeVarLong(id);
            buf.writeEnum(result.status());
            buf.writeVarInt(result.deliveredCount());
        }

        static Reply decode(FriendlyByteBuf buf) {
            return new Reply(buf.readVarLong(), new Result(buf.readEnum(Status.class), buf.readVarInt()));
        }
    }
}
