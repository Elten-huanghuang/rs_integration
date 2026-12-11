package com.huanghuang.rsintegration.network.transfer;

import com.huanghuang.rsintegration.api.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.storage.ContainerTransferLogic;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.fml.ModList;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.common.util.FakePlayer;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Supplier;

public final class StoreAllPacket {
    public static final int SPACE_MASK = 0x10;
    private static final int SHIFT = 0x01;
    private static final int CONTROL = 0x02;
    private static final int ALT = 0x04;
    private static final int SUPER = 0x08;
    private static final int KNOWN_MODIFIERS = SHIFT | CONTROL | ALT | SUPER | SPACE_MASK;

    // 0 = RS Network, 1 = Backpack, 2 = Beyond Dimensions
    private final byte mode;
    private final int modifierMask;

    public StoreAllPacket(byte mode) {
        this(mode, 0);
    }

    public StoreAllPacket(byte mode, int modifierMask) {
        this.mode = mode;
        this.modifierMask = modifierMask;
    }

    public static void encode(StoreAllPacket pkt, FriendlyByteBuf buf) {
        buf.writeByte(pkt.mode);
        buf.writeByte(pkt.modifierMask);
    }

    public static StoreAllPacket decode(FriendlyByteBuf buf) {
        return new StoreAllPacket(buf.readByte(), buf.readUnsignedByte());
    }

    private Set<Modifier> modifiers() {
        EnumSet<Modifier> keys = EnumSet.noneOf(Modifier.class);
        if ((modifierMask & SHIFT) != 0) keys.add(Modifier.SHIFT);
        if ((modifierMask & CONTROL) != 0) keys.add(Modifier.CONTROL);
        if ((modifierMask & ALT) != 0) keys.add(Modifier.ALT);
        if ((modifierMask & SUPER) != 0) keys.add(Modifier.SUPER);
        if ((modifierMask & SPACE_MASK) != 0) keys.add(Modifier.SPACE);
        return keys;
    }

    public static void handle(StoreAllPacket pkt, Supplier<NetworkEvent.Context> ctxSupplier) {
        NetworkEvent.Context ctx = ctxSupplier.get();
        ServerPlayer player = ctx.getSender();
        if (player == null) {
            ctx.setPacketHandled(true);
            return;
        }
        if (player instanceof FakePlayer) {
            ctx.setPacketHandled(true);
            return;
        }
        ctx.enqueueWork(() -> {
            if (!RSIntegrationConfig.ENABLE_CONTAINER_TRANSFER.get()) return;

            if (pkt.mode < 0 || pkt.mode > 2 || (pkt.modifierMask & ~KNOWN_MODIFIERS) != 0) return;
            if (pkt.mode == 0 && !ModList.get().isLoaded(ModIds.REFINED_STORAGE)) return;
            if (pkt.mode == 1 && !ModList.get().isLoaded(ModIds.SOPHISTICATED_BACKPACKS)) return;
            if (pkt.mode == 2 && !ModList.get().isLoaded("beyonddimensions")) return;

            AbstractContainerMenu menu = player.containerMenu;
            if (menu == null) return;
            if (menu instanceof InventoryMenu) return;

            ContainerTransferLogic.transferAll(player, menu, pkt.mode, pkt.modifiers());
        });
        ctx.setPacketHandled(true);
    }
}
