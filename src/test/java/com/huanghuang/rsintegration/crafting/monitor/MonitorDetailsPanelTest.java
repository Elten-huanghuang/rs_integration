package com.huanghuang.rsintegration.crafting.monitor;

import com.huanghuang.rsintegration.crafting.progress.model.MachineCycleProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftMaterialView;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.NodeState;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.WaitingInput;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MonitorDetailsPanelTest extends BootstrapTest {
    private final ItemStack part = new ItemStack(Items.DIAMOND);
    private final ItemStack target = new ItemStack(Items.DIAMOND_BLOCK);

    private CraftProgressSnapshot snapshot(UUID id, int completed) {
        var root = new NodeProgress(101, NodeState.BLOCKED, "test:root", "generic", target,
                0, 1, 0, "", Reason.WAITING_MATERIALS, "", false,
                List.of(new WaitingInput(part, 9, 29)), false, MachineCycleProgress.UNKNOWN);
        var source = new NodeProgress(29, NodeState.RUNNING, "test:part", "generic", part,
                completed, 9, 1, "", Reason.NONE, "", false);
        return new CraftProgressSnapshot(id, completed + 1, CraftProgressSnapshot.Result.RUNNING,
                Reason.NONE, 0, 2, 1, null, List.of(root, source));
    }

    @Test void onlyUnchangedRowsWithTheSameSnapshotIndexMayBeReused() {
        var before = snapshot(UUID.randomUUID(), 1);
        var after = snapshot(before.craftId(), 2);
        var oldRows = MonitorStepEntry.filter(MonitorStepEntry.forRsi(before), "", false);
        var rows = MonitorStepEntry.forRsi(after, before, oldRows);
        assertSame(oldRows.get(1), rows.get(0));
        assertNotSame(oldRows.get(0), rows.get(1));
        assertEquals(2.0 / 9, rows.get(1).completedFraction());
    }

    @Test void materialLinkUsesTheProducerBeforeAConsumerAndChecksTags() {
        var graph = new MonitorDependencyDetails(snapshot(UUID.randomUUID(), 0));
        assertEquals(29, graph.stepForMaterial(part));
        var other = part.copy();
        other.getOrCreateTag().putString("variant", "other");
        assertEquals(-1, graph.stepForMaterial(other));
        assertEquals(-1, graph.stepForMaterial(ItemStack.EMPTY));
    }

    @ParameterizedTest
    @CsvSource({"165,146", "212,364"})
    void fromDiagnosticToUpstreamAndBackKeepsTheFilterAndRevealsMaterials(int width, int height) {
        var client = mock(Minecraft.class);
        var font = mock(Font.class);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
        RsiTestKit.setField(client, "font", font);
        try (var games = mockStatic(Minecraft.class)) {
            games.when(Minecraft::getInstance).thenReturn(client);
            var widgets = new ArrayList<AbstractWidget>();
            var reveals = new ArrayList<Integer>();
            var pane = new MonitorDetailsPanel(10, 20, width, height, widgets::add, reveals::add, "", true, true);
            var snapshot = snapshot(UUID.randomUUID(), 1);
            var materials = new CraftMaterialView.Builder();
            materials.held(List.of(part, target));
            var execution = new MonitorExecution(target, snapshot, materials.build());
            pane.setVisible(true);
            pane.update(execution, snapshot.craftId(), execution, List::of);
            var reason = widgets.stream().filter(w -> w instanceof MonitorStepCards.ReasonButton && w.visible)
                    .map(MonitorStepCards.ReasonButton.class::cast).findFirst().orElseThrow();
            reason.onPress();
            assertEquals(MonitorDiagnostics.Kind.DEPENDENCIES, pane.viewState().kind());
            assertTrue(pane.mouseClicked(20, reason.getY() + reason.getHeight() + 8, 0));
            assertEquals(101, pane.viewState().nodeId());
            assertEquals(1, pane.selectedMaterial());
            // The first two rows carry the step and its operation counts.
            assertTrue(pane.mouseClicked(18, 20 + 24 + 2 * (height < 185 ? 39 : 44) + 2, 0));
            assertEquals(29, pane.viewState().nodeId());
            assertEquals(0, pane.selectedMaterial());
            assertTrue(pane.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            assertEquals(101, pane.viewState().nodeId());
            assertTrue(pane.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            assertEquals(-1, pane.viewState().nodeId());
            assertEquals(MonitorDiagnostics.Kind.DEPENDENCIES, pane.viewState().kind());
            assertEquals(List.of(1, 0, 1), reveals);
            assertTrue(pane.keyPressed(GLFW.GLFW_KEY_SLASH, 0, 0));
            assertTrue(pane.charTyped('/', 0));
            assertTrue(pane.searchFocused());
            assertEquals("", pane.query());
            assertTrue(pane.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            assertFalse(pane.searchFocused());
            assertTrue(pane.inspectMaterial(part));
            assertEquals(29, pane.viewState().nodeId());
        }
    }
}
