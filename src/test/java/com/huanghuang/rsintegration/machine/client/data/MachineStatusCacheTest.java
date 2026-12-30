package com.huanghuang.rsintegration.machine.client.data;

import com.huanghuang.rsintegration.machine.MachineState;
import com.huanghuang.rsintegration.machine.MachineStatus;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineStatusCacheTest {
    private static final ResourceLocation OVERWORLD =
            new ResourceLocation("minecraft", "overworld");
    private static final ResourceLocation NETHER =
            new ResourceLocation("minecraft", "the_nether");

    @AfterEach
    void clearCache() {
        MachineStatusCache.getInstance().clear();
    }

    @Test
    void dimensionAndPositionFormOneStableStructuredKey() {
        BlockPos pos = new BlockPos(1, 64, -3);
        MachineStatus status = new MachineStatus(
                MachineState.HAS_OUTPUT, 40, 80,
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY);

        MachineStatusCache.getInstance().put(OVERWORLD, pos, status);

        assertEquals(status, MachineStatusCache.getInstance().get(OVERWORLD, pos));
        assertEquals(MachineStatus.UNKNOWN,
                MachineStatusCache.getInstance().get(OVERWORLD, pos.above()));
    }

    @Test
    void removingOneBindingPreservesOtherDimensionsAndOnlyLogoutResetsSequence() {
        MachineStatusCache cache = MachineStatusCache.getInstance();
        var output = new MachineStatus(MachineState.HAS_OUTPUT, 40, 40,
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY);
        var working = new MachineStatus(MachineState.WORKING, 20, 40,
                ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY);
        cache.put(OVERWORLD, BlockPos.ZERO, output);
        cache.put(NETHER, BlockPos.ZERO, working);
        assertTrue(cache.acceptSequence(9L));
        assertTrue(cache.hasAnyOutput());

        cache.remove(OVERWORLD, BlockPos.ZERO);

        assertEquals(MachineStatus.UNKNOWN, cache.get(OVERWORLD, BlockPos.ZERO));
        assertFalse(cache.hasAnyOutput());
        assertEquals(working, cache.get(NETHER, BlockPos.ZERO));
        assertFalse(cache.acceptSequence(9L));
        assertTrue(cache.acceptSequence(10L));
        cache.clear();
        assertEquals(MachineStatus.UNKNOWN, cache.get(NETHER, BlockPos.ZERO));
        assertTrue(cache.acceptSequence(1L));
    }
}
