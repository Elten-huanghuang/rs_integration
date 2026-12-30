package com.huanghuang.rsintegration.feature.update;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.entity.player.Player;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UpdateCheckClientTest extends BootstrapTest {
    @Test
    void versionNoticeKeepsItsOwnPrefixAndInteractiveDownloadLink() {
        var update = ModrinthUpdateChecker.findUpdate("""
                [{"id":"Test42","loaders":["forge"],"game_versions":["1.20.1"],
                  "version_type":"release","version_number":"1.2.3"}]
                """, "1.2.2", "1.20.1");
        assertNotNull(update);
        Player player = mock(Player.class);
        assertTrue(UpdateCheckClient.notifyUpdate(player, update));
        var sent = ArgumentCaptor.forClass(Component.class);
        verify(player).sendSystemMessage(sent.capture());
        Component message = sent.getValue();
        var title = assertInstanceOf(TranslatableContents.class, message.getContents());
        assertEquals("rsi.update.available", title.getKey());
        assertEquals("1.2.3", title.getArgs()[0]);
        assertEquals(ChatFormatting.YELLOW.getColor(), message.getStyle().getColor().getValue());
        assertEquals(2, message.getSiblings().size());
        Component link = message.getSiblings().get(1);
        assertEquals("rsi.update.download", assertInstanceOf(TranslatableContents.class, link.getContents()).getKey());
        var style = link.getStyle();
        assertTrue(style.isUnderlined());
        assertEquals(ChatFormatting.GREEN.getColor(), style.getColor().getValue());
        assertEquals(ClickEvent.Action.OPEN_URL, style.getClickEvent().getAction());
        assertEquals(ModrinthUpdateChecker.PROJECT_URL + "/version/Test42", style.getClickEvent().getValue());
        assertEquals(Component.translatable("rsi.update.download_hover"),
                style.getHoverEvent().getValue(HoverEvent.Action.SHOW_TEXT));
    }

    @Test
    void removedPlayerDoesNotConsumePendingUpdate() {
        Player player = mock(Player.class);
        when(player.isRemoved()).thenReturn(true, false);
        var update = new ModrinthUpdateChecker.Update("1.2.3", ModrinthUpdateChecker.PROJECT_URL);
        assertFalse(UpdateCheckClient.notifyUpdate(player, update));
        verify(player, never()).sendSystemMessage(any(Component.class));
        assertTrue(UpdateCheckClient.notifyUpdate(player, update));
        verify(player).sendSystemMessage(any(Component.class));
    }
}
