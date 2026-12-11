package com.huanghuang.rsintegration.network.packet;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.config.RSStorageConfig;
import com.huanghuang.rsintegration.config.ServerConfigSnapshot;
import java.util.Optional;
import net.minecraftforge.network.NetworkDirection;

import java.util.function.Supplier;

/**
 * Server→Client: synchronizes server-authoritative config values to the client.
 * Sent on PlayerLoggedInEvent. Values override client-local config in memory only.
 */
public class ConfigSyncPacket implements ServerConfigSnapshot {
    @Override public boolean enableMachineGuiTabs() { return enableMachineGuiTabs; }
    @Override public int machineTabThreshold() { return machineTabThreshold; }
    @Override public boolean requireBoundMachineForVirtualStation() { return requireBoundMachineForVirtualStation; }
    @Override public boolean enableAutoEat() { return enableAutoEat; }
    @Override public boolean enableJei() { return enableJei; }
    @Override public boolean enableJeiNetworkOverlay() { return enableJeiNetworkOverlay; }
    @Override public boolean enableJeiCraftingShortageOverlay() { return enableJeiCraftingShortageOverlay; }
    @Override public boolean enableJeiMarquee() { return enableJeiMarquee; }
    @Override public boolean enableJeiBookmarkMarquee() { return enableJeiBookmarkMarquee; }
    @Override public boolean enableGridSwipeExtract() { return enableGridSwipeExtract; }
    @Override public boolean enableApotheosis() { return enableApotheosis; }
    @Override public boolean enableDistantWorlds() { return enableDistantWorlds; }
    @Override public boolean enableEmbersAlchemySeedMode() { return enableEmbersAlchemySeedMode; }
    @Override public boolean enableFtbQuestCheckmarkButton() { return enableFtbQuestCheckmarkButton; }
    @Override public boolean enableFtbQuestStorageScanButton() { return enableFtbQuestStorageScanButton; }
    @Override public int repeatCountMax() { return repeatCountMax; }
    private static boolean registered;

    public final boolean enableMachineGuiTabs;
    public final int machineTabThreshold;
    public final boolean requireBoundMachineForVirtualStation;
    public final boolean enableAutoEat;
    public final boolean enableJei;
    public final boolean enableJeiNetworkOverlay;
    public final boolean enableJeiCraftingShortageOverlay;
    public final boolean enableJeiMarquee;
    public final boolean enableJeiBookmarkMarquee;
    public final boolean enableGridSwipeExtract;
    // Read by client-side screens/overlays but declared COMMON/SERVER, so the
    // client's own file would otherwise win over the server's setting.
    public final boolean enableApotheosis;
    public final boolean enableDistantWorlds;
    public final boolean enableEmbersAlchemySeedMode;
    public final boolean enableFtbQuestCheckmarkButton;
    public final boolean enableFtbQuestStorageScanButton;
    public final int repeatCountMax;
    public final boolean enableUnifiedDisk;

    public ConfigSyncPacket(boolean enableMachineGuiTabs, int machineTabThreshold,
                            boolean requireBoundMachineForVirtualStation,
                            boolean enableAutoEat, boolean enableJei, boolean enableJeiNetworkOverlay,
                            boolean enableJeiCraftingShortageOverlay, boolean enableJeiMarquee,
                            boolean enableJeiBookmarkMarquee, boolean enableGridSwipeExtract,
                            boolean enableApotheosis, boolean enableDistantWorlds,
                            boolean enableEmbersAlchemySeedMode, boolean enableFtbQuestCheckmarkButton,
                            boolean enableFtbQuestStorageScanButton,
                            int repeatCountMax, boolean enableUnifiedDisk) {
        this.enableMachineGuiTabs = enableMachineGuiTabs;
        this.machineTabThreshold = machineTabThreshold;
        this.requireBoundMachineForVirtualStation = requireBoundMachineForVirtualStation;
        this.enableAutoEat = enableAutoEat;
        this.enableJei = enableJei;
        this.enableJeiNetworkOverlay = enableJeiNetworkOverlay;
        this.enableJeiCraftingShortageOverlay = enableJeiCraftingShortageOverlay;
        this.enableJeiMarquee = enableJeiMarquee;
        this.enableJeiBookmarkMarquee = enableJeiBookmarkMarquee;
        this.enableGridSwipeExtract = enableGridSwipeExtract;
        this.enableApotheosis = enableApotheosis;
        this.enableDistantWorlds = enableDistantWorlds;
        this.enableEmbersAlchemySeedMode = enableEmbersAlchemySeedMode;
        this.enableFtbQuestCheckmarkButton = enableFtbQuestCheckmarkButton;
        this.enableFtbQuestStorageScanButton = enableFtbQuestStorageScanButton;
        this.repeatCountMax = repeatCountMax;
        this.enableUnifiedDisk = enableUnifiedDisk;
    }

    public static ConfigSyncPacket fromServerConfig() {
        return new ConfigSyncPacket(
                RSIntegrationConfig.ENABLE_MACHINE_GUI_TABS.get(),
                RSIntegrationConfig.MACHINE_TAB_THRESHOLD.get(),
                RSIntegrationConfig.REQUIRE_BOUND_MACHINE_FOR_VIRTUAL_STATION.get(),
                RSIntegrationConfig.ENABLE_AUTO_EAT.get(),
                RSIntegrationConfig.ENABLE_JEI.get(),
                RSIntegrationConfig.ENABLE_JEI_NETWORK_OVERLAY.get(),
                RSIntegrationConfig.ENABLE_JEI_CRAFTING_SHORTAGE_OVERLAY.get(),
                RSIntegrationConfig.ENABLE_JEI_MARQUEE_SELECTION.get(),
                RSIntegrationConfig.ENABLE_JEI_BOOKMARK_MARQUEE_SELECTION.get(),
                RSIntegrationConfig.ENABLE_RS_GRID_SWIPE_EXTRACT.get(),
                RSIntegrationConfig.ENABLE_APOTHEOSIS.get(),
                RSIntegrationConfig.ENABLE_DISTANT_WORLDS.get(),
                RSIntegrationConfig.ENABLE_EMBERS_ALCHEMY_SEED_MODE.get(),
                RSIntegrationConfig.ENABLE_FTB_QUEST_CHECKMARK_BUTTON.get(),
                RSIntegrationConfig.ENABLE_FTB_QUEST_STORAGE_SCAN_BUTTON.get(),
                RSIntegrationConfig.serverRepeatCountMax(),
                RSStorageConfig.enabled(RSStorageConfig.UNIFIED_DISK));
    }

    public static void encode(ConfigSyncPacket packet, FriendlyByteBuf buf) {
        buf.writeBoolean(packet.enableMachineGuiTabs);
        buf.writeVarInt(packet.machineTabThreshold);
        buf.writeBoolean(packet.requireBoundMachineForVirtualStation);
        buf.writeBoolean(packet.enableAutoEat);
        buf.writeBoolean(packet.enableJei);
        buf.writeBoolean(packet.enableJeiNetworkOverlay);
        buf.writeBoolean(packet.enableJeiCraftingShortageOverlay);
        buf.writeBoolean(packet.enableJeiMarquee);
        buf.writeBoolean(packet.enableJeiBookmarkMarquee);
        buf.writeBoolean(packet.enableGridSwipeExtract);
        buf.writeBoolean(packet.enableApotheosis);
        buf.writeBoolean(packet.enableDistantWorlds);
        buf.writeBoolean(packet.enableEmbersAlchemySeedMode);
        buf.writeBoolean(packet.enableFtbQuestCheckmarkButton);
        buf.writeBoolean(packet.enableFtbQuestStorageScanButton);
        buf.writeVarInt(packet.repeatCountMax);
        buf.writeBoolean(packet.enableUnifiedDisk);
    }

    public static ConfigSyncPacket decode(FriendlyByteBuf buf) {
        return new ConfigSyncPacket(buf.readBoolean(),
                Math.max(0, Math.min(buf.readVarInt(), 64)),
                buf.readBoolean(),
                buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(), buf.readBoolean(),
                Math.max(1, Math.min(buf.readVarInt(),
                        RSIntegrationConfig.REPEAT_COUNT_ABSOLUTE_MAX)), buf.readBoolean());
    }

    public static void register() {
        if (registered) return;
        NetworkHandler.CHANNEL.registerMessage(NetworkPacketIds.CONFIG_SYNC, ConfigSyncPacket.class,
                ConfigSyncPacket::encode, ConfigSyncPacket::decode, ConfigSyncPacket::handle,
                Optional.of(NetworkDirection.PLAY_TO_CLIENT));
        registered = true;
    }

    public static void handle(ConfigSyncPacket packet, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> ClientPacketBridge.dispatch(packet)));
        ctx.get().setPacketHandled(true);
    }
}
