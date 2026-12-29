package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.api.IntegrationResourceKey.ResourceKind;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.plan.IntegrationDiagnostic;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.fluid.token.FluidTokenItem;
import com.huanghuang.rsintegration.crafting.graph.*;
import com.huanghuang.rsintegration.crafting.matcher.IngredientMatcher;
import com.huanghuang.rsintegration.crafting.model.*;
import com.huanghuang.rsintegration.crafting.plan.*;
import com.huanghuang.rsintegration.crafting.plan.client.MissingMaterialBookmarkList;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.*;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.PatternCertifiedGraph;
import com.huanghuang.rsintegration.feature.pattern.PatternDemandGroups;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.feature.pattern.PatternPreviewBatch;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.mods.farmersdelight.CuttingBoardRecipeHandler;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import net.minecraftforge.common.crafting.CompoundIngredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import net.minecraftforge.fluids.FluidStack;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;

import java.util.*;
import java.util.stream.Collectors;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;

class PurePlanGraphAdapterTest extends BootstrapTest {
    private static ItemStack st(Item item) { return new ItemStack(item); }
    private static MaterialRef mat(ItemStack s) { return ImmutableRecipeGraphProjector.material(s, true); }
    private static MaterialRef mat(Item i) { return mat(st(i)); }
    private static StackKey key(Item i) { var k = MaterialKey.of(st(i)); return new StackKey(k.item(), k.tag()); }
    private static IngredientRef dem(Item i, long c) { return new IngredientRef(List.of(mat(i)), c); }
    private static IngredientRef cat(Item i) { return new IngredientRef(List.of(mat(i)), 1, NbtMatchMode.EXACT, DemandRole.CATALYST); }
    private static ScaledIngredientSpec spec(Item i, long c) { return new ScaledIngredientSpec(Ingredient.of(i), c, InputConsumption.consumed()); }
    private static RecipeNode rec(String name, ItemStack out, long c, IngredientRef... ins) { return new RecipeNode(id(name), mat(out), c, List.of(ins)); }
    private static RecipeNode rec(String name, Item out, long c, IngredientRef... ins) { return rec(name, st(out), c, ins); }
    private static RecipeNode joint(String name, Item sel, Map<MaterialRef, Long> outs, IngredientRef... ins) {
        return new RecipeNode(id(name), mat(sel), outs.get(mat(sel)), List.of(ins), "generic", ResourceLocation.parse("minecraft:crafting"), List.of(), false, false, outs);
    }
    private static ImmutableRecipeGraph graph(RecipeNode... nodes) {
        Map<MaterialRef, List<RecipeNode>> map = new LinkedHashMap<>();
        for (RecipeNode n : nodes) map.computeIfAbsent(n.output(), k -> new ArrayList<>()).add(n);
        return new ImmutableRecipeGraph(map);
    }
    private static Result plan(ImmutableRecipeGraph g, Map<StackKey, Long> stock, List<IngredientRef> roots) {
        var r = PureRecipePlanner.resolve(g, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 30);
        assertTrue(r.feasible(), r.toString()); return r;
    }
    private static PlanResponse roundTrip(PlanResponse r, long reqId) { return PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(r, reqId)).plan(); }
    private static ItemStack withDamage(ItemStack s, int dmg) { ItemStack c = s.copy(); c.setDamageValue(dmg); return c; }
    private static IngredientRef wear(ItemStack tool) {
        var m = mat(st(tool.getItem()));
        return new IngredientRef(List.of(m), 1, NbtMatchMode.ANY, DemandRole.DURABILITY)
                .withTransition(new FrozenInputTransition.Wear(1, Map.of(m.itemId(), tool.getMaxDamage()), false), DemandRole.DURABILITY);
    }
    private static CraftNode nodeOf(CraftPlanGraph g, ResourceLocation rid) {
        return g.nodes().stream().filter(n -> n.recipeId().equals(rid)).findFirst().orElseThrow();
    }

    @Nested
    class PatternLeafGraph {
        private final PatternStamp stamp = new PatternStamp(
                new StorageReference(new StorageBackendId("refinedstorage"), "test-pattern-network"),
                new UUID(0L, 1L), PatternStamp.Mode.AUTHORIZED, 1L, 0L);

        private IngredientRef delegated(long amount) {
            return dem(Items.IRON_INGOT, amount).withPatternBoundary(
                    new PatternBoundary(PatternTarget.of(st(Items.IRON_INGOT)), false));
        }

        @Test void rootRequestsNewOutputAndNeverTreatsExistingStockAsDelegatedReceipt() {
            var result = PureRecipePlanner.pendingFreshOutput(delegated(257), Map.of(mat(Items.IRON_INGOT), 100L));
            var grouping = PatternDemandGroups.collect(stamp, result);
            var graph = PatternCertifiedGraph.prepare(result, Map.of(key(Items.IRON_INGOT), 100L), grouping, null);
            var node = graph.nodes().get(0);
            assertTrue(node.isPatternLeaf());
            assertFalse(node.patternLeaf().certified());
            assertTrue(node.inputs().isEmpty());
            assertEquals(257L, node.outputs().get(0).quantity());
            var root = graph.rootDemands().get(0);
            assertEquals(257L, root.quantity());
            assertEquals(1, root.allocations().size());
            assertEquals(new MaterialSource.ProducerOutput(node.outputs().get(0).id()), root.allocations().get(0).source());

            var ore = FrozenKey.item(st(Items.RAW_IRON));
            var external = Map.of(ore, 257L);
            var check = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, external, Map.of(),
                    Map.of(), PatternInitialUse.Detail.NONE);
            var entry = new PatternPreviewBatch.Entry(node.patternLeaf().target(), 257L,
                    new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, external, true, 1L, "a".repeat(64)));
            var batch = new PatternPreviewBatch(List.of(entry), check, false);
            var certified = PatternCertifiedGraph.certify(graph, batch);
            assertTrue(certified.nodes().get(0).patternLeaf().certified());
            assertEquals(external, certified.nodes().get(0).patternLeaf().external());
            assertEquals(graph.rootDemands(), certified.rootDemands());
            var base = PatternPendingPreview.root(id("root_pattern"), st(Items.IRON_INGOT), 257,
                    null, null, null, null, stamp.reference(), delegated(257).patternBoundary());
            var ready = PatternPendingPreview.certifiedResponse(base, batch, PlanGraphProjection.from(certified));
            assertTrue(ready.canConfirmExecution());
            assertFalse(ready.supportsLiveInventory());
            var decoded = roundTrip(ready, 42);
            assertTrue(decoded.canConfirmExecution());
            assertEquals("native_pattern", decoded.graph().nodes().get(0).modTypeId());
            assertEquals(1, decoded.graph().nodes().get(0).primaryOutput().getCount());
            assertTrue(decoded.diagnostics().stream().allMatch(row -> row.severity() == IntegrationDiagnostic.Severity.INFO));
            assertEquals(257L, decoded.graph().nodes().get(0).outputs().get(0).quantity());

            var over = new PatternPreviewBatch.Entry(node.patternLeaf().target(), 258L, entry.preview());
            assertThrows(IllegalArgumentException.class, () -> PatternCertifiedGraph.certify(graph,
                    new PatternPreviewBatch(List.of(over), check, false)));
            var falseCertificate = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(), Map.of(),
                    Map.of(), PatternInitialUse.Detail.NONE);
            assertThrows(IllegalArgumentException.class, () -> PatternCertifiedGraph.certify(graph,
                    new PatternPreviewBatch(List.of(entry), falseCertificate, false)));
        }

        @Test void rawDistinctGroupsKeepIndependentPortsAndOneCombinedExternalBudget() {
            var plain = delegated(4);
            var empty = dem(Items.IRON_INGOT, 7).withPatternBoundary(new PatternBoundary(
                    PatternTarget.fromKnownTag(Items.IRON_INGOT, new CompoundTag()), false));
            var result = PureRecipePlanner.resolveWithSourceStock(new ImmutableRecipeGraph(Map.of(), Map.of(), true), Map.of(),
                    List.of(plain, empty), 80, 5000, 100, Long.MAX_VALUE, Set.of(), Map.of(),
                    PlanningPreferences.empty(), true, StockSnapshot.EMPTY);
            assertEquals(Status.PATTERN_PENDING, result.status());
            var grouping = PatternDemandGroups.collect(stamp, result);
            assertEquals(2, grouping.groups().size());
            var graph = PatternCertifiedGraph.prepare(result, Map.of(), grouping, null);
            assertEquals(2, graph.nodes().size());
            assertNotEquals(graph.nodes().get(0).patternLeaf().target(), graph.nodes().get(1).patternLeaf().target());
            for (int i = 0; i < 2; i++) {
                var leaf = graph.nodes().get(i);
                var root = graph.rootDemands().get(i);
                assertEquals(grouping.groups().get(i).amount(), root.quantity());
                assertEquals(new MaterialSource.ProducerOutput(leaf.outputs().get(0).id()), root.allocations().get(0).source());
                assertTrue(root.ingredient().test(leaf.patternLeaf().target().toStack()));
                assertFalse(root.ingredient().test(graph.nodes().get(1 - i).patternLeaf().target().toStack()));
                assertEquals(leaf.patternLeaf().target(), PatternTarget.of(root.displayHint()));
            }
            var ore = FrozenKey.item(st(Items.RAW_IRON));
            var entries = grouping.groups().stream().map(group -> new PatternPreviewBatch.Entry(
                    group.target(), group.amount(), new NativePatternPreview(NativePatternPreview.Status.OK,
                    List.of(), 0, Map.of(ore, group.amount()), true, 1L, "a".repeat(64)))).toList();
            var stock = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(ore, 11L), Map.of(),
                    Map.of(), PatternInitialUse.Detail.NONE);
            assertTrue(PatternCertifiedGraph.certify(graph, new PatternPreviewBatch(entries, stock, false))
                    .nodes().stream().allMatch(node -> node.patternLeaf().certified()));
            var falseShared = new PatternBatchStock.Check(PatternBatchStock.Status.VERIFIED, Map.of(ore, 7L), Map.of(),
                    Map.of(), PatternInitialUse.Detail.NONE);
            assertThrows(IllegalArgumentException.class, () -> PatternCertifiedGraph.certify(graph,
                    new PatternPreviewBatch(entries, falseShared, false)));
            // 普通余产合法，但原生叶每个尚待交付的单位必须有真实已冻结的消费端。
            var incomplete = new CraftPlanGraph(graph.version(), graph.nodes(), graph.allocations(),
                    List.of(graph.rootDemands().get(0)), graph.unresolvedDemands(), graph.topologicalOrder(), graph.planningRevision());
            assertThrows(IllegalArgumentException.class, () -> CraftPlanValidator.validate(incomplete));
        }

        @Test void oneLeafSuppliesTwoOrdinaryConsumersWithPartialInitialStock() {
            var left = rec("pattern_left", Items.STICK, 1, delegated(5));
            var right = rec("pattern_right", Items.PAPER, 1, delegated(7));
            var local = new ImmutableRecipeGraph(Map.of(left.output(), List.of(left), right.output(), List.of(right)),
                    Map.of(left.recipeId(), left, right.recipeId(), right), true);
            var stock = Map.of(key(Items.IRON_INGOT), 2L);
            var result = PureRecipePlanner.resolveWithSourceStock(local, ImmutableRecipeGraphProjector.projectAvailability(stock),
                    List.of(dem(Items.STICK, 1), dem(Items.PAPER, 1)), 80, 5000, 100, Long.MAX_VALUE,
                    Set.of(), Map.of(), PlanningPreferences.empty(), true, StockSnapshot.EMPTY);
            assertEquals(Status.PATTERN_PENDING, result.status());
            var grouping = PatternDemandGroups.collect(stamp, result);
            assertEquals(10L, grouping.groups().get(0).amount());
            var graph = PatternCertifiedGraph.prepare(result, stock, grouping, null);
            var leaf = graph.nodes().stream().filter(CraftNode::isPatternLeaf).findFirst().orElseThrow();
            assertEquals(1L, graph.nodes().stream().filter(CraftNode::isPatternLeaf).count());
            var source = new MaterialSource.ProducerOutput(leaf.outputs().get(0).id());
            var routed = graph.allocations().stream().filter(a -> source.equals(a.source())).toList();
            assertEquals(2L, routed.stream().map(a -> a.consumer().nodeId()).distinct().count());
            assertEquals(10L, routed.stream().mapToLong(MaterialAllocation::quantity).sum());
            assertEquals(2L, graph.allocations().stream().filter(a -> a.source() instanceof MaterialSource.InitialPool)
                    .mapToLong(MaterialAllocation::quantity).sum());
            CraftPlanValidator.validate(graph);
        }
    }

    @ParameterizedTest @ValueSource(ints = {0, 10})
    void recursiveShortageSurvivesLegacyMaterialNetting(int netDemand) {
        var iron = st(Items.IRON_INGOT); var ironKey = IngredientKey.of(iron);
        var smelt = rec("smelt", iron, 1, dem(Items.RAW_IRON, 1));
        var res = PureRecipePlanner.resolve(graph(smelt), Map.of(), List.of(dem(Items.IRON_INGOT, 10)), 20);
        assertEquals(List.of(dem(Items.IRON_INGOT, 10)), res.missing()); assertNotNull(res.previewTrace());
        var tgt = st(Items.DIAMOND);
        List<PlanStep> steps = new ArrayList<>(List.of(new PlanStep(id("terminal"), tgt, 1, List.of(iron.copyWithCount(10)))));
        PurePlanGraphAdapter.attachPreviewTrace(steps, res.previewTrace(), Map.of(), 0);
        var bill = PlanMaterialSummary.summarize(Map.of(Items.IRON_INGOT, netDemand), Map.of(), Map.of(), Map.of(), tgt, steps, 1, null, true, PurePlanGraphAdapter.previewShortages(res, Map.of()));
        var dec = roundTrip(new PlanResponse(false, "", tgt, steps, bill.materials(), List.of("minecraft:iron_ingot"), "test:terminal"), 42);
        assertFalse(dec.canConfirmExecution()); assertEquals(new PlanResponse.Availability(10, 0, 10), dec.materials().get(ironKey));
        assertEquals(10, MissingMaterialBookmarkList.textEntries(dec).get(0).missingCount());
        assertEquals(10, PlanTreeModel.from(dec).findByKey(ironKey).missingCount);
    }

    @Test void partialStockIsNotDeductedTwiceFromATracedDraftGap() {
        var iron = st(Items.IRON_INGOT); var ironKey = IngredientKey.of(iron);
        var avail = Map.of(StackKey.of(iron, true), 4L);
        var res = PureRecipePlanner.resolve(graph(rec("smelt", iron, 1, dem(Items.RAW_IRON, 1))), ImmutableRecipeGraphProjector.projectAvailability(avail), List.of(dem(Items.IRON_INGOT, 10)), 20);
        var gaps = PurePlanGraphAdapter.previewShortages(res, avail);
        assertNotNull(res.previewTrace()); assertEquals(Map.of(ironKey, 6L), gaps);
        var tgt = st(Items.DIAMOND);
        var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.IRON_INGOT, 4L), avail, tgt, List.of(), 1, null, true, gaps);
        var draft = new PlanResponse(false, "", tgt, List.of(), bill.materials(), List.of(), "test:terminal", List.of(), 1, PlanOutcome.BUDGET_EXHAUSTED, List.of());
        assertEquals(gaps, PlanMaterialBill.draftGaps(draft)); assertFalse(draft.canConfirmExecution());
        assertTrue(MissingMaterialBookmarkList.textEntries(draft).isEmpty());
    }

    @Test void searchLimitKeepsVerifiedBranchesVisibleWithoutInventingMissingMaterials() {
        var raw = st(Items.RAW_IRON); var log = st(Items.OAK_LOG); var ready = st(Items.IRON_INGOT); var unfin = st(Items.STICK);
        var smelt = rec("draft_smelt", ready, 1, dem(Items.RAW_IRON, 1));
        var cut = rec("draft_cut", unfin, 1, dem(Items.OAK_LOG, 1), dem(Items.PAPER, 1));
        var avail = Map.of(StackKey.of(raw, true), 1L, StackKey.of(log, true), 1L, StackKey.of(st(Items.PAPER), true), 1L);
        var res = PureRecipePlanner.resolve(graph(smelt, cut), ImmutableRecipeGraphProjector.projectAvailability(avail), List.of(dem(Items.IRON_INGOT, 1), dem(Items.STICK, 1)), 20, 5, 0);
        assertEquals(Status.SEARCH_LIMIT, res.status()); assertNull(res.materialFlow());
        var draft = PurePlanGraphAdapter.toDraftInputGraph(res, avail); assertNotNull(draft);
        var view = PlanGraphProjection.fromBoundedSearch(draft);
        assertEquals(1, view.nodes().size()); assertEquals(smelt.recipeId(), view.nodes().get(0).recipeId()); assertTrue(view.roots().get(1).pending());
        var dec = roundTrip(PlanResponse.incomplete(id("terminal"), st(Items.DIAMOND), 1, null, null, null, null, null, view, avail, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT)), 42);
        assertEquals(PlanOutcome.BUDGET_EXHAUSTED, dec.outcome()); assertFalse(dec.canConfirmExecution());
        assertTrue(PlanMaterialBill.draftGaps(dec).isEmpty()); assertEquals(Map.of(IngredientKey.of(unfin), 1L), PlanMaterialBill.pendingRoots(dec));
        assertEquals(Set.of(IngredientKey.of(raw)), dec.materials().keySet());
        var tree = PlanTreeModel.from(dec); assertNotNull(tree.findByKey(IngredientKey.of(raw))); assertTrue(tree.findByKey(IngredientKey.of(unfin)).pendingRoot);
    }

    @Test void completedIntermediateStillRendersWhenNoRootHasBeenAllocated() {
        var raw = st(Items.RAW_IRON); var ready = st(Items.IRON_INGOT);
        var smelt = rec("draft_intermediate", ready, 1, dem(Items.RAW_IRON, 1));
        var avail = Map.of(StackKey.of(raw, true), 1L);
        var flow = new MaterialFlow(List.of(dem(Items.STICK, 1), dem(Items.PAPER, 1)),
                List.of(new MaterialUse(0, 0, dem(Items.RAW_IRON, 1), Map.of(mat(raw), 1L)), new Production(0, smelt, 1, mat(ready), null)));
        var res = new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(), List.of(), Status.SEARCH_LIMIT, 6, 0, 0, FailureReason.NONE, null, null, null, flow);
        var view = PlanGraphProjection.fromBoundedSearch(PurePlanGraphAdapter.toDraftInputGraph(res, avail));
        assertTrue(view.roots().stream().allMatch(r -> r.pending()));
        var resp = PlanResponse.incomplete(id("terminal"), st(Items.DIAMOND), 1, null, null, null, null, null, view, avail, IntegrationDiagnostic.error(IntegrationDiagnosticCode.COMPLEXITY_LIMIT));
        var tree = PlanTreeModel.from(resp);
        assertNotNull(tree.findByKey(IngredientKey.of(ready))); assertNotNull(tree.findByKey(IngredientKey.of(raw)));
        assertTrue(PlanMaterialBill.draftGaps(resp).isEmpty()); assertFalse(resp.canConfirmExecution());
    }

    @Test void missingPreviewKeepsTheActualVariantAndSharedSurplusThroughThePacket() {
        var gem = st(Items.DIAMOND); gem.getOrCreateTag().putString("variant", "blue");
        var gemRec = rec("two_gems", gem, 2, dem(Items.IRON_INGOT, 1));
        var oneGem = new IngredientRef(List.of(mat(gem)), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED);
        var left = rec("left", Items.STICK, 1, oneGem); var right = rec("right", Items.PAPER, 1, oneGem);
        var res = PureRecipePlanner.resolve(graph(gemRec, left, right), Map.of(), List.of(dem(Items.STICK, 1), dem(Items.PAPER, 1)), 20);
        assertFalse(res.feasible()); assertNull(res.materialFlow()); assertNotNull(res.previewTrace());
        assertNull(res.withOutputTarget().previewTrace().roots());
        List<PlanStep> cards = new ArrayList<>(); Map<Integer, Integer> idx = new LinkedHashMap<>();
        var outs = Map.of(gemRec.recipeId(), gem, left.recipeId(), st(Items.STICK), right.recipeId(), st(Items.PAPER));
        for (var s : res.steps()) { idx.put(cards.size(), cards.size()); cards.add(new PlanStep(s.recipeId(), outs.get(s.recipeId()), s.batches(), List.of())); }
        int term = cards.size(); cards.add(new PlanStep(id("terminal"), st(Items.BOOK), 1, List.of()));
        PurePlanGraphAdapter.attachPreviewTrace(cards, res.previewTrace(), idx, term);
        var dec = roundTrip(new PlanResponse(false, "", st(Items.BOOK), cards, Map.of(), List.of(), "test:terminal", List.of(), 1, PlanOutcome.MISSING_INPUTS, List.of()), 42);
        assertNull(dec.graph()); assertEquals(PlanOutcome.MISSING_INPUTS, dec.outcome());
        var roots = PlanTreeModel.from(dec).root.children; assertEquals(2, roots.size());
        var first = roots.get(0).children.get(0); var shared = roots.get(1).children.get(0);
        assertTrue(ItemStack.isSameItemSameTags(gem, first.displayStack)); assertEquals(gemRec.recipeId(), first.step.recipeId());
        assertSame(first.step, shared.step); assertTrue(shared.referenceOnly);
        assertTrue(ItemStack.isSameItemSameTags(st(Items.IRON_INGOT), first.children.get(0).displayStack)); assertNull(first.children.get(0).step);
        idx.remove(0); PurePlanGraphAdapter.attachPreviewTrace(cards, res.previewTrace(), idx, term);
        assertEquals(-1, cards.get(1).traceInputs().get(0).producer());
    }

    @Test void craftedAuxiliaryAndRouteSpecificInputsShareOneExecutionProducer() {
        var fuel = rec("fuel", Items.COAL, 16, dem(Items.OAK_LOG, 1));
        var up = rec("upstream", Items.OAK_PLANKS, 2, dem(Items.IRON_INGOT, 1));
        var f = rec("first", Items.DIAMOND, 1, dem(Items.COAL, 1), dem(Items.OAK_PLANKS, 1));
        var s = rec("second", Items.DIAMOND, 1, dem(Items.COAL, 1), dem(Items.EMERALD, 1));
        var l = rec("left", Items.STICK, 1, dem(Items.DIAMOND, 1)); var r = rec("right", Items.PAPER, 1, dem(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.OAK_LOG), 1L, key(Items.IRON_INGOT), 1L);
        var res = plan(graph(fuel, up, f, s, l, r), stock, List.of(dem(Items.STICK, 1), dem(Items.PAPER, 1)));
        assertEquals(5, res.steps().size()); assertEquals(Map.of(mat(Items.COAL), 14L), res.remaining());
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.STICK, 1), spec(Items.PAPER, 1)));
        CraftPlanValidator.validate(rep); assertEquals(5, rep.nodes().size());
        var prod = nodeOf(rep, fuel.recipeId()); assertEquals(16L, prod.outputs().get(0).quantity());
        assertEquals(2L, rep.allocations().stream().filter(a -> a.source().equals(new MaterialSource.ProducerOutput(prod.outputs().get(0).id()))).mapToLong(MaterialAllocation::quantity).sum());
    }

    @Test void differentYieldCommonInputLowerBoundReplaysAdditionalActualProduction() {
        var up = rec("upstream", Items.OAK_PLANKS, 2, dem(Items.OAK_LOG, 1));
        var f = rec("a_route", Items.DIAMOND, 2, dem(Items.OAK_PLANKS, 1), dem(Items.IRON_INGOT, 1));
        var s = rec("b_route", Items.DIAMOND, 3, dem(Items.OAK_PLANKS, 1), dem(Items.GOLD_INGOT, 1));
        var l = rec("left", Items.STICK, 1, dem(Items.DIAMOND, 3)); var r = rec("right", Items.PAPER, 1, dem(Items.DIAMOND, 2));
        for (var stock : List.of(Map.of(key(Items.OAK_LOG), 2L, key(Items.IRON_INGOT), 3L), Map.of(key(Items.OAK_LOG), 1L, key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L))) {
            var res = plan(graph(up, f, s, l, r), stock, List.of(dem(Items.STICK, 1), dem(Items.PAPER, 1)));
            var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.STICK, 1), spec(Items.PAPER, 1)));
            CraftPlanValidator.validate(rep); assertEquals(res.steps().size(), rep.nodes().size());
            long exp = stock.get(key(Items.IRON_INGOT)) == 3L ? 3L : 2L;
            assertEquals(exp, rep.allocations().stream().filter(a -> a.material().item() == Items.OAK_PLANKS).mapToLong(MaterialAllocation::quantity).sum());
            assertEquals(5L, rep.allocations().stream().filter(a -> a.material().item() == Items.DIAMOND).mapToLong(MaterialAllocation::quantity).sum());
            assertEquals(exp == 3L ? Map.of(mat(Items.OAK_PLANKS), 1L, mat(Items.DIAMOND), 1L) : Map.of(), res.remaining());
        }
    }

    @Test void splitRoutesUseOneSharedUpstreamAndKeepActualExecutionPorts() {
        var up = rec("upstream", Items.OAK_PLANKS, 2, dem(Items.OAK_LOG, 1));
        var f = rec("a_route", Items.DIAMOND, 1, dem(Items.OAK_PLANKS, 1), dem(Items.IRON_INGOT, 1));
        var s = rec("b_route", Items.DIAMOND, 1, dem(Items.OAK_PLANKS, 1), dem(Items.GOLD_INGOT, 1));
        var l = rec("left", Items.STICK, 1, dem(Items.DIAMOND, 1)); var r = rec("right", Items.PAPER, 1, dem(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.OAK_LOG), 5L, key(Items.IRON_INGOT), 6L, key(Items.GOLD_INGOT), 4L);
        var res = plan(graph(up, f, s, l, r), stock, List.of(dem(Items.STICK, 5), dem(Items.PAPER, 5)));
        assertEquals(5, res.steps().size()); assertEquals(5L, res.steps().get(0).batches()); assertTrue(res.remaining().isEmpty());
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.STICK, 5), spec(Items.PAPER, 5)));
        CraftPlanValidator.validate(rep); assertEquals(5, rep.nodes().size()); assertEquals(10L, rep.nodes().get(0).outputs().get(0).quantity());
        assertEquals(10L, rep.allocations().stream().filter(a -> a.source().equals(new MaterialSource.ProducerOutput(rep.nodes().get(0).outputs().get(0).id()))).mapToLong(MaterialAllocation::quantity).sum());
        assertEquals(6L, res.steps().stream().filter(st -> st.recipeId().equals(f.recipeId())).mapToLong(PlannedStep::batches).sum());
        assertEquals(4L, res.steps().stream().filter(st -> st.recipeId().equals(s.recipeId())).mapToLong(PlannedStep::batches).sum());
    }

    @Test void manyProducerLotsKeepFifoSourcesAcrossPartialAndLaterConsumption() {
        int prods = 2_000;
        var prod = joint("many_lots", Items.DIAMOND, Map.of(mat(Items.DIAMOND), 3L, mat(Items.EMERALD), 1L));
        List<PlannedStep> steps = new ArrayList<>(); List<FlowEvent> evs = new ArrayList<>(); List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < prods; i++) { steps.add(new PlannedStep(prod.recipeId(), 1L)); evs.add(new Production(i, prod, 1L, prod.output(), null)); }
        for (int p = 0; p < prods * 3 / 2; p++) { var r = dem(Items.DIAMOND, 2); roots.add(r); evs.add(new MaterialUse(-1, p, r, Map.of(mat(Items.DIAMOND), 2L))); }
        steps.add(new PlannedStep(prod.recipeId(), 1L)); evs.add(new Production(prods, prod, 1L, prod.output(), null));
        var em = dem(Items.EMERALD, prods + 1L); evs.add(new MaterialUse(-1, roots.size(), em, Map.of(mat(Items.EMERALD), prods + 1L))); roots.add(em);
        var res = new Result(Feasibility.FEASIBLE, steps, List.of(), Map.of(mat(Items.DIAMOND), 4L), List.of(), Status.SUCCESS, 0, 0, 0, FailureReason.NONE, new MaterialFlow(roots, evs));
        var rep = PurePlanGraphAdapter.toOutputGraph(res, Map.of(key(Items.DIAMOND), 1L));
        CraftPlanValidator.validate(rep); assertEquals(prods + 1, rep.nodes().size());
        long off = 0L;
        for (int p = 0; p < prods * 3 / 2; p++) {
            long tot = 0L;
            for (var a : rep.rootDemands().get(p).allocations()) {
                if (off == 0L) { assertInstanceOf(MaterialSource.InitialPool.class, a.source()); assertEquals(1L, a.quantity()); }
                else {
                    int n = (int) ((off - 1L) / 3L);
                    assertEquals(new MaterialSource.ProducerOutput(rep.nodes().get(n).outputs().get(0).id()), a.source());
                    assertTrue(a.quantity() <= 3L - (off - 1L) % 3L);
                }
                off += a.quantity(); tot += a.quantity();
            }
            assertEquals(2L, tot);
        }
        assertEquals(prods + 1L, rep.rootDemands().get(roots.size() - 1).allocations().stream().mapToLong(RootAllocation::quantity).sum());
    }

    @Test void realIngredientProjectionAggregatesAnyAndPreservesNbtAllocationsInExecutionGraph() {
        long amt = 50_000_000L;
        var log = ImmutableRecipeGraphProjector.projectIngredient(spec(Items.OAK_LOG, 1));
        var planks = ImmutableRecipeGraphProjector.projectIngredient(spec(Items.OAK_PLANKS, 1));
        assertEquals(NbtMatchMode.ANY, log.nbtMatchMode());
        var tagged = st(Items.OAK_LOG); tagged.getOrCreateTag().putString("origin", "pipeline");
        var tk = MaterialKey.of(tagged);
        var stock = Map.of(new StackKey(tk.item(), tk.tag()), amt, key(Items.OAK_LOG), amt);
        var roots = List.of(ImmutableRecipeGraphProjector.projectIngredient(spec(Items.STICK, amt)), ImmutableRecipeGraphProjector.projectIngredient(spec(Items.PAPER, amt)));
        var res = plan(graph(rec("any_planks", Items.OAK_PLANKS, 1, log), rec("any_stick", Items.STICK, 1, planks), rec("any_paper", Items.PAPER, 1, planks)), stock, roots);
        assertEquals(3, res.steps().size()); assertEquals(amt * 2, res.steps().get(0).batches());
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.STICK, amt), spec(Items.PAPER, amt)));
        assertDoesNotThrow(() -> CraftPlanValidator.validate(rep));
        assertEquals(3, rep.nodes().size()); assertEquals(amt * 2, rep.nodes().get(0).inputs().get(0).quantity());
    }

    @Test void aggregatedSharedProducerReplaysLongInputQuantitiesIntoExecutionGraph() {
        long amt = 50_000_000L;
        var g = graph(rec("bulk_planks", Items.OAK_PLANKS, 1, dem(Items.OAK_LOG, 64)), rec("bulk_sticks", Items.STICK, 1, dem(Items.OAK_PLANKS, 1)), rec("bulk_paper", Items.PAPER, 1, dem(Items.OAK_PLANKS, 1)));
        var stock = Map.of(key(Items.OAK_LOG), amt * 128L);
        var res = plan(g, stock, List.of(dem(Items.STICK, amt), dem(Items.PAPER, amt)));
        assertEquals(3, res.steps().size()); assertEquals(amt * 2L, res.steps().get(0).batches());
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.STICK, amt), spec(Items.PAPER, amt)));
        assertDoesNotThrow(() -> CraftPlanValidator.validate(rep));
        assertEquals(3, rep.nodes().size()); assertEquals(amt * 128L, rep.nodes().get(0).inputs().get(0).quantity()); assertEquals(amt * 2L, rep.nodes().get(0).outputs().get(0).quantity());
    }

    @Test void replayKeepsThePreviewedFluidRecipeEvenWhenBucketsBecomeAvailable() {
        var fluid = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1));
        var water = mat(fluid);
        var melt = new RecipeNode(id("melting"), water, 90, List.of(dem(Items.ICE, 1)), "embers_melter", id("melting"));
        var drain = rec("drain_bucket", fluid, 1000, dem(Items.WATER_BUCKET, 1));
        var prev = Map.of(key(Items.ICE), 21L);
        var res = plan(graph(melt, drain), prev, List.of(new IngredientRef(List.of(water), 1890)));
        assertEquals(List.of(new PlannedStep(melt.recipeId(), 21)), res.steps());
        var cur = new LinkedHashMap<>(prev); cur.put(key(Items.WATER_BUCKET), 2L);
        CraftPlanGraph rep;
        try (var toks = mockStatic(FluidTokenItem.class, CALLS_REAL_METHODS)) {
            toks.when(() -> FluidTokenItem.tokenFor(IntegrationResourceKey.fluid(new FluidStack(Fluids.WATER, 1)), 1)).thenReturn(fluid);
            rep = PurePlanGraphAdapter.toInputGraph(res, cur, List.of(new ScaledIngredientSpec(StrictNBTIngredient.of(fluid), 1890, InputConsumption.consumed())));
        }
        assertEquals(1, rep.nodes().size()); var n = rep.nodes().get(0);
        assertEquals(melt.recipeId(), n.recipeId()); assertEquals("embers_melter", n.modTypeId());
        assertEquals(21, n.executions()); assertEquals(1890, n.outputs().get(0).quantity());
        assertEquals(ResourceKind.FLUID, n.outputs().get(0).resource().kind()); assertEquals(21, rep.allocations().get(0).quantity());
        var acc = new NodeOutputAccumulator(n.outputs());
        assertEquals(1890, acc.add(List.of(fluid.copyWithCount(1890))).get(0).stack().getCount()); assertTrue(acc.isComplete());
    }

    @Test void replayKeepsRecordedFluidLotsInStockOrderWithUnrelatedInventory() {
        var first = FluidTokenItem.token(InkFluidTestFixtures.tokenItem(), new FluidStack(Fluids.WATER, 1));
        var second = first.copy(); second.getOrCreateTag().putInt("Amount", 2);
        var fk = StackKey.of(first, true); var sk = StackKey.of(second, true);
        assertNotEquals(fk, sk); var water = mat(first); assertEquals(water, mat(second));
        var stock = new LinkedHashMap<StackKey, Long>(); stock.put(sk, 5L); stock.put(key(Items.GRANITE), 10L); stock.put(fk, 7L);
        var allocs = PurePlanGraphAdapter.toOutputGraph(plan(graph(), stock, List.of(new IngredientRef(List.of(water), 9))), stock).rootDemands().get(0).allocations();
        assertEquals(List.of(5L, 4L), allocs.stream().map(RootAllocation::quantity).toList());
        assertEquals(List.of(sk.tag(), fk.tag()), allocs.stream().map(a -> a.material().tag()).toList());
        assertTrue(allocs.stream().allMatch(a -> a.source() instanceof MaterialSource.InitialPool));
    }

    @Test void failedBranchDoesNotLeaveProductionOrMaterialEventsInTheGraph() {
        var rej = rec("uses_reserved_iron", Items.DIAMOND, 1, dem(Items.IRON_INGOT, 1));
        var sel = rec("uses_gold", Items.DIAMOND, 1, dem(Items.GOLD_INGOT, 1));
        var stock = Map.of(key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L);
        var prefs = new PlanningPreferences(Map.of("minecraft:diamond", new RecipeChoice.Normal(rej.recipeId())), Map.of(), Set.of());
        var res = PureRecipePlanner.resolveConfigured(graph(rej, sel), ImmutableRecipeGraphProjector.projectAvailability(stock), List.of(dem(Items.DIAMOND, 1), dem(Items.IRON_INGOT, 1)), 20, 20000, 8192, Long.MAX_VALUE, Map.of(), prefs);
        assertTrue(res.feasible()); assertTrue(res.backtracks() > 0);
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.DIAMOND, 1), spec(Items.IRON_INGOT, 1)));
        assertEquals(List.of(sel.recipeId()), rep.nodes().stream().map(CraftNode::recipeId).toList());
        assertEquals(Items.GOLD_INGOT, rep.allocations().get(0).material().item());
        assertEquals(Items.IRON_INGOT, rep.rootDemands().get(1).allocations().get(0).material().item());
    }

    @Test void mergedRootsRecoverDuplicateTerminalSlotsInTheirOriginalOrder() {
        var stock = Map.of(key(Items.DIAMOND), 5L, key(Items.IRON_INGOT), 1L);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(), stock, List.of(dem(Items.DIAMOND, 2), dem(Items.IRON_INGOT, 1), dem(Items.DIAMOND, 3))),
                stock, List.of(spec(Items.DIAMOND, 2), spec(Items.IRON_INGOT, 1), spec(Items.DIAMOND, 3)));
        assertTrue(rep.nodes().isEmpty());
        assertEquals(List.of(2L, 1L, 3L), rep.rootDemands().stream().map(RootDemand::quantity).toList());
        assertEquals(List.of(Items.DIAMOND, Items.IRON_INGOT, Items.DIAMOND), rep.rootDemands().stream().map(r -> r.displayHint().getItem()).toList());
    }

    @Test void restoringBroadTerminalSlotsDoesNotStealTheLaterExactMaterial() {
        var stock = Map.of(key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(), stock, List.of(new IngredientRef(List.of(mat(Items.IRON_INGOT), mat(Items.GOLD_INGOT)), 1), dem(Items.IRON_INGOT, 1))),
                stock, List.of(new ScaledIngredientSpec(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT), 1, InputConsumption.consumed()), spec(Items.IRON_INGOT, 1)));
        assertEquals(Items.GOLD_INGOT, rep.rootDemands().get(0).displayHint().getItem());
        assertEquals(Items.IRON_INGOT, rep.rootDemands().get(1).displayHint().getItem());
    }

    @Test void nestedRecipesBorrowTheSameCatalystAfterTheirDependenciesComplete() {
        var inner = rec("inner", Items.DIAMOND, 1, cat(Items.SHEARS), dem(Items.IRON_INGOT, 1));
        var outer = rec("outer", Items.EMERALD, 1, cat(Items.SHEARS), dem(Items.DIAMOND, 1));
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.IRON_INGOT), 1L);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(inner, outer), stock, List.of(dem(Items.EMERALD, 1))), stock, List.of(spec(Items.EMERALD, 1)));
        assertEquals(2, rep.nodes().size());
        var ret = rep.nodes().get(0).outputs().stream().filter(o -> o.kind() == OutputKind.CATALYST_RETURN).findFirst().orElseThrow();
        assertTrue(rep.allocations().stream().anyMatch(a -> a.source().equals(new MaterialSource.ProducerOutput(ret.id()))));
        assertEquals(1, ret.quantity()); assertNotNull(ret.sourceInput());
    }

    @Test void catalystLoansSerializeIndependentNodesOnlyWhenTheyShareThePhysicalItem() {
        var left = rec("left_loan", Items.DIAMOND, 1, cat(Items.SHEARS), dem(Items.IRON_INGOT, 1));
        var right = rec("right_loan", Items.EMERALD, 1, cat(Items.SHEARS), dem(Items.GOLD_INGOT, 1));
        var make = rec("make_tool", Items.SHEARS, 1, dem(Items.COPPER_INGOT, 1));
        var roots = List.of(dem(Items.DIAMOND, 1), dem(Items.EMERALD, 1)); var term = List.of(spec(Items.DIAMOND, 1), spec(Items.EMERALD, 1));
        for (long tools = 0; tools <= 2; tools++) {
            var stock = Map.of(key(Items.SHEARS), tools, key(Items.IRON_INGOT), 1L, key(Items.GOLD_INGOT), 1L, key(Items.COPPER_INGOT), 1L);
            var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(make, left, right), stock, roots), stock, term);
            assertEquals(tools == 0 ? 3 : 2, rep.nodes().size());
            assertEquals(tools == 2 ? 2 : 1, new DagScheduler(rep).readyCount());
            if (tools == 0) assertEquals(make.recipeId(), rep.nodes().get(0).recipeId());
        }
    }

    @Test void overlappingCatalystPortsCannotBorrowTheSameItemInOneOperation() {
        var prod = rec("overlapping_tools", Items.DIAMOND, 1, new IngredientRef(List.of(mat(Items.SHEARS), mat(Items.FISHING_ROD)), 1, NbtMatchMode.EXACT, DemandRole.CATALYST), cat(Items.SHEARS));
        var roots = List.of(dem(Items.DIAMOND, 1));
        assertFalse(PureRecipePlanner.resolve(graph(prod), ImmutableRecipeGraphProjector.projectAvailability(Map.of(key(Items.SHEARS), 1L)), roots, 100).feasible());
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.FISHING_ROD), 1L);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(prod), stock, roots), stock, List.of(spec(Items.DIAMOND, 1)));
        assertEquals(List.of(Items.FISHING_ROD, Items.SHEARS), rep.nodes().get(0).inputs().stream().map(i -> i.displayHint().getItem()).toList());
    }

    @Test void multipleCatalystPortsKeepTheirReturnOrigins() {
        var prod = rec("tools", Items.DIAMOND, 1, cat(Items.SHEARS), cat(Items.FISHING_ROD), dem(Items.IRON_INGOT, 1));
        var stock = Map.of(key(Items.SHEARS), 1L, key(Items.FISHING_ROD), 1L, key(Items.IRON_INGOT), 4L);
        var n = PurePlanGraphAdapter.toInputGraph(plan(graph(prod), stock, List.of(dem(Items.DIAMOND, 4))), stock, List.of(spec(Items.DIAMOND, 4))).nodes().get(0);
        var rets = n.outputs().stream().filter(o -> o.kind() == OutputKind.CATALYST_RETURN).toList();
        assertEquals(4, n.executions()); assertEquals(2, rets.size());
        assertEquals(List.of(1L, 1L), rets.stream().map(OutputDeclaration::quantity).toList());
        assertNotEquals(rets.get(0).sourceInput(), rets.get(1).sourceInput());
    }

    @Test void hugeExecutionCountsSplitWithoutLosingInputsOrProducedRoots() {
        long c = (long) Integer.MAX_VALUE + 10L;
        var stock = Map.of(key(Items.IRON_INGOT), c);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(rec("large_batch", Items.DIAMOND, 1, dem(Items.IRON_INGOT, 1))), stock, List.of(dem(Items.DIAMOND, c))), stock, List.of(spec(Items.DIAMOND, c)));
        assertEquals(List.of(Integer.MAX_VALUE, 10), rep.nodes().stream().map(CraftNode::executions).toList());
        assertEquals(c, rep.allocations().stream().mapToLong(MaterialAllocation::quantity).sum());
        assertEquals(c, rep.rootDemands().get(0).allocations().stream().mapToLong(RootAllocation::quantity).sum());
    }

    @Test void replayKeepsTheFullNbtOfTheSelectedInventoryTool() {
        var ord = st(Items.SHEARS); var sel = ord.copy(); sel.getOrCreateTag().putString("owner", "chosen");
        var stock = Map.of(new StackKey(sel.getItem(), sel.getTag().toString()), 1L, key(Items.SHEARS), 1L);
        var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(), stock, List.of(new IngredientRef(List.of(mat(sel)), 1, NbtMatchMode.EXACT))),
                stock, List.of(new ScaledIngredientSpec(StrictNBTIngredient.of(sel), 1, InputConsumption.consumed())));
        assertEquals("chosen", rep.rootDemands().get(0).displayHint().getTag().getString("owner"));
        assertFalse(rep.rootDemands().get(0).ingredient().test(ord));
        assertEquals(1, rep.rootDemands().get(0).allocations().size());
        assertEquals(MaterialKey.of(sel), rep.rootDemands().get(0).allocations().get(0).material());
    }

    @Test void machineTerminalUsesOnlyNewOutputsAndKeepsEachBufferLoadExact() {
        var tgt = rec("machine_terminal", Items.DIAMOND, 1, new IngredientRef(List.of(mat(Items.COAL), mat(Items.CHARCOAL)), 2, NbtMatchMode.ANY).withSlotBinding(MachineSlotBinding.SHARED_BUFFER));
        var stock = Map.of(key(Items.COAL), 2L, key(Items.CHARCOAL), 2L, key(Items.DIAMOND), 100L);
        var res = AsyncPurePlanningService.resolveInScope(graph(tgt), ImmutableRecipeGraphProjector.projectAvailability(stock), tgt, 2, 30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(res.feasible()); assertTrue(PurePlanGraphAdapter.targetsOutput(res, tgt));
        var comp = CraftPlanGraphCompactor.compact(PurePlanGraphAdapter.toOutputGraph(res, stock));
        assertEquals(2, comp.nodes().size());
        assertEquals(Set.of(Items.COAL, Items.CHARCOAL), comp.nodes().stream().map(n -> n.inputs().get(0).displayHint().getItem()).collect(Collectors.toSet()));
        for (var n : comp.nodes()) { assertEquals(MachineSlotBinding.SHARED_BUFFER, n.inputs().get(0).slotBinding()); assertEquals(2L, n.inputs().get(0).quantity()); }
        assertEquals(2L, comp.rootDemands().get(0).quantity());
        assertTrue(comp.rootDemands().get(0).allocations().stream().allMatch(a -> a.source() instanceof MaterialSource.ProducerOutput));
    }

    @Test void selfAmplificationAlreadyContainsItsTerminalProduction() {
        var tgt = rec("grow_slime", Items.SLIME_BALL, 2, dem(Items.SLIME_BALL, 1), dem(Items.DIRT, 1));
        var stock = Map.of(key(Items.SLIME_BALL), 1L, key(Items.DIRT), 10L);
        var res = AsyncPurePlanningService.resolveInScope(graph(tgt), ImmutableRecipeGraphProjector.projectAvailability(stock), tgt, 5, 30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(res.feasible()); assertTrue(PurePlanGraphAdapter.targetsOutput(res, tgt));
        var rep = PurePlanGraphAdapter.toOutputGraph(res, stock);
        assertEquals(res.steps().stream().mapToLong(PlannedStep::batches).sum(), rep.nodes().stream().mapToLong(CraftNode::executions).sum());
        assertEquals(6, rep.rootDemands().get(0).quantity());
        PlanCache cache = new PlanCache(1000); UUID p = UUID.randomUUID();
        var k = new PlanCache.Key(p, tgt.recipeId(), Map.of(), 5, "");
        cache.put(k, new PlanResponse(true, "", st(Items.SLIME_BALL), List.of(), Map.of(), List.of(), "", null, null, 0, 0, 0, List.of(), 5),
                new PlanningSnapshot(p, 1, k.recipeRevision(), tgt.recipeId(), stock, Map.of(), graph(tgt), "", "", false), res, rep, true, 1);
        assertTrue(cache.peekForExecution(k).terminalEmbedded());
    }

    @Test void fourItemAltarInputCannotMixFuelButMayChangeFuelBetweenBatches() {
        var target = rec("spirit_infusion_fuel", Items.DIAMOND, 4,
                new IngredientRef(List.of(mat(Items.COAL), mat(Items.CHARCOAL)), 4, NbtMatchMode.ANY)
                        .withSlotBinding(MachineSlotBinding.SHARED_BUFFER));
        var insufficient = Map.of(key(Items.COAL), 2L, key(Items.CHARCOAL), 2L);
        var rejected = AsyncPurePlanningService.resolveInScope(graph(target),
                ImmutableRecipeGraphProjector.projectAvailability(insufficient), target, 1,
                30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertFalse(rejected.feasible());
        var stock = Map.of(key(Items.COAL), 4L, key(Items.CHARCOAL), 4L);
        var accepted = AsyncPurePlanningService.resolveInScope(graph(target),
                ImmutableRecipeGraphProjector.projectAvailability(stock), target, 2,
                30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(accepted.feasible());
        var replay = CraftPlanGraphCompactor.compact(PurePlanGraphAdapter.toOutputGraph(accepted, stock));
        CraftPlanValidator.validate(replay);
        assertEquals(2, replay.nodes().size());
        assertEquals(Set.of(Items.COAL, Items.CHARCOAL), replay.nodes().stream()
                .map(node -> node.inputs().get(0).displayHint().getItem()).collect(Collectors.toSet()));
        assertTrue(replay.nodes().stream().allMatch(node -> node.inputs().get(0).quantity() == 4L));
        assertEquals(8L, replay.rootDemands().get(0).quantity());
    }

    @Test void sameItemInputAndOutputDoNotMakeAnOrdinaryTerminalEmbedded() {
        var tgt = rec("repair", Items.SHEARS, 1, dem(Items.SHEARS, 1));
        var res = AsyncPurePlanningService.resolveInScope(graph(tgt), ImmutableRecipeGraphProjector.projectAvailability(Map.of(key(Items.SHEARS), 1L)), tgt, 1, 30, 20000, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(res.feasible()); assertFalse(PurePlanGraphAdapter.targetsOutput(res, tgt));
    }

    @Test void untargetedCoProductDeferralKeepsRootPortsAndBatchSources() {
        var prod = joint("untargeted", Items.DIAMOND, Map.of(mat(Items.DIAMOND), 1L, mat(Items.EMERALD), 2L), dem(Items.COAL, 1));
        for (long c : List.of(1L, 7L, (long) Integer.MAX_VALUE + 10L)) {
            var stock = Map.of(key(Items.COAL), c);
            var res = plan(graph(prod), stock, List.of(dem(Items.EMERALD, c), dem(Items.DIAMOND, c)));
            var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.EMERALD, c), spec(Items.DIAMOND, c)));
            assertEquals(c, rep.nodes().stream().mapToLong(CraftNode::executions).sum());
            assertEquals(Map.of(mat(Items.EMERALD), c), res.remaining());
            for (int p = 0; p < 2; p++) {
                var root = rep.rootDemands().get(p); var exp = mat(p == 0 ? Items.EMERALD : Items.DIAMOND);
                assertEquals(c, root.allocations().stream().mapToLong(RootAllocation::quantity).sum());
                for (var a : root.allocations()) {
                    assertEquals(exp, mat(a.material().toStack(1)));
                    assertTrue(rep.nodes().stream().flatMap(n -> n.outputs().stream()).anyMatch(o -> o.material().equals(a.material()) && new MaterialSource.ProducerOutput(o.id()).equals(a.source())));
                }
            }
        }
    }

    @Test void compactSharedProducerPublishesAllOutputsBeforeLaterConsumer() {
        var outs = Map.of(mat(Items.DIAMOND), 2L, mat(Items.EMERALD), 3L);
        var f = joint("compact_a", Items.DIAMOND, outs, dem(Items.COAL, 1)); var eq = joint("compact_b", Items.DIAMOND, outs, dem(Items.COAL, 1));
        var l = rec("compact_left", Items.IRON_INGOT, 1, dem(Items.DIAMOND, 3)); var r = rec("compact_right", Items.GOLD_INGOT, 1, dem(Items.DIAMOND, 3));
        var stock = Map.of(key(Items.COAL), 3L);
        var res = plan(graph(f, eq, l, r), stock, List.of(dem(Items.IRON_INGOT, 1), dem(Items.GOLD_INGOT, 1), new IngredientRef(List.of(mat(Items.EMERALD)), 7L, NbtMatchMode.PARTIAL)));
        assertEquals(3, res.steps().size()); assertEquals(3L, res.steps().get(0).batches()); assertEquals(Map.of(mat(Items.EMERALD), 2L), res.remaining());
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.IRON_INGOT, 1), spec(Items.GOLD_INGOT, 1), spec(Items.EMERALD, 7)));
        CraftPlanValidator.validate(rep); assertEquals(3, rep.nodes().size());
        var prod = nodeOf(rep, f.recipeId()); assertEquals(3, prod.executions()); assertEquals(2, prod.outputs().size());
        var em = prod.outputs().stream().filter(o -> o.material().equals(MaterialKey.of(st(Items.EMERALD)))).findFirst().orElseThrow();
        var di = prod.outputs().stream().filter(o -> o.material().equals(MaterialKey.of(st(Items.DIAMOND)))).findFirst().orElseThrow();
        assertEquals(7L, rep.rootDemands().get(2).allocations().stream().filter(a -> a.source().equals(new MaterialSource.ProducerOutput(em.id()))).mapToLong(RootAllocation::quantity).sum());
        assertEquals(6L, rep.allocations().stream().filter(a -> a.source().equals(new MaterialSource.ProducerOutput(di.id()))).mapToLong(MaterialAllocation::quantity).sum());
    }

    @Test void nestedDeferredInputsWaitForLaterProductionBeforeCompletingTheirConsumer() {
        var prod = joint("producer", Items.DIAMOND, Map.of(mat(Items.DIAMOND), 1L, mat(Items.EMERALD), 2L), dem(Items.COAL, 1));
        var first = rec("first_consumer", Items.GOLD_INGOT, 1, dem(Items.EMERALD, 1));
        var sec = rec("second_consumer", Items.IRON_INGOT, 1, dem(Items.DIAMOND, 1));
        var term = rec("terminal", Items.REDSTONE, 1, dem(Items.GOLD_INGOT, 1), dem(Items.IRON_INGOT, 1), cat(Items.SHEARS));
        var stock = Map.of(key(Items.COAL), 1L, key(Items.SHEARS), 1L);
        var res = plan(graph(prod, first, sec, term), stock, List.of(dem(Items.EMERALD, 1), dem(Items.REDSTONE, 1)));
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.EMERALD, 1), spec(Items.REDSTONE, 1)));
        assertEquals(4, rep.nodes().size());
        var pn = nodeOf(rep, prod.recipeId()); var fn = nodeOf(rep, first.recipeId());
        var ep = pn.outputs().stream().filter(o -> o.material().equals(MaterialKey.of(st(Items.EMERALD)))).findFirst().orElseThrow();
        assertEquals(1L, rep.allocations().stream().filter(a -> a.consumer().nodeId().equals(fn.id()) && a.source().equals(new MaterialSource.ProducerOutput(ep.id()))).mapToLong(MaterialAllocation::quantity).sum());
        assertEquals(Map.of(mat(Items.SHEARS), 1L), res.remaining()); assertTrue(rep.nodes().indexOf(pn) < rep.nodes().indexOf(fn));
    }

    @Test void coProductsHaveDistinctPortsOnOneProducerAndCorrectRootAllocations() {
        var outs = Map.of(mat(Items.DIAMOND), 1L, mat(Items.EMERALD), 1L);
        var di = joint("joint", Items.DIAMOND, outs, dem(Items.COAL, 1)); var em = joint("joint", Items.EMERALD, outs, dem(Items.COAL, 1));
        for (var ord : List.of(List.of(Items.DIAMOND, Items.EMERALD), List.of(Items.EMERALD, Items.DIAMOND))) {
            for (long c : List.of(1L, 7L, (long) Integer.MAX_VALUE + 10L)) {
                var stock = Map.of(key(Items.COAL), c);
                var rep = PurePlanGraphAdapter.toInputGraph(plan(graph(di, em), stock, ord.stream().map(i -> dem(i, c)).toList()), stock, ord.stream().map(i -> spec(i, c)).toList());
                assertEquals(c, rep.nodes().stream().mapToLong(CraftNode::executions).sum());
                assertEquals(c > Integer.MAX_VALUE ? 2 : 1, rep.nodes().size());
                assertTrue(rep.nodes().stream().allMatch(n -> n.outputs().size() == 2));
                for (var root : rep.rootDemands()) {
                    assertEquals(c, root.allocations().stream().mapToLong(RootAllocation::quantity).sum());
                    for (var a : root.allocations()) assertTrue(rep.nodes().stream().flatMap(n -> n.outputs().stream()).anyMatch(o -> o.material().equals(a.material()) && new MaterialSource.ProducerOutput(o.id()).equals(a.source())));
                }
            }
        }
    }

    @Test void splitRoutesAndSharedCoProductsReplayAcrossMultipleConsumers() {
        var outs = Map.of(mat(Items.DIAMOND), 2L, mat(Items.EMERALD), 1L);
        var f = joint("first", Items.DIAMOND, outs, dem(Items.COAL, 2)); var s = joint("second", Items.DIAMOND, outs, dem(Items.IRON_INGOT, 1));
        var cons = rec("consumer", Items.GOLD_INGOT, 1, dem(Items.DIAMOND, 3), dem(Items.EMERALD, 1));
        var stock = Map.of(key(Items.COAL), 6L, key(Items.IRON_INGOT), 2L);
        var res = plan(graph(f, s, cons), stock, List.of(dem(Items.DIAMOND, 7), dem(Items.GOLD_INGOT, 1), dem(Items.EMERALD, 3)));
        var rep = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.DIAMOND, 7), spec(Items.GOLD_INGOT, 1), spec(Items.EMERALD, 3)));
        assertEquals(Map.of(mat(Items.EMERALD), 1L), res.remaining());
        assertEquals(3L, rep.nodes().stream().filter(n -> n.recipeId().equals(f.recipeId())).mapToLong(CraftNode::executions).sum());
        assertEquals(2L, rep.nodes().stream().filter(n -> n.recipeId().equals(s.recipeId())).mapToLong(CraftNode::executions).sum());
        assertEquals(3, rep.rootDemands().size()); assertTrue(rep.allocations().stream().anyMatch(a -> a.source() instanceof MaterialSource.ProducerOutput));
    }

    @Test void mixedNbtPlanningAndExecutionGraphOnlyAllocateValidBranches() {
        var tagged = st(Items.DIAMOND); tagged.getOrCreateTag().putInt("level", 1);
        var plain = st(Items.DIAMOND); var ord = st(Items.EMERALD); ord.getOrCreateTag().putInt("irrelevant", 9);
        var pred = CompoundIngredient.of(StrictNBTIngredient.of(tagged), Ingredient.of(Items.EMERALD));
        var cons = rec("mixed_consumer", Items.BEACON, 1, ImmutableRecipeGraphProjector.projectIngredient(new ScaledIngredientSpec(pred, 1, InputConsumption.consumed())));
        var src = rec("mixed_tagged_source", tagged, 1, dem(Items.COAL, 1));
        var tgt = List.of(dem(Items.BEACON, 1));
        for (var g : List.of(graph(cons), graph(cons, src))) assertFalse(PureRecipePlanner.resolve(g, ImmutableRecipeGraphProjector.projectAvailability(Map.of(StackKey.of(plain, true), 1L)), tgt, 30).feasible());
        assertFalse(IngredientMatcher.test(pred, MaterialKey.of(plain)));
        for (var sel : List.of(tagged, ord)) {
            var stock = Map.of(StackKey.of(sel, true), 1L);
            var exec = PurePlanGraphAdapter.toOutputGraph(plan(graph(cons), stock, tgt), stock);
            var in = exec.nodes().get(0).inputs().get(0);
            assertInstanceOf(CompoundIngredient.class, in.ingredient());
            assertFalse(IngredientMatcher.test(in.ingredient(), MaterialKey.of(plain)));
            assertTrue(IngredientMatcher.test(in.ingredient(), MaterialKey.of(tagged)));
            assertTrue(IngredientMatcher.test(in.ingredient(), MaterialKey.of(ord)));
            assertEquals(MaterialKey.of(sel), exec.allocations().get(0).material());
        }
        var stock = Map.of(key(Items.COAL), 1L, StackKey.of(plain, true), 1L);
        var exec = PurePlanGraphAdapter.toOutputGraph(plan(graph(cons, src), stock, tgt), stock);
        assertEquals(List.of(src.recipeId(), cons.recipeId()), exec.nodes().stream().map(CraftNode::recipeId).toList());
        assertTrue(exec.allocations().stream().anyMatch(a -> a.source() instanceof MaterialSource.ProducerOutput && a.material().equals(MaterialKey.of(tagged))));
        assertFalse(exec.allocations().stream().anyMatch(a -> a.material().equals(MaterialKey.of(plain))));
    }

    @Test void wornToolCannotCoverFourOperationsButAProducedToolCanFinishThem() {
        var worn = st(Items.WOODEN_PICKAXE); worn.setDamageValue(worn.getMaxDamage() - 3);
        var fresh = st(Items.WOODEN_PICKAXE);
        var tgt = rec("wear", Items.DIAMOND, 1L, wear(fresh)); var mk = rec("make_tool", fresh, 1L, dem(Items.STICK, 1));
        var stock = Map.of(StackKey.of(worn, true), 1L, key(Items.STICK), 1L);
        var root = List.of(dem(Items.DIAMOND, 4));
        assertEquals(Feasibility.INFEASIBLE, PureRecipePlanner.resolve(graph(tgt), ImmutableRecipeGraphProjector.projectAvailability(stock), root, 30).feasibility());
        var res = plan(graph(tgt, mk), stock, root).withOutputTarget();
        var exec = PurePlanGraphAdapter.toOutputGraph(res, stock); CraftPlanValidator.validate(exec);
        assertEquals(List.of(tgt.recipeId(), tgt.recipeId(), tgt.recipeId(), mk.recipeId(), tgt.recipeId()), exec.nodes().stream().map(CraftNode::recipeId).toList());
        assertEquals(3L, exec.nodes().stream().flatMap(n -> n.outputs().stream()).filter(o -> o.kind() == OutputKind.DURABILITY_RETURN).count());
        assertEquals(1L, exec.allocations().stream().filter(a -> a.source() instanceof MaterialSource.InitialPool && a.material().item() == fresh.getItem()).mapToLong(MaterialAllocation::quantity).sum());
        assertEquals(3L, exec.allocations().stream().filter(a -> a.source() instanceof MaterialSource.ProducerOutput && a.material().item() == fresh.getItem()).mapToLong(MaterialAllocation::quantity).sum());
        assertEquals(1L, res.remaining().get(mat(withDamage(fresh, 1))));
    }

    @Test void transformedToolIsReusedAcrossRecipesAndRestoredOnSearchBacktrack() {
        var fresh = withDamage(st(Items.WOODEN_PICKAXE), 57); var dmg = withDamage(fresh, 58); var tool = wear(fresh);
        var f = rec("wear_first", Items.GOLD_INGOT, 1L, tool); var s = rec("wear_second", Items.IRON_INGOT, 1L, dem(Items.GOLD_INGOT, 1), tool);
        var fail = rec("wear_failing", Items.LAPIS_LAZULI, 1L, dem(Items.GOLD_INGOT, 1), dem(Items.COAL, 1));
        var fb = rec("wear_fallback", Items.LAPIS_LAZULI, 1L, dem(Items.IRON_INGOT, 1));
        var stock = Map.of(StackKey.of(fresh, true), 1L);
        var res = PureRecipePlanner.resolveConfigured(graph(f, s, fail, fb), ImmutableRecipeGraphProjector.projectAvailability(stock), List.of(dem(Items.LAPIS_LAZULI, 1)), 30, 1000, 100, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(res.feasible());
        var exec = PurePlanGraphAdapter.toInputGraph(res, stock, List.of(spec(Items.LAPIS_LAZULI, 1))); CraftPlanValidator.validate(exec);
        assertEquals(List.of(f.recipeId(), s.recipeId(), fb.recipeId()), exec.nodes().stream().map(CraftNode::recipeId).toList());
        assertTrue(exec.allocations().stream().anyMatch(a -> a.material().equals(MaterialKey.of(dmg)) && a.source() instanceof MaterialSource.ProducerOutput));
        assertFalse(res.remaining().containsKey(mat(fresh))); assertFalse(res.remaining().containsKey(mat(dmg)));
    }

    @Nested class DeepGraphContracts {
        @Test void projectedChainConsumesDefaultTaggedOutputsThroughFamilyDemands() {
            var fixture = new DeepPlanningFixture(1024, 1, false);
            var result = fixture.pure(true);
            assertTrue(result.feasible());
            assertTrue(result.remaining().isEmpty());
            var graph = fixture.executionGraph(result);
            CraftPlanValidator.validate(graph);
            assertEquals(1024, graph.nodes().size());
        }

        @Test void preservesSharedProducerAndMachineRoutesAcrossThePreviewPacket() {
            var fix = new DeepPlanningFixture(256, 4, true, true);
            var p = fix.pure(true); assertTrue(p.feasible());
            var g = fix.executionGraph(p); CraftPlanValidator.validate(g);
            assertEquals(260, g.nodes().size()); assertEquals(4, g.rootDemands().size()); assertTrue(g.unresolvedDemands().isEmpty());
            assertEquals(4, g.allocations().stream().filter(a -> a.source() instanceof MaterialSource.InitialPool).mapToLong(MaterialAllocation::quantity).sum());
            assertTrue(g.nodes().stream().anyMatch(n -> n.modTypeId().equals("test_machine")));
            var dec = roundTrip(new PlanResponse(true, "deep", st(Items.STICK), List.of(), Map.of(), List.of(), null, null, null, 0, 0, 0, List.of(), 1, null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null, PlanGraphProjection.from(g)), 1L);
            assertEquals(g.nodes().size(), dec.graph().nodes().size()); assertEquals(g.allocations().size(), dec.graph().edges().size());
            assertFalse(PlanTreeModel.from(dec).truncated());
        }

        @Test void deepShortageStaysSeparateFromSearchBudgetAndCannotBeExecuted() {
            var fix = new DeepPlanningFixture(512, 1, false);
            var miss = fix.pure(false);
            assertEquals(Feasibility.INFEASIBLE, miss.feasibility()); assertEquals(FailureReason.MISSING_INPUTS, miss.failureReason());
            assertEquals(ResourceLocation.parse("minecraft:stick"), miss.missing().get(0).alternatives().get(0).itemId());
            assertThrows(IllegalArgumentException.class, () -> fix.executionGraph(miss));
            var lim = fix.pure(true, 256, Long.MAX_VALUE); assertEquals(Status.STEP_LIMIT, lim.status()); assertEquals(Feasibility.UNKNOWN, lim.feasibility());
            var to = fix.pure(true, 4096, System.nanoTime() - 1); assertEquals(Status.TIME_LIMIT, to.status()); assertEquals(Feasibility.UNKNOWN, to.feasibility());
        }
    }

    @Nested class CuttingDurabilityContracts {
        @ParameterizedTest @CsvSource({"0,8,1", "249,8,2"})
        void reservesActualToolCapacityForTheSelectedCuttingProducer(int damage, int shards, long expectedTools) {
            ItemStack tool = withDamage(st(Items.IRON_PICKAXE), damage);
            var r = cuttingRecipe(1.0F); var h = new CuttingBoardRecipeHandler();
            var out = h.getResultItem(r, RegistryAccess.EMPTY); var ins = h.getIngredients(r);
            assertEquals(DemandRole.DURABILITY, ins.get(1).role());
            var bind = new FrozenInputTransition.Wear(ins.get(1).consumption().unitsPerOperation(), Map.of(ResourceLocation.parse("minecraft:iron_pickaxe"), tool.getMaxDamage()), false);
            var cutter = new RecipeNode(r.getId(), mat(out), out.getCount(), List.of(ImmutableRecipeGraphProjector.projectIngredient(ins.get(0)),
                    ImmutableRecipeGraphProjector.projectMaterialPredicate(ins.get(1).ingredient()).withTransition(bind, DemandRole.DURABILITY)),
                    "farmersdelight_cutting_board", ResourceLocation.parse("farmersdelight:cutting"));
            var stock = Map.of(StackKey.of(tool, true), expectedTools, new StackKey(Items.AMETHYST_BLOCK, null), 300L);
            var p = PureRecipePlanner.resolveConfigured(graph(rec("other_shard", out, 8, dem(Items.AMETHYST_BLOCK, 1)), cutter),
                    ImmutableRecipeGraphProjector.projectAvailability(stock),
                    List.of(ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(Items.AMETHYST_SHARD), shards))),
                    32, 20_000, 8_192, Long.MAX_VALUE, Map.of(cutter.output().itemId(), cutter.recipeId()), PlanningPreferences.empty());
            assertTrue(p.feasible());
            var exec = PurePlanGraphAdapter.toOutputGraph(p.withOutputTarget(), stock);
            assertEquals((shards + 3) / 4, exec.nodes().stream().mapToLong(CraftNode::executions).sum());
            assertTrue(exec.nodes().stream().allMatch(n -> n.recipeId().equals(r.getId())));
            assertEquals(expectedTools, exec.allocations().stream().filter(a -> a.material().item() == Items.IRON_PICKAXE && a.source() instanceof MaterialSource.InitialPool).mapToLong(MaterialAllocation::quantity).sum());
        }

        @Test void probabilisticCuttingOutputIsNotGuaranteedStockForTheNextNode() {
            var h = new CuttingBoardRecipeHandler(); var r = cuttingRecipe(0.35F);
            var out = h.getDeclaredOutputs(r, RegistryAccess.EMPTY).get(0);
            assertEquals(0L, out.guaranteedMinimum()); assertEquals(4L, out.maximumAmount()); assertFalse(h.hasDeterministicPrimaryOutput(r));
        }

        private CuttingBoardRecipe cuttingRecipe(float chance) {
            return new CuttingBoardRecipe(ResourceLocation.parse("farmersdelight:cutting/amethyst_block"), "",
                    Ingredient.of(Items.AMETHYST_BLOCK), Ingredient.of(Items.IRON_PICKAXE),
                    NonNullList.of(ChanceResult.EMPTY, new ChanceResult(new ItemStack(Items.AMETHYST_SHARD, 4), chance)), "");
        }
    }
}
