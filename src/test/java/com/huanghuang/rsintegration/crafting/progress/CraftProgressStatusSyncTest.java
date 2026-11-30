package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.batch.CraftProgressDeltaPacket;
import com.huanghuang.rsintegration.crafting.batch.CraftStartedPacket;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.Result;
import com.huanghuang.rsintegration.crafting.progress.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CraftProgressStatusSyncTest extends BootstrapTest {
    @AfterEach
    void clear() { CraftProgressTracker.clear(); }

    @Test
    void openingMonitorAndMissingDeltasForSeveralCraftsSendOnlyOneFullRequest() {
        var sends = new AtomicInteger();
        long now = Util.getMillis();
        CraftProgressTracker.requestStatusSync();
        for (int i = 0; i < 2; i++) {
            UUID id = UUID.randomUUID();
            assertFalse(CraftProgressTracker.onDelta(new CraftProgressDeltaPacket(id, 5,
                    new CraftProgressSnapshot(id, 6, Result.RUNNING, Reason.NONE, 0, 2, 1, null), List.of())));
        }
        CraftProgressTracker.tickStatusSync(now, sends::incrementAndGet);
        assertEquals(1, sends.get());
        CraftProgressTracker.requestStatusSync();
        CraftProgressTracker.tickStatusSync(now + 4_999, sends::incrementAndGet);
        assertEquals(1, sends.get());
        CraftProgressTracker.tickStatusSync(now + 5_000, sends::incrementAndGet);
        assertEquals(2, sends.get());
    }

    @Test
    void staleCraftsSyncWithoutReadingTheUiAndFullReplyPreservesRecentCompletion() {
        var sends = new AtomicInteger();
        UUID running = UUID.randomUUID();
        UUID orphan = UUID.randomUUID();
        UUID done = UUID.randomUUID();
        CraftProgressTracker.onStarted(new CraftStartedPacket(running, 1, true));
        CraftProgressTracker.onStarted(new CraftStartedPacket(orphan, 1, true));
        CraftProgressTracker.onProgress(new CraftProgressSnapshot(done, 1, Result.SUCCEEDED,
                Reason.NONE, 1, 1, 0, null));
        CraftProgressTracker.tickStatusSync(Util.getMillis() + 5_000, sends::incrementAndGet);
        assertEquals(1, sends.get());

        CraftProgressTracker.retainOnly(List.of(running));
        assertNotNull(CraftProgressTracker.get(running));
        assertNull(CraftProgressTracker.get(orphan));
        assertEquals(Result.SUCCEEDED, CraftProgressTracker.get(done).result());
        CraftProgressTracker.clear();
        assertTrue(CraftProgressTracker.taskSnapshots().isEmpty());
    }
}
