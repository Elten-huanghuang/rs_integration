package com.huanghuang.rsintegration.feature.sidepanel;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SidePanelDeltaBufferTest extends BootstrapTest {
    @Test
    void keepsLastAbsoluteValueForEachSlotInArrivalOrder() {
        var buffer = new SidePanelDeltaBuffer();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        var earlier = new RSSidePanelDeltaPacket.Entry(first, new ItemStack(Items.STONE, 4), 1, false);
        var newest = new RSSidePanelDeltaPacket.Entry(first, new ItemStack(Items.STONE, 8), 2, true);
        var other = new RSSidePanelDeltaPacket.Entry(second, ItemStack.EMPTY, 3, false);

        assertTrue(buffer.offer(earlier, 2));
        assertTrue(buffer.offer(other, 2));
        assertTrue(buffer.offer(newest, 2));
        var result = buffer.drain();

        assertEquals(2, result.size());
        assertSame(newest, result.get(0));
        assertSame(other, result.get(1));
        assertTrue(buffer.drain().isEmpty());
    }

    @Test
    void boundedOverflowRequestsRecoveryAndDoesNotKeepAStalePartialBatch() {
        var buffer = new SidePanelDeltaBuffer();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        assertTrue(buffer.offer(new RSSidePanelDeltaPacket.Entry(
                first, new ItemStack(Items.STONE, 1), 1, false), 1));
        assertFalse(buffer.offer(new RSSidePanelDeltaPacket.Entry(
                second, new ItemStack(Items.DIRT, 1), 2, false), 1));
        assertTrue(buffer.drain().isEmpty());
        assertTrue(buffer.takeOverflowed());
        assertFalse(buffer.takeOverflowed());
    }
    @Test void compactAmountCannotEraseAnUnpublishedIdentity() {
        var id = UUID.randomUUID();
        var buffer = new SidePanelDeltaBuffer();
        var stack = new ItemStack(Items.STONE, 3);
        stack.getOrCreateTag().putString("variant", "bound");
        assertTrue(buffer.offer(new RSSidePanelDeltaPacket.Entry(id, stack, 1, false), 2));
        assertTrue(buffer.offer(RSSidePanelDeltaPacket.Entry.quantity(id, 581, 2, true, 0), 2));
        var row = buffer.drain().get(0);
        assertFalse(row.quantityOnly());
        assertEquals(581, row.count());
        assertEquals(stack.getTag(), row.stack.getTag());
    }

}

