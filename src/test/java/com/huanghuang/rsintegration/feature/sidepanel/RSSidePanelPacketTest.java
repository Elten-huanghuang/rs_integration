package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.api.RSIItemRetrieval;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import static org.mockito.Mockito.*;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;
import java.util.List;
import java.util.Arrays;
import io.netty.buffer.ByteBufUtil;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RSSidePanelPacketTest extends BootstrapTest {

    @Test
    void pickBlockActionRoundTripsWithoutJeiOrGridState() {
        ItemStack target = new ItemStack(Items.STONE);
        RSSidePanelClickPacket original = new RSSidePanelClickPacket(target,
                RSSidePanelClickPacket.ACTION_PICK_BLOCK, false, null, 23L);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());

        original.encode(buffer);
        RSSidePanelClickPacket decoded = RSSidePanelClickPacket.decode(buffer);

        assertEquals(RSSidePanelClickPacket.ACTION_PICK_BLOCK, decoded.action);
        assertEquals(23L, decoded.operationId);
        assertTrue(ItemStack.isSameItemSameTags(target, decoded.targetItem));
        assertFalse(decoded.isShift);
        assertNull(decoded.panelId);
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void matchingNativeMiddleClickIsCoalescedButUnrelatedHandItemsAreNot() {
        ItemStack target = new ItemStack(Items.STONE);
        ItemStack nativePick = new ItemStack(Items.STONE, 48);

        ItemStack coalesced = RSSidePanelClickPacket.coalescedNativePick(nativePick, target);

        assertEquals(48, coalesced.getCount());
        assertTrue(ItemStack.isSameItemSameTags(target, coalesced));
        assertTrue(RSSidePanelClickPacket.coalescedNativePick(
                new ItemStack(Items.DIRT), target).isEmpty());
        assertTrue(RSSidePanelClickPacket.coalescedNativePick(
                ItemStack.EMPTY, target).isEmpty());
    }

    @Test
    void indeterminateWorldPickAcknowledgesTheDeliveredCountWithoutReportingSuccess() {
        ServerPlayer player = mock(ServerPlayer.class);
        when(player.getInventory()).thenReturn(new Inventory(player));
        when(player.getMainHandItem()).thenReturn(ItemStack.EMPTY);
        try (var retrieval = mockStatic(RSIItemRetrieval.class)) {
            retrieval.when(() -> RSIItemRetrieval.retrieve(any())).thenReturn(
                    new RSIItemRetrieval.Result(RSIItemRetrieval.Status.INDETERMINATE, 3));
            var result = RSSidePanelClickPacket.executePickBlock(player, new ItemStack(Items.STONE), null);
            assertFalse(result.success());
            assertEquals(3, result.actualCount());
            assertEquals(RSSidePanelOperationResultPacket.ErrorCode.INDETERMINATE, result.errorCode());
        }
    }

    @Test
    void dragPacketRejectsCountsAboveTheConfiguredSlotCeiling() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeByte(RSSidePanelClickPacket.ACTION_DRAG_DISTRIBUTE);
        buffer.writeVarLong(1L);
        buffer.writeVarInt(RSSidePanelClickPacket.MAX_DRAG_ITEMS + 1);

        assertThrows(IllegalArgumentException.class, () -> RSSidePanelClickPacket.decode(buffer));

        var packet = new RSSidePanelClickPacket(Collections.nCopies(
                RSSidePanelClickPacket.MAX_DRAG_ITEMS + 1, ItemStack.EMPTY));
        FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer());
        assertThrows(IllegalArgumentException.class, () -> packet.encode(out));
    }

    @Test
    void rejectsOversizedEncodedBatch() {
        var packet = new RSSidePanelDeltaPacket(Collections.nCopies(
                RSSidePanelDeltaPacket.MAX_ENTRIES + 1, null));

        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        assertThrows(IllegalArgumentException.class, () -> packet.encode(buffer));
    }

    @Test
    void rejectsOversizedDecodedBatch() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        buffer.writeVarInt(RSSidePanelDeltaPacket.MAX_ENTRIES + 1);

        assertThrows(DecoderException.class, () -> RSSidePanelDeltaPacket.decode(buffer));
    }

    @Test
    void sharedEncodingMatchesWireFormatAndKeepsZeroIdentity() {
        ItemStack source = new ItemStack(Items.STONE, 42);
        CompoundTag tag = new CompoundTag();
        tag.putString("identity", "shared");
        source.setTag(tag);
        UUID id = UUID.randomUUID();
        for (int count : new int[]{0, 42, Integer.MAX_VALUE}) {
            var entry = new RSSidePanelDeltaPacket.Entry(id, source, count, 77, true, 9);
            var packet = new RSSidePanelDeltaPacket(List.of(entry));
            FriendlyByteBuf first = new FriendlyByteBuf(Unpooled.buffer());
            FriendlyByteBuf second = new FriendlyByteBuf(Unpooled.buffer());
            FriendlyByteBuf legacy = new FriendlyByteBuf(Unpooled.buffer());
            try {
                packet.encode(first);
                packet.encode(second);
                legacy.writeVarInt(1);
                legacy.writeUUID(id);
                legacy.writeItem(source.copyWithCount(1));
                legacy.writeVarInt(count);
                legacy.writeVarLong(77);
                legacy.writeBoolean(true);
                legacy.writeVarLong(9);
                byte[] expectedWire = ByteBufUtil.getBytes(first);
                assertTrue(Arrays.equals(ByteBufUtil.getBytes(legacy), expectedWire),
                        "wire bytes differ for count " + count + ": legacy="
                                + java.util.HexFormat.of().formatHex(ByteBufUtil.getBytes(legacy))
                                + ", shared=" + java.util.HexFormat.of().formatHex(expectedWire));
                assertTrue(Arrays.equals(ByteBufUtil.getBytes(first), ByteBufUtil.getBytes(second)));
                var decoded = RSSidePanelDeltaPacket.decode(first).entries.get(0);
                assertEquals(count, decoded.stack.getCount());
                if (count > 0) assertEquals(tag, decoded.stack.getTag());
                FriendlyByteBuf reencoded = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    new RSSidePanelDeltaPacket(List.of(decoded)).encode(reencoded);
                    assertTrue(Arrays.equals(expectedWire, ByteBufUtil.getBytes(reencoded)));
                } finally {
                    reencoded.release();
                }
                assertEquals(9, decoded.operationId);
            } finally {
                first.release();
                second.release();
                legacy.release();
            }
        }
        assertEquals(42, source.getCount());
        assertEquals("shared", source.getTag().getString("identity"));
    }

    @Test
    void roundTripPreservesAcknowledgement() {
        UUID stackId = UUID.randomUUID();
        RSSidePanelOperationResultPacket original = new RSSidePanelOperationResultPacket(
                17L, true, stackId, 32, RSSidePanelOperationResultPacket.ErrorCode.NONE);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        original.encode(buffer);

        RSSidePanelOperationResultPacket decoded = RSSidePanelOperationResultPacket.decode(buffer);

        assertEquals(17L, decoded.operationId());
        assertTrue(decoded.success());
        assertEquals(stackId, decoded.stackId());
        assertEquals(32, decoded.actualCount());
        assertEquals(RSSidePanelOperationResultPacket.ErrorCode.NONE, decoded.errorCode());
        assertEquals(0, buffer.readableBytes());
    }

    @Test
    void decodeRejectsTrailingBytes() {
        RSSidePanelOperationResultPacket original = new RSSidePanelOperationResultPacket(
                18L, false, null, 0,
                RSSidePanelOperationResultPacket.ErrorCode.NOTHING_TRANSFERRED);
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        original.encode(buffer);
        buffer.writeByte(1);

        assertThrows(IllegalArgumentException.class,
                () -> RSSidePanelOperationResultPacket.decode(buffer));
    }
}
