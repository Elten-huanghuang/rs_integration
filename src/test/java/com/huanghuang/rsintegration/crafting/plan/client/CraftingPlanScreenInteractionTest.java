package com.huanghuang.rsintegration.crafting.plan.client;

import com.huanghuang.rsintegration.client.gui.CraftingThemeButton;
import com.huanghuang.rsintegration.client.gui.style.TargetBanner;
import com.huanghuang.rsintegration.client.gui.style.UiBackgroundRenderer;
import com.huanghuang.rsintegration.client.recipe.screen.JeiCraftingPlanContext;
import com.huanghuang.rsintegration.client.ui.UiScroll;
import com.huanghuang.rsintegration.config.CraftingUiTheme;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.QuestSubmissionTargetIds;
import com.huanghuang.rsintegration.crafting.tree.JeiSubtreeBuilder;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.ui.ClientPlanningPreferences;
import com.huanghuang.rsintegration.crafting.ui.PlanBackgroundClient;
import com.huanghuang.rsintegration.crafting.ui.PlanGraphics;
import com.huanghuang.rsintegration.crafting.ui.PlanScreenHost;
import com.huanghuang.rsintegration.crafting.ui.PlanUiButton;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout.Rect;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.GameNarrator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.fml.ModList;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.getField;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 在无图形上下文时验证缩放后界面的实际点击区域。 */
class CraftingPlanScreenInteractionTest extends BootstrapTest {
    private static final String WORKSPACE = "rsi.plan.workspace.";
    @TempDir Path directory;

    private static PlanResponse plan(boolean ready) {
        var iron = new ItemStack(Items.IRON_INGOT);
        var block = new ItemStack(Items.IRON_BLOCK);
        var id = ResourceLocation.tryParse("minecraft:iron_block");
        var step = new PlanStep(id, block, 1, List.of(iron.copyWithCount(9)));
        return new PlanResponse(ready, "", block, List.of(step),
                Map.of(IngredientKey.of(iron), new PlanResponse.Availability(9, ready ? 18 : 3)),
                ready ? List.of() : List.of("minecraft:iron_ingot"), id.toString());
    }

    private void withClient(Consumer<Minecraft> test) {
        RsiTestKit.initModConfigs();
        var game = mock(Minecraft.class);
        var font = mock(Font.class);
        when(font.width(anyString())).thenAnswer(c -> c.<String>getArgument(0).length() * 6);
        // 测试环境中翻译会返回语言键，工具栏标签按两个汉字的宽度测量。
        // 点击判断仍以实际绘制的文字为准。
        when(font.width(startsWith(WORKSPACE))).thenReturn(18);
        when(font.width(any(Component.class))).thenAnswer(c -> c.<Component>getArgument(0).getString().length() * 6);
        when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(c ->
                clip(c.getArgument(0), c.getArgument(1), false));
        when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(c ->
                clip(c.getArgument(0), c.getArgument(1), c.getArgument(2)));
        RsiTestKit.setField(game, "font", font);
        when(game.getNarrator()).thenReturn(mock(GameNarrator.class));
        when(game.getSoundManager()).thenReturn(mock(SoundManager.class));
        try (var games = mockStatic(Minecraft.class); var mods = mockStatic(ModList.class);
             var paths = mockStatic(ClientPlanningPreferences.class); var keys = mockStatic(Screen.class);
             var backgrounds = mockStatic(UiBackgroundRenderer.class); var jei = mockStatic(JeiSubtreeBuilder.class)) {
            games.when(Minecraft::getInstance).thenReturn(game);
            mods.when(ModList::get).thenReturn(mock(ModList.class));
            paths.when(ClientPlanningPreferences::preferencesPath).thenReturn(directory.resolve("preferences.json"));
            test.accept(game);
        } finally {
            JeiCraftingPlanContext.INSTANCE.clear();
        }
    }

    private static String clip(String text, int pixels, boolean backwards) {
        int length = Math.min(text.length(), Math.max(0, pixels / 6));
        return backwards ? text.substring(text.length() - length) : text.substring(0, length);
    }

    private static GuiGraphics graphics(Map<String, Rect> labels) {
        var g = mock(GuiGraphics.class);
        when(g.pose()).thenReturn(new PoseStack());
        doAnswer(c -> { c.<Runnable>getArgument(0).run(); return null; }).when(g).drawManaged(any());
        doAnswer(c -> {
            String label = c.getArgument(1);
            if ("+10".equals(label) || "+64".equals(label) || label.startsWith(WORKSPACE)) {
                int x = c.getArgument(2), y = c.getArgument(3);
                labels.put(label, new Rect(x, y, 18, 8));
            }
            return 0;
        }).when(g).drawString(any(Font.class), anyString(), anyInt(), anyInt(), anyInt(), anyBoolean());
        return g;
    }

    private static Rect render(CraftingPlanScreen screen, GuiGraphics g) {
        screen.render(g, -1, -1, 0);
        assertTrue(g.pose().clear(), "screen left an unbalanced transform");
        PlanWorkspaceLayout workspace = getField(screen, "workspace");
        EditBox field = screen.buildOrderControls().repeatCountBox();
        assertNotNull(field);
        assertTrue(field.isVisible());
        var bounds = new Rect(field.getX(), field.getY(), field.getWidth(), field.getHeight());
        assertTrue(bounds.width() > 0);
        Rect quantity = workspace.quantity();
        assertTrue(quantity.contains(bounds.x(), bounds.y()), () -> bounds + " outside " + quantity);
        assertTrue(quantity.contains(bounds.right() - 1, bounds.y() + 7), () -> bounds + " outside " + quantity);
        assertTrue(workspace.inspectorBody().bottom() <= quantity.y());
        assertTrue(quantity.bottom() <= workspace.confirm().y());
        assertTrue(workspace.confirm().y() - quantity.bottom() <= 8);
        return bounds;
    }

    private static void clickLabel(CraftingPlanScreen screen, Map<String, Rect> labels, String label, int button) {
        Rect chip = labels.get(label);
        assertNotNull(chip, label + " should fit without ellipsis");
        PlanWorkspaceLayout layout = getField(screen, "workspace");
        Rect area = label.startsWith(WORKSPACE) ? layout.toolbar() : layout.quantity();
        assertTrue(area.contains(chip.x(), chip.y()));
        assertTrue(area.contains(chip.right() - 1, chip.bottom() - 1));
        int x = chip.x() + chip.width() / 2, y = chip.y() + chip.height() / 2;
        assertTrue(screen.mouseClicked(x, y, button));
        screen.mouseReleased(x, y, button);
    }

    @Test
    void repeatedTreeClicksStayOnNodeAndDraggingEmptySpaceRestoresSummary() {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(false), 41, null, () -> fail("unexpected close"));
            screen.init(game, 640, 360);
            var labels = new HashMap<String, Rect>();
            var g = graphics(labels);
            render(screen, g);
            clickLabel(screen, labels, WORKSPACE + "tree", 0);
            render(screen, g);
            PlanTreeModel model = getField(screen, "treeModel");
            PlanTreeLayout tree = getField(screen, "treeLayout");
            PlanDetailsPanel details = getField(screen, "detailsPanel");
            var box = tree.boxFor(model.root);
            double zoom = getField(screen, "treeZoom");
            double panX = getField(screen, "treePanX");
            double panY = getField(screen, "treePanY");
            double x = panX + box.centerX() * zoom;
            double y = panY + (box.y() + box.h() / 2.0) * zoom;
            for (int i = 0; i < 2; i++) {
                assertTrue(screen.mouseClicked(x, y, 0));
                screen.mouseReleased(x, y, 0);
                render(screen, g);
                assertSame(model.root, details.selectedNode());
            }
            assertTrue(screen.mouseScrolled(x, y, 1));
            double scaled = getField(screen, "treeZoom");
            assertTrue(scaled > zoom);
            double newX = getField(screen, "treePanX");
            double newY = getField(screen, "treePanY");
            assertEquals(x, newX + box.centerX() * scaled, 0.001);
            assertEquals(y, newY + (box.y() + box.h() / 2.0) * scaled, 0.001);
            screen.updatePlan(plan(true));
            render(screen, g);
            PlanTreeModel refreshed = getField(screen, "treeModel");
            assertSame(refreshed.root, details.selectedNode());
            assertEquals(scaled, (double) getField(screen, "treeZoom"), 0.001);
            int blankX = (int) getField(screen, "treeViewLeft") + 8;
            int blankY = (int) getField(screen, "treeContentTop") + 8;
            assertTrue(screen.mouseClicked(blankX, blankY, 0));
            assertNull(details.selectedNode());
            assertTrue(screen.mouseDragged(blankX + 9, blankY + 6, 0, 9, 6));
            screen.mouseReleased(blankX + 9, blankY + 6, 0);
            assertEquals(newX + 9, (double) getField(screen, "treePanX"), 0.001);
            assertEquals(newY + 6, (double) getField(screen, "treePanY"), 0.001);
            for (int i = 0; i < 9; i++) screen.mouseScrolled(x + 9, y + 6, -1);
            assertTrue(tree.isIconLod());
            assertTrue(screen.mouseClicked(x + 9, y + 6, 0));
            screen.mouseReleased(x + 9, y + 6, 0);
            assertSame(refreshed.root, details.selectedNode());
        });
    }

    @Test
    void leavingShortageFilterRestoresExplicitFitOnLargeTrees() {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(false), 41, null, () -> fail());
            screen.init(game, 640, 360);
            var labels = new HashMap<String, Rect>();
            var g = graphics(labels);
            PlanTreeModel tree = getField(screen, "treeModel");
            for (int i = 0; i < 46; ++i) {
                var iron = new ItemStack(Items.IRON_INGOT);
                tree.root.children.add(new PlanTreeNode(IngredientKey.of(iron), iron, 1, 1, null));
            }
            render(screen, g);
            clickLabel(screen, labels, WORKSPACE + "tree", 0);
            render(screen, g);
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_0, 0, GLFW.GLFW_MOD_CONTROL));
            render(screen, g);
            double fit = getField(screen, "treeZoom");
            assertTrue(fit < 0.45);
            clickLabel(screen, labels, WORKSPACE + "only_missing", 0);
            render(screen, g);
            assertTrue((boolean) getField(screen, "onlyMissingTree"));
            clickLabel(screen, labels, WORKSPACE + "only_missing", 0);
            render(screen, g);
            assertFalse((boolean) getField(screen, "onlyMissingTree"));
            Object renderer = getField(screen, "treeRenderer");
            assertNull(getField(renderer, "missingChainNodes"));
            double restored = getField(screen, "treeZoom");
            assertEquals(fit, restored, 0.001);
        });
    }

    @Test
    void alertCounterIncludesInformationOnlyRows() {
        withClient(game -> {
            var plan = plan(true);
            var screen = new CraftingPlanScreen(plan, 41, null, () -> fail());
            screen.init(game, 640, 360);
            PlanTreeModel tree = getField(screen, "treeModel");
            PlanDetailsPanel panel = getField(screen, "detailsPanel");
            panel.update(plan, plan, tree.root, List.of(
                    Component.literal("Mana").withStyle(net.minecraft.ChatFormatting.GRAY),
                    Component.literal("Souls").withStyle(net.minecraft.ChatFormatting.GRAY)));
            assertEquals(0, panel.actionableConditionCount());
            assertEquals(2, panel.conditionCount());
            var labels = new HashMap<String, Rect>();
            var g = graphics(labels);
            render(screen, g);
            Rect issues = labels.get(WORKSPACE + "issues");
            assertNotNull(issues);
            verify(g, atLeastOnce()).drawString(any(Font.class), eq("2"), intThat(x -> x >= issues.right()),
                    eq(issues.y()), anyInt(), anyBoolean());
        });
    }

    @Test
    void materialScrollbarCapturesDragAndStopsOnRelease() {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(true), 41, null, () -> fail("unexpected close"));
            screen.init(game, 640, 360);
            var labels = new HashMap<String, Rect>();
            var g = graphics(labels);
            render(screen, g);
            clickLabel(screen, labels, WORKSPACE + "materials_tab", 0);
            render(screen, g);
            PlanMaterialTable table = getField(screen, "materialTable");
            Rect rail = getField(table, "rail");
            assertTrue(rail.height() > 15);
            UiScroll scroll = getField(table, "scroller");
            scroll.setExtent(900, 120);
            int x = rail.x() + 5;
            assertTrue(screen.mouseClicked(x, rail.y() + 4, 0));
            assertTrue(screen.mouseDragged(x, rail.bottom() + 10, 0, 0, rail.height()));
            assertEquals(scroll.maxOffset(), scroll.offset());
            screen.mouseReleased(x, rail.bottom(), 0);
            assertFalse(table.dragScrollbar(x, rail.y(), 0));
            assertEquals(scroll.maxOffset(), scroll.offset());
            assertTrue(screen.mouseClicked(x, rail.y(), 0));
            assertEquals(0, scroll.offset());
            screen.mouseReleased(x, rail.y(), 0);
        });
    }

    @ParameterizedTest
    @CsvSource({"320,240", "960,540"})
    void headerRendersThePlanTargetAndOpensItsDetails(int width, int height) {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(true), 41, null, () -> fail("unexpected close"));
            screen.init(game, width, height);
            var g = graphics(new HashMap<>());
            render(screen, g);
            PlanWorkspaceLayout workspace = getField(screen, "workspace");
            PlanTreeModel model = getField(screen, "treeModel");
            Rect header = workspace.header();
            int midX = header.x() + (workspace.compact() ? 13 : 17);
            int midY = header.y() + header.height() / 2;
            verify(g).renderItem(same(model.root.displayStack), eq(midX - 8), eq(midY - 8));
            assertTrue(screen.mouseClicked(midX, midY, 0));
            screen.mouseReleased(midX, midY, 0);
            PlanDetailsPanel details = getField(screen, "detailsPanel");
            assertSame(model.root, details.selectedNode());
        });
    }

    @ParameterizedTest
    @CsvSource({"320,240", "427,240", "552,311", "640,360", "960,540"})
    void quantityInputRemainsAnchoredAndInteractiveAcrossViews(int width, int height) {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(false), 41, null, () -> fail("unexpected close"));
            screen.init(game, width, height);
            var labels = new HashMap<String, Rect>();
            var g = graphics(labels);
            Rect control = render(screen, g);
            clickLabel(screen, labels, WORKSPACE + "tree", 0);
            assertEquals(control, render(screen, g));
            PlanTreeModel model = getField(screen, "treeModel");
            PlanTreeLayout tree = getField(screen, "treeLayout");
            PlanTreeLayout.Box box = tree.boxFor(model.root);
            assertNotNull(box);
            double zoom = getField(screen, "treeZoom");
            double panX = getField(screen, "treePanX");
            double panY = getField(screen, "treePanY");
            double x = panX + box.centerX() * zoom;
            double y = panY + (box.y() + box.h() / 2.0) * zoom;
            assertTrue(screen.mouseClicked(x, y, 0));
            screen.mouseReleased(x, y, 0);
            PlanDetailsPanel details = getField(screen, "detailsPanel");
            assertSame(model.root, details.selectedNode());
            assertEquals(control, render(screen, g));

            clickLabel(screen, labels, WORKSPACE + "issues", 0);
            assertTrue(details.showingConditions());
            assertEquals(control, render(screen, g));
            clickLabel(screen, labels, WORKSPACE + "issues", 0);
            assertFalse(details.showingConditions());

            // 两个交界处各归一个控件，步进按钮不能抢走文字输入焦点。
            PlanOrderBar bar = getField(screen, "orderBar");
            Rect input = bar.input();
            assertNotNull(input);
            int middle = input.y() + input.height() / 2;
            assertTrue(screen.mouseClicked(input.right(), middle, 0));
            screen.mouseReleased(input.right(), middle, 0);
            assertEquals(2, screen.buildOrderControls().currentRepeat());
            assertFalse(screen.buildOrderControls().repeatCountBox().isFocused());
            render(screen, g);
            assertTrue(screen.mouseClicked(input.x() - 1, middle, 0));
            screen.mouseReleased(input.x() - 1, middle, 0);
            assertEquals(1, screen.buildOrderControls().currentRepeat());
            assertFalse(screen.buildOrderControls().repeatCountBox().isFocused());
            assertEquals(control, render(screen, g));

            clickLabel(screen, labels, "+10", 0);
            assertEquals(11, screen.buildOrderControls().currentRepeat());
            clickLabel(screen, labels, "+10", 1);
            assertEquals(1, screen.buildOrderControls().currentRepeat());
            clickLabel(screen, labels, "+64", 0);
            assertEquals(64, screen.buildOrderControls().currentRepeat());
            clickLabel(screen, labels, "+64", 1);
            assertEquals(1, screen.buildOrderControls().currentRepeat());

            int cx = control.x() + control.width() / 2;
            int cy = control.y() + control.height() / 2;
            assertTrue(screen.mouseScrolled(cx, cy, 1));
            assertEquals(2, screen.buildOrderControls().currentRepeat());
            clickLabel(screen, labels, WORKSPACE + "only_missing", 0);
            assertTrue((boolean) getField(screen, "onlyMissingTree"));
            clickLabel(screen, labels, WORKSPACE + "materials_tab", 0);
            assertTrue((boolean) getField(screen, "materialView"));
            PlanMaterialTable table = getField(screen, "materialTable");
            assertTrue(table.isOnlyMissing());
            assertEquals(control, render(screen, g));
            clickLabel(screen, labels, WORKSPACE + "only_missing", 0);
            assertFalse(table.isOnlyMissing());
            assertEquals(control, render(screen, g));
            assertTrue(screen.mouseClicked(cx, cy, 0));
            assertTrue(screen.buildOrderControls().repeatCountBox().isFocused());
            assertTrue(screen.charTyped('7', 0));
            assertEquals(7, screen.buildOrderControls().currentRepeat());
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
            assertFalse(screen.buildOrderControls().repeatCountBox().isFocused());
            assertTrue(screen.mouseScrolled(cx, cy, -1));
            assertEquals(6, screen.buildOrderControls().currentRepeat());

            // GUI 缩放变化时，游戏会重新初始化同一个界面实例。
            screen.resize(game, width == 320 ? 960 : 320, width == 320 ? 540 : 240);
            assertEquals("6", screen.buildOrderControls().repeatCountBox().getValue());
            Rect resized = render(screen, g);
            assertTrue(screen.mouseScrolled(resized.x() + 1, resized.y() + 3, 1));
            assertEquals(7, screen.buildOrderControls().currentRepeat());
        });
    }

    @Test
    void maxUsesSingleSubmissionCostForQuestsAndWholeQuoteForCrafting() {
        withClient(game -> {
            var iron = new ItemStack(Items.IRON_INGOT);
            var materials = Map.of(IngredientKey.of(iron), new PlanResponse.Availability(9, 18));
            var quote = new PlanResponse(true, "任务", iron, List.of(), materials, List.of(),
                    QuestSubmissionTargetIds.of(1).toString(), "ftb_quest_submission", null, 0, 0, 0, List.of(), 2);
            var screen = new CraftingPlanScreen(quote, 0, null, null);
            screen.init(game, 640, 360);
            assertEquals(2, screen.buildOrderControls().currentRepeat());
            screen.buildOrderControls().applyMax().run();
            assertEquals(2, screen.buildOrderControls().currentRepeat());

            var craft = plan(true);
            var batch = new PlanResponse(true, "", craft.targetResult(), craft.steps(), materials, List.of(),
                    craft.recipeId(), null, null, 0, 0, 0, List.of(), 2);
            screen = new CraftingPlanScreen(batch, 41, null, null);
            screen.init(game, 640, 360);
            screen.buildOrderControls().incQty().run();
            screen.buildOrderControls().applyMax().run();
            assertEquals(4, screen.buildOrderControls().currentRepeat());
            var large = batch.withMaterialAvailability(Map.of(IngredientKey.of(iron),
                    new PlanResponse.Availability(Long.MAX_VALUE, Long.MAX_VALUE - 1)));
            assertEquals(1, PlanQuantityControls.estimateMaxCraftable(large, 64));
        });
    }

    @Test
    void nativeReceiptProvesOnlyTheQuotedBatch() {
        var preview = plan(true).withDiagnostics(List.of(IntegrationDiagnostic.patternPreviewStock("VERIFIED", "NONE", true)));
        assertTrue(preview.canConfirmExecution());
        assertEquals(preview.repeatCount(), PlanQuantityControls.estimateMaxCraftable(preview, 10000));
    }

    @Test
    void previewRefreshKeepsUnsavedBannerEdits() {
        withClient(game -> {
            var screen = new CraftingPlanScreen(plan(true), 41, null, null);
            screen.init(game, 640, 360);
            var button = screen.children().stream().filter(CraftingThemeButton.class::isInstance)
                    .map(CraftingThemeButton.class::cast).findFirst().orElseThrow();
            var store = mock(TargetBanner.class);
            when(store.saved()).thenReturn(TargetBanner.DEFAULT);
            try (var banners = mockStatic(TargetBanner.class)) {
                banners.when(() -> TargetBanner.forTarget(any())).thenReturn(store);
                button.openBanner();
                assertTrue(screen.mouseScrolled(20, 20, 1));
                assertTrue(screen.acceptResponse(41, plan(true)));
                assertNotNull(CraftingThemeButton.activeOverlay(screen));
                assertDoesNotThrow(() -> verify(store, never()).save(any()));
                assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
                assertDoesNotThrow(() -> verify(store).save(argThat(style -> style.crop() == 45)));
                assertNull(CraftingThemeButton.activeOverlay(screen));
            }
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void openingPlanRequiresReleaseBeforeEnterCanSubmit(boolean hosted) {
        withClient(game -> {
            var quote = plan(true);
            var window = mock(Window.class);
            when(window.getWidth()).thenReturn(1280);
            when(window.getHeight()).thenReturn(720);
            when(window.getGuiScale()).thenReturn(2.0);
            when(game.getWindow()).thenReturn(window);
            var sent = mock(CraftingPlanScreen.RequestHandler.class);
            int key = hosted ? GLFW.GLFW_KEY_KP_ENTER : GLFW.GLFW_KEY_ENTER;
            try (var render = mockStatic(RenderSystem.class)) {
                render.when(RenderSystem::isOnRenderThread).thenReturn(true);
                PlanBackgroundClient.remember(41L, quote);
                var list = new PlanningTasksScreen(null, id -> {
                    var preview = new CraftingPlanScreen(quote, id, sent, () -> {});
                    preview.init(game, 640, 360);
                    if (hosted) {
                        game.screen = mock(Screen.class, withSettings().extraInterfaces(PlanScreenHost.class));
                        when(((PlanScreenHost) game.screen).rsi$planPage()).thenReturn(preview);
                    } else game.screen = preview;
                }, null);
                list.init(game, 640, 360);
                list.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
                assertTrue(list.keyPressed(key, 0, 0));
                var preview = CraftingPlanScreen.current();
                assertNotNull(preview);
                assertTrue(preview.keyPressed(key, 0, 0));
                verifyNoInteractions(sent);
                preview.keyReleased(key, 0, 0);
                assertTrue(preview.keyPressed(key, 0, 0));
                verify(sent).request(eq(false), anyLong(), anyMap(), anyMap(), any());
            } finally {
                PlanBackgroundClient.clear();
            }
        });
    }

    @Test
    void draftButtonRequestsOnePreviewAndWaitsForSeparateConfirmation() {
        withClient(game -> {
            var ready = plan(true);
            var output = ready.targetResult();
            var draft = PatternPendingPreview.root(ResourceLocation.parse(ready.recipeId()), output, 1,
                    null, null, null, null, null, new PatternBoundary(PatternTarget.of(output), false));
            var requests = mock(CraftingPlanScreen.RequestHandler.class);
            var parent = mock(Runnable.class);
            var screen = new CraftingPlanScreen(draft, 42, requests, parent);
            try {
                screen.init(game, 640, 360);
                PlanDetailsPanel details = getField(screen, "detailsPanel");
                assertTrue(details.showingConditions());
                var button = screen.children().stream().filter(PlanUiButton.class::isInstance)
                        .map(PlanUiButton.class::cast)
                        .filter(b -> b.getMessage().getString().equals(Component.translatable("rsi.plan.recalculate").getString()))
                        .findFirst().orElseThrow();
                assertTrue(button.active);
                button.onPress();
                assertFalse(button.active);
                screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
                long request = screen.activeRequestId();
                verify(requests, only()).request(eq(true), eq(request), anyMap(), anyMap(), any());
                assertTrue(screen.acceptResponse(request, ready));
                assertFalse(details.showingConditions());
                verifyNoMoreInteractions(requests);
                verifyNoInteractions(parent);
                screen.keyReleased(GLFW.GLFW_KEY_ENTER, 0, 0);
                screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0);
                verify(requests).request(eq(false), anyLong(), anyMap(), anyMap(), any());
            } finally {
                PlanBackgroundClient.clear();
            }
        });
    }

    @Test
    void nativeDraftEnterTriggersRecalculateEvenWhileAutoConditionsAreOpen() {
        withClient(game -> {
            var ready = plan(true);
            var output = ready.targetResult();
            var draft = PatternPendingPreview.root(ResourceLocation.parse(ready.recipeId()), output, 1,
                    null, null, null, null, null, new PatternBoundary(PatternTarget.of(output), false));
            var requests = mock(CraftingPlanScreen.RequestHandler.class);
            var screen = new CraftingPlanScreen(draft, 42, requests, () -> {});
            try {
                screen.init(game, 640, 360);
                PlanDetailsPanel details = getField(screen, "detailsPanel");
                assertTrue(details.showingConditions());
                assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
                long request = screen.activeRequestId();
                verify(requests, only()).request(eq(true), eq(request), anyMap(), anyMap(), any());
                assertTrue(screen.acceptResponse(request, ready));
                assertFalse(details.showingConditions());
            } finally {
                PlanBackgroundClient.clear();
            }
        });
    }

    @Test
    void heldEnterSubmitsAnExternalOrderOnlyOnce() {
        withClient(game -> {
            var requests = mock(CraftingPlanScreen.RequestHandler.class);
            var parent = mock(Runnable.class);
            var screen = new CraftingPlanScreen(plan(true), 42, requests, parent);
            screen.init(game, 427, 240);
            var labels = new HashMap<String, Rect>();
            screen.render(graphics(labels), -1, -1, 0);
            assertFalse(labels.containsKey("+10"));
            assertFalse(labels.containsKey("+64"));
            assertFalse(screen.buildOrderControls().showQuantity());
            PlanWorkspaceLayout workspace = getField(screen, "workspace");
            assertEquals(0, workspace.quantity().height());
            assertEquals(0, workspace.sourcesBar().height());
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            assertTrue(screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0));
            verify(requests).request(eq(false), anyLong(), anyMap(), anyMap(), any());
            verify(parent).run();
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {20, 25})
    void cameraBarAlignsCapsuleIconsAndZoomLabelOnSharedMidline(int barHeight) throws Exception {
        var method = CraftingPlanScreen.class.getDeclaredMethod("drawCamera", GuiGraphics.class, Rect.class, boolean.class);
        method.setAccessible(true);
        withClient(game -> {
            var window = mock(Window.class);
            when(game.getWindow()).thenReturn(window);
            when(window.getGuiScale()).thenReturn(4.0);
            when(game.isEnforceUnicode()).thenReturn(true);
            Font font = game.font;
            RsiTestKit.setField(font, "lineHeight", 9);

            var screen = new CraftingPlanScreen(plan(true), 42, mock(CraftingPlanScreen.RequestHandler.class), () -> {});
            screen.init(game, 640, 360);

            List<float[]> controlVerts = new ArrayList<>();
            List<float[]> surfaceVerts = new ArrayList<>();
            PlanGraphics g = mock(PlanGraphics.class);
            MultiBufferSource.BufferSource buffers = mock(MultiBufferSource.BufferSource.class);
            when(g.pose()).thenReturn(new PoseStack());
            when(g.bufferSource()).thenReturn(buffers);
            when(g.pixelScale()).thenReturn(4.0f);
            when(buffers.getBuffer(any(RenderType.class))).thenAnswer(call -> {
                String name = call.<RenderType>getArgument(0).toString();
                List<float[]> bucket = name.contains("controls.png") ? controlVerts
                        : name.contains("surfaces.png") ? surfaceVerts : null;
                VertexConsumer vc = mock(VertexConsumer.class, RETURNS_SELF);
                if (bucket != null) {
                    when(vc.vertex(any(Matrix4f.class), anyFloat(), anyFloat(), anyFloat())).thenAnswer(vCall -> {
                        bucket.add(new float[]{vCall.getArgument(1), vCall.getArgument(2)});
                        return vc;
                    });
                }
                return vc;
            });

            Rect bar = new Rect(10, 100, 220, barHeight);
            int h = Math.min(19, barHeight - 2);
            int y = bar.y() + (barHeight - h) / 2;
            float midlineY = y + h * 0.5f;

            CraftingUiTheme.VANILLA.preview(() -> {
                try {
                    method.invoke(screen, g, bar, true);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });

            // 5 个图标（-、+、适应画布、全部折叠、?）全部走图集，不再回退像素 fill。
            verify(g, never()).fill(anyInt(), anyInt(), anyInt(), anyInt(), anyInt());
            assertEquals(20, controlVerts.size(), "barHeight=" + barHeight + " 应绘制 5 个图集图标（20 顶点）");
            for (int i = 0; i < 5; i++) {
                float minY = Float.POSITIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
                for (int v = 0; v < 4; v++) {
                    float vy = controlVerts.get(i * 4 + v)[1];
                    minY = Math.min(minY, vy);
                    maxY = Math.max(maxY, vy);
                }
                assertEquals(midlineY, (minY + maxY) * 0.5f, 1e-5f,
                        "第 " + i + " 个图标中心应严格对齐胶囊垂直中线");
            }

            // 胶囊左右留白与内部按钮严格对称（左侧 2px，右侧 2px）。
            Rect help = getField(screen, "treeHelpButton");
            float minSurfX = Float.POSITIVE_INFINITY, maxSurfX = Float.NEGATIVE_INFINITY;
            float minSurfY = Float.POSITIVE_INFINITY, maxSurfY = Float.NEGATIVE_INFINITY;
            for (float[] v : surfaceVerts) {
                minSurfX = Math.min(minSurfX, v[0]);
                maxSurfX = Math.max(maxSurfX, v[0]);
                minSurfY = Math.min(minSurfY, v[1]);
                maxSurfY = Math.max(maxSurfY, v[1]);
            }
            assertEquals(midlineY, (minSurfY + maxSurfY) * 0.5f, 1e-5f, "胶囊底板垂直中心应与控件中线重合");
            assertEquals((bar.x() + (help.right() + 2)) * 0.5f, (minSurfX + maxSurfX) * 0.5f, 1e-5f,
                    "胶囊底板水平左右留白应对称");

            // 100% 文本使用居中基线（Unicode 下视觉中线为 drawY + 4.5 == midlineY）。
            verify(g).drawString(eq(font), eq("100%"), anyFloat(), eq(midlineY - 4.5f), anyInt(), eq(false));
        });
    }
}
