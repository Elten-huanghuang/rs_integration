package com.huanghuang.rsintegration.client.ui;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.junit.jupiter.api.Test;

import static org.mockito.Mockito.*;

class CloseToGameTest extends BootstrapTest {
    @Test void exitsWithoutCallingBackIntoThePreviousPage() {
        var mc = mock(Minecraft.class);
        mc.player = mock(LocalPlayer.class);
        mc.screen = mock(Screen.class);
        mc.player.containerMenu = mc.player.inventoryMenu;
        CloseToGame.close(mc);
        verify(mc).setScreen(null);
        verify(mc.screen, never()).onClose();
        verify(mc.player, never()).closeContainer();
    }

    @Test void closesAnUnderlyingServerMenuOnceEvenFromAPlainScreen() {
        var mc = mock(Minecraft.class);
        mc.player = mock(LocalPlayer.class);
        mc.player.containerMenu = mock(AbstractContainerMenu.class);
        CloseToGame.close(mc);
        verify(mc.player).closeContainer();
        verify(mc, never()).setScreen(any());
    }
}
