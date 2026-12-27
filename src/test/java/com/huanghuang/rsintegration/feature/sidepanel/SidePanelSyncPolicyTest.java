package com.huanghuang.rsintegration.feature.sidepanel;
import com.huanghuang.rsintegration.feature.sidepanel.model.SidePanelSyncPolicy;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SidePanelSyncPolicyTest {
    @Test
    void usesConfiguredIntervalWhileNetworkIsAvailable() {
        assertEquals(300, SidePanelSyncPolicy.requestInterval(300, true));
    }

    @Test
    void retriesUnavailableNetworkPromptly() {
        assertEquals(40, SidePanelSyncPolicy.requestInterval(300, false));
        assertEquals(20, SidePanelSyncPolicy.requestInterval(20, false));
    }

    @Test
    void fullCatalogAndBoundedJournalAreSharedAcrossIndependentReaders() {
        var catalog = new SidePanelCatalog<Integer>(2);
        for (int i = 1; i <= 3357; i++) catalog.seed(new UUID(0, i), i);
        var first = catalog.snapshot();
        assertSame(first, catalog.snapshot());
        assertEquals(3357, first.rows().size());
        UUID victim = new UUID(0, 3000);
        catalog.publish(victim, 0, true, 0);
        catalog.publish(victim, 9, false, 9);
        assertEquals(0, catalog.remaining());
        assertThrows(IllegalStateException.class, () -> catalog.publish(victim, 10, false, 10));
        var replay = new ArrayList<Integer>();
        catalog.read(first.sequence(), 1, replay::add);
        catalog.read(first.sequence() + 1, 1, replay::add);
        assertEquals(List.of(0, 9), replay);
        assertEquals(3000, first.rows().get(2999));
        assertEquals(9, catalog.get(victim));
        catalog.discardThrough(1);
        assertFalse(catalog.canReplay(first.sequence()));
        assertTrue(catalog.canReplay(1));
        catalog.publish(victim, 10, false, 10);
        assertEquals(3357, catalog.snapshot().rows().size());
    }
}
