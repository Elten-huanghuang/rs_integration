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
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.PlanInventoryUpdatePacket;
import com.huanghuang.rsintegration.crafting.plan.PreviewInventoryModel;
import com.huanghuang.rsintegration.crafting.plan.client.PlanMaterialTableModel.Cell;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeLayout;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeNode;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeRenderer;
import com.huanghuang.rsintegration.crafting.tree.RecipePreviewRenderer;
import com.huanghuang.rsintegration.crafting.tree.SelectedPath;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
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
            assertSame(node, gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node));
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
            assertNull(gesture.release(20, 30, GLFW.GLFW_MOUSE_BUTTON_RIGHT, node));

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

        @Test
        void incrementalInventoryUpdateMatchesFreshColdRebuild() {
            Fixture fixture = richFixture();
            PlanMaterialTable incremental = table("bench", null);
            incremental.update(fixture.plan, fixture.root);
            assertEquals(coldSnapshot(fixture.plan, fixture.root, "bench"), snapshot(incremental));

            long[] neededChoices = {0L, 1L, 4L};
            long[] availableChoices = {0L, 1L, 2L, 6L};
            long[] missingChoices = {0L, 0L, 1L, 3L};
            Random random = new Random(20261214L);
            for (int round = 0; round < 80; round++) {
                Set<IngredientKey> changed = new LinkedHashSet<>();
                int picks = 1 + random.nextInt(fixture.keys.size());
                for (int i = 0; i < picks; i++) {
                    IngredientKey key = fixture.keys.get(random.nextInt(fixture.keys.size()));
                    changed.add(key);
                    long needed = neededChoices[random.nextInt(neededChoices.length)];
                    long available = availableChoices[random.nextInt(availableChoices.length)];
                    long missing = missingChoices[random.nextInt(missingChoices.length)];
                    fixture.plan.materials().put(key, new PlanResponse.Availability(needed, available, missing));
                }
                syncTree(fixture.root, fixture.plan);
                incremental.updateInventory(fixture.plan, fixture.root, changed);
                assertEquals(coldSnapshot(fixture.plan, fixture.root, "bench"),
                        snapshot(incremental), "round " + round);
            }
        }

        @Test
        void multiLevelCraftPropagationMidShortageAndBlockedOrdering() {
            ItemStack rootStack = new ItemStack(Items.IRON_BLOCK);
            ItemStack midStack = new ItemStack(Items.IRON_INGOT);
            ItemStack leafStack = new ItemStack(Items.IRON_ORE);
            ItemStack blockedStack = new ItemStack(Items.GOLD_INGOT);
            ItemStack readyStack = new ItemStack(Items.COPPER_INGOT);
            IngredientKey rootKey = IngredientKey.of(rootStack);
            IngredientKey midKey = IngredientKey.of(midStack);
            IngredientKey leafKey = IngredientKey.of(leafStack);
            IngredientKey blockedKey = IngredientKey.of(blockedStack);
            IngredientKey readyKey = IngredientKey.of(readyStack);

            Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
            materials.put(rootKey, new PlanResponse.Availability(1L, 0L, 0L));
            materials.put(midKey, new PlanResponse.Availability(9L, 0L, 0L));
            materials.put(leafKey, new PlanResponse.Availability(9L, 9L, 0L));
            materials.put(blockedKey, new PlanResponse.Availability(1L, 1L, 0L));
            materials.put(readyKey, new PlanResponse.Availability(1L, 1L, 0L));

            PlanStep rootStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "root_block"), rootStack, 1L, List.of(midStack));
            PlanStep midStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "mid_ingot"), midStack, 9L, List.of(leafStack));
            PlanStep blockedStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "blocked_gold"), blockedStack, 1L, List.of());
            PlanStep readyStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "ready_copper"), readyStack, 1L, List.of());

            PlanTreeNode root = new PlanTreeNode(rootKey, rootStack, 1L, 0, rootStep, 1);
            PlanTreeNode mid = new PlanTreeNode(midKey, midStack, 9L, 1, midStep, 2);
            PlanTreeNode leaf = new PlanTreeNode(leafKey, leafStack, 9L, 2, null);
            mid.children.add(leaf);
            PlanTreeNode blocked = new PlanTreeNode(blockedKey, blockedStack, 1L, 1, blockedStep, 3);
            blocked.prerequisiteBlocked = true;
            PlanTreeNode ready = new PlanTreeNode(readyKey, readyStack, 1L, 1, readyStep, 4);
            root.children.add(mid);
            root.children.add(blocked);
            root.children.add(ready);

            PlanResponse plan = new PlanResponse(true, "block", rootStack.copy(),
                    List.of(readyStep, blockedStep, midStep, rootStep), materials, List.of(), "test:root_block");
            syncTree(root, plan);
            PlanMaterialTable table = table("bench", null);
            table.update(plan, root);
            assertEquals(coldSnapshot(plan, root, "bench"), snapshot(table));
            // 初始：root 因 blocked 子节点而 missingChild=true；排序为 root -> blocked -> ready -> mid（或按名）
            assertEquals(List.of(rootKey, blockedKey), table.model().craft().subList(0, 2).stream().map(Cell::key).toList());

            // 1) leaf 缺料 -> mid.missingChild 变 true，重排到 ready 之前
            materials.put(leafKey, new PlanResponse.Availability(9L, 0L, 9L));
            syncTree(root, plan);
            table.updateInventory(plan, root, List.of(leafKey));
            assertEquals(coldSnapshot(plan, root, "bench"), snapshot(table));
            assertTrue(craftCell(table, midKey).missingChild());
            assertEquals(List.of(rootKey, blockedKey, midKey, readyKey),
                    table.model().craft().stream().map(Cell::key).toList());

            // 2) 同次更新中 mid 自身缺料且 leaf 恢复 -> mid.missingChild 变 false，但 subtreeBad 仍 true
            materials.put(midKey, new PlanResponse.Availability(9L, 0L, 1L));
            materials.put(leafKey, new PlanResponse.Availability(9L, 9L, 0L));
            syncTree(root, plan);
            table.updateInventory(plan, root, List.of(midKey, leafKey));
            assertEquals(coldSnapshot(plan, root, "bench"), snapshot(table));
            assertFalse(craftCell(table, midKey).missingChild());
            assertTrue(craftCell(table, rootKey).missingChild());

            // 3) blocked 自身数量变化仍保持 blocked=true 且不影响父级 missingChild
            materials.put(blockedKey, new PlanResponse.Availability(1L, 5L, 0L));
            syncTree(root, plan);
            table.updateInventory(plan, root, List.of(blockedKey));
            assertEquals(coldSnapshot(plan, root, "bench"), snapshot(table));
            assertTrue(craftCell(table, blockedKey).blocked());
            assertTrue(craftCell(table, rootKey).missingChild());
        }

        @Test
        void inventoryViewAdoptionGuardsAndExplicitFullRebuild() {
            Fixture fixture = richFixture();
            PlanMaterialTable table = table("bench", null);
            table.update(fixture.plan, fixture.root);
            Object initialIndex = table.model().cachedIndexIdentity();

            // 1) 模拟 PlanInventoryClientState.view() 首包（新 PlanResponse 实例，0 变更）不应重建 TreeIndex
            PlanInventoryClientState clientState = new PlanInventoryClientState(10L, 11L, fixture.plan);
            List<PlanInventoryUpdatePacket.Entry> unchangedEntries = new ArrayList<>();
            int row = 0;
            for (PlanResponse.Availability av : fixture.plan.materials().values()) {
                unchangedEntries.add(new PlanInventoryUpdatePacket.Entry(row++, av.available(), av.missingCount()));
            }
            assertTrue(clientState.accept(new PlanInventoryUpdatePacket(10L, 11L, 1L, true,
                    PreviewInventoryModel.Status.READY, 0, 1, unchangedEntries)));
            assertTrue(clientState.changed().isEmpty());
            table.updateInventory(clientState.view(), fixture.root, clientState.changed());
            assertSame(initialIndex, table.model().cachedIndexIdentity());

            // 2) 后续增量包命中增量路径且复用同一 TreeIndex
            assertTrue(clientState.accept(new PlanInventoryUpdatePacket(10L, 11L, 2L, false,
                    PreviewInventoryModel.Status.MISSING, 0, 1,
                    List.of(new PlanInventoryUpdatePacket.Entry(0, 0L, 1L)))));
            syncTree(fixture.root, clientState.view());
            table.updateInventory(clientState.view(), fixture.root, clientState.changed());
            assertSame(initialIndex, table.model().cachedIndexIdentity());
            assertEquals(coldSnapshot(clientState.view(), fixture.root, "bench"), snapshot(table));

            // 3) changedKeys 为 null / 空 / 含 null / 未知键均安全
            table.updateInventory(clientState.view(), fixture.root, null);
            table.updateInventory(clientState.view(), fixture.root, List.of());
            assertSame(initialIndex, table.model().cachedIndexIdentity());

            table.updateInventory(clientState.view(), fixture.root, Collections.singletonList(null));
            assertNotSame(initialIndex, table.model().cachedIndexIdentity());
            Object afterNullFallback = table.model().cachedIndexIdentity();

            IngredientKey unknown = IngredientKey.of(new ItemStack(Items.DIAMOND));
            table.updateInventory(clientState.view(), fixture.root, List.of(unknown));
            assertNotSame(afterNullFallback, table.model().cachedIndexIdentity());

            // 4) 等大小换键（删旧增新，size 不变）仍能识别并回退完整重建
            Fixture swapFixture = richFixture();
            PlanMaterialTable swapTable = table("bench", null);
            swapTable.update(swapFixture.plan, swapFixture.root);
            IngredientKey removed = swapFixture.keys.get(0);
            IngredientKey added = IngredientKey.of(new ItemStack(Items.EMERALD));
            swapFixture.plan.materials().remove(removed);
            swapFixture.plan.materials().put(added, new PlanResponse.Availability(1L, 0L, 1L));
            syncTree(swapFixture.root, swapFixture.plan);
            swapTable.updateInventory(swapFixture.plan, swapFixture.root, List.of(added));
            assertEquals(coldSnapshot(swapFixture.plan, swapFixture.root, "bench"), snapshot(swapTable));

            // 5) root == null 与 root 切换
            PlanMaterialTable nullRootTable = table("bench", null);
            nullRootTable.update(fixture.plan, null);
            assertTrue(nullRootTable.model().craft().isEmpty());
            nullRootTable.updateInventory(fixture.plan, null, List.of(fixture.keys.get(0)));
            assertEquals(coldSnapshot(fixture.plan, null, "bench"), snapshot(nullRootTable));
            nullRootTable.updateInventory(fixture.plan, fixture.root, List.of(fixture.keys.get(0)));
            assertEquals(coldSnapshot(fixture.plan, fixture.root, "bench"), snapshot(nullRootTable));

            // 6) 显式 update(samePlan, sameRoot) 必须真正重建 TreeIndex（反映原地新增节点）
            PlanMaterialTable rebuildTable = table("bench", null);
            rebuildTable.update(fixture.plan, fixture.root);
            Object beforeExplicit = rebuildTable.model().cachedIndexIdentity();
            ItemStack extraOut = new ItemStack(Items.GOLD_BLOCK);
            PlanTreeNode extraCraft = new PlanTreeNode(IngredientKey.of(extraOut), extraOut, 1L, 1,
                    new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "extra_gold"), extraOut, 1L, List.of()), 99);
            fixture.root.children.add(extraCraft);
            rebuildTable.update(fixture.plan, fixture.root);
            assertNotSame(beforeExplicit, rebuildTable.model().cachedIndexIdentity());
            assertEquals(coldSnapshot(fixture.plan, fixture.root, "bench"), snapshot(rebuildTable));

            // 7) incomplete 计划（含 draftGaps 与 pendingRoots）正确回退且不复用完整缓存
            ItemStack gapItem = new ItemStack(Items.COAL);
            ItemStack pendingItem = new ItemStack(Items.REDSTONE);
            PlanGraphView draftGraph = new PlanGraphView(1, List.of(), List.of(),
                    List.of(
                            new PlanGraphView.RootView(gapItem, 2L, 2L, List.of()),
                            new PlanGraphView.RootView(pendingItem, 3L, 0L, List.of())),
                    List.of(), List.of());
            PlanResponse incompletePlan = PlanResponse.incomplete(ResourceLocation.fromNamespaceAndPath("test", "draft"),
                    new ItemStack(Items.DIAMOND), 1, null, null, null, null, null, draftGraph, Map.of(),
                    new IntegrationDiagnostic(IntegrationDiagnosticCode.COMPLEXITY_LIMIT,
                            IntegrationDiagnostic.Severity.WARNING, List.of("budget")));
            PlanMaterialTable draftTable = table("bench", null);
            draftTable.setFilter(PlanMaterialTable.Filter.MISSING);
            draftTable.update(incompletePlan, null);
            assertTrue(draftTable.model().incomplete());
            assertEquals(1, draftTable.model().missing().size());
            assertEquals(1, draftTable.model().stock().size());
            assertTrue(draftTable.model().stock().get(0).pendingRoot());
            draftTable.updateInventory(incompletePlan, null, List.of(IngredientKey.of(gapItem)));
            assertEquals(coldSnapshot(incompletePlan, null, "bench"), snapshot(draftTable));
        }

        @Test
        void cacheInvalidatesOnLocaleReloadPreviewChangeAndRefreshesSearch() {
            Fixture fixture = richFixture();
            AtomicReference<Object> localeToken = new AtomicReference<>("en_us");
            AtomicReference<String> stationName = new AtomicReference<>("bench_v1");
            PlanMaterialTable table = new PlanMaterialTable(null, key -> { }, (stack, amount) -> { }, () -> { },
                    localeToken::get);
            RecipePreviewRenderer preview1 = mock(RecipePreviewRenderer.class);
            when(preview1.workstationName(any())).thenAnswer(inv -> Optional.of(Component.literal(stationName.get())));
            table.setRecipePreview(preview1);
            table.update(fixture.plan, fixture.root);
            assertEquals("bench_v1", table.model().craft().get(0).machineLabel());

            // 1) 切换语言/资源重载令牌后，即使无库存变更，读取过滤视图也会刷新工作站标签与缓存
            stationName.set("bench_zh");
            localeToken.set("zh_cn");
            assertEquals("bench_zh", table.filteredCraft().get(0).machineLabel());

            // 2) 替换 RecipePreviewRenderer 后，下次 updateInventory 失效并刷新工作站标签
            RecipePreviewRenderer preview2 = mock(RecipePreviewRenderer.class);
            when(preview2.workstationName(any())).thenReturn(Optional.of(Component.literal("bench_v2")));
            table.setRecipePreview(preview2);
            table.updateInventory(fixture.plan, fixture.root, List.of());
            assertEquals("bench_v2", table.model().craft().get(0).machineLabel());

            // 3) 搜索过滤在 updateInventory 跨分区移动后自动刷新
            IngredientKey oreKey = fixture.keys.get(0);
            table.search("iron");
            int missingBefore = table.filteredMissing().size();
            fixture.plan.materials().put(oreKey, new PlanResponse.Availability(4L, 0L, 4L));
            syncTree(fixture.root, fixture.plan);
            table.updateInventory(fixture.plan, fixture.root, List.of(oreKey));
            assertEquals(missingBefore + 1, table.filteredMissing().size());
            assertTrue(table.filteredMissing().stream().anyMatch(c -> c.key().equals(oreKey) && c.missing() == 4L));
        }

        @Test
        void shortageTrackerMatchesBookmarkListAcrossUpdatesAndTransitions() {
            IngredientKey iron = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
            IngredientKey coal = IngredientKey.of(new ItemStack(Items.COAL));
            IngredientKey air = IngredientKey.of(new ItemStack(Items.AIR));
            Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
            materials.put(iron, new PlanResponse.Availability(4L, 4L, 0L));
            materials.put(coal, new PlanResponse.Availability(2L, 2L, 0L));
            materials.put(air, new PlanResponse.Availability(1L, 1L, 0L));

            // 1) 无文本诊断（常见图计划）路径：全程 O(|changed|) 与 MissingMaterialBookmarkList 一致
            PlanResponse graphLike = new PlanResponse(true, "target", new ItemStack(Items.IRON_BLOCK),
                    List.of(), materials, List.of(), "test:target");
            var tracker = new PlanDetailsPanel.ShortageTracker();
            tracker.rebuild(graphLike, 1);
            assertShortageMatches(tracker, graphLike, 1);

            // 仅现货微调（未缺料）
            materials.put(iron, new PlanResponse.Availability(4L, 6L, 0L));
            tracker.updateInventory(graphLike, 1, List.of(iron));
            assertShortageMatches(tracker, graphLike, 1);

            // 非可收藏项（AIR）缺料：计数 +1 但 hasBookmarkableShortage 仍 false
            materials.put(air, new PlanResponse.Availability(1L, 0L, 1L));
            tracker.updateInventory(graphLike, 1, List.of(air, air));
            assertShortageMatches(tracker, graphLike, 1);
            assertFalse(tracker.hasBookmarkableShortage());

            // 经 PlanInventoryClientState.view() 新引用切换 iron 缺料 -> hasBookmarkableShortage 变 true
            PlanResponse view = graphLike.withMaterialAvailability(materials);
            materials.put(iron, new PlanResponse.Availability(4L, 1L, 3L));
            tracker.updateInventory(view, 1, List.of(iron));
            assertShortageMatches(tracker, view, 1);
            assertTrue(tracker.hasBookmarkableShortage());

            // 缺料恢复
            materials.put(iron, new PlanResponse.Availability(4L, 4L, 0L));
            materials.put(air, new PlanResponse.Availability(1L, 1L, 0L));
            tracker.updateInventory(view, 1, List.of(iron, air));
            assertShortageMatches(tracker, view, 1);
            assertFalse(tracker.hasBookmarkableShortage());

            // 2) 带文本诊断 plan.missing() 的旧路径：切换缺料状态时准确同步
            Map<IngredientKey, PlanResponse.Availability> diagMaterials = new LinkedHashMap<>();
            diagMaterials.put(iron, new PlanResponse.Availability(4L, 0L, 4L));
            diagMaterials.put(coal, new PlanResponse.Availability(2L, 2L, 0L));
            PlanResponse withDiagnostics = new PlanResponse(false, "target", new ItemStack(Items.IRON_BLOCK),
                    List.of(), diagMaterials, List.of("minecraft:iron_ingot", "unmatched diagnostic"), "test:target");
            var diagTracker = new PlanDetailsPanel.ShortageTracker();
            diagTracker.rebuild(withDiagnostics, 0);
            assertShortageMatches(diagTracker, withDiagnostics, 0);

            diagMaterials.put(iron, new PlanResponse.Availability(4L, 2L, 2L));
            diagTracker.updateInventory(withDiagnostics, 0, List.of(iron));
            assertShortageMatches(diagTracker, withDiagnostics, 0);

            diagMaterials.put(iron, new PlanResponse.Availability(4L, 4L, 0L));
            diagTracker.updateInventory(withDiagnostics, 0, List.of(iron));
            assertShortageMatches(diagTracker, withDiagnostics, 0);
        }

        @Test
        void ingredientKeyCachedHashCodeMatchesCanonicalNbtAndIgnoresSourceMutation() {
            ItemStack a = new ItemStack(Items.IRON_SWORD);
            CompoundTag tagA = new CompoundTag();
            tagA.putInt("b", 2);
            tagA.putString("a", "alpha");
            a.setTag(tagA);

            ItemStack b = new ItemStack(Items.IRON_SWORD);
            CompoundTag tagB = new CompoundTag();
            tagB.putString("a", "alpha");
            tagB.putInt("b", 2);
            b.setTag(tagB);

            IngredientKey keyA = IngredientKey.of(a);
            IngredientKey keyB = IngredientKey.of(b);
            int hashBefore = keyA.hashCode();
            assertEquals(keyA, keyB);
            assertEquals(hashBefore, keyB.hashCode());

            // 构造后修改原始 ItemStack 的 NBT，不得破坏 IngredientKey 的相等性与缓存哈希
            tagA.putString("a", "mutated");
            tagA.putInt("c", 99);
            assertEquals(hashBefore, keyA.hashCode());
            assertEquals(keyB, keyA);

            // 空 CompoundTag 与 null tag 规范化一致
            ItemStack emptyTagStack = new ItemStack(Items.IRON_INGOT);
            emptyTagStack.setTag(new CompoundTag());
            IngredientKey emptyTagKey = IngredientKey.of(emptyTagStack);
            IngredientKey plainKey = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
            assertEquals(plainKey, emptyTagKey);
            assertEquals(plainKey.hashCode(), emptyTagKey.hashCode());
        }

        private record Fixture(PlanResponse plan, PlanTreeNode root, List<IngredientKey> keys) {}

        private Fixture richFixture() {
            ItemStack ore = new ItemStack(Items.IRON_ORE);
            ItemStack alternateOre = new ItemStack(Items.IRON_ORE);
            CompoundTag alternateTag = new CompoundTag();
            alternateTag.putString("probe_variant", "alternate");
            alternateOre.setTag(alternateTag);
            ItemStack ingot = new ItemStack(Items.IRON_INGOT);
            ItemStack block = new ItemStack(Items.IRON_BLOCK);
            ItemStack coal = new ItemStack(Items.COAL);
            ItemStack flint = new ItemStack(Items.FLINT);
            ItemStack nugget = new ItemStack(Items.IRON_NUGGET);

            IngredientKey oreKey = IngredientKey.of(ore);
            IngredientKey alternateOreKey = IngredientKey.of(alternateOre);
            IngredientKey ingotKey = IngredientKey.of(ingot);
            IngredientKey blockKey = IngredientKey.of(block);
            IngredientKey coalKey = IngredientKey.of(coal);
            IngredientKey flintKey = IngredientKey.of(flint);
            IngredientKey nuggetKey = IngredientKey.of(nugget);

            Map<IngredientKey, PlanResponse.Availability> materials = new LinkedHashMap<>();
            materials.put(oreKey, new PlanResponse.Availability(4L, 4L, 0L));
            materials.put(alternateOreKey, new PlanResponse.Availability(1L, 1L, 0L));
            materials.put(ingotKey, new PlanResponse.Availability(9L, 0L, 0L));
            materials.put(blockKey, new PlanResponse.Availability(1L, 0L, 0L));
            materials.put(coalKey, new PlanResponse.Availability(2L, 2L, 0L));
            materials.put(flintKey, new PlanResponse.Availability(1L, 1L, 0L));
            materials.put(nuggetKey, new PlanResponse.Availability(1L, 1L, 0L));

            PlanStep rootStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "block"), block, 1L, List.of(ingot));
            PlanStep smeltStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "smelt"), ingot, 9L, List.of(ore, coal),
                    List.of(ResourceLocation.fromNamespaceAndPath("test", "smelt"),
                            ResourceLocation.fromNamespaceAndPath("test", "blast")),
                    null, 1, true, 0, 0, List.of(), List.of(DemandRole.CONSUMED, DemandRole.FUEL), false, null);
            PlanStep nuggetStep = new PlanStep(ResourceLocation.fromNamespaceAndPath("test", "nugget"), nugget, 1L, List.of(flint));

            PlanTreeNode root = new PlanTreeNode(blockKey, block, 1L, 0, rootStep, 1);
            PlanTreeNode smelt = new PlanTreeNode(ingotKey, ingot, 9L, 1, smeltStep, 2);
            smelt.children.add(new PlanTreeNode(oreKey, ore, 4L, 2, null));
            smelt.children.add(new PlanTreeNode(coalKey, coal, 2L, 2, null, DemandRole.FUEL));
            PlanTreeNode smeltRef = new PlanTreeNode(ingotKey, ingot, 1L, 1, smeltStep, 2);
            smeltRef.referenceOnly = true;
            PlanTreeNode nuggetNode = new PlanTreeNode(nuggetKey, nugget, 1L, 1, nuggetStep, 3);
            nuggetNode.prerequisiteBlocked = true;
            nuggetNode.children.add(new PlanTreeNode(flintKey, flint, 1L, 2, null, DemandRole.CATALYST));

            root.children.add(smelt);
            root.children.add(smeltRef);
            root.children.add(nuggetNode);
            root.children.add(new PlanTreeNode(oreKey, ore, 1L, 1, null));
            root.children.add(new PlanTreeNode(alternateOreKey, alternateOre, 1L, 1, null));

            PlanResponse plan = new PlanResponse(true, "target", block.copy(),
                    List.of(nuggetStep, smeltStep, rootStep), materials, List.of(), "test:block");
            syncTree(root, plan);
            return new Fixture(plan, root, List.copyOf(materials.keySet()));
        }

        private PlanMaterialTable table(String station, AtomicReference<Object> locale) {
            PlanMaterialTable table = locale == null
                    ? new PlanMaterialTable(null, key -> { }, (stack, amount) -> { }, () -> { })
                    : new PlanMaterialTable(null, key -> { }, (stack, amount) -> { }, () -> { }, locale::get);
            RecipePreviewRenderer preview = mock(RecipePreviewRenderer.class);
            when(preview.workstationName(any())).thenReturn(Optional.of(Component.literal(station)));
            table.setRecipePreview(preview);
            return table;
        }

        private List<String> coldSnapshot(PlanResponse plan, PlanTreeNode root, String station) {
            PlanMaterialTable fresh = table(station, null);
            fresh.update(plan, root);
            return snapshot(fresh);
        }

        private static Cell craftCell(PlanMaterialTable table, IngredientKey key) {
            return table.model().craft().stream()
                    .filter(c -> c.key().equals(key))
                    .findFirst()
                    .orElseThrow();
        }

        private static void assertShortageMatches(PlanDetailsPanel.ShortageTracker tracker,
                                                  PlanResponse plan, int unitemizedCount) {
            var entries = MissingMaterialBookmarkList.textEntries(plan);
            boolean expectedBookmarkable = entries.stream().anyMatch(MissingMaterialBookmarkList.TextEntry::bookmarkable);
            assertEquals(expectedBookmarkable, tracker.hasBookmarkableShortage());
            assertEquals(entries.size() + unitemizedCount, tracker.shortageItemCount());
        }

        private static void syncTree(PlanTreeNode node, PlanResponse plan) {
            PlanResponse.Availability value = plan.materials().get(node.key);
            if (value != null) {
                node.available = value.available();
                node.needed = value.needed();
                node.missingCount = value.missingCount();
            }
            for (PlanTreeNode child : node.children) syncTree(child, plan);
        }

        private static List<String> snapshot(PlanMaterialTable table) {
            PlanMaterialTableModel model = table.model();
            List<String> rows = new ArrayList<>();
            appendRows(rows, "missing", model.missing());
            appendRows(rows, "craft", model.craft());
            appendRows(rows, "stock", model.stock());
            return rows;
        }

        private static void appendRows(List<String> out, String section, List<Cell> cells) {
            for (Cell cell : cells) {
                PlanTreeNode node = cell.node();
                IngredientKey key = cell.key();
                ItemStack stack = cell.stack();
                out.add(section
                        + "|kind=" + cell.kind()
                        + "|key=" + BuiltInRegistries.ITEM.getKey(key.item()) + "|" + key.stack(1).getTag()
                        + "|stack=" + BuiltInRegistries.ITEM.getKey(stack.getItem())
                        + ":" + stack.getCount() + "|" + stack.getTag()
                        + "|node=" + (node == null ? -1 : System.identityHashCode(node))
                        + "|qty=" + cell.needed()
                        + ":" + cell.available()
                        + ":" + cell.missing()
                        + ":" + cell.production()
                        + "|machine=" + cell.machineLabel()
                        + "|flags=" + cell.blocked()
                        + ":" + cell.missingChild()
                        + ":" + cell.hasAlt()
                        + ":" + cell.hasUpstreamAlt()
                        + ":" + cell.parallelWorkers()
                        + ":" + cell.role()
                        + ":" + cell.pendingRoot()
                        + ":" + cell.isRoot()
                        + "|name=" + cell.name());
            }
        }
    }
}
