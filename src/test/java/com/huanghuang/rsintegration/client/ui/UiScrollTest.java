package com.huanghuang.rsintegration.client.ui;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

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
    void draggingFromAnInexactThumbPixelPreservesThePressedOffset() {
        scroll.setExtent(1000, 100);
        scroll.setOffset(456);
        assertTrue(scroll.beginDrag(track, 20, 12, 63.25));
        assertEquals(456, scroll.offset());
        for (int repeat = 0; repeat < 10; repeat++) {
            assertTrue(scroll.drag(63.25));
            assertEquals(456, scroll.offset());
            assertTrue(scroll.drag(64.25));
            assertEquals(467, scroll.offset());
            assertTrue(scroll.drag(62.25));
            assertEquals(445, scroll.offset());
        }
        assertTrue(scroll.drag(63.25));
        assertEquals(456, scroll.offset());
    }

    @Test
    void evenAFractionOutsideTheTrackClampsTheOffsetAndCanReturnToTheGrab() {
        scroll.setMaxOffset(900);
        // 偏移 9 仍绘制在轨道首像素；相对位移公式在 y=19.75 会残留约 6。
        scroll.setOffset(9);
        assertTrue(scroll.beginDrag(track, 20, 12, 20));
        assertTrue(scroll.drag(19.75));
        assertEquals(0, scroll.offset());
        assertTrue(scroll.drag(20));
        assertEquals(9, scroll.offset());
        assertTrue(scroll.endDrag());

        scroll.setOffset(899);
        assertTrue(scroll.beginDrag(track, 20, 12, 118.75));
        assertTrue(scroll.drag(120));
        assertEquals(900, scroll.offset());
        assertTrue(scroll.drag(118.75));
        assertEquals(899, scroll.offset());
    }

    @Test
    void wheelClampsBeforeNarrowingAtTheLargestLegalOffset() {
        scroll.setMaxOffset(Integer.MAX_VALUE);
        scroll.setOffset(Integer.MAX_VALUE - 1);
        assertTrue(scroll.wheel(-1, 3));
        assertEquals(Integer.MAX_VALUE, scroll.offset());
        assertFalse(scroll.wheel(-1, 3));
        assertTrue(scroll.wheel(0.25, 1));
        assertEquals(Integer.MAX_VALUE - 1, scroll.offset());
        assertTrue(scroll.wheel(-0.25, 1));
        assertEquals(Integer.MAX_VALUE, scroll.offset());
    }

    @Test
    void wheelWithHugeFiniteDeltasSaturatesInTheCorrectDirection() {
        scroll.setMaxOffset(Integer.MAX_VALUE);
        scroll.setOffset(100);
        assertTrue(scroll.wheel(-Double.MAX_VALUE, 3));
        assertEquals(Integer.MAX_VALUE, scroll.offset());
        assertTrue(scroll.wheel(Double.MAX_VALUE, 3));
        assertEquals(0, scroll.offset());
        assertFalse(scroll.wheel(Double.MAX_VALUE, 3));
    }

    @Test
    void visibleRowRoundingDoesNotOverflowAtTheLargestOffsets() {
        scroll.setMaxOffset(Integer.MAX_VALUE);
        scroll.setOffset(Integer.MAX_VALUE);
        assertEquals(134_217_727, scroll.firstVisibleRow(16));
        assertEquals(134_217_730, scroll.lastVisibleRow(16, 32, Integer.MAX_VALUE));
        assertEquals(Integer.MAX_VALUE, scroll.lastVisibleRow(1, 32, Integer.MAX_VALUE));
        assertEquals(0, scroll.lastVisibleRow(0, 32, Integer.MAX_VALUE));
        assertEquals(2, scroll.lastVisibleRow(Integer.MAX_VALUE, 1, Integer.MAX_VALUE));
    }

    @Test
    void ensureVisibleComputesItemAndViewportEndsWithoutOverflow() {
        scroll.setMaxOffset(Integer.MAX_VALUE);
        scroll.setOffset(Integer.MAX_VALUE - 20);
        scroll.ensureVisible(Integer.MAX_VALUE - 5, 10, 16);
        assertEquals(Integer.MAX_VALUE - 11, scroll.offset());

        scroll.setOffset(Integer.MAX_VALUE - 2);
        scroll.ensureVisible(Integer.MAX_VALUE - 1, 1, 8);
        assertEquals(Integer.MAX_VALUE - 2, scroll.offset());

        scroll.ensureVisible(Integer.MAX_VALUE, 16, 1);
        assertEquals(Integer.MAX_VALUE, scroll.offset());
        scroll.ensureVisible(5, 16, 1);
        assertEquals(5, scroll.offset());
    }

    @Test
    void thumbGeometryComputesProductsAndSumsWithoutIntOverflow() {
        scroll.setMaxOffset(2_000_000_000);
        assertEquals(333_333_333, scroll.thumbHeight(1_000_000_000, 14));
        scroll.setOffset(1_234_567_890);
        assertEquals(69, scroll.thumbY(20, 100, 20));
        scroll.setOffset(2_000_000_000);
        assertEquals(100, scroll.thumbY(20, 100, 20));
    }

    @Test
    void draggingAcrossLargeOffsetRangesHasNoCumulativeDrift() {
        SplittableRandom random = new SplittableRandom(0x55495343L);
        for (int repeat = 0; repeat < 1024; repeat++) {
            int max = random.nextInt(100_000_000, Integer.MAX_VALUE);
            int start = random.nextInt(max);
            int height = random.nextInt(20, 1500);
            int thumb = random.nextInt(2, height);
            int travel = height - thumb;
            UiRect rail = new UiRect(4, 20, 8, height);
            scroll.setMaxOffset(max);
            scroll.setOffset(start);
            int y = 20 + (int) ((long) travel * start / max);
            assertEquals(y, scroll.thumbY(20, height, thumb));
            double press = y + 0.5;
            assertTrue(scroll.beginDrag(rail, thumb, 8, press));
            assertEquals(start, scroll.offset());
            // 选取轨道内部坐标，验证相对抓取点，不以每次拖动后的状态为新起点。
            double target = Math.min(rail.bottom() - 0.25, Math.max(rail.y(), press + 1.25));
            int expected = (int) Math.max(0, Math.min(max, Math.round(start + (target - press) * max / travel)));
            assertTrue(scroll.drag(target));
            assertEquals(expected, scroll.offset());
            assertTrue(scroll.drag(rail.y() - 0.25));
            assertEquals(0, scroll.offset());
            assertTrue(scroll.drag(rail.bottom()));
            assertEquals(max, scroll.offset());
            assertTrue(scroll.drag(press));
            assertEquals(start, scroll.offset());
        }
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
