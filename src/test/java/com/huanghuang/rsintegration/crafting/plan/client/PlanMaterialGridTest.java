package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.Decoration;
import com.huanghuang.rsintegration.api.RSIPlanExtensions.MaterialNote;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Kind;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanMachineLabels;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.registry.ModType;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

class PlanMaterialGridTest extends BootstrapTest {

    @Test
    void nativePatternReturnsOnlyMissingIngredientsToTheMaterialFilter() {
        var output = new ItemStack(Items.OAK_STAIRS, 4);
        var target = PatternTarget.of(output);
        var base = PatternPendingPreview.root(ResourceLocation.parse("minecraft:oak_stairs"), output, 1,
                null, null, null, null, null, new PatternBoundary(target, false));
        var logs = new NativePatternPreview.Row(false, ResourceLocation.parse("minecraft:oak_log"), "", 0, true, 2);
        var stairs = new NativePatternPreview.Row(false, ResourceLocation.parse("minecraft:oak_stairs"), "", 0, false, 4);
        var preview = new NativePatternPreview(NativePatternPreview.Status.MISSING, List.of(logs, stairs),
                0, Map.of(), false, 0);
        var batch = new PatternPreviewBatch(List.of(new PatternPreviewBatch.Entry(target, 4, preview)),
                PatternBatchStock.unknown(), false);
        var response = PatternPendingPreview.withNativeResults(base, batch);
        var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 1)).plan();
        assertFalse(decoded.canConfirmExecution());
        assertFalse(decoded.supportsLiveInventory());
        assertNull(decoded.graph());
        var table = new PlanMaterialTable(mock(Font.class), k -> fail(), (s, n) -> fail(), () -> fail());
        table.update(decoded);
        table.setOnlyMissing(true);
        assertTrue(table.isOnlyMissing());
        assertEquals(1, table.filteredMissing().size());
        var gap = table.filteredMissing().get(0);
        assertTrue(gap.stack().is(Items.OAK_LOG));
        assertEquals(2, gap.missing());
        assertTrue(table.filteredStock().isEmpty());
        table.update(base);
        assertFalse(table.isOnlyMissing());
        assertTrue(table.filteredMissing().isEmpty());
    }

    @Test
    void sharedCompactQuantityKeepsFluidUnitsAndLongBoundariesAcrossLocales() {
        var item = new ItemStack(Items.IRON_INGOT);
        var fluid = new ItemStack(InkFluidTestFixtures.tokenItem());
        long[] amounts = {0, 999, 1000, 1234, 9999, 10000, -1234, Long.MAX_VALUE, Long.MIN_VALUE};
        String[] labels = {"0", "999", "1K", "1.2K", "9.9K", "10K", "-1.2K", "9.2E", "-9.2E"};
        Locale original = Locale.getDefault();
        try {
            for (Locale locale : List.of(Locale.CHINA, Locale.US, Locale.GERMANY)) {
                Locale.setDefault(locale);
                for (int i = 0; i < amounts.length; i++) {
                    assertEquals(labels[i], PlanMachineLabels.formatQuantity(item, amounts[i]));
                    assertEquals(labels[i] + " mB", PlanMachineLabels.formatQuantity(fluid, amounts[i]));
                }
            }
        } finally { Locale.setDefault(original); }
    }

    @Test
    void sharedWorkstationLabelKeepsBoundPreviewAndRecursiveFallbackPriority() {
        var id = ResourceLocation.parse("test:workstation");
        var item = new ItemStack(Items.IRON_INGOT);
        var preview = mock(RecipePreviewRenderer.class);
        var modded = new PlanStep(id, item, 1, List.of(), List.of(), ModType.GENERIC);
        var vanilla = new PlanStep(id, item, 1, List.of());
        when(preview.workstationName(id)).thenReturn(Optional.of(Component.literal("预览工作站")));
        try (var names = mockStatic(PlanMachineLabels.class)) {
            names.when(() -> PlanMachineLabels.findBoundMachineLabel(ModType.GENERIC.id(), id))
                    .thenReturn("已绑定机器");
            names.when(() -> PlanMachineLabels.formatMachineLabel(modded)).thenReturn("机器类型");
            assertEquals("已绑定机器", RecipePreviewRenderer.workstationLabel(modded, preview));
            verifyNoInteractions(preview);

            names.when(() -> PlanMachineLabels.findBoundMachineLabel(ModType.GENERIC.id(), id)).thenReturn(" ");
            assertEquals("预览工作站", RecipePreviewRenderer.workstationLabel(modded, preview));
            assertEquals("预览工作站", RecipePreviewRenderer.workstationLabel(vanilla, preview));
            when(preview.workstationName(id)).thenReturn(Optional.of(Component.literal(" ")));
            assertEquals("机器类型", RecipePreviewRenderer.workstationLabel(modded, preview));
            assertEquals("机器类型", RecipePreviewRenderer.workstationLabel(modded, null));
            assertEquals(Component.translatable("rsi.plan.workspace.recursive_crafting").getString(),
                    RecipePreviewRenderer.workstationLabel(vanilla, preview));
            assertEquals(Component.translatable("rsi.plan.workspace.recursive_crafting").getString(),
                    RecipePreviewRenderer.workstationLabel(vanilla, null));
            assertEquals("", RecipePreviewRenderer.workstationLabel(null, preview));
        }
    }

    @Test
    void differentGuiScalesKeepEveryCardAndPartialRowReachable() {
        var items = Collections.<PlanMaterialTableModel.Cell>nCopies(17, null);
        var data = Map.of(Kind.MISSING, items, Kind.CRAFT, items, Kind.STOCK, items, Kind.RETURN, items);
        for (int width : List.of(140, 155, 230, 309, 310, 470, 640, 854, 1280, 1920)) {
            for (int height : List.of(54, 82, 100, 129, 130, 360, 580)) {
                var grid = new PlanMaterialGrid(new Rect(4, 28, width, height), true, data, Set.of(Kind.CRAFT));
                assertEquals(3 * 17, grid.count);
                assertTrue(grid.cellWidth >= 125);
                assertTrue(grid.padding + grid.columns * (grid.cellWidth + grid.gap) - grid.gap < width);
                assertEquals(0, grid.vertical(-1, 1));
                assertEquals(grid.count - 1, grid.vertical(-1, -1));
                assertEquals(17, grid.vertical(16 - 16 % grid.columns, 1));
                assertEquals(16 - 16 % grid.columns, grid.vertical(17, -1));
                for (int i = 0; i < grid.count; i++) {
                    assertTrue(grid.cellY(i) + grid.cellHeight <= grid.height);
                    int up = grid.vertical(i, -1), down = grid.vertical(i, 1);
                    assertTrue(up >= 0 && up <= i && down >= i && down < grid.count);
                    if (up != i) assertTrue(grid.cellY(up) < grid.cellY(i));
                    if (down != i) assertTrue(grid.cellY(down) > grid.cellY(i));
                }
            }
        }
    }

    @Test
    void netReturnsRespectNbtAndReferenceOnlyNodesAreNotProducers() {
        ItemStack output = new ItemStack(Items.IRON_INGOT);
        output.getOrCreateTag().putString("type", "a");
        ItemStack variant = output.copy();
        variant.getOrCreateTag().putString("type", "b");
        var key = IngredientKey.of(output);
        var second = IngredientKey.of(variant);
        var step = new PlanStep(ResourceLocation.parse("test:ore"), output, 1L, List.of());
        var root = new PlanTreeNode(IngredientKey.of(new ItemStack(Items.CHEST)), new ItemStack(Items.CHEST), 1, 0, null);
        var production = new PlanTreeNode(key, output, 1L, 1, step, 3);
        var reference = new PlanTreeNode(key, output, 1L, 1, step, 3);
        reference.referenceOnly = true;
        root.children.addAll(List.of(reference, production));
        var response = new PlanResponse(true, "target", root.displayStack, List.of(step), Map.of(), List.of(), "test:ore",
                null, null, 0, 0, 0, List.of(), 1, null, null, null, 0, false, false, false, null,
                Set.of(), Map.of(key, 4L, second, 2L), null, null);
        var model = new PlanMaterialTableModel(n -> "");
        model.update(response, root);
        assertEquals(1, model.craft().size());
        assertEquals(2, model.returns().size());
        var made = model.returns().stream().filter(c -> c.key().equals(key)).findFirst().orElseThrow();
        var container = model.returns().stream().filter(c -> c.key().equals(second)).findFirst().orElseThrow();
        assertEquals(4L, made.production());
        assertSame(production, made.node());
        assertEquals(2L, container.production());
        assertNull(container.node());
    }

    @Test
    void pickerKeepsDistinctIngredientLocksAndRoutesWithoutDuplicateReferences() {
        var stack = new ItemStack(Items.IRON_INGOT);
        var key = IngredientKey.of(stack);
        var target = new ItemStack(Items.CHEST);
        var recipeId = ResourceLocation.parse("test:chest");
        var step = new PlanStep(recipeId, target, 1, List.of(stack),
                List.of(ResourceLocation.parse("test:chest_2")), null, 0, true);
        var root = new PlanTreeNode(IngredientKey.of(target), target, 1, 0, step);
        for (String lock : List.of("same", "same", "different")) {
            var input = new PlanTreeNode(key, stack, 1, 1, null);
            input.materialLockKey = lock;
            input.materialOptions = List.of(stack, new ItemStack(Items.GOLD_INGOT));
            input.recipeOptions = List.of(new PlanGraphView.RecipeOption(ResourceLocation.parse("test:ore"), "generic"));
            root.children.add(input);
        }
        var plan = new PlanResponse(false, "chest", target, List.of(step),
                Map.of(key, new PlanResponse.Availability(3, 1, 2)), List.of(), recipeId.toString());
        var model = new PlanMaterialTableModel(n -> "");
        model.update(plan, root);
        var choices = model.alternatives(key);
        assertEquals(4, choices.size());
        assertEquals(List.of("same", "different"), choices.stream().filter(c -> c.material())
                .map(c -> c.node().materialLockKey).toList());
        assertEquals(List.of(root.children.get(0), root), choices.stream().filter(c -> !c.material())
                .map(c -> c.node()).toList());
        assertTrue(choices.stream().filter(c -> c.material()).allMatch(c -> c.parent() == root));
    }

    @Test
    void materialScrollbarDragsInClassicAndColoredThemesWithoutOpeningCards() {
        var materials = new LinkedHashMap<IngredientKey, PlanResponse.Availability>();
        for (int i = 0; i < 40; i++) {
            var stack = new ItemStack(Items.IRON_INGOT).setHoverName(Component.literal("iron " + i));
            materials.put(IngredientKey.of(stack), new PlanResponse.Availability(3, 1, 2));
        }
        var plan = new PlanResponse(false, "chest", new ItemStack(Items.CHEST), List.of(), materials, List.of(), "test:chest");
        for (CraftingUiTheme theme : CraftingUiTheme.values()) {
            try (var themes = mockStatic(CraftingUiTheme.class, CALLS_REAL_METHODS)) {
                themes.when(CraftingUiTheme::current).thenReturn(theme);
                var table = new PlanMaterialTable(mock(Font.class), k -> fail("drag selected a card"), (s, n) -> fail(), () -> fail());
                var graphics = mock(GuiGraphics.class);
                when(graphics.pose()).thenReturn(new PoseStack());
                var ext = new PlanExtensionViewState();
                var bounds = new Rect(0, 0, 155, 100);
                table.update(plan);
                table.render(graphics, bounds, null, -1, -1, 0, ext);
                assertTrue(table.click(151, 47, 0));
                assertTrue(table.dragScrollbar(1000, 1000, 0), theme.name());
                table.render(graphics, bounds, null, -1, -1, 0, ext);
                assertTrue(table.dragScrollbar(-1000, -1000, 0), theme.name());
                table.releaseScrollbar();
                assertFalse(table.dragScrollbar(151, 80, 0));
            }
        }
    }

    @Test
    void retainedFilterDoesNotTakeEnterFromOrderConfirmation() {
        var key = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
        var plan = new PlanResponse(false, "chest", new ItemStack(Items.CHEST), List.of(),
                Map.of(key, new PlanResponse.Availability(3, 1, 2)), List.of(), "test:chest");
        var opened = new ArrayList<IngredientKey>();
        var table = new PlanMaterialTable(mock(Font.class), opened::add, (stack, count) -> fail(), () -> fail());
        var graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        var ext = new PlanExtensionViewState();
        Runnable render = () -> table.render(graphics, new Rect(0, 0, 155, 100), null, -1, -1, 0, ext);
        table.update(plan);
        table.search("minecraft:iron_ingot");
        render.run();
        assertFalse(table.keyPressed(GLFW.GLFW_KEY_ENTER));
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_ENTER, true));
        assertFalse(table.keyPressed(GLFW.GLFW_KEY_KP_ENTER, false));
        assertEquals(List.of(key), opened);
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_DOWN));
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_KP_ENTER));
        assertEquals(List.of(key, key), opened);

        table.search("minecraft:gold_ingot");
        render.run();
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_KP_ENTER, true));
        assertFalse(table.keyPressed(GLFW.GLFW_KEY_ENTER));
        assertEquals(List.of(key, key), opened);
    }

    @Test
    void treeCanReadTheSameLiveBookmarksBeforeTheBillOpens() {
        var table = new PlanMaterialTable(mock(Font.class), k -> fail(), (item, count) -> fail(), () -> fail());
        var favorites = table.favoriteKeys();
        var stack = new ItemStack(Items.IRON_INGOT);
        table.rememberBookmark(stack);
        assertSame(favorites, table.favoriteKeys());
        assertTrue(favorites.contains(IngredientKey.of(stack)));
        assertThrows(UnsupportedOperationException.class, favorites::clear);
    }

    @Test
    void publishedNotesUpdateActiveSearchAndBookmarkOnlyMatchingShortages() {
        var stack = new ItemStack(Items.IRON_INGOT);
        var key = IngredientKey.of(stack);
        var other = IngredientKey.of(new ItemStack(Items.GOLD_INGOT));
        var shortage = new PlanResponse.Availability(3, 1, 2);
        var plan = new PlanResponse(false, "chest", new ItemStack(Items.CHEST), List.of(),
                Map.of(key, shortage, other, shortage), List.of(), "test:chest");
        var saved = new ArrayList<IngredientKey>();
        var table = new PlanMaterialTable(mock(Font.class), k -> fail(), (item, count) -> fail(), () -> fail());
        table.setBookmarkMatches(items -> items.forEach(item -> saved.add(IngredientKey.of(item))));
        table.update(plan);
        table.search("from_drawer");
        var ext = new PlanExtensionViewState();
        var pending = new ArrayList<Runnable>();
        ext.update(plan, new MaterialSourceSelection(true, false, false), false, pending::add,
                Map.of(ResourceLocation.parse("test:provider"), (context, publish) -> publish.accept(new Decoration(
                        List.of(), Map.of(IntegrationResourceKey.item(stack), new MaterialNote("from_drawer", List.of()))))));
        GuiGraphics graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        Runnable render = () -> table.render(graphics, new Rect(0, 0, 155, 100), null, -1, -1, 0, ext);
        render.run();
        assertTrue(table.filteredMissing().isEmpty());
        pending.forEach(Runnable::run);
        render.run();
        assertEquals(1, table.filteredMissing().size());
        assertTrue(table.click(145, 30, 0));
        assertEquals(List.of(key), saved);
        table.rememberBookmark(stack);
        render.run();
        assertTrue(table.click(145, 30, 0));
        assertEquals(List.of(key), saved, "the entire visible set is already bookmarked");
        ext.invalidate();
        render.run();
        assertTrue(table.filteredMissing().isEmpty());
    }

    @Test
    void narrowBillHasSeparateBookmarkLocateInspectAndFoldHitAreas() {
        var stack = new ItemStack(Items.IRON_INGOT);
        var key = IngredientKey.of(stack);
        var input = new PlanTreeNode(key, stack, 3, 1, null);
        var target = new ItemStack(Items.CHEST);
        var root = new PlanTreeNode(IngredientKey.of(target), target, 1, 0, null);
        root.children.add(input);
        var plan = new PlanResponse(false, "chest", target, List.of(),
                Map.of(key, new PlanResponse.Availability(3, 1, 2)), List.of(), "test:chest");
        var bookmarks = new ArrayList<Long>();
        var detail = new AtomicReference<PlanTreeNode>();
        var location = new AtomicReference<PlanTreeNode>();
        Font font = mock(Font.class);
        GuiGraphics graphics = mock(GuiGraphics.class);
        when(graphics.pose()).thenReturn(new PoseStack());
        var table = new PlanMaterialTable(font, k -> fail(), (item, n) -> bookmarks.add(n), () -> fail());
        table.setShortcuts(location::set, n -> fail(), n -> fail(), () -> fail(), () -> fail());
        table.setInspectNode(detail::set);
        table.update(plan, root);
        Rect bounds = new Rect(10, 35, 155, 100);
        Runnable render = () -> table.render(graphics, bounds, null, 0, 0, 0, new PlanExtensionViewState());
        render.run();
        // 紧凑栏高 18，留白 4，分组高 16，单元格横向范围为 14 到 158。
        int x = bounds.x() + 16, y = bounds.y() + 18 + 4 + 16 + 9;
        assertTrue(table.click(x, y, 1));
        assertTrue(table.click(x, y, 2));
        assertTrue(table.click(132, y, 0));
        assertEquals(List.of(2L, 2L, 2L), bookmarks);
        assertNull(detail.get());
        assertTrue(table.click(148, y, 0));
        assertSame(input, location.get());
        assertNull(detail.get());
        table.click(x, y, 0);
        assertSame(input, detail.getAndSet(null));
        table.click(x, y - 17, 0);
        render.run();
        table.click(x, y, 0);
        assertNull(detail.get(), "collapsed cards have no active hit targets");
        table.search("minecraft:iron_ingot");
        render.run();
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_DOWN));
        assertTrue(table.keyPressed(GLFW.GLFW_KEY_ENTER));
        assertSame(input, detail.get());
        table.setOnlyMissing(true);
        assertTrue(table.isOnlyMissing());
        table.updateInventory(plan.withMaterialAvailability(Map.of(key, new PlanResponse.Availability(3, 3, 0))), root, List.of(key));
        assertFalse(table.isOnlyMissing());
    }
}
