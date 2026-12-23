package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PlanTreeSearchPanelTest extends BootstrapTest {
    private static final Rect NARROW = new Rect(8, 68, 155, 100);
    private static final Rect ANCHOR = new Rect(101, 45, 62, 20);

    @Test
    void resultsAreConfinedToTheCanvasAndEveryVisibleRowHasItsOwnHitArea() {
        for (int width : List.of(140, 155, 200, 276, 450, 900)) {
            for (int height : List.of(36, 58, 90, 100, 158, 260, 500)) {
                Rect canvas = new Rect(9, 63, width, height);
                Rect field = new Rect(canvas.right() - 72, 41, 72, 18);
                for (int count : List.of(0, 1, 3, 30)) {
                    var layout = PlanTreeSearchPanel.layout(field, canvas, count);
                    Rect panel = layout.bounds();
                    assertTrue(canvas.contains(panel.x(), panel.y()));
                    assertTrue(canvas.contains(panel.right() - 1, panel.bottom() - 1));
                    assertTrue(layout.rows() >= 1 && layout.rows() <= Math.max(1, count));
                    for (int i = 0; i < layout.rows(); i++) {
                        Rect row = layout.row(i);
                        assertTrue(row.height() >= 22);
                        assertTrue(panel.contains(row.right() - 1, row.bottom() - 1));
                        assertEquals(i, layout.rowAt(row.x() + 1, row.y() + 1));
                        assertEquals(-1, layout.rowAt(row.x(), row.bottom()));
                    }
                    assertEquals(-1, layout.rowAt(panel.x(), panel.y()));
                    assertEquals(-1, layout.rowAt(panel.right(), panel.bottom()));
                }
            }
        }
    }

    @Test
    void collapsedOccurrencesAreDistinctAndLockedNbtInputsAndStationInitialsRemainSearchable() {
        var chosen = new AtomicReference<PlanTreeNode>();
        var lookups = new AtomicInteger();
        var panel = new PlanTreeSearchPanel(mock(Font.class), chosen::set, step -> {
            lookups.incrementAndGet();
            return "熔炉";
        });
        PlanTreeNode root = node(Items.CHEST, "箱子");
        PlanTreeNode first = node(Items.IRON_INGOT, "铁锭");
        PlanTreeNode second = node(Items.IRON_INGOT, "铁锭");
        PlanTreeNode locked = node(Items.GLASS, "玻璃");
        locked.lockedMaterial = new ItemStack(Items.BLUE_STAINED_GLASS).setHoverName(Component.literal("蓝玻璃"));
        second.step = new PlanStep(new ResourceLocation("test", "iron_smelt"), second.displayStack,
                1, List.of(), List.of(), null);
        second.referenceOnly = true;
        root.expanded = false;
        root.children.addAll(List.of(first, second, locked));
        panel.update(root);
        assertEquals(0, lookups.get());
        panel.search("td minecraft:iron");
        assertTrue(panel.keyPressed(GLFW.GLFW_KEY_DOWN));
        assertTrue(panel.keyPressed(GLFW.GLFW_KEY_ENTER));
        assertSame(second, chosen.get());
        chosen.set(null);
        panel.search("RL test:iron");
        panel.keyPressed(GLFW.GLFW_KEY_KP_ENTER);
        assertSame(second, chosen.get());
        panel.search("蓝 blue_stained");
        panel.keyPressed(GLFW.GLFW_KEY_ENTER);
        assertSame(locked, chosen.get());
        assertEquals(1, lookups.get());
        assertFalse(panel.isOpen());
        assertFalse(root.expanded);
    }

    @Test
    void scrollbarDragReachesLastMatchWithoutChoosingAndReleaseStopsIt() {
        var graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        var chosen = new AtomicReference<PlanTreeNode>();
        var panel = new PlanTreeSearchPanel(mock(Font.class), chosen::set);
        var root = node(Items.CHEST, "root");
        for (int i = 0; i < 40; i++) root.children.add(node(Items.IRON_INGOT, "iron " + i));
        panel.update(root);
        panel.search("iron");
        var layout = PlanTreeSearchPanel.layout(ANCHOR, NARROW, 40);
        int x = layout.bounds().right() - 3, y = layout.bounds().y() + layout.header() + 2;
        panel.render(graphics, ANCHOR, NARROW, x, y);
        assertTrue(panel.click(x, y, 0));
        assertNull(chosen.get());
        assertFalse(panel.dragScrollbar(1000, 1));
        assertTrue(panel.dragScrollbar(1000, 0));
        panel.render(graphics, ANCHOR, NARROW, x + 40, 1000);
        panel.releaseScrollbar();
        assertFalse(panel.dragScrollbar(y, 0));
        assertTrue(panel.click(layout.row(0).x() + 2, layout.row(0).y() + 2, 0));
        assertSame(root.children.get(40 - layout.rows()), chosen.get());
        panel.show();
        panel.render(graphics, ANCHOR, NARROW, x, y);
        panel.click(x, y, 0);
        panel.search("iron 39");
        assertFalse(panel.dragScrollbar(1000, 0));
    }

    @Test
    void keyboardScrollAndMouseShareOneSelectionAndRefreshingDropsStaleRows() {
        var graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        var chosen = new AtomicReference<PlanTreeNode>();
        var panel = new PlanTreeSearchPanel(mock(Font.class), chosen::set);
        var root = node(Items.CHEST, "root");
        for (int i = 0; i < 12; i++) root.children.add(node(Items.IRON_INGOT, "iron " + i));
        panel.update(root);
        panel.search("iron");
        var layout = PlanTreeSearchPanel.layout(ANCHOR, NARROW, 12);
        int x = layout.row(0).x() + 2, y = layout.row(0).y() + 2;
        panel.render(graphics, ANCHOR, NARROW, x, y);
        panel.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN);
        panel.render(graphics, ANCHOR, NARROW, x, y);
        panel.keyPressed(GLFW.GLFW_KEY_ENTER);
        assertSame(root.children.get(layout.rows()), chosen.get());
        panel.search("iron ");
        panel.render(graphics, ANCHOR, NARROW, x, y);
        assertTrue(panel.scroll(x, y, -1));
        assertTrue(panel.click(x, y, 0));
        assertSame(root.children.get(2), chosen.get());
        panel.show();
        panel.render(graphics, ANCHOR, NARROW, x, y);
        panel.update(node(Items.CHEST, "new"));
        assertFalse(panel.click(x, y, 0));
        assertFalse(panel.isOpen());
        chosen.set(null);
        panel.search("iron");
        panel.render(graphics, ANCHOR, NARROW, x, y);
        panel.keyPressed(GLFW.GLFW_KEY_ENTER);
        assertNull(chosen.get());
    }

    private static PlanTreeNode node(Item item, String name) {
        ItemStack stack = new ItemStack(item).setHoverName(Component.literal(name));
        return new PlanTreeNode(IngredientKey.of(stack), stack, 1, 0, null);
    }
}
