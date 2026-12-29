package com.huanghuang.rsintegration.crafting.planning;

import com.huanghuang.rsintegration.config.PurePlannerLimits;
import com.huanghuang.rsintegration.crafting.DeepPlanningFixture;
import com.huanghuang.rsintegration.crafting.MaterialSourceSelection;
import com.huanghuang.rsintegration.crafting.graph.CraftNode;
import com.huanghuang.rsintegration.crafting.planning.model.FrozenTerminalPlan;
import net.minecraft.core.BlockPos;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.Share;
import com.huanghuang.rsintegration.crafting.RegisteredMaterialSources.StockSnapshot;
import com.huanghuang.rsintegration.crafting.planning.model.PatternBoundary;
import com.huanghuang.rsintegration.feature.pattern.model.PatternTarget;
import com.huanghuang.rsintegration.feature.pattern.model.PatternStamp;
import com.huanghuang.rsintegration.feature.pattern.PatternDemandGroups;
import com.huanghuang.rsintegration.feature.pattern.PatternBatchStock;
import com.huanghuang.rsintegration.feature.pattern.confirmationmodel.PatternInitialUse;
import com.huanghuang.rsintegration.feature.pattern.model.NativePatternPreview;
import com.huanghuang.rsintegration.storage.disk.core.FrozenKey;
import net.minecraft.world.item.Item;
import com.huanghuang.rsintegration.feature.pattern.PatternPendingPreview;
import com.huanghuang.rsintegration.crafting.plan.PlanOutcome;
import com.huanghuang.rsintegration.storage.StorageBackendId;
import com.huanghuang.rsintegration.storage.StorageReference;
import net.minecraft.nbt.CompoundTag;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner.*;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RawTagIdentity;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.testutil.RsiTestKit;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.*;

class PureRecipePlannerTest extends BootstrapTest {
    private static final MaterialRef LOG = m("log"), PLANK = m("plank"), STICK = m("stick");

    private static ResourceLocation id(String p) { return ResourceLocation.fromNamespaceAndPath("test", p); }
    private static MaterialRef m(String p) { return new MaterialRef(id(p), ""); }
    private static MaterialRef mc(String p) { return new MaterialRef(ResourceLocation.fromNamespaceAndPath("minecraft", p), ""); }
    private static IngredientRef req(MaterialRef m, long c) { return new IngredientRef(List.of(m), c); }
    private static IngredientRef any(MaterialRef m) { return new IngredientRef(List.of(m), 1, NbtMatchMode.ANY); }
    private static IngredientRef cat(MaterialRef m, int c) { return new IngredientRef(List.of(m), c, NbtMatchMode.EXACT, DemandRole.CATALYST); }
    private static IngredientRef dur(MaterialRef m, int c) { return new IngredientRef(List.of(m), c, NbtMatchMode.EXACT, DemandRole.DURABILITY); }
    private static RecipeNode rec(String name, MaterialRef out, int c, IngredientRef... in) { return new RecipeNode(id(name), out, c, List.of(in)); }
    private static RecipeNode smith(String name, MaterialRef out, IngredientRef... in) { return new RecipeNode(id(name), out, 1, List.of(in), "smithing", ResourceLocation.fromNamespaceAndPath("minecraft", "smithing")); }
    private static RecipeNode joint(String name, MaterialRef sel, Map<MaterialRef, Long> outs, IngredientRef... in) {
        return new RecipeNode(id(name), sel, outs.get(sel), List.of(in), "generic", ResourceLocation.fromNamespaceAndPath("minecraft", "crafting"), List.of(new MagicResourceCost(MagicResourceKind.MANA, 7)), false, false, outs);
    }
    private static PlannedStep step(String name, long batches) { return new PlannedStep(id(name), batches); }
    private static PlannedStep step(RecipeNode r, long batches) { return new PlannedStep(r.recipeId(), batches); }
    private static ImmutableRecipeGraph graph(RecipeNode... nodes) {
        Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
        for (RecipeNode n : nodes) byOut.computeIfAbsent(n.output(), k -> new ArrayList<>()).add(n);
        return new ImmutableRecipeGraph(byOut);
    }
    private static ImmutableRecipeGraph emptyGraph() { return new ImmutableRecipeGraph(Map.of()); }
    private static long execs(Result r, RecipeNode rec) { return r.steps().stream().filter(s -> s.recipeId().equals(rec.recipeId())).mapToLong(PlannedStep::batches).sum(); }

    @Test void wideTerminalSharesRawPortsButKeepsEachConsumerAndItsOwnQuantities() {
        checkWideTerminal(false);
    }

    @Test void wideTaggedTerminalResolvesFullStockAndShortagesWithinTheSameBudget() {
        checkWideTerminal(true);
    }

    private void checkWideTerminal(boolean tagged) {
        int width = 81, steps = 3333;
        var mode = tagged ? NbtMatchMode.EXACT : NbtMatchMode.ANY;
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        List<MaterialRef> parts = new ArrayList<>();
        for (int i = 0; i < steps; i++) parts.add(tagged
                ? new MaterialRef(id("part_" + i % 900), "{tier:" + i / 900 + "}") : m("part_" + i));
        List<MaterialRef> raw = new ArrayList<>();
        for (int i = 0; i < 4096; i++) raw.add(m("raw_" + i));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        int leaves = 0;
        for (int i = 0; i < steps; i++) {
            int start = width * i + 1;
            List<MaterialRef> children = new ArrayList<>();
            if (start >= steps) {
                leaves++;
                for (int port = 0; port < width; port++) {
                    var material = raw.get((i * 97 + port * 43) % raw.size());
                    children.add(material);
                    stock.merge(material, 1L, Long::sum);
                }
            } else {
                children.addAll(parts.subList(start, Math.min(start + width, steps)));
            }
            List<RecipeNode> routes = new ArrayList<>();
            for (int j = 0; j < 3; j++) {
                var ports = children.stream().map(child -> new IngredientRef(List.of(child), 1, mode)).toList();
                routes.add(new RecipeNode(id("route_" + i + "_" + j), parts.get(i), 1, ports));
            }
            outputs.put(parts.get(i), routes);
        }
        var target = rec("target", STICK, 1, new IngredientRef(List.of(parts.get(0)), 1, mode));
        outputs.put(STICK, List.of(target));
        var graph = new ImmutableRecipeGraph(outputs);
        assertEquals(raw.size(), stock.size());
        var plan = AsyncPurePlanningService.resolveInScope(graph, stock, target, 1, 4096, 65536, 8192,
                Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertEquals(Status.SUCCESS, plan.status());
        assertEquals(steps, plan.steps().size());
        assertTrue(plan.remaining().isEmpty());
        assertEquals(2 * steps + leaves * width, plan.materialFlow().events().size());
        stock.merge(raw.get(0), -1L, Long::sum);
        stock.merge(raw.get(1), -3L, Long::sum);
        var shortage = AsyncPurePlanningService.resolveInScope(graph, stock, target, 1, 4096, 65536, 8192,
                Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertEquals(Status.UNRESOLVABLE, shortage.status());
        assertEquals(plan.steps(), shortage.steps());
        assertEquals(Set.of(new IngredientRef(List.of(raw.get(0)), 1, mode),
                new IngredientRef(List.of(raw.get(1)), 3, mode)), Set.copyOf(shortage.missing()));
        assertEquals(4, shortage.previewTrace().inputs().stream().flatMap(List::stream)
                .filter(PreviewDemand::shortage).mapToLong(PreviewDemand::quantity).sum());
        if (tagged) stock.merge(raw.get(0), 1L, Long::sum);
        else stock.put(new MaterialRef(raw.get(0).itemId(), "{v:1}"), 1L);
        stock.merge(raw.get(1), 3L, Long::sum);
        var replenished = AsyncPurePlanningService.resolveInScope(graph, stock, target, 1, 4096, 65536, 8192,
                Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertTrue(replenished.feasible());
        assertTrue(replenished.remaining().isEmpty());
    }

    @Test void repeatPlanningRechecksIntermediateInventoryAndUsesTheNewUnrelatedStock() {
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        var previous = LOG;
        for (int i = 0; i < 80; i++) {
            var next = m("tier_" + i);
            outputs.put(next, List.of(rec("make_" + i, next, 1, req(previous, 1))));
            previous = next;
        }
        var graph = new ImmutableRecipeGraph(outputs);
        var roots = List.of(req(previous, 1));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int i = 0; i < 1000; i++) stock.put(m("unused_" + i), 2L);
        stock.put(LOG, 1L);
        var original = PureRecipePlanner.resolve(graph, stock, roots, 128);
        assertEquals(80, original.steps().size());
        var other = new LinkedHashMap<>(stock);
        other.put(PLANK, 7L);
        other.put(m("unused_0"), 0L);
        var repeated = PureRecipePlanner.resolve(graph, other, roots, 128);
        assertEquals(original.materialFlow(), repeated.materialFlow());
        assertEquals(7L, repeated.remaining().get(PLANK));
        assertFalse(repeated.remaining().containsKey(LOG));
        assertFalse(repeated.remaining().containsKey(m("unused_0")));
        assertEquals(1000, repeated.remaining().size());
        assertEquals(Status.STEP_LIMIT, PureRecipePlanner.resolve(graph, other, roots, 32).status());
        other.put(m("tier_50"), 1L);
        var shorter = PureRecipePlanner.resolve(graph, other, roots, 128);
        assertEquals(29, shorter.steps().size());
        assertEquals(1L, shorter.remaining().get(LOG));
        other.remove(m("tier_50"));
        other.remove(LOG);
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(graph, other, roots, 128).status());
    }

    @Test void deepEquivalentRoutesProveTheRawShortageAndKeepTheFullTrace() {
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        var previous = LOG;
        for (int i = 0; i < 3333; i++) {
            var next = m("tier_" + i);
            var input = req(previous, 1);
            outputs.put(next, List.of(rec("a_" + i, next, 1, input), rec("b_" + i, next, 1, input),
                    rec("c_" + i, next, 1, input)));
            previous = next;
        }
        var graph = new ImmutableRecipeGraph(outputs);
        var roots = List.of(req(previous, 1));
        var result = PureRecipePlanner.resolve(graph, Map.of(), roots, 4096, 65536, 8192);
        assertEquals(Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(req(LOG, 1)), result.missing());
        assertNull(result.materialFlow());
        assertEquals(3333, result.steps().size());
        var trace = result.previewTrace();
        assertNotNull(trace);
        assertEquals(3332, trace.roots().get(0).producer());
        assertTrue(trace.inputs().get(0).get(0).shortage());
        for (int i = 1; i < 3333; i++) assertEquals(i - 1, trace.inputs().get(i).get(0).producer());
        var replenished = PureRecipePlanner.resolve(graph, Map.of(LOG, 1), roots, 4096, 65536, 8192);
        assertTrue(replenished.feasible());
        assertEquals(replenished.steps(), result.steps());
    }

    @Test void taggedTiersKeepTheirIdentityAndFallBackForAlternativeRoutes() {
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        var previous = LOG;
        for (int i = 0; i < 64; i++) {
            var next = new MaterialRef(id("component"), "{tier:" + i + "}");
            var input = new IngredientRef(List.of(previous), i == 0 ? 2 : 1, NbtMatchMode.EXACT);
            outputs.put(next, List.of(rec("make_" + i, next, 1, input)));
            previous = next;
        }
        var roots = List.of(new IngredientRef(List.of(previous), 1, NbtMatchMode.EXACT));
        var graph = new ImmutableRecipeGraph(outputs);
        var missing = PureRecipePlanner.resolve(graph, Map.of(LOG, 1L), roots, 128);
        assertEquals(Status.UNRESOLVABLE, missing.status());
        assertEquals(64, missing.steps().size());
        assertEquals(1, missing.missing().get(0).count());
        assertEquals(LOG, missing.missing().get(0).alternatives().get(0));
        var stock = Map.of(new MaterialRef(id("component"), "{tier:31}"), 1L);
        var shortPlan = PureRecipePlanner.resolve(graph, stock, roots, 128);
        assertTrue(shortPlan.feasible());
        assertEquals(32, shortPlan.steps().size());
        assertTrue(shortPlan.remaining().isEmpty());
        var alternate = rec("alternate", previous, 1, any(STICK));
        outputs.put(previous, List.of(outputs.get(previous).get(0), alternate));
        var alternative = PureRecipePlanner.resolve(new ImmutableRecipeGraph(outputs), Map.of(STICK, 1L), roots, 128);
        assertTrue(alternative.feasible());
        assertEquals(1, execs(alternative, alternate));
    }

    @Test void sharedRawStockIsChargedOnceInTheAggregatedShortageTrace() {
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        List<IngredientRef> roots = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            var part = m("part_" + i);
            outputs.put(part, List.of(rec("make_" + i, part, 1, req(LOG, 2))));
            roots.add(req(part, 1));
        }
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(outputs), Map.of(LOG, 199), roots, 128);
        assertEquals(Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(req(LOG, 1)), result.missing());
        assertEquals(Map.of(LOG, 199L), result.remaining());
        var inputs = result.previewTrace().inputs().stream().flatMap(List::stream).toList();
        assertEquals(199L, inputs.stream().filter(d -> !d.shortage()).mapToLong(PreviewDemand::quantity).sum());
        assertEquals(1L, inputs.stream().filter(PreviewDemand::shortage).mapToLong(PreviewDemand::quantity).sum());
    }

    @Test void longCommonSupplyChainCanFallBackBeforeItsScheduleConsumesTheEntireBudget() {
        Map<MaterialRef, List<RecipeNode>> outputs = new LinkedHashMap<>();
        var previous = LOG;
        for (int i = 0; i < 2622; i++) {
            var next = m("part_" + i);
            var input = req(previous, 1);
            outputs.put(next, List.of(rec("a_" + i, next, 1, input),
                    rec("b_" + i, next, 1, input, req(PLANK, 1)),
                    rec("c_" + i, next, 1, input, req(STICK, 1))));
            previous = next;
        }
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(outputs),
                Map.of(LOG, 1), List.of(req(previous, 1)), 4096, 65536, 8192);
        assertEquals(Status.SUCCESS, result.status());
        assertEquals(2622, result.steps().size());
        assertTrue(result.remaining().isEmpty());
        assertEquals(step("a_2621", 1), result.steps().get(2621));
    }

    @Test void singleVariantSlotCombinesStockAndProductionAndBacktracksAcrossVariants() {
        MaterialRef oak = mc("oak_planks"), birch = mc("birch_planks");
        var slot = new IngredientRef(List.of(oak, birch), 4, NbtMatchMode.ANY).withSlotBinding(MachineSlotBinding.WHOLE_BATCH);
        RecipeNode oakR = rec("cut_oak", oak, 2, req(mc("oak_log"), 1)), birchR = rec("cut_birch", birch, 2, req(mc("birch_log"), 1));
        var g = graph(oakR, birchR); var mixed = Map.of(oak, 2, birch, 2);
        var ord = PureRecipePlanner.resolve(g, mixed, List.of(new IngredientRef(List.of(oak, birch), 4, NbtMatchMode.ANY)), 10);
        assertTrue(ord.feasible()); assertTrue(ord.steps().isEmpty());
        var miss = PureRecipePlanner.resolve(g, mixed, List.of(slot), 10);
        assertEquals(Feasibility.INFEASIBLE, miss.feasibility()); assertEquals(FailureReason.MISSING_INPUTS, miss.failureReason());
        assertEquals(Map.of(oak, 2L, birch, 2L), miss.remaining());
        for (var sel : List.of(oakR, birchR)) {
            var stock = new HashMap<>(mixed); stock.put(sel.inputs().get(0).alternatives().get(0), 1);
            var r = PureRecipePlanner.resolve(g, stock, List.of(slot), 10);
            assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(sel, 1)), r.steps());
            var rootUse = r.materialFlow().events().stream().filter(e -> e instanceof MaterialUse u && u.consumer() < 0).map(MaterialUse.class::cast).findFirst().orElseThrow();
            assertEquals(Map.of(sel.output(), 4L), rootUse.materials());
        }
        var lim = PureRecipePlanner.resolve(g, mixed, List.of(slot), 10, 1);
        assertEquals(Status.SEARCH_LIMIT, lim.status()); assertTrue(lim.missing().isEmpty());
    }

    @Test void independentMachinePortsAndExactLocksSurviveGraphReplay() {
        MaterialRef oak = mc("oak_planks"), birch = mc("birch_planks");
        var slot = new IngredientRef(List.of(oak, birch), 2, NbtMatchMode.ANY).withSlotBinding(MachineSlotBinding.SHARED_BUFFER);
        MaterialRef locked = new MaterialRef(oak.itemId(), "{variant:1}"), comp = new MaterialRef(oak.itemId(), "{variant:2}");
        ItemStack lSt = new ItemStack(Items.OAK_PLANKS), cSt = new ItemStack(Items.OAK_PLANKS);
        lSt.getOrCreateTag().putInt("variant", 1); cSt.getOrCreateTag().putInt("variant", 2);
        var mcStock = Map.of(StackKey.of(new ItemStack(Items.BIRCH_PLANKS), true), 2L, StackKey.of(lSt, true), 2L, StackKey.of(cSt, true), 1L);
        var lock = new IngredientRef(List.of(locked), 2, NbtMatchMode.EXACT).withSlotBinding(MachineSlotBinding.SHARED_BUFFER);
        var res = PureRecipePlanner.resolve(emptyGraph(), Map.of(locked, 2, birch, 2, comp, 1), List.of(slot, lock), 10);
        assertTrue(res.feasible(), res.toString());
        var g = PurePlanGraphAdapter.toInputGraph(res, mcStock, List.of());
        assertEquals(2, g.rootDemands().size()); assertEquals(Items.BIRCH_PLANKS, g.rootDemands().get(0).displayHint().getItem());
        assertEquals(lSt.getTag(), g.rootDemands().get(1).displayHint().getTag());
        assertEquals(MachineSlotBinding.SHARED_BUFFER, g.rootDemands().get(1).slotBinding());
        assertFalse(PureRecipePlanner.resolve(emptyGraph(), Map.of(comp, 2), List.of(lock), 10).feasible());
    }

    @Test void separateMachineOperationsAndBufferLoadsCanRebindButWholeBatchCannot() {
        MaterialRef oak = mc("oak_planks"), birch = mc("birch_planks"), prod = mc("stick");
        for (var scope : MachineSlotBinding.values()) {
            var in = new IngredientRef(List.of(oak, birch), 2, NbtMatchMode.ANY).withSlotBinding(scope);
            var mach = rec("machine_" + scope.name().toLowerCase(Locale.ROOT), prod, 1, in);
            var r = PureRecipePlanner.resolve(graph(mach), Map.of(oak, 2, birch, 2), List.of(req(prod, 2)), 20);
            if (scope == MachineSlotBinding.WHOLE_BATCH) assertFalse(r.feasible(), r.toString());
            else { assertTrue(r.feasible(), r.toString()); assertEquals(List.of(1L, 1L), r.steps().stream().map(PlannedStep::batches).toList()); assertEquals(Map.of(), r.remaining()); }
        }
    }

    @Test @SuppressWarnings("unchecked")
    void failureTraceKeepsDepthThenLengthPriorityIncludingEqualLengthTies() throws Exception {
        Class<?> searchType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses()).filter(t -> t.getSimpleName().equals("Search")).findFirst().orElseThrow();
        var ctor = searchType.getDeclaredConstructors()[0]; ctor.setAccessible(true);
        Object search = ctor.newInstance(emptyGraph(), Map.of(), 100, 10000, 256, Long.MAX_VALUE, (LongSupplier) System::nanoTime,
                Set.of(), Map.of(), PlanningPreferences.empty(), PurePlannerLimits.load(), false, true, false);
        Class<?> compType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses()).filter(t -> t.getSimpleName().equals("CompleteRecipeTask")).findFirst().orElseThrow();
        var comp = compType.getDeclaredConstructors()[0]; comp.setAccessible(true);
        Class<?> demType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses()).filter(t -> t.getSimpleName().equals("DemandTask")).findFirst().orElseThrow();
        var dem = demType.getDeclaredConstructor(IngredientRef.class, int.class, int.class); dem.setAccessible(true);
        var recorder = searchType.getDeclaredMethod("recordFailure", demType, PersistentTaskQueue.class, FailureReason.class, MaterialRef.class, RecipeNode.class, RecipeNode.class);
        recorder.setAccessible(true);
        var indexer = searchType.getDeclaredMethod("indexPending", PersistentTaskQueue.class); indexer.setAccessible(true);
        Set<MaterialRef> resolving = RsiTestKit.getField(search, "resolving");
        List<PlannedStep> steps = RsiTestKit.getField(search, "steps");
        int bestD = -1, bestS = -1, ci = 0; IngredientRef expMiss = null; List<PlannedStep> expSteps = List.of(); FailureReason expReason = null;
        for (int[] s : new int[][]{{2, 0, 2}, {1, 8, 5}, {2, 0, 1}, {2, 2, 1}, {2, 1, 2}, {3, 0, 1}}) {
            resolving.clear(); for (int i = 0; i < s[0]; i++) resolving.add(m("diagnostic_ancestor_" + i));
            // 这个夹具直接切换分支；与真实搜索一样，在截断前保全旧诊断。
            List<PlannedStep> previous = RsiTestKit.getField(search, "bestFailureSteps");
            if (previous instanceof FailureStepSnapshot<?> snapshot) snapshot.beforeRollback(0);
            steps.clear(); for (int i = 0; i < s[1]; i++) steps.add(step("done_" + ci + "_" + i, 1));
            List<Object> tasks = new ArrayList<>(); List<PlannedStep> partial = new ArrayList<>(steps);
            for (int i = 0; i < s[2]; i++) {
                var r = rec("pending_" + ci + "_" + i, PLANK, 1, req(LOG, 1));
                tasks.add(comp.newInstance(PLANK, 1L, 0L, r.recipeId(), 1L, PLANK, i, r, null)); partial.add(step(r, 1));
            }
            indexer.invoke(search, PersistentTaskQueue.empty());
            IngredientRef miss = req(m("diagnostic_missing_" + ci), 1);
            var reason = ci++ % 2 == 0 ? FailureReason.CYCLE : FailureReason.MISSING_INPUTS;
            if (s[0] > bestD || s[0] == bestD && partial.size() > bestS) { bestD = s[0]; bestS = partial.size(); expMiss = miss; expSteps = List.copyOf(partial); expReason = reason; }
            recorder.invoke(search, dem.newInstance(miss, -1, 0), PersistentTaskQueue.from(tasks), reason, null, null, null);
            assertEquals(expMiss, RsiTestKit.getField(search, "deepestFailure"));
            assertEquals(expSteps, RsiTestKit.getField(search, "bestFailureSteps"));
            assertEquals(expReason, RsiTestKit.getField(search, "deepestFailureReason"));
        }
        assertTrue((boolean) RsiTestKit.getField(search, "sawMissingInputFailure"));
    }

    @Test void unresolvedPlanKeepsCompletedStepsOfTheWinningRolledBackBranch() {
        var ore = m("ore");
        var ingot = m("ingot");
        var part = m("part");
        var panel = m("panel");
        var tool = m("tool");
        var fromOre = rec("a_part_from_ore", part, 1, req(ore, 2));
        var fromIngot = rec("b_part_from_ingot", part, 1, req(ingot, 1));
        var makePanel = rec("make_panel", panel, 1, req(part, 2), req(part, 1));
        var makeTool = rec("make_tool", tool, 1, req(ingot, 1));
        var stock = Map.of(ingot, 2, ore, 1);
        var result = PureRecipePlanner.resolve(graph(fromOre, fromIngot, makePanel, makeTool),
                stock, List.of(req(panel, 1), req(tool, 1)), 100, 10_000, 64, Long.MAX_VALUE,
                System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(req(ore, 2)), result.missing());
        assertEquals(List.of(step(fromIngot, 1), step(fromIngot, 1), step(fromOre, 1),
                step(makePanel, 1), step(makeTool, 1)), result.steps());
    }

    @Test void deepCatalystShortageRetainsEveryCompletedStepAfterBacktracking() {
        MaterialRef pool = m("snapshot_pool");
        int branches = 128;
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        List<IngredientRef> roots = new ArrayList<>();
        List<PlannedStep> expected = new ArrayList<>();
        MaterialRef borrowed = m("snapshot_borrowed");
        roots.add(cat(borrowed, 1));
        for (int i = 0; i <= branches; i++) {
            MaterialRef branch = m("snapshot_branch_" + i);
            RecipeNode first = rec("snapshot_a_" + i, branch, 1, req(pool, 1));
            RecipeNode second = rec("snapshot_b_" + i, branch, 1, req(pool, 1));
            recipes.put(branch, List.of(first, second));
            roots.add(cat(branch, 1));
            if (i < branches) expected.add(step(first, 1));
        }
        var graph = new ImmutableRecipeGraph(recipes);
        var stock = Map.of(borrowed, 1L, pool, (long) branches);
        var result = PureRecipePlanner.resolve(graph, stock, roots, 4096, 65_536, 8192,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(roots.get(roots.size() - 1)), result.missing());
        assertEquals(expected, result.steps());
        assertTrue(result.backtracks() > branches);
        var preview = PureRecipePlanner.resolve(graph, stock, roots, 4096, 65_536, 8192,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), true);
        assertEquals(Status.UNRESOLVABLE, preview.status());
        assertNotNull(preview.previewTrace());
        assertEquals(branches + 1, preview.steps().size());
    }

    @Test void failureStepSnapshotsMatchEagerCopiesAcrossAppendsAndRollbacks() {
        var random = new Random(0x534E4150L);
        List<PlannedStep> completed = new ArrayList<>();
        var snapshot = new FailureStepSnapshot<>(completed);
        List<PlannedStep> expected = List.of();
        for (int i = 0; i < 500; i++) {
            switch (random.nextInt(3)) {
                case 0 -> completed.add(step("done_" + i, 1));
                case 1 -> {
                    int retained = random.nextInt(completed.size() + 1);
                    snapshot.beforeRollback(retained);
                    completed.subList(retained, completed.size()).clear();
                }
                default -> {
                    List<PlannedStep> pending = i % 2 == 0 ? List.of(step("pending_" + i, 1)) : List.of();
                    snapshot.capture(pending);
                    expected = new ArrayList<>(completed);
                    expected.addAll(pending);
                }
            }
            assertEquals(expected, snapshot);
        }
    }

    @Test void frozenFailureStepsAreImmutableAndReusableForPublication() {
        var done = step("done", 1);
        var pending = step("pending", 1);
        List<PlannedStep> completed = new ArrayList<>(List.of(done));
        var snapshot = new FailureStepSnapshot<>(completed);
        snapshot.capture(List.of(pending));
        snapshot.beforeRollback(0);
        completed.clear();
        var published = snapshot.freeze();
        assertEquals(List.of(done, pending), published);
        assertSame(published, snapshot.freeze());
        assertThrows(UnsupportedOperationException.class, published::clear);

        snapshot.capture(List.of(done));
        assertEquals(List.of(done), snapshot.freeze());
        assertEquals(List.of(done, pending), published);
    }

    @Test void untargetedCoProductCanWaitForAnExistingLaterDemandInEitherOrder() {
        var prod = joint("untargeted", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1)); var g = graph(prod);
        for (int memo : List.of(0, 256)) for (long b : List.of(1L, 7L, 100_000_000L))
            for (var roots : List.of(List.of(req(STICK, b), req(PLANK, b)), List.of(req(PLANK, b), req(STICK, b)))) {
                var r = PureRecipePlanner.resolve(g, Map.of(LOG, b), roots, 10, 1000, memo);
                assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(prod, b)), r.steps());
                assertEquals(Map.of(), r.remaining()); assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 7L * b)), r.magicCosts());
            }
        assertFalse(g.recipesByOutput().containsKey(STICK));
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, Map.of(LOG, 1), List.of(req(STICK, 1)), 10).status());
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, Map.of(LOG, 1, PLANK, 1), List.of(req(STICK, 1), req(PLANK, 1)), 10, 1000, 256).status());
    }

    @Test void nestedInputsCanUseGuaranteedCoProductFromLaterRoot() {
        MaterialRef mid = m("nested_coproduct_intermediate"), tgt = m("nested_coproduct_target");
        RecipeNode prod = joint("nested_coproduct", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1)),
                mMid = rec("nested_coproduct_input", mid, 1, req(STICK, 1)), mTgt = rec("nested_coproduct_target", tgt, 1, req(mid, 1));
        var g = graph(prod, mMid, mTgt); var td = new IngredientRef(List.of(tgt), 1, NbtMatchMode.PARTIAL);
        for (var roots : List.of(List.of(td, req(PLANK, 1)), List.of(req(PLANK, 1), td))) {
            var r = PureRecipePlanner.resolve(g, Map.of(LOG, 1), roots, 16, 256, 0);
            assertEquals(Status.SUCCESS, r.status(), r.toString());
            assertEquals(List.of(prod.recipeId(), mMid.recipeId(), mTgt.recipeId()), r.steps().stream().map(PlannedStep::recipeId).toList());
            assertEquals(Map.of(), r.remaining());
        }
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, Map.of(LOG, 1), List.of(td), 16, 256, 0).status());
    }

    @Test void reverseConversionRemainsReachableThroughAnIndependentCoProduct() {
        MaterialRef tgt = m("reverse_coproduct_target");
        RecipeNode toP = rec("reverse_coproduct_use", PLANK, 1, req(STICK, 1)), toS = rec("reverse_coproduct_inverse", STICK, 1, req(PLANK, 1)),
                ind = joint("reverse_coproduct_independent", tgt, Map.of(tgt, 1L, STICK, 1L), req(LOG, 1));
        var r = PureRecipePlanner.resolve(graph(toP, toS, ind), Map.of(LOG, 1L), List.of(new IngredientRef(List.of(PLANK), 1L, NbtMatchMode.PARTIAL), req(tgt, 1)), 10, 1000, 256);
        assertEquals(Status.SUCCESS, r.status(), r.toString());
        assertEquals(List.of(step(ind, 1), step(toP, 1)), r.steps()); assertEquals(Map.of(), r.remaining());
    }

    @Test void reverseConversionWithoutAFirstBatchDoesNotEnumerateLargerPartialBatches() {
        MaterialRef oth = m("unseeded_reverse_other");
        var g = graph(rec("unseeded_reverse_first", STICK, 1, req(LOG, 1)), rec("unseeded_reverse_second", STICK, 1, req(oth, 1)),
                rec("unseeded_reverse_log", LOG, 1, req(STICK, 1)), rec("unseeded_reverse_other_seed", oth, 1, req(STICK, 1)));
        var r = PureRecipePlanner.resolve(g, Map.of(), List.of(new IngredientRef(List.of(STICK), 10_000_000L, NbtMatchMode.PARTIAL)), 10, 100, 256);
        assertEquals(Status.UNRESOLVABLE, r.status(), r.toString()); assertEquals(FailureReason.CYCLE, r.failureReason()); assertTrue(r.expandedStates() < 10, r.toString());
    }

    @Test void deferredCoProductCanAccumulateFromSeveralLaterDemands() {
        MaterialRef oth = m("other"), ext = m("extra");
        RecipeNode a = joint("first", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1)), b = joint("second", ext, Map.of(ext, 1L, STICK, 2L), req(oth, 1));
        var r = PureRecipePlanner.resolve(graph(a, b), Map.of(LOG, 1, oth, 1), List.of(req(STICK, 3), req(PLANK, 1), req(ext, 1)), 10, 1000, 256);
        assertTrue(r.feasible(), r.toString()); assertEquals(1L, execs(r, a)); assertEquals(1L, execs(r, b)); assertEquals(Map.of(), r.remaining());
    }

    @Test void deferredCoProductRollsBackLaterRecipeChoiceAndItsInventory() {
        MaterialRef oth = m("other"), ghost = m("ghost");
        RecipeNode bad = joint("a_bad", PLANK, Map.of(PLANK, 1L, STICK, 1L, ghost, 1L), req(LOG, 1)),
                good = joint("b_good", PLANK, Map.of(PLANK, 1L, STICK, 2L), req(oth, 1));
        var g = graph(bad, good);
        for (int memo : List.of(0, 256)) {
            var r = PureRecipePlanner.resolve(g, Map.of(LOG, 1, oth, 1), List.of(req(STICK, 2), req(PLANK, 1)), 10, 1000, memo);
            assertTrue(r.feasible(), r.toString()); assertTrue(r.backtracks() > 0);
            assertEquals(List.of(step(good, 1)), r.steps()); assertEquals(Map.of(LOG, 1L), r.remaining());
            assertTrue(r.materialFlow().events().stream().noneMatch(e -> e instanceof Production p && p.recipe().recipeId().equals(bad.recipeId())));
            assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, Map.of(LOG, 1, oth, 1), List.of(req(STICK, 2), req(PLANK, 1), req(ghost, 1)), 10, 1000, memo).status());
        }
    }

    @Test void deferralCannotCompleteARecipeBeforeItsInputsOrRotateWithoutProgress() {
        var g = graph(joint("cyclic", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(STICK, 1)));
        for (var roots : List.of(List.of(req(STICK, 1), req(PLANK, 1)), List.of(req(PLANK, 1), req(STICK, 1)))) {
            var r = PureRecipePlanner.resolve(g, Map.of(), roots, 10, 200, 0);
            assertEquals(Status.UNRESOLVABLE, r.status(), r.toString()); assertTrue(r.expandedStates() < 30, r.toString()); assertEquals(Map.of(), r.remaining());
        }
        var np = PureRecipePlanner.resolve(graph(joint("missing", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1))), Map.of(), List.of(req(STICK, 1), req(PLANK, 1)), 10, 200, 0);
        assertEquals(Status.UNRESOLVABLE, np.status()); assertTrue(np.expandedStates() < 30, np.toString());
    }

    @Test void deferralHonorsLaterDemandRecipeRestrictionsAndBudgets() {
        RecipeNode prod = joint("joint", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1)), plain = rec("plain", PLANK, 1, req(LOG, 1));
        var g = graph(prod, plain); var stock = Map.of(LOG, 1); var roots = List.of(req(STICK, 1), req(PLANK, 1));
        for (var pref : List.of(new PlanningPreferences(Map.of(), Map.of(), Set.of(prod.recipeId())),
                new PlanningPreferences(Map.of(PLANK.itemId().toString(), RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of()))) {
            assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, stock, roots, 10, 1000, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), pref).status());
        }
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, stock, roots, 10, 1000, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(PLANK.itemId(), plain.recipeId())).status());
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, stock, List.of(req(STICK, 1), new IngredientRef(List.of(PLANK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false)), 10, 1000, 256).status());
        var bud = PureRecipePlanner.resolve(g, stock, roots, 10, 1, 256);
        assertEquals(Status.SEARCH_LIMIT, bud.status()); assertEquals(Map.of(LOG, 1L), bud.remaining());
        MaterialRef end = m("end");
        assertEquals(Status.STEP_LIMIT, PureRecipePlanner.resolve(graph(prod, rec("consumer", end, 1, req(PLANK, 1))), stock, List.of(req(STICK, 1), req(end, 1)), 1, 1000, 256).status());
    }

    @Test void deferredMatchingRespectsNbtAndStockOnlyConsumption() {
        MaterialRef red = new MaterialRef(STICK.itemId(), "{color:1}"), blue = new MaterialRef(STICK.itemId(), "{color:2}");
        var g = graph(joint("colored", PLANK, Map.of(PLANK, 1L, red, 2L), req(LOG, 1)));
        var r = PureRecipePlanner.resolve(g, Map.of(LOG, 1), List.of(new IngredientRef(List.of(red), 2, NbtMatchMode.EXACT, DemandRole.CONSUMED, false), req(PLANK, 1)), 10, 1000, 256);
        assertTrue(r.feasible(), r.toString()); assertEquals(Map.of(), r.remaining());
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, Map.of(LOG, 1), List.of(req(blue, 1), req(PLANK, 1)), 10, 1000, 256).status());
    }

    @Test void coProductsShareExecutionsInEitherDemandOrderAndKeepBatchSurplus() {
        var sel = joint("joint", PLANK, Map.of(PLANK, 2L, STICK, 1L), req(LOG, 1));
        var oth = new RecipeNode(sel.recipeId(), STICK, 1L, sel.inputs(), sel.modTypeId(), sel.recipeTypeId(), sel.magicCosts(), false, false, sel.guaranteedOutputs());
        var g = graph(sel, oth);
        for (var roots : List.of(List.of(req(PLANK, 1), req(STICK, 1)), List.of(req(STICK, 1), req(PLANK, 1)), List.of(req(PLANK, 5), req(STICK, 3)))) {
            long b = roots.get(0).count() == 5 ? 3L : 1L;
            var r = PureRecipePlanner.resolve(g, Map.of(LOG, b), roots, 10);
            assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(sel, b)), r.steps());
            assertEquals(Map.of(PLANK, 1L), r.remaining()); assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 7L * b)), r.magicCosts());
        }
    }

    @Test void failedCoProductBranchRestoresEveryOutputAndMaterialEvent() {
        MaterialRef spare = m("spare"), fin = m("final"), ghost = m("ghost");
        RecipeNode bad = joint("a_joint", PLANK, Map.of(PLANK, 1L, STICK, 1L, ghost, 1L), req(LOG, 1)),
                fb = rec("b_fallback", PLANK, 1, req(spare, 1)), last = rec("last", fin, 1, req(LOG, 1));
        var g = graph(bad, fb, last); var stock = Map.of(LOG, 1, spare, 1);
        var r = PureRecipePlanner.resolve(g, stock, List.of(req(PLANK, 1), req(fin, 1)), 20);
        assertTrue(r.feasible(), r.toString()); assertTrue(r.backtracks() > 0); assertEquals(Map.of(), r.remaining());
        assertTrue(r.materialFlow().events().stream().noneMatch(e -> e instanceof Production p && p.recipe().recipeId().equals(bad.recipeId())));
        assertFalse(PureRecipePlanner.resolve(g, stock, List.of(req(PLANK, 1), req(fin, 1), req(STICK, 1)), 20).feasible());
    }

    @Test void splitsDemandBetweenRoutesInLargeChunks() {
        MaterialRef oth = m("other"); RecipeNode f = rec("first", STICK, 1, req(LOG, 1)), s = rec("second", STICK, 1, req(oth, 1));
        var g = graph(f, s);
        for (long sc : List.of(1L, 100_000_000L)) {
            var r = PureRecipePlanner.resolve(g, Map.of(LOG, 6L * sc, oth, 4L * sc), List.of(req(STICK, 10L * sc)), 20, 2000, 256);
            assertTrue(r.feasible(), r.toString()); assertEquals(6L * sc, execs(r, f)); assertEquals(4L * sc, execs(r, s));
            assertEquals(2, r.steps().size()); assertEquals(Map.of(), r.remaining());
        }
        assertEquals(List.of(step(f, 10)), PureRecipePlanner.resolve(g, Map.of(LOG, 10, oth, 4), List.of(req(STICK, 10)), 20).steps());
    }

    @Test void splitsLargeOrderAtTheCapacityOfARecursiveInput() {
        MaterialRef ore = m("capacity_ore"), dust = m("capacity_dust"), oth = m("capacity_other");
        RecipeNode mill = rec("capacity_mill", dust, 3, req(ore, 2)), press = rec("capacity_press", LOG, 2, req(dust, 3)),
                f = rec("capacity_first", STICK, 1, req(LOG, 1)), s = rec("capacity_second", STICK, 1, req(oth, 1));
        long fc = 617_283_947L, oc = 382_716_053L;
        var r = PureRecipePlanner.resolve(graph(mill, press, f, s), Map.of(ore, fc - 1, LOG, 1L, oth, oc), List.of(req(STICK, fc + oc)), 30, 512, 128);
        assertEquals(Status.SUCCESS, r.status(), r.toString()); assertEquals(fc, execs(r, f)); assertEquals(oc, execs(r, s));
        assertEquals((fc - 1) / 2, execs(r, press)); assertEquals(execs(r, press), execs(r, mill)); assertEquals(Map.of(), r.remaining());
    }

    @Test void duplicateStockAllocationsDoNotRepeatAnImpossibleSuffix() {
        List<IngredientRef> roots = new ArrayList<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int i = 0; i < 30; i++) { MaterialRef p = m("duplicate_stock_" + i), a = m("absent_stock_" + i); roots.add(new IngredientRef(List.of(p, a), 1L, NbtMatchMode.ANY)); stock.put(p, 1L); }
        MaterialRef miss = m("duplicate_stock_missing"); roots.add(req(miss, 1));
        var r = PureRecipePlanner.resolve(emptyGraph(), stock, roots, 64, 64, 0, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(Status.UNRESOLVABLE, r.status(), r.toString()); assertEquals(List.of(req(miss, 1)), r.missing()); assertEquals(31, r.expandedStates());
    }

    @Test void splitRoutesCanBacktrackForALaterDependentDemand() {
        MaterialRef oth = m("other"), fin = m("final");
        RecipeNode f = rec("a_first", STICK, 1, req(LOG, 1)), s = rec("b_second", STICK, 1, req(oth, 1)), l = rec("last", fin, 1, req(LOG, 2));
        var r = PureRecipePlanner.resolve(graph(f, s, l), Map.of(LOG, 6, oth, 6), List.of(req(STICK, 10), req(fin, 1)), 30, 20000, 2048);
        assertTrue(r.feasible(), r.toString()); assertTrue(r.backtracks() > 0);
        assertEquals(4L, execs(r, f)); assertEquals(6L, execs(r, s)); assertEquals(Map.of(), r.remaining());
    }

    @Test void splitsRoutesWithRecursiveInputsAndDoesNotDoubleSpendCoProducts() {
        MaterialRef oth = m("other"), raw = m("raw");
        RecipeNode f = joint("first", STICK, Map.of(STICK, 1L, PLANK, 1L), req(LOG, 1)),
                s = joint("second", STICK, Map.of(STICK, 1L, PLANK, 1L), req(oth, 1)), in = rec("input", LOG, 1, req(raw, 1));
        var g = graph(f, s, in); var stock = Map.of(raw, 6, oth, 4);
        for (var roots : List.of(List.of(req(STICK, 10), req(PLANK, 10)), List.of(req(PLANK, 10), req(STICK, 10)))) {
            var r = PureRecipePlanner.resolve(g, stock, roots, 30, 20000, 2048);
            assertTrue(r.feasible(), r.toString()); assertEquals(6L, execs(r, f)); assertEquals(4L, execs(r, s)); assertEquals(Map.of(), r.remaining());
        }
        for (var roots : List.of(List.of(req(STICK, 10), req(PLANK, 11)), List.of(req(PLANK, 11), req(STICK, 10)))) {
            assertFalse(PureRecipePlanner.resolve(g, stock, roots, 30, 20000, 2048).feasible());
        }
    }

    @Test void splitBatchesRespectInputAndOutputCountsAndInitialStock() {
        MaterialRef oth = m("other"); RecipeNode f = rec("first", STICK, 3, req(LOG, 2)), s = rec("second", STICK, 2, req(oth, 1));
        var r = PureRecipePlanner.resolve(graph(f, s), Map.of(LOG, 4, oth, 2, STICK, 1), List.of(req(STICK, 10)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(2L, execs(r, f)); assertEquals(2L, execs(r, s)); assertEquals(Map.of(STICK, 1L), r.remaining());
    }

    @Test void partialCoProductsCanUnlockAPreviouslyUnreachableRoute() {
        RecipeNode f = joint("first", STICK, Map.of(STICK, 1L, PLANK, 1L), req(LOG, 1)), s = rec("second", STICK, 1, req(PLANK, 1));
        var r = PureRecipePlanner.resolve(graph(f, s), Map.of(LOG, 6), List.of(req(STICK, 10)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(6L, execs(r, f)); assertEquals(4L, execs(r, s)); assertEquals(Map.of(PLANK, 2L), r.remaining());
    }

    @Test void partialSeededConversionsRemainUsableWithoutOpeningUnseededCycles() {
        MaterialRef oth = m("other");
        RecipeNode f = rec("first", STICK, 1, req(LOG, 1)), s = rec("second", STICK, 1, req(oth, 1));
        var g = graph(f, s, rec("reverse_first", LOG, 1, req(STICK, 1)), rec("reverse_second", oth, 1, req(STICK, 1)));
        var r = PureRecipePlanner.resolve(g, Map.of(LOG, 6, oth, 4), List.of(req(STICK, 10)), 30, 20000, 2048);
        assertTrue(r.feasible(), r.toString()); assertEquals(6L, execs(r, f)); assertEquals(4L, execs(r, s));
        assertFalse(PureRecipePlanner.resolve(g, Map.of(), List.of(req(STICK, 10)), 30, 20000, 2048).feasible());
    }

    @Test void jointOutputsCountTogetherWhenCheckingBroadFamilyGrowth() {
        var prod = joint("growth", PLANK, Map.of(PLANK, 1L, STICK, 1L), req(LOG, 1));
        var r = PureRecipePlanner.resolve(graph(prod), Map.of(LOG, 1), List.of(new IngredientRef(List.of(LOG, PLANK, STICK), 2)), 10);
        assertTrue(r.feasible(), r.toString()); assertEquals(1L, execs(r, prod)); assertEquals(Map.of(), r.remaining());
    }

    @Test void outputOverflowCannotLeaveAnyCoProductInStock() {
        var r = PureRecipePlanner.resolve(graph(joint("overflow", PLANK, Map.of(PLANK, 1L, STICK, Long.MAX_VALUE), req(LOG, 1))), Map.of(LOG, 2), List.of(req(PLANK, 2)), 10);
        assertFalse(r.feasible(), r.toString()); assertEquals(Map.of(LOG, 2L), r.remaining());
    }

    @Test void partialProductionStillHonorsForcedExcludedAndPreferredRecipes() {
        MaterialRef oth = m("other"); RecipeNode f = rec("first", STICK, 1, req(LOG, 1)), s = rec("second", STICK, 1, req(oth, 1));
        var g = graph(f, s); var roots = List.of(req(STICK, 10)); var stock = Map.of(LOG, 6, oth, 4);
        assertFalse(PureRecipePlanner.resolve(g, stock, roots, 20, 2000, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(STICK.itemId(), f.recipeId())).feasible());
        assertFalse(PureRecipePlanner.resolve(g, stock, roots, 20, 2000, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), new PlanningPreferences(Map.of(), Map.of(), Set.of(s.recipeId()))).feasible());
        var r = PureRecipePlanner.resolve(g, stock, roots, 20, 2000, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                new PlanningPreferences(Map.of(STICK.itemId().toString(), new RecipeChoice.Normal(s.recipeId())), Map.of(), Set.of()));
        assertTrue(r.feasible(), r.toString()); assertEquals(s.recipeId(), r.steps().get(0).recipeId()); assertEquals(4L, execs(r, s)); assertEquals(6L, execs(r, f));
    }

    @Test void recursivelyPlansAndScalesBatchesWithoutMinecraftObjects() {
        var r = PureRecipePlanner.resolve(graph(rec("planks", PLANK, 4, req(LOG, 1)), rec("sticks", STICK, 4, req(PLANK, 2))), Map.of(LOG, 2), List.of(req(STICK, 8)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("planks", 1), step("sticks", 2)), r.steps());
    }

    @Test void prefersDirectMetalIngotDecompositionOverEquivalentProcessingChain() {
        MaterialRef ing = m("metal_ingot"), nug = m("metal_nugget"), tool = m("metal_tool");
        var r = PureRecipePlanner.resolve(graph(rec("process_tool", nug, 1, req(tool, 1)), rec("decompose_ingot", nug, 9, req(ing, 1)), rec("make_tool", tool, 1, req(ing, 1))),
                Map.of(ing, 1), List.of(req(nug, 1)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("decompose_ingot", 1)), r.steps());
    }

    @Test void forcedRecipeWinsWithoutRemovingAlternativeFromTheGraph() {
        MaterialRef t = m("forced_target"), a = m("forced_input_a"), b = m("forced_input_b");
        var g = graph(rec("forced_recipe_a", t, 1, req(a, 1)), rec("forced_recipe_b", t, 1, req(b, 1)));
        var r = PureRecipePlanner.resolve(g, Map.of(a, 1, b, 1), List.of(req(t, 1)), 20, 1024, 100, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(t.itemId(), id("forced_recipe_b")));
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("forced_recipe_b", 1)), r.steps()); assertEquals(2, g.recipesByOutput().get(t).size());
    }

    @Test void forcedRecipeIsHardAndDoesNotSilentlyFallBackToAnotherCandidate() {
        MaterialRef t = m("hard_forced_target"), av = m("hard_forced_available_input"), mi = m("hard_forced_missing_input");
        RecipeNode fb = rec("hard_forced_fallback", t, 1, req(av, 1)), fr = rec("hard_forced_selected", t, 1, req(mi, 1));
        var r = PureRecipePlanner.resolve(graph(fb, fr), Map.of(av, 1), List.of(req(t, 1)), 20, 1024, 100, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(t.itemId(), fr.recipeId()));
        assertFalse(r.feasible(), r.toString()); assertEquals(FailureReason.MISSING_INPUTS, r.failureReason(), r.toString());
        assertTrue(r.steps().stream().noneMatch(s -> s.recipeId().equals(fb.recipeId())));
    }

    @Test void noRecipeConsumesStockAndNeverFallsBackToARecursiveProducer() {
        MaterialRef t = m("stock_only_target"), in = m("stock_only_input");
        var r = PureRecipePlanner.resolve(graph(rec("stock_only_producer", t, 1, req(in, 1))), Map.of(t, 1, in, 1), List.of(req(t, 2)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), new PlanningPreferences(Map.of(t.itemId().toString(), RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of()));
        assertFalse(r.feasible(), r.toString()); assertTrue(r.steps().isEmpty()); assertEquals(1, r.missing().get(0).count());
    }

    @Test void savedNormalRecipeIsSoftAndFallsBackWhenItsInputsAreMissing() {
        MaterialRef t = m("saved_soft_target"), av = m("saved_soft_available"), mi = m("saved_soft_missing");
        RecipeNode fb = rec("saved_soft_fallback", t, 1, req(av, 1)), pr = rec("saved_soft_preferred", t, 1, req(mi, 1));
        var r = PureRecipePlanner.resolve(graph(fb, pr), Map.of(av, 1), List.of(req(t, 1)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                new PlanningPreferences(Map.of(t.itemId().toString(), new RecipeChoice.Normal(pr.recipeId())), Map.of(), Set.of()));
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(fb, 1)), r.steps());
    }

    @Test void savedExpensiveRecipeYieldsToSeededDuplicationAndRollsBackStock() {
        var f = preferredSearchFixture(1, 96); var r = f.resolve(Map.of(), Set.of());
        assertEquals(Status.SUCCESS, r.status(), r.toString()); assertEquals(List.of(step(f.fallback(), 1)), r.steps());
        assertEquals(Map.of(f.target(), 1L, f.raw(), 1L), r.remaining()); assertTrue(r.backtracks() > 0, r.toString());
        assertTrue(r.materialFlow().events().stream().filter(Production.class::isInstance).map(Production.class::cast).allMatch(e -> e.recipe().recipeId().equals(f.fallback().recipeId())));
        assertTrue(r.expandedStates() <= 128);
    }

    @Test void savedRecipeStillWinsWhenItCanBeCompletedWithinItsBudget() {
        var f = preferredSearchFixture(1, 0); var r = f.resolve(Map.of(), Set.of());
        assertEquals(Status.SUCCESS, r.status(), r.toString()); assertEquals(List.of(step(f.preferred(), 1)), r.steps());
    }

    @Test void nestedSavedRecipeYieldsWithoutAbandoningTheOuterSavedRecipe() {
        var f = preferredSearchFixture(1, 96); var prod = m("preferred_search_product");
        var pr = rec("preferred_search_parent", prod, 1, new IngredientRef(List.of(f.target()), 3, NbtMatchMode.STACK_IDENTITY));
        var fb = rec("preferred_search_parent_fallback", prod, 1, req(f.gel(), 1));
        var map = new HashMap<>(f.graph().recipesByOutput()); map.put(prod, List.of(fb, pr));
        var prefs = new PlanningPreferences(Map.of(prod.itemId().toString(), new RecipeChoice.Normal(pr.recipeId()), f.target().itemId().toString(), new RecipeChoice.Normal(f.preferred().recipeId())), Map.of(), Set.of());
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(map), Map.of(f.target(), 1, f.raw(), 1, f.gel(), 1), List.of(new IngredientRef(List.of(prod), 1, NbtMatchMode.STACK_IDENTITY)),
                256, 1024, 128, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), prefs);
        assertEquals(Status.SUCCESS, r.status(), r.toString()); assertEquals(List.of(step(f.fallback(), 1), step(pr, 1)), r.steps());
        assertEquals(Map.of(f.target(), 1L, f.raw(), 1L), r.remaining());
    }

    @Test void explicitlySelectedExpensiveRecipeDoesNotYieldToSeededDuplication() {
        var f = preferredSearchFixture(1, 96); var r = f.resolve(Map.of(f.target().itemId(), f.preferred().recipeId()), Set.of());
        assertEquals(Status.SEARCH_LIMIT, r.status(), r.toString()); assertTrue(r.steps().isEmpty());
    }

    @Test void savedExpensiveRecipeCannotFallBackToAnExcludedRecipe() {
        var f = preferredSearchFixture(1, 96); var r = f.resolve(Map.of(), Set.of(f.fallback().recipeId()));
        assertEquals(Status.SEARCH_LIMIT, r.status(), r.toString()); assertTrue(r.steps().isEmpty());
    }

    @Test void exhaustedSavedRouteWithNoSuccessfulAlternativeIsNotAProvenShortage() {
        var f = preferredSearchFixture(2, 96); var r = f.resolve(Map.of(), Set.of());
        assertEquals(Status.SEARCH_LIMIT, r.status(), r.toString()); assertEquals(Feasibility.UNKNOWN, r.feasibility());
        assertEquals(FailureReason.NONE, r.failureReason()); assertTrue(r.missing().isEmpty()); assertTrue(r.expandedStates() <= 128);
    }

    private static PreferredSearchFixture preferredSearchFixture(int gelPerCopy, int chainLen) {
        MaterialRef tgt = m("preferred_search_target"), gel = m("preferred_search_gel"), raw = m("preferred_search_raw"), prev = raw;
        Map<MaterialRef, List<RecipeNode>> recs = new HashMap<>();
        for (int i = 0; i < chainLen; i++) { var mid = m("preferred_search_intermediate_" + i); recs.put(mid, List.of(rec("preferred_search_chain_" + i, mid, 1, req(prev, 1)))); prev = mid; }
        RecipeNode pr = rec("preferred_search_from_scratch", tgt, 3, req(gel, 1), req(prev, 1)), fb = rec("preferred_search_copy", tgt, 4, req(gel, gelPerCopy), req(tgt, 1));
        recs.put(tgt, List.of(fb, pr)); return new PreferredSearchFixture(tgt, raw, gel, pr, fb, new ImmutableRecipeGraph(recs));
    }

    private record PreferredSearchFixture(MaterialRef target, MaterialRef raw, MaterialRef gel, RecipeNode preferred, RecipeNode fallback, ImmutableRecipeGraph graph) {
        Result resolve(Map<ResourceLocation, ResourceLocation> forced, Set<ResourceLocation> excluded) {
            return PureRecipePlanner.resolve(graph, Map.of(target, 1, raw, 1, gel, 1), List.of(req(target, 3)), 256, 128, 128, Long.MAX_VALUE, System::nanoTime, Set.of(), forced,
                    new PlanningPreferences(Map.of(target.itemId().toString(), new RecipeChoice.Normal(preferred.recipeId())), Map.of(), excluded));
        }
    }

    @Test void excludedRecipeKeepsAlternativeAvailableToThePlanner() {
        MaterialRef t = m("excluded_target"), in = m("excluded_input");
        RecipeNode ex = rec("excluded_recipe", t, 1, req(in, 1)), us = rec("usable_alternative", t, 1, req(in, 1));
        var r = PureRecipePlanner.resolve(graph(ex, us), Map.of(in, 1), List.of(req(t, 1)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), new PlanningPreferences(Map.of(), Map.of(), Set.of(ex.recipeId())));
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(us, 1)), r.steps());
    }

    @Test void missingFallbackIsNotReportedAsCycleBecauseAnExcludedRecipeWouldHaveLooped() {
        MaterialRef ing = m("crystal_matrix_ingot"), blk = m("crystal_matrix"), lat = m("diamond_lattice"), star = m("nether_star");
        RecipeNode ex = rec("crystal_matrix_ingot_normal", ing, 1, req(lat, 3), req(star, 3)), dec = rec("crystal_matrix_ingot_from_block", ing, 9, req(blk, 1)),
                cmp = rec("crystal_matrix", blk, 1, req(ing, 9)), fb = rec("crystal_matrix_ingot_table", ing, 1, req(lat, 6), req(star, 2));
        var r = PureRecipePlanner.resolve(graph(ex, dec, fb, cmp), Map.of(lat, 6), List.of(req(ing, 1)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                new PlanningPreferences(Map.of(ing.itemId().toString(), new RecipeChoice.Normal(dec.recipeId())), Map.of(), Set.of(ex.recipeId())));
        assertFalse(r.feasible()); assertFalse(r.missing().isEmpty()); assertEquals(FailureReason.MISSING_INPUTS, r.failureReason());
    }

    @Test void valueOnlyDemandCanUseTaggedOutputVariant() {
        MaterialRef sw = m("awakened_sword"), raw = m("sword_raw"), tSw = new MaterialRef(sw.itemId(), "{Unbreakable:1b}");
        var r = PureRecipePlanner.resolve(graph(rec("make_tagged_sword", tSw, 1, req(raw, 1))), Map.of(raw, 1), List.of(new IngredientRef(List.of(sw), 1, NbtMatchMode.ANY, DemandRole.CONSUMED)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("make_tagged_sword", 1)), r.steps());
    }

    @Test void anyNbtInputConsumesConcreteTaggedStockWithoutGraphBinding() {
        MaterialRef t = m("tag_agnostic_result"), in = m("tag_agnostic_input"), enc = new MaterialRef(in.itemId(), "{Enchantments:[{lvl:1s}]}");
        var r = PureRecipePlanner.resolve(graph(rec("consume_tagged_input", t, 1, new IngredientRef(List.of(in), 1, NbtMatchMode.ANY, DemandRole.CONSUMED))), Map.of(enc, 1), List.of(req(t, 1)), 20);
        assertTrue(r.feasible()); assertEquals(0L, r.remaining().getOrDefault(enc, 0L)); assertEquals(List.of(step("consume_tagged_input", 1)), r.steps());
    }

    @Test void taggedWoodenSwordCanTraverseSmithingUpgradeChain() {
        MaterialRef ws = m("wooden_sword"), tws = new MaterialRef(ws.itemId(), "{Unbreakable:1b}"), ss = m("stone_sword"), is = m("iron_sword"),
                ds = m("diamond_sword"), ns = m("netherite_sword"), ims = m("immemorialsword"), sb = m("soul_blade"), tpl = m("upgrade_template"),
                st = m("stone"), ib = m("iron_block"), db = m("diamond_block"), ni = m("netherite_ingot"), imi = m("immemorial_ingot"), si = m("soul_ingot");
        var g = graph(smith("wood_to_stone", ss, any(ws), req(st, 1), req(tpl, 1)), smith("stone_to_iron", is, any(ss), req(ib, 1), req(tpl, 1)),
                smith("iron_to_diamond", ds, any(is), req(db, 1), req(tpl, 1)), smith("diamond_to_netherite", ns, any(ds), req(ni, 1), req(tpl, 1)),
                smith("make_immemorial", ims, any(ns), req(imi, 1), req(tpl, 1)), smith("make_soul_blade", sb, any(ims), req(si, 1), req(tpl, 1)));
        var r = PureRecipePlanner.resolve(g, Map.of(tws, 1, st, 1, ib, 1, db, 1, ni, 1, imi, 1, si, 1, tpl, 6), List.of(new IngredientRef(List.of(sb), 1, NbtMatchMode.ANY)), 30);
        assertTrue(r.feasible(), r.toString()); assertEquals(6, r.steps().size());
    }

    @Test void anyDemandConsumesTaggedStockVariant() {
        MaterialRef p = m("plain_sword");
        assertTrue(PureRecipePlanner.resolve(emptyGraph(), Map.of(new MaterialRef(p.itemId(), "{Unbreakable:1b}"), 1), List.of(any(p)), 10).feasible());
    }

    @Test void reusableCatalystIsNotScaledOrConsumedAcrossBatches() {
        MaterialRef cop = m("copper"), ham = m("hammer"), pl = m("plate");
        var r = PureRecipePlanner.resolve(graph(rec("hammering", pl, 1, req(cop, 1), cat(ham, 1))), Map.of(cop, 10, ham, 1), List.of(req(pl, 10)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("hammering", 10)), r.steps()); assertEquals(1L, r.remaining().get(ham));
    }

    @Test void oneCatalystCanBeSharedByDifferentRecipeSteps() {
        MaterialRef ra = m("raw_a"), rb = m("raw_b"), h = m("shared_hammer"), pa = m("part_a"), pb = m("part_b"), res = m("shared_result");
        var r = PureRecipePlanner.resolve(graph(rec("make_a", pa, 1, req(ra, 1), cat(h, 1)), rec("make_b", pb, 1, req(rb, 1), cat(h, 1)), rec("assemble_shared", res, 1, req(pa, 1), req(pb, 1))),
                Map.of(ra, 1, rb, 1, h, 1), List.of(req(res, 1)), 20);
        assertTrue(r.feasible()); assertEquals(1L, r.remaining().get(h));
    }

    @Test void missingCatalystIsProducedOnceAndThenReused() {
        MaterialRef ir = m("hammer_iron"), cop = m("hammer_copper"), h = m("crafted_hammer"), pl = m("crafted_plate");
        var r = PureRecipePlanner.resolve(graph(rec("make_hammer", h, 1, req(ir, 2)), rec("crafted_hammering", pl, 1, req(cop, 1), cat(h, 1))), Map.of(ir, 2, cop, 10), List.of(req(pl, 10)), 20);
        assertTrue(r.feasible()); assertEquals(1L, r.steps().stream().filter(s -> s.recipeId().equals(id("make_hammer"))).count()); assertEquals(1L, r.remaining().get(h));
    }

    @Test void missingDurabilityToolIsProducedBeforeTheCuttingRecipe() {
        MaterialRef ir = m("cutting_tool_iron"), car = m("cutting_tool_carrot"), kn = m("cutting_tool_knife"), sl = m("cutting_tool_slices");
        var r = PureRecipePlanner.resolve(graph(rec("make_cutting_knife", kn, 1, req(ir, 1)), rec("cut_carrot", sl, 1, req(car, 1), dur(kn, 1))), Map.of(ir, 1, car, 1), List.of(req(sl, 1)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(id("make_cutting_knife"), id("cut_carrot")), r.steps().stream().map(PlannedStep::recipeId).toList());
    }

    @Test void twoCatalystSlotsStillRequireTwoTools() {
        MaterialRef raw = m("double_tool_raw"), tool = m("double_tool"), out = m("double_tool_output");
        var g = graph(rec("double_tool_recipe", out, 1, req(raw, 1), cat(tool, 1), cat(tool, 1)));
        assertFalse(PureRecipePlanner.resolve(g, Map.of(raw, 1, tool, 1), List.of(req(out, 1)), 20).feasible());
        assertTrue(PureRecipePlanner.resolve(g, Map.of(raw, 1, tool, 2), List.of(req(out, 1)), 20).feasible());
    }

    @Test void catalystTagCanCombineDifferentStockedVariants() {
        MaterialRef raw = m("tag_tool_raw"), it = m("iron_tool"), gt = m("gold_tool"), out = m("tag_tool_output");
        var r = PureRecipePlanner.resolve(graph(rec("tag_tool_recipe", out, 1, req(raw, 1), new IngredientRef(List.of(it, gt), 2, NbtMatchMode.EXACT, DemandRole.CATALYST))),
                Map.of(raw, 1, it, 1, gt, 1), List.of(req(out, 1)), 20);
        assertTrue(r.feasible()); assertEquals(1L, r.remaining().get(it)); assertEquals(1L, r.remaining().get(gt));
    }

    @Test void amplifiesTemplateFromFiftyNineStockToSixtyFiveOutput() {
        MaterialRef tpl = m("template_with_large_seed_stock"), st = m("stone_for_large_seed_stock");
        var r = PureRecipePlanner.resolve(graph(rec("duplicate_template_large_seed_stock", tpl, 2, req(tpl, 1), req(st, 7))), Map.of(tpl, 59, st, 49), List.of(req(tpl, 65)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("duplicate_template_large_seed_stock", 6)), r.steps());
    }

    @Test void amplifiesTemplateFromTwoStockToSixtyFiveOutputInSeedStages() {
        MaterialRef tpl = m("template_with_small_seed_stock"), st = m("stone_for_small_seed_stock");
        var r = PureRecipePlanner.resolve(graph(rec("duplicate_template_small_seed_stock", tpl, 2, req(tpl, 1), req(st, 7))), Map.of(tpl, 2, st, 441), List.of(req(tpl, 65)), 20);
        assertTrue(r.feasible(), r.toString());
        assertEquals(List.of(step("duplicate_template_small_seed_stock", 2), step("duplicate_template_small_seed_stock", 4), step("duplicate_template_small_seed_stock", 8),
                step("duplicate_template_small_seed_stock", 16), step("duplicate_template_small_seed_stock", 32), step("duplicate_template_small_seed_stock", 1)), r.steps());
        assertTrue(r.remaining().isEmpty());
    }

    @Test void runtimeNbtOutputStillRecognizesSmithingSelfAmplification() {
        var r = new SmithingTransformRecipe(id("runtime_template_duplicate"), Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE), Ingredient.of(Items.NETHERRACK), Ingredient.of(Items.DIAMOND), new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2));
        List<IngredientSpec> specs = new SmithingRecipeHandler().getIngredients(r);
        RecipeNode dup = ImmutableRecipeGraphProjector.projectRecipe(r, r.getResultItem(RegistryAccess.EMPTY), specs, "smithing", ResourceLocation.fromNamespaceAndPath("minecraft", "smithing"), false);
        assertFalse(dup.output().runtimeNbt()); assertTrue(SelfAmplifyingRecipePolicy.isSelfAmplifying(dup));
        var res = PureRecipePlanner.resolve(graph(dup), Map.of(dup.output(), 2, mc("netherrack"), 512, mc("diamond"), 512), SelfAmplifyingRecipePolicy.planningRoots(dup, 65, 2L), 20);
        assertTrue(res.feasible(), res.toString()); assertTrue(res.missing().isEmpty()); assertEquals(6, res.steps().size());
        assertEquals(65L, res.steps().stream().mapToLong(PlannedStep::batches).sum()); assertEquals(3L, res.steps().get(5).batches());
    }

    @Test void amplificationRecipeStillRequiresASeed() {
        MaterialRef tpl = m("template"), st = m("stone");
        var r = PureRecipePlanner.resolve(graph(rec("duplicate_template", tpl, 2, req(tpl, 1), req(st, 7))), Map.of(st, 49), List.of(req(tpl, 8)), 20);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(Map.of(st, 49L), r.remaining());
    }

    @Test void selfAmplifyingIntermediateScalesOtherInputsAcrossNodes() {
        MaterialRef tpl = m("template_with_cost"), st = m("template_cost_stone"), art = m("template_artifact");
        var r = PureRecipePlanner.resolve(graph(rec("duplicate_template_with_cost", tpl, 2, req(tpl, 1), req(st, 7)), rec("assemble_template_artifact", art, 1, req(tpl, 8))),
                Map.of(tpl, 1, st, 49), List.of(req(art, 1)), 20);
        assertTrue(r.feasible(), r.toString());
        assertEquals(List.of(step("duplicate_template_with_cost", 1), step("duplicate_template_with_cost", 2), step("duplicate_template_with_cost", 4), step("assemble_template_artifact", 1)), r.steps());
        assertTrue(r.remaining().isEmpty()); assertEquals(0L, r.remaining().getOrDefault(st, 0L));
    }

    private static Result resolveArchaicChain(String sfx, boolean withSeed) {
        MaterialRef ab = m("archaic_brick" + sfx), ss = m("soul_sand" + sfx), cl = m("clay" + sfx), cop = m("copper" + sfx), cp = m("copper_plate" + sfx),
                ac = m("archaic_circuit" + sfx), ia = m("intelligent_apparatus" + sfx), cm = m("controller_matrix" + sfx);
        var g = graph(rec("embers_alchemy_archaic_brick" + sfx, ab, 5, req(ab, 1), req(ss, 1), req(cl, 2)), rec("archaic_circuit" + sfx, ac, 1, req(ab, 4), req(cop, 2)),
                rec("intelligent_apparatus" + sfx, ia, 4, req(ac, 2), req(cop, 2), req(cp, 1)), rec("controller_matrix" + sfx, cm, 1, req(ia, 1), req(ab, 3)));
        Map<MaterialRef, Long> stock = new LinkedHashMap<>(Map.of(ss, 3L, cl, 6L, cop, 8L, cp, 1L));
        if (withSeed) stock.put(ab, 1L);
        return PureRecipePlanner.resolve(g, stock, List.of(req(cm, 1)), 20);
    }

    @Test void selfAmplifyingMaterialCanFeedASiblingIntermediateAndItsNestedRecipe() { assertTrue(resolveArchaicChain("", true).feasible()); }

    @Test void sharedSelfAmplifyingChainReportsItsBootstrapMaterial() {
        var r = resolveArchaicChain("_bootstrap", false);
        assertFalse(r.feasible(), r.toString());
        assertTrue(r.missing().stream().anyMatch(i -> i.alternatives().contains(m("archaic_brick_bootstrap"))), r.toString());
    }

    @Test void cycleTerminatesAndReportsCycle() {
        var r = PureRecipePlanner.resolve(graph(rec("log", LOG, 1, req(PLANK, 1)), rec("plank", PLANK, 1, req(LOG, 1))), Map.of(), List.of(req(LOG, 1)), 20);
        assertFalse(r.feasible()); assertEquals(1, r.missing().size()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(FailureReason.CYCLE, r.failureReason());
    }

    @Test void reverseCycleReportsTheUnsatisfiedInputInsteadOfTheStockedInput() {
        MaterialRef tgt = m("reverse_target"), st = m("reverse_stocked"), miss = m("reverse_missing");
        RecipeNode fwd = rec("reverse_forward", tgt, 1, req(st, 1), req(miss, 1)), rev = rec("reverse_blocked", miss, 1, req(tgt, 1));
        var r = PureRecipePlanner.resolve(graph(fwd, rec("reverse_stocked", st, 1, req(tgt, 1)), rev), Map.of(st, 1L), List.of(req(tgt, 1)), 20);
        assertEquals(FailureReason.CYCLE, r.failureReason()); assertNotNull(r.cycleTrace());
        assertEquals(miss, r.cycleTrace().blockedMaterial()); assertEquals(List.of(tgt, miss, tgt), r.cycleTrace().materialChain());
        assertEquals(List.of(rev.recipeId(), fwd.recipeId()), r.cycleTrace().involvedRecipes());
    }

    @Test void dependencyCycleDoesNotIncludeTheRecipeThatOnlyConsumesItsOutput() {
        MaterialRef out = m("outer");
        RecipeNode or = rec("outer", out, 1, req(LOG, 1)), lr = rec("log", LOG, 1, req(PLANK, 1)), pr = rec("plank", PLANK, 1, req(STICK, 1)), sr = rec("stick", STICK, 1, req(LOG, 1));
        var r = PureRecipePlanner.resolve(graph(or, lr, pr, sr), Map.of(), List.of(req(out, 1)), 20);
        assertEquals(FailureReason.CYCLE, r.failureReason(), r.toString()); assertNotNull(r.cycleTrace());
        assertEquals(List.of(LOG, PLANK, STICK, LOG), r.cycleTrace().materialChain());
        assertEquals(List.of(sr.recipeId(), pr.recipeId(), lr.recipeId()), r.cycleTrace().involvedRecipes());
    }

    @Test void terminalDecompressionLoopIsReportedAsCycle() {
        MaterialRef ing = m("cycle_ingot"), blk = m("cycle_block");
        var r = PureRecipePlanner.resolve(graph(rec("cycle_decompress", ing, 1, req(blk, 1)), rec("cycle_compress", blk, 1, req(ing, 1))),
                Map.of(), List.of(req(blk, 1)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(ing));
        assertFalse(r.feasible()); assertEquals(FailureReason.CYCLE, r.failureReason());
    }

    @Test void reverseConversionCannotConsumeAnAncestorWhenForwardChainExists() {
        MaterialRef n9 = m("acacia_log_9x"), n8 = m("acacia_log_8x"), n7 = m("acacia_log_7x");
        var r = PureRecipePlanner.resolve(graph(rec("compress_9x", n9, 1, req(n8, 9)), rec("decompress_9x", n8, 9, req(n9, 1)), rec("compress_8x", n8, 1, req(n7, 9))),
                Map.of(n7, 81), List.of(req(n9, 1)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("compress_8x", 9), step("compress_9x", 1)), r.steps());
    }

    private static ImmutableRecipeGraph compressionChain(String pfx, List<MaterialRef> tiers, boolean startAtTwo) {
        Map<MaterialRef, List<RecipeNode>> map = new LinkedHashMap<>();
        for (int t = 1; t < tiers.size(); t++) {
            MaterialRef lo = tiers.get(t - 1), hi = tiers.get(t); int label = startAtTwo ? t + 1 : t;
            var inputs = t == tiers.size() - 1 ? Collections.nCopies(9, req(lo, 1)) : List.of(req(lo, 9));
            map.computeIfAbsent(hi, k -> new ArrayList<>()).add(new RecipeNode(
                    id(pfx + "compress_" + label + "x"), hi, 1, inputs));
            map.computeIfAbsent(lo, k -> new ArrayList<>()).add(rec(pfx + "decompress_" + label + "x", lo, 9, req(hi, 1)));
        }
        return new ImmutableRecipeGraph(map);
    }

    @Test void fullCompressionChainNeverReturnsToAnAncestorTier() {
        List<MaterialRef> tiers = new ArrayList<>(); for (int t = 1; t <= 9; t++) tiers.add(m("full_chain_log_" + t + "x"));
        var r = PureRecipePlanner.resolve(compressionChain("full_chain_", tiers, true), Map.of(tiers.get(6), 81), List.of(req(tiers.get(7), 9)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(tiers.get(8)));
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("full_chain_compress_8x", 9)), r.steps());
    }

    @Test void deepCompressionProvesShortageBeforeEnumeratingSplits() {
        List<MaterialRef> tiers = new ArrayList<>();
        for (int t = 0; t <= 10; t++) tiers.add(m("deep_compression_" + t));
        var graph = compressionChain("deep_compression_", tiers, false);
        var raw = tiers.get(0);
        var block = tiers.get(1);
        var eight = tiers.get(9);
        var terminal = Set.of(tiers.get(10));
        for (var stock : List.of(Map.<MaterialRef, Long>of(), Map.of(block, 299_566_667L, tiers.get(10), 213L))) {
            for (int repeats : List.of(1, 11)) {
                var roots = List.of(req(eight, 9L * repeats));
                var r = PureRecipePlanner.resolve(graph, stock, roots,
                        4096, 65_536, 65_536, Long.MAX_VALUE, System::nanoTime, terminal,
                        Map.of(), PlanningPreferences.empty(), false);
                assertEquals(Status.UNRESOLVABLE, r.status(), r::toString);
                assertEquals(Feasibility.INFEASIBLE, r.feasibility());
                assertEquals(FailureReason.MISSING_INPUTS, r.failureReason());
                assertEquals(roots, r.missing());
                assertTrue(r.expandedStates() < 4_096, r::toString);
            }
        }

        // 一个 8x 来自现货，其余八个从铜锭加工；耗用超过 int 上限。
        long ingots = 8L * 387_420_489L;
        var mixed = PureRecipePlanner.resolve(graph, Map.of(raw, ingots, eight, 1L),
                List.of(req(eight, 9L)), 4096, 65_536, 65_536, Long.MAX_VALUE, System::nanoTime, terminal);
        assertTrue(mixed.feasible(), mixed::toString);
        assertEquals(0L, mixed.remaining().getOrDefault(raw, 0L));
        assertEquals(0L, mixed.remaining().getOrDefault(eight, 0L));
    }

    @Test void plansRawDemandAboveIntegerMaxWithoutTruncatingStock() {
        MaterialRef raw = m("large_chain_raw"); List<MaterialRef> tiers = new ArrayList<>(); tiers.add(raw);
        for (int t = 1; t <= 9; t++) tiers.add(m("large_chain_log_" + t + "x"));
        long reqCnt = 6L, rawDem = reqCnt * 387_420_489L;
        var r = PureRecipePlanner.resolve(compressionChain("large_chain_", tiers, false), Map.of(raw, 3_000_000_000L), List.of(req(tiers.get(8), reqCnt * 9L)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(tiers.get(9)));
        assertTrue(r.feasible(), r.toString()); assertTrue(rawDem > Integer.MAX_VALUE);
        assertEquals(rawDem, r.steps().stream().filter(s -> s.recipeId().equals(id("large_chain_compress_1x"))).mapToLong(s -> s.batches() * 9L).sum());
        assertEquals(3_000_000_000L - rawDem, r.remaining().getOrDefault(raw, 0L));
    }

    @Test void targetOutputIsAncestorDuringRecursiveResolution() {
        MaterialRef n9 = m("active_root_log_9x"), n8 = m("active_root_log_8x"), n7 = m("active_root_log_7x");
        var r = PureRecipePlanner.resolve(graph(rec("active_root_compress_9x", n9, 1, req(n8, 9)), rec("active_root_decompress_9x", n8, 9, req(n9, 1)), rec("active_root_compress_8x", n8, 1, req(n7, 9))),
                Map.of(), List.of(req(n8, 9)), 20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(n9));
        assertFalse(r.feasible()); assertTrue(r.steps().stream().noneMatch(s -> s.recipeId().equals(id("active_root_decompress_9x"))));
    }

    @Test void chainOrderSharesIronAcrossNuggetAndIngotRoots() {
        var ingot = mc("iron_ingot");
        var nugget = mc("iron_nugget");
        var raw = mc("raw_iron");
        var block = mc("iron_block");
        var unpack = rec("unpack_ingot", nugget, 9, any(ingot));
        var pack = new RecipeNode(id("pack_nuggets"), ingot, 1, Collections.nCopies(9, any(nugget)));
        var smelt = rec("smelt_iron", ingot, 1, any(raw));
        var g = graph(unpack, pack, smelt, rec("recycle_iron", nugget, 1, any(mc("iron_pickaxe"))),
                rec("unpack_block", ingot, 9, any(block)), rec("pack_ingots", block, 1, any(ingot).withCount(9)));
        var nuggets = any(nugget).withCount(30);
        var ingots = any(ingot).withCount(15);
        for (var roots : List.of(List.of(nuggets, ingots), List.of(ingots, nuggets))) {
            for (var stock : List.of(Map.of(ingot, 8, nugget, 72), Map.of(ingot, 15, nugget, 13),
                    Map.of(ingot, 18, nugget, 2))) {
                var result = PureRecipePlanner.resolveConfigured(g, stock, roots, 4096, 4096, 512,
                        Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
                assertEquals(Status.UNRESOLVABLE, result.status(), stock::toString);
                assertEquals(FailureReason.MISSING_INPUTS, result.failureReason());
                int shortfall = 165 - stock.get(ingot) * 9 - stock.get(nugget);
                assertEquals(List.of(any(ingot).withCount((shortfall + 8) / 9)), result.missing());
                assertNull(result.draftFlow());
                assertTrue(result.expandedStates() < 512, () -> "states=" + result.expandedStates());
            }
            var split = PureRecipePlanner.resolve(g, Map.of(ingot, 19), roots, 64, 4096);
            assertTrue(split.feasible());
            assertEquals(4, execs(split, unpack));
            var join = PureRecipePlanner.resolve(g, Map.of(ingot, 8, nugget, 93), roots, 64, 4096);
            assertTrue(join.feasible());
            assertEquals(7, execs(join, pack));
            var mixed = PureRecipePlanner.resolve(g, Map.of(ingot, 8, nugget, 72, raw, 3), roots, 64, 4096);
            assertTrue(mixed.feasible(), mixed.status()::toString);
            assertEquals(3, execs(mixed, smelt));
        }
        var chain = rec("chain", mc("chain"), 1, any(nugget), any(ingot), any(nugget));
        var preview = AsyncPurePlanningService.resolveInScope(g, Map.of(ingot, 8L, nugget, 72L), chain,
                15, 4096, 65536, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertEquals(List.of(step(pack, 4)), preview.steps());
        assertEquals(List.of(any(ingot).withCount(3)), preview.missing());
    }

    @Test void nineSlotConversionCannotFeedItsOwnInverseWhenQuantityProofIsUnavailable() {
        var pack = new RecipeNode(id("pack_nine"), STICK, 1, Collections.nCopies(9, any(PLANK)));
        var unpack = rec("unpack_nine", PLANK, 9, any(STICK));
        var free = rec("catalytic_source", PLANK, 1, cat(LOG, 1));
        var g = graph(pack, unpack, free, rec("alternative", STICK, 1, any(m("raw"))));
        var roots = List.of(any(PLANK).withCount(30), any(STICK).withCount(15));
        var stock = Map.of(STICK, 8L, PLANK, 72L);
        assertNull(PureSupplyProof.findQuantityShortage(g, stock, roots, 4096, () -> {}));
        var result = PureRecipePlanner.resolveConfigured(g, stock, roots, 4096, 4096, 512,
                Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertEquals(Status.UNRESOLVABLE, result.status());
        assertNull(result.draftFlow());
        assertFalse(execs(result, pack) > 0 && execs(result, unpack) > 0);
        var gain = rec("unpack_ten", PLANK, 10, any(STICK));
        var seeded = PureRecipePlanner.resolve(graph(pack, unpack, gain), Map.of(PLANK, 9),
                List.of(any(PLANK).withCount(10)), 64, 4096);
        assertTrue(seeded.feasible());
        assertEquals(1, execs(seeded, gain));
    }

    @Test void partialStockCannotBootstrapAZeroGainReverseCycle() {
        MaterialRef n9 = m("partial_acacia_log_9x"), n8 = m("partial_acacia_log_8x");
        var r = PureRecipePlanner.resolve(graph(rec("partial_compress_9x", n9, 1, req(n8, 9)), rec("partial_decompress_9x", n8, 9, req(n9, 1))), Map.of(n9, 1), List.of(req(n9, 2)), 20);
        assertFalse(r.feasible()); assertTrue(r.steps().stream().noneMatch(s -> s.recipeId().equals(id("partial_decompress_9x"))));
    }

    @Test void reportsAllIndependentMissingLeavesFromTheSelectedPlan() {
        MaterialRef ir = m("missing_iron"), gd = m("missing_gold"), art = m("missing_artifact");
        var r = PureRecipePlanner.resolve(graph(rec("assemble_missing_artifact", art, 1, req(ir, 2), req(gd, 3), req(ir, 4))), Map.of(), List.of(req(art, 1)), 20);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status());
        assertEquals(List.of(req(ir, 6), req(gd, 3)), r.missing()); assertEquals(List.of(step("assemble_missing_artifact", 1)), r.steps());
    }

    @Test void doesNotBlameStockedInputWhenLaterRootFails() {
        MaterialRef raw = m("available_upstream_stock"), part = m("satisfied_upstream_part"), miss = m("unavailable_later_root");
        var r = PureRecipePlanner.resolve(graph(rec("make_satisfied_upstream_part", part, 1, req(raw, 1))), Map.of(raw, 1000L), List.of(req(part, 1), req(miss, 1)),
                64, 1024, 0, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(List.of(req(miss, 1)), r.missing());
    }

    @Test void skipsUnavailableRecipeBeforeExploringIndependentStockChoices() {
        MaterialRef part = m("part_with_missing_terminal_input"), miss = m("unavailable_terminal_input");
        Map<MaterialRef, Long> stock = new HashMap<>(); List<IngredientRef> ins = new ArrayList<>();
        for (int s = 0; s < 10; s++) { MaterialRef a = m("stock_choice_" + s + "_a"), b = m("stock_choice_" + s + "_b"); stock.put(a, 64L); stock.put(b, 64L); ins.add(new IngredientRef(List.of(a, b), 1)); }
        ins.add(req(miss, 1));
        var r = PureRecipePlanner.resolve(graph(rec("part_with_missing_terminal_input", part, 1, ins.toArray(IngredientRef[]::new))), stock, List.of(req(part, 1)),
                64, 128, 0, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false);
        assertEquals(Status.UNRESOLVABLE, r.status(), r.toString()); assertEquals(List.of(req(miss, 1)), r.missing());
    }

    @Test void requiredLaterRootDoesNotRevisitEarlierStockChoices() {
        MaterialRef part = m("later_part"), comp = m("later_component"), miss = m("later_missing");
        List<IngredientRef> roots = new ArrayList<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int s = 0; s < 16; s++) { MaterialRef a = m("earlier_" + s + "_a"), b = m("earlier_" + s + "_b"); roots.add(new IngredientRef(List.of(a, b), 1)); stock.put(a, 1L); stock.put(b, 1L); }
        roots.add(req(part, 1));
        var g = graph(rec("later_part", part, 1, req(comp, 1)), rec("later_component", comp, 1, req(miss, 1)));
        var sh = PureRecipePlanner.resolve(g, stock, roots, 64, 512, 0);
        assertEquals(Status.UNRESOLVABLE, sh.status()); assertEquals(List.of(req(miss, 1)), sh.missing());
        assertNotNull(sh.previewTrace()); assertEquals(2, sh.steps().size()); assertTrue(sh.expandedStates() < 32); assertEquals(0, sh.backtracks());
        stock.put(miss, 1L);
        var ok = PureRecipePlanner.resolve(g, stock, roots, 64, 512, 0);
        assertTrue(ok.feasible(), ok.toString()); assertEquals(2, ok.steps().size());
    }

    @Test void unseededConversionAndCopyDoNotHideALaterRootShortage() {
        MaterialRef base = m("seed_base"), seed = m("seed_catalyst"), ing = m("seed_ingot"), blk = m("seed_block"), cp = m("seed_coproduct"), locked = m("seed_missing"), a = m("seed_a"), b = m("seed_b");
        var copy = rec("seed_copy", seed, 4, req(seed, 1), req(base, 1));
        var g = graph(copy, rec("seed_from_missing", seed, 1, req(locked, 1)), rec("seed_unpack", ing, 9, req(blk, 1)), rec("seed_make_ingot", ing, 1, req(seed, 2)), rec("seed_pack", blk, 1, req(ing, 9)));
        var roots = List.of(new IngredientRef(List.of(a, b), 1), req(ing, 2), req(seed, 1)); var stock = Map.of(base, 4L, a, 1L, b, 1L);
        var r = PureRecipePlanner.resolve(g, stock, roots, 64, 1024, 0);
        assertEquals(FailureReason.MISSING_INPUTS, r.failureReason()); assertEquals(0, r.expandedStates()); assertEquals(0, r.backtracks());
        assertNotNull(r.previewTrace()); assertEquals(roots, r.previewTrace().rootSpecs());
        var seeded = new HashMap<>(stock); seeded.put(seed, 1L);
        var av = PureRecipePlanner.resolve(g, seeded, roots, 64, 1024, 0);
        assertTrue(av.feasible(), av.toString()); assertTrue(av.steps().stream().anyMatch(s -> s.recipeId().equals(copy.recipeId())));
        var buckets = new HashMap<>(g.recipesByOutput()); buckets.put(cp, List.of(rec("seed_source", cp, 1, req(base, 1)).withAdditionalGuaranteedOutputs(Map.of(seed, 1L))));
        var rcp = new ArrayList<>(roots); rcp.add(0, req(cp, 1));
        assertNull(PureSupplyProof.findMissingRoot(new ImmutableRecipeGraph(buckets), stock, rcp, 1024, () -> {}));
    }

    @Test void seededConversionBoundaryDoesNotEnumerateEveryPartialBatch() {
        MaterialRef vert = m("boundary_vertical"), wood = m("boundary_wood"), sl = m("boundary_stripped_log"), sw = m("boundary_stripped_wood"), gl = m("boundary_giant_log"), dw = m("boundary_driftwood"), st = m("boundary_stairs");
        var cut = rec("boundary_cut", PLANK, 4, new IngredientRef(List.of(LOG, wood, sl, sw), 1));
        var tgt = rec("boundary_stairs", st, 4, req(PLANK, 1), req(PLANK, 1), req(PLANK, 1), req(PLANK, 1), req(PLANK, 1), req(PLANK, 1));
        var g = graph(tgt, rec("boundary_giant", PLANK, 64, req(gl, 1)), rec("boundary_revert", PLANK, 1, req(vert, 1)), cut, rec("boundary_drift", PLANK, 4, req(dw, 1)),
                rec("boundary_vertical", vert, 3, req(PLANK, 1), req(PLANK, 1), req(PLANK, 1)), rec("boundary_wood", wood, 3, req(LOG, 1), req(LOG, 1), req(LOG, 1), req(LOG, 1)),
                rec("boundary_stripped", sw, 3, req(sl, 4)));
        var sh = AsyncPurePlanningService.resolveInScope(g, Map.of(LOG, 2246L), tgt, 1498, 4096, 65536, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
        assertEquals(Status.UNRESOLVABLE, sh.status(), sh.toString()); assertEquals(FailureReason.MISSING_INPUTS, sh.failureReason());
        assertTrue(sh.expandedStates() <= 16); assertEquals(0, sh.backtracks()); assertEquals(Map.of(LOG, 2246L), sh.remaining()); assertEquals(List.of(cut.inputs().get(0)), sh.missing());
        for (int b : List.of(1497, 1498)) {
            long logs = (6L * b + 3L) / 4L;
            var av = AsyncPurePlanningService.resolveInScope(g, Map.of(LOG, logs), tgt, b, 4096, 65536, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());
            assertTrue(av.feasible(), av.toString()); assertEquals(List.of(step(cut, logs)), av.steps());
            assertEquals(0L, av.remaining().getOrDefault(LOG, 0L)); assertEquals(logs * 4L - b * 6L, av.remaining().getOrDefault(PLANK, 0L));
            assertNotNull(av.materialFlow());
            assertEquals(b * 6L, av.materialFlow().events().stream().filter(MaterialUse.class::isInstance).map(MaterialUse.class::cast).filter(u -> u.consumer() < 0).mapToLong(u -> u.materials().getOrDefault(PLANK, 0L)).sum());
        }
    }

    @Test void quantityProofIncludesAllProducerVariantsAndGuaranteedCoProducts() {
        MaterialRef alt = m("quantity_alternate"), side = m("quantity_side");
        RecipeNode pri = rec("quantity_primary", PLANK, 4, req(LOG, 1)), unp = rec("quantity_unpack", PLANK, 3, req(STICK, 1)), pk = rec("quantity_pack", STICK, 1, req(PLANK, 3));
        var roots = List.of(req(PLANK, 9)); var stock = Map.of(LOG, 2L, alt, 1L);
        assertEquals(roots.get(0), PureSupplyProof.findQuantityShortage(graph(pri, unp, pk), stock, roots, 4096, () -> {}));
        var ext = graph(pri, unp, rec("quantity_extra", PLANK, 1, req(alt, 1)), pk);
        assertNull(PureSupplyProof.findQuantityShortage(ext, stock, roots, 4096, () -> {})); assertTrue(PureRecipePlanner.resolve(ext, stock, roots, 64, 4096).feasible());
        var ws = graph(pri, unp, pk, rec("quantity_side", side, 1, req(alt, 1)).withAdditionalGuaranteedOutputs(Map.of(PLANK, 1L)));
        var sr = List.of(req(side, 1), roots.get(0));
        assertNull(PureSupplyProof.findQuantityShortage(ws, stock, sr, 4096, () -> {})); assertTrue(PureRecipePlanner.resolve(ws, stock, sr, 64, 4096).feasible());
    }

    @Test void quantityProofFallsBackForGrowthFreeProductionAndReturnedInputs() {
        var root = req(PLANK, 8); var gr = graph(rec("quantity_copy", PLANK, 2, req(PLANK, 1)));
        assertNull(PureSupplyProof.findQuantityShortage(gr, Map.of(PLANK, 1L), List.of(root), 4096, () -> {}));
        assertTrue(PureRecipePlanner.resolve(gr, Map.of(PLANK, 1L), List.of(root), 64, 4096).feasible());
        assertNull(PureSupplyProof.findQuantityShortage(graph(rec("quantity_free", PLANK, 1, cat(LOG, 1))), Map.of(LOG, 1L, PLANK, 1L), List.of(root), 4096, () -> {}));
        var rp = req(LOG, 1).withTransition(new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(PLANK, 8)), DemandRole.CONSUMED);
        var rg = graph(rec("quantity_returned", STICK, 1, rp)); var stock = Map.of(LOG, 1L, PLANK, 1L); var roots = List.of(req(STICK, 1), root);
        assertNull(PureSupplyProof.findQuantityShortage(rg, stock, roots, 4096, () -> {})); assertTrue(PureRecipePlanner.resolve(rg, stock, roots, 64, 4096).feasible());
        assertNull(PureSupplyProof.findQuantityShortage(rg, stock, List.of(rp, root), 4096, () -> {}));
    }

    @Test void quantityProofKeepsNbtOptimisticKindsSeparateAndArithmeticExact() {
        MaterialRef t1 = new MaterialRef(LOG.resourceId(), "{grade:1}"), t2 = new MaterialRef(LOG.resourceId(), "{grade:2}"), fl = MaterialRef.fluid(LOG.resourceId());
        var g = graph(rec("quantity_kind", PLANK, 4, req(t1, 1))); var root = req(PLANK, 9);
        assertEquals(root, PureSupplyProof.findQuantityShortage(g, Map.of(t1, 2L, fl, Long.MAX_VALUE), List.of(root), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(g, Map.of(t1, 2L, t2, 1L), List.of(root), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(g, Map.of(t1, Long.MAX_VALUE), List.of(req(PLANK, Long.MAX_VALUE)), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(g, Map.of(t1, 2L), List.of(root), 1, () -> {}));
        assertThrows(CancellationException.class, () -> PureSupplyProof.findQuantityShortage(g, Map.of(t1, 2L), List.of(root), 4096, () -> { throw new CancellationException(); }));
    }

    @Test void rootSupplyProofAllowsGuaranteedAndTransitionOutputsFromAnotherRoot() {
        MaterialRef src = m("root_supply_source"), prod = m("root_supply_product"), byp = m("root_supply_byproduct"), rem = new MaterialRef(id("root_supply_remainder"), "{state:1}");
        var in = req(src, 1).withTransition(new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(rem, 1)), DemandRole.CONSUMED);
        var p = new RecipeNode(id("root_supply_producer"), prod, 1, List.of(in), "crafting", id("crafting"), List.of(), false, false, Map.of(prod, 1L, byp, 1L));
        var r = PureRecipePlanner.resolve(graph(p), Map.of(src, 1L), List.of(req(prod, 1), req(byp, 1), req(rem, 1)), 64, 512);
        assertTrue(r.feasible(), r.toString()); assertEquals(1, r.steps().size());
    }

    @Test void backtracksAcrossEarlierRootWhenItsFirstRecipeConsumesLaterMaterial() {
        MaterialRef ore = m("ore"), fuel = m("fuel"), gear = m("gear");
        var r = PureRecipePlanner.resolve(graph(rec("gear_from_fuel", gear, 1, req(fuel, 1)), rec("gear_from_ore", gear, 1, req(ore, 1))), Map.of(ore, 1, fuel, 1), List.of(req(gear, 1), req(fuel, 1)), 20);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertEquals(List.of(step("gear_from_ore", 1)), r.steps()); assertTrue(r.backtracks() > 0);
    }

    @Test void equalCoveragePrefersRecipeWithFewerIndependentInputGroups() {
        MaterialRef t = m("simple_route_target"), si = m("simple_route_input"), ss = m("simple_route_seed"), ba = m("complex_route_a"), bb = m("complex_route_b"), ca = m("complex_route_seed_a"), cb = m("complex_route_seed_b");
        var r = PureRecipePlanner.resolve(graph(rec("a_complex_route", t, 1, req(ba, 4), req(bb, 4)), rec("z_simple_route", t, 1, req(si, 8)),
                rec("make_simple_input", si, 8, req(ss, 1)), rec("make_complex_a", ba, 4, req(ca, 1)), rec("make_complex_b", bb, 4, req(cb, 1))),
                Map.of(ss, 1, ca, 1, cb, 1), List.of(req(t, 1)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("make_simple_input", 1), step("z_simple_route", 1)), r.steps()); assertEquals(0, r.backtracks());
    }

    @Test void wideStockedAlternativesKeepDependencyRankingWithinTheWorkBudget() {
        MaterialRef tgt = m("wide_stocked_target"); List<IngredientRef> ins = new ArrayList<>(); Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int g = 0; g < 4; g++) {
            List<MaterialRef> alts = new ArrayList<>();
            for (int v = 0; v < 32; v++) { var mv = new MaterialRef(id("wide_stocked_input_" + g), "{variant:" + v + "}"); alts.add(mv); stock.put(mv, 1L); }
            ins.add(new IngredientRef(alts, 1L, NbtMatchMode.ANY));
        }
        List<RecipeNode> prods = new ArrayList<>(); for (int i = 0; i < 128; i++) prods.add(new RecipeNode(id("wide_stocked_" + i), tgt, 1L, ins));
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(tgt, prods)), stock, List.of(req(tgt, 1)), 20, 65536, 8192, 5_000L, new AtomicLong()::incrementAndGet);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("wide_stocked_0", 1)), r.steps()); assertEquals(7, r.expandedStates());
        assertEquals(124L, r.remaining().values().stream().mapToLong(Long::longValue).sum());
    }

    @Test void dependencyRankingKeepsItemAndFluidStockSeparateForTheSameId() {
        MaterialRef tgt = m("stock_kind_target"), shI = m("stock_kind_shared"), shF = MaterialRef.fluid(shI.resourceId()), fSeed = MaterialRef.fluid(id("stock_kind_seed")),
                fMid = MaterialRef.fluid(id("stock_kind_fluid_intermediate")), sSeed = m("stock_kind_item_seed"), uItem = m("stock_kind_intermediate");
        RecipeNode ip = rec("make_stock_kind_item", uItem, 1, req(sSeed, 1)), ir = rec("z_stock_kind_item_route", tgt, 1, req(uItem, 1));
        var g = graph(rec("a_stock_kind_fluid_route", tgt, 1, req(shF, 1)), ir, rec("make_stock_kind_fluid_intermediate", fMid, 1, req(fSeed, 1)), rec("make_stock_kind_fluid", shF, 1, req(fMid, 1)), ip);
        var r = PureRecipePlanner.resolve(g, Map.of(shI, 1, fSeed, 1, sSeed, 1), List.of(req(tgt, 1)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step(ip, 1), step(ir, 1)), r.steps()); assertEquals(Map.of(shI, 1L, fSeed, 1L), r.remaining());
    }

    @Test void uniqueDirectStockSkipsWideReachabilityWithoutChangingThePlan() {
        var tgt = new MaterialRef(id("wide_direct"), "{grade:1}"); List<RecipeNode> ps = new ArrayList<>();
        for (int i = 0; i < 128; i++) ps.add(rec("empty_" + i, tgt, 1, req(m("absent_" + i), 1)));
        ps.add(rec("stocked_last", tgt, 1, req(LOG, 1)));
        var g = new ImmutableRecipeGraph(Map.of(tgt, ps)); AtomicLong bc = new AtomicLong(), dc = new AtomicLong();
        var base = directOrder(g, Map.of(LOG, 8), List.of(req(tgt, 8)), bc, false);
        var dir = directOrder(g, Map.of(LOG, 8), List.of(req(tgt, 8)), dc, true);
        assertEquals(Status.SUCCESS, base.status()); assertEquals(base, dir); assertTrue(dc.get() < bc.get());
    }

    @Test void directStockFallsBackInTheSameFrameWhenASiblingNeedsItsInput() {
        MaterialRef tgt = new MaterialRef(id("wide_shared"), "{grade:1}"), mid = m("unstocked_intermediate");
        RecipeNode alt = rec("recursive", tgt, 1, req(mid, 1)), up = rec("upstream", mid, 1, req(PLANK, 1));
        List<RecipeNode> ps = new ArrayList<>(List.of(rec("shared", tgt, 1, req(LOG, 1))));
        for (int i = 0; i < 6; i++) ps.add(rec("empty_" + i, tgt, 1, req(m("absent_" + i), 1)));
        ps.add(alt);
        var g = new ImmutableRecipeGraph(Map.of(tgt, ps, mid, List.of(up)));
        var roots = List.of(req(tgt, 1), new IngredientRef(List.of(LOG, STICK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false));
        var base = directOrder(g, Map.of(LOG, 1, PLANK, 1), roots, new AtomicLong(), false);
        var r = directOrder(g, Map.of(LOG, 1, PLANK, 1), roots, new AtomicLong(), true);
        assertEquals(Status.SUCCESS, r.status()); assertTrue(r.backtracks() > 0);
        assertEquals(List.of(step(up, 1), step(alt, 1)), r.steps()); assertEquals(base, r);
    }

    private static Result directOrder(ImmutableRecipeGraph g, Map<MaterialRef, Integer> st, List<IngredientRef> roots, AtomicLong w, boolean dir) {
        return PureRecipePlanner.resolve(g, st, roots, 20, 4096, 256, Long.MAX_VALUE - 1, w::incrementAndGet, Set.of(), Map.of(), PlanningPreferences.empty(), false, false, dir);
    }

    private static Result rankOrder(ImmutableRecipeGraph g, Map<MaterialRef, Integer> st, List<IngredientRef> roots, boolean enabled) {
        return PureRecipePlanner.resolve(g, st, roots, 20, 4096, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), true, enabled);
    }

    @Test void wholeOrderStockRankingAvoidsTryingASingleBatchSeedFirst() {
        var tgt = new MaterialRef(id("stock_rank_target"), "{grade:1}");
        RecipeNode sc = rec("a_scarce", tgt, 4, req(LOG, 1), req(LOG, 1)), st = rec("z_stocked", tgt, 4, req(PLANK, 2), cat(STICK, 1));
        var stock = Map.of(tgt, 1, LOG, 2, PLANK, 32, STICK, 1); var roots = List.of(req(tgt, 65));
        for (var ord : List.of(List.of(sc, st), List.of(st, sc))) {
            var g = new ImmutableRecipeGraph(Map.of(tgt, ord));
            var base = rankOrder(g, stock, roots, false); var ranked = rankOrder(g, stock, roots, true);
            assertEquals(Status.SUCCESS, base.status()); assertEquals(base.steps(), ranked.steps());
            assertEquals(List.of(step(st, 16)), ranked.steps()); assertEquals(1L, ranked.remaining().get(STICK));
            assertTrue(ranked.expandedStates() < base.expandedStates());
        }
    }

    @Test void wholeOrderStockRankingCanRollBackAfterAnUnreservedSiblingFails() {
        var tgt = new MaterialRef(id("stock_rank_rollback"), "{grade:1}");
        RecipeNode a = rec("z_shared", tgt, 1, req(LOG, 1)), b = rec("a_independent", tgt, 1, any(PLANK));
        var g = graph(a, b); var stock = Map.of(LOG, 8, PLANK, 8);
        var roots = List.of(req(tgt, 8), new IngredientRef(List.of(LOG, STICK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false));
        var base = rankOrder(g, stock, roots, false); var r = rankOrder(g, stock, roots, true);
        assertEquals(Status.SUCCESS, base.status()); assertEquals(0, base.backtracks());
        assertEquals(Status.SUCCESS, r.status()); assertEquals(List.of(step(b, 8)), r.steps());
        assertEquals(7L, r.remaining().get(LOG)); assertEquals(base.materialFlow(), r.materialFlow()); assertTrue(r.backtracks() > 0);
        var lim = PureRecipePlanner.resolve(g, stock, roots, 20, base.expandedStates(), 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false, true);
        assertEquals(Status.SEARCH_LIMIT, lim.status()); assertEquals(Feasibility.UNKNOWN, lim.feasibility()); assertTrue(lim.steps().isEmpty());
    }

    @Test void wholeOrderStockRankingCannotOverrideALockOrExclusion() {
        var tgt = new MaterialRef(id("stock_rank_lock"), "{grade:1}");
        RecipeNode sc = rec("a_scarce", tgt, 1, req(LOG, 1)), st = rec("z_stocked", tgt, 1, req(PLANK, 1));
        var g = graph(sc, st); var stock = Map.of(LOG, 1, PLANK, 8); var roots = List.of(req(tgt, 8));
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, stock, roots, 20, 4096, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(PlanningPreferences.preferenceKey(tgt), sc.recipeId()), PlanningPreferences.empty(), false, true).status());
        assertEquals(Status.UNRESOLVABLE, PureRecipePlanner.resolve(g, stock, roots, 20, 4096, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), new PlanningPreferences(Map.of(), Map.of(), Set.of(st.recipeId())), false, true).status());
    }

    @Test void wholeOrderStockRankingDeductsExactSiblingReservations() {
        var tgt = new MaterialRef(id("reserved_target"), "{grade:1}");
        var g = graph(rec("a_reserved", tgt, 1, req(LOG, 1)), rec("z_unreserved", tgt, 1, req(PLANK, 1)));
        var stock = Map.of(LOG, 8, PLANK, 8); var roots = List.of(req(tgt, 8), req(LOG, 1));
        var base = rankOrder(g, stock, roots, false); var ranked = rankOrder(g, stock, roots, true);
        assertEquals(Status.SUCCESS, ranked.status()); assertEquals(base.steps(), ranked.steps()); assertTrue(base.backtracks() > 0); assertEquals(0, ranked.backtracks());
    }

    @Test void equalScoredCandidatesUseRecipeIdAsStableFinalTieBreaker() {
        MaterialRef t = m("stable_tie_target"), in = m("stable_tie_input");
        RecipeNode b = rec("tie_b", t, 1, req(in, 1)), a = rec("tie_a", t, 1, req(in, 1));
        var exp = List.of(step("tie_a", 1));
        assertEquals(exp, PureRecipePlanner.resolve(graph(b, a), Map.of(in, 1), List.of(req(t, 1)), 20).steps());
        assertEquals(exp, PureRecipePlanner.resolve(graph(a, b), Map.of(in, 1), List.of(req(t, 1)), 20).steps());
    }

    @Test void backtracksAcrossStockedIngredientAlternatives() {
        MaterialRef cop = m("copper"), tin = m("tin");
        var r = PureRecipePlanner.resolve(emptyGraph(), Map.of(cop, 1, tin, 1), List.of(new IngredientRef(List.of(cop, tin), 1), req(cop, 1)), 20);
        assertTrue(r.feasible()); assertEquals(0, r.remaining().size()); assertTrue(r.backtracks() > 0);
    }

    @Test void stockedFallbackVariantIsUsedWithoutCraftingPreferredVariant() {
        MaterialRef ww = mc("white_wool"), gw = mc("green_wool"), st = mc("string");
        var r = PureRecipePlanner.resolve(graph(rec("make_white_wool", ww, 1, req(st, 1))), Map.of(gw, 1, st, 1), List.of(new IngredientRef(List.of(ww, gw), 1)), 20);
        assertTrue(r.feasible()); assertTrue(r.steps().isEmpty()); assertEquals(1L, r.remaining().get(st));
    }

    @Test void preferredVariantIsProducedFirstOnlyAfterAcceptedStockRunsOut() {
        MaterialRef ww = mc("white_wool"), gw = mc("green_wool"), st = mc("string"), dye = m("green_dye");
        var r = PureRecipePlanner.resolve(graph(rec("make_green_wool", gw, 1, req(dye, 1)), rec("make_white_wool", ww, 1, req(st, 1))),
                Map.of(st, 1, dye, 1), List.of(new IngredientRef(List.of(gw, ww), 1)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("make_white_wool", 1)), r.steps()); assertEquals(1L, r.remaining().get(dye));
    }

    @Test void impossiblePreferredVariantFallsBackToAnotherProductiveVariant() {
        MaterialRef ww = mc("white_wool"), gw = mc("green_wool"), miss = m("missing_white_input"), dye = m("available_green_input");
        var r = PureRecipePlanner.resolve(graph(rec("blocked_white_wool", ww, 1, req(miss, 1)), rec("make_green_wool", gw, 1, req(dye, 1))),
                Map.of(dye, 1), List.of(new IngredientRef(List.of(ww, gw), 1)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("make_green_wool", 1)), r.steps());
    }

    @Test void preferredVariantDoesNotAuthorizeAZeroGainRecoloringChain() {
        MaterialRef ww = mc("white_wool"), gw = mc("green_wool"), rw = mc("red_wool"), pw = mc("purple_wool");
        var r = PureRecipePlanner.resolve(graph(rec("green_to_red", rw, 1, req(gw, 1)), rec("red_to_purple", pw, 1, req(rw, 1)), rec("purple_to_white", ww, 1, req(pw, 1))),
                Map.of(gw, 1), List.of(new IngredientRef(List.of(ww, gw, rw, pw), 2)), 20);
        assertFalse(r.feasible()); assertTrue(r.steps().isEmpty());
    }

    @Test void aggregatesTagVariantsWhilePreservingLaterExactDemand() {
        MaterialRef ww = m("white_wool"), bw = m("black_wool");
        var r = PureRecipePlanner.resolve(emptyGraph(), Map.of(ww, 4, bw, 4), List.of(new IngredientRef(List.of(ww, bw), 6), req(ww, 2)), 20);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertTrue(r.remaining().isEmpty());
    }

    @Test void producesOnlyTheUnreservedShortfallForAnyModeTagDemand() {
        MaterialRef ww = mc("white_wool"), gw = mc("green_wool"), dye = m("spare_green_dye");
        var r = PureRecipePlanner.resolve(graph(rec("make_reserved_green_wool", gw, 1, req(dye, 1))), Map.of(ww, 2, gw, 1, dye, 1),
                List.of(new IngredientRef(List.of(ww, gw), 2, NbtMatchMode.ANY, DemandRole.CONSUMED), req(ww, 2)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("make_reserved_green_wool", 1)), r.steps()); assertTrue(r.remaining().isEmpty());
    }

    @Test void largeTagUsesAggregateStockWithoutRecipeSearch() {
        List<MaterialRef> fuels = new ArrayList<>(); Map<MaterialRef, Integer> stock = new LinkedHashMap<>();
        for (int i = 0; i < 128; i++) { var f = m("fuel_" + i); fuels.add(f); stock.put(f, 1); }
        var r = PureRecipePlanner.resolve(emptyGraph(), stock, List.of(new IngredientRef(fuels, 96)), 20);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertTrue(r.expandedStates() <= 2);
    }

    @Test void mergesRepeatedEquivalentDemandsBeforeSearching() {
        var tok = m("token");
        var r = PureRecipePlanner.resolve(emptyGraph(), Map.of(tok, 9), List.of(req(tok, 1), req(tok, 3), req(tok, 5)), 20);
        assertTrue(r.feasible()); assertEquals(2, r.expandedStates()); assertTrue(r.remaining().isEmpty());
    }

    @Test void stockedTagVariantIsExpandedBeforeAbsentVariants() {
        MaterialRef pl = m("oak_plank"), oc = m("oak_chest"); List<MaterialRef> vs = new ArrayList<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int i = 0; i < 32; i++) { var v = m("absent_chest_" + i); vs.add(v); recs.put(v, List.of(rec("absent_chest_" + i, v, 1, req(m("missing_input_" + i), 1)))); }
        vs.add(oc); recs.put(oc, List.of(rec("oak_chest", oc, 1, req(pl, 1))));
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(oc, 1, pl, 7), List.of(new IngredientRef(vs, 8)), 20, 6);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertEquals(List.of(step("oak_chest", 7)), r.steps());
    }

    @Test void prefabStyleCompressedTagSkipsUnseededVariants() {
        MaterialRef dirt = m("dirt"), cd = m("compressed_dirt"), dd = m("prefab_double_compressed_dirt");
        List<MaterialRef> vs = new ArrayList<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int i = 0; i < 96; i++) { var dv = m("dead_double_dirt_" + i); vs.add(dv); recs.put(dv, List.of(rec("dead_double_dirt_" + i, dv, 1, req(m("missing_compressed_dirt_" + i), 9)))); }
        vs.add(dd); recs.put(cd, List.of(rec("compress_dirt", cd, 1, req(dirt, 9)))); recs.put(dd, List.of(rec("double_compress_dirt", dd, 1, req(cd, 9))));
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(dirt, 243), List.of(new IngredientRef(vs, 3)), 20, 20);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertEquals(List.of(step("compress_dirt", 27), step("double_compress_dirt", 3)), r.steps());
        assertTrue(r.expandedStates() < 20);
    }

    @Test void prefabTimberChainDoesNotPrewalkEveryLogVariantRecipe() {
        List<MaterialRef> logs = new ArrayList<>(); Map<MaterialRef, Integer> stock = new LinkedHashMap<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int s = 0; s < 67; s++) {
            var log = m("log_species_" + s); logs.add(log); stock.put(log, s == 66 ? 3 : 11);
            var prev = m("dead_log_input_" + s + "_0"); recs.put(log, List.of(rec("dead_log_recipe_" + s, log, 1, req(prev, 1))));
            for (int d = 1; d < 128; d++) { var next = m("dead_log_input_" + s + "_" + d); recs.put(prev, List.of(rec("dead_log_chain_" + s + "_" + d, prev, 1, req(next, 1)))); prev = next; }
        }
        MaterialRef b = m("bundle_of_timber"), h = m("heap_of_timber"), t = m("ton_of_timber");
        recs.put(b, List.of(rec("bundle_of_timber", b, 1, new IngredientRef(logs, 9)))); recs.put(h, List.of(rec("heap_of_timber", h, 1, req(b, 9)))); recs.put(t, List.of(rec("ton_of_timber", t, 1, req(h, 9))));
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), stock, List.of(req(t, 1)), 20, 1000, 1000, System.nanoTime() + 200_000_000L);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertEquals(List.of(step("bundle_of_timber", 81), step("heap_of_timber", 9), step("ton_of_timber", 1)), r.steps());
        assertTrue(r.expandedStates() < logs.size());
    }

    @Test void missingPrefabLogsStillReturnTheSelectedCompressionTrace() {
        List<MaterialRef> logs = new ArrayList<>(); for (int s = 0; s < 67; s++) logs.add(m("missing_log_" + s));
        MaterialRef b = m("missing_bundle"), h = m("missing_heap"), t = m("missing_ton");
        var r = PureRecipePlanner.resolve(graph(rec("missing_bundle", b, 1, new IngredientRef(logs, 9)), rec("missing_heap", h, 1, req(b, 9)), rec("missing_ton", t, 1, req(h, 9))),
                Map.of(), List.of(req(t, 1)), 20, 2000, 1000, System.nanoTime() + 200_000_000L);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status());
        assertEquals(logs, r.missing().get(0).alternatives()); assertEquals(729, r.missing().get(0).count());
        assertEquals(List.of(step("missing_bundle", 81), step("missing_heap", 9), step("missing_ton", 1)), r.steps());
    }

    @Test void partialBroadWoodStockRejectsCrossVariantConversionRingWithinBudget() {
        List<MaterialRef> logs = new ArrayList<>(), boards = new ArrayList<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int s = 0; s < 67; s++) { logs.add(m("ring_log_" + s)); boards.add(m("ring_board_" + s)); }
        for (int s = 0; s < logs.size(); s++) {
            recs.put(logs.get(s), List.of(rec("ring_log_" + s, logs.get(s), 1, req(boards.get(s), 1))));
            recs.put(boards.get(s), List.of(rec("ring_board_" + s, boards.get(s), 1, req(logs.get((s + 1) % logs.size()), 1))));
        }
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(logs.get(0), 1), List.of(new IngredientRef(logs, 2)), 20, 20000, 4000, System.nanoTime() + 200_000_000L);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertTrue(r.expandedStates() < 1000);
    }

    @Test void partialPrefabWoodStockRejectsDeepUnseededVariantsWithinBudget() {
        List<MaterialRef> logs = new ArrayList<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int s = 0; s < 67; s++) {
            var log = m("partial_log_" + s); logs.add(log); var in = m("partial_input_" + s + "_0");
            recs.put(log, List.of(rec("partial_log_recipe_" + s, log, 1, req(in, 1))));
            for (int d = 1; d < 128; d++) { var next = m("partial_input_" + s + "_" + d); recs.put(in, List.of(rec("partial_chain_" + s + "_" + d, in, 1, req(next, 1)))); in = next; }
        }
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(logs.get(0), 1), List.of(new IngredientRef(logs, 729)), 20, 20000, 4000, System.nanoTime() + 200_000_000L);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(1, r.expandedStates());
    }

    @Test void largeConservedFamilyUsesNoProducerIndexBeforeRejectingTheExactOriginalBudget() {
        var variants = new ArrayList<MaterialRef>();
        var catalog = new LinkedHashMap<MaterialRef, List<RecipeNode>>();
        for (int family = 0; family < 67; family++) {
            var target = m("count_proof_target_" + family);
            variants.add(target);
            for (int depth = 0; depth < 128; depth++) {
                MaterialRef input = m("count_proof_input_" + family + "_" + depth);
                catalog.put(target, List.of(rec("count_proof_recipe_" + family + "_" + depth,
                        target, 1, req(input, 1))));
                target = input;
            }
        }
        var g = new ImmutableRecipeGraph(catalog);
        var roots = List.of(new IngredientRef(variants, 729));
        PlanningLookupCache.run(() -> {
            var result = PureRecipePlanner.resolve(g, Map.of(variants.get(0), 1L), roots,
                    20, 20000, 4000, System.nanoTime() + 200_000_000L, System::nanoTime,
                    Set.of(), Map.of(), PlanningPreferences.empty(), false);
            assertEquals(Status.UNRESOLVABLE, result.status(), result::toString);
            assertEquals(FailureReason.MISSING_INPUTS, result.failureReason());
            assertEquals(1, result.expandedStates());
            assertEquals(0, PlanningLookupCache.currentStats().producerIndexBuilds(),
                    "零种子深链不应先生成整目录反向索引");
            return null;
        });
    }

    @Test void unitCountCertificateCannotIgnoreGrowthReturnsCoProductsOrUnverifiedIdentity() {
        var variants = List.of(LOG, PLANK, STICK, m("unit_other_a"), m("unit_other_b"));
        var root = new IngredientRef(variants, 2);
        var stock = Map.of(LOG, 1L);
        var conversion = rec("unit_conversion", PLANK, 1, req(LOG, 1));
        assertEquals(root, PureSupplyProof.findUnitCountShortage(graph(conversion), stock, root, 128, () -> {}));
        assertNull(PureSupplyProof.findUnitCountShortage(graph(conversion), Map.of(), root, 128, () -> {}));
        assertNull(PureSupplyProof.findUnitCountShortage(graph(conversion),
                Map.of(LOG, 1L, m("unrelated_stock"), Long.MAX_VALUE), root, 128, () -> {}));
        assertNull(PureSupplyProof.findUnitCountShortage(graph(conversion),
                Map.of(LOG, 1L, MaterialRef.fluid(LOG.resourceId()), 1L), root, 128, () -> {}));
        assertNull(PureSupplyProof.findUnitCountShortage(graph(conversion), stock, root, 1, () -> {}));
        assertThrows(CancellationException.class, () -> PureSupplyProof.findUnitCountShortage(
                graph(conversion), stock, root, 128, () -> { throw new CancellationException(); }));
        var growth = rec("unit_growth", PLANK, 2, req(LOG, 1));
        var free = rec("unit_free", PLANK, 1);
        var catalytic = rec("unit_catalytic", PLANK, 1, cat(LOG, 1));
        var simultaneous = conversion.withAdditionalGuaranteedOutputs(Map.of(STICK, 1L));
        var returned = rec("unit_returned", PLANK, 1, req(LOG, 1).withTransition(
                new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(STICK, 1)), DemandRole.CONSUMED));
        var dynamic = new RecipeNode(id("unit_dynamic"), PLANK, 1, List.of(req(LOG, 1)),
                "generic", id("crafting"), List.of(), false, true);
        var overflow = conversion.withAdditionalGuaranteedOutputs(Map.of(STICK, Long.MAX_VALUE));
        for (var alternative : List.of(growth, free, catalytic, simultaneous, returned, dynamic, overflow)) {
            assertNull(PureSupplyProof.findUnitCountShortage(graph(conversion, alternative), stock,
                    root, 128, () -> {}), alternative.toString());
        }
        // 默认配方ID可以与真实产物桶中的其他变体不同，不能漏算真实的增产候选。
        var alias = new RecipeNode(conversion.recipeId(), PLANK, 2, growth.inputs());
        var aliased = new ImmutableRecipeGraph(Map.of(PLANK, List.of(conversion, alias)),
                Map.of(conversion.recipeId(), conversion));
        assertNull(PureSupplyProof.findUnitCountShortage(aliased, stock, root, 128, () -> {}));
        assertTrue(PureRecipePlanner.resolve(graph(growth), stock, List.of(root), 20, 1000).feasible());
        // 真正的搜索预算耗尽必须保持 UNKNOWN，不能被“缺料证明”覆盖。
        var limited = PureRecipePlanner.resolve(graph(growth), stock, List.of(root), 20, 1);
        assertEquals(Feasibility.UNKNOWN, limited.feasibility());
        assertEquals(FailureReason.NONE, limited.failureReason());
    }

    @Test void earlyMissingRootUsesPhysicalAndQuotedAvailabilityAndNeverTreatsPatternsAsAbsent() {
        var missing = req(mc("iron_ingot"), 1);
        var supplied = req(mc("gold_ingot"), 1);
        var stock = Map.of(mc("gold_ingot"), 1L);
        var roots = List.of(supplied, missing);
        var quote = DeepPlanningFixture.paidOffer(id("unit_source"), Items.IRON_INGOT, 1);
        var otherQuote = DeepPlanningFixture.paidOffer(id("other_source"), Items.DIAMOND, 1);
        var good = PureRecipePlanner.resolveWithSourceStock(emptyGraph(), stock, roots, 20, 1000, 100,
                Long.MAX_VALUE, Set.of(), Map.of(), PlanningPreferences.empty(), true, quote);
        assertTrue(good.feasible(), good::toString);
        var bad = PureRecipePlanner.resolveWithSourceStock(emptyGraph(), stock, roots, 20, 1000, 100,
                Long.MAX_VALUE, Set.of(), Map.of(), PlanningPreferences.empty(), true, otherQuote);
        assertEquals(Status.UNRESOLVABLE, bad.status());
        assertEquals(List.of(missing), bad.missing());
        var boundary = missing.withRawTagIdentity(RawTagIdentity.ABSENT).withPatternBoundary(
                new PatternBoundary(PatternTarget.of(Items.IRON_INGOT.getDefaultInstance()), false));
        var pending = PureRecipePlanner.resolve(emptyGraph(), stock, List.of(supplied, boundary), 20, 1000);
        assertEquals(Status.PATTERN_PENDING, pending.status());
        assertEquals(1, pending.pendingPatterns().get(0).amount());
    }

    @Test void directMissingRootDoesNotConstructAnOutputIndexForLargeTaggedCatalog() {
        for (boolean tagged : List.of(false, true)) {
            var catalog = new LinkedHashMap<MaterialRef, List<RecipeNode>>();
            for (int i = 0; i < 5000; i++) {
                var output = tagged ? new MaterialRef(id("early_variant_" + i), "{v:1}") : m("early_variant_" + i);
                catalog.put(output, List.of(rec("early_recipe_" + i, output, 1, req(LOG, 1))));
            }
            var g = new ImmutableRecipeGraph(catalog);
            var missing = req(STICK, 1);
            PlanningLookupCache.run(() -> {
                var result = PureRecipePlanner.resolve(g, Map.of(LOG, 1L), List.of(req(LOG, 1), missing),
                        20, 20000, 4000, System.nanoTime() + 200_000_000L, System::nanoTime,
                        Set.of(), Map.of(), PlanningPreferences.empty(), false);
                assertEquals(Status.UNRESOLVABLE, result.status(), result::toString);
                assertEquals(List.of(missing), result.missing());
                assertEquals(0, result.expandedStates());
                assertEquals(0, PlanningLookupCache.currentStats().outputIndexBuilds());
                assertEquals(0, PlanningLookupCache.currentStats().producerIndexBuilds());
                return null;
            });
        }
    }

    @Test void publishedTaggedProducerVariantStillSuppliesItsItemOnlyRoot() {
        var tagged = new MaterialRef(PLANK.resourceId(), "{v:1}");
        var conversion = rec("tagged_early_supply", tagged, 1, req(LOG, 1));
        var g = graph(conversion);
        var root = new IngredientRef(List.of(PLANK), 1, NbtMatchMode.ANY);
        try {
            PublishedProjectionStore.publish(PublishedProjectionStore.build(g));
            var result = PureRecipePlanner.resolve(g, Map.of(LOG, 1L), List.of(root), 20, 1000);
            assertTrue(result.feasible(), result::toString);
        } finally {
            PublishedProjectionStore.clear();
        }
    }

    @Test void broadFamilyGuardPreservesRealAmplification() {
        MaterialRef oak = m("amplify_oak"), birch = m("amplify_birch");
        var r = PureRecipePlanner.resolve(graph(rec("duplicate_birch", birch, 2, req(oak, 1))), Map.of(oak, 1), List.of(new IngredientRef(List.of(oak, birch), 2)), 20);
        assertTrue(r.feasible()); assertEquals(List.of(step("duplicate_birch", 1)), r.steps());
    }

    @Test void entirelyUnseededLargeTagFailsWithoutSearchingEveryVariant() {
        List<MaterialRef> vs = new ArrayList<>(); Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>();
        for (int i = 0; i < 96; i++) { var v = m("dead_variant_" + i); vs.add(v); recs.put(v, List.of(rec("dead_variant_" + i, v, 1, req(m("missing_" + i), 1)))); }
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(), List.of(new IngredientRef(vs, 1)), 20, 4);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(1, r.expandedStates());
    }

    @Test void exactCompressedDemandSkipsUnseededProducerChain() {
        MaterialRef tim = m("timber"), ct = m("compressed_timber"), ton = m("ton_of_timber");
        var r = PureRecipePlanner.resolve(graph(rec("compress_timber", ct, 1, req(tim, 9)), rec("compress_ton_of_timber", ton, 1, req(ct, 9))), Map.of(), List.of(req(ton, 1)), 20, 2);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(1, r.expandedStates());
    }

    @Test void unseededReverseConversionIsPrunedWithoutExhaustingSearch() {
        MaterialRef c = m("compressed_stone"), dc = m("double_compressed_stone");
        var r = PureRecipePlanner.resolve(graph(rec("decompress_double", c, 9, req(dc, 1)), rec("compress_double", dc, 1, req(c, 9))), Map.of(), List.of(req(c, 9)), 20, 2);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(1, r.expandedStates());
    }

    @Test void stockedCompressedInputStillAllowsDecompression() {
        MaterialRef c = m("compressed_stone"), dc = m("double_compressed_stone");
        var r = PureRecipePlanner.resolve(graph(rec("decompress_double", c, 9, req(dc, 1)), rec("compress_double", dc, 1, req(c, 9))), Map.of(dc, 1), List.of(req(c, 9)), 20, 6);
        assertTrue(r.feasible()); assertEquals(List.of(step("decompress_double", 1)), r.steps());
    }

    @Test void existingTargetSeedAllowsCrossMaterialAmplification() {
        MaterialRef sh = m("shard"), cl = m("cluster");
        var graph = graph(rec("unpack_cluster", sh, 2, req(cl, 1)), rec("pack_cluster", cl, 1, req(sh, 1)));
        var r = PureRecipePlanner.resolve(graph, Map.of(sh, 1), List.of(req(sh, 2)), 20, 8);
        assertTrue(r.feasible()); assertEquals(List.of(step("pack_cluster", 1), step("unpack_cluster", 1)), r.steps());
        var terminalSeed = PureRecipePlanner.resolve(graph, Map.of(cl, 1), List.of(req(sh, 2)),
                20, 64, 64, Long.MAX_VALUE, System::nanoTime, Set.of(cl));
        assertTrue(terminalSeed.feasible(), terminalSeed::toString);
        assertEquals(List.of(step("unpack_cluster", 1)), terminalSeed.steps());
    }

    @Test void partialTraceRanksStockForTheOutstandingOrder() {
        MaterialRef tgt = m("partial_order"), rare = m("rare"), com = m("common"), bind = m("binder");
        RecipeNode rr = rec("a_rare", tgt, 1, req(rare, 1), req(bind, 1)), cr = rec("z_common", tgt, 1, req(com, 2), req(bind, 2));
        var r = PureRecipePlanner.resolve(graph(rr, cr), Map.of(rare, 1, com, 16), List.of(req(tgt, 10)), 20, 256);
        assertFalse(r.feasible()); assertEquals(List.of(step(cr, 10)), r.steps()); assertTrue(r.missing().containsAll(List.of(req(com, 4), req(bind, 20))));
    }

    @Test void partialStockOnlyPlansRemainingProductionBatches() {
        MaterialRef ing = m("partially_stocked_ingot"), ore = m("partially_stocked_ore");
        var r = PureRecipePlanner.resolve(graph(rec("smelt_remaining_ingots", ing, 1, req(ore, 1))), Map.of(ing, 77, ore, 7), List.of(req(ing, 84)), 20, 256);
        assertTrue(r.feasible()); assertEquals(List.of(step("smelt_remaining_ingots", 7)), r.steps());
    }

    @Test void quartzConversionsPruneReverseLoopInsteadOfReportingChiseledQuartzMissing() {
        MaterialRef q = m("quartz_block"), sl = m("quartz_slab"), ch = m("chiseled_quartz_block"), st = m("quartz_stairs");
        var r = PureRecipePlanner.resolve(graph(rec("slabs_from_chiseled", sl, 2, req(ch, 1)), rec("slabs_from_quartz", sl, 2, req(q, 1)),
                rec("chiseled_from_slabs", ch, 1, req(sl, 2)), rec("stairs_from_chiseled", st, 4, req(ch, 6))), Map.of(q, 8), List.of(req(sl, 1), req(st, 2), req(ch, 1)), 20);
        assertTrue(r.feasible()); assertEquals(Status.SUCCESS, r.status()); assertEquals(0, r.backtracks());
        assertTrue(r.steps().stream().anyMatch(s -> s.recipeId().equals(id("slabs_from_quartz"))));
    }

    @Test void searchBudgetProducesExplicitNonSuccessStatus() {
        MaterialRef t = m("target");
        var r = PureRecipePlanner.resolve(graph(rec("impossible_a", t, 1, req(LOG, 1)), rec("impossible_b", t, 1, req(PLANK, 1))), Map.of(LOG, 1, PLANK, 1), List.of(req(t, 2)), 20, 1);
        assertFalse(r.feasible()); assertEquals(Status.SEARCH_LIMIT, r.status()); assertTrue(r.expandedStates() > 1);
        assertEquals(Feasibility.UNKNOWN, r.feasibility()); assertTrue(r.missing().isEmpty());
        assertTrue(r.steps().isEmpty()); assertEquals(Map.of(LOG, 1L, PLANK, 1L), r.remaining());
    }

    @Test void stepBudgetProducesExplicitNonSuccessStatus() {
        MaterialRef b = m("board"), h = m("handle");
        var r = PureRecipePlanner.resolve(graph(rec("board", b, 1, req(LOG, 1)), rec("handle", h, 1, req(b, 1))), Map.of(LOG, 1), List.of(req(h, 1)), 1, 100);
        assertFalse(r.feasible()); assertEquals(Status.STEP_LIMIT, r.status()); assertTrue(r.steps().isEmpty()); assertEquals(Map.of(LOG, 1L), r.remaining());
    }

    @Test void expiredDeadlineProducesUnknownTimeLimit() {
        var r = PureRecipePlanner.resolve(emptyGraph(), Map.of(), List.of(req(LOG, 1)), 20, 100, 100, System.nanoTime() - 1L);
        assertFalse(r.feasible()); assertEquals(Feasibility.UNKNOWN, r.feasibility()); assertEquals(Status.TIME_LIMIT, r.status());
    }

    @Test void expiredSearchStillBuildsABoundedMultiMissingTrace() {
        MaterialRef ir = m("timed_out_iron"), gd = m("timed_out_gold"), art = m("timed_out_artifact");
        var r = PureRecipePlanner.resolve(graph(rec("assemble_timed_out_artifact", art, 1, req(ir, 2), req(gd, 3))), Map.of(), List.of(req(art, 1)), 20, 100, 100, System.nanoTime() - 1L);
        assertEquals(Status.TIME_LIMIT, r.status()); assertEquals(List.of(req(ir, 2), req(gd, 3)), r.missing()); assertEquals(List.of(step("assemble_timed_out_artifact", 1)), r.steps());
    }

    @Test void reachabilityIndexStopsAtTheSearchDeadline() {
        MaterialRef tgt = m("reachability_target"), miss = m("reachability_missing");
        List<RecipeNode> tps = new ArrayList<>(); for (int i = 0; i < 5; i++) tps.add(rec("reachability_producer_" + i, tgt, 1, req(miss, 1)));
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); recs.put(tgt, tps);
        for (int i = 0; i < 128; i++) { var o = m("reachability_output_" + i); recs.put(o, List.of(rec("reachability_recipe_" + i, o, 1, req(m("reachability_input_" + i), 1)))); }
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(), List.of(req(tgt, 1)), 20, 100, 100, 32L, new AtomicLong()::incrementAndGet);
        assertFalse(r.feasible()); assertEquals(Feasibility.UNKNOWN, r.feasibility()); assertEquals(Status.TIME_LIMIT, r.status());
    }

    @Test void singleProducerDoesNotScanUnrelatedGraphBeforeResolvingItsMissingInput() {
        MaterialRef tgt = m("focused_target"), miss = m("focused_missing");
        Map<MaterialRef, List<RecipeNode>> recs = new LinkedHashMap<>(); recs.put(tgt, List.of(rec("focused_producer", tgt, 1, req(miss, 1))));
        for (int i = 0; i < 128; i++) { var o = m("unrelated_output_" + i); recs.put(o, List.of(rec("unrelated_recipe_" + i, o, 1, req(m("unrelated_input_" + i), 1)))); }
        var r = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recs), Map.of(), List.of(req(tgt, 1)), 20, 100, 100, 20L, new AtomicLong()::incrementAndGet);
        assertFalse(r.feasible()); assertEquals(Feasibility.INFEASIBLE, r.feasibility()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(List.of(req(miss, 1)), r.missing());
    }

    @Test void partialTraceTimeoutKeepsKnownUnresolvableResult() {
        MaterialRef tgt = m("partial_target"), miss = m("partial_missing");
        var r = PureRecipePlanner.resolve(graph(rec("partial_producer", tgt, 1, req(miss, 1))), Map.of(), List.of(req(tgt, 1)), 20, 100, 100, 1L,
                () -> StackWalker.getInstance().walk(fs -> fs.anyMatch(f -> f.getClassName().endsWith("$PartialPlanBuilder"))) ? 2L : 0L);
        assertFalse(r.feasible()); assertEquals(Status.UNRESOLVABLE, r.status()); assertEquals(List.of(req(miss, 1)), r.missing());
    }

    @Test void interruptedPlanningStopsCooperatively() {
        Thread.currentThread().interrupt();
        try { assertThrows(CancellationException.class, () -> PureRecipePlanner.resolve(emptyGraph(), Map.of(), List.of(req(LOG, 1)), 20)); }
        finally { Thread.interrupted(); }
    }

    @Test void scaledRecipeFailurePreservesAnyNbtSemantics() {
        MaterialRef t = m("any_nbt_target"), in = m("any_nbt_input");
        var r = PureRecipePlanner.resolve(graph(rec("any_nbt_producer", t, 1, new IngredientRef(List.of(in), 2, NbtMatchMode.ANY))), Map.of(), List.of(req(t, 3)), 20);
        assertFalse(r.feasible()); assertEquals(NbtMatchMode.ANY, r.missing().get(0).nbtMatchMode()); assertEquals(6, r.missing().get(0).count());
    }

    @Test void candidateCoverageIsRecomputedAfterEarlierRecipeConsumesItsSeed() {
        MaterialRef ra = m("score_raw_a"), rb = m("score_raw_b"), mid = m("score_intermediate"), f = m("score_first"), s = m("score_second");
        List<RecipeNode> ps = new ArrayList<>(); for (int i = 0; i < 3; i++) { ps.add(rec("a_seed_" + i, mid, 1, req(ra, 1))); ps.add(rec("b_seed_" + i, mid, 1, req(rb, 1))); }
        var g = new ImmutableRecipeGraph(Map.of(mid, ps, f, List.of(rec("make_first", f, 1, req(mid, 1))), s, List.of(rec("make_second", s, 1, req(mid, 1)))));
        var r = PureRecipePlanner.resolve(g, Map.of(ra, 1, rb, 1), List.of(req(f, 1), req(s, 1)), 20);
        assertTrue(r.feasible(), r.toString());
        assertEquals(List.of(id("a_seed_0"), id("b_seed_0"), id("make_first"), id("make_second")), r.steps().stream().map(PlannedStep::recipeId).toList());
        assertTrue(r.remaining().isEmpty());
    }

    @Test void overlappingNbtAlternativesDoNotCountTheSameStockTwiceForCatalysts() {
        MaterialRef red = new MaterialRef(id("same_tool"), "{color:1}"), blue = new MaterialRef(id("same_tool"), "{color:2}");
        var r = PureRecipePlanner.resolve(emptyGraph(), Map.of(red, 1), List.of(new IngredientRef(List.of(red, blue), 2, NbtMatchMode.ANY, DemandRole.CATALYST)), 20);
        assertFalse(r.feasible()); assertEquals(Map.of(red, 1L), r.remaining());
    }

    @Test void laterDemandSeesNbtVariantProducedAfterInitialStockMatching() {
        MaterialRef oldT = new MaterialRef(id("evolving_tool"), "{version:1}"), newT = new MaterialRef(id("evolving_tool"), "{version:2}"), raw = m("new_tool_seed"), f = m("tool_first_result");
        var anyT = new IngredientRef(List.of(oldT, newT), 1, NbtMatchMode.ANY);
        var r = PureRecipePlanner.resolve(graph(rec("use_old_tool", f, 1, anyT), rec("produce_new_tools", newT, 2, req(raw, 1))), Map.of(oldT, 1, raw, 1), List.of(req(f, 1), req(newT, 1), anyT), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(id("use_old_tool"), id("produce_new_tools")), r.steps().stream().map(PlannedStep::recipeId).toList());
        assertTrue(r.remaining().isEmpty());
    }

    @Test void recursivelyPlansFluidProducersWithLongMillibucketAmounts() {
        MaterialRef ore = m("fluid_ore"), mol = MaterialRef.fluid(id("molten_metal")), tgt = m("cast_plate");
        var r = PureRecipePlanner.resolve(graph(rec("melt_ore", mol, 750, req(ore, 1)), rec("cast_plate", tgt, 1, req(mol, 1500))), Map.of(ore, 2), List.of(req(tgt, 1)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("melt_ore", 2), step("cast_plate", 1)), r.steps()); assertTrue(r.remaining().isEmpty());
    }

    @Test void nonRecursiveFluidInputCannotUseAProducer() {
        MaterialRef ore = m("nonrecursive_fluid_ore"), mol = MaterialRef.fluid(id("nonrecursive_molten")), tgt = m("nonrecursive_target");
        var r = PureRecipePlanner.resolve(graph(rec("nonrecursive_melt", mol, 1000, req(ore, 1)),
                rec("nonrecursive_consumer", tgt, 1, new IngredientRef(List.of(mol), 1000, NbtMatchMode.EXACT, DemandRole.CONSUMED, false))), Map.of(ore, 1), List.of(req(tgt, 1)), 20);
        assertFalse(r.feasible()); assertEquals(FailureReason.MISSING_INPUTS, r.failureReason());
    }

    @Test void runtimeIdentityProducerCanSatisfyAnExplicitDynamicOutputTarget() {
        MaterialRef raw = m("dynamic_raw"), ro = new MaterialRef(id("dynamic_result"), "", true), et = new MaterialRef(id("dynamic_result"), "{query:\"ruby\"}");
        var p = new RecipeNode(id("dynamic_producer"), ro, 1, List.of(req(raw, 1)), "generic", ResourceLocation.fromNamespaceAndPath("minecraft", "crafting"), List.of(), false, true);
        var r = PureRecipePlanner.resolve(graph(p), Map.of(raw, 1), List.of(new IngredientRef(List.of(et), 1, NbtMatchMode.EXACT)), 20);
        assertTrue(r.feasible(), r.toString()); assertEquals(List.of(step("dynamic_producer", 1)), r.steps());
    }

    @Nested
    class CatalystAndSupplyProofRegressionTests {
        @Test void supplyProofBudgetExhaustionStaysUnknownAndCancellationPropagates() {
            var missing = cat(m("budget_missing"), 1);
            Map<MaterialRef, Long> stock = new LinkedHashMap<>();
            for (int i = 0; i < 128; i++) stock.put(m("budget_unrelated_" + i), 1L);
            for (var inventory : List.of(stock, StockViews.copyPositive(stock))) {
                var g = graph();
                assertNull(PureSupplyProof.findMissingRoot(g, inventory, List.of(missing), 16, () -> {}));
                assertEquals(missing, PureSupplyProof.findMissingRoot(
                        g, inventory, List.of(missing), 1000, () -> {}));
                assertThrows(CancellationException.class, () -> PureSupplyProof.findMissingRoot(
                        g, inventory, List.of(missing), 1000, () -> { throw new CancellationException(); }));
            }
            List<IngredientRef> inputs = new ArrayList<>(Collections.nCopies(128, req(m("budget_input"), 1)));
            inputs.add(new IngredientRef(List.of(m("budget_vessel")), 1, NbtMatchMode.EXACT,
                    DemandRole.CONSUMED, true, null, List.of(), new FrozenInputTransition.Replace(null)));
            var transitions = graph(new RecipeNode(id("budget_transition"), m("budget_output"), 1, inputs));
            assertNull(PureSupplyProof.findMissingRoot(
                    transitions, Map.of(), List.of(missing), 16, () -> {}));
            assertEquals(missing, PureSupplyProof.findMissingRoot(
                    transitions, Map.of(), List.of(missing), 1000, () -> {}));
        }

        @Test void unproducibleStrictNbtCatalystRootStillFailsFastWhenEarlierRootsExceedProducerIndexBudget() {
            MaterialRef base = m("imbuement_base"), catA = m("imbuement_cat_a"), raw = m("imbuement_raw");
            MaterialRef plainBlood = m("unholy_blood");
            MaterialRef pureBlood = new MaterialRef(id("unholy_blood"), "{Pure:1b}");
            List<MaterialRef> wideTag = new ArrayList<>(300);
            for (int i = 0; i < 300; i++) wideTag.add(m("wide_tag_" + i));
            // 构造大量带宽标签输入的噪声配方，使全图 RecipeProducerIndex 边数超过局部诊断预算 32768。
            Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
            byOut.put(catA, List.of(rec("make_cat_a", catA, 1, req(raw, 1))));
            for (int i = 0; i < 120; i++) {
                MaterialRef noise = m("noise_out_" + i);
                byOut.put(noise, List.of(rec("noise_rec_" + i, noise, 1, new IngredientRef(wideTag, 1, NbtMatchMode.ANY))));
            }
            var g = new ImmutableRecipeGraph(byOut);
            var missingRoot = cat(pureBlood, 1);
            var r = PureRecipePlanner.resolve(g,
                    Map.of(base, 1, raw, 1, plainBlood, 5),
                    List.of(req(base, 1), cat(catA, 1), missingRoot),
                    32, 65536, 256);
            assertFalse(r.feasible());
            assertEquals(Status.UNRESOLVABLE, r.status());
            assertEquals(FailureReason.MISSING_INPUTS, r.failureReason());
            assertEquals(0, r.expandedStates());
            assertEquals(List.of(missingRoot), r.missing());
        }

        @Test void untaggedReplaceTransitionDoesNotHideMissingStrictNbtRoot() {
            MaterialRef base = m("replace_base"), cloth = m("replace_cloth"), fiber = m("replace_fiber");
            MaterialRef plainBlood = m("replace_blood");
            MaterialRef pureBlood = new MaterialRef(id("replace_blood"), "{Pure:1b}");
            var containerInput = new IngredientRef(List.of(plainBlood), 1, NbtMatchMode.ANY, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(plainBlood, 1)));
            var g = graph(rec("make_cloth", cloth, 1, req(fiber, 1), containerInput));
            var missingRoot = cat(pureBlood, 1);
            var r = PureRecipePlanner.resolve(g,
                    Map.of(base, 1, fiber, 1, plainBlood, 1),
                    List.of(req(base, 1), req(cloth, 1), missingRoot),
                    20, 256, 256);
            assertFalse(r.feasible());
            assertEquals(Status.UNRESOLVABLE, r.status());
            assertEquals(FailureReason.MISSING_INPUTS, r.failureReason());
            assertEquals(0, r.expandedStates());
            assertEquals(List.of(missingRoot), r.missing());
        }

        @Test void matchingReplaceTransitionOutputIsNotFalseMissing() {
            MaterialRef vessel = m("pure_vessel"), relic = m("pure_relic");
            MaterialRef pureBlood = new MaterialRef(id("trans_blood"), "{Pure:1b}");
            var producePure = new IngredientRef(List.of(vessel), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(pureBlood, 1)));
            var g = graph(rec("extract_pure", relic, 1, producePure));
            var r = PureRecipePlanner.resolve(g,
                    Map.of(vessel, 1),
                    List.of(req(relic, 1), cat(pureBlood, 1)),
                    20, 256, 256);
            assertTrue(r.feasible(), r.toString());
            assertEquals(List.of(step("extract_pure", 1)), r.steps());
        }

        @Test void wearTransitionOutputIsNotFalseMissing() {
            MaterialRef plank = m("wear_plank"), log = m("wear_log");
            MaterialRef freshAxe = m("wear_axe");
            MaterialRef wornAxe = new MaterialRef(id("wear_axe"), "{Damage:1}");
            var wear = new FrozenInputTransition.Wear(1, Map.of(freshAxe.itemId(), 10), false);
            var wearInput = new IngredientRef(List.of(freshAxe), 1, NbtMatchMode.ANY, DemandRole.CONSUMED,
                    true, null, List.of(), wear);
            var g = graph(rec("strip_log", plank, 1, req(log, 1), wearInput));
            var r = PureRecipePlanner.resolve(g,
                    Map.of(log, 1, freshAxe, 1),
                    List.of(req(plank, 1), cat(wornAxe, 1)),
                    20, 256, 256);
            assertTrue(r.feasible(), r.toString());
            assertEquals(List.of(step("strip_log", 1)), r.steps());
        }

        @Test void rootCatalystLoansKeepFailureMemoizationActiveAcrossDiamondBranches() {
            MaterialRef rootCat = m("diamond_root_cat"), pool = m("diamond_pool"), sink = m("diamond_sink");
            Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
            // 连续 7 个可双路合成的催化剂根，每条路线都消耗 1 份共享库存 pool 并产生相同的 steps/flow 增量；
            // 最后一个根同样需要 pool 但库存只够前 7 个根，无失败记忆化时需穷举 2^7 组合而触发 SEARCH_LIMIT。
            List<IngredientRef> roots = new ArrayList<>();
            roots.add(cat(rootCat, 1));
            for (int i = 0; i < 7; i++) {
                MaterialRef branch = m("diamond_branch_" + i);
                byOut.put(branch, List.of(
                        rec("branch_a_" + i, branch, 1, req(pool, 1)),
                        rec("branch_b_" + i, branch, 1, req(pool, 1))));
                roots.add(cat(branch, 1));
            }
            byOut.put(sink, List.of(
                    rec("sink_a", sink, 1, req(pool, 1)),
                    rec("sink_b", sink, 1, req(pool, 1))));
            roots.add(cat(sink, 1));
            var g = new ImmutableRecipeGraph(byOut);
            var r = PureRecipePlanner.resolve(g,
                    Map.of(rootCat, 1, pool, 7),
                    roots,
                    32, 200, 1024);
            assertFalse(r.feasible());
            assertEquals(Status.UNRESOLVABLE, r.status());
            assertTrue(r.memoHits() > 0, "根催化剂借用不应关闭失败记忆化，实际 result=" + r);
        }

        @Test void pendingSubRecipeCatalystLoanDoesNotPoisonMemoization() {
            // 消耗 c1、借用 c2 与消耗 c2、借用 c1 的库存相同，但完成后归还的材料不同。
            // helper 是第二个催化剂端口，确保它的分支发生在第一个子配方催化剂尚未归还期间。
            MaterialRef c1 = m("sub_cat_1"), c2 = m("sub_cat_2"), mid = m("sub_mid"), helper = m("sub_helper");
            var anyCat = new IngredientRef(List.of(c1, c2), 1, NbtMatchMode.EXACT, DemandRole.CATALYST);
            var consumed = new IngredientRef(List.of(c1, c2), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Replace(null));
            var makeMid = rec("make_sub_mid", mid, 1, consumed, anyCat, cat(helper, 1));
            var makeHelper1 = rec("make_helper_1", helper, 1);
            var makeHelper2 = rec("make_helper_2", helper, 1);
            var g = graph(makeMid, makeHelper1, makeHelper2);
            for (MaterialRef returned : List.of(c1, c2)) {
                var r = PureRecipePlanner.resolve(g, Map.of(c1, 1, c2, 1),
                        List.of(cat(mid, 1), cat(returned, 1)), 20, 512, 512);
                assertTrue(r.feasible(), r.toString());
                assertTrue(r.steps().contains(step("make_sub_mid", 1)));
                assertEquals(1L, r.remaining().get(returned));
            }
        }

        @Test void pendingWearReturnsParticipateInFailureMemoization() {
            MaterialRef rootCat = m("wear_root_cat"), product = m("wear_product"), helper = m("wear_helper");
            MaterialRef fresh = new MaterialRef(id("memo_tool"), "{Damage:0}");
            MaterialRef once = new MaterialRef(id("memo_tool"), "{Damage:1}");
            MaterialRef twice = new MaterialRef(id("memo_tool"), "{Damage:2}");
            var wear1 = new IngredientRef(List.of(fresh), 1, NbtMatchMode.ANY, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Wear(1, Map.of(fresh.itemId(), 10), false));
            var wear2 = new IngredientRef(List.of(fresh), 1, NbtMatchMode.ANY, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Wear(2, Map.of(fresh.itemId(), 10), false));
            var g = graph(rec("wear_product_recipe", product, 1, wear1, wear2, req(helper, 1)),
                    rec("wear_helper_a", helper, 1), rec("wear_helper_b", helper, 1));
            Map<MaterialRef, Long> inventory = new LinkedHashMap<>();
            inventory.put(rootCat, 1L);
            inventory.put(fresh, 1L);
            inventory.put(once, 1L);
            var roots = List.of(cat(rootCat, 1), cat(product, 1), cat(twice, 2));
            for (int memoLimit : List.of(0, 1024)) {
                var r = PureRecipePlanner.resolve(g, inventory, roots, 20, 4096, memoLimit);
                assertTrue(r.feasible(), r.toString());
                assertEquals(2L, r.remaining().get(twice));
                assertEquals(1L, r.remaining().get(rootCat));
            }
        }

        @Test void forcedRecipeOverlayIncludesNewTransitionProducer() {
            MaterialRef product = m("forced_product"), vessel = m("forced_vessel");
            MaterialRef pure = new MaterialRef(id("forced_blood"), "{Pure:1b}");
            var input = new IngredientRef(List.of(vessel), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(pure, 1)));
            var fallback = rec("forced_fallback", product, 1);
            var selected = rec("forced_selected", product, 1, input);
            var base = new ImmutableRecipeGraph(Map.of(product, List.of(fallback)),
                    Map.of(fallback.recipeId(), fallback, selected.recipeId(), selected));
            var overlay = ForcedRecipeGraphProjector.apply(base, Map.of(product.itemId(), selected.recipeId()));
            assertNotNull(overlay);
            var rebuilt = new ImmutableRecipeGraph(overlay.recipesByOutput(), overlay.recipesById(), overlay.coProductsByItem());
            assertEquals(overlay, rebuilt);
            assertEquals(rebuilt.transitionRecipes(), overlay.transitionRecipes());
            assertTrue(base.transitionRecipes().isEmpty());
            var roots = List.of(req(product, 1), cat(pure, 1));
            for (ImmutableRecipeGraph candidate : List.of(overlay, rebuilt)) {
                var r = PureRecipePlanner.resolve(candidate, Map.of(vessel, 1), roots, 20, 4096, 1024);
                assertTrue(r.feasible(), r.toString());
                assertEquals(List.of(step("forced_selected", 1)), r.steps());
                assertEquals(1L, r.remaining().get(pure));
            }
        }

        @Test void replaceTransitionIndexUsesEachNbtModeAndResourceKind() {
            MaterialRef vessel = m("index_vessel"), product = m("index_product");
            MaterialRef plain = m("index_blood");
            MaterialRef pure = new MaterialRef(plain.resourceId(), "{Pure:1b}");
            MaterialRef tagged = new MaterialRef(plain.resourceId(), "{Pure:1b,Extra:1b}");
            var input = new IngredientRef(List.of(vessel), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED,
                    true, null, List.of(), new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(tagged, 1)));
            var index = RecipeProducerIndex.build(graph(rec("indexed_replace", product, 1, input)));
            var checks = new AtomicLong();
            BiPredicate<MaterialRef, NbtMatchMode> canSupply = (wanted, mode) ->
                    PureSupplyProof.mayProduceTransitionOutput(index, wanted, mode, checks::incrementAndGet);
            assertTrue(canSupply.test(tagged, NbtMatchMode.EXACT));
            assertTrue(canSupply.test(tagged, NbtMatchMode.STACK_IDENTITY));
            assertTrue(canSupply.test(pure, NbtMatchMode.PARTIAL));
            assertTrue(canSupply.test(plain, NbtMatchMode.ANY));
            assertFalse(canSupply.test(pure, NbtMatchMode.EXACT));
            assertFalse(canSupply.test(pure, NbtMatchMode.STACK_IDENTITY));
            assertFalse(canSupply.test(MaterialRef.fluid(plain.resourceId()), NbtMatchMode.ANY));
            assertTrue(canSupply.test(new MaterialRef(plain.resourceId(), "", true), NbtMatchMode.EXACT));
            assertTrue(canSupply.test(new MaterialRef(plain.resourceId(), "{Pure:1b}", false, true), NbtMatchMode.EXACT));
            assertEquals(9L, checks.get(), "每次检查固定余物都应消耗预算");
        }
    }

    @Nested
    class PendingPatterns {
        final MaterialRef iron = mc("iron_ingot");

        private IngredientRef delegated(long count) {
            return req(iron, count).withRawTagIdentity(RawTagIdentity.ABSENT).withPatternBoundary(
                    new PatternBoundary(PatternTarget.of(Items.IRON_INGOT.getDefaultInstance()), false));
        }

        private IngredientRef plainReq(MaterialRef material, long count) {
            return new IngredientRef(List.of(material), count, NbtMatchMode.ANY).withRawTagIdentity(RawTagIdentity.ABSENT);
        }

        private Result solvePattern(ImmutableRecipeGraph graph, Map<MaterialRef, Long> stock,
                                    List<IngredientRef> demands, StockSnapshot quote, PlanningPreferences preferences) {
            return PureRecipePlanner.resolveWithSourceStock(graph, stock, demands, 80, 5000, 100,
                    Long.MAX_VALUE, Set.of(), Map.of(), preferences, true, quote);
        }

        private List<MaterialUse> uses(Result result) {
            return result.materialFlow().events().stream().filter(MaterialUse.class::isInstance)
                    .map(MaterialUse.class::cast).toList();
        }

        private ImmutableRecipeGraph local(RecipeNode... recipes) {
            Map<ResourceLocation, RecipeNode> byId = new LinkedHashMap<>();
            Map<MaterialRef, List<RecipeNode>> byOut = new LinkedHashMap<>();
            for (RecipeNode recipe : recipes) {
                byId.put(recipe.recipeId(), recipe);
                byOut.computeIfAbsent(recipe.output(), ignored -> new ArrayList<>()).add(recipe);
            }
            return new ImmutableRecipeGraph(byOut, byId, true);
        }

        @Test void repeatedDemandPreservesAbsentAndEmptyTagsSeparately() {
            var absent = req(iron, 1).withRawTagIdentity(RawTagIdentity.ABSENT);
            var empty = req(iron, 1).withRawTagIdentity(RawTagIdentity.EMPTY);
            var merged = PureDemandNormalizer.mergeEquivalent(List.of(absent, empty, absent, empty));
            assertEquals(2, merged.size());
            assertEquals(List.of(RawTagIdentity.ABSENT, RawTagIdentity.EMPTY),
                    merged.stream().map(IngredientRef::rawTagIdentity).toList());
            assertEquals(List.of(2L, 2L), merged.stream().map(IngredientRef::count).toList());
        }

        @Test void verifiedStackIdentityKeepsItsNativeTarget() {
            var input = new IngredientRef(List.of(iron), 5, NbtMatchMode.STACK_IDENTITY)
                    .withRawTagIdentity(RawTagIdentity.ABSENT).withPatternBoundary(delegated(5).patternBoundary());
            var result = solvePattern(emptyGraph(), Map.of(iron, 2L), List.of(input),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(3L, result.pendingPatterns().get(0).amount());
            assertEquals(input.patternBoundary(), result.pendingPatterns().get(0).boundary());
        }

        @Test void nativePortCanGiveUpAllStockForAnAlternativeSibling() {
            var sibling = new IngredientRef(List.of(iron, mc("diamond")), 3);
            var result = solvePattern(emptyGraph(), Map.of(iron, 3L), List.of(delegated(3), sibling),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(3L, result.pendingPatterns().get(0).amount());
            assertEquals(1, uses(result).get(0).port());
        }

        @Test void partialPhysicalAndQuoteLeaveOnlyNetPatternDemand() {
            var source = id("pattern_quote");
            var quote = DeepPlanningFixture.paidOffer(source, Items.IRON_INGOT, 20L);
            var oldRoute = rec("old_smelt", iron, 1, req(mc("iron_ore"), 1));
            var stock = Map.of(iron, 30L);
            var result = solvePattern(local(oldRoute), stock, List.of(delegated(100)), quote,
                    PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertFalse(result.feasible());
            assertTrue(result.steps().isEmpty());
            assertEquals(50L, result.pendingPatterns().get(0).amount());
            assertEquals(Map.of(iron, 30L), uses(result).get(0).materials());
            assertEquals(20L, uses(result).get(0).sourceShares().stream().mapToLong(Share::count).sum());
            assertEquals(50L, uses(result).get(0).demand().count());
            // 未执行，不能把委托结果或后续预测生产量写入真实库存。
            assertEquals(stock, result.remaining());
        }

        @Test void anyConsumptionRetainsSelectedNativeIdentityWhileUsingActualNbtVariants() {
            var taggedA = new MaterialRef(iron.itemId(), "{side:1}");
            var taggedB = new MaterialRef(iron.itemId(), "{side:2}");
            var boundary = delegated(100).patternBoundary();
            var broad = new IngredientRef(List.of(iron), 100, NbtMatchMode.ANY).withPatternBoundary(boundary);
            var quote = DeepPlanningFixture.paidOffer(id("pattern_any_quote"), Items.IRON_INGOT, 20L);
            var result = solvePattern(emptyGraph(), Map.of(taggedA, 13L, taggedB, 17L),
                    List.of(broad), quote, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(50L, result.pendingPatterns().get(0).amount());
            assertEquals(boundary, result.pendingPatterns().get(0).boundary());
            assertEquals(Map.of(taggedA, 13L, taggedB, 17L), uses(result).get(0).materials());
        }

        @Test void twoConsumersShareTheSameStockWithoutLosingPortIdentity() {
            var result = solvePattern(emptyGraph(), Map.of(iron, 30L),
                    List.of(delegated(60), delegated(60)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(List.of(0, 1), result.pendingPatterns().stream().map(PatternDemand::port).toList());
            assertEquals(90L, result.pendingPatterns().stream().mapToLong(PatternDemand::amount).sum());
            assertEquals(30L, uses(result).stream().mapToLong(use -> use.materials().getOrDefault(iron, 0L)).sum());
        }

        @Test void failedRecipeRollsBackPhysicalQuoteAndDelegationBeforeTryingNextRecipe() {
            var output = m("pattern_parent");
            var impossible = m("pattern_unavailable");
            var broken = rec("pattern_broken", impossible, 1, req(m("pattern_nonexistent"), 1));
            var fails = rec("pattern_first_fails", output, 1, delegated(100), req(impossible, 1));
            var works = rec("pattern_second_succeeds", output, 1, delegated(100));
            var graph = local(fails, works, broken);
            var preferences = new PlanningPreferences(Map.of(PlanningPreferences.preferenceKey(output).toString(),
                    new RecipeChoice.Normal(fails.recipeId())), Map.of(), Set.of());
            var quote = DeepPlanningFixture.paidOffer(id("pattern_rollback_quote"), Items.IRON_INGOT, 20L);
            var result = solvePattern(graph, Map.of(iron, 30L), List.of(req(output, 1)), quote, preferences);
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertTrue(result.backtracks() > 0);
            assertEquals(List.of(works.recipeId()), result.steps().stream().map(PlannedStep::recipeId).toList());
            assertEquals(1, result.pendingPatterns().size());
            assertEquals(50L, result.pendingPatterns().get(0).amount());
            assertEquals(30L, uses(result).stream().mapToLong(use -> use.materials().getOrDefault(iron, 0L)).sum());
            assertEquals(20L, uses(result).stream().flatMap(use -> use.sourceShares().stream()).mapToLong(Share::count).sum());
        }

        @Test void anOrdinaryPortCannotConsumeAnUnreceivedPatternOutput() {
            var result = solvePattern(emptyGraph(), Map.of(iron, 30L),
                    List.of(delegated(60), req(iron, 30)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(60L, result.pendingPatterns().get(0).amount());
            assertEquals(1, uses(result).size());
            assertEquals(1, uses(result).get(0).port());
            assertEquals(Map.of(iron, 30L), uses(result).get(0).materials());
        }

        @Test void unknownTargetDoesNotFallBackToOrdinaryRecipeAndFreshRootKeepsExistingStock() {
            var unknown = req(iron, 60).withPatternBoundary(new PatternBoundary(null, true));
            var ordinary = rec("otherwise_possible", iron, 1, req(mc("iron_ore"), 1));
            var stock = Map.of(iron, 30L, mc("iron_ore"), 100L);
            var result = solvePattern(local(ordinary), stock, List.of(unknown),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertEquals(30L, result.pendingPatterns().get(0).amount());
            assertTrue(result.pendingPatterns().get(0).boundary().unknown());
            assertTrue(result.steps().isEmpty());
            var fresh = PureRecipePlanner.pendingFreshOutput(delegated(60), stock);
            assertEquals(Status.PATTERN_PENDING, fresh.status());
            assertEquals(60L, fresh.pendingPatterns().get(0).amount());
            assertTrue(fresh.materialFlow().outputTarget());
            assertTrue(uses(fresh).isEmpty());
            assertEquals(stock, fresh.remaining());
        }

        private PatternStamp stamp() {
            return new PatternStamp(new StorageReference(new StorageBackendId("refinedstorage"), "test-pattern-network"),
                    new UUID(0L, 1L), PatternStamp.Mode.AUTHORIZED, 1L, 0L);
        }

        @Test void aHundredConsumersBecomeOneExactRequestWithoutDroppingTheirAllocations() {
            var demands = new ArrayList<IngredientRef>();
            for (int i = 0; i < 100; i++) demands.add(delegated(60));
            var result = solvePattern(emptyGraph(), Map.of(iron, 30L), demands, StockSnapshot.EMPTY,
                    PlanningPreferences.empty());
            var stamp = stamp();
            var grouping = PatternDemandGroups.collect(stamp, result);
            assertEquals(stamp, grouping.stamp());
            assertFalse(grouping.overflowed());
            assertTrue(grouping.unverified().isEmpty());
            assertEquals(1, grouping.groups().size());
            var group = grouping.groups().get(0);
            assertEquals(5970L, group.amount());
            assertEquals(100, group.allocations().size());
            for (int i = 0; i < 100; i++) assertEquals(i, group.allocations().get(i).port());
            var preview = PatternPendingPreview.result(id("grouped_preview"), Items.IRON_INGOT.getDefaultInstance(),
                    1, null, null, null, null, stamp.reference(), stamp, result);
            assertEquals(PlanOutcome.UNSUPPORTED_SEMANTICS, preview.outcome());
            assertEquals(1, preview.diagnostics().size());
            assertTrue(preview.diagnostics().get(0).arguments().contains("5970"));
        }

        @Test void groupingSeparatesRawTagIdentityAndNeverPromotesUnknownOrUnapprovedTargets() {
            var plain = delegated(4);
            var empty = req(iron, 7).withPatternBoundary(
                    new PatternBoundary(PatternTarget.fromKnownTag(Items.IRON_INGOT, new CompoundTag()), false));
            var unknown = req(iron, 9).withPatternBoundary(new PatternBoundary(null, true));
            var result = solvePattern(emptyGraph(), Map.of(), List.of(plain, empty, unknown),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var grouping = PatternDemandGroups.collect(stamp(), result);
            assertEquals(List.of(4L, 7L), grouping.groups().stream().map(PatternDemandGroups.Group::amount).toList());
            assertNotEquals(grouping.groups().get(0).target(), grouping.groups().get(1).target());
            assertEquals(1, grouping.unverified().size());
            assertEquals(9L, grouping.unverified().get(0).amount());
            var invalid = PatternDemandGroups.collect(PatternStamp.DISABLED, result);
            assertTrue(invalid.groups().isEmpty());
            assertEquals(3, invalid.unverified().size());
        }

        @Test void groupedQuantityOverflowFailsTheWholeSummaryAndPreview() {
            var result = solvePattern(emptyGraph(), Map.of(), List.of(delegated(Long.MAX_VALUE), delegated(1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var stamp = stamp();
            var grouping = PatternDemandGroups.collect(stamp, result);
            assertTrue(grouping.overflowed());
            assertTrue(grouping.groups().isEmpty());
            assertEquals(2, grouping.unverified().size());
            var preview = PatternPendingPreview.result(id("overflow_preview"), Items.IRON_INGOT.getDefaultInstance(),
                    1, null, null, null, null, stamp.reference(), stamp, result);
            assertEquals(PlanOutcome.UNSUPPORTED_SEMANTICS, preview.outcome());
            assertEquals(1, preview.diagnostics().size());
            assertTrue(preview.diagnostics().get(0).arguments().contains("overflow"));
        }

        private IngredientRef delegatedItem(Item item, long amount) {
            var stack = item.getDefaultInstance();
            var ref = ImmutableRecipeGraphProjector.material(stack, true);
            return req(ref, amount).withRawTagIdentity(RawTagIdentity.ABSENT)
                    .withPatternBoundary(new PatternBoundary(PatternTarget.of(stack), false));
        }

        private PatternInitialUse initialUse(Result result, Map<StackKey, Long> initial) {
            var stamp = stamp();
            var snapshot = new PlanningSnapshot(stamp.player(), 1L, 1L, id("pattern_stock"),
                    initial, Map.of(), emptyGraph(), "same_network", "same_binding", false).withPatternStamp(stamp);
            return PatternBatchStock.capture(snapshot, result);
        }

        private NativePatternPreview nativeExternal(Map<FrozenKey, Long> external) {
            return new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0, external, true, 1L);
        }

        private PatternBatchStock.Check checkStock(PatternInitialUse initial,
                                                   List<NativePatternPreview> previews,
                                                   Map<FrozenKey, Long> stock, Map<StackKey, Long> carried) {
            return PatternBatchStock.verify(initial, previews, keys -> {
                Map<FrozenKey, Long> counts = new HashMap<>();
                for (FrozenKey key : keys) counts.put(key, stock.getOrDefault(key, 0L));
                return counts;
            }, keys -> carried, required -> {
                Map<FrozenKey, Long> extracted = new HashMap<>();
                required.forEach((key, amount) -> extracted.put(key, Math.min(amount, stock.getOrDefault(key, 0L))));
                return extracted;
            });
        }

        @Test void sharedNativeAndOrdinaryDemandUsesOneCurrentNetworkBudget() {
            var ordinary = plainReq(iron, 50);
            var result = solvePattern(emptyGraph(), Map.of(iron, 100L),
                    List.of(ordinary, delegatedItem(Items.GOLD_INGOT, 1), delegatedItem(Items.DIAMOND, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var initial = initialUse(result, Map.of(StackKey.plain(Items.IRON_INGOT), 100L));
            assertEquals(PatternInitialUse.Detail.NONE, initial.detail());
            assertEquals(50L, initial.lines().get(raw).amount());
            var check = checkStock(initial, List.of(nativeExternal(Map.of(raw, 40L)), nativeExternal(Map.of(raw, 30L))),
                    Map.of(raw, 100L), Map.of());
            assertEquals(PatternBatchStock.Status.CONFLICT, check.status());
            assertEquals(Map.of(raw, 120L), check.required());
            assertEquals(Map.of(raw, 50L), check.sameNetworkRsi());
            assertEquals(Map.of(raw, 20L), check.deficits());
        }

        @Test void twoNativeOrdersCannotBothSpendTheSameFiveIngots() {
            var result = solvePattern(emptyGraph(), Map.of(),
                    List.of(delegatedItem(Items.GOLD_INGOT, 1), delegatedItem(Items.DIAMOND, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var initial = initialUse(result, Map.of());
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var check = checkStock(initial, List.of(nativeExternal(Map.of(raw, 3L)), nativeExternal(Map.of(raw, 3L))),
                    Map.of(raw, 5L), Map.of());
            assertEquals(PatternBatchStock.Status.CONFLICT, check.status());
            assertEquals(Map.of(raw, 1L), check.deficits());
            assertTrue(check.sameNetworkRsi().isEmpty());
        }

        @Test void carriedStockAndQuoteCannotPayNativeExternalDemand() {
            var result = solvePattern(emptyGraph(), Map.of(iron, 50L),
                    List.of(plainReq(iron, 50), delegatedItem(Items.GOLD_INGOT, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var key = StackKey.plain(Items.IRON_INGOT);
            var initial = initialUse(result, Map.of(key, 50L));
            var check = checkStock(initial, List.of(nativeExternal(Map.of(raw, 20L))),
                    Map.of(raw, 30L), Map.of(key, 80L));
            assertEquals(PatternBatchStock.Status.CONFLICT, check.status());
            assertEquals(Map.of(raw, 30L), check.sameNetworkRsi());
            assertEquals(Map.of(raw, 20L), check.deficits());
            var unknown = checkStock(initial, List.of(nativeExternal(Map.of(raw, 20L))),
                    Map.of(raw, 30L), Map.of(key, 19L));
            assertEquals(PatternBatchStock.Status.UNKNOWN, unknown.status());
            assertTrue(unknown.deficits().isEmpty());

            var quote = DeepPlanningFixture.paidOffer(id("same_network_quote_separate"), Items.IRON_INGOT, 20L);
            var partlyQuoted = solvePattern(emptyGraph(), Map.of(iron, 30L), List.of(delegated(100)),
                    quote, PlanningPreferences.empty());
            var quotedInitial = initialUse(partlyQuoted, Map.of(key, 30L));
            assertEquals(30L, quotedInitial.lines().get(raw).amount());
            var quotedCheck = checkStock(quotedInitial, List.of(nativeExternal(Map.of(raw, 10L))),
                    Map.of(raw, 30L), Map.of());
            assertEquals(Map.of(raw, 40L), quotedCheck.required());
            assertEquals(Map.of(raw, 10L), quotedCheck.deficits());
        }

        @Test void provenCarriedAndExplicitQuoteDoNotBlockUnrelatedNativeStock() {
            var gold = mc("gold_ingot");
            var goldKey = StackKey.plain(Items.GOLD_INGOT);
            var rawIron = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var carriedResult = solvePattern(emptyGraph(), Map.of(gold, 50L),
                    List.of(plainReq(gold, 50), delegatedItem(Items.DIAMOND, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var carriedUse = initialUse(carriedResult, Map.of(goldKey, 50L));
            var check = checkStock(carriedUse, List.of(nativeExternal(Map.of(rawIron, 70L))),
                    Map.of(rawIron, 100L), Map.of(goldKey, 50L));
            assertEquals(PatternBatchStock.Status.VERIFIED, check.status());
            assertTrue(check.sameNetworkRsi().isEmpty());
            assertEquals(Map.of(rawIron, 70L), check.required());

            var quote = DeepPlanningFixture.paidOffer(id("ordinary_explicit_quote"), Items.IRON_INGOT, 50L);
            var quotedResult = solvePattern(emptyGraph(), Map.of(),
                    List.of(plainReq(iron, 50), delegatedItem(Items.DIAMOND, 1)), quote, PlanningPreferences.empty());
            var quotedUse = initialUse(quotedResult, Map.of());
            assertTrue(quotedUse.lines().isEmpty());
            var quotedCheck = checkStock(quotedUse, List.of(nativeExternal(Map.of(rawIron, 70L))),
                    Map.of(rawIron, 100L), Map.of());
            assertEquals(PatternBatchStock.Status.VERIFIED, quotedCheck.status());
            assertEquals(Map.of(rawIron, 70L), quotedCheck.required());
        }

        @Test void explicitlyDisablingNetworkMaterialSourceNeverAuthorizesNativeInput() {
            var prefs = new PlanningPreferences(Map.of(), Map.of(), Set.of(),
                    new MaterialSourceSelection(true, false, true));
            var stamp = stamp();
            var gold = mc("gold_ingot");
            var result = solvePattern(emptyGraph(), Map.of(gold, 50L),
                    List.of(plainReq(gold, 50), delegatedItem(Items.DIAMOND, 1)), StockSnapshot.EMPTY, prefs);
            var snapshot = new PlanningSnapshot(stamp.player(), 1L, 1L, id("no_native_source"),
                    Map.of(StackKey.plain(Items.GOLD_INGOT), 50L), Map.of(),
                    emptyGraph(), "same_network", "same_binding", Set.of(), false, prefs).withPatternStamp(stamp);
            var initial = PatternBatchStock.capture(snapshot, result);
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var check = PatternBatchStock.verify(initial, List.of(nativeExternal(Map.of(raw, 70L))),
                    keys -> fail("network disabled"), items -> fail("network disabled"),
                    keys -> fail("network disabled"));
            assertEquals(PatternBatchStock.Status.UNKNOWN, check.status());
            assertEquals(PatternInitialUse.Detail.NETWORK_SOURCE_DISABLED, check.detail());
        }

        @Test void terminalFuelAndPhysicalInputCompeteWithNativeExternalMaterialOnceEach() {
            record Fingerprint() implements CraftNode.MachineState {}
            var stamp = stamp();
            var coal = mc("coal");
            var key = StackKey.plain(Items.COAL);
            var roots = List.of(plainReq(coal, 5), delegatedItem(Items.DIAMOND, 1));
            var target = new CraftNode.MachineTarget(mc("overworld").itemId(), BlockPos.ZERO, new Fingerprint());
            var frozen = new FrozenTerminalPlan(roots, List.of(new FrozenTerminalPlan.Run(1, 2,
                    List.of(new FrozenTerminalPlan.Fuel(key, 2)), target)));
            var result = solvePattern(emptyGraph(), Map.of(coal, 5L), roots,
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var snapshot = new PlanningSnapshot(stamp.player(), 1L, 1L, id("pattern_fuel"),
                    Map.of(key, 7L), Map.of(), emptyGraph(), "same_network", "same_binding", false)
                    .withFrozenTerminal(frozen).withPatternStamp(stamp);
            var initial = PatternBatchStock.capture(snapshot, result);
            var raw = FrozenKey.item(Items.COAL.getDefaultInstance());
            assertEquals(7L, initial.lines().get(raw).amount());
            var check = checkStock(initial, List.of(nativeExternal(Map.of(raw, 2L))),
                    Map.of(raw, 8L), Map.of());
            assertEquals(Map.of(raw, 9L), check.required());
            assertEquals(Map.of(raw, 1L), check.deficits());
        }

        @Test void normalizingEmptyTagsCannotCertifyTwoIndependentMaterialSources() {
            var result = solvePattern(emptyGraph(), Map.of(iron, 10L),
                    List.of(plainReq(iron, 10), delegatedItem(Items.GOLD_INGOT, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            var plain = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var emptyStack = Items.IRON_INGOT.getDefaultInstance();
            emptyStack.setTag(new CompoundTag());
            var empty = FrozenKey.item(emptyStack);
            assertNotEquals(plain, empty);
            var initial = initialUse(result, Map.of(StackKey.plain(Items.IRON_INGOT), 10L));
            var check = checkStock(initial, List.of(nativeExternal(Map.of(empty, 5L))),
                    Map.of(plain, 10L, empty, 5L), Map.of());
            assertEquals(PatternBatchStock.Status.UNKNOWN, check.status());
            assertEquals(PatternInitialUse.Detail.AMBIGUOUS_RAW_TAG, check.detail());
            assertTrue(check.deficits().isEmpty());
        }

        @Test void strictRawEmptyAndStrictRawAbsentNeverSilentlyShareTheOtherIdentity() {
            var rawPlain = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var plainKey = StackKey.plain(Items.IRON_INGOT);
            var strictEmpty = new IngredientRef(List.of(iron), 1, NbtMatchMode.STACK_IDENTITY)
                    .withRawTagIdentity(RawTagIdentity.EMPTY);
            var result = solvePattern(emptyGraph(), Map.of(iron, 1L),
                    List.of(strictEmpty, delegatedItem(Items.DIAMOND, 1)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            var emptyUse = initialUse(result, Map.of(plainKey, 1L));
            assertEquals(PatternInitialUse.Detail.RAW_IDENTITY_UNVERIFIED, emptyUse.detail());
            var strictExact = new IngredientRef(List.of(iron), 1, NbtMatchMode.EXACT)
                    .withRawTagIdentity(RawTagIdentity.EMPTY);
            var exact = solvePattern(emptyGraph(), Map.of(iron, 1L),
                    List.of(strictExact, delegatedItem(Items.DIAMOND, 1)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(PatternInitialUse.Detail.RAW_IDENTITY_UNVERIFIED,
                    initialUse(exact, Map.of(plainKey, 1L)).detail());
            var strictExactUnknown = new IngredientRef(List.of(iron), 1, NbtMatchMode.EXACT);
            var exactUnknown = solvePattern(emptyGraph(), Map.of(iron, 1L),
                    List.of(strictExactUnknown, delegatedItem(Items.DIAMOND, 1)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(PatternInitialUse.Detail.RAW_IDENTITY_UNVERIFIED,
                    initialUse(exactUnknown, Map.of(plainKey, 1L)).detail());
            var emptyCheck = checkStock(emptyUse, List.of(nativeExternal(Map.of(rawPlain, 1L))),
                    Map.of(rawPlain, 10L), Map.of());
            assertEquals(PatternBatchStock.Status.UNKNOWN, emptyCheck.status());

            var strictAbsent = new IngredientRef(List.of(iron), 1, NbtMatchMode.STACK_IDENTITY)
                    .withRawTagIdentity(RawTagIdentity.ABSENT);
            var absentResult = solvePattern(emptyGraph(), Map.of(iron, 1L),
                    List.of(strictAbsent, delegatedItem(Items.DIAMOND, 1)), StockSnapshot.EMPTY, PlanningPreferences.empty());
            var absentUse = initialUse(absentResult, Map.of(plainKey, 1L));
            var stack = Items.IRON_INGOT.getDefaultInstance();
            stack.setTag(new CompoundTag());
            var rawEmpty = FrozenKey.item(stack);
            var absentCheck = checkStock(absentUse, List.of(nativeExternal(Map.of(rawEmpty, 1L))),
                    Map.of(rawEmpty, 10L), Map.of());
            assertEquals(PatternBatchStock.Status.UNKNOWN, absentCheck.status());
            assertEquals(PatternInitialUse.Detail.AMBIGUOUS_RAW_TAG, absentCheck.detail());
        }

        @Test void runtimeIdentityWithoutEarlierProductionIsNotAssumedFreeInitialStock() {
            var runtime = new MaterialRef(iron.itemId(), "", true);
            var ordinary = req(runtime, 1);
            var nativeDemand = delegatedItem(Items.DIAMOND, 1);
            var pending = new PatternDemand(-1, 1, nativeDemand, nativeDemand.patternBoundary(), 1);
            var materialFlow = new MaterialFlow(List.of(ordinary, nativeDemand),
                    List.of(new MaterialUse(-1, 0, ordinary, Map.of(runtime, 1L)), pending));
            var malformed = new Result(Feasibility.UNKNOWN, List.of(), List.of(), Map.of(),
                    List.of(), Status.PATTERN_PENDING, 0, 0, 0, FailureReason.NONE, materialFlow);
            var actual = Map.of(StackKey.plain(Items.IRON_INGOT), 1L);
            assertFalse(ImmutableRecipeGraphProjector.projectAvailability(actual).containsKey(runtime));
            assertEquals(PatternInitialUse.Detail.UNKNOWN_RSI_SOURCE, initialUse(malformed, actual).detail());
        }

        @Test void freshRootNeedsNoOrdinaryInventoryReadButMixedOrderDoes() {
            var stamp = stamp();
            var unavailableOrdinary = new PlanningSnapshot(stamp.player(), 1L, 1L, id("fresh_root_pattern"),
                    Map.of(), Map.of(), emptyGraph(), "same_network", "same_binding", false)
                    .withPatternStamp(stamp).withNetworkStockReadable(false);
            var fresh = PureRecipePlanner.pendingFreshOutput(delegated(1), Map.of());
            var initial = PatternBatchStock.capture(unavailableOrdinary, fresh);
            assertEquals(PatternInitialUse.Detail.NONE, initial.detail());
            assertTrue(initial.lines().isEmpty());
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var check = checkStock(initial, List.of(nativeExternal(Map.of(raw, 2L))), Map.of(raw, 2L), Map.of());
            assertEquals(PatternBatchStock.Status.VERIFIED, check.status());
            var multiple = solvePattern(emptyGraph(), Map.of(), List.of(delegated(1), delegatedItem(Items.DIAMOND, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(PatternInitialUse.Detail.UNKNOWN_RSI_SOURCE,
                    PatternBatchStock.capture(unavailableOrdinary, multiple).detail());
        }

        @Test void checkedLongOverflowAndUnverifiedNativeRowsNeverReachStockReaders() {
            var result = PureRecipePlanner.pendingFreshOutput(delegated(1), Map.of());
            var initial = initialUse(result, Map.of());
            var raw = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var check = PatternBatchStock.verify(initial,
                    List.of(nativeExternal(Map.of(raw, Long.MAX_VALUE)), nativeExternal(Map.of(raw, 1L))),
                    keys -> fail("overflow must not read stock"), items -> fail("overflow must not read inventory"),
                    keys -> fail("overflow must not simulate"));
            assertEquals(PatternBatchStock.Status.OVERFLOW, check.status());
            var unknown = PatternBatchStock.verify(initial,
                    List.of(new NativePatternPreview(NativePatternPreview.Status.OK, List.of(), 0,
                            Map.of(raw, 1L), false, 1L)),
                    keys -> fail("unverified external input"), items -> fail("unverified external input"),
                    keys -> fail("unverified external input"));
            assertEquals(PatternBatchStock.Status.UNKNOWN, unknown.status());
            assertTrue(unknown.deficits().isEmpty());
        }

        @Test void fifoInitialPhysicalUseDoesNotCountPlannedIntermediateTwice() {
            var ore = mc("iron_ore");
            var ordinary = rec("rsi_makes_two_iron", iron, 2, plainReq(ore, 1));
            var result = solvePattern(local(ordinary), Map.of(iron, 1L, ore, 1L),
                    List.of(plainReq(iron, 3), delegatedItem(Items.GOLD_INGOT, 1)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertEquals(Status.PATTERN_PENDING, result.status());
            assertFalse(result.steps().isEmpty());
            var rawIron = FrozenKey.item(Items.IRON_INGOT.getDefaultInstance());
            var rawOre = FrozenKey.item(Items.IRON_ORE.getDefaultInstance());
            var initial = initialUse(result, Map.of(StackKey.plain(Items.IRON_INGOT), 1L,
                    StackKey.plain(Items.IRON_ORE), 1L));
            assertEquals(1L, initial.lines().get(rawIron).amount());
            assertEquals(1L, initial.lines().get(rawOre).amount());
            var check = checkStock(initial, List.of(nativeExternal(Map.of(rawIron, 1L))),
                    Map.of(rawIron, 2L, rawOre, 1L), Map.of());
            assertEquals(PatternBatchStock.Status.VERIFIED, check.status());
            assertEquals(Map.of(rawIron, 2L, rawOre, 1L), check.required());
        }

        @Test void fullyStockedDelegablePortRequiresNoNativeTask() {
            var result = solvePattern(emptyGraph(), Map.of(iron, 60L), List.of(delegated(60)),
                    StockSnapshot.EMPTY, PlanningPreferences.empty());
            assertTrue(result.feasible());
            assertTrue(result.pendingPatterns().isEmpty());
            assertTrue(result.remaining().getOrDefault(iron, 0L) == 0L);
        }
    }

}
