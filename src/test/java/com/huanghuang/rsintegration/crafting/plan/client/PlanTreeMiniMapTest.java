package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.config.PlanUiConfig.Color;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PlanTreeMiniMapTest extends BootstrapTest {
    private static final Rect SMALL = new Rect(13, 41, 160, 100);
    private final PlanTreeMiniMap map = new PlanTreeMiniMap();
    private int calls;
    private double centerX, centerY;

    private void move(double x, double y) {
        calls++;
        centerX = x;
        centerY = y;
    }

    @Test
    void hidingReleasesHitAreaAndNeverCutsOffAnActiveDrag() {
        assertNull(map.project(SMALL, 320, 200, SMALL.x(), SMALL.y(), .5));
        var p = map.project(SMALL, 320, 200, SMALL.x() - 3, SMALL.y(), .5);
        assertNotNull(p);
        double x = p.canvas().x() + 5, y = p.canvas().y() + 5;
        assertTrue(map.click(x, y, 0, this::move));
        assertNotNull(map.project(SMALL, 320, 200, SMALL.x(), SMALL.y(), .5));
        map.release();
        assertNull(map.project(SMALL, 320, 200, SMALL.x(), SMALL.y(), .5));
        assertFalse(map.contains(x, y));
        assertFalse(map.drag(x, y, this::move));
    }

    @Test
    void compactAndLargeMapsFoldWithoutMovingCameraOrBlockingNodesBeneath() {
        for (Rect viewport : new Rect[]{SMALL, new Rect(84, 75, 840, 460)}) {
            var p = map.project(viewport, 1350, 610, 0, 0, 1);
            assertNotNull(p);
            double x = p.canvas().x() + 3, y = p.canvas().y() + 3;
            int tx = p.toggle().x() + 6, ty = p.toggle().y() + 6;
            assertTrue(map.contains(x, y));
            assertTrue(map.click(tx, ty, 0, this::move));
            map.release();
            assertFalse(map.contains(x, y));
            assertFalse(map.click(x, y, 0, this::move));
            assertFalse(map.keyPressed(GLFW.GLFW_KEY_LEFT, x, y, this::move));
            assertTrue(map.contains(tx, ty));
            assertTrue(map.click(tx, ty, 0, this::move));
            assertTrue(map.contains(x, y));
            assertEquals(0, calls);
        }
    }

    @Test
    void draggingCameraWindowPreservesGrabOffsetAndClampsOutsideThePanel() {
        var p = map.project(SMALL, 320, 200, SMALL.x() - 80, SMALL.y() - 50, 1);
        double x = p.window().x() + 2, y = p.window().y() + 2;
        assertTrue(map.click(x, y, 0, this::move));
        assertTrue(map.drag(x + .5, y + .5, this::move));
        assertEquals(0, calls);
        assertTrue(map.drag(x + 3, y, this::move));
        assertEquals(160 + 3 / p.scale(), centerX, 1e-6);
        assertEquals(100, centerY, 1e-6);
        assertTrue(map.drag(x + 800, y - 750, this::move));
        assertEquals(320, centerX);
        assertEquals(0, centerY);
        map.release();
        assertEquals(2, calls);
        assertFalse(map.drag(x, y, this::move));
        map.click(x, y, 0, this::move);
        map.release();
        assertEquals(p.treeX(x), centerX, 1e-6);
        assertEquals(p.treeY(y), centerY, 1e-6);
        map.click(x, y, 0, this::move);
        map.cancel();
        map.release();
        assertEquals(3, calls);
    }

    @Test
    void navigationUsesLogicalCoordinatesAndLeavesInputOutsideTheMapAlone() {
        var p = map.project(SMALL, 460, 360, SMALL.x() - 80, SMALL.y() - 50, .8);
        double x = p.originX() + 420 * p.scale(), y = p.originY() + 313 * p.scale();
        assertTrue(map.click(x, y, 0, this::move));
        map.release();
        assertEquals(420, centerX, 1e-6);
        assertEquals(313, centerY, 1e-6);
        assertTrue(map.keyPressed(GLFW.GLFW_KEY_RIGHT, x, y, this::move));
        assertEquals(240, centerX, 1e-6);
        assertEquals(125, centerY, 1e-6);
        assertFalse(map.keyPressed(GLFW.GLFW_KEY_RIGHT, SMALL.x(), SMALL.y(), this::move));
        assertFalse(map.keyPressed(GLFW.GLFW_KEY_ENTER, x, y, this::move));
        assertEquals(2, calls);
    }

    @Test
    void fullyOffscreenAndVeryLongTreesKeepADraggableMarkerInsideTheCanvas() {
        for (int width : new int[]{32, 1800, 450000}) {
            for (int height : new int[]{40, 1250, 250000}) {
                for (int pan : new int[]{-900000, 900000}) {
                    var p = map.project(SMALL, width, height, pan, -pan, 1.8);
                    Rect window = p.window();
                    assertTrue(window.width() >= 4 && window.height() >= 4);
                    assertTrue(p.canvas().contains(window.x(), window.y()));
                    assertTrue(p.canvas().contains(window.right() - 1, window.bottom() - 1));
                }
            }
        }
        var p = map.project(SMALL, 450, 300, 900000, 900000, 1);
        int x = p.window().x() + 1, y = p.window().y() + 1;
        map.click(x, y, 0, this::move);
        assertTrue(map.drag(x + 4, y + 3, this::move));
        assertEquals(4 / p.scale(), centerX, 1e-6);
        assertEquals(3 / p.scale(), centerY, 1e-6);
        map.release();
    }

    @Test
    void panningReusesProjectionButChangedInventoryUnderAFoldUpdatesItsColor() {
        ItemStack item = new ItemStack(Items.IRON_INGOT);
        var root = new PlanTreeNode(IngredientKey.of(item), item, 1, 0, null);
        var child = new PlanTreeNode(IngredientKey.of(item), item, 1, 1, null);
        root.children.add(child);
        root.expanded = false;
        PlanTreeLayout layout = spy(new PlanTreeLayout());
        layout.ensureLayout(root);
        Font font = mock(Font.class);
        GuiGraphics g = mock(GuiGraphics.class);
        when(g.pose()).thenReturn(new PoseStack());
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(g).drawManaged(any());
        map.render(g, font, layout, SMALL, -55, 0, 1, null);
        clearInvocations(layout, g);
        map.render(g, font, layout, SMALL, -60, 0, 1, null);
        verify(layout, never()).boxes();
        verify(g, never()).fill(anyInt(), anyInt(), anyInt(), anyInt(), eq(Color.ERROR.value()));
        child.missingCount = 1;
        map.invalidateStatus();
        map.render(g, font, layout, SMALL, -60, 0, 1, null);
        verify(g, atLeastOnce()).fill(anyInt(), anyInt(), anyInt(), anyInt(), eq(Color.ERROR.value()));
    }
}
