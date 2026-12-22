package com.huanghuang.rsintegration.crafting.tree;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer.Shortcut;
import com.huanghuang.rsintegration.crafting.ui.PlanControlIcon;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyFloat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanTreeInteractionTest extends BootstrapTest {
    private static PlanTreeNode node(int depth, boolean craft, boolean alternatives) {
        ItemStack stack = new ItemStack(Items.IRON_INGOT);
        PlanStep step = craft ? new PlanStep(new ResourceLocation("test", "part"), stack, 1,
                List.of(), List.of(), null, depth, alternatives) : null;
        return new PlanTreeNode(IngredientKey.of(stack), stack, 1, depth, step);
    }

    @Test
    void shortcutHitsUseTheSameBoxAndLodAsTheCard() {
        PlanTreeNode root = node(0, true, false);
        PlanTreeNode route = node(1, true, true), ref = node(1, true, true), variant = node(1, false, false);
        ref.referenceOnly = true;
        variant.materialLockKey = "test:glass";
        variant.materialOptions = List.of(new ItemStack(Items.GLASS), new ItemStack(Items.RED_STAINED_GLASS));
        root.children.addAll(List.of(route, ref, variant));
        var layout = new PlanTreeLayout();
        layout.ensureLayout(root);
        var renderer = new PlanTreeRenderer(mock(Font.class));
        renderer.setMachineShortcut(true);
        for (double zoom : new double[]{0.65, 1, 2}) {
            renderer.setZoom(zoom);
            for (var box : layout.boxes()) {
                var n = box.node();
                var action = n == root ? Shortcut.MACHINE : n == route ? Shortcut.ROUTE
                        : n == ref ? Shortcut.LOCATE : Shortcut.MATERIAL;
                assertEquals(action, renderer.shortcutAt(layout, n, box.x() + box.w() - 10, box.bottom() - 10));
                assertEquals(Shortcut.NONE, renderer.shortcutAt(layout, n, box.centerX(), box.y() + 7));
                assertEquals(Shortcut.NONE, renderer.shortcutAt(layout, n, box.x() + box.w(), box.bottom() - 10));
            }
        }
        layout.setIconLod(true);
        layout.ensureLayout(root);
        renderer.setZoom(0.64);
        for (var box : layout.boxes()) {
            assertEquals(Shortcut.NONE, renderer.shortcutAt(layout, box.node(), box.x() + box.w() - 10, box.bottom() - 10));
        }
        layout.setIconLod(false);
        renderer.setZoom(1);
        route.cycle = true;
        layout.ensureLayout(root);
        var box = layout.boxFor(route);
        assertEquals(Shortcut.NONE, renderer.shortcutAt(layout, route, box.x() + box.w() - 10, box.bottom() - 10));
    }

    @Test
    void missingNodesExposeFavoriteShortcutAndRootDoesNotInventZeroStock() {
        PlanTreeNode root = node(0, false, false);
        root.available = 0;
        root.amount = 1;
        assertFalse(PlanTreeRenderer.showsAvailableCount(root));
        PlanTreeNode missing = node(1, false, false);
        missing.available = 0;
        missing.missingCount = 1;
        root.children.add(missing);
        var layout = new PlanTreeLayout();
        layout.ensureLayout(root);
        var renderer = new PlanTreeRenderer(mock(Font.class));
        var box = layout.boxFor(missing);
        assertNotNull(box);
        assertEquals(Shortcut.FAVORITE,
                renderer.shortcutAt(layout, missing, box.x() + box.w() - 10, box.bottom() - 10));
        missing.missingCount = 0;
        assertEquals(Shortcut.NONE,
                renderer.shortcutAt(layout, missing, box.x() + box.w() - 10, box.bottom() - 10));
        assertTrue(PlanTreeRenderer.showsAvailableCount(missing));
    }

    @Test
    void productionStatusAndItsTooltipStayDistinctFromMissingInputsAndShortcuts() {
        var target = node(0, true, false);
        var processor = node(1, true, false);
        var raw = node(2, false, false);
        var alternative = node(1, true, true);
        target.children.addAll(List.of(processor, alternative));
        processor.children.add(raw);
        raw.missingCount = 1;
        var layout = new PlanTreeLayout();
        layout.ensureLayout(target);
        var renderer = new PlanTreeRenderer(mock(Font.class));
        renderer.setOnlyMissing(true, Set.of(target, processor, raw));
        var box = layout.boxFor(processor);
        var other = layout.boxFor(alternative);
        assertEquals(PlanControlIcon.BOX, PlanTreeRenderer.statusIcon(target));
        assertEquals(PlanControlIcon.ALERT, PlanTreeRenderer.statusIcon(raw));
        assertEquals(PlanControlIcon.CRAFT, PlanTreeRenderer.statusIcon(processor));
        assertTrue(renderer.overHammer(layout, processor, box.x() + box.w() - 10, box.y() + 27));
        assertFalse(renderer.overHammer(layout, processor, box.centerX(), box.y() + 7));
        assertFalse(renderer.overHammer(layout, alternative, other.x() + other.w() - 10, other.y() + 27));
        raw.missingCount = 0;
        raw.available = 1;
        assertEquals(PlanControlIcon.CHECK, PlanTreeRenderer.statusIcon(raw));
        processor.prerequisiteBlocked = true;
        assertEquals(PlanControlIcon.ALERT, PlanTreeRenderer.statusIcon(processor));
        assertFalse(PlanTreeRenderer.compactBadge(processor, processor.displayStack).startsWith("-"));
        assertFalse(renderer.overHammer(layout, processor, box.x() + box.w() - 10, box.y() + 27));
        processor.prerequisiteBlocked = false;
        layout.setIconLod(true);
        assertFalse(renderer.overHammer(layout, processor, box.x() + box.w() - 10, box.y() + 27));
    }

    @Test
    void legacyChoicesAreVisibleWithoutChangingThePlannersBranchSelection() {
        var stack = new ItemStack(Items.IRON_INGOT);
        var first = ResourceLocation.parse("test:first");
        var step = new PlanStep(first, stack, 1, List.of(), List.of(first, ResourceLocation.parse("test:second")));
        var target = new PlanTreeNode(IngredientKey.of(stack), stack, 1, 0, step);
        var layout = new PlanTreeLayout();
        layout.ensureLayout(target);
        assertTrue(target.hasRecipeChoices());
        assertTrue(layout.hasAlternatives(target));
        assertFalse(target.hasAlternatives());
        target.referenceOnly = true;
        assertFalse(target.hasRecipeChoices());
        target.referenceOnly = false;
        target.children.add(node(1, true, false).markCycle());
        assertFalse(target.hasRecipeChoices());
    }

    @Test
    void packedSubtreesUseTheRoomUnderShallowLeavesAndKeepSiblingBusesApart() {
        PlanTreeNode root = node(0, true, true);
        PlanTreeNode main = node(1, true, false);
        root.children.addAll(List.of(node(1, false, false), main, node(1, false, false), node(1, true, false)));
        PlanTreeNode processor = node(2, true, false), alloy = node(2, true, true);
        main.children.addAll(List.of(node(2, false, false), processor, alloy, node(2, false, false)));
        processor.children.add(node(3, false, false));
        alloy.children.addAll(List.of(node(3, false, false), node(3, false, false)));
        var layout = new PlanTreeLayout();
        for (boolean icon : List.of(false, true)) {
            layout.setIconLod(icon);
            layout.ensureLayout(root);
            int gap = icon ? PlanTreeLayout.ICON_LOD_SIBLING_GAP : PlanTreeLayout.SIBLING_GAP;
            assertTrue(layout.totalWidth() < 5 * (layout.boxFor(main).w() + gap));
            for (var box : layout.boxes()) {
                assertTrue(box.x() >= 0 && box.x() + box.w() <= layout.totalWidth());
                assertSame(box, layout.hitTest(box.centerX(), box.y()));
                for (var sibling : layout.boxes()) {
                    if (box != sibling && box.y() == sibling.y()) {
                        assertTrue(box.x() + box.w() + gap <= sibling.x()
                                || sibling.x() + sibling.w() + gap <= box.x());
                    }
                }
            }
            int end = layout.boxFor(processor.children.get(0)).connectorX();
            assertTrue(end < layout.boxFor(alloy.children.get(0)).connectorX());
        }
    }

    @Test
    void aCraftedChildDoesNotColorIdleLinesOrHighlightTheOtherHalfOfTheBus() {
        try {
            for (int width = 1; width <= 4; width++) {
                CommentedConfig config = CommentedConfig.inMemory();
                config.set("layout.connectorWidth", width);
                PlanUiConfig.SPEC.setConfig(config);
                checkBus(width);
            }
        } finally {
            PlanUiConfig.SPEC.setConfig(null);
        }
    }

    private void checkBus(int width) {
        PlanTreeNode root = node(0, true, false);
        PlanTreeNode left = node(1, true, false), middle = node(1, false, false), right = node(1, false, false);
        root.children.addAll(List.of(left, middle, right));
        var layout = new PlanTreeLayout();
        layout.ensureLayout(root);
        var renderer = new PlanTreeRenderer(mock(Font.class));
        var graphics = mock(GuiGraphics.class);
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(graphics).drawManaged(any());
        var rootBox = layout.boxFor(root);
        int busY = rootBox.bottom() + (PlanTreeLayout.LEVEL_GAP - rootBox.h()) / 2;
        int lineTop = busY - width / 2;
        int start = layout.boxFor(left).connectorX() - width / 2;
        int end = layout.boxFor(right).connectorX() - width / 2 + width;
        int stem = rootBox.connectorX() - width / 2;
        assertEquals(rootBox.connectorX(), layout.boxFor(middle).connectorX());
        record Span(int from, int to, int color) {}
        List<Span> spans = new ArrayList<>();
        doAnswer(call -> {
            int y = call.getArgument(1);
            if (y == lineTop && call.<Integer>getArgument(3) == lineTop + width) {
                spans.add(new Span(call.getArgument(0), call.getArgument(2), call.getArgument(4)));
            }
            return null;
        }).when(graphics).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());
        renderer.render(graphics, layout, new SelectedPath(), null, -1, 0, 1000, 300);
        assertEquals(1, spans.size());
        int idle = spans.get(0).color();
        int active = PlanUiConfig.Color.ACCENT.value();
        assertNotEquals(active, idle);
        assertEquals(new Span(start, end, idle), spans.get(0));
        spans.clear();
        renderer.setActivePathNodes(Set.of(root, left));
        renderer.render(graphics, layout, new SelectedPath(), left, -1, 0, 1000, 300);
        assertEquals(List.of(new Span(start, stem + width, active), new Span(stem + width, end, idle)), spans);
        verify(graphics).fill(stem, rootBox.bottom(), stem + width, lineTop, active);
        verify(graphics).fill(start, lineTop + width, start + width, layout.boxFor(left).y(), active);

        spans.clear();
        renderer.setActivePathNodes(Set.of(root, right));
        renderer.render(graphics, layout, new SelectedPath(), right, -1, 0, 1000, 300);
        assertEquals(List.of(new Span(start, stem, idle), new Span(stem, end, active)), spans);

        spans.clear();
        renderer.render(graphics, layout, new SelectedPath(), right, end - 1, 0, end, 300);
        assertEquals(List.of(new Span(end - 1, end, active)), spans);

        spans.clear();
        renderer.setActivePathNodes(Set.of(root, middle));
        renderer.render(graphics, layout, new SelectedPath(), middle, -1, 0, 1000, 300);
        assertEquals(List.of(new Span(start, stem, idle), new Span(stem, stem + width, active),
                new Span(stem + width, end, idle)), spans);

        spans.clear();
        renderer.setActivePathNodes(Set.of(root, right));
        renderer.setOnlyMissing(false, Set.of(root, left));
        renderer.render(graphics, layout, new SelectedPath(), right, -1, 0, 1000, 300);
        assertEquals(List.of(new Span(start, stem + width, PlanUiConfig.Color.ERROR.value()),
                new Span(stem + width, end, active)), spans);
    }

    @Test
    void smoothWireKeepsBothTintsSeparateAndClipsThroughTheElbowAtAllGuiScales() {
        var root = node(0, true, false);
        var left = node(1, true, false);
        var right = node(1, false, false);
        root.children.addAll(List.of(left, right));
        var layout = new PlanTreeLayout();
        var config = CommentedConfig.inMemory();
        config.set("craftingUi.theme", "MOONLIGHT");
        RSIntegrationConfig.CLIENT_SPEC.setConfig(config);
        try {
            layout.ensureLayout(root);
            var renderer = new PlanTreeRenderer(mock(Font.class));
            renderer.setActivePathNodes(Set.of(root, left));
            renderer.setOnlyMissing(false, Set.of(root, right));

            var g = mock(PlanGraphics.class);
            var buffers = mock(MultiBufferSource.BufferSource.class);
            var vertices = mock(VertexConsumer.class, RETURNS_SELF);
            when(g.pose()).thenReturn(new PoseStack());
            when(g.bufferSource()).thenReturn(buffers);
            when(buffers.getBuffer(any())).thenReturn(vertices);
            doAnswer(c -> { c.<Runnable>getArgument(0).run(); return null; }).when(g).drawManaged(any());
            var xs = new ArrayList<Float>();
            var colors = new ArrayList<Integer>();
            doAnswer(c -> { xs.add(c.getArgument(1)); return vertices; }).when(vertices)
                    .vertex(any(Matrix4f.class), anyFloat(), anyFloat(), anyFloat());
            doAnswer(c -> { colors.add(c.getArgument(0)); return vertices; }).when(vertices).color(anyInt());

            int parentX = layout.boxFor(root).connectorX();
            int childX = layout.boxFor(left).connectorX();
            int top = layout.boxFor(root).bottom() + 8;
            int bottom = layout.boxFor(left).y() - 5;
            PlanUiConfig.withPreviewColors(() -> {
                for (float scale : new float[]{1, 2, 3, 4}) {
                    when(g.pixelScale()).thenReturn(scale);
                    xs.clear();
                    colors.clear();
                    renderer.render(g, layout, new SelectedPath(), left, 0, top, layout.totalWidth(), bottom);
                    assertFalse(xs.isEmpty());
                    assertEquals(xs.size(), colors.size());
                    assertTrue(colors.contains(PlanUiConfig.Color.ACCENT.value()));
                    assertTrue(colors.contains(PlanUiConfig.Color.ERROR.value()));
                    assertTrue(colors.stream().anyMatch(color -> (color >>> 24) == 0));
                    for (int i = 0; i < xs.size(); i++) {
                        if (xs.get(i) < parentX - 2) assertNotEquals(PlanUiConfig.Color.ERROR.value(), colors.get(i));
                        if (xs.get(i) > parentX + 2) assertNotEquals(PlanUiConfig.Color.ACCENT.value(), colors.get(i));
                    }
                    xs.clear();
                    renderer.render(g, layout, new SelectedPath(), left, childX + 2, top, childX + 4, bottom);
                    assertTrue(xs.stream().anyMatch(x -> x > childX + 2 && x < childX + 4));
                }
            });
        } finally {
            RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        }
    }
}
