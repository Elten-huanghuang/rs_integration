package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.tree.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class PlanWorkspaceLayoutTest extends BootstrapTest {

    @Test
    void layoutHasZeroShiftAcrossInspectorToggleAndFitsScaledMinecraftResolutions() {
        int[][] viewports = {{640, 360}, {854, 480}, {1280, 720}};
        for (int[] vp : viewports) {
            int w = vp[0], h = vp[1];
            PlanWorkspaceLayout closed = PlanWorkspaceLayout.create(w, h, false, 270);
            PlanWorkspaceLayout open = PlanWorkspaceLayout.create(w, h, true, 270);
            assertEquals(closed, open, "固定双栏结构切换详情状态不能引起任何布局抖动");

            assertTrue(open.frame().width() > 0 && open.frame().height() > 0);
            assertTrue(open.header().width() > 0 && open.header().height() >= 24);
            assertTrue(open.content().width() >= 160 && open.content().height() > 100);
            assertTrue(open.inspectorBody().width() >= 120 && open.inspectorBody().height() > 80);
            assertTrue(open.footer().width() == open.inspector().width());
            assertTrue(open.confirm().width() >= 40 && open.cancel().width() >= 36);

            // 左侧主视图与右侧固定栏互不重叠且全部留在外框内
            assertTrue(open.content().x() > open.frame().x());
            assertTrue(open.content().right() < open.inspector().x());
            assertTrue(open.inspectorBody().bottom() <= open.footer().y());
            assertTrue(open.confirm().right() < open.cancel().x());
            assertTrue(open.cancel().right() <= open.footer().right());
            assertTrue(open.footer().bottom() <= open.frame().bottom());
            assertEquals(open.inspectorPadX(), open.confirm().x() - open.footer().x(),
                    "底部主按钮左侧必须与右栏内边距共用同一垂直基线");
            assertEquals(open.inspectorPadX(), open.footer().right() - open.cancel().right(),
                    "底部取消按钮右侧必须与右栏内边距共用同一垂直基线");
        }

        assertEquals(6, PlanUiDraw.textCenterY(9, 0, 20));
        assertEquals(5, PlanUiDraw.textCenterY(9, 0, 18));
        assertEquals(4, PlanUiDraw.textCenterY(9, 0, 16));
        assertEquals(13, PlanUiDraw.textCenterY(9, 0, 34));
    }

    @Test
    void treeRendererSupportsIconLodBelowThresholdWithoutExtraTreeWalks() {
        PlanTreeNode root = spy(new PlanTreeNode(
                IngredientKey.of(new ItemStack(Items.DIAMOND)),
                new ItemStack(Items.DIAMOND), 1, 0, null));
        PlanTreeLayout layout = new PlanTreeLayout();
        layout.ensureLayout(root);
        PlanTreeLayout.Box box = layout.boxFor(root);

        Font font = mock(Font.class);
        GuiGraphics graphics = mock(GuiGraphics.class);
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(graphics).drawManaged(any());

        PlanTreeRenderer renderer = new PlanTreeRenderer(font);
        renderer.setZoom(0.50);
        clearInvocations(root, graphics);
        renderer.render(graphics, layout, new SelectedPath(), null,
                box.x() - 20, box.y() - 20, box.x() + box.w() + 20, box.bottom() + 20);

        verify(root, never()).containsCycle();
        verify(root, never()).hasAlternatives();
        verify(graphics, atLeastOnce()).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());
        verify(graphics, atMost(40)).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());
    }
}
