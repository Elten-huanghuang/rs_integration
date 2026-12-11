package com.huanghuang.rsintegration.machine.client;

import com.huanghuang.rsintegration.machine.MachineSlotType;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.network.machine.MachineCollectPacket;
import com.huanghuang.rsintegration.network.machine.MachineInsertPacket;
import com.huanghuang.rsintegration.network.machine.OpenBoundMachineGuiPacket;
import com.huanghuang.rsintegration.network.machine.UnbindMachinePacket;
import com.huanghuang.rsintegration.network.packet.NetworkHandler;
import net.minecraftforge.fml.ModList;

/** 机器快捷操作的统一发包出口；RS 与 Beyond Dimensions 共用同一套协议。 */
final class MachineActionTransport {
    enum Backend {
        REFINED_STORAGE,
        BEYOND_DIMENSIONS
    }

    private MachineActionTransport() {}

    static Backend backendOf(BindingInfo info) {
        return resolveBackend(
                info.itemKey(), ModList.get().isLoaded("beyonddimensions"));
    }

    static Backend resolveBackend(String itemKey, boolean beyondDimensionsLoaded) {
        return beyondDimensionsLoaded
                && itemKey != null
                && itemKey.startsWith("beyonddimensions:")
                ? Backend.BEYOND_DIMENSIONS
                : Backend.REFINED_STORAGE;
    }

    static void open(BindingInfo info) {
        NetworkHandler.CHANNEL.sendToServer(
                new OpenBoundMachineGuiPacket(
                        info.dim(), info.pos(), info.itemKey()));
    }

    static void collect(BindingInfo info, boolean toNetwork) {
        if (info.bindingBookId() == null || info.endpointId() == null) {
            if (net.minecraftforge.fml.ModList.get().isLoaded("refinedstorage")
                    || net.minecraftforge.fml.ModList.get().isLoaded("beyonddimensions")) {
                NetworkHandler.CHANNEL.sendToServer(new com.huanghuang.rsintegration.network.machine.RSBindingSyncRequestPacket());
            }
            return;
        }
        NetworkHandler.CHANNEL.sendToServer(
                new MachineCollectPacket(
                        info.dim(), info.pos(), info.bindingBookId(), info.endpointId(), toNetwork));
    }

    static void insert(BindingInfo info, MachineSlotType slot) {
        NetworkHandler.CHANNEL.sendToServer(
                new MachineInsertPacket(info.dim(), info.pos(), slot));
    }

    static void unbind(BindingInfo info) {
        NetworkHandler.CHANNEL.sendToServer(
                new UnbindMachinePacket(info.dim(), info.pos()));
    }
}
