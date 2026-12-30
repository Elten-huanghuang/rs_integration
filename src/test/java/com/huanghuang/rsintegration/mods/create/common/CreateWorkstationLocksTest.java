package com.huanghuang.rsintegration.mods.create.common;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Verifies cross-ModType auxiliary workstation locks (Basin/Depot/Crafter/Assembly). */
class CreateWorkstationLocksTest {
    private static final ResourceLocation OVERWORLD = new ResourceLocation("minecraft", "overworld");
    private static final ResourceLocation NETHER = new ResourceLocation("minecraft", "the_nether");

    @AfterEach
    void tearDown() {
        CreateWorkstationLocks.clearAll();
    }

    @Test
    void exclusiveAcquisitionReentrancyAndOwnerScopedRelease() {
        BlockPos basin = new BlockPos(10, 64, -5);
        Object mixerDelegate = new Object();
        Object compactingDelegate = new Object();

        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, basin));
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, basin, mixerDelegate));
        // Re-entrant for same owner
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, basin, mixerDelegate));
        assertSame(mixerDelegate, CreateWorkstationLocks.ownerOf(OVERWORLD, basin));
        assertFalse(CreateWorkstationLocks.isLockedByOther(OVERWORLD, basin, mixerDelegate));

        // Contended by another ModType's delegate
        assertTrue(CreateWorkstationLocks.isLockedByOther(OVERWORLD, basin, compactingDelegate));
        assertFalse(CreateWorkstationLocks.tryAcquire(OVERWORLD, basin, compactingDelegate));

        // Non-owner cannot release another owner's lock
        CreateWorkstationLocks.release(OVERWORLD, basin, compactingDelegate);
        assertSame(mixerDelegate, CreateWorkstationLocks.ownerOf(OVERWORLD, basin));

        // Same coordinate in another dimension does not collide
        assertTrue(CreateWorkstationLocks.tryAcquire(NETHER, basin, compactingDelegate));

        // Owner release frees lock cleanly
        CreateWorkstationLocks.release(OVERWORLD, basin, mixerDelegate);
        assertNull(CreateWorkstationLocks.ownerOf(OVERWORLD, basin));
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, basin, compactingDelegate));
    }

    @Test
    void tryAcquireAllRollsBackNewlyAcquiredLocksOnContentionWithoutDisturbingPreexistingOnes() {
        BlockPos p0 = new BlockPos(0, 70, 0);
        BlockPos p1 = new BlockPos(1, 70, 0);
        BlockPos p2 = new BlockPos(2, 70, 0);
        BlockPos p3 = new BlockPos(3, 70, 0);

        Object ownerA = new Object();
        Object ownerB = new Object();

        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, p2, ownerA));
        assertTrue(CreateWorkstationLocks.tryAcquire(OVERWORLD, p0, ownerB));

        // ownerB attempts to acquire [p0, p1, p2, p3] -> p2 contended by ownerA
        assertFalse(CreateWorkstationLocks.tryAcquireAll(OVERWORLD, List.of(p0, p1, p2, p3), ownerB));

        // Newly acquired p1 must be rolled back; preexisting p0 (ownerB) and p2 (ownerA) must stay intact
        assertSame(ownerB, CreateWorkstationLocks.ownerOf(OVERWORLD, p0));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, p1));
        assertSame(ownerA, CreateWorkstationLocks.ownerOf(OVERWORLD, p2));
        assertFalse(CreateWorkstationLocks.isLocked(OVERWORLD, p3));

        // Once ownerA releases p2, ownerB succeeds atomically
        CreateWorkstationLocks.release(OVERWORLD, p2, ownerA);
        assertTrue(CreateWorkstationLocks.tryAcquireAll(OVERWORLD, List.of(p0, p1, p2, p3), ownerB));
        assertEquals(4, CreateWorkstationLocks.activeLockCount());

        // releaseAllByOwner cleans everything for ownerB
        CreateWorkstationLocks.releaseAllByOwner(ownerB);
        assertEquals(0, CreateWorkstationLocks.activeLockCount());
    }
}
