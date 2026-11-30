package com.huanghuang.rsintegration.crafting.progress;

import com.huanghuang.rsintegration.crafting.monitor.MonitorMaterialsResponse;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class MonitorMaterialSelectionTest extends BootstrapTest {
    @Test void switchingAwayAndBackNeverRestoresOldMaterialReplies() {
        var selection = new MonitorMaterialSelection();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        selection.select(a);
        var firstA = selection.poll(active(a, 1), 10);
        selection.select(b);
        assertNull(selection.poll(active(b, 2), 11));
        var firstB = selection.poll(active(b, 2), 510);
        selection.select(a);
        var currentA = selection.poll(active(a, 3), 1_010);
        assertFalse(selection.accept(response(firstA.request(), a, 100)));
        assertFalse(selection.accept(response(firstB.request(), b, 100)));
        assertFalse(selection.accept(response(currentA.request(), b, 100)));
        assertTrue(selection.accept(response(currentA.request(), a, 3)));
        assertFalse(selection.accept(response(currentA.request(), a, 4)));
        assertNull(selection.poll(active(a, 3), 3_000));
    }

    @Test void retryReplacesOutstandingRequestAndPreservesAcceptedRevision() {
        var selection = new MonitorMaterialSelection();
        UUID a = UUID.randomUUID();
        selection.select(a);
        var first = selection.poll(active(a, 1), 0);
        assertTrue(selection.accept(response(first.request(), a, 1)));
        assertNull(selection.poll(active(a, 2), 499));
        var second = selection.poll(active(a, 2), 500);
        assertEquals(1, second.knownRevision());
        assertNull(selection.poll(active(a, 2), 2_499));
        var retry = selection.poll(active(a, 2), 2_500);
        assertFalse(selection.accept(response(second.request(), a, 2)));
        assertFalse(selection.accept(response(retry.request(), a, 1)));
        assertTrue(selection.accept(response(retry.request(), a, 2)));
    }

    private static CraftProgressSnapshot active(UUID id, int revision) {
        return new CraftProgressSnapshot(id, revision, CraftProgressSnapshot.Result.RUNNING,
                CraftProgressSnapshot.Reason.NONE, 0, 1, 1, null);
    }

    private static MonitorMaterialsResponse response(long request, UUID craft, int revision) {
        return new MonitorMaterialsResponse(request, craft, revision, CraftMaterialView.EMPTY);
    }
}
