package com.huanghuang.rsintegration.crafting.plan;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.model.IngredientKey;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.client.MissingMaterialBookmarkList;
import com.huanghuang.rsintegration.crafting.service.PlanGraphProjection;
import com.huanghuang.rsintegration.crafting.service.PlanMaterialSummary;
import com.huanghuang.rsintegration.crafting.tree.PlanTreeModel;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Test;

import java.util.*;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static org.junit.jupiter.api.Assertions.*;

class PlanMaterialBillTest extends BootstrapTest {
    private static final ResourceLocation TARGET = id("target");

    private static ItemStack st(Item i) { return new ItemStack(i); }
    private static IngredientKey ik(Item i) { return IngredientKey.of(st(i)); }
    private static IngredientKey ik(ItemStack s) { return IngredientKey.of(s); }
    private static StackKey sk(ItemStack s) { return StackKey.of(s, true); }
    private static ItemStack taggedBook(String name) { ItemStack b = st(Items.ENCHANTED_BOOK); b.getOrCreateTag().putString("TestEnchantment", name); return b; }
    private static Map<Item, Long> mapOf(Item a, int ca, Item b, int cb) { var m = new LinkedHashMap<Item, Long>(); m.put(a, (long) ca); m.put(b, (long) cb); return m; }
    private static PlanStep catStep(String name, Item out, ItemStack... ins) {
        var roles = Collections.nCopies(ins.length, DemandRole.CATALYST);
        return new PlanStep(id(name), st(out), 1, List.of(ins), List.of(), null, 0, false, 0, 0, List.of(), roles);
    }
    private static PlanMaterialSummary.Result summarizeDiamond(ItemStack tgt, List<PlanStep> steps, int need, int avail) {
        return PlanMaterialSummary.summarize(Map.of(Items.DIAMOND, (long) need), Map.of(Items.DIAMOND, Ingredient.of(Items.DIAMOND)),
                Map.of(Items.DIAMOND, (long) avail), Map.of(new StackKey(Items.DIAMOND, null), (long) avail), tgt, steps, 1, null, false);
    }
    private static PlanMaterialSummary.Result intermediatePlan(int oreAvail, int ingotNet, boolean resMiss) {
        ItemStack tgt = st(Items.DIAMOND);
        var prod = new PlanStep(id("iron"), st(Items.IRON_INGOT), 2, List.of(st(Items.IRON_ORE)));
        var term = new PlanStep(TARGET, tgt, 1, List.of(new ItemStack(Items.IRON_INGOT, 2)));
        return PlanMaterialSummary.summarize(Map.of(Items.IRON_INGOT, (long) ingotNet, Items.IRON_ORE, 2L),
                Map.of(Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT), Items.IRON_ORE, Ingredient.of(Items.IRON_ORE)),
                Map.of(Items.IRON_ORE, (long) oreAvail), Map.of(new StackKey(Items.IRON_ORE, null), (long) oreAvail),
                tgt, List.of(prod, term), 1, null, resMiss);
    }

    @Test void timeoutBillCombinesConfirmedRootAndNodeAllocationsWithoutGuessingShortages() {
        var book = st(Items.BOOK); var v = book.copy(); v.getOrCreateTag().putString("variant", "chosen");
        var init = PlanGraphView.SourceView.fromInitial(); var prod = PlanGraphView.SourceView.fromProducer(0, 0);
        var g = new PlanGraphView(1, List.of(),
                List.of(new PlanGraphView.EdgeView(0, 0, init, v, 2), new PlanGraphView.EdgeView(0, 1, init, book, 1), new PlanGraphView.EdgeView(1, 0, prod, st(Items.IRON_INGOT), 8)),
                List.of(new PlanGraphView.RootView(v, 9, 6, List.of(new PlanGraphView.RootEdgeView(init, v, 3)))),
                List.of(new PlanGraphView.UnresolvedView(1, 1, st(Items.GOLD_INGOT), 4)), List.of());
        assertEquals(Map.of(ik(v), new PlanResponse.Availability(5, 12, 0), ik(book), new PlanResponse.Availability(1, 30, 0)),
                PlanMaterialBill.completedAllocations(g, Map.of(sk(v), 12L, sk(book), 30L)));
    }

    @Test void draftShowsUnallocatedMaterialsSeparatelyFromConfirmedShortages() {
        var book = st(Items.BOOK); var v = book.copy(); v.getOrCreateTag().putString("variant", "chosen");
        var g = new PlanGraphView(1, List.of(), List.of(),
                List.of(new PlanGraphView.RootView(v, 5, 3, List.of(new PlanGraphView.RootEdgeView(PlanGraphView.SourceView.fromInitial(), v, 2))),
                        PlanGraphProjection.pendingRoot(Ingredient.of(Items.BOOK), 11, DemandRole.CONSUMED)),
                List.of(new PlanGraphView.UnresolvedView(0, 0, book, 4), new PlanGraphView.UnresolvedView(0, 1, v, 2)), List.of());
        var plan = PlanResponse.incomplete(TARGET, st(Items.DIAMOND), 1, null, null, null, null, null, g, Map.of(sk(v), 7L), IntegrationDiagnostic.error(IntegrationDiagnosticCode.PLANNING_TIMEOUT));
        var dec = PlanResponsePacket.decodePayload(PlanResponsePacket.encodePayload(plan, 1L)).plan();
        assertEquals(Map.of(ik(v), 5L, ik(book), 4L), PlanMaterialBill.draftGaps(dec));
        assertEquals(Map.of(ik(book), 11L), PlanMaterialBill.pendingRoots(dec));
        assertEquals(Map.of(ik(v), new PlanResponse.Availability(2, 7, 0)), dec.materials());
        assertTrue(MissingMaterialBookmarkList.from(dec).isEmpty()); assertFalse(dec.canConfirmExecution());
    }

    @Test void missingRootIsBilledOnceAndFillingItsStockRequiresReplanning() {
        var iron = st(Items.IRON_INGOT);
        var g = new PlanGraphView(1, List.of(), List.of(), List.of(new PlanGraphView.RootView(iron, 5, 3, List.of(new PlanGraphView.RootEdgeView(PlanGraphView.SourceView.fromInitial(), iron, 2)))), List.of(), List.of());
        var bill = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.IRON_INGOT, 2L), Map.of(sk(iron), 2L), iron, List.of(), 1, g, true);
        assertEquals(new PlanResponse.Availability(5, 2, 3), bill.materials().get(ik(iron)));
        var inv = new PreviewInventoryModel(new PlanResponse(false, "", iron, List.of(), bill.materials(), List.of(), "test:target", null, null, 0, 0, 0, List.of(), 1, null, null, null, 0L, false, false, false, null, Set.of(), Map.of(), null, g));
        inv.update(ik(iron), 5); assertEquals(PreviewInventoryModel.Status.REPLAN, inv.status());
    }

    @Test void allRawMaterialsAvailableMakesZeroStockIntermediateReadyWithoutWarnings() {
        var r = intermediatePlan(2, 0, false); assertTrue(r.feasible());
        assertEquals(new PlanResponse.Availability(2, 0, 0), r.materials().get(ik(Items.IRON_INGOT)));
        var plan = new PlanResponse(true, "", st(Items.DIAMOND), List.of(), r.materials(), List.of(), TARGET.toString());
        assertTrue(MissingMaterialBookmarkList.textEntries(plan).isEmpty()); assertTrue(MissingMaterialBookmarkList.from(plan).isEmpty());
    }

    @Test void partiallyProducedIntermediateStillReportsItsExternalShortfall() {
        var r = intermediatePlan(2, 1, false); assertFalse(r.feasible()); assertEquals(1, r.materials().get(ik(Items.IRON_INGOT)).missingCount());
    }

    @Test void producerWithSameItemDoesNotSuppressExplicitResolverFailure() { assertFalse(intermediatePlan(2, 0, true).feasible()); }

    @Test void producedIntermediateHasNoExternalShortageAndRawShortageIsRetained() {
        var tgt = st(Items.DIAMOND);
        var prod = new PlanStep(id("iron"), st(Items.IRON_INGOT), 2, List.of(st(Items.IRON_ORE)));
        var term = new PlanStep(TARGET, tgt, 1, List.of(new ItemStack(Items.IRON_INGOT, 2)));
        var r = intermediatePlan(1, 0, false);
        assertFalse(r.feasible()); assertEquals(0, r.materials().get(ik(Items.IRON_INGOT)).missingCount()); assertEquals(1, r.materials().get(ik(Items.IRON_ORE)).missingCount());
        var plan = new PlanResponse(false, "", tgt, List.of(prod, term), r.materials(), List.of(), TARGET.toString());
        assertEquals(List.of(Items.IRON_ORE), MissingMaterialBookmarkList.from(plan).stream().map(ItemStack::getItem).toList());
    }

    @Test void keepsNetFeasibilitySeparateFromGrossTreeDemand() {
        var tgt = st(Items.DIAMOND);
        var r = PlanMaterialSummary.summarize(mapOf(Items.IRON_INGOT, 1, Items.DIAMOND, -2), Map.of(Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT)),
                Map.of(Items.IRON_INGOT, 1L), Map.of(new StackKey(Items.IRON_INGOT, null), 1L), tgt, List.of(new PlanStep(TARGET, tgt, 2, List.of(st(Items.IRON_INGOT)))), 2, null, false);
        assertTrue(r.feasible()); assertEquals(new PlanResponse.Availability(2, 1, 0), r.materials().get(ik(Items.IRON_INGOT)));
    }

    @Test void reusableCatalystIsNotMultipliedByBatchCount() {
        var tgt = st(Items.EMERALD);
        var step = new PlanStep(TARGET, tgt, 65, List.of(st(Items.DIAMOND), st(Items.IRON_INGOT)), List.of(), null, 0, false, 0, 0, List.of(), List.of(DemandRole.CATALYST, DemandRole.CONSUMED));
        var r = PlanMaterialSummary.summarize(mapOf(Items.DIAMOND, 1, Items.IRON_INGOT, 65),
                Map.of(Items.DIAMOND, Ingredient.of(Items.DIAMOND), Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT)),
                Map.of(Items.DIAMOND, 1L, Items.IRON_INGOT, 65L), Map.of(new StackKey(Items.DIAMOND, null), 1L, new StackKey(Items.IRON_INGOT, null), 65L),
                tgt, List.of(step), 65, null, false);
        assertEquals(1, step.totalInputCount(0, 65)); assertEquals(65, step.totalInputCount(1, 65));
        assertEquals(new PlanResponse.Availability(1, 1), r.materials().get(ik(Items.DIAMOND)));
        assertEquals(new PlanResponse.Availability(65, 65), r.materials().get(ik(Items.IRON_INGOT)));
    }

    @Test void sharedCatalystAcrossDifferentLegacyStepsCountsOnce() {
        var tgt = st(Items.EMERALD);
        var r = summarizeDiamond(tgt, List.of(catStep("make_iron", Items.IRON_NUGGET, st(Items.DIAMOND)), catStep("make_gold", Items.GOLD_NUGGET, st(Items.DIAMOND)),
                new PlanStep(TARGET, tgt, 1, List.of(st(Items.IRON_NUGGET), st(Items.GOLD_NUGGET)))), 1, 1);
        assertEquals(new PlanResponse.Availability(1, 1), r.materials().get(ik(Items.DIAMOND)));
    }

    @Test void catalystPeakKeepsMultipleSlotsRequiredByOneStep() {
        var tgt = st(Items.EMERALD);
        var r = summarizeDiamond(tgt, List.of(catStep("needs_two", Items.IRON_NUGGET, st(Items.DIAMOND), st(Items.DIAMOND)), catStep("needs_one", Items.GOLD_NUGGET, st(Items.DIAMOND)),
                new PlanStep(TARGET, tgt, 1, List.of(st(Items.IRON_NUGGET), st(Items.GOLD_NUGGET)))), 2, 2);
        assertEquals(new PlanResponse.Availability(2, 2), r.materials().get(ik(Items.DIAMOND)));
    }

    @Test void consumedDemandIsAddedToReusableCatalystPeak() {
        var tgt = st(Items.EMERALD);
        var term = new PlanStep(TARGET, tgt, 1, List.of(st(Items.IRON_NUGGET), st(Items.DIAMOND)), List.of(), null, 0, false, 0, 0, List.of(), List.of(DemandRole.CONSUMED, DemandRole.CONSUMED));
        var r = summarizeDiamond(tgt, List.of(catStep("catalyst_step", Items.IRON_NUGGET, st(Items.DIAMOND)), term), 2, 2);
        assertEquals(new PlanResponse.Availability(2, 2), r.materials().get(ik(Items.DIAMOND)));
    }

    @Test void graphCatalystPeakCombinesSlotsAndReusesStockForTheTerminal() {
        var diamond = st(Items.DIAMOND);
        var initial = PlanGraphView.SourceView.fromInitial();
        var quoted = new PlanGraphView.SourceView(true, -1, -1, id("source"));
        int catalyst = DemandRole.CATALYST.ordinal();
        var first = new PlanGraphView.NodeView(0, id("first"), "generic", 64, st(Items.IRON_INGOT),
                List.of(new PlanGraphView.InputView(0, diamond, 1, catalyst),
                        new PlanGraphView.InputView(1, diamond, 1, catalyst)), List.of());
        var second = new PlanGraphView.NodeView(1, id("second"), "generic", 64, st(Items.GOLD_INGOT),
                List.of(new PlanGraphView.InputView(0, diamond, 1, catalyst)), List.of());
        var graph = new PlanGraphView(1, List.of(first, second),
                List.of(new PlanGraphView.EdgeView(0, 0, initial, diamond, 1),
                        new PlanGraphView.EdgeView(0, 1, initial, diamond, 1),
                        new PlanGraphView.EdgeView(1, 0, initial, diamond, 1)),
                List.of(new PlanGraphView.RootView(diamond, 1, 0,
                                List.of(new PlanGraphView.RootEdgeView(initial, diamond, 1)), catalyst),
                        new PlanGraphView.RootView(diamond, 1, 0,
                                List.of(new PlanGraphView.RootEdgeView(quoted, diamond, 1)))),
                List.of(), List.of(0, 1));
        var bill = PlanMaterialSummary.buildGraphNetMaterials(graph, Map.of(sk(diamond), 2L));
        assertEquals(new PlanResponse.Availability(3, 3, 0), bill.get(ik(diamond)));
        assertEquals(Map.of(ik(diamond), 1L), graph.extensionAmounts());
    }

    @Test void graphCatalystShortagesKeepTheLargestUnallocatedOperationDemand() {
        var diamond = st(Items.DIAMOND);
        var initial = PlanGraphView.SourceView.fromInitial();
        int catalyst = DemandRole.CATALYST.ordinal();
        var first = new PlanGraphView.NodeView(0, id("first"), "generic", 1, st(Items.IRON_INGOT),
                List.of(new PlanGraphView.InputView(0, diamond, 2, catalyst)), List.of());
        var second = new PlanGraphView.NodeView(1, id("second"), "generic", 1, st(Items.GOLD_INGOT),
                List.of(new PlanGraphView.InputView(0, diamond, 3, catalyst)), List.of());
        var graph = new PlanGraphView(1, List.of(first, second),
                List.of(new PlanGraphView.EdgeView(0, 0, initial, diamond, 1),
                        new PlanGraphView.EdgeView(1, 0, initial, diamond, 1)),
                List.of(new PlanGraphView.RootView(diamond, 2, 1,
                        List.of(new PlanGraphView.RootEdgeView(initial, diamond, 1)), catalyst)),
                List.of(new PlanGraphView.UnresolvedView(0, 0, diamond, 1),
                        new PlanGraphView.UnresolvedView(1, 0, diamond, 2)), List.of(0, 1));
        assertEquals(new PlanResponse.Availability(3, 1, 2),
                PlanMaterialSummary.buildGraphNetMaterials(graph, Map.of(sk(diamond), 1L)).get(ik(diamond)));
    }

    @Test void graphCatalystsKeepNbtIdentityAndExcludeProducedAllocations() {
        var protection = taggedBook("protection");
        var mending = taggedBook("mending");
        var initial = PlanGraphView.SourceView.fromInitial();
        int catalyst = DemandRole.CATALYST.ordinal();
        var first = new PlanGraphView.NodeView(0, id("first"), "generic", 1, st(Items.IRON_INGOT),
                List.of(new PlanGraphView.InputView(0, protection, 1, catalyst),
                        new PlanGraphView.InputView(1, mending, 1, catalyst)), List.of());
        var second = new PlanGraphView.NodeView(1, id("second"), "generic", 1, st(Items.GOLD_INGOT),
                List.of(new PlanGraphView.InputView(0, protection, 2, catalyst),
                        new PlanGraphView.InputView(1, mending, 1, catalyst)), List.of());
        var graph = new PlanGraphView(1, List.of(first, second),
                List.of(new PlanGraphView.EdgeView(0, 0, initial, protection, 1),
                        new PlanGraphView.EdgeView(0, 1, initial, mending, 1),
                        new PlanGraphView.EdgeView(1, 0, PlanGraphView.SourceView.fromProducer(2, 0), protection, 2),
                        new PlanGraphView.EdgeView(1, 1, initial, mending, 1)),
                List.of(), List.of(), List.of(0, 1));
        assertEquals(Map.of(ik(protection), new PlanResponse.Availability(1, 1, 0),
                        ik(mending), new PlanResponse.Availability(1, 1, 0)),
                PlanMaterialSummary.buildGraphNetMaterials(graph, Map.of(sk(protection), 1L, sk(mending), 1L)));
    }

    @Test void selfAmplifyingTargetDisplaysOneSeedForRepeatedExecutions() {
        var s = new PlanStep(TARGET, new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2), 6,
                List.of(st(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), new ItemStack(Items.DIAMOND, 7), st(Items.NETHERRACK)));
        assertEquals(1, s.totalInputCount(0, 6)); assertEquals(42, s.totalInputCount(1, 6)); assertEquals(6, s.totalInputCount(2, 6));
    }

    @Test void mergesMultiOptionDemandAndOffsetsProducedTagMembers() {
        var r = PlanMaterialSummary.summarize(mapOf(Items.OAK_LOG, 2, Items.BIRCH_LOG, -1), Map.of(Items.OAK_LOG, Ingredient.of(Items.OAK_LOG, Items.BIRCH_LOG)),
                Map.of(Items.OAK_LOG, 0L, Items.BIRCH_LOG, 1L), Map.of(), st(Items.DIAMOND), List.of(), 1, null, false);
        assertTrue(r.feasible()); assertEquals(new PlanResponse.Availability(1, 1), r.materials().get(ik(Items.OAK_LOG)));
    }

    @Test void strictNbtDemandCountsOnlyMatchingStoredStacks() {
        var ch = st(Items.DIAMOND); ch.getOrCreateTag().putInt("charge", 80_000);
        var ot = st(Items.DIAMOND); ot.getOrCreateTag().putInt("charge", 1);
        var r = PlanMaterialSummary.summarize(Map.of(Items.DIAMOND, 2L), Map.of(Items.DIAMOND, StrictNBTIngredient.of(ch)),
                Map.of(Items.DIAMOND, 10L), Map.of(sk(ch), 1L, sk(ot), 9L), st(Items.EMERALD), List.of(), 1, null, false);
        assertFalse(r.feasible()); assertEquals(new PlanResponse.Availability(2, 1), r.materials().get(ik(ch)));
    }

    @Test void graphKeepsDifferentEnchantedBooksSeparateInBillAndTree() {
        ItemStack prot = taggedBook("protection"), mend = taggedBook("mending"), inf = taggedBook("infinity"), unb = taggedBook("unbreaking"), tgt = st(Items.DIAMOND);
        ResourceLocation rid = id("eternium"); var init = PlanGraphView.SourceView.fromInitial();
        var books = List.of(prot, mend, inf, unb);
        List<PlanGraphView.InputView> ins = new ArrayList<>(); List<PlanGraphView.EdgeView> edges = new ArrayList<>();
        for (int i = 0; i < books.size(); i++) { ins.add(new PlanGraphView.InputView(i, books.get(i), 1, DemandRole.CONSUMED.ordinal())); edges.add(new PlanGraphView.EdgeView(1, i, init, books.get(i), 1)); }
        var g = new PlanGraphView(1, List.of(new PlanGraphView.NodeView(1, rid, "generic", 1, tgt, ins, List.of(new PlanGraphView.OutputView(0, tgt, 1, 0)))), edges,
                List.of(new PlanGraphView.RootView(tgt, 1, 0, List.of(new PlanGraphView.RootEdgeView(new PlanGraphView.SourceView(false, 1, 0), tgt, 1)))), List.of(), List.of(1));
        var r = PlanMaterialSummary.summarize(Map.of(Items.ENCHANTED_BOOK, 4L), Map.of(Items.ENCHANTED_BOOK, StrictNBTIngredient.of(prot)),
                Map.of(Items.ENCHANTED_BOOK, 2L), Map.of(sk(mend), 1L, sk(unb), 1L), tgt, List.of(), 1, g, false);
        assertEquals(4, r.materials().keySet().stream().filter(k -> k.item() == Items.ENCHANTED_BOOK).count());
        assertEquals(1, r.materials().get(ik(prot)).missingCount()); assertEquals(0, r.materials().get(ik(mend)).missingCount());
        assertEquals(1, r.materials().get(ik(inf)).missingCount()); assertEquals(0, r.materials().get(ik(unb)).missingCount());
        var model = PlanTreeModel.from(new PlanResponse(true, "root", tgt, List.of(), r.materials(), List.of(), rid.toString(), null, null, 0, 0, 0, List.of(), 1, null, null, null, 0, false, false, false, null, Set.of(), Map.of(), null, g));
        assertEquals(4, model.root.children.size()); assertEquals(books.stream().map(IngredientKey::of).toList(), model.root.children.stream().map(c -> c.key).toList());
    }

    @Test void graphMaterialBillContainsOnlyInitialAndUnresolvedLeaves() {
        var tgt = st(Items.DIAMOND); var init = PlanGraphView.SourceView.fromInitial(); var prod = PlanGraphView.SourceView.fromProducer(1, 0);
        var n1 = new PlanGraphView.NodeView(1, id("make_ingot"), "generic", 1, st(Items.IRON_INGOT), List.of(new PlanGraphView.InputView(0, st(Items.IRON_ORE), 3, 0)), List.of(new PlanGraphView.OutputView(0, st(Items.IRON_INGOT), 2, 0)));
        var n2 = new PlanGraphView.NodeView(2, id("make_diamond"), "generic", 1, tgt, List.of(new PlanGraphView.InputView(0, st(Items.IRON_INGOT), 2, 0)), List.of(new PlanGraphView.OutputView(0, tgt, 1, 0)));
        var g = new PlanGraphView(1, List.of(n1, n2), List.of(new PlanGraphView.EdgeView(1, 0, init, st(Items.IRON_ORE), 3), new PlanGraphView.EdgeView(2, 0, prod, st(Items.IRON_INGOT), 2)),
                List.of(new PlanGraphView.RootView(tgt, 1, 0, List.of(new PlanGraphView.RootEdgeView(PlanGraphView.SourceView.fromProducer(2, 0), tgt, 1)))),
                List.of(new PlanGraphView.UnresolvedView(2, 0, st(Items.GOLD_INGOT), 2)), List.of(1, 2));
        var r = PlanMaterialSummary.summarize(Map.of(), Map.of(), Map.of(Items.IRON_ORE, 1L), Map.of(new StackKey(Items.IRON_ORE, null), 1L), tgt, List.of(), 1, g, false);
        assertEquals(Map.of(ik(Items.IRON_ORE), new PlanResponse.Availability(3, 1), ik(Items.GOLD_INGOT), new PlanResponse.Availability(2, 0)), r.materials());
        assertFalse(r.materials().containsKey(ik(Items.IRON_INGOT))); assertFalse(r.feasible());
    }

    @Test void legacyPlanFallbackAlsoKeepsStrictBookVariantsSeparate() {
        ItemStack prot = taggedBook("protection"), mend = taggedBook("mending"), inf = taggedBook("infinity"), unb = taggedBook("unbreaking");
        var r = PlanMaterialSummary.summarize(Map.of(Items.ENCHANTED_BOOK, 4L), Map.of(Items.ENCHANTED_BOOK, StrictNBTIngredient.of(prot)),
                Map.of(Items.ENCHANTED_BOOK, 2L), Map.of(sk(mend), 1L, sk(unb), 1L), st(Items.DIAMOND), List.of(new PlanStep(TARGET, st(Items.DIAMOND), 1, List.of(prot, mend, inf, unb))), 1, null, false);
        assertEquals(4, r.materials().keySet().stream().filter(k -> k.item() == Items.ENCHANTED_BOOK).count());
        assertEquals(1, r.materials().get(ik(prot)).missingCount()); assertEquals(1, r.materials().get(ik(inf)).missingCount());
    }

    @Test void legacyPlanHandlesTaggedInputWithoutIngredientSource() {
        ItemStack loot = taggedBook("looting"), mend = taggedBook("mending");
        var r = PlanMaterialSummary.summarize(Map.of(Items.ENCHANTED_BOOK, 1L), Map.of(), Map.of(Items.ENCHANTED_BOOK, 2L),
                Map.of(sk(loot), 1L, sk(mend), 1L), st(Items.DIAMOND), List.of(new PlanStep(TARGET, st(Items.DIAMOND), 1, List.of(loot))), 1, null, false);
        assertEquals(new PlanResponse.Availability(1, 1), r.materials().get(ik(loot)));
    }

    @Test void taggedVanillaIngredientCountsAllDamageAndNbtVariants() {
        var t = st(Items.IRON_HELMET); t.setDamageValue(10); var o = st(Items.IRON_HELMET); o.setDamageValue(80); o.getOrCreateTag().putString("modifier", "other");
        var r = PlanMaterialSummary.summarize(Map.of(Items.IRON_HELMET, 2L), Map.of(Items.IRON_HELMET, Ingredient.of(t)), Map.of(Items.IRON_HELMET, 2L),
                Map.of(sk(t), 1L, sk(o), 1L), st(Items.EMERALD), List.of(), 1, null, false);
        assertTrue(r.feasible()); assertEquals(new PlanResponse.Availability(2, 2), r.materials().get(ik(Items.IRON_HELMET)));
    }

    @Test void grossTreeDemandDoesNotTurnTaggedDisplayStackIntoStrictMaterial() {
        var disp = st(Items.IRON_HELMET); disp.setDamageValue(10); var stored = st(Items.IRON_HELMET); stored.setDamageValue(80); stored.getOrCreateTag().putString("modifier", "other");
        var r = PlanMaterialSummary.summarize(Map.of(Items.IRON_HELMET, 1L), Map.of(Items.IRON_HELMET, Ingredient.of(disp)), Map.of(Items.IRON_HELMET, 1L),
                Map.of(sk(stored), 1L), st(Items.EMERALD), List.of(new PlanStep(TARGET, st(Items.EMERALD), 1, List.of(disp))), 1, null, false);
        assertTrue(r.feasible()); assertEquals(new PlanResponse.Availability(1, 1), r.materials().get(ik(Items.IRON_HELMET))); assertEquals(1, r.materials().size());
    }

    @Test void reportsNonTargetOverproductionAsLeftovers() {
        var r = PlanMaterialSummary.summarize(mapOf(Items.DIAMOND, -1, Items.GOLD_INGOT, -3), Map.of(), Map.of(), Map.of(), st(Items.DIAMOND), List.of(), 1, null, false);
        assertEquals(Map.of(ik(Items.GOLD_INGOT), 3L), r.leftovers());
    }

    @Test void unknownTraceSourceIsNotTreatedAsPendingRootOrPartial() {
        var tgt = st(Items.DIAMOND);
        var unknown = new PlanStep.TraceInput(st(Items.IRON_INGOT), 2, DemandRole.CONSUMED, -1);
        assertEquals(PlanStep.TraceSource.UNKNOWN, unknown.source());
        var step = new PlanStep(TARGET, tgt, 1, List.of(new ItemStack(Items.IRON_INGOT, 2)))
                .withTraceInputs(List.of(unknown));
        var summary = PlanMaterialSummary.summarize(mapOf(Items.IRON_INGOT, 2, Items.GOLD_INGOT, -1),
                Map.of(Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT)),
                Map.of(Items.IRON_INGOT, 2L), Map.of(sk(st(Items.IRON_INGOT)), 2L),
                tgt, List.of(step), 1, null, false);
        assertTrue(summary.feasible());
        assertEquals(Map.of(ik(Items.GOLD_INGOT), 1L), summary.leftovers());
        var plan = new PlanResponse(summary.feasible(), "", tgt, List.of(step), summary.materials(), List.of(), TARGET.toString());
        assertTrue(PlanMaterialBill.pendingRoots(plan).isEmpty());
        var tree = PlanTreeModel.from(plan);
        assertEquals(1, tree.root.children.size());
        assertFalse(tree.root.children.get(0).pendingRoot);
        assertFalse(tree.root.viewTruncated);
    }

    @Test void pendingTraceSourceMarksPendingRootAndPartialSummary() {
        var tgt = st(Items.DIAMOND);
        var stock = new PlanStep.TraceInput(st(Items.IRON_INGOT), 2, DemandRole.CONSUMED, -1, PlanStep.TraceSource.STOCK, null);
        var pending = new PlanStep.TraceInput(st(Items.GOLD_INGOT), 3, DemandRole.CONSUMED, -1, PlanStep.TraceSource.PENDING, null);
        var step = new PlanStep(TARGET, tgt, 1, List.of(new ItemStack(Items.IRON_INGOT, 2), new ItemStack(Items.GOLD_INGOT, 3)))
                .withTraceInputs(List.of(stock, pending));
        var summary = PlanMaterialSummary.summarize(mapOf(Items.IRON_INGOT, 2, Items.EMERALD, -1),
                Map.of(Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT)),
                Map.of(Items.IRON_INGOT, 2L), Map.of(sk(st(Items.IRON_INGOT)), 2L),
                tgt, List.of(step), 1, null, false);
        assertFalse(summary.feasible());
        assertTrue(summary.leftovers().isEmpty());
        assertEquals(Map.of(ik(Items.IRON_INGOT), new PlanResponse.Availability(2, 2, 0)), summary.materials());
        var plan = new PlanResponse(summary.feasible(), "", tgt, List.of(step), summary.materials(), List.of(), TARGET.toString());
        assertEquals(Map.of(ik(Items.GOLD_INGOT), 3L), PlanMaterialBill.pendingRoots(plan));
        var tree = PlanTreeModel.from(plan);
        assertEquals(2, tree.root.children.size());
        assertFalse(tree.root.children.get(0).pendingRoot);
        assertTrue(tree.root.children.get(1).pendingRoot);
        assertTrue(tree.root.viewTruncated);
    }

    @Test void fullyTracedExtensionStepsAggregateAllocatedExternalsWithoutGhostShortages() {
        var tgt = st(Items.DIAMOND);
        var prod = new PlanStep(id("make_iron"), st(Items.IRON_INGOT), 2, List.of(st(Items.OAK_LOG)))
                .withTraceInputs(List.of(new PlanStep.TraceInput(st(Items.BIRCH_LOG), 2, DemandRole.CONSUMED, -1,
                        PlanStep.TraceSource.EXTENSION, id("ext_source"))));
        var term = new PlanStep(TARGET, tgt, 1, List.of(new ItemStack(Items.IRON_INGOT, 2), st(Items.COAL)))
                .withTraceInputs(List.of(
                        new PlanStep.TraceInput(st(Items.IRON_INGOT), 2, DemandRole.CONSUMED, 0),
                        new PlanStep.TraceInput(st(Items.COAL), 1, DemandRole.CONSUMED, -1, PlanStep.TraceSource.STOCK, null)));
        // 模拟旧物理估算遗留的标签代表物品和中间产物需求，完整追踪的扩展源步骤不应混入这些幽灵缺料行。
        var summary = PlanMaterialSummary.summarize(
                Map.of(Items.OAK_LOG, 2L, Items.IRON_INGOT, 1L, Items.COAL, 1L),
                Map.of(Items.OAK_LOG, Ingredient.of(Items.OAK_LOG, Items.BIRCH_LOG),
                        Items.IRON_INGOT, Ingredient.of(Items.IRON_INGOT),
                        Items.COAL, Ingredient.of(Items.COAL)),
                Map.of(Items.COAL, 1L), Map.of(sk(st(Items.COAL)), 1L),
                tgt, List.of(prod, term), 1, null, false);
        assertTrue(summary.feasible());
        assertEquals(Map.of(ik(Items.BIRCH_LOG), new PlanResponse.Availability(2, 2, 0),
                ik(Items.COAL), new PlanResponse.Availability(1, 1, 0)), summary.materials());
        assertFalse(summary.materials().containsKey(ik(Items.OAK_LOG)));
        assertFalse(summary.materials().containsKey(ik(Items.IRON_INGOT)));
    }
}
