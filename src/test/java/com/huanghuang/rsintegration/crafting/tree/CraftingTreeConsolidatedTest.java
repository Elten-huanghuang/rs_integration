package com.huanghuang.rsintegration.crafting.tree;
import com.huanghuang.rsintegration.client.recipe.RecipeBrowserSlowCallDiagnostics;

import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.crafting.plan.PlanResponse;
import com.huanghuang.rsintegration.crafting.plan.PlanResponsePacket;
import com.huanghuang.rsintegration.crafting.plan.PlanStep;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingTreeConsolidatedTest {
    @Nested
    class PlanTreeReferenceNodeTest extends BootstrapTest {
        @Test
        void packetRejectsSelfForwardAndOutOfRangeTraceReferences() {
            var item = new ItemStack(Items.IRON_INGOT);
            for (int source : List.of(0, 1, 99)) {
                var step = new PlanStep(ResourceLocation.parse("test:bad"), item, 1, List.of()).withTraceInputs(
                        List.of(new PlanStep.TraceInput(item, 1, DemandRole.CONSUMED, source)));
                var response = new PlanResponse(false, "", item, List.of(step, step), Map.of(), List.of(),
                        step.recipeId().toString());
                var payload = PlanResponsePacket.encodePayload(response, 1);
                assertThrows(DecoderException.class, () -> PlanResponsePacket.decodePayload(payload));
            }
        }

        @Test
        void missingPreviewWithoutGraphKeepsGroupedSlotsAndShortagesAfterRoundTrip() {
            var eye = new ItemStack(Items.ENDER_EYE);
            var flower = new ItemStack(Items.CHORUS_FLOWER);
            var base = new ItemStack(Items.COMPASS);
            var terminal = new PlanStep(ResourceLocation.parse("test:magnet_upgrade"),
                    new ItemStack(Items.RECOVERY_COMPASS), 1,
                    List.of(eye, flower, eye, flower, base, flower, eye, flower, eye));
            var materials = Map.of(IngredientKey.of(eye), new PlanResponse.Availability(4, 1),
                    IngredientKey.of(flower), new PlanResponse.Availability(4, 4),
                    IngredientKey.of(base), new PlanResponse.Availability(1, 0));
            var response = new PlanResponse(false, "", terminal.output(), List.of(terminal), materials,
                    List.of(), terminal.recipeId().toString(), List.of(), 1, PlanOutcome.MISSING_INPUTS, List.of());
            var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 7)).plan();
            assertNull(decoded.graph());
            var tree = PlanTreeModel.from(decoded);
            assertEquals(3, tree.root.children.size());
            assertEquals(4, tree.findByKey(IngredientKey.of(eye)).amount);
            assertEquals(3, tree.findByKey(IngredientKey.of(eye)).missingCount);
            assertEquals(4, tree.findByKey(IngredientKey.of(flower)).amount);
            assertEquals(0, tree.findByKey(IngredientKey.of(flower)).missingCount);
            assertEquals(1, tree.findByKey(IngredientKey.of(base)).missingCount);
        }

        @Test
        void budgetTraceWithoutSourceDoesNotInventAProducerAfterRoundTrip() {
            var ingot = new ItemStack(Items.IRON_INGOT);
            var producer = new PlanStep(ResourceLocation.parse("test:possible"), ingot, 1, List.of());
            var terminal = new PlanStep(ResourceLocation.parse("test:target"), new ItemStack(Items.DIAMOND),
                    1, List.of(ingot));
            var response = new PlanResponse(false, "", terminal.output(), List.of(producer, terminal),
                    Map.of(), List.of(), terminal.recipeId().toString(), List.of(), 1, PlanOutcome.BUDGET_EXHAUSTED, List.of());
            var decoded = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(response, 7)).plan();
            assertNull(decoded.graph());
            assertEquals(2, decoded.steps().size());
            assertEquals(PlanOutcome.BUDGET_EXHAUSTED, decoded.outcome());
            assertNull(PlanTreeModel.from(decoded).root.children.get(0).step);
        }

        @Test
        void sharedProducerIsExpandedOnceAndMarkedAsReferenceEverywhereElse() {
            ResourceLocation targetRecipe = new ResourceLocation("test", "target");
            ItemStack target = new ItemStack(Items.DIAMOND);
            ItemStack iron = new ItemStack(Items.IRON_INGOT);
            ItemStack gold = new ItemStack(Items.GOLD_INGOT);

            // 根配方同时吃铁锭和金锭，而金锭又需要铁锭 → 铁锭这个生产步骤被两个消费者引用。
            PlanStep ironStep = new PlanStep(new ResourceLocation("test", "iron_ingot"), iron, 1,
                    List.of(new ItemStack(Items.IRON_ORE)));
            PlanStep goldStep = new PlanStep(new ResourceLocation("test", "gold_ingot"), gold, 1,
                    List.of(iron)).withTraceInputs(List.of(new PlanStep.TraceInput(iron, 1, DemandRole.CONSUMED, 0)));
            PlanStep targetStep = new PlanStep(targetRecipe, target, 1, List.of(iron, gold)).withTraceInputs(List.of(
                    new PlanStep.TraceInput(iron, 1, DemandRole.CONSUMED, 0),
                    new PlanStep.TraceInput(gold, 1, DemandRole.CONSUMED, 1)));

            PlanResponse plan = new PlanResponse(true, "", target,
                    List.of(ironStep, goldStep, targetStep), Map.of(), List.of(),
                    targetRecipe.toString(), null, null, 0, 0, 0, List.of(), 1);

            PlanTreeNode root = PlanTreeModel.from(plan).root;
            List<PlanTreeNode> ironNodes = new ArrayList<>();
            collectByKey(root, IngredientKey.of(iron), ironNodes);

            assertEquals(2, ironNodes.size(), "铁锭应在根下和金锭下各出现一次");
            List<PlanTreeNode> expanded = ironNodes.stream()
                    .filter(node -> !node.children.isEmpty())
                    .toList();
            assertEquals(1, expanded.size(), "共享产出只允许展开一次成本");
            assertFalse(expanded.get(0).referenceOnly, "展开成本的那一处不是引用节点");

            PlanTreeNode reference = ironNodes.stream()
                    .filter(node -> node.children.isEmpty())
                    .findFirst()
                    .orElseThrow();
            assertTrue(reference.referenceOnly, "没有子节点的同批产出必须标成引用");
            assertNotNull(reference.step, "引用节点仍带步骤，点击可以改配方偏好");
            assertEquals(1, reference.amount, "引用节点上的数量是这条边的消耗量");
        }

        @Test
        void uniqueProducersAndRawLeavesAreNotMarkedAsReferences() {
            ResourceLocation targetRecipe = new ResourceLocation("test", "target");
            ItemStack target = new ItemStack(Items.DIAMOND);
            ItemStack iron = new ItemStack(Items.IRON_INGOT);

            PlanStep ironStep = new PlanStep(new ResourceLocation("test", "iron_ingot"), iron, 1,
                    List.of(new ItemStack(Items.IRON_ORE)));
            PlanStep targetStep = new PlanStep(targetRecipe, target, 1, List.of(iron)).withTraceInputs(List.of(
                    new PlanStep.TraceInput(iron, 1, DemandRole.CONSUMED, 0)));

            PlanResponse plan = new PlanResponse(true, "", target,
                    List.of(ironStep, targetStep), Map.of(), List.of(),
                    targetRecipe.toString(), null, null, 0, 0, 0, List.of(), 1);

            PlanTreeNode root = PlanTreeModel.from(plan).root;
            List<PlanTreeNode> all = new ArrayList<>();
            collectAll(root, all);

            assertFalse(all.isEmpty());
            for (PlanTreeNode node : all) {
                assertFalse(node.referenceOnly, "只出现一次的生产步骤与原料叶节点都不是引用节点");
            }
        }

        private static void collectByKey(PlanTreeNode node, IngredientKey key, List<PlanTreeNode> out) {
            if (key.equals(node.key)) out.add(node);
            for (PlanTreeNode child : node.children) {
                collectByKey(child, key, out);
            }
        }

        private static void collectAll(PlanTreeNode node, List<PlanTreeNode> out) {
            out.add(node);
            for (PlanTreeNode child : node.children) {
                collectAll(child, out);
            }
        }
    }

    @Nested
    class RecipeBrowserSlowCallDiagnosticsTest {

        @BeforeEach
        @AfterEach
        void resetDiagnostics() {
            RecipeBrowserSlowCallDiagnostics.reset();
        }

        @Test
        void suppressesDuplicateKeysAndCountsThem() {
            assertTrue(RecipeBrowserSlowCallDiagnostics.recordKey("JEI\0layout\0recipe\0class"));
            assertFalse(RecipeBrowserSlowCallDiagnostics.recordKey("JEI\0layout\0recipe\0class"));

            assertEquals(1, RecipeBrowserSlowCallDiagnostics.loggedKeyCount());
            assertEquals(1L, RecipeBrowserSlowCallDiagnostics.suppressedCount());
        }

        @Test
        void keepsOnlyTheConfiguredNumberOfUniqueKeys() {
            for (int i = 0; i < RecipeBrowserSlowCallDiagnostics.MAX_LOGGED_KEYS; i++) {
                assertTrue(RecipeBrowserSlowCallDiagnostics.recordKey("key-" + i));
            }

            assertFalse(RecipeBrowserSlowCallDiagnostics.recordKey("one-key-too-many"));
            assertFalse(RecipeBrowserSlowCallDiagnostics.recordKey("one-key-too-many"));
            assertEquals(RecipeBrowserSlowCallDiagnostics.MAX_LOGGED_KEYS,
                    RecipeBrowserSlowCallDiagnostics.loggedKeyCount());
            assertEquals(2L, RecipeBrowserSlowCallDiagnostics.suppressedCount());
        }

        @Test
        void resetClearsKeysSuppressedCountAndSummary() {
            RecipeBrowserSlowCallDiagnostics.recordKey("a");
            RecipeBrowserSlowCallDiagnostics.recordKey("a");
            RecipeBrowserSlowCallDiagnostics.reset();

            assertEquals(0, RecipeBrowserSlowCallDiagnostics.loggedKeyCount());
            assertEquals(0L, RecipeBrowserSlowCallDiagnostics.suppressedCount());
            assertTrue(RecipeBrowserSlowCallDiagnostics.summary().contains("browserSlow=0"));
        }
    }

    @Nested
    class RecipePreviewRendererRoutingTest {

        @Test
        void syntheticFluidContainerRecipesUseTheCatalogRoute() {
            assertTrue(RecipePreviewRenderer.isFluidContainerRecipe(new ResourceLocation(
                    "rs_integration",
                    "fluid_container/drain/3ad7099e97567c269eda68014fe3162a56a31023ce6523eab8689cd4f3ff34be")));
            assertTrue(RecipePreviewRenderer.isFluidContainerRecipe(new ResourceLocation(
                    "rs_integration", "fluid_container/fill/abc")));
            assertFalse(RecipePreviewRenderer.isFluidContainerRecipe(
                    new ResourceLocation("minecraft", "crystal_matrix_ingot")));
        }
    }

    @Nested
    class SelectedPathTest extends BootstrapTest {
        private static final ResourceLocation FIRST = new ResourceLocation("test", "first");
        private static final ResourceLocation SECOND = new ResourceLocation("test", "second");

        @Test
        void failedPreviewCanRestoreThePreviouslyExplicitBranch() {
            IngredientKey key = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
            SelectedPath path = new SelectedPath();
            path.selectBranch(key, 0, FIRST);
            SelectedPath.BranchSnapshot previous = path.snapshotBranch(key);

            path.selectBranch(key, 1, SECOND);
            path.restoreBranch(key, previous);

            assertEquals(FIRST, path.selectedRecipe(key));
            assertEquals(FIRST, path.exportSelections().get(key));
        }

        @Test
        void failedPreviewDoesNotTurnAServerDefaultIntoAnExplicitPreference() {
            IngredientKey key = IngredientKey.of(new ItemStack(Items.IRON_INGOT));
            SelectedPath path = new SelectedPath();
            SelectedPath.BranchSnapshot previous = path.snapshotBranch(key);

            path.selectBranch(key, 1, SECOND);
            path.restoreBranch(key, previous);

            assertFalse(path.isSelected(key));
            assertNull(path.selectedRecipe(key));
        }

        @Test
        void serverPreviewKeepsTheConstraintsUsedToRequestItWhenDisplayNbtChanges() {
            ItemStack previous = new ItemStack(Items.NETHERITE_SWORD);
            IngredientKey selectedKey = IngredientKey.of(previous);
            SelectedPath path = new SelectedPath();
            path.bindTree(tree(previous));
            path.selectBranch(selectedKey, 1, SECOND);

            ItemStack refreshed = previous.copy();
            refreshed.getOrCreateTag().putBoolean("Unbreakable", true);
            path.bindTree(tree(refreshed));

            assertEquals(SECOND, path.exportSelections().get(selectedKey),
                    "确认必须保留这次预览请求使用的配方约束，不能因展示 NBT 改变变成 forced=0");
        }

        @Test
        void serverPreviewAcknowledgesTheSelectedRouteInsteadOfLeavingAnUnpreviewedDraft() {
            ItemStack stack = new ItemStack(Items.NETHERITE_SWORD);
            IngredientKey key = IngredientKey.of(stack);
            SelectedPath path = new SelectedPath();
            path.bindTree(tree(stack));
            path.selectBranch(key, 1, SECOND);
            assertTrue(path.isDirty());

            path.bindTree(tree(stack));

            assertFalse(path.isDirty(), "服务端已经返回这条路线后，确认应复用该预览凭据");
            assertEquals(SECOND, path.exportSelections().get(key));
        }

        private static PlanTreeModel tree(ItemStack stack) {
            return new PlanTreeModel(new PlanTreeNode(IngredientKey.of(stack), stack, 1, 0, null));
        }
    }

}
