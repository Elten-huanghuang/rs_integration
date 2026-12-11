package com.huanghuang.rsintegration.storage.bd;

import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorNavigationResultPacket.Result;
import com.huanghuang.rsintegration.crafting.progress.protocol.MonitorOpenPacket;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.wintercogs.beyonddimensions.api.dimensionnet.DimensionsNet;
import com.wintercogs.beyonddimensions.api.dimensionnet.UnifiedStorage;
import com.wintercogs.beyonddimensions.common.menu.DimensionsNetMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.fml.ModList;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BeyondDimensionsTerminalMonitorTest extends BootstrapTest {
    @Test void usesTheNetworkBackingTheCurrentMenuRatherThanThePlayersPrimaryNetwork() throws Exception {
        var player = mock(ServerPlayer.class);
        var menu = mock(DimensionsNetMenu.class);
        var storage = mock(UnifiedStorage.class);
        var network = mock(DimensionsNet.class);
        var other = mock(DimensionsNet.class);
        var mods = mock(ModList.class);
        var containerId = net.minecraft.world.inventory.AbstractContainerMenu.class.getField("containerId");
        containerId.setAccessible(true);
        containerId.setInt(menu, 12);
        menu.storage = storage;
        player.containerMenu = menu;
        when(menu.stillValid(player)).thenReturn(true);
        when(storage.getNet()).thenReturn(network);
        when(network.getId()).thenReturn(41);
        when(mods.isLoaded("beyonddimensions")).thenReturn(true);
        try (var networks = mockStatic(DimensionsNet.class); var modList = mockStatic(ModList.class)) {
            networks.when(() -> DimensionsNet.getNetFromId(41)).thenReturn(network);
            modList.when(ModList::get).thenReturn(mods);
            var lookup = new MonitorOpenPacket(1, null, null, 12);
            var opened = lookup.open(player);
            assertEquals(Result.GENERIC, opened.result());
            assertEquals(new StorageReference(BeyondDimensionsIds.BACKEND, "41"), opened.network());
            assertEquals(Result.UNAVAILABLE, new MonitorOpenPacket(2, null, null, 13).open(player).result());
            when(menu.stillValid(player)).thenReturn(false);
            assertEquals(Result.UNAVAILABLE, lookup.open(player).result());
            when(menu.stillValid(player)).thenReturn(true);
            networks.when(() -> DimensionsNet.getNetFromId(41)).thenReturn(other);
            assertEquals(Result.UNAVAILABLE, lookup.open(player).result());
        }
    }
}
