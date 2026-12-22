package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.model.MaterialKey;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Result;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorCenterTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({"640,360", "854,480", "960,540", "1280,720"})
    void nativeMonitorRetainsNativeViewportAndSideButtonClearance(int width, int height) {
        var standard = MonitorLayout.forNativeMonitor(width, height, false);
        var wide = MonitorLayout.forNativeMonitor(width, height, true);
        assertFalse(standard.moon());
        assertFalse(wide.moon());
        assertEquals(standard.width(), wide.width());
        assertEquals(standard.height(), wide.height());
        for (var layout : List.of(standard, wide)) {
            assertTrue(layout.nativeSideButtonX(width) + 18 <= width);
            assertTrue(layout.cellWidth() >= 80);
            var nav = com.huanghuang.rsintegration.client.gui.ControlCenterChrome.centerHeader(
                    layout.mainLeft(width), layout.mainTop(height), layout.width());
            assertTrue(nav.tabX(2) + nav.tabW() <= nav.returnX());
            assertTrue(nav.returnX() + nav.returnWidth() <= nav.themeX() - 21);
            assertTrue(nav.themeX() + 21 + 18 <= nav.closeX());
        }
    }

    @Test void centerUsesThreeColumnsAndKeepsCompactStepControlsAboveTheReusedGrid() {
        for (int width : new int[]{510, 540, 580, 594, 595, 596, 640, 752, 960, 1280, 1920}) {
            for (int height = 316; height <= 1090; height += 3) {
                var l = MonitorLayout.forCenter(width, height);
                assertTrue(l.moon());
                assertTrue(l.railX() + l.railWidth() < l.centerX());
                assertTrue(l.gridRight() < l.gridScrollbarX());
                assertTrue(l.gridScrollbarX() + l.scrollbarWidth() <= l.centerX() + l.materialWidth());
                assertTrue(l.cellWidth() >= 80);
                assertTrue(l.rows() >= 3);
                for (int i = 0; i < l.rows() * MonitorLayout.COLUMNS; i++) {
                    assertTrue(l.cellHeight(i) >= 33);
                    assertTrue(l.cellX(i) + l.cellWidth() <= l.gridRight());
                    assertTrue(l.cellY(i) + l.cellHeight(i) < l.footerTop());
                    if (i >= MonitorLayout.COLUMNS) {
                        int last = i - MonitorLayout.COLUMNS;
                        assertTrue(l.cellY(last) + l.cellHeight(last) < l.cellY(i));
                    }
                }
                assertTrue(l.detailsHeight() >= 146);
                assertTrue(l.detailsPanelWidth() >= 165);
                if (l.detailsWidth() == 0) {
                    assertTrue(l.gridHeaderY() + 22 <= l.detailsY());
                    assertEquals(l.centerX(), l.detailsX());
                } else assertTrue(l.centerX() + l.materialWidth() < l.detailsX());
                assertTrue(l.detailsX() + l.detailsPanelWidth() <= width);
                assertTrue(l.detailsY() + l.detailsHeight() < l.footerTop());
            }
        }
    }

    @Test void materialRowsReuseOnlyMatchingContentsAndCompleteness() {
        var original = new CraftMaterialView.Builder();
        original.held(List.of(new ItemStack(Items.IRON_INGOT), new ItemStack(Items.COAL)));
        var rows = new MonitorMaterialCell.Rows(original.build(), List.of());
        assertEquals(2, rows.size());
        var oldCoal = rows.get(1);
        var oldIron = rows.get(0);
        original.held(List.of(new ItemStack(Items.COAL)));
        var updated = new MonitorMaterialCell.Rows(original.build(), rows);
        assertSame(oldIron, updated.get(0));
        assertNotSame(oldCoal, updated.get(1));
        assertSame(updated.get(1), updated.get(1));
        original.incomplete();
        var partial = new MonitorMaterialCell.Rows(original.build(), updated);
        assertNotSame(oldIron, partial.get(0));
        assertEquals(oldIron.tooltip().size() + 1, partial.get(0).tooltip().size());
    }

    @Test void materialTotalsCountOnlyGuaranteedOutputAndExcludeHeldAndProcessingInputs() {
        var key = MaterialKey.of(new ItemStack(Items.IRON_INGOT));
        var row = new CraftMaterialView.Row(key, 100, 9, 1, 4, 80, 11, false);
        assertEquals("11 / 16", MonitorMoonlight.Tile.output(row, true, ""));
        assertFalse(MonitorMoonlight.Tile.output(row, false, "").contains("/"));
        var uncertain = new CraftMaterialView.Row(key, 100, 9, 1, 4, 80, 11, true);
        assertFalse(MonitorMoonlight.Tile.output(uncertain, true, "").contains("/"));
    }

    @ParameterizedTest
    @CsvSource({"510,316", "595,316", "900,490"})
    void materialCardInspectsTheRealStepAndKeepsCompactViewUsable(int width, int height) {
        var mc = client();
        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(mc);
            var l = MonitorLayout.forCenter(width, height);
            var target = new ItemStack(Items.IRON_INGOT);
            var node = new NodeProgress(17, NodeState.RUNNING, "minecraft:iron_ingot", "vanilla_furnace",
                    target, 2, 7, 1, "", Reason.NONE, "", false);
            var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 1, Result.RUNNING, Reason.NONE,
                    0, 1, 1, null, List.of(node), new CraftOutputProgress(2, 7));
            var materials = new CraftMaterialView.Builder();
            materials.held(List.of(target));
            var job = new MonitorExecution(target, snapshot, materials.build());
            var task = job.taskView();
            var controls = new ArrayList<AbstractWidget>();
            var revealed = new AtomicInteger(-1);
            Runnable noop = () -> {};
            var callbacks = new MonitorPanel.Callbacks(noop, () -> true, () -> 0, () -> false,
                    noop, () -> 0, () -> false, null, noop, noop, noop, null, () -> 0);
            var panel = new MonitorPanel(l, 0, 0, width, height, controls::add, id -> {},
                    revealed::set, null, false, callbacks);
            var cells = job.materials().rows().stream().map(r -> MonitorMaterialCell.from(r, true)).toList();
            panel.updateTasks(List.of(task), task.id(), true);
            panel.updateSelection(job, task.id(), job, List::of, cells, true, false, false);
            assertTrue(panel.cancelSelectedButton().active);
            assertNull(panel.cancelAllNativeButton());
            assertTrue(panel.mouseClicked(l.cellX(0) + 2, l.cellY(0) + 2, 0));
            assertTrue(panel.showingMaterial());
            assertTrue(panel.keyPressed(GLFW.GLFW_KEY_ESCAPE));
            assertFalse(panel.showingMaterial());
            assertTrue(panel.mouseClicked(l.cellX(0) + 2, l.cellY(0) + 2, 0));
            assertTrue(panel.mouseClicked(width / 2, height / 2 + 83, 0));
            assertFalse(panel.showingMaterial());
            assertEquals(l.detailsWidth() == 0, panel.detailsReplaceGrid());
            assertEquals(0, revealed.get());
            assertTrue(panel.keyPressed(GLFW.GLFW_KEY_ESCAPE));
            if (l.detailsWidth() == 0) {
                assertTrue(panel.keyPressed(GLFW.GLFW_KEY_ESCAPE));
                assertFalse(panel.detailsReplaceGrid());
            }
        }
    }

    @Test void duplicateTargetsStaySeparateAndTaskHitsRespectTheRenderedRowGaps() {
        var mc = client();
        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(mc);
            AtomicReference<UUID> selected = new AtomicReference<>();
            var rail = new MonitorTaskList(10, 20, 124, 330, selected::set, widget -> {}, true);
            var list = new ArrayList<MonitorTaskView>();
            for (int i = 0; i < 20; i++) {
                var snapshot = new CraftProgressSnapshot(UUID.randomUUID(), 1, Result.RUNNING, Reason.NONE,
                        0, 1, 1, null, List.of(), new CraftOutputProgress(2, 7));
                list.add(new MonitorExecution(new ItemStack(Items.IRON_INGOT), snapshot, CraftMaterialView.EMPTY).taskView());
            }
            rail.update(list, list.get(0).id(), null);
            rail.onClick(22, 44);
            assertEquals(list.get(0).id(), selected.get());
            rail.onClick(22, 90);
            assertEquals(list.get(0).id(), selected.get());
            rail.onClick(22, 94);
            assertEquals(list.get(1).id(), selected.get());
            rail.mouseScrolled(22, 94, -1);
            rail.onClick(22, 94);
            assertEquals(list.get(2).id(), selected.get());
        }
    }

    private static Minecraft client() {
        var mc = mock(Minecraft.class);
        var font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        RsiTestKit.setField(mc, "font", font);
        return mc;
    }
}
