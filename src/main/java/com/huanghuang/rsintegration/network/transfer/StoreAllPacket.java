package com.huanghuang.rsintegration.network.transfer;

import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Modifier;
import com.huanghuang.rsintegration.api.transfer.RSIContainerTransferProcessors.Target;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.storage.service.ContainerTransferLogic;
import com.huanghuang.rsintegration.util.ModIds;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.fml.ModList;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraftforge.common.util.FakePlayer;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class StoreAllPacket {
    /** 线上编号和位序固定；与 GLFW 标志以及枚举声明顺序无关。 */
    private static final List<Target> WIRE_TARGETS = List.of(
            Target.REFINED_STORAGE, Target.SOPHISTICATED_BACKPACK, Target.BEYOND_DIMENSIONS);
    private static final List<Modifier> WIRE_MODIFIERS = List.of(
            Modifier.SHIFT, Modifier.CONTROL, Modifier.ALT, Modifier.SUPER, Modifier.SPACE);
    private static final int KNOWN_MODIFIERS = (1 << WIRE_MODIFIERS.size()) - 1;

    private final Target target;
    private final int modifierMask;

    public StoreAllPacket(Target target, Set<Modifier> modifiers) {
        this(Objects.requireNonNull(target), encodeModifiers(modifiers));
    }

    private StoreAllPacket(Target target, int modifierMask) {
        this.target = target;
        this.modifierMask = modifierMask;
    }

    public static void encode(StoreAllPacket pkt, FriendlyByteBuf buf) {
        buf.writeByte(WIRE_TARGETS.indexOf(pkt.target));
        buf.writeByte(pkt.modifierMask);
    }

    public static StoreAllPacket decode(FriendlyByteBuf buf) {
        int index = buf.readUnsignedByte();
        int mask = buf.readUnsignedByte();
        return new StoreAllPacket(index < WIRE_TARGETS.size() ? WIRE_TARGETS.get(index) : null, mask);
    }

    private static int encodeModifiers(Set<Modifier> modifiers) {
        int mask = 0;
        for (int bit = 0; bit < WIRE_MODIFIERS.size(); bit++) {
            if (modifiers.contains(WIRE_MODIFIERS.get(bit))) mask |= 1 << bit;
        }
        return mask;
    }

    public Target target() {
        return target;
    }

    public Set<Modifier> modifiers() {
        EnumSet<Modifier> keys = EnumSet.noneOf(Modifier.class);
        for (int bit = 0; bit < WIRE_MODIFIERS.size(); bit++) {
            if ((modifierMask & (1 << bit)) != 0) keys.add(WIRE_MODIFIERS.get(bit));
        }
        return keys;
    }

    public boolean hasKnownOptions() {
        return target != null && (modifierMask & ~KNOWN_MODIFIERS) == 0;
    }

    public static boolean isAvailable(Target target) {
        return ModList.get().isLoaded(switch (target) {
            case REFINED_STORAGE -> ModIds.REFINED_STORAGE;
            case SOPHISTICATED_BACKPACK -> ModIds.SOPHISTICATED_BACKPACKS;
            case BEYOND_DIMENSIONS -> ModIds.BEYOND_DIMENSIONS;
        });
    }

    public static List<Target> availableTargets() {
        return WIRE_TARGETS.stream().filter(StoreAllPacket::isAvailable).toList();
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

            if (!pkt.hasKnownOptions() || !isAvailable(pkt.target())) return;

            AbstractContainerMenu menu = player.containerMenu;
            if (menu == null) return;
            if (menu instanceof InventoryMenu) return;

            ContainerTransferLogic.transferAll(player, menu, pkt.target(), pkt.modifiers());
        });
        ctx.setPacketHandled(true);
    }
}
