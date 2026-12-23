package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.ui.UiRect;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanningProgressTracker;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

class PlanningTasksLayoutTest extends BootstrapTest {
    @ParameterizedTest
    @CsvSource({"510,316", "569,350", "570,316", "640,360", "742,413", "900,504", "1240,702"})
    void gridAndActionsShareCoordinatesAfterScroll(int w, int h) {
        UiRect panel = new UiRect(17, 24, w, h);
        var l = PlanningTasksLayout.of(panel);
        assertTrue(l.chip(0).x() >= panel.x());
        assertTrue(l.chip(3).right() < l.search().x());
        assertTrue(l.search().right() <= l.list().right());
        assertTrue(l.list().right() < l.side().x());
        assertEquals(panel.right(), l.side().right());
        var scroll = new UiScroll();
        scroll.setExtent(l.contentHeight(24), l.list().h());
        scroll.ensureVisible(23 * l.stride(), l.rowHeight(), l.list().h());
        var card = l.card(23, scroll.offset(), true);
        assertEquals(l.list().bottom(), card.bottom());
        var open = PlanningTasksLayout.open(card);
        var cancel = PlanningTasksLayout.cancel(card);
        var c = PlanningTasksLayout.Columns.of(card);
        assertTrue(c.name() + 64 <= c.status());
        assertTrue(c.status() + 64 <= c.steps());
        assertTrue(c.steps() + 32 <= c.scope());
        assertTrue(c.scope() + 44 <= open.x());
        assertTrue(open.right() < cancel.x());
        assertTrue(cancel.right() <= card.right());
        assertEquals(23, l.rowAt(open.x(), open.y(), scroll.offset(), true, 24));
        assertEquals(23, l.rowAt(cancel.right() - 0.1, cancel.bottom() - 0.1, scroll.offset(), true, 24));
        assertEquals(-1, l.rowAt(l.list().right() - 1, cancel.y(), scroll.offset(), true, 24));
        assertEquals(-1, l.rowAt(open.x(), card.y() - 0.1, scroll.offset(), true, 24));
        assertEquals(-1, l.rowAt(open.x(), l.list().bottom(), scroll.offset(), true, 24));
    }

    @Test
    void selectingTaskBodyDoesNotActivateItsSeparateOpenButton() {
        UiRect card = new UiRect(100, 80, 500, 44);
        UiRect open = PlanningTasksLayout.openButton(card, true);
        UiRect cancel = PlanningTasksLayout.cancelButton(card);
        assertTrue(open.contains(open.x() + 2, open.y() + 2));
        assertTrue(cancel.contains(cancel.x() + 2, cancel.y() + 2));
        assertFalse(open.contains(card.x() + 140, card.y() + 20));
        assertFalse(cancel.contains(card.x() + 140, card.y() + 20));
    }

    @Test
    void rightInspectorHasASeparateExplicitOpenAction() {
        UiRect panel = new UiRect(30, 40, 900, 500);
        var layout = PlanningTasksLayout.of(panel);
        UiRect detail = layout.side().inset(layout.pad(), 30, layout.pad(), 44);
        UiRect item = new UiRect(detail.x() + 2, detail.y() + 28, detail.w() - 9, 21);
        UiRect primary = layout.side().inset(layout.pad(), layout.side().h() - 70, layout.pad(), 36);
        assertTrue(layout.side().contains(item.x() + 1, item.y() + 1));
        assertFalse(primary.contains(item.x() + 1, item.y() + 1));
        assertFalse(PlanningTasksLayout.openButton(layout.card(0, 0, false), true).contains(item.x() + 1, item.y() + 1));
        assertFalse(PlanningTasksLayout.cancelButton(layout.card(0, 0, false)).contains(item.x() + 1, item.y() + 1));
    }

    @Test
    void selectedPlanShowsActualOutputNotOnlyRepeatCount() {
        var row = new PlanningTasksScreen.Row(21, "Iron", "test:iron", PlanningTasksScreen.Status.READY,
                true, true, new ItemStack(Items.IRON_INGOT, 4), Integer.MAX_VALUE, 1, 0, "", "", "", 0);
        assertEquals(4L * Integer.MAX_VALUE, PlanningTasksView.outputCount(row));
    }

    @Test
    void shortageMemoryMatchesOnlyTheOriginalRequestAndResetsOnSelectionChange() {
        var plan = new PlanResponse(false, "Iron", new ItemStack(Items.IRON_INGOT), List.of(), Map.of(),
                List.of("minecraft:iron_nugget"), "test:iron");
        var replacement = new PlanResponse(false, "Iron", new ItemStack(Items.IRON_INGOT), List.of(), Map.of(),
                List.of("minecraft:iron_nugget"), "test:iron");
        var memory = new PlanningTasksScreen.ShortageMemory();
        memory.save(plan, 17, PlanningTasksScreen.Filter.ATTENTION, 200, 1, 42);
        assertTrue(memory.matches(plan, 17));
        assertFalse(memory.matches(plan, 18));
        assertFalse(memory.matches(replacement, 17));
        assertFalse(memory.matches(null, 17));
        assertEquals(PlanningTasksScreen.Filter.ATTENTION, memory.filter);
        assertEquals(200, memory.listOffset);
        var view = new PlanningTasksView(null, PlanningTasksLayout.of(new UiRect(0, 0, 640, 360)));
        view.restore(memory.id, memory.tab, memory.detailOffset);
        assertEquals(17, view.selectedId());
        assertEquals(1, view.section());
        assertEquals(42, view.detailOffset());
        view.select(18);
        assertEquals(0, view.section());
        assertEquals(0, view.detailOffset());
    }

    @Test
    void pendingIconIsReadOnlyAndPreservesNbt() {
        try {
            var out = new ItemStack(Items.DIAMOND);
            out.getOrCreateTag().putInt("variant", 3);
            PlanBackgroundClient.startPreview(128, ResourceLocation.tryParse("test:gem"), null, out);
            var snapshot = PlanBackgroundClient.pendingDisplay(128);
            assertNotNull(snapshot);
            assertTrue(ItemStack.isSameItemSameTags(out, snapshot.output()));
            snapshot.output().getOrCreateTag().putInt("variant", 4);
            assertTrue(ItemStack.isSameItemSameTags(out, PlanBackgroundClient.pendingDisplay(128).output()));
        } finally {
            PlanBackgroundClient.clear();
            PlanningProgressTracker.clear();
        }
    }
}
