package com.huanghuang.rsintegration.crafting.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.machine.client.MachinePreferenceClient;
import com.huanghuang.rsintegration.machine.client.MachineTabHandler;
import com.huanghuang.rsintegration.network.binding.MachineFavoriteKey;
import com.huanghuang.rsintegration.network.binding.model.BindingInfo;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.stream.IntStream;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.getField;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.setField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MachineCenterLayoutTest extends BootstrapTest {
    @Test
    void preferenceOnlySyncUpdatesTheRowsWithoutRebindingAnyMachine() {
        var screen = new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND);
        var oldBlocked = MachinePreferenceClient.blockedSnapshot();
        var oldFavorites = MachinePreferenceClient.favorites();
        var machine = new BindingInfo("test:terminal", ResourceLocation.parse("minecraft:overworld"),
                new BlockPos(1, 65, 3), "test:machine", "Machine", null, null);
        var key = MachineFavoriteKey.from(machine);
        try (var transport = mockStatic(MachineTabHandler.class)) {
            transport.when(MachineTabHandler::getAllBoundMachinesForManagement).thenReturn(List.of(machine));
            MachinePreferenceClient.clear();
            setField(screen, "activeFilter", MachineManagementScreen.Filter.AUTO_BLOCKED);
            List<BindingInfo> visible = getField(screen, "filtered");
            screen.tick();
            assertTrue(visible.isEmpty());
            MachinePreferenceClient.update(List.of(), List.of(key));
            assertThrows(UnsupportedOperationException.class, () -> MachinePreferenceClient.blockedSnapshot().clear());
            screen.tick();
            assertEquals(List.of(machine), visible);
            MachinePreferenceClient.update(List.of(), List.of());
            screen.tick();
            assertTrue(visible.isEmpty());
            setField(screen, "activeFilter", MachineManagementScreen.Filter.FAVORITED);
            MachinePreferenceClient.update(List.of(key), List.of());
            screen.tick();
            assertEquals(List.of(machine), visible);
        } finally {
            MachinePreferenceClient.update(oldFavorites, oldBlocked);
        }
    }

    @ParameterizedTest
    @CsvSource({"510,316,4", "591,341,2", "678,409,4", "900,504,4", "1180,630,2"})
    void toolbarCardsAndFooterStaySeparateAcrossSizes(int w, int h, int filters) {
        var frame = new UiRect(7, 8, w, h);
        var layout = MachineCenterLayout.create(frame, 36, 32, filters);
        assertTrue(layout.chipX(filters - 1) + layout.chipWidth() <= layout.toolbar().right());
        assertTrue(layout.toolbar().right() <= layout.search().x());
        assertTrue(layout.search().bottom() < layout.grid().y());
        assertTrue(layout.grid().bottom() < layout.enable().y());
        assertTrue(layout.enable().right() < layout.mode().x());
        assertTrue(layout.mode().right() < layout.back().x());
        assertTrue(layout.back().right() <= frame.right());
        assertTrue(layout.track().right() <= frame.right());
        assertTrue(layout.tileX(layout.columns() - 1) + layout.tileWidth() <= layout.grid().right());
        assertTrue(layout.columns() >= 3 && layout.columns() <= 4);
        assertTrue(layout.tileHeight() >= 60);
        assertEquals(0, layout.maxOffset(layout.columns() * 3));
        int x = layout.tileX(1), y = layout.tileY(1, 0);
        assertTrue(layout.nameY(y) > y);
        assertTrue(layout.nameY(y) + 9 <= layout.toggle(x, y, 36).y());
        var box = layout.checkbox(x, y);
        assertEquals(box.w(), box.h());
        assertEquals(0, box.w() % 2);
        assertEquals(layout.statusY(y) * 2, box.y() + box.bottom());
        assertTrue(layout.toggle(x, y, 36).contains(box.x(), box.y()));
        assertTrue(layout.toggle(x, y, 36).contains(box.right() - 1, box.bottom() - 1));
        assertTrue(layout.toggle(x, y, 36).bottom() < layout.priorityY(y));
        assertTrue(layout.priorityY(y) + 12 <= layout.separator(y));
        assertTrue(layout.rename(x, y).y() > layout.separator(y));
        assertTrue(layout.rename(x, y).bottom() <= y + layout.tileHeight());
        for (int count = 1; count <= 100; count++) {
            int offset = layout.maxOffset(count);
            assertEquals(count, layout.visibleEnd(offset, count));
            int last = layout.tileY(count - 1, offset) + layout.tileHeight();
            if (offset > 0) assertEquals(layout.grid().bottom(), last);
            else assertTrue(last <= layout.grid().bottom());
        }
    }

    @ParameterizedTest
    @CsvSource({"510,316","678,409","900,504"})
    void scrollingAndMarqueeHitTheVisibleBindingInsteadOfTheFirstRow(int w, int h) {
        var layout = MachineCenterLayout.create(new UiRect(12, 24, w, h), 36, 32, 4);
        var screen = new MachineManagementScreen(null, MachineManagementScreen.View.ALL_BOUND);
        setField(screen, "layout", layout);
        setField(screen, "wellRect", layout.grid());
        setField(screen, "gridX", layout.grid().x());
        setField(screen, "gridY", layout.grid().y());
        setField(screen, "gridWidth", layout.grid().w());
        setField(screen, "gridHeight", layout.grid().h());
        setField(screen, "tileWidth", layout.tileWidth());
        List<BindingInfo> visible = getField(screen, "filtered");
        visible.addAll(IntStream.range(0, 61).mapToObj(i -> new BindingInfo("test:terminal",
                ResourceLocation.parse("minecraft:overworld"), new BlockPos(i, 64, 0),
                "test:machine", "Machine", null, null)).toList());
        UiScroll scroll = getField(screen, "rowScroll");
        scroll.setMaxOffset(layout.maxOffset(visible.size()));
        double x = layout.grid().x() + 3, y = layout.grid().y() + 2;
        assertTrue(screen.centerMouseScrolled(x, y, -1));
        assertEquals(layout.pitch(), scroll.offset());
        int first = layout.visibleStart(scroll.offset());
        assertEquals(layout.columns(), first);
        try (var transport = mockStatic(MachineTabHandler.class);
             var preferences = mockStatic(MachinePreferenceClient.class)) {
            var selected = List.copyOf(visible.subList(first, first + 2));
            double end = layout.tileX(first + 1) + layout.tileWidth() - 2;
            assertTrue(screen.centerMouseClicked(x, y, 1));
            assertTrue(screen.centerMouseDragged(end, y + 12, 1, end - x, 12));
            assertTrue(screen.centerMouseReleased(end, y + 12, 1));
            preferences.verify(() -> MachinePreferenceClient.requestAutomationBlocked(selected, true));
            transport.verify(() -> MachineTabHandler.onUnbind(any()), never());
        }
    }
}
