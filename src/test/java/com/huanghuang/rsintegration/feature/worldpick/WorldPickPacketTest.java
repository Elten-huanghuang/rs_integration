package com.huanghuang.rsintegration.feature.worldpick;

import com.huanghuang.rsintegration.api.RSIItemRetrieval;
import com.huanghuang.rsintegration.api.RSIItemRetrieval.*;
import com.huanghuang.rsintegration.network.packet.PacketRegistrar;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorldPickPacketTest extends BootstrapTest {
    private final ServerPlayer player = mock(ServerPlayer.class);
    private final Inventory inventory = new Inventory(player);
    private final WorldPickPacket pick = new WorldPickPacket(23, 4, new ItemStack(Items.STONE));

    WorldPickPacketTest() {
        inventory.selected = 4;
        when(player.getInventory()).thenReturn(inventory);
        when(player.getMainHandItem()).thenReturn(ItemStack.EMPTY);
    }

    @Test
    void requestAndReplyRoundTripWithoutPanelState() {
        FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            pick.encode(buf);
            var decoded = WorldPickPacket.decode(buf);
            assertEquals(pick.id(), decoded.id());
            assertEquals(4, decoded.slot());
            assertTrue(ItemStack.isSameItemSameTags(pick.target(), decoded.target()));
            var reply = new WorldPickPacket.Reply(23, new Result(Status.INDETERMINATE, 3));
            reply.encode(buf);
            assertEquals(reply, WorldPickPacket.Reply.decode(buf));
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test
    void selectedHotbarReceivesWorldPickAndEachRequestGetsItsOwnResult() {
        try (var retrieval = mockStatic(RSIItemRetrieval.class);
             var replies = mockStatic(PacketRegistrar.class)) {
            var success = new Result(Status.SUCCESS, 64);
            var missing = new Result(Status.OUT_OF_STOCK, 0);
            var uncertain = new Result(Status.INDETERMINATE, 3);
            retrieval.when(() -> RSIItemRetrieval.retrieve(argThat(req ->
                    req.player() == player && req.scene() == Scene.WORLD_PICK
                    && req.destination().equals(new SelectedHotbar(4))
                    && req.intent() == Intent.STACK && req.fallback() == Fallback.REGISTERED)))
                    .thenReturn(success, missing, uncertain);
            WorldPickPacket.handle(player, pick);
            WorldPickPacket.handle(player, new WorldPickPacket(24, 4, pick.target()));
            WorldPickPacket.handle(player, new WorldPickPacket(25, 4, pick.target()));
            replies.verify(() -> PacketRegistrar.sendToPlayer(player, new WorldPickPacket.Reply(23, success)));
            replies.verify(() -> PacketRegistrar.sendToPlayer(player, new WorldPickPacket.Reply(24, missing)));
            replies.verify(() -> PacketRegistrar.sendToPlayer(player, new WorldPickPacket.Reply(25, uncertain)));
            replies.verifyNoMoreInteractions();
        }
    }

    @Test
    void nativePickIsCoalescedAndStaleSlotOrOccupiedHandNeverExtracts() {
        try (var retrieval = mockStatic(RSIItemRetrieval.class)) {
            when(player.getMainHandItem()).thenReturn(new ItemStack(Items.STONE, 48));
            assertEquals(new Result(Status.SUCCESS, 48), pick.retrieve(player));
            when(player.getMainHandItem()).thenReturn(new ItemStack(Items.DIRT));
            assertEquals(Status.INVALID_REQUEST, pick.retrieve(player).status());
            when(player.getMainHandItem()).thenReturn(ItemStack.EMPTY);
            inventory.selected = 5;
            assertEquals(Status.INVALID_REQUEST, pick.retrieve(player).status());
            retrieval.verifyNoInteractions();
        }
    }
}
