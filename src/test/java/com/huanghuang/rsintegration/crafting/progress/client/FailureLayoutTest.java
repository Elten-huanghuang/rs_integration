package com.huanghuang.rsintegration.crafting.progress.client;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class FailureLayoutTest {
    @ParameterizedTest
    @CsvSource({"540,340", "605,340", "540,380", "701,394", "817,460", "980,551", "1239,697"})
    void scaledPanelsKeepActionsAndThreeStepsVisible(int width, int height) {
        var layout = FailureLayout.fit(width, height);
        var frame = layout.frame();
        assertTrue(frame.x() >= 0 && frame.y() >= 0);
        assertTrue(frame.right() <= width && frame.bottom() <= height);
        assertTrue(layout.banner().y() > frame.y() + layout.header());
        assertTrue(layout.banner().bottom() < layout.rail().y());
        assertTrue(layout.list().right() < layout.rail().right());
        assertTrue(layout.rail().right() < layout.detail().x());
        assertTrue(layout.card(2, 0).bottom() <= layout.list().bottom());
        assertEquals(0, layout.railLimit(3));
        assertTrue(layout.detail().w() >= 300 && layout.detail().h() >= 160);
        assertTrue(layout.console().y() - 25 > layout.banner().bottom());
        assertTrue(layout.console().bottom() < frame.bottom() - layout.footer());
        assertTrue(layout.detail().bottom() < frame.bottom() - layout.footer());
    }

    @Test
    void clippedCardsAndGapsNeverTakeFocus() {
        var layout = FailureLayout.fit(605, 340);
        var list = layout.list();
        int count = 16;
        int offset = layout.railLimit(count);
        var last = layout.card(count - 1, offset);
        assertEquals(count - 1, layout.indexAt(last.x(), last.y(), offset, count));
        assertEquals(-1, layout.indexAt(last.x(), last.bottom(), offset, count));
        assertEquals(-1, layout.indexAt(last.right(), last.y(), offset, count));
        assertEquals(-1, layout.indexAt(last.x(), list.y() - .1, offset, count));
        assertEquals(-1, layout.indexAt(last.x(), list.bottom(), offset, count));
        assertEquals(-1, layout.indexAt(last.x(), list.y(), 0, 0));
    }

    @Test
    void thumbDragReachesBothEndsEvenForLongTechnicalReports() {
        for (int limit : new int[]{0, 1, 76, 1130, 65536}) {
            int height = 203;
            int distance = height - FailureLayout.thumbHeight(height, limit);
            assertEquals(0, FailureLayout.thumbOffset(-4, height, limit));
            assertEquals(0, FailureLayout.thumbOffset(0, height, limit));
            assertEquals(limit, FailureLayout.thumbOffset(distance, height, limit));
            assertEquals(limit, FailureLayout.thumbOffset(distance + 4, height, limit));
        }
    }
}
