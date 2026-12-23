package com.huanghuang.rsintegration.crafting.progress.client;

import com.huanghuang.rsintegration.crafting.planning.PlanningProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftOutputProgress;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Reason;
import com.huanghuang.rsintegration.crafting.progress.snapshot.CraftProgressSnapshot.Result;
import com.huanghuang.rsintegration.crafting.ui.PlanningHudLayout;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class CraftProgressHudTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({"320,240", "854,480", "1280,720", "1280,960", "1919,1079", "1920,1080", "3840,2160"})
    void evenTheCombinedHudAndItsReasonRespectConfiguredEdges(int w, int h) {
        int maxHeight = CraftProgressHud.height(true, true, true);
        for (int gui = 1; gui <= 8; gui++) {
            int guiW = (w + gui - 1) / gui, guiH = (h + gui - 1) / gui;
            float last = 0;
            for (double size : new double[]{.75, 1, 1.5}) {
                float ratio = CraftProgressHud.ratio(guiW, guiH, gui, size);
                assertTrue(ratio >= last);
                last = ratio;
                int width = Math.round(guiW / ratio), height = Math.round(guiH / ratio);
                int frame = CraftProgressHud.WIDTH, margin = CraftProgressHud.MARGIN;
                assertTrue(gui * ratio >= .999f);
                if (w >= 854) {
                    assertTrue(frame <= width * .42);
                    assertTrue(maxHeight <= height * .55);
                }
                for (double anchor : new double[]{0, .33, .5, 1}) {
                    var placement = PlanningHudLayout.place(width, height, frame, frame,
                            maxHeight, margin, anchor, anchor);
                    assertTrue(placement.visible());
                    assertTrue(placement.x() >= margin && placement.y() >= margin);
                    assertTrue(placement.x() + frame <= width - margin);
                    assertTrue(placement.y() + maxHeight <= height - margin);
                }
            }
        }
    }

    @Test void draggingHudKeepsGrabOffsetAndClampsToAvailableTravel() {
        assertEquals(0.5, CraftProgressHud.draggedAnchor(100, 20, 300, 140, 10, 0), 1e-9);
        assertEquals(0, CraftProgressHud.draggedAnchor(-100, 20, 300, 140, 10, 0.5));
        assertEquals(1, CraftProgressHud.draggedAnchor(400, 0, 300, 140, 10, 0.5));
        assertEquals(0.37, CraftProgressHud.draggedAnchor(90, 20, 100, 140, 10, 0.37));
    }

    @Test void combinedCardHasJustOneShortcutRowAndNoOrphanDetail() {
        int hint = CraftProgressHud.height(false, false, false);
        int planning = CraftProgressHud.height(true, false, false);
        int execution = CraftProgressHud.height(false, true, false);
        assertTrue(hint > 0);
        assertEquals(planning, CraftProgressHud.height(true, false, true));
        assertEquals(planning + execution - hint, CraftProgressHud.height(true, true, false));
        assertTrue(CraftProgressHud.height(true, true, true) > CraftProgressHud.height(true, true, false));
    }

    @Test void aFailedPlanReportsTheServerReasonInsteadOfAnActivePhase() {
        var task = new PlanningProgressSnapshot(1, 1, null, PlanningProgressSnapshot.State.FAILED,
                PlanningProgressSnapshot.Phase.DEMAND_TREE, 1_200, Component.literal("No matching recipe"));
        assertEquals("No matching recipe", CraftProgressHud.planningDetail(task));
    }

    @Test void downstreamWaitingBelongsToTheStepUnlessTheEntireJobIsWaiting() {
        var node = new CraftProgressSnapshot.NodeProgress(1, CraftProgressSnapshot.NodeState.BLOCKED,
                "test:iron_ingot", "vanilla_furnace", new ItemStack(Items.IRON_INGOT),
                0, 4, 0, "", Reason.WAITING_MATERIALS, "", false);
        var id = UUID.randomUUID();
        var active = new CraftProgressSnapshot(id, 1, Result.RUNNING, Reason.NONE, 0, 2, 1, null, List.of(node));
        var waiting = new CraftProgressSnapshot(id, 2, Result.WAITING, Reason.WAITING_MATERIALS,
                0, 2, 0, null, List.of(node));
        assertEquals(node, CraftProgressPresentation.stepWithReason(active));
        assertNull(CraftProgressPresentation.stepWithReason(waiting));
        assertEquals(CraftProgressOverlay.hudDetail(active), CraftProgressPresentation.hudDetail(active, node));
    }

    @Test void theOutputTakesPriorityButASingleStepCanProgressWithoutAnOutputCounter() {
        var node = new CraftProgressSnapshot.NodeProgress(0, CraftProgressSnapshot.NodeState.RUNNING,
                "test:iron_ingot", "vanilla_furnace", new ItemStack(Items.IRON_INGOT),
                24, 64, 24, "", Reason.NONE, "", false);
        var id = UUID.randomUUID();
        var snapshot = new CraftProgressSnapshot(id, 2, Result.RUNNING, Reason.NONE, 0, 1, 1, null, List.of(node));
        assertEquals(37, CraftProgressHud.percentage(snapshot));
        var known = new CraftProgressSnapshot(id, 3, Result.RUNNING, Reason.NONE, 0, 1, 1, null,
                List.of(node), new CraftOutputProgress(2, 4));
        assertEquals(50, CraftProgressHud.percentage(known));
        for (Result result : Result.values()) {
            var full = new CraftProgressSnapshot(id, 4, result, Reason.NONE, 1, 1, 0, null,
                    List.of(), new CraftOutputProgress(4, 4));
            assertEquals(result == Result.SUCCEEDED ? 100 : 99, CraftProgressHud.percentage(full));
        }
    }
}
