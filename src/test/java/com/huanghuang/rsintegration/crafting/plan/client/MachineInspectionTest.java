package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MachineInspectionTest extends BootstrapTest {
    @Test
    void openingFromPreviewNeverRequestsIngredientPrefill() {
        var pos = new BlockPos(8, 64, -1);
        var dimension = Level.OVERWORLD.location();
        var packet = CraftingPlanScreen.machineInspectionPacket(dimension, pos);
        var wire = new FriendlyByteBuf(Unpooled.buffer());
        try {
            packet.encode(wire);
            assertEquals(dimension, wire.readResourceLocation());
            assertEquals(pos, wire.readBlockPos());
            assertEquals("", wire.readUtf(256));
            assertFalse(wire.readBoolean(), "recipe id triggers automatic ingredient prefill");
            assertFalse(wire.readBoolean(), "base item must not be sent");
            assertFalse(wire.isReadable());
        } finally {
            wire.release();
        }
    }
}
