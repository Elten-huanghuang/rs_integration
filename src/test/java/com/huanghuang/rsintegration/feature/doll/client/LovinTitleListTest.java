package com.huanghuang.rsintegration.feature.doll.client;

import com.huanghuang.rsintegration.feature.doll.LovinState;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;
import com.huanghuang.rsintegration.client.gui.style.ListScrollState;

import java.util.ArrayList;
import java.util.List;

import static com.huanghuang.rsintegration.feature.doll.client.LovinTitleList.Filter.*;
import static org.junit.jupiter.api.Assertions.*;

class LovinTitleListTest {
    private static final int ALL_TITLES = (1 << 21) - 1;
    private final LovinTitleList list = new LovinTitleList();
    private final List<Integer> sent = new ArrayList<>();

    @Test
    void openNearEquippedTitleAndKeepOriginalIndicesAfterFiltering() {
        list.sync(ALL_TITLES, 1 << 7 | 1 << 19, 7);
        assertEquals(21, list.total());
        assertEquals(2, list.unlockedCount());
        assertEquals(5, list.initialOffset());
        assertEquals(7, list.titleAt(list.initialOffset() + 2));
        list.filter(SPECIAL);
        assertEquals(9, list.size());
        assertEquals(12, list.titleAt(0));
        assertEquals(20, list.titleAt(8));
        assertEquals(0, list.initialOffset());
        list.filter(UNLOCKED);
        assertEquals(2, list.size());
        assertEquals(7, list.titleAt(0));
        assertEquals(19, list.titleAt(1));
        list.choose(list.titleAt(1), sent::add);
        assertEquals(List.of(19), sent);
        list.sync(ALL_TITLES, 1 << 7 | 1 << 19, 19);
        assertEquals(19, list.displayed());
    }

    @Test
    void lockedPreviewSurvivesFilteringAndTimerUpdatesWithoutSendingAnything() {
        list.sync(ALL_TITLES, 1 << 7, 7);
        list.choose(20, sent::add);
        list.filter(UNLOCKED);
        list.sync(ALL_TITLES, 1 << 7, 7);
        assertTrue(sent.isEmpty());
        assertEquals(20, list.displayed());
        list.filter(ALL);
        list.choose(7, sent::add);
        assertEquals(List.of(7), sent);
        assertEquals(7, list.displayed());
        list.choose(20, sent::add);
        list.choose(LovinState.AUTO, sent::add);
        assertEquals(7, list.displayed());
        list.choose(LovinState.HIDDEN, sent::add);
        list.sync(ALL_TITLES, 1 << 7, -1);
        assertEquals(-1, list.displayed());
        assertEquals(List.of(7, -2, -1), sent);
    }

    @Test
    void removedOrNewlyUnlockedPreviewFallsBackToServerChoice() {
        list.sync(ALL_TITLES, 1, 0);
        list.choose(16, sent::add);
        int available = ALL_TITLES & ~(1 << 16);
        list.sync(available, 1, 0);
        assertEquals(0, list.displayed());
        assertEquals(20, list.total());
        list.filter(SPECIAL);
        assertEquals(8, list.size());
        assertEquals(17, list.titleAt(4));
        list.choose(16, sent::add);
        assertEquals(0, list.displayed());
        list.choose(17, sent::add);
        list.sync(available, 1 | 1 << 17, 0);
        assertEquals(0, list.displayed());
        assertTrue(sent.isEmpty());
    }

    @Test
    void sharedTitleAndBookKeyboardPagesKeepTheirOwnRowCountsAndClamp() {
        for (int rows : new int[]{6, 8}) {
            boolean titleList = rows == 6;
            assertEquals(-rows, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_PAGE_UP, rows, false, false, titleList));
            assertEquals(rows, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_PAGE_DOWN, rows, false, false, titleList));
            assertEquals(titleList ? -1 : 0, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_UP, rows, true, false, titleList));
            assertEquals(0, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_UP, rows, false, true, titleList));
            assertEquals(titleList ? 1 : 0, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_DOWN, rows, false, true, titleList));
            assertEquals(0, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_DOWN, rows, true, false, titleList));
            assertEquals(0, DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_ENTER, rows, true, true, titleList));
            var scroll = new ListScrollState();
            scroll.range(11, rows);
            scroll.scroll(DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_PAGE_DOWN, rows, false, false, titleList));
            assertEquals(11 - rows, scroll.offset());
            scroll.scroll(DollGalleryScreen.listKeyStep(GLFW.GLFW_KEY_PAGE_UP, rows, false, false, titleList));
            assertEquals(0, scroll.offset());
        }
    }

    @Test
    void emptyAndOutOfRangeRowsDoNotSelectOrWrapBits() {
        list.sync(Integer.MIN_VALUE | 3, Integer.MIN_VALUE, 31);
        assertEquals(2, list.total());
        assertEquals(0, list.unlockedCount());
        list.filter(UNLOCKED);
        assertEquals(0, list.size());
        assertEquals(-1, list.titleAt(-1));
        assertEquals(-1, list.titleAt(0));
        list.choose(32, sent::add);
        list.choose(-3, sent::add);
        list.choose(0, sent::add);
        assertTrue(sent.isEmpty());
        assertEquals(-1, list.displayed());
    }
}
