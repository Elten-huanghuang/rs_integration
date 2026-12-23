package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanMoonArt;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.when;

class PlanInspectorTest extends BootstrapTest {
    private static final Rect NARROW = new Rect(21, 35, 140, 105);

    @Test
    void tabsAndAtLeastTwoRowsStayClickableAboveTheOrderControlsAtEveryGuiScale() {
        for (int[] physical : new int[][] {{320, 240}, {854, 480}, {1280, 720}, {1920, 1080}, {3840, 2160}}) {
            for (int scale = 1; physical[0] / scale >= 320 && physical[1] / scale >= 240; scale++) {
                int width = (physical[0] + scale - 1) / scale, height = (physical[1] + scale - 1) / scale;
                for (boolean maximized : List.of(false, true)) {
                    for (boolean hosted : List.of(false, true)) {
                        var workspace = PlanWorkspaceLayout.arrange(width, height, 260, 22, maximized, hosted);
                        var body = workspace.inspectorBody();
                        var layout = PlanInspectorLayout.of(body.x(), body.y(), body.width(), body.height(), workspace.compact());
                        for (Rect area : List.of(layout.target(), layout.tabs(), layout.columns(), layout.rows())) {
                            assertEquals(workspace.quantity().x(), area.x());
                            assertEquals(workspace.quantity().right(), area.right());
                        }
                        assertEquals(layout.tabFace(0).width(), layout.tabFace(1).width());
                        assertEquals(layout.tabFace(1).width(), layout.tabFace(2).width());
                        assertTrue(body.contains(layout.target().x(), layout.target().y()));
                        assertTrue(layout.target().bottom() <= layout.tabs().y());
                        for (int i = 0; i < 3; i++) {
                            Rect tab = layout.tab(i);
                            assertTrue(tab.width() >= 40 && tab.height() >= 16);
                            assertTrue(body.contains(tab.right() - 1, tab.bottom() - 1));
                            if (i > 0) assertEquals(layout.tab(i - 1).right(), tab.x());
                        }
                        assertTrue(layout.tabs().bottom() <= layout.rows().y());
                        assertTrue(layout.rows().height() >= layout.rowHeight() * 2);
                        assertTrue(layout.rows().bottom() < workspace.footer().y());
                    }
                }
            }
        }
    }

    @Test
    void summaryUsesTheSharedBillAndClipsHitsToTheCurrentTab() {
        var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
        var layout = PlanInspectorLayout.of(NARROW.x(), NARROW.y(), NARROW.width(), NARROW.height());
        var row = layout.rows();
        ui.panel.render(ui.graphics, row.x() + 8, row.y() + 4);
        assertTrue(ui.panel.hoveredStack().is(Items.GLASS));
        ui.panel.mouseClicked(row.x(), row.y() + 4, 2);
        assertEquals(5, ui.marked.get());
        ui.panel.mouseClicked(row.x(), row.y() + 4, 0);
        assertSame(ui.material, ui.panel.selectedNode());
        ui.panel.toggleConditions();
        assertTrue(ui.panel.showingConditions());
        assertTrue(ui.panel.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        assertSame(ui.material, ui.panel.selectedNode());
        ui.panel.showSummary();
        ui.render();
        ui.panel.mouseClicked(layout.tab(1).x(), layout.tab(1).y(), 0);
        ui.render();
        ui.panel.mouseClicked(row.x(), row.y() + 4, 0);
        assertSame(ui.root, ui.panel.selectedNode());
        ui.panel.showSummary();
        ui.render();
        ui.panel.mouseClicked(layout.tab(2).x(), layout.tab(2).y(), 0);
        ui.render();
        ui.panel.mouseClicked(row.x(), row.y() + 4, 0);
        assertNull(ui.panel.selectedNode());
        ui.panel.toggleConditions();
        ui.render();
        ui.panel.mouseClicked(NARROW.x() + 12, NARROW.y() + 30, 0);
        assertFalse(ui.panel.showingConditions());
        ui.render();
        ui.panel.mouseClicked(row.x(), row.y() + 4, 0);
        assertSame(ui.material, ui.panel.selectedNode());
    }

    @Test
    void shortageHasVisibleFavoriteActionInInspectorSummary() {
        var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
        var layout = PlanInspectorLayout.of(NARROW.x(), NARROW.y(), NARROW.width(), NARROW.height());
        Rect row = layout.rows();
        ui.render();
        ui.panel.mouseClicked(row.right() - 10, row.y() + 9, 0);
        assertEquals(5, ui.marked.get());
        assertNull(ui.panel.selectedNode());
    }

    @Test
    void diagnosticOnlyShortagesOpenAlertsAndEscapeReturnsControlToScreen() {
        var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
        var plan = new PlanResponse(false, "beacon", ui.root.displayStack, List.of(ui.root.step), Map.of(),
                List.of("missing altar fuel"), "test:beacon");
        var model = new PlanMaterialTableModel(n -> "bench");
        model.update(plan, ui.root);
        ui.panel.setMaterialModel(model);
        ui.panel.update(plan, plan, ui.root, List.of());
        assertEquals(1, ui.panel.shortageCount());
        assertEquals(1, ui.panel.errorConditionCount());
        ui.render();
        Rect row = PlanInspectorLayout.of(NARROW.x(), NARROW.y(), NARROW.width(), NARROW.height()).rows();
        ui.panel.mouseClicked(row.x() + 3, row.y() + 6, 0);
        assertTrue(ui.panel.showingConditions());
        ui.render();
        ui.panel.mouseClicked(NARROW.x() + 12, NARROW.y() + 30, 0);
        assertTrue(ui.panel.showingConditions());
        assertTrue(ui.panel.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        assertFalse(ui.panel.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
    }

    @Test
    void bookmarkKeepsItsOwnTargetToTheRightOfUsesAtAllInspectorWidths() {
        for (int width : List.of(140, 200, 270)) {
            var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
            var bounds = new Rect(9, 11, width, 105);
            ui.panel.layout(bounds);
            ui.panel.open(ui.material);
            ui.render();
            ui.panel.mouseClicked(bounds.right() - 21, bounds.y() + 74, 0);
            assertEquals(5, ui.marked.get());
        }
    }

    @Test
    void totalsOpenTheExactInputAndStepMenuReturnsToProcessingOrder() {
        var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
        var body = new Rect(14, 24, 200, 220);
        ui.panel.layout(body);
        ui.panel.open(ui.root);
        ui.render();
        ui.panel.mouseClicked(body.right() - 18, body.y() + 100, 0);
        ui.panel.render(ui.graphics, body.x() + 14, body.y() + 134);
        assertTrue(ui.panel.hoveredStack().is(Items.GLASS));
        ui.panel.mouseClicked(body.x() + 14, body.y() + 134, 0);
        assertSame(ui.material, ui.panel.selectedNode());
        ui.render();
        ui.panel.mouseClicked(body.x() + 78, body.y() + 12, 0);
        assertNull(ui.panel.selectedNode());
        ui.render();
        var row = PlanInspectorLayout.of(body.x(), body.y(), body.width(), body.height()).rows();
        ui.panel.mouseClicked(row.x() + 4, row.y() + 2, 0);
        assertSame(ui.root, ui.panel.selectedNode());
    }

    @Test
    void draftGapIsNotBookmarkableAndFilteredVariantsAcceptKeyboardSelection() {
        var ui = new Fixture(PlanOutcome.BUDGET_EXHAUSTED);
        ui.panel.setOnlyMissing(true);
        ui.render();
        var row = PlanInspectorLayout.of(NARROW.x(), NARROW.y(), NARROW.width(), NARROW.height()).rows();
        ui.panel.mouseClicked(row.x() + 4, row.y() + 2, 1);
        assertEquals(0, ui.marked.get());
        ui.material.materialLockKey = "glass";
        ui.material.materialOptions = List.of(new ItemStack(Items.GLASS), new ItemStack(Items.RED_STAINED_GLASS));
        ui.panel.openMaterialsFor(ui.material);
        ui.panel.searchBox().setValue("minecraft:red_stained_glass");
        assertTrue(ui.panel.editingSearch());
        ui.panel.releaseFocus();
        assertTrue(ui.panel.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
        assertNull(ui.chosen.get());
        ui.panel.toggleConditions();
        assertTrue(ui.panel.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        assertTrue(ui.panel.editingSearch());
        assertTrue(ui.panel.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
        assertTrue(ui.chosen.get().is(Items.RED_STAINED_GLASS));
    }

    @Test
    void mergedProducerIdsResolveToTheActualBatchEvenWhenTheItemAlsoExistsAsStock() {
        var ui = new Fixture(PlanOutcome.READY);
        var producer = new PlanTreeNode(ui.material.key, ui.material.displayStack, 4, 1, ui.root.step, 11);
        producer.producerNodeIds.add(17);
        var ref = new PlanTreeNode(ui.material.key, ui.material.displayStack, 12, 1, ui.root.step, 17);
        ref.referenceOnly = true;
        ui.root.children.addAll(List.of(producer, ref));
        ui.panel.update(ui.plan, ui.plan, ui.root, List.of());
        ui.panel.locateBatch(ref);
        assertSame(producer, ui.located.get());
    }

    @Test
    void customBannerReachesSummaryAndStepWithoutStealingLocateButton() {
        var ui = new Fixture(PlanOutcome.READY);
        var edits = new AtomicLong();
        ui.panel.setBannerEditor(edits::incrementAndGet);
        try (var art = org.mockito.Mockito.mockStatic(PlanMoonArt.class)) {
            art.when(PlanMoonArt::hasCustomBanner).thenReturn(true);
            ui.render();
            ui.panel.open(ui.root);
            ui.render();
            art.verify(() -> PlanMoonArt.banner(org.mockito.ArgumentMatchers.same(ui.graphics),
                    anyInt(), anyInt(), anyInt(), anyInt()), org.mockito.Mockito.times(2));
            ui.panel.mouseClicked(NARROW.right() - 17, NARROW.y() + 50, 0);
            assertEquals(1, edits.get());
            assertSame(ui.root, ui.panel.selectedNode());
            ui.panel.mouseClicked(NARROW.x() + 15, NARROW.y() + 73, 0);
            assertSame(ui.root, ui.located.get());
            assertEquals(1, edits.get());
        }
    }

    @Test
    void detailScrollbarCanBeDraggedInEveryThemeAndReleasedOutside() {
        for (CraftingUiTheme theme : CraftingUiTheme.values()) {
            try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
                themes.when(CraftingUiTheme::current).thenReturn(theme);
                var ui = new Fixture(PlanOutcome.MISSING_INPUTS);
                ui.panel.open(ui.root);
                ui.render();
                assertTrue(ui.panel.mouseClicked(NARROW.right() - 4, NARROW.y() + 38, 0));
                assertTrue(ui.panel.dragScrollbar(1000, 0), theme.name());
                ui.render();
                assertTrue(ui.panel.dragScrollbar(-1000, 0), theme.name());
                ui.panel.releaseScrollbar();
                assertFalse(ui.panel.dragScrollbar(1000, 0), theme.name());
            }
        }
    }

    private static final class Fixture {
        final AtomicLong marked = new AtomicLong();
        final AtomicReference<ItemStack> chosen = new AtomicReference<>();
        final AtomicReference<PlanTreeNode> located = new AtomicReference<>();
        final PlanTreeNode root, material;
        final PlanResponse plan;
        final PlanDetailsPanel panel;
        final GuiGraphics graphics = mock(GuiGraphics.class);

        Fixture(PlanOutcome outcome) {
            var target = new ItemStack(Items.BEACON);
            var input = new ItemStack(Items.GLASS);
            var step = new PlanStep(new ResourceLocation("test", "beacon"), target, 1, List.of(input), List.of(), null);
            root = new PlanTreeNode(IngredientKey.of(target), target, 1, 0, step);
            material = new PlanTreeNode(IngredientKey.of(input), input, 6, 1, null);
            material.missingCount = 5;
            root.children.add(material);
            plan = new PlanResponse(outcome.ready(), "beacon", target, List.of(step),
                    Map.of(material.key, new PlanResponse.Availability(6, 1)), List.of(), "test:beacon",
                    List.of(), 1, outcome, List.of());
            Font font = mock(Font.class);
            when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> call.getArgument(0));
            when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> call.getArgument(0));
            when(graphics.pose()).thenReturn(new PoseStack());
            var recipes = mock(RecipeCandidatePanel.class);
            when(recipes.searchBox()).thenReturn(new PlanFlatEditBox(font, 0, 0, 100, 14, Component.empty()));
            var model = new PlanMaterialTableModel(n -> "bench");
            model.update(plan, root);
            panel = new PlanDetailsPanel(font, recipes, null, n -> n, (n, s) -> chosen.set(s), located::set,
                    (stack, amount) -> marked.set(amount), () -> {}, () -> false, () -> {}, id -> {},
                    mock(PlanDetailsPanel.MachineControl.class));
            panel.setMaterialModel(model);
            panel.update(plan, plan, root, List.of());
            panel.layout(NARROW);
        }

        void render() { panel.render(graphics, -1, -1); }
    }
}
