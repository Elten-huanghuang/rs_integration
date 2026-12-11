package com.huanghuang.rsintegration.crafting.plan.client;
import com.huanghuang.rsintegration.crafting.ui.PlanFlatEditBox;
import com.huanghuang.rsintegration.crafting.ui.PlanWorkspaceLayout;

import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.PlanGraphView;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnosticCode;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.PlanUiConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.lwjgl.glfw.GLFW;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingPlanConsolidatedTest2 {
    @Nested
    class PlanFlatEditBoxTest extends BootstrapTest {
        @Test
        void clickingHorizontallyScrolledTextUsesTheDrawnSubstring() {
            Font font = monospaceFont();
            var box = new PlanFlatEditBox(font, 10, 20, 15, 10, Component.empty());
            var graphics = mock(GuiGraphics.class);
            box.setValue("abcdefghijk");
            box.renderWidget(graphics, 0, 0, 0);
            verify(graphics).drawString(eq(font), eq("ijk"), eq(10), eq(20), anyInt(), eq(false));

            box.onClick(15, 20);
            assertEquals(9, box.getCursorPosition());
            box.insertText("X");
            assertEquals("abcdefghiXjk", box.getValue());
        }

        @Test
        void repeatedLettersHighlightTheSelectedOccurrenceToTheRightOfTheCursor() {
            Font font = monospaceFont();
            var box = new PlanFlatEditBox(font, 10, 20, 30, 10, Component.empty());
            var graphics = mock(GuiGraphics.class);
            box.setValue("aaaa");
            box.setCursorPosition(2);
            box.setHighlightPos(4);
            box.setFocused(true);
            box.renderWidget(graphics, 0, 0, 0);
            verify(graphics).fill(eq(20), eq(19), eq(30), eq(29), anyInt());
        }

        private static Font monospaceFont() {
            Font font = mock(Font.class);
            when(font.width(anyString())).thenAnswer(call -> call.<String>getArgument(0).length() * 5);
            when(font.plainSubstrByWidth(anyString(), anyInt())).thenAnswer(call -> {
                String text = call.getArgument(0);
                return text.substring(0, Math.min(text.length(), call.<Integer>getArgument(1) / 5));
            });
            when(font.plainSubstrByWidth(anyString(), anyInt(), anyBoolean())).thenAnswer(call -> {
                String text = call.getArgument(0);
                int length = Math.min(text.length(), call.<Integer>getArgument(1) / 5);
                return call.<Boolean>getArgument(2) ? text.substring(text.length() - length) : text.substring(0, length);
            });
            return font;
        }
    }

    @Nested
    class PlanOutcomeAndDiagnosticTest extends BootstrapTest {

        @Test
        void unfinishedPreviewDoesNotReportZeroShortagesInEitherTitle() {
            for (boolean compact : List.of(false, true)) {
                for (PlanOutcome outcome : List.of(PlanOutcome.BUDGET_EXHAUSTED, PlanOutcome.UNSUPPORTED_SEMANTICS)) {
                    var label = PlanDetailsPanel.shortageTitle(outcome, false, 0, compact);
                    assertEquals("rsi.plan.details.no_draft_gaps", ((TranslatableContents) label.getContents()).getKey());
                    var gaps = PlanDetailsPanel.shortageTitle(outcome, false, 3, compact);
                    assertEquals("rsi.plan.details.draft_gaps", ((TranslatableContents) gaps.getContents()).getKey());
                }
                var actual = PlanDetailsPanel.shortageTitle(PlanOutcome.MISSING_INPUTS, false, 3, compact);
                assertEquals(3, ((TranslatableContents) actual.getContents()).getArgs()[0]);
            }
        }

        @Test
        void legacyPlanInfersMaterialShortageOutcome() {
            IngredientKey iron = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
            PlanResponse plan = new PlanResponse(false, "target", new ItemStack(Items.DIAMOND),
                    List.of(), Map.of(iron, new PlanResponse.Availability(4, 1)),
                    List.of(), "test:recipe");

            assertEquals(PlanOutcome.MISSING_INPUTS, plan.outcome());
            assertTrue(plan.diagnostics().isEmpty());
        }

        @Test
        void packetRoundTripPreservesOutcomeAndStructuredDiagnostic() {
            IntegrationDiagnostic diagnostic = IntegrationDiagnostic.error(
                    IntegrationDiagnosticCode.COMPLEXITY_LIMIT);
            PlanResponse plan = new PlanResponse(false, "", ItemStack.EMPTY,
                    List.of(), Map.of(), List.of(), "", List.of(), 1,
                    PlanOutcome.BUDGET_EXHAUSTED, List.of(diagnostic));

            PlanResponse decoded = PlanResponsePacket.decodePayload(
                    PlanResponsePacket.encodePayload(plan, 41L)).plan();

            assertEquals(PlanOutcome.BUDGET_EXHAUSTED, decoded.outcome());
            assertEquals(List.of(diagnostic), decoded.diagnostics());
        }

    }

    @Nested
    class PlanTreeMouseGestureTest {
        private final Object node = new Object();
        private final PlanTreeMouseGesture<Object> gesture = new PlanTreeMouseGesture<>();

        @Test
        void clicksOnlyReturnTheNodeWhenTheGestureRemainsAClick() {
            assertTrue(gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node));
            assertTrue(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_RIGHT));
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node));
            assertFalse(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_RIGHT));

            assertTrue(gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));
            assertSame(node, gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));
            assertFalse(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(22, 32, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertSame(node, gesture.release(22, 32, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(24, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertSame(node, gesture.release(24, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));
        }

        @Test
        void crossingTheThresholdPansFromThePressAndBlankCanvasCanPan() {
            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node);
            gesture.drag(22, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT);
            assertEquals(new PlanTreeMouseGesture.PanDelta(5, 0),
                    gesture.drag(25, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
            assertEquals(new PlanTreeMouseGesture.PanDelta(3, -2),
                    gesture.drag(28, 28, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
            gesture.cancel();

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertEquals(new PlanTreeMouseGesture.PanDelta(3, 3),
                    gesture.drag(23, 33, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertNull(gesture.release(23, 33, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            gesture.drag(26, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
            assertEquals(new PlanTreeMouseGesture.PanDelta(-6, 0),
                    gesture.drag(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, null);
            assertEquals(new PlanTreeMouseGesture.PanDelta(10, -10),
                    gesture.drag(30, 20, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertNull(gesture.release(30, 20, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, null));
        }

        @Test
        void unrelatedButtonsAndInvalidReleaseTargetsDoNotTriggerActions() {
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(100, 100, GLFW.GLFW_MOUSE_BUTTON_RIGHT));
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(100, 100, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertFalse(gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_LEFT, node));
            assertFalse(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_LEFT));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(100, 100, GLFW.GLFW_MOUSE_BUTTON_LEFT));
            assertNull(gesture.release(100, 100, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node));
            assertTrue(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertSame(node, gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertNull(gesture.release(21, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, new Object()));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertNull(gesture.release(20, 35, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, null));
        }

        @Test
        void cancelAndNewPressResetTheActiveDrag() {
            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            gesture.drag(30, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
            gesture.cancel();
            assertFalse(gesture.captures(GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertEquals(new PlanTreeMouseGesture.PanDelta(0, 0),
                    gesture.drag(40, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE));
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));

            gesture.begin(20, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            gesture.drag(40, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
            gesture.begin(40, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node);
            assertSame(node, gesture.release(40, 30, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, node));
        }
    }

    @Nested
    class PlanUiConfigTest {
        @AfterEach
        void unload() {
            PlanUiConfig.SPEC.setConfig(null);
            RSIntegrationConfig.CLIENT_SPEC.setConfig(null);
        }

        private static void enableCustomTheme() {
            CommentedConfig client = CommentedConfig.inMemory();
            client.set("craftingUi.theme", "CUSTOM");
            RSIntegrationConfig.CLIENT_SPEC.correct(client);
            RSIntegrationConfig.CLIENT_SPEC.setConfig(client);
        }

        @Test
        void rgbIsOpaqueAndArgbPreservesTransparency() {
            assertEquals(0xFF123456, PlanUiConfig.parseColor("#123456", 0));
            assertEquals(0x80123456, PlanUiConfig.parseColor("#80123456", 0));
            assertEquals(0x00123456, PlanUiConfig.parseColor("#00123456", 0));
            assertEquals(123, PlanUiConfig.parseColor("not-a-color", 123));
            assertFalse(PlanUiConfig.isColor("#12345"));
            assertFalse(PlanUiConfig.isColor("#GG1234"));
        }

        @Test
        void reloadingThemeUpdatesColorsAndLayoutWithoutRestarting() {
            enableCustomTheme();
            CommentedConfig first = CommentedConfig.inMemory();
            first.set("colors.accent", "#336699");
            first.set("layout.panelWidth", 280);
            PlanUiConfig.SPEC.setConfig(first);
            assertEquals(0xFF336699, PlanUiConfig.Color.ACCENT.value());
            assertEquals(280, PlanUiConfig.panelWidth());

            CommentedConfig second = CommentedConfig.inMemory();
            second.set("colors.accent", "#80ABCDEF");
            second.set("layout.panelWidth", 320);
            PlanUiConfig.SPEC.setConfig(second);
            assertEquals(0x80ABCDEF, PlanUiConfig.Color.ACCENT.value());
            assertEquals(320, PlanUiConfig.panelWidth());
        }

        @Test
        void invalidConfigurationIsCorrectedToUsableDefaults() {
            enableCustomTheme();
            CommentedConfig values = CommentedConfig.inMemory();
            values.set("colors.text", "broken");
            values.set("layout.listRowHeight", -1);
            PlanUiConfig.SPEC.setConfig(values);
            assertEquals(0xFFE5EEE8, PlanUiConfig.Color.TEXT.value());
            assertTrue(PlanUiConfig.rowHeight() >= 22);
        }
    }

    @Nested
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
        }
    }


    @Nested
    class PlanMaterialTableSourceTest extends BootstrapTest {
        @Test
        void partialTraceIncludesKnownInputsEvenWhenTheDisplayCannotLinkTheirProducer() {
            ItemStack target = new ItemStack(Items.DIAMOND);
            var first = new PlanStep(new ResourceLocation("test", "iron"), new ItemStack(Items.IRON_INGOT),
                    3, List.of(new ItemStack(Items.REDSTONE, 2)));
            var unknownParent = new PlanStep(new ResourceLocation("test", "target"), target, 1, List.of(new ItemStack(Items.GOLD_INGOT)));
            var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(), Map.of(), target,
                    List.of(first, unknownParent), 1, null, true);
            assertFalse(bill.feasible());
            var raw = bill.materials().get(IngredientKey.of(new ItemStack(Items.REDSTONE)));
            assertEquals(new PlanResponse.Availability(6, 0, 0), raw);
            assertEquals("unconfirmed_source", PlanMaterialTable.materialSourceKey(raw, false));
        }

        @Test
        void aDisplayHintWithMatchingStockIsStillNotAnAllocation() {
            ItemStack wheat = new ItemStack(Items.WHEAT);
            var root = new PlanGraphView.RootView(wheat, 4, 4, List.of());
            var graph = new PlanGraphView(1, List.of(), List.of(), List.of(root), List.of(), List.of());
            var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.WHEAT, 4L),
                    Map.of(StackKey.of(wheat, true), 4L), wheat, List.of(), 1, graph, false);
            assertFalse(bill.feasible());
            var row = bill.materials().get(IngredientKey.of(wheat));
            assertEquals(new PlanResponse.Availability(4, 4, 4), row);
            assertEquals("missing_source", PlanMaterialTable.materialSourceKey(row, true));
            assertEquals("unconfirmed_source", PlanMaterialTable.materialSourceKey(
                    new PlanResponse.Availability(4, 4, 0), true));
        }
    }
}
