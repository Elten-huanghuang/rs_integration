package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;

import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.mods.ironsspellbooks.InkFluidTestFixtures;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.*;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.MaterialLocks;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.feature.pattern.PatternDependencyBoundaries;
import com.huanghuang.rsintegration.feature.pattern.lookup.PatternRequest;
import com.huanghuang.rsintegration.crafting.service.PreviewBindingCapture;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.Level;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.minecraftforge.common.crafting.StrictNBTIngredient;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.ArrayList;
import java.util.function.Function;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.huanghuang.rsintegration.testutil.RsiTestKit.id;
import static com.huanghuang.rsintegration.testutil.RsiTestKit.mcMat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.ArgumentMatchers.nullable;

class ImmutableRecipeGraphProjectorTest extends BootstrapTest {
    private static IngredientRef any(MaterialRef m) { return new IngredientRef(List.of(m), 1, NbtMatchMode.ANY); }
    private static MaterialRef sword(String nbt) { return new MaterialRef(ResourceLocation.parse("minecraft:diamond_sword"), nbt); }
    private static MaterialRef testMat(String path) { return new MaterialRef(id(path), ""); }

    @Test
    void reorderedOutputsRejectUnknownKeysAndKeepMapViewsConsistent() {
        MaterialRef output = testMat("output");
        RecipeNode first = new RecipeNode(id("first"), output, 1, List.of());
        RecipeNode second = new RecipeNode(id("second"), output, 2, List.of());
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(output, List.of(first, second)));

        assertThrows(IllegalArgumentException.class,
                () -> graph.withReorderedOutputs(Map.of(testMat("unknown"), List.of(first))));
        var reordered = graph.withReorderedOutputs(Map.of(output, List.of(second, first)));
        Map<MaterialRef, List<RecipeNode>> expected = Map.of(output, List.of(second, first));
        assertEquals(expected, reordered.recipesByOutput());
        assertEquals(expected.entrySet(), reordered.recipesByOutput().entrySet());
        assertEquals(expected.keySet(), reordered.recipesByOutput().keySet());
        assertEquals(1, reordered.recipesByOutput().size());
        assertEquals(List.of(first, second), graph.recipesByOutput().get(output));
        assertSame(graph, reordered.outputKeySource());
    }

    @Test
    void transitionRecipesFollowOverriddenBucketsAndKeepOtherOccurrences() {
        MaterialRef output = testMat("transition_output"), alias = testMat("transition_alias");
        MaterialRef vessel = testMat("transition_vessel"), remainder = testMat("transition_remainder");
        var input = new IngredientRef(List.of(vessel), 1).withTransition(
                new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(remainder, 1)),
                DemandRole.CONSUMED);
        var transition = new RecipeNode(id("transition"), output, 1, List.of(input));
        var plain = new RecipeNode(id("plain"), output, 1, List.of());
        var graph = new ImmutableRecipeGraph(Map.of(
                output, List.of(transition, plain), alias, List.of(transition)));
        assertEquals(2, graph.transitionRecipes().size());

        var reordered = graph.withReorderedOutputs(Map.of(output, List.of(plain, transition)));
        assertSame(graph.transitionRecipes(), reordered.transitionRecipes());
        var removedOnce = reordered.withReorderedOutputs(Map.of(output, List.of(plain)));
        assertEquals(List.of(transition), removedOnce.transitionRecipes());
        var removedAll = removedOnce.withReorderedOutputs(Map.of(alias, List.of()));
        assertTrue(removedAll.transitionRecipes().isEmpty());
        var restored = removedAll.withReorderedOutputs(Map.of(output, List.of(plain, transition)));
        assertEquals(List.of(transition), restored.transitionRecipes());
        assertEquals(2, graph.transitionRecipes().size());

        assertTrue(restored.withFilteredOutputs(Map.of(output, List.of(plain))).transitionRecipes().isEmpty());
        assertEquals(List.of(transition),
                restored.withFilteredOutputs(Map.of(output, List.of(transition))).transitionRecipes());
    }

    @Nested class RequestPredicates {
        @Test void displaylessInputUsesOnlyVerifiedStockAndGuaranteedOutputs() {
            var pred = new Ingredient(Stream.empty()) {
                @Override public boolean test(ItemStack s) { return s != null && s.is(Items.IRON_INGOT) && s.getTag() != null && s.getTag().getBoolean("verified"); }
            };
            var spec = ScaledIngredientSpec.of(new IngredientSpec(pred, 1), 2);
            var plain = new ItemStack(Items.IRON_INGOT); var marked = plain.copy(); marked.getOrCreateTag().putBoolean("verified", true);
            var exp = ImmutableRecipeGraphProjector.material(marked, true);
            var prod = new RecipeNode(id("verified_ingot"), exp, 1, List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(plain, true)), 1)));
            var g = new ImmutableRecipeGraph(Map.of(exp, List.of(prod)));
            assertFalse(spec.isEmpty()); assertNull(ImmutableRecipeGraphProjector.projectIngredient(spec));
            assertNull(ImmutableRecipeGraphProjector.freezeRequestIngredient(spec, List.of(StackKey.of(plain, true)), List.of(), new ImmutableRecipeGraph(Map.of()), () -> {}));
            var frozen = ImmutableRecipeGraphProjector.freezeRequestIngredient(spec, List.of(StackKey.of(plain, true)), List.of(), g, () -> {});
            assertNotNull(frozen); assertEquals(List.of(exp), frozen.alternatives());
            assertEquals(NbtMatchMode.STACK_IDENTITY, frozen.nbtMatchMode()); assertEquals(2, frozen.count());
        }
    }

    @Test void matchingBucketKeepsBothProducersAndOnlySpecializesTargetableDynamicOutputs() {
        var wanted = sword("{grade:1}"); var other = sword("{grade:2}"); var unk = new MaterialRef(wanted.itemId(), "", true);
        var ins = List.of(any(sword("")));
        var f = new RecipeNode(id("a"), wanted, 1, ins); var s = new RecipeNode(id("b"), wanted, 2, ins);
        var w = new RecipeNode(id("c"), other, 1, ins); var op = new RecipeNode(id("d"), unk, 1, ins);
        var dyn = new RecipeNode(id("e"), unk, 1, ins, "generic", ResourceLocation.parse("minecraft:crafting"), List.of(), false, true);
        var res = ImmutableRecipeGraphProjector.candidates(new ImmutableRecipeGraph(Map.of(wanted, List.of(s, f), other, List.of(w), unk, List.of(op, dyn))), wanted, NbtMatchMode.EXACT);
        assertEquals(List.of(s, f), res.stream().filter(n -> n == f || n == s).toList()); assertEquals(3, res.size());
        assertTrue(res.stream().anyMatch(n -> n.recipeId().equals(dyn.recipeId()) && n.output().equals(wanted)));
    }

    @Test void installedStampContextLeavesCopperShortageVisibleInRecursiveGraph() {
        var rid = ResourceLocation.parse("embers:stamping/copper_aspectus");
        MaterialRef cop = mcMat("copper_ingot"), stamp = mcMat("gold_nugget"), out = mcMat("diamond");
        var copIn = new IngredientRef(List.of(cop), 1); var stampIn = new IngredientRef(List.of(stamp), 1, NbtMatchMode.ANY, DemandRole.CATALYST);
        var pub = new ImmutableRecipeGraph(Map.of(out, List.of(new RecipeNode(rid, out, 1, List.of(copIn, stampIn), "embers_stamper", ResourceLocation.parse("embers:stamping")))));
        var ctx = ImmutableRecipeGraphProjector.withRecipeInputs(pub, Map.of(rid, List.of(copIn)));
        assertEquals(2, pub.recipesById().get(rid).inputs().size()); assertEquals(List.of(copIn), ctx.recipesById().get(rid).inputs());
        assertEquals("embers_stamper", ctx.recipesById().get(rid).modTypeId());
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, PureDemandTreeInspector.inspect(ctx, Map.of(), rid, 1).status());
        var miss = PureRecipePlanner.resolve(ctx, Map.of(), ctx.recipesById().get(rid).inputs(), 16);
        assertFalse(miss.feasible()); assertEquals(cop, miss.missing().get(0).alternatives().get(0));
        assertTrue(PureRecipePlanner.resolve(ctx, Map.of(cop, 1), ctx.recipesById().get(rid).inputs(), 16).feasible());
    }

    @Test void missingCopperBehindMoltenFluidKeepsMixerTreeAvailable() {
        var mixerId = ResourceLocation.parse("embers:mixing/molten_dawnstone"); var fluidId = ResourceLocation.parse("rs_integration:alchemist_ink_fluid");
        MaterialRef cop = mcMat("copper_ingot"), mc = new MaterialRef(fluidId, "{Amount:1,FluidName:\"embers:molten_copper\"}"),
                mg = new MaterialRef(fluidId, "{Amount:1,FluidName:\"embers:molten_gold\"}"), md = new MaterialRef(fluidId, "{Amount:1,FluidName:\"embers:molten_dawnstone\"}");
        var melter = new RecipeNode(ResourceLocation.parse("embers:melting/copper_ingot"), mc, 144, List.of(any(cop)), "embers_melter", ResourceLocation.parse("embers:melting"));
        var mixer = new RecipeNode(mixerId, md, 4000, List.of(new IngredientRef(List.of(mc), 2000, NbtMatchMode.EXACT), new IngredientRef(List.of(mg), 2000, NbtMatchMode.EXACT)), "embers_mixer", ResourceLocation.parse("embers:mixing"));
        var g = new ImmutableRecipeGraph(Map.of(mc, List.of(melter), md, List.of(mixer))); var avail = Map.of(mg, 16_000);
        var rt = PureDemandTreeInspector.inspect(g, avail, mixerId, 8);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, rt.status()); assertEquals(cop, rt.unresolved());
        var plan = PureRecipePlanner.resolve(g, avail, List.of(mixer.inputs().get(0).withCount(16_000), mixer.inputs().get(1).withCount(16_000)), 4096);
        assertFalse(plan.feasible()); assertTrue(plan.missing().stream().anyMatch(i -> i.alternatives().contains(cop)));
    }

    @Test void projectsReusableCatalystAndPreservesItsRole() {
        var p = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(Items.IRON_BLOCK), 1, DemandRole.CATALYST));
        assertNotNull(p); assertEquals(DemandRole.CATALYST, p.role()); assertEquals(1, p.count());
    }

    @Test void containerReturningInputProjectsAsPerExecutionConsumption() {
        var p = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(Items.WATER_BUCKET), 3, DemandRole.CONTAINER_RETURNING));
        assertNotNull(p); assertEquals(3, p.count()); assertEquals(DemandRole.CONTAINER_RETURNING, p.role());
        assertEquals(ResourceLocation.parse("minecraft:water_bucket"), p.alternatives().get(0).itemId());
    }

    @Test void transformedInputRemainsTypedOnly() {
        assertNull(ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(Items.SHEARS), 1, DemandRole.TRANSFORMED)));
    }

    @Test void containerReturningRecipeStaysOnPureMissingMaterialRoute() {
        var rid = id("returned_container");
        var p = ImmutableRecipeGraphProjector.projectRecipe(rid, new ItemStack(Items.DIAMOND), List.of(new IngredientSpec(Ingredient.of(Items.WATER_BUCKET), 1, DemandRole.CONTAINER_RETURNING)), "generic", ResourceLocation.parse("minecraft:crafting"));
        assertNotNull(p);
        var rt = PureDemandTreeInspector.inspect(new ImmutableRecipeGraph(Map.of(p.output(), List.of(p))), Map.of(), rid, 1);
        assertEquals(PureDemandTreeInspector.Status.MISSING_MATERIALS, rt.status()); assertTrue(rt.pureCompatible());
        assertEquals(ResourceLocation.parse("minecraft:water_bucket"), rt.unresolved().itemId());
    }

    @Test void vanillaIngredientDoesNotProjectDisplayNbtOrDamageAsARequirement() {
        var d = new ItemStack(Items.IRON_HELMET); d.setDamageValue(37);
        assertTrue(ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(Ingredient.of(d), 1)).alternatives().get(0).nbt().isEmpty());
    }

    @Test void strictIngredientStillProjectsExactNbt() {
        var d = new ItemStack(Items.IRON_HELMET); d.setDamageValue(37);
        var p = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(d), 1));
        assertEquals(d.getTag().toString(), p.alternatives().get(0).nbt()); assertEquals(NbtMatchMode.EXACT, p.nbtMatchMode());
    }

    @Test void craftTweakerPartialTagAcceptsSupersetNbtWithoutAcceptingWrongValue() {
        assertTrue(ImmutableRecipeGraphProjector.isPartialNbtIngredientClass("com.blamejared.crafttweaker.api.ingredient.type.IngredientPartialTag"));
        var p = new IngredientRef(List.of(sword("{level:1}")), 1, NbtMatchMode.PARTIAL); assertEquals(NbtMatchMode.PARTIAL, p.nbtMatchMode());
        MaterialRef sup = sword("{level:1,owner:\"player\"}"), wrong = sword("{level:2,owner:\"player\"}");
        var b = ImmutableRecipeGraphProjector.bindIngredient(p, Map.of(sup, 1, wrong, 1));
        assertTrue(b.alternatives().contains(sup)); assertFalse(b.alternatives().contains(wrong));
    }

    @Test void duplicateAlternativesDoNotHideAReallyAddedInventoryVariant() {
        MaterialRef exp = sword("{level:1}"), act = sword("{level:1,owner:\"player\"}");
        assertEquals(List.of(exp, act), ImmutableRecipeGraphProjector.bindIngredient(new IngredientRef(List.of(exp, exp), 1, NbtMatchMode.PARTIAL), Map.of(act, 1)).alternatives());
    }

    @Test void findsPartialTagInsideCraftTweakerWrapperJson() {
        assertTrue(ImmutableRecipeGraphProjector.containsPartialTagType(JsonParser.parseString(
                "{\"type\":\"crafttweaker:transformed\",\"ingredient\":{\"type\":\"crafttweaker:conditioned\",\"ingredient\":{\"type\":\"crafttweaker:partial_tag\",\"item\":\"minecraft:diamond_sword\"}}}")));
        assertFalse(ImmutableRecipeGraphProjector.containsPartialTagType(JsonParser.parseString("{\"type\":\"forge:nbt\",\"item\":\"minecraft:diamond_sword\"}")));
    }

    @Test void strictNbtDoesNotBindAStackWithExtraData() {
        var exp = new ItemStack(Items.DIAMOND_SWORD); CompoundTag t = new CompoundTag(); t.putInt("level", 1); exp.setTag(t);
        var p = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(exp), 1));
        MaterialRef sup = sword("{level:1,owner:\"player\"}");
        assertFalse(ImmutableRecipeGraphProjector.bindIngredient(p, Map.of(sup, 1)).alternatives().contains(sup));
    }

    @Test void partialNbtBindingMakesTheBackgroundPlanFeasible() {
        var out = mcMat("nether_star"); var rid = id("partial_nbt");
        var g = new ImmutableRecipeGraph(Map.of(out, List.of(new RecipeNode(rid, out, 1, List.of(new IngredientRef(List.of(sword("{level:1}")), 1, NbtMatchMode.PARTIAL))))));
        var stock = Map.of(sword("{level:1,owner:\"player\"}"), 1);
        var bound = ImmutableRecipeGraphProjector.bindAvailability(g, stock);
        assertTrue(PureRecipePlanner.resolve(bound, stock, bound.recipesById().get(rid).inputs(), 8).feasible());
    }

    @Test void taggedAvailabilityIsNotDuplicatedAsTaglessStock() {
        var p = ImmutableRecipeGraphProjector.projectAvailability(Map.of(new StackKey(Items.DIAMOND_SWORD, "{level:1}"), 1L));
        assertEquals(1, p.size()); assertEquals(1L, p.get(sword("{level:1}")));
    }

    @Test void genericProjectionCarriesTypedExecutionMetadata() {
        var type = ResourceLocation.parse("minecraft:smithing");
        var p = ImmutableRecipeGraphProjector.projectRecipe(id("smithing_intermediate"), new ItemStack(Items.DIAMOND), List.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 1)), "smithing", type);
        assertEquals("smithing", p.modTypeId()); assertEquals(type, p.recipeTypeId()); assertEquals(NbtMatchMode.ANY, p.inputs().get(0).nbtMatchMode());
    }

    @Test void stockOnlyPortsDoNotAskForDynamicProducersButKeepTheirDemand() {
        MaterialRef out = testMat("meal"), food = testMat("reserved_food"), req = testMat("fixed_input"), up = testMat("upstream");
        var rid = id("pot"); var root = new RecipeNode(rid, out, 1, List.of(any(food).withPolicy(false, null), any(req)));
        var prod = new RecipeNode(id("producer"), req, 1, List.of(any(up)));
        var g = ImmutableRecipeGraphProjector.captureDynamicTarget(new ImmutableRecipeGraph(Map.of()), root, List.of(), new DynamicTargetRecipeProvider.CaptureBudget(),
                i -> { assertNotEquals(food.itemId(), i); return i.equals(req.itemId()) ? List.of(prod) : List.of(); });
        var roots = g.recipesById().get(rid).inputs();
        assertTrue(PureRecipePlanner.resolve(g, Map.of(food, 1, up, 1), roots, 10).feasible());
        var miss = PureRecipePlanner.resolve(g, Map.of(up, 1), roots, 10);
        assertFalse(miss.feasible()); assertTrue(miss.missing().stream().anyMatch(i -> i.alternatives().contains(food)));
    }

    @Test void fixedTerminalCanKeepWideStaticDependenciesWithoutSpendingDynamicMatchBudget() {
        MaterialRef out = testMat("terminal_result"), comp = testMat("terminal_component"), raw = testMat("raw");
        var root = new RecipeNode(id("terminal"), out, 1, List.of(any(comp)));
        var broad = new IngredientRef(IntStream.range(0, 600).mapToObj(i -> testMat("family_" + i)).toList(), 1, NbtMatchMode.ANY);
        var prods = Stream.concat(Stream.of(new RecipeNode(id("make_component"), comp, 1, List.of(any(raw)))),
                IntStream.range(0, 40).mapToObj(i -> new RecipeNode(id("other_" + i), comp, 1, List.of(broad)))).toList();
        var cat = new ImmutableRecipeGraph(Map.of(comp, prods));
        try {
            ImmutableRecipeGraphProjector.publishCompiled(null, 1L, cat, 0L);
            var frozen = ImmutableRecipeGraphProjector.captureDynamicTarget(cat, root, List.of(), new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L));
            assertEquals(prods.size(), frozen.recipesByOutput().get(comp).size());
            assertTrue(PureRecipePlanner.resolve(frozen, Map.of(raw, 1), root.inputs(), 10).feasible());
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }

    @Test void graphTraversalStillStopsAtTheDeadlineAndDynamicSearchStillHasAWorkLimit() {
        var time = new AtomicLong(); var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
        for (int i = 0; i < 20_000; i++) budget.checkpoint();
        budget.checkpointTraversal();
        var workLimit = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, budget::checkpoint);
        assertFalse(workLimit.timedOut());
        assertTrue(workLimit.getMessage().contains("扫描工作量"));
        time.set(100_000_000L);
        var deadline = assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, budget::checkpointTraversal);
        assertTrue(deadline.timedOut());
        assertTrue(deadline.getMessage().contains("主线程耗时"));
    }

    @Nested class PatternBoundaries {
        private PatternBoundary boundary(ItemStack stack) {
            return new PatternBoundary(PatternTarget.of(stack), false);
        }

        @Test void sameResourceOrdinaryAndDelegatedConsumersKeepTheirOwnEdgesInBothOrders() {
            var board = testMat("board");
            var first = testMat("first");
            var second = testMat("second");
            var end = testMat("end");
            var deep = testMat("deep");
            var ordinary = new RecipeNode(id("ordinary"), first, 1, List.of(any(board)));
            var delegated = new RecipeNode(id("delegated"), second, 1, List.of(any(board)));
            var producer = new RecipeNode(id("produce_board"), board, 1, List.of(any(deep)));
            var nativeBoundary = boundary(new ItemStack(Items.IRON_INGOT));
            for (boolean reverse : List.of(false, true)) {
                var inputs = reverse ? List.of(any(second), any(first)) : List.of(any(first), any(second));
                var root = new RecipeNode(id("root"), end, 1, inputs);
                var graph = new ImmutableRecipeGraph(Map.of(end, List.of(root), first, List.of(ordinary),
                        second, List.of(delegated), board, List.of(producer)));
                var dynamicCalls = new HashMap<ResourceLocation, Integer>();
                var cut = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, root.recipeId(), item -> {
                    dynamicCalls.merge(item, 1, Integer::sum);
                    return List.of();
                }, (consumer, port, input) -> consumer.recipeId().equals(delegated.recipeId()) ? nativeBoundary : null);
                assertTrue(cut.requestLocal());
                assertTrue(cut.hasPatternBoundaries());
                assertNull(cut.recipesById().get(ordinary.recipeId()).inputs().get(0).patternBoundary());
                assertEquals(nativeBoundary, cut.recipesById().get(delegated.recipeId()).inputs().get(0).patternBoundary());
                assertTrue(cut.recipesById().containsKey(producer.recipeId()));
                assertEquals(1, dynamicCalls.get(board.itemId()));
                var scopedAgain = ImmutableRecipeGraphProjector.restrictToDependencies(cut, root.recipeId());
                assertEquals(nativeBoundary, scopedAgain.recipesById().get(delegated.recipeId()).inputs().get(0).patternBoundary());
            }
        }

        @Test void exactSiblingVariantCannotBringDelegatedVariantBackThroughSameRecipeId() {
            var red = sword("{color:1}");
            var blue = sword("{color:2}");
            var redOnly = testMat("red_only");
            var blueOnly = testMat("blue_only");
            var end = testMat("end");
            var redProducer = new RecipeNode(id("variant_producer"), red, 1, List.of(any(redOnly)));
            var blueProducer = new RecipeNode(id("variant_producer"), blue, 1, List.of(any(blueOnly)));
            var redInput = new IngredientRef(List.of(red), 1, NbtMatchMode.STACK_IDENTITY);
            var blueInput = new IngredientRef(List.of(blue), 1, NbtMatchMode.STACK_IDENTITY);
            var target = new ItemStack(Items.DIAMOND_SWORD);
            target.getOrCreateTag().putInt("color", 1);
            var nativeBoundary = boundary(target);
            for (var requirements : List.of(List.of(redInput, blueInput), List.of(blueInput, redInput))) {
                var root = new RecipeNode(id("root"), end, 1, requirements);
                // canonical 指向红色，蓝色不能仅凭同 ID 把它带回局部图。
                var graph = new ImmutableRecipeGraph(Map.of(end, List.of(root), red, List.of(redProducer), blue, List.of(blueProducer)),
                        Map.of(root.recipeId(), root, redProducer.recipeId(), redProducer));
                var calls = new HashMap<ResourceLocation, Integer>();
                var cut = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, root.recipeId(), material -> {
                    calls.merge(material, 1, Integer::sum);
                    return List.of();
                }, (consumer, port, input) -> input.alternatives().equals(List.of(red)) ? nativeBoundary : null);
                assertTrue(cut.hasPatternBoundaries());
                assertFalse(cut.recipesByOutput().containsKey(red));
                assertEquals(List.of(blueProducer), cut.recipesByOutput().get(blue));
                assertEquals(blue, cut.recipesById().get(redProducer.recipeId()).output());
                assertFalse(calls.containsKey(redOnly.itemId()));
                assertEquals(1, calls.get(blueOnly.itemId()));
            }
        }

        @Test void hundredConsumersCutDeepSharedBranchBeforeDynamicLookupInBothCaptureModes() {
            var board = testMat("common");
            var end = testMat("end");
            var candidates = new HashMap<MaterialRef, List<RecipeNode>>();
            var inputs = new ArrayList<IngredientRef>();
            for (int i = 0; i < 100; i++) {
                var piece = testMat("part_" + i);
                inputs.add(any(piece));
                candidates.put(piece, List.of(new RecipeNode(id("assemble_" + i), piece, 1, List.of(any(board)))));
            }
            var root = new RecipeNode(id("root"), end, 1, inputs);
            candidates.put(end, List.of(root));
            candidates.put(board, List.of(new RecipeNode(id("deep_make"), board, 1, List.of(any(testMat("never_read"))))));
            var graph = new ImmutableRecipeGraph(candidates);
            var nativeBoundary = boundary(new ItemStack(Items.IRON_INGOT));
            var decisions = new AtomicLong();
            RecipeDependencyCapture.BoundaryResolver resolver = (consumer, port, input) -> {
                if (!input.alternatives().equals(List.of(board))) return null;
                decisions.incrementAndGet();
                return nativeBoundary;
            };
            var calls = new AtomicLong();
            Function<ResourceLocation, List<RecipeNode>> lookup = item -> {
                assertNotEquals(board.itemId(), item);
                assertNotEquals(testMat("never_read").itemId(), item);
                calls.incrementAndGet();
                return List.of();
            };
            var sync = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, root.recipeId(), lookup, resolver);
            assertEquals(100L, decisions.get());
            assertEquals(100L, calls.get());
            assertEquals(101, sync.recipesById().size());
            assertFalse(sync.recipesByOutput().containsKey(board));
            assertTrue(sync.hasPatternBoundaries());
            decisions.set(0);
            calls.set(0);
            var sliced = ImmutableRecipeGraphProjector.startDynamicTargetCapture(graph, root, List.of(),
                    new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L), lookup, null, resolver);
            while (true) {
                var operations = new AtomicLong(17L);
                if (sliced.advance(() -> operations.getAndDecrement() > 0L)) break;
            }
            assertEquals(100L, decisions.get());
            assertEquals(100L, calls.get());
            assertEquals(sync.recipesByOutput(), sliced.result().recipesByOutput());
            assertTrue(sliced.result().hasPatternBoundaries());
        }

        @Test void contextualRawIdentityChangeIsNeverHiddenByOrdinaryIngredientEquality() {
            ItemStack absent = new ItemStack(Items.IRON_INGOT);
            ItemStack empty = absent.copy();
            empty.setTag(new CompoundTag());
            var absentInput = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(absent), 1));
            var emptyInput = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(empty), 1));
            assertEquals(absentInput, emptyInput);
            var target = boundary(empty);
            var product = absentInput.alternatives().get(0);
            var ordinary = new RecipeNode(id("ordinary"), product, 1L, List.of(any(testMat("ore"))));
            var catalog = new ImmutableRecipeGraph(Map.of(product, List.of(ordinary)));
            // 同一配方 ID 的冻结上下文先改变真实标签，再进行样板点查。
            for (var before : List.of(absentInput, emptyInput)) {
                var after = before.rawTagIdentity() == RawTagIdentity.ABSENT ? emptyInput : absentInput;
                var root = new RecipeNode(id("contextual"), testMat("result"), 1L, List.of(before));
                var capture = ImmutableRecipeGraphProjector.captureDynamicTarget(catalog, root, List.of(),
                        new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L), null,
                        node -> node.recipeId().equals(root.recipeId()) ? List.of(after) : null,
                        (consumer, port, input) -> input.rawTagIdentity() == RawTagIdentity.EMPTY ? target : null);
                var actual = capture.recipesById().get(root.recipeId()).inputs().get(0);
                assertEquals(after.rawTagIdentity(), actual.rawTagIdentity());
                boolean hit = after.rawTagIdentity() == RawTagIdentity.EMPTY;
                assertEquals(hit, actual.patternBoundary() != null);
                assertEquals(!hit, capture.recipesByOutput().containsKey(product));
            }
            // 后续上下文重新冻结了已经标记的端口，必须重新核验，不能悄悄恢复旧普通路线。
            var root = new RecipeNode(id("recheck"), testMat("result"), 1L, List.of(emptyInput.withPatternBoundary(target)));
            var marked = new ImmutableRecipeGraph(Map.of(root.output(), List.of(root)), Map.of(root.recipeId(), root), true);
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                var plain = new RecipeNode(id("contextual_pattern"), testMat("result"), 1L, List.of(absentInput));
                var source = new ImmutableRecipeGraph(Map.of(plain.output(), List.of(plain), product, List.of(ordinary)),
                        Map.of(plain.recipeId(), plain, ordinary.recipeId(), ordinary), true);
                var cut = ImmutableRecipeGraphProjector.captureContextualDependencies(source, plain.recipeId(),
                        node -> node == plain ? List.of(emptyInput) : null,
                        (consumer, port, input) -> input.rawTagIdentity() == RawTagIdentity.EMPTY ? target : null);
                assertEquals(target, cut.recipesById().get(plain.recipeId()).inputs().get(0).patternBoundary());
                assertFalse(cut.recipesById().containsKey(ordinary.recipeId()));
                var replaced = ImmutableRecipeGraphProjector.withRecipeInputs(source, Map.of(plain.recipeId(), List.of(emptyInput)));
                assertEquals(RawTagIdentity.EMPTY, replaced.recipesById().get(plain.recipeId()).inputs().get(0).rawTagIdentity());
                var refreshed = ImmutableRecipeGraphProjector.captureContextualDependencies(marked, root.recipeId(), node -> List.of(absentInput));
                var pending = refreshed.recipesById().get(root.recipeId()).inputs().get(0).patternBoundary();
                assertNotNull(pending);
                assertTrue(pending.unknown());
                assertNull(pending.target());
            }
        }

        @Test void contextualSiblingNarrowingPreservesExistingUnknownButCannotUpgradeOrReplaceItsProof() {
            var oak = mcMat("oak_planks");
            var birch = mcMat("birch_planks");
            var iron = mcMat("iron_ingot");
            var first = new IngredientRef(List.of(oak, birch), 1L, NbtMatchMode.ANY);
            var narrowed = any(oak);
            var target = PatternTarget.of(new ItemStack(Items.IRON_INGOT));
            var unknown = new PatternBoundary(target, true, PatternBoundary.Reason.ACTIVE_CONSTRAINT);
            var second = new IngredientRef(List.of(iron), 1L, NbtMatchMode.EXACT)
                    .withRawTagIdentity(RawTagIdentity.ABSENT).withPatternBoundary(unknown);
            var root = new RecipeNode(id("contextual_unknown_sibling"), testMat("result"), 1L, List.of(first, second));
            var graph = new ImmutableRecipeGraph(Map.of(root.output(), List.of(root)), Map.of(root.recipeId(), root), true);
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                var unchanged = ImmutableRecipeGraphProjector.captureContextualDependencies(graph, root.recipeId(),
                        node -> List.of(narrowed, second.withCount(2)));
                var preserved = unchanged.recipesById().get(root.recipeId()).inputs().get(1);
                assertEquals(unknown, preserved.patternBoundary());
                assertEquals(2L, preserved.count());
                assertTrue(preserved.patternBoundary().unknown());
                assertEquals(target, preserved.patternBoundary().target());
                var changedTarget = PatternTarget.of(new ItemStack(Items.GOLD_INGOT));
                for (var unproven : List.of(
                        second.withPatternBoundary(new PatternBoundary(target, false)),
                        second.withPatternBoundary(new PatternBoundary(changedTarget, true, PatternBoundary.Reason.LOOKUP_UNVERIFIED)),
                        second.withRawTagIdentity(RawTagIdentity.EMPTY))) {
                    var changed = ImmutableRecipeGraphProjector.captureContextualDependencies(graph, root.recipeId(),
                            node -> List.of(narrowed, unproven));
                    var boundary = changed.recipesById().get(root.recipeId()).inputs().get(1).patternBoundary();
                    assertNotNull(boundary);
                    assertTrue(boundary.unknown(), "上下文投影不能授予新的证书或恢复普通递归");
                    assertNull(boundary.target(), "不同原始身份或被替换的证据不能继承原生边界");
                }
            }
        }

        @Test void contextualRemovalCannotDiscardPatternOrChangeRetainedPorts() {
            var base = any(mcMat("iron_ingot")).withRawTagIdentity(RawTagIdentity.ABSENT);
            var delegated = base.withPatternBoundary(boundary(new ItemStack(Items.IRON_INGOT)));
            var catalyst = new IngredientRef(List.of(mcMat("iron_axe")), 1, NbtMatchMode.ANY, DemandRole.CATALYST);
            var root = new RecipeNode(id("installed"), testMat("output"), 1, List.of(delegated, catalyst));
            var server = mock(MinecraftServer.class);
            when(server.isSameThread()).thenReturn(true);
            try (var lifecycle = mockStatic(ServerLifecycleHooks.class)) {
                lifecycle.when(ServerLifecycleHooks::getCurrentServer).thenReturn(server);
                var graph = new ImmutableRecipeGraph(Map.of(root.output(), List.of(root)), Map.of(root.recipeId(), root), true);
                var projected = ImmutableRecipeGraphProjector.captureContextualDependencies(graph, root.recipeId(),
                        node -> List.of(base));
                assertEquals(List.of(delegated), projected.recipesById().get(root.recipeId()).inputs());
                for (var changed : List.of(catalyst, base.withCount(2), base.withRawTagIdentity(RawTagIdentity.EMPTY))) {
                    assertThrows(IllegalArgumentException.class, () ->
                            ImmutableRecipeGraphProjector.captureContextualDependencies(graph, root.recipeId(),
                                    node -> List.of(changed)));
                }
                var consumed = new RecipeNode(id("consumed"), root.output(), 1, List.of(delegated, any(mcMat("coal"))));
                var required = new ImmutableRecipeGraph(Map.of(root.output(), List.of(consumed)), Map.of(consumed.recipeId(), consumed), true);
                assertThrows(IllegalArgumentException.class, () ->
                        ImmutableRecipeGraphProjector.captureContextualDependencies(required, consumed.recipeId(),
                                node -> List.of(base)));
            }
        }

        private PatternRequest authorizedRequest() {
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            return request;
        }

        private ImmutableRecipeGraph capture(PatternRequest request, RecipeNode root, RecipeNode... producers) {
            var nodes = new HashMap<MaterialRef, List<RecipeNode>>();
            nodes.put(root.output(), List.of(root));
            for (var producer : producers) nodes.put(producer.output(), List.of(producer));
            var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(),
                    Map.of(), id -> Map.of());
            return ImmutableRecipeGraphProjector.captureRequestDependencies(new ImmutableRecipeGraph(nodes),
                    root.recipeId(), resource -> List.of(), resolver);
        }

        @Test void alternativesUseInventoryThenOrdinaryRecipesWithoutGuessingAPattern() {
            var iron = mcMat("iron_ingot");
            var gold = mcMat("gold_ingot");
            var ore = mcMat("iron_ore");
            var request = authorizedRequest();
            var producer = new RecipeNode(id("smelt"), iron, 1, List.of(any(ore).withPolicy(false, null)));
            for (var demand : List.of(new IngredientRef(List.of(iron, gold), 2, NbtMatchMode.ANY),
                    new IngredientRef(List.of(iron, gold), 2, NbtMatchMode.ANY, DemandRole.CONSUMED,
                            true, null, List.of(NbtMatchMode.ANY, NbtMatchMode.EXACT)))) {
                var root = new RecipeNode(id("press"), testMat("plate"), 1, List.of(demand));
                var graph = capture(request, root, producer);
                assertFalse(graph.hasPatternBoundaries());
                var roots = graph.recipesById().get(root.recipeId()).inputs();
                var stocked = PureRecipePlanner.resolve(graph, Map.of(gold, 2L, ore, 2L), roots, 32);
                assertTrue(stocked.feasible());
                assertTrue(stocked.steps().isEmpty());
                var produced = PureRecipePlanner.resolve(graph, Map.of(ore, 2L), roots, 32);
                assertTrue(produced.feasible(), produced.toString());
                assertEquals(producer.recipeId(), produced.steps().get(0).recipeId());
                var missing = PureRecipePlanner.resolve(graph, Map.of(), roots, 32);
                assertFalse(missing.feasible());
                assertFalse(missing.hasPendingPatterns());
            }
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void keepHeldAxesAreBorrowedAcrossBatchesAndExactSiblingStillDelegates() {
            var axes = Ingredient.of(Items.STONE_AXE, Items.IRON_AXE);
            var catalyst = ImmutableRecipeGraphProjector.projectIngredient(
                    new IngredientSpec(axes, 1, DemandRole.CATALYST));
            var axe = new MaterialRef(mcMat("iron_axe").itemId(), "{Damage:7}");
            var copper = mcMat("copper_ingot");
            var input = any(copper).withRawTagIdentity(RawTagIdentity.ABSENT);
            var root = new RecipeNode(id("remove_wax"), testMat("tiles"), 1, List.of(input, catalyst));
            var request = authorizedRequest();
            var target = PatternTarget.of(new ItemStack(Items.COPPER_INGOT));
            when(request.probe(target)).thenReturn(PatternRequest.Decision.HIT);
            var graph = capture(request, root);
            var inputs = graph.recipesById().get(root.recipeId()).inputs();
            assertNull(inputs.get(1).patternBoundary());
            assertEquals(new PatternBoundary(target, false), inputs.get(0).patternBoundary());
            var stocked = PureRecipePlanner.resolve(graph, Map.of(axe, 1L, copper, 4L),
                    List.of(any(root.output()).withCount(4)), 32);
            assertTrue(stocked.feasible(), stocked.toString());
            assertEquals(1L, stocked.remaining().get(axe));
            var shortage = PureRecipePlanner.resolve(graph, Map.of(axe, 1L), inputs, 32);
            assertEquals(1, shortage.pendingPatterns().size());
            assertEquals(target, shortage.pendingPatterns().get(0).boundary().target());
            var noAxe = PureRecipePlanner.resolve(graph, Map.of(copper, 1L), inputs, 32);
            assertFalse(noAxe.feasible());
            assertFalse(noAxe.hasPendingPatterns());
        }

        @Test void toolsKeepTheirOwnProductionAndWearRulesWithPatternsEnabled() {
            var request = authorizedRequest();
            var iron = mcMat("iron_ingot");
            var tool = mcMat("iron_pickaxe");
            var makeTool = new RecipeNode(id("make_tool"), tool, 1, List.of(any(iron).withPolicy(false, null)));
            var reusable = new IngredientRef(List.of(tool), 1, NbtMatchMode.ANY, DemandRole.CATALYST)
                    .withRawTagIdentity(RawTagIdentity.ABSENT);
            var press = new RecipeNode(id("press"), testMat("plate"), 1, List.of(reusable));
            var produced = PureRecipePlanner.resolve(capture(request, press, makeTool), Map.of(iron, 1L),
                    List.of(any(press.output()).withCount(3)), 32);
            assertTrue(produced.feasible(), produced.toString());
            assertEquals(1L, produced.remaining().get(tool));

            var wear = ImmutableRecipeGraphProjector.projectFixedMachineWear(new IngredientSpec(
                    Ingredient.of(Items.STONE_PICKAXE, Items.IRON_PICKAXE), 1, InputConsumption.durability(1L)));
            var cutter = new RecipeNode(id("cut"), testMat("part"), 1, List.of(wear));
            var graph = capture(request, cutter);
            assertFalse(graph.hasPatternBoundaries());
            var worn = new MaterialRef(tool.itemId(), "{Damage:5}");
            var cut = PureRecipePlanner.resolve(graph, Map.of(worn, 1L), List.of(any(cutter.output()).withCount(2)), 32);
            assertTrue(cut.feasible(), cut.toString());
            assertEquals(1L, cut.remaining().get(new MaterialRef(tool.itemId(), "{Damage:7}")));
            var nearlyBroken = new MaterialRef(tool.itemId(), "{Damage:249}");
            var shortage = PureRecipePlanner.resolve(graph, Map.of(nearlyBroken, 1L),
                    List.of(any(cutter.output()).withCount(2)), 32);
            assertFalse(shortage.feasible());
            assertFalse(shortage.hasPendingPatterns());
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void fluidsKeepStockProductionAndRealShortagesWithAnActivePatternDirectory() {
            var honey = MaterialRef.fluid(ResourceLocation.parse("create:honey"));
            var bottle = mcMat("honey_bottle");
            var drain = new RecipeNode(id("empty_bottle"), honey, 250, List.of(any(bottle).withPolicy(false, null)));
            var request = authorizedRequest();
            var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(),
                    Map.of(), id -> Map.of());
            assertNull(resolver.rootBoundary(new ItemStack(InkFluidTestFixtures.tokenItem(), 1000)));
            for (var choices : List.of(List.of(honey), List.of(honey, MaterialRef.fluid(id("other_honey"))))) {
                var input = new IngredientRef(choices, 1000, NbtMatchMode.EXACT);
                var root = new RecipeNode(id("compact_honey"), mcMat("honey_block"), 1, List.of(input));
                var graph = capture(request, root, drain);
                assertFalse(graph.hasPatternBoundaries());
                var roots = graph.recipesById().get(root.recipeId()).inputs();
                var stocked = PureRecipePlanner.resolve(graph, Map.of(honey, 1000L), roots, 64);
                assertTrue(stocked.feasible(), stocked.toString());
                assertTrue(stocked.steps().isEmpty());
                var produced = PureRecipePlanner.resolve(graph, Map.of(honey, 500L, bottle, 2L), roots, 64);
                assertTrue(produced.feasible(), produced.toString());
                assertEquals(List.of(new PureRecipePlanner.PlannedStep(drain.recipeId(), 2L)), produced.steps());
                var missing = PureRecipePlanner.resolve(graph, Map.of(honey, 999L), roots, 64);
                assertFalse(missing.feasible());
                assertFalse(missing.hasPendingPatterns());
                assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, missing.failureReason());
            }
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void itemOfferCannotCoverAFluidWithTheSameRegistryName() {
            var request = authorizedRequest();
            var liquid = MaterialRef.fluid(mcMat("honey_bottle").resourceId());
            var root = new RecipeNode(id("fluid_only"), mcMat("honey_block"), 1, List.of(any(liquid).withCount(1000)));
            var graph = capture(request, root);
            var inputs = graph.recipesById().get(root.recipeId()).inputs();
            var offer = DeepPlanningFixture.paidOffer(id("external"), Items.HONEY_BOTTLE, 1000L);
            var plan = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(liquid, 999L), inputs,
                    80, 5000, 100, Long.MAX_VALUE, Set.of(), Map.of(), PlanningPreferences.empty(), true, offer);
            assertFalse(plan.feasible());
            assertFalse(plan.hasPendingPatterns());
            assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, plan.failureReason());
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void fluidProducerUsesExternalOffersBeforeDelegatingOnlyTheRemainingItemShortage() {
            var request = authorizedRequest();
            var bottle = mcMat("honey_bottle");
            var honey = MaterialRef.fluid(ResourceLocation.parse("create:honey"));
            var target = PatternTarget.of(new ItemStack(Items.HONEY_BOTTLE));
            when(request.probe(target)).thenReturn(PatternRequest.Decision.HIT);
            var root = new RecipeNode(id("compact"), mcMat("honey_block"), 1, List.of(any(honey).withCount(1000)));
            var drain = new RecipeNode(id("drain"), honey, 1000,
                    List.of(any(bottle).withCount(4).withRawTagIdentity(RawTagIdentity.ABSENT)));
            var graph = capture(request, root, drain);
            var inputs = graph.recipesById().get(root.recipeId()).inputs();
            assertNull(inputs.get(0).patternBoundary());
            assertEquals(target, graph.recipesById().get(drain.recipeId()).inputs().get(0).patternBoundary().target());
            for (long offer : List.of(2L, 3L)) {
                var quote = DeepPlanningFixture.paidOffer(id("external_bottles"), Items.HONEY_BOTTLE, offer);
                var result = PureRecipePlanner.resolveWithSourceStock(graph, Map.of(bottle, 1L), inputs,
                        80, 5000, 100, Long.MAX_VALUE, Set.of(), Map.of(), PlanningPreferences.empty(), true, quote);
                assertEquals(offer == 3, result.feasible(), result.toString());
                var uses = result.materialFlow().events().stream()
                        .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                        .map(PureRecipePlanner.MaterialUse.class::cast).toList();
                assertEquals(1L, uses.stream().mapToLong(use -> use.materials().getOrDefault(bottle, 0L)).sum());
                var shares = uses.stream().flatMap(use -> use.sourceShares().stream()).toList();
                assertEquals(offer, shares.stream().mapToLong(share -> share.count()).sum());
                assertTrue(shares.stream().allMatch(share -> share.source().equals(id("external_bottles"))
                        && share.key().item() == Items.HONEY_BOTTLE));
                if (offer == 3) {
                    assertFalse(result.hasPendingPatterns());
                } else {
                    assertEquals(1, result.pendingPatterns().size());
                    assertEquals(1L, result.pendingPatterns().get(0).amount());
                    assertEquals(target, result.pendingPatterns().get(0).boundary().target());
                }
            }
            verify(request).probe(target);
        }

        @Test void mixedPredicatesKeepOrdinaryProducersWithoutGuessingAPattern() {
            var iron = mcMat("iron_ingot");
            var gold = mcMat("gold_ingot");
            var ore = mcMat("iron_ore");
            var demand = new IngredientRef(List.of(iron, gold), 3L, NbtMatchMode.ANY, DemandRole.CONSUMED,
                    true, null, List.of(NbtMatchMode.ANY, NbtMatchMode.PARTIAL));
            var root = new RecipeNode(id("root"), testMat("output"), 1L, List.of(demand));
            var ordinary = new RecipeNode(id("iron"), iron, 1L, List.of(any(ore).withPolicy(false, null)));
            var request = authorizedRequest();
            var graph = capture(request, root, ordinary);
            var roots = graph.recipesById().get(root.recipeId()).inputs();
            assertFalse(graph.hasPatternBoundaries());
            assertTrue(PureRecipePlanner.resolve(graph, Map.of(ore, 3L), roots, 32).feasible());
            var shortage = PureRecipePlanner.resolve(graph, Map.of(gold, 1L), roots, 32);
            assertFalse(shortage.hasPendingPatterns());
            assertFalse(shortage.feasible());
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void unrelatedRecipeOverrideCannotBypassRootPattern() {
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            var stack = new ItemStack(Items.IRON_INGOT);
            var target = PatternTarget.of(stack);
            when(request.probe(target)).thenReturn(PatternRequest.Decision.HIT);
            var resolver = new PatternDependencyBoundaries(request,
                    Map.of(ResourceLocation.parse("minecraft:gold_ingot"), id("ordinary")),
                    PlanningPreferences.empty(), Map.of(), id -> Map.of());
            var hit = resolver.rootBoundary(stack);
            assertNotNull(hit);
            assertTrue(hit.unknown());
            assertEquals(PatternBoundary.Reason.ACTIVE_CONSTRAINT, hit.reason());
            assertEquals(target, hit.target());
            assertNull(resolver.rootBoundary(new ItemStack(Items.GOLD_INGOT)));
            verify(request).probe(target);
        }

        @Test void exactLookupFailureAndIdentityUnknownHaveDifferentReasons() {
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            var stack = new ItemStack(Items.OAK_STAIRS, 4);
            var target = PatternTarget.of(stack);
            when(request.probe(target)).thenReturn(PatternRequest.Decision.UNKNOWN);
            var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(), Map.of(), id -> Map.of());
            var boundary = resolver.rootBoundary(stack);
            assertNotNull(boundary);
            assertEquals(target, boundary.target());
            assertEquals(PatternBoundary.Reason.LOOKUP_UNVERIFIED, boundary.reason());
            assertTrue(boundary.unknown());
        }

        @Test void unrelatedSavedChoicesDoNotTurnExactRootOrConsumerHitsIntoIdentityUnknown() {
            var history = new HashMap<String, RecipeChoice>();
            for (int i = 0; i < 26; i++) {
                history.put("rsi_test:other_output_" + i, new RecipeChoice.Normal(id("other_recipe_" + i)));
            }
            var ingredients = new HashMap<String, ItemStack>();
            for (int i = 0; i < 3; i++) {
                ingredients.put(MaterialLocks.key(id("other_material_recipe_" + i), Ingredient.of(Items.GOLD_INGOT)),
                        new ItemStack(Items.GOLD_INGOT));
            }
            var preferences = new PlanningPreferences(history, ingredients, Set.of(id("other_excluded")));
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            var stairs = new ItemStack(Items.OAK_STAIRS, 4);
            var target = PatternTarget.of(stairs);
            when(request.probe(target)).thenReturn(PatternRequest.Decision.HIT);
            var input = new IngredientRef(List.of(mcMat("oak_stairs")), 1, NbtMatchMode.EXACT)
                    .withRawTagIdentity(RawTagIdentity.ABSENT);
            var parent = new RecipeNode(id("consumer"), testMat("out"), 1L, List.of(input));
            var resolver = new PatternDependencyBoundaries(request, Map.of(), preferences, Map.of(), id -> Map.of());
            assertEquals(new PatternBoundary(target, false), resolver.rootBoundary(stairs));
            assertEquals(new PatternBoundary(target, false), resolver.resolve(parent, 0, input));

            // 实际要求普通/禁止制作的目标仍走原有普通规划约束，不探原生。
            history.put("minecraft:oak_stairs", RecipeChoice.NoRecipe.INSTANCE);
            var ordinary = new PatternDependencyBoundaries(request, Map.of(),
                    new PlanningPreferences(history, ingredients, Set.of(id("other_excluded"))), Map.of(), id -> Map.of());
            assertNull(ordinary.rootBoundary(stairs));
            assertNull(ordinary.resolve(parent, 0, input));
            verify(request, times(2)).probe(target);
        }

        @Test void nonDelegableInputsStayOrdinaryWithoutProbingNativePatterns() {
            var iron = new MaterialRef(ResourceLocation.parse("minecraft:iron_ingot"), "");
            var gold = new MaterialRef(ResourceLocation.parse("minecraft:gold_ingot"), "");
            var multiple = new IngredientRef(List.of(iron, gold), 1L, NbtMatchMode.ANY);
            var unsupported = List.of(any(iron),
                    any(iron).withRawTagIdentity(RawTagIdentity.ABSENT).withTransition(
                            new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(gold, 1)),
                            DemandRole.CONTAINER_RETURNING),
                    new IngredientRef(List.of(iron), 1L, NbtMatchMode.EXACT, DemandRole.FUEL)
                            .withRawTagIdentity(RawTagIdentity.ABSENT),
                    new IngredientRef(List.of(iron), 1L, NbtMatchMode.PARTIAL),
                    new IngredientRef(List.of(iron), 1L, NbtMatchMode.SLASHBLADE),
                    new IngredientRef(List.of(MaterialRef.fluid(ResourceLocation.parse("minecraft:water"))), 1L),
                    new IngredientRef(List.of(new MaterialRef(iron.itemId(), "", true)), 1L),
                    new IngredientRef(List.of(new MaterialRef(iron.itemId(), "{probe:1}", false, true)), 1L));
            var root = new RecipeNode(id("root"), testMat("output"), 1L, unsupported);
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(), Map.of(), id -> Map.of());
            for (var input : unsupported) {
                assertNull(resolver.resolve(root, 0, input));
            }
            assertNull(resolver.resolve(root, 0, multiple.withPolicy(false, null)));
            var forced = new PatternDependencyBoundaries(request, Map.of(iron.itemId(), id("local_iron"),
                    gold.itemId(), id("local_gold")), PlanningPreferences.empty(), Map.of(), id -> Map.of());
            assertNull(forced.resolve(root, 0, multiple));
            assertNull(forced.resolve(root, 0, any(iron)));
            var partlyForced = new PatternDependencyBoundaries(request, Map.of(iron.itemId(), id("local_iron")), PlanningPreferences.empty(), Map.of(), id -> Map.of());
            assertNull(partlyForced.resolve(root, 0, multiple));
            for (var mode : List.of(PatternStamp.Mode.DISABLED, PatternStamp.Mode.UNAVAILABLE)) {
                when(request.stamp()).thenReturn(new PatternStamp(null, null, mode, 0L, 0L));
                for (var input : unsupported) assertNull(resolver.resolve(root, 0, input));
            }
            verify(request, never()).probe(nullable(PatternTarget.class));
        }

        @Test void allMissesWithOrWithoutDynamicLookupReusePublishedOrdinaryDependencyGraph() {
            MaterialRef input = testMat("wanted"), irrelevant = testMat("irrelevant");
            var root = new RecipeNode(id("root"), testMat("output"), 1L, List.of(any(input)));
            var producer = new RecipeNode(id("producer"), input, 1L, List.of(any(testMat("raw"))));
            var graph = new ImmutableRecipeGraph(Map.of(root.output(), List.of(root), input, List.of(producer),
                    irrelevant, List.of(new RecipeNode(id("other"), irrelevant, 1L, List.of()))));
            try {
                ImmutableRecipeGraphProjector.publishCompiled(null, 1L, graph, 0L);
                var baseline = ImmutableRecipeGraphProjector.restrictToDependencies(graph, root.recipeId());
                var calls = new AtomicLong();
                RecipeDependencyCapture.BoundaryResolver allMiss = (consumer, port, demand) -> {
                    calls.incrementAndGet();
                    return null;
                };
                var withoutLookup = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, root.recipeId(), null, allMiss);
                var withLookup = ImmutableRecipeGraphProjector.captureRequestDependencies(graph, root.recipeId(), id -> List.of(), allMiss);
                assertSame(graph, withoutLookup);
                assertSame(graph, withLookup);
                assertEquals(4L, calls.get(), "每个真实消费边都经过判断，但不构建请求局部图");
                assertSame(baseline, ImmutableRecipeGraphProjector.restrictToDependencies(withLookup, root.recipeId()));
                assertSame(baseline, ImmutableRecipeGraphProjector.restrictToDependencies(withoutLookup, root.recipeId()));
            } finally {
                ImmutableRecipeGraphProjector.clearCache();
            }
        }

        @Test void sliceRevalidationFailurePoisonsFinishedCaptureAndKeepsOriginalException() {
            var root = new RecipeNode(id("root"), testMat("output"), 1L, List.of(any(testMat("wanted"))));
            var graph = new ImmutableRecipeGraph(Map.of(root.output(), List.of(root)));
            var begun = new AtomicLong();
            var ended = new AtomicLong();
            var first = new RecipeDependencyCapture(graph, root.recipeId(), null, null, List.of(), () -> {}, null, false,
                    new RecipeDependencyCapture.BoundaryResolver() {
                        @Override public void beginSlice() { begun.incrementAndGet(); }
                        @Override public PatternBoundary resolve(RecipeNode consumer, int port, IngredientRef input) { return null; }
                        @Override public void endSlice() {
                            ended.incrementAndGet();
                            throw new CancellationException("版本失效");
                        }
                    });
            assertThrows(CancellationException.class, () -> first.advance(() -> true));
            assertThrows(IllegalStateException.class, first::result);
            assertThrows(IllegalStateException.class, () -> first.advance(() -> true));
            assertEquals(1L, begun.get());
            assertEquals(1L, ended.get());

            var original = new IllegalArgumentException("原始采集失败");
            var stale = new CancellationException("结束复验失败");
            var second = new RecipeDependencyCapture(graph, root.recipeId(), null, null, List.of(), () -> {}, null, false,
                    new RecipeDependencyCapture.BoundaryResolver() {
                        @Override public PatternBoundary resolve(RecipeNode consumer, int port, IngredientRef input) { throw original; }
                        @Override public void endSlice() { throw stale; }
                    });
            assertSame(original, assertThrows(IllegalArgumentException.class, () -> second.advance(() -> true)));
            assertArrayEquals(new Throwable[]{stale}, original.getSuppressed());
            assertThrows(IllegalStateException.class, second::result);
        }

        @Test void completelyDelegatedSlicedRootDoesNotBuildUnusedTemporaryProducerIndex() {
            var root = new RecipeNode(id("root"), testMat("result"), 1L, List.of(any(testMat("delegate"))));
            Map<MaterialRef, List<RecipeNode>> catalog = new HashMap<>();
            for (int i = 0; i < 1000; i++) {
                var output = testMat("irrelevant_" + i);
                catalog.put(output, List.of(new RecipeNode(id("irrelevant_" + i), output, 1L, List.of())));
            }
            var checkpoints = new AtomicLong();
            var target = boundary(new ItemStack(Items.IRON_INGOT));
            var capture = new RecipeDependencyCapture(new ImmutableRecipeGraph(catalog), root.recipeId(),
                    null, root, List.of(), checkpoints::incrementAndGet,
                    resource -> fail("全委托不得访问动态生产者"), true,
                    (consumer, port, input) -> target);
            assertTrue(capture.advance(() -> true));
            assertTrue(checkpoints.get() < 30L, "无普通需求时不扫描1000个无关输出桶");
            assertEquals(1, capture.result().recipesByOutput().size());
            assertTrue(capture.result().hasPatternBoundaries());
        }

        @Test void frozenRawIdentityDistinguishesAbsentAndEmptyTagWithoutChangingOrdinaryEquality() {
            ItemStack absent = new ItemStack(Items.IRON_INGOT);
            ItemStack empty = absent.copy();
            empty.setTag(new CompoundTag());
            var absentInput = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(absent), 1));
            var emptyInput = ImmutableRecipeGraphProjector.projectIngredient(new IngredientSpec(StrictNBTIngredient.of(empty), 1));
            assertNotNull(absentInput);
            assertNotNull(emptyInput);
            assertEquals(RawTagIdentity.ABSENT, absentInput.rawTagIdentity());
            assertEquals(RawTagIdentity.EMPTY, emptyInput.rawTagIdentity());
            assertEquals(absentInput, emptyInput);
            assertEquals(absentInput.hashCode(), emptyInput.hashCode());
            assertNotEquals(PatternTarget.of(absent), PatternTarget.of(empty));
            var request = mock(PatternRequest.class);
            when(request.stamp()).thenReturn(new PatternStamp(null, null, PatternStamp.Mode.AUTHORIZED, 1L, 0L));
            when(request.probe(PatternTarget.of(absent))).thenReturn(PatternRequest.Decision.MISS);
            when(request.probe(PatternTarget.of(empty))).thenReturn(PatternRequest.Decision.HIT);
            var resolver = new PatternDependencyBoundaries(request, Map.of(), PlanningPreferences.empty(), Map.of(), id -> Map.of());
            var root = new RecipeNode(id("raw_identity"), testMat("result"), 1, List.of(absentInput, emptyInput));
            assertNull(resolver.resolve(root, 0, absentInput));
            assertEquals(PatternTarget.of(empty), resolver.resolve(root, 1, emptyInput).target());
            assertEquals(PatternTarget.of(empty), resolver.resolve(root, 1, emptyInput).target());
            assertNull(resolver.resolve(root, 0, absentInput));
            var boundary = boundary(empty);
            var marked = emptyInput.withPatternBoundary(boundary);
            assertNotEquals(marked, absentInput);
            assertEquals(boundary, marked.withCount(100L).patternBoundary());
            assertEquals(2, PureDemandNormalizer.mergeEquivalent(List.of(absentInput, marked)).size());
            var lost = new IngredientRef(absentInput.alternatives(), 1L, NbtMatchMode.STACK_IDENTITY);
            assertNull(resolver.resolve(root, 0, lost), "原始身份丢失时保留普通配方，不能猜测空标签样板");
            verify(request, times(2)).probe(PatternTarget.of(absent));
            verify(request, times(2)).probe(PatternTarget.of(empty));
        }
    }

    @Nested class SlicedDependencies {
        @Test void contextualRootAndStockProducerUseTheirCurrentInputsAcrossSlices() {
            var output = testMat("result");
            var stored = testMat("stock");
            var active = testMat("active");
            var old = any(testMat("default"));
            var root = new RecipeNode(id("root"), output, 1, List.of(old));
            var dynamic = new RecipeNode(id("dynamic"), stored, 1, List.of(old));
            var upstream = new RecipeNode(id("upstream"), active, 1, List.of());
            var graph = new ImmutableRecipeGraph(Map.of(active, List.of(upstream)));
            var time = new AtomicLong();
            var capture = ImmutableRecipeGraphProjector.startDynamicTargetCapture(graph, root, List.of(),
                    new DynamicTargetRecipeProvider.CaptureBudget(time::get),
                    item -> item.equals(stored.itemId()) ? List.of(dynamic) : List.of(),
                    node -> node == root ? List.of(any(stored)) : node == dynamic ? List.of(any(active)) : null);
            for (int slice = 0; slice < 100; slice++) {
                var remaining = new AtomicLong(2);
                if (capture.advance(() -> remaining.getAndDecrement() > 0)) break;
                time.addAndGet(150_000_000L);
            }
            var result = capture.result();
            assertEquals(List.of(any(stored)), result.recipesById().get(root.recipeId()).inputs());
            assertEquals(List.of(any(active)), result.recipesByOutput().get(stored).get(0).inputs());
            assertEquals(List.of(upstream), result.recipesByOutput().get(active));
        }

        @Test void completedSlowBindingChecksYieldWithoutDiscardingThePreview() {
            var output = testMat("binding_output");
            var available = new RecipeNode(id("available"), output, 1, List.of());
            var unbound = new RecipeNode(id("unbound"), output, 1, List.of());
            var disabled = new RecipeNode(id("disabled"), output, 1, List.of());
            var graph = new ImmutableRecipeGraph(Map.of(output, List.of(available, unbound, disabled)));
            var time = new AtomicLong();
            var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
            budget.allowSlicing();
            var calls = new HashMap<ResourceLocation, Integer>();
            var capture = new PreviewBindingCapture(graph, node -> {
                calls.merge(node.recipeId(), 1, Integer::sum);
                time.addAndGet(150_000_000L);
                return node != disabled;
            }, node -> node != unbound);

            for (int slice = 0; slice < 3; slice++) {
                long started = time.get();
                assertFalse(capture.advance(() -> time.get() - started < 8_000_000L, budget));
                assertEquals(slice + 1, calls.size(), "慢绑定检查完成后应让出时间片");
                assertThrows(IllegalStateException.class, capture::result);
                time.addAndGet(500_000_000L);
            }
            assertTrue(capture.advance(() -> true, budget));
            assertEquals(List.of(available), capture.result().graph().recipesByOutput().get(output));
            assertTrue(calls.values().stream().allMatch(count -> count == 1), "跨 tick 不重复绑定检查");
        }

        @Test void synchronousBindingChecksStillRespectTheTotalDeadline() {
            var output = testMat("sync_binding_output");
            var node = new RecipeNode(id("sync_binding"), output, 1, List.of());
            var time = new AtomicLong();
            var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get);
            var capture = new PreviewBindingCapture(new ImmutableRecipeGraph(Map.of(output, List.of(node))),
                    candidate -> { time.set(100_000_000L); return true; }, candidate -> true);

            assertTrue(assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class,
                    () -> capture.advance(() -> true, budget)).getMessage().contains("主线程耗时"));
        }

        @Test void resumesWideDependenciesWithoutRepeatingDynamicCallbacksOrLosingVariants() {
            MaterialRef out = testMat("terminal"), comp = testMat("component"), compVar = new MaterialRef(comp.itemId(), "{variant:1}"),
                    raw = testMat("stock_component"), side = testMat("side");
            var prodId = id("produce_component");
            var broad = new IngredientRef(IntStream.range(0, 300).mapToObj(i -> testMat("family_" + i)).toList(), 1, NbtMatchMode.ANY);
            var root = new RecipeNode(out.itemId(), out, 1, List.of(any(comp)));
            var prod = new RecipeNode(prodId, comp, 1, List.of(any(raw)));
            var varNode = new RecipeNode(prodId, compVar, 1, List.of(broad)).withAdditionalGuaranteedOutputs(Map.of(side, 1L));
            var stProd = new RecipeNode(raw.itemId(), raw, 1, List.of());
            var cat = new ImmutableRecipeGraph(Map.of(comp, List.of(prod), compVar, List.of(varNode)));
            var time = new AtomicLong(); var budget = new DynamicTargetRecipeProvider.CaptureBudget(time::get); var calls = new HashMap<ResourceLocation, Integer>();
            var cap = ImmutableRecipeGraphProjector.startDynamicTargetCapture(cat, root, List.of(root), budget, i -> {
                calls.merge(i, 1, Integer::sum); if (!i.equals(raw.itemId())) return List.of(); budget.captureNode(); return List.of(stProd);
            });
            int slices = 0; boolean done;
            do {
                time.addAndGet(150_000_000L); var ops = new AtomicLong(32); done = cap.advance(() -> ops.getAndDecrement() > 0);
                if (!done) assertThrows(IllegalStateException.class, cap::result);
                assertTrue(++slices < 100);
            } while (!done);
            var frozen = cap.result();
            assertTrue(slices > 1); assertEquals(1, calls.get(raw.itemId())); assertTrue(calls.values().stream().allMatch(c -> c == 1));
            assertEquals(List.of(prod), frozen.recipesByOutput().get(comp)); assertEquals(List.of(varNode), frozen.recipesByOutput().get(compVar));
            assertEquals(List.of(stProd), frozen.recipesByOutput().get(raw)); assertTrue(frozen.coProductsByItem().get(side.itemId()).contains(side));
            assertEquals(List.of(root), frozen.frozenVariants()); assertTrue(PureRecipePlanner.resolve(frozen, Map.of(), root.inputs(), 10).feasible());
        }

        @Test void cancellationBetweenSlicesLeavesNoPartialGraph() {
            var out = testMat("terminal"); var root = new RecipeNode(out.itemId(), out, 1, List.of(any(testMat("ingredient"))));
            var cap = ImmutableRecipeGraphProjector.startDynamicTargetCapture(new ImmutableRecipeGraph(Map.of()), root, List.of(), new DynamicTargetRecipeProvider.CaptureBudget(() -> 0L), null);
            var ops = new AtomicLong(3); assertFalse(cap.advance(() -> ops.getAndDecrement() > 0));
            try { Thread.currentThread().interrupt(); assertThrows(CancellationException.class, () -> cap.advance(() -> true)); }
            finally { Thread.interrupted(); }
            assertThrows(IllegalStateException.class, cap::result);
        }

        @Test void nativeDeadlineAndDynamicWorkLimitStillApplyAcrossSlices() {
            var time = new AtomicLong(); var b = new DynamicTargetRecipeProvider.CaptureBudget(time::get); b.allowSlicing();
            for (int i = 0; i < 20_000; i++) b.checkpoint(); time.set(200_000_000L); b.checkpointTraversal();
            assertTrue(assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, () -> b.runNative(() -> { b.checkpoint(); return null; })).getMessage().contains("扫描工作量"));
            assertTrue(assertThrows(DynamicTargetRecipeProvider.FreezeLimit.class, () -> b.runNative(() -> time.addAndGet(100_000_000L))).getMessage().contains("主线程耗时"));
        }
    }

    @Test void rejectsInputFreeCraftingRecipeEvenWhenResultItemIsNonEmpty() {
        var rid = id("recraft_boat_plate");
        var custom = new CustomRecipe(rid, CraftingBookCategory.MISC) {
            @Override public boolean matches(CraftingContainer container, Level level) { return false; }
            @Override public ItemStack assemble(CraftingContainer container, RegistryAccess registries) { return ItemStack.EMPTY; }
            @Override public ItemStack getResultItem(RegistryAccess registries) { return new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5); }
            @Override public boolean canCraftInDimensions(int width, int height) { return true; }
            @Override public RecipeSerializer<?> getSerializer() { return RecipeSerializer.SHAPELESS_RECIPE; }
        };
        assertNull(ImmutableRecipeGraphProjector.projectCraftingRecipe(custom, custom.getResultItem(RegistryAccess.EMPTY)));
        assertNull(ImmutableRecipeGraphProjector.projectRecipe(
                rid, new ItemStack(Items.STRIPPED_SPRUCE_LOG, 5), List.of(), "generic",
                ResourceLocation.parse("minecraft:crafting")));
    }

    @Test void publishedDependencyGraphsAndIndexesAreReusedOnlyWithinOneGeneration() {
        MaterialRef raw = testMat("raw"), mid = testMat("middle"), o1 = testMat("first_output"), o2 = testMat("second_output");
        ResourceLocation rMid = id("make_middle"), r1 = id("make_first"), r2 = id("make_second");
        RecipeNode nMid = new RecipeNode(rMid, mid, 1, List.of(any(raw))), n1 = new RecipeNode(r1, o1, 1, List.of(any(mid))), n2 = new RecipeNode(r2, o2, 1, List.of(any(raw)));
        var g1 = new ImmutableRecipeGraph(Map.of(mid, List.of(nMid), o1, List.of(n1), o2, List.of(n2)));
        try {
            ImmutableRecipeGraphProjector.publishCompiled(null, 1L, g1, 0L);
            var sc1 = ImmutableRecipeGraphProjector.restrictToDependencies(g1, r1);
            assertSame(sc1, ImmutableRecipeGraphProjector.restrictToDependencies(g1, r1));
            assertNotSame(sc1, ImmutableRecipeGraphProjector.restrictToDependencies(g1, r2));
            var capture = new RecipeDependencyCapture(sc1, rMid, null, null, List.of(), () -> {}, null, true);
            assertFalse(capture.advance(() -> false));
            assertTrue(capture.advance(() -> true));
            assertEquals(Map.of(rMid, nMid), capture.result().recipesById());
            PlanningLookupCache.run(() -> {
                assertEquals(List.of(o1), PlanningLookupCache.outputVariants(sc1, o1.itemId()));
                assertNull(PublishedProjectionStore.readyProducerIndex(sc1));
                // 真实派生图冷索引的工作期限不能被已发布父图绕过。
                assertThrows(CancellationException.class, () -> PlanningLookupCache.producerIndex(sc1,
                        () -> { throw new CancellationException("index deadline"); }));
                assertNull(PublishedProjectionStore.readyProducerIndex(sc1));
                assertThrows(CancellationException.class, () -> PlanningLookupCache.producers(sc1, o1.itemId(),
                        () -> { throw new CancellationException("producer deadline"); }));
                assertNull(PublishedProjectionStore.readyProducerIndex(sc1));
                assertEquals(List.of(n1), PlanningLookupCache.producers(sc1, o1.itemId()));
                var index = PlanningLookupCache.producerIndex(sc1);
                assertSame(index, PublishedProjectionStore.readyProducerIndex(sc1));
                // 原目录中的 n2 也消费 raw，不能把它混入裁剪后的反向依赖。
                assertEquals(List.of(new RecipeProducerIndex.InputRef(nMid, 0)), index.dependents(raw.itemId()));
                assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
                return null;
            });
            var g2 = new ImmutableRecipeGraph(Map.of(o1, List.of(n1)));
            ImmutableRecipeGraphProjector.publishCompiled(null, 2L, g2, 0L);
            assertNull(PublishedProjectionStore.readyProducerIndex(sc1));
            var sc2 = ImmutableRecipeGraphProjector.restrictToDependencies(g2, r1);
            assertNotSame(sc1, sc2); assertSame(sc2, ImmutableRecipeGraphProjector.restrictToDependencies(g2, r1));
        } finally { ImmutableRecipeGraphProjector.clearCache(); }
    }
}
