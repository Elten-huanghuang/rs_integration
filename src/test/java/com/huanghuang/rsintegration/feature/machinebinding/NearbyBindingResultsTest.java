package com.huanghuang.rsintegration.feature.machinebinding;

import com.huanghuang.rsintegration.feature.machinebinding.NearbyBindingResults.Batch;
import com.huanghuang.rsintegration.feature.machinebinding.client.NearbyBindingChat;
import com.huanghuang.rsintegration.network.binding.MachineBindingService;
import com.huanghuang.rsintegration.network.binding.MachineBindingService.PlayerEndpoint;
import com.huanghuang.rsintegration.network.binding.MachineBindingSyncBridge;
import com.huanghuang.rsintegration.network.binding.MachineUnbindService;
import com.huanghuang.rsintegration.network.binding.model.BindingStorage.BindingEntry;
import com.huanghuang.rsintegration.network.binding.model.MachineEndpointId;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NearbyBindingResultsTest extends BootstrapTest {
    private static final UUID BATCH = UUID.fromString("00000000-0000-0000-0000-000000000123");
    private static final ResourceLocation DIMENSION = Level.OVERWORLD.location();

    @AfterEach
    void clearSessions() {
        NearbyBindingChat.onLogout(null);
        NearbyBindingResults.onServerStopped(null);
    }

    @Test
    void listStartsCollapsedAndPagesWithoutDroppingOrRepeatingEntries() {
        Batch batch = batch(10);
        assertEquals(List.of(command("toggle")), links(batch.message(BATCH)));
        batch.interact(null, "toggle", 0);
        Component firstPage = batch.message(BATCH);
        assertTrue(firstPage.getString().contains("machine-0"));
        assertTrue(firstPage.getString().contains("machine-7"));
        assertFalse(firstPage.getString().contains("machine-8"));
        assertTrue(links(firstPage).contains(command("page 1")));
        assertEquals(8, links(firstPage).stream().filter(link -> link.contains("unbind")).count());

        batch.interact(null, "page", Integer.MAX_VALUE);
        Component lastPage = batch.message(BATCH);
        assertFalse(lastPage.getString().contains("machine-7"));
        assertTrue(lastPage.getString().contains("machine-8"));
        assertTrue(lastPage.getString().contains("machine-9"));
        assertEquals(2, links(lastPage).stream().filter(link -> link.contains("unbind")).count());
        assertFalse(links(lastPage).contains(command("page 2")));
        batch.interact(null, "toggle", 0);
        assertEquals(List.of(command("toggle")), links(batch.message(BATCH)));
    }

    @Test
    void emptyScanHasNoExpandableOrUnbindLinks() {
        assertTrue(links(batch(0).message(BATCH)).isEmpty());
    }

    @Test
    void oldEndpointLinkCannotRemoveAReplacementAtTheSamePosition() {
        Batch batch = batch(1);
        batch.interact(null, "toggle", 0);
        ServerPlayer player = mock(ServerPlayer.class);
        PlayerEndpoint endpoint = endpoints(1).get(0);
        try (var binding = mockStatic(MachineBindingService.class);
             var unbind = mockStatic(MachineUnbindService.class)) {
            binding.when(() -> MachineBindingService.findCarriedConnector(player, endpoint.bookId(),
                    endpoint.endpointId(), DIMENSION, endpoint.entry().pos())).thenReturn(ItemStack.EMPTY);
            assertTrue(batch.interact(player, "unbind", 0));
            assertFalse(batch.interact(player, "unbind", 0));
            unbind.verifyNoInteractions();
            assertFalse(links(batch.message(BATCH)).contains(command("unbind 0")));
        }
    }

    @Test
    void unbindUsesExistingServiceAndRefreshesOnlyAfterValidation() {
        List<PlayerEndpoint> entries = endpoints(1);
        PlayerEndpoint endpoint = entries.get(0);
        Batch batch = new Batch(entries);
        batch.interact(null, "toggle", 0);
        ServerPlayer player = mock(ServerPlayer.class);
        try (var binding = mockStatic(MachineBindingService.class);
             var unbind = mockStatic(MachineUnbindService.class);
             var sync = mockStatic(MachineBindingSyncBridge.class)) {
            binding.when(() -> MachineBindingService.findCarriedConnector(player, endpoint.bookId(),
                    endpoint.endpointId(), DIMENSION, endpoint.entry().pos())).thenReturn(new ItemStack(Items.BOOK));
            unbind.when(() -> MachineUnbindService.unbind(player, DIMENSION, endpoint.entry().pos()))
                    .thenReturn(new MachineUnbindService.Result(true, Component.literal("removed")));
            assertFalse(batch.interact(player, "unbind", -1));
            assertFalse(batch.interact(player, "unbind", Integer.MAX_VALUE));
            assertTrue(batch.interact(player, "unbind", 0));
            assertFalse(batch.interact(player, "unbind", 0));
            unbind.verify(() -> MachineUnbindService.unbind(player, DIMENSION, endpoint.entry().pos()), times(1));
            sync.verify(() -> MachineBindingSyncBridge.send(player), times(1));
            assertFalse(links(batch.message(BATCH)).contains(command("unbind 0")));
        }
    }

    @Test
    void resultPacketPreservesBatchIdentityAndClickActions() {
        Batch batch = batch(1);
        batch.interact(null, "toggle", 0);
        NearbyBindingResultPacket packet = new NearbyBindingResultPacket(BATCH, batch.message(BATCH), true);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            NearbyBindingResultPacket.encode(packet, buffer);
            NearbyBindingResultPacket decoded = NearbyBindingResultPacket.decode(buffer);
            assertEquals(packet.batchId(), decoded.batchId());
            assertEquals(packet.initial(), decoded.initial());
            assertEquals(packet.message().getString(), decoded.message().getString());
            assertEquals(links(packet.message()), links(decoded.message()));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test
    void foldingReplacesOriginalChatContentWithoutAddingMessages() {
        Minecraft minecraft = mock(Minecraft.class);
        minecraft.player = mock(LocalPlayer.class);
        Gui gui = mock(Gui.class);
        ChatComponent chat = mock(ChatComponent.class);
        RsiTestKit.setField(minecraft, "gui", gui);
        when(gui.getChat()).thenReturn(chat);
        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(minecraft);
            NearbyBindingChat.accept(new NearbyBindingResultPacket(BATCH, Component.literal("collapsed"), true));
            var capture = ArgumentCaptor.forClass(Component.class);
            verify(chat).addMessage(capture.capture());
            Component original = capture.getValue();
            NearbyBindingChat.accept(new NearbyBindingResultPacket(BATCH, Component.literal("expanded\nmachine"), false));
            assertEquals("expanded\nmachine", original.getString());
            NearbyBindingChat.accept(new NearbyBindingResultPacket(BATCH, Component.literal("collapsed"), false));
            assertEquals("collapsed", original.getString());
            verify(chat, times(1)).addMessage(any(Component.class));
            verify(chat, times(2)).rescaleChat();

            NearbyBindingChat.onLogout(null);
            NearbyBindingChat.accept(new NearbyBindingResultPacket(BATCH, Component.literal("old session"), false));
            verify(chat, times(1)).addMessage(any(Component.class));
            verify(chat, times(2)).rescaleChat();
        }
    }

    private static Batch batch(int count) {
        return new Batch(endpoints(count));
    }

    private static List<PlayerEndpoint> endpoints(int count) {
        return IntStream.range(0, count).mapToObj(index -> new PlayerEndpoint(
                BATCH, null, new MachineEndpointId(new UUID(0, index)),
                new BindingEntry(DIMENSION, new BlockPos(index, 64, 0),
                        "block.minecraft.furnace", "minecraft:furnace", null, "machine-" + index), 0)).toList();
    }

    private static String command(String action) {
        return "/rsi_nearby " + BATCH + " " + action;
    }

    private static List<String> links(Component component) {
        List<String> result = new ArrayList<>();
        component.visit((style, text) -> {
            ClickEvent click = style.getClickEvent();
            if (click != null) {
                assertEquals(ClickEvent.Action.RUN_COMMAND, click.getAction());
                result.add(click.getValue());
            }
            return Optional.empty();
        }, Style.EMPTY);
        return result;
    }
}
