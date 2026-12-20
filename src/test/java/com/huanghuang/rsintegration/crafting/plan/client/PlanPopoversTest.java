package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.MachineSelectionMode;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection.Source;
import com.huanghuang.rsintegration.crafting.plan.MachineCandidateView;
import com.huanghuang.rsintegration.crafting.plan.client.PlanPopovers.Kind;
import com.huanghuang.rsintegration.crafting.plan.client.PlanPopovers.View;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import net.minecraft.client.gui.Font;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.mockito.Mockito.mock;

class PlanPopoversTest {
    private final PlanWorkspaceLayout small = PlanWorkspaceLayout.create(320, 240, true, 240);
    private final List<MachineCandidateView> candidates = Collections.nCopies(12, mock(MachineCandidateView.class));
    private final List<Map.Entry<MachineSelectionMode, Integer>> choices = new ArrayList<>();
    private final List<Integer> quantities = new ArrayList<>();
    private final List<Source> sources = new ArrayList<>();
    private final List<MachineCandidateView> opened = new ArrayList<>();
    private int cycles;
    private final PlanPopovers popovers = new PlanPopovers(new PlanPopovers.Actions(
            quantities::add, sources::add, () -> cycles++, () -> fail("Not the requested machine"),
            (mode, index) -> choices.add(Map.entry(mode, index))));

    private View view(PlanWorkspaceLayout layout, Rect anchor, boolean calculating) {
        return new View(layout, anchor, MaterialSourceSelection.ALL, true, candidates,
                MachineSelectionMode.AUTO, -1, calculating, true);
    }

    private void show(Kind kind) {
        popovers.close();
        popovers.toggle(kind, null, null, () -> {});
        assertEquals(kind, popovers.currentKind());
    }

    @Test void menusStayInsideTheVisibleWorkspaceAtEveryGuiScale() {
        for (int[] size : new int[][]{{320, 240}, {427, 240}, {480, 270}, {640, 360}, {960, 540}, {1920, 1080}}) {
            PlanWorkspaceLayout layout = PlanWorkspaceLayout.create(size[0], size[1], true, 240);
            for (Rect anchor : List.of(layout.header(), layout.sourcesBar(), layout.quantity(), layout.content())) {
                for (Kind kind : List.of(Kind.MACHINES, Kind.SOURCES, Kind.QUANTITY)) {
                    show(kind);
                    Rect menu = popovers.bounds(view(layout, anchor, false));
                    assertNotNull(menu);
                    assertTrue(menu.x() > layout.frame().x() && menu.right() < layout.frame().right());
                    assertTrue(menu.y() > layout.header().bottom() && menu.bottom() < layout.frame().bottom());
                    if (kind == Kind.MACHINES) assertTrue(menu.height() >= 171, "At least three full machine cards");
                }
            }
        }
    }

    @Test void outsideConfirmationClickClosesMenuWithoutSubmittingOrEditing() {
        show(Kind.QUANTITY);
        Rect confirm = small.confirm();
        assertTrue(popovers.click(view(small, small.quantity(), false), null, confirm.x() + 3, confirm.y() + 3, 0));
        assertFalse(popovers.isOpen());
        assertTrue(quantities.isEmpty());
    }

    @Test void quantityGridAndSourcesUseIndependentKeyboardTargets() {
        View view = view(small, small.quantity(), false);
        show(Kind.QUANTITY);
        for (int key : new int[]{GLFW_KEY_HOME, GLFW_KEY_RIGHT, GLFW_KEY_DOWN, GLFW_KEY_ENTER})
            assertTrue(popovers.keyPressed(key, view));
        assertEquals(List.of(5), quantities);
        assertFalse(popovers.isOpen());

        show(Kind.QUANTITY);
        Rect menu = popovers.bounds(view);
        assertTrue(popovers.click(view, null, menu.right() - 15, menu.bottom() - 13, 1));
        assertEquals(List.of(5, -64), quantities);
        assertFalse(popovers.isOpen());

        show(Kind.SOURCES);
        for (int key : new int[]{GLFW_KEY_DOWN, GLFW_KEY_DOWN, GLFW_KEY_SPACE, GLFW_KEY_END, GLFW_KEY_KP_ENTER})
            assertTrue(popovers.keyPressed(key, view));
        assertEquals(List.of(Source.STORAGE_NETWORK), sources);
        assertEquals(1, cycles);
        assertTrue(popovers.isOpen());
        assertTrue(popovers.keyPressed(GLFW_KEY_ESCAPE, view));
        assertFalse(popovers.keyPressed(GLFW_KEY_ENTER, view));
    }

    @Test void machineButtonsUseTheVisibleRowAndOpenWithoutAlteringRouting() {
        View view = view(small, small.header(), false);
        Font font = mock(Font.class);
        popovers.setOpenCandidate(opened::add);
        show(Kind.MACHINES);
        Rect menu = popovers.bounds(view);
        int y = menu.y() + 77;
        assertTrue(popovers.scroll(view, menu.x() + 45, y, -2));
        // The gutters and gap between the first and second visible row cannot pick a machine.
        assertTrue(popovers.click(view, font, menu.x() + 7, y, 0));
        assertTrue(popovers.click(view, font, menu.x() + 44, menu.y() + 89, 0));
        assertTrue(choices.isEmpty());
        assertTrue(popovers.click(view, font, menu.right() - 116, y, 0));
        assertTrue(popovers.click(view, font, menu.right() - 76, y, 0));
        assertTrue(popovers.click(view, font, menu.right() - 36, y, 0));
        assertEquals(List.of(Map.entry(MachineSelectionMode.PREFERRED, 2), Map.entry(MachineSelectionMode.EXCLUSIVE, 2)), choices);
        assertEquals(1, opened.size());
        assertFalse(popovers.isOpen());
    }

    @Test void keyboardCanSelectTheLastMachineAndRecalculationLocksAllMachineActions() {
        popovers.setOpenCandidate(opened::add);
        var recheck = new ArrayList<Boolean>();
        popovers.setRecheck(() -> recheck.add(true));
        show(Kind.MACHINES);
        View view = view(small, small.header(), false);
        for (int key : new int[]{GLFW_KEY_END, GLFW_KEY_RIGHT, GLFW_KEY_RIGHT, GLFW_KEY_ENTER})
            assertTrue(popovers.keyPressed(key, view));
        assertEquals(List.of(Map.entry(MachineSelectionMode.EXCLUSIVE, 11)), choices);
        assertTrue(popovers.keyPressed(GLFW_KEY_F5, view));
        View waiting = view(small, small.header(), true);
        assertTrue(popovers.keyPressed(GLFW_KEY_F5, waiting));
        assertEquals(1, recheck.size());
        assertTrue(popovers.keyPressed(GLFW_KEY_END, waiting));
        assertTrue(popovers.keyPressed(GLFW_KEY_ENTER, waiting));
        Rect menu = popovers.bounds(waiting);
        assertTrue(popovers.click(waiting, mock(Font.class), menu.right() - 36, menu.y() + 77, 0));
        assertTrue(opened.isEmpty());
        assertEquals(1, choices.size());
        assertTrue(popovers.isOpen());
    }
}
