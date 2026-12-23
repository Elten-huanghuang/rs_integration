package com.huanghuang.rsintegration.client.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class UiScrollTest {
    private final UiScroll scroll = new UiScroll();
    private final UiRect track = new UiRect(10, 20, 8, 100);

    @Test
    void grabbingThumbKeepsItsPositionAndDraggingOutsideClampsAtBothEnds() {
        scroll.setExtent(1000, 100);
        scroll.setOffset(450);
        assertTrue(scroll.beginDrag(track, 20, 12, 66));
        assertEquals(450, scroll.offset());
        assertTrue(scroll.drag(76));
        assertEquals(563, scroll.offset());
        assertTrue(scroll.drag(1000));
        assertEquals(900, scroll.offset());
        assertTrue(scroll.drag(-1000));
        assertEquals(0, scroll.offset());
        assertTrue(scroll.endDrag());
        assertFalse(scroll.drag(80));
        assertFalse(scroll.endDrag());
    }

    @Test
    void emptyTrackClickCentersThumbAndSupportsRowBasedLists() {
        scroll.setExtent(40, 5);
        assertTrue(scroll.beginDrag(track, 12, 12, 105));
        assertEquals(31, scroll.offset());
        assertTrue(scroll.drag(120));
        assertEquals(35, scroll.offset());
        scroll.endDrag();
        assertTrue(scroll.wheel(1, 2));
        assertEquals(33, scroll.offset());
        assertTrue(scroll.beginDrag(track, 12, 12, scroll.thumbY(20, 100, 12) + 2));
        assertEquals(33, scroll.offset());
    }

    @Test
    void resizeFilteringAndResetReleaseTheOldTrack() {
        scroll.setExtent(1000, 100);
        assertTrue(scroll.beginDrag(track, 12, 12, 25));
        scroll.setExtent(1000, 100);
        assertTrue(scroll.isDragging());
        scroll.setExtent(1000, 200);
        assertFalse(scroll.isDragging());
        assertTrue(scroll.beginDrag(track, 20, 12, 25));
        scroll.setMaxOffset(0);
        assertFalse(scroll.isDragging());
        assertFalse(scroll.beginDrag(track, 20, 12, 25));
        scroll.setExtent(50, 5);
        assertTrue(scroll.beginDrag(track, 20, 12, 25));
        scroll.reset();
        assertEquals(0, scroll.offset());
        assertFalse(scroll.isDragging());
    }

    @Test
    void clicksOutsideTheTrackCannotStartDragging() {
        scroll.setExtent(1000, 100);
        assertFalse(scroll.beginDrag(track, 12, 9, 25));
        assertFalse(scroll.beginDrag(track, 12, 18, 25));
        assertFalse(scroll.beginDrag(track, 12, 12, 120));
        assertFalse(scroll.beginDrag(UiRect.EMPTY, 12, 0, 0));
        assertFalse(scroll.drag(80));
        assertEquals(0, scroll.offset());
    }
}
