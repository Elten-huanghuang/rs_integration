package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.MachineSlotBinding;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.plan.RecipeChoice;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.mods.vanilla.SmithingRecipeHandler;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import com.huanghuang.rsintegration.magic.model.MagicResourceCost;
import com.huanghuang.rsintegration.magic.model.MagicResourceKind;
import com.huanghuang.rsintegration.config.PurePlannerLimits;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.SmithingTransformRecipe;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PureRecipePlannerTest extends BootstrapTest {
    private static final MaterialRef LOG = material("log");
    private static final MaterialRef PLANK = material("plank");
    private static final MaterialRef STICK = material("stick");

    @Test
    void singleVariantSlotCombinesStockAndProductionAndBacktracksAcrossVariants() {
        var oak = minecraftMaterial("oak_planks");
        var birch = minecraftMaterial("birch_planks");
        var slot = new IngredientRef(List.of(oak, birch), 4, NbtMatchMode.ANY)
                .withSlotBinding(MachineSlotBinding.WHOLE_BATCH);
        var oakRecipe = recipe("cut_oak", oak, 2, ingredient(minecraftMaterial("oak_log"), 1));
        var birchRecipe = recipe("cut_birch", birch, 2, ingredient(minecraftMaterial("birch_log"), 1));
        var graph = new ImmutableRecipeGraph(Map.of(oak, List.of(oakRecipe), birch, List.of(birchRecipe)));
        var mixed = Map.of(oak, 2, birch, 2);
        var ordinary = PureRecipePlanner.resolve(graph, mixed,
                List.of(new IngredientRef(List.of(oak, birch), 4, NbtMatchMode.ANY)), 10);
        assertTrue(ordinary.feasible());
        assertTrue(ordinary.steps().isEmpty());
        var missing = PureRecipePlanner.resolve(graph, mixed, List.of(slot), 10);
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, missing.feasibility());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, missing.failureReason());
        assertEquals(Map.of(oak, 2L, birch, 2L), missing.remaining());
        for (var selected : List.of(oakRecipe, birchRecipe)) {
            var stock = new HashMap<>(mixed);
            stock.put(selected.inputs().get(0).alternatives().get(0), 1);
            var result = PureRecipePlanner.resolve(graph, stock, List.of(slot), 10);
            assertTrue(result.feasible(), result.toString());
            assertEquals(List.of(new PureRecipePlanner.PlannedStep(selected.recipeId(), 1)), result.steps());
            var rootUse = result.materialFlow().events().stream()
                    .filter(event -> event instanceof PureRecipePlanner.MaterialUse use && use.consumer() < 0)
                    .map(PureRecipePlanner.MaterialUse.class::cast).findFirst().orElseThrow();
            assertEquals(Map.of(selected.output(), 4L), rootUse.materials());
        }
        var limited = PureRecipePlanner.resolve(graph, mixed, List.of(slot), 10, 1);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, limited.status());
        assertTrue(limited.missing().isEmpty());
    }

    @Test
    void independentMachinePortsAndExactLocksSurviveGraphReplay() {
        var oak = minecraftMaterial("oak_planks");
        var birch = minecraftMaterial("birch_planks");
        var slot = new IngredientRef(List.of(oak, birch), 2, NbtMatchMode.ANY)
                .withSlotBinding(MachineSlotBinding.SHARED_BUFFER);
        var locked = new MaterialRef(oak.itemId(), "{variant:1}");
        var competing = new MaterialRef(oak.itemId(), "{variant:2}");
        var lockedStack = new ItemStack(Items.OAK_PLANKS);
        lockedStack.getOrCreateTag().putInt("variant", 1);
        var competingStack = new ItemStack(Items.OAK_PLANKS);
        competingStack.getOrCreateTag().putInt("variant", 2);
        var minecraftStock = Map.of(
                StackKey.of(new ItemStack(Items.BIRCH_PLANKS), true), 2L,
                StackKey.of(lockedStack, true), 2L,
                StackKey.of(competingStack, true), 1L);
        var empty = new ImmutableRecipeGraph(Map.of());
        var lock = new IngredientRef(List.of(locked), 2, NbtMatchMode.EXACT)
                .withSlotBinding(MachineSlotBinding.SHARED_BUFFER);
        var result = PureRecipePlanner.resolve(empty, Map.of(locked, 2, birch, 2, competing, 1),
                List.of(slot, lock), 10);
        assertTrue(result.feasible(), result.toString());
        var graph = PurePlanGraphAdapter.toInputGraph(result, minecraftStock, List.of());
        assertEquals(2, graph.rootDemands().size());
        assertEquals(Items.BIRCH_PLANKS, graph.rootDemands().get(0).displayHint().getItem());
        assertEquals(lockedStack.getTag(), graph.rootDemands().get(1).displayHint().getTag());
        assertEquals(MachineSlotBinding.SHARED_BUFFER, graph.rootDemands().get(1).slotBinding());
        assertFalse(PureRecipePlanner.resolve(empty, Map.of(competing, 2), List.of(lock), 10).feasible());
    }

    @Test
    void separateMachineOperationsAndBufferLoadsCanRebindButWholeBatchCannot() {
        var oak = minecraftMaterial("oak_planks");
        var birch = minecraftMaterial("birch_planks");
        var product = minecraftMaterial("stick");
        for (var scope : MachineSlotBinding.values()) {
            var input = new IngredientRef(List.of(oak, birch), 2, NbtMatchMode.ANY).withSlotBinding(scope);
            var machine = recipe("machine_" + scope.name().toLowerCase(Locale.ROOT), product, 1, input);
            var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(product, List.of(machine))),
                    Map.of(oak, 2, birch, 2), List.of(ingredient(product, 2)), 20);
            if (scope == MachineSlotBinding.WHOLE_BATCH) {
                assertFalse(result.feasible(), result.toString());
            } else {
                assertTrue(result.feasible(), result.toString());
                assertEquals(List.of(1L, 1L), result.steps().stream()
                        .map(PureRecipePlanner.PlannedStep::batches).toList());
                assertEquals(Map.of(), result.remaining());
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void failureTraceKeepsDepthThenLengthPriorityIncludingEqualLengthTies() throws Exception {
        Class<?> searchType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses())
                .filter(type -> type.getSimpleName().equals("Search")).findFirst().orElseThrow();
        var constructor = searchType.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Object search = constructor.newInstance(new ImmutableRecipeGraph(Map.of()), Map.of(), 100, 10000, 256,
                Long.MAX_VALUE, (LongSupplier) System::nanoTime, Set.of(), Map.of(),
                PlanningPreferences.empty(), PurePlannerLimits.load(), false, true, false);
        Class<?> completionType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses())
                .filter(type -> type.getSimpleName().equals("CompleteRecipeTask")).findFirst().orElseThrow();
        var completion = completionType.getDeclaredConstructors()[0];
        completion.setAccessible(true);
        Class<?> demandType = Arrays.stream(PureRecipePlanner.class.getDeclaredClasses())
                .filter(type -> type.getSimpleName().equals("DemandTask")).findFirst().orElseThrow();
        var demand = demandType.getDeclaredConstructor(IngredientRef.class, int.class, int.class);
        demand.setAccessible(true);
        var recorder = searchType.getDeclaredMethod("recordFailure", demandType, PersistentTaskQueue.class,
                PureRecipePlanner.FailureReason.class, MaterialRef.class, RecipeNode.class, RecipeNode.class);
        recorder.setAccessible(true);
        var indexer = searchType.getDeclaredMethod("indexPending", PersistentTaskQueue.class);
        indexer.setAccessible(true);
        Map<String, Object> fields = new LinkedHashMap<>();
        for (String name : List.of("resolving", "steps")) {
            var field = searchType.getDeclaredField(name); field.setAccessible(true); fields.put(name, field.get(search));
        }
        int bestDepth = -1, bestSize = -1, caseIndex = 0;
        IngredientRef expectedMissing = null;
        List<PureRecipePlanner.PlannedStep> expectedSteps = List.of();
        PureRecipePlanner.FailureReason expectedReason = null;
        // 更浅但更长、更深但更短、同深度长短和长度相同，都与先物化的参考算法比较。
        for (int[] sample : new int[][] {{2, 0, 2}, {1, 8, 5}, {2, 0, 1}, {2, 2, 1}, {2, 1, 2}, {3, 0, 1}}) {
            Set<MaterialRef> resolving = (Set<MaterialRef>) fields.get("resolving");
            resolving.clear();
            for (int i = 0; i < sample[0]; i++) resolving.add(material("diagnostic_ancestor_" + i));
            List<PureRecipePlanner.PlannedStep> steps = (List<PureRecipePlanner.PlannedStep>) fields.get("steps");
            steps.clear();
            for (int i = 0; i < sample[1]; i++) steps.add(new PureRecipePlanner.PlannedStep(id("done_" + caseIndex + "_" + i), 1));
            List<Object> tasks = new ArrayList<>();
            List<PureRecipePlanner.PlannedStep> partial = new ArrayList<>(steps);
            for (int i = 0; i < sample[2]; i++) {
                RecipeNode recipe = recipe("pending_" + caseIndex + "_" + i, PLANK, 1, ingredient(LOG, 1));
                tasks.add(completion.newInstance(PLANK, 1L, 0L, recipe.recipeId(), 1L, PLANK, i, recipe, null));
                partial.add(new PureRecipePlanner.PlannedStep(recipe.recipeId(), 1));
            }
            PersistentTaskQueue<Object> pending = PersistentTaskQueue.from(tasks);
            // 故意留下另一段队列的索引，验证计数会先与传入 pending 对齐。
            indexer.invoke(search, PersistentTaskQueue.empty());
            IngredientRef missing = ingredient(material("diagnostic_missing_" + caseIndex), 1);
            var reason = caseIndex++ % 2 == 0 ? PureRecipePlanner.FailureReason.CYCLE : PureRecipePlanner.FailureReason.MISSING_INPUTS;
            if (sample[0] > bestDepth || sample[0] == bestDepth && partial.size() > bestSize) {
                bestDepth = sample[0]; bestSize = partial.size(); expectedMissing = missing;
                expectedSteps = List.copyOf(partial); expectedReason = reason;
            }
            recorder.invoke(search, demand.newInstance(missing, -1, 0), pending, reason, null, null, null);
            for (var expectation : Map.of("deepestFailure", expectedMissing, "bestFailureSteps", expectedSteps,
                    "deepestFailureReason", expectedReason).entrySet()) {
                var field = searchType.getDeclaredField(expectation.getKey()); field.setAccessible(true);
                assertEquals(expectation.getValue(), field.get(search));
            }
        }
        var sawMissing = searchType.getDeclaredField("sawMissingInputFailure"); sawMissing.setAccessible(true);
        assertTrue(sawMissing.getBoolean(search));
    }

    @Test
    void untargetedCoProductCanWaitForAnExistingLaterDemandInEitherOrder() {
        RecipeNode producer = joint("untargeted", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(producer)));
        for (int memo : List.of(0, 256)) {
            for (long batches : List.of(1L, 7L, 100_000_000L)) {
                for (var roots : List.of(List.of(ingredient(STICK, batches), ingredient(PLANK, batches)),
                        List.of(ingredient(PLANK, batches), ingredient(STICK, batches)))) {
                    var result = PureRecipePlanner.resolve(graph, Map.of(LOG, batches), roots, 10, 1000, memo);
                    assertTrue(result.feasible(), result.toString());
                    assertEquals(List.of(new PureRecipePlanner.PlannedStep(producer.recipeId(), batches)), result.steps());
                    assertEquals(Map.of(), result.remaining());
                    assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 7L * batches)), result.magicCosts());
                }
            }
        }
        assertFalse(graph.recipesByOutput().containsKey(STICK));
        var onlyByproduct = PureRecipePlanner.resolve(graph, Map.of(LOG, 1), List.of(ingredient(STICK, 1)), 10);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, onlyByproduct.status());
        var alreadyHavePrimary = PureRecipePlanner.resolve(graph, Map.of(LOG, 1, PLANK, 1),
                List.of(ingredient(STICK, 1), ingredient(PLANK, 1)), 10, 1000, 256);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, alreadyHavePrimary.status());
    }

    @Test
    void nestedInputsCanUseGuaranteedCoProductFromLaterRoot() {
        MaterialRef intermediate = material("nested_coproduct_intermediate");
        MaterialRef target = material("nested_coproduct_target");
        RecipeNode producer = joint("nested_coproduct", PLANK,
                Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        RecipeNode makeIntermediate = recipe("nested_coproduct_input", intermediate, 1, ingredient(STICK, 1));
        RecipeNode makeTarget = recipe("nested_coproduct_target", target, 1, ingredient(intermediate, 1));
        var graph = new ImmutableRecipeGraph(Map.of(
                PLANK, List.of(producer), intermediate, List.of(makeIntermediate), target, List.of(makeTarget)));
        IngredientRef targetDemand = new IngredientRef(List.of(target), 1, NbtMatchMode.PARTIAL);

        for (var roots : List.of(List.of(targetDemand, ingredient(PLANK, 1)),
                List.of(ingredient(PLANK, 1), targetDemand))) {
            var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 1), roots, 16, 256, 0);
            assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
            assertEquals(List.of(producer.recipeId(), makeIntermediate.recipeId(), makeTarget.recipeId()),
                    result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
            assertEquals(Map.of(), result.remaining());
        }
        var standalone = PureRecipePlanner.resolve(graph, Map.of(LOG, 1),
                List.of(targetDemand), 16, 256, 0);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, standalone.status());
    }

    @Test
    void reverseConversionRemainsReachableThroughAnIndependentCoProduct() {
        MaterialRef target = material("reverse_coproduct_target");
        RecipeNode toPlank = recipe("reverse_coproduct_use", PLANK, 1, ingredient(STICK, 1));
        RecipeNode toStick = recipe("reverse_coproduct_inverse", STICK, 1, ingredient(PLANK, 1));
        RecipeNode independent = joint("reverse_coproduct_independent", target,
                Map.of(target, 1L, STICK, 1L), ingredient(LOG, 1));
        var graph = new ImmutableRecipeGraph(Map.of(
                PLANK, List.of(toPlank), STICK, List.of(toStick), target, List.of(independent)));
        var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 1L),
                List.of(new IngredientRef(List.of(PLANK), 1L, NbtMatchMode.PARTIAL),
                        ingredient(target, 1)), 10, 1_000, 256);

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(independent.recipeId(), 1),
                new PureRecipePlanner.PlannedStep(toPlank.recipeId(), 1)), result.steps());
        assertEquals(Map.of(), result.remaining());
    }

    @Test
    void reverseConversionWithoutAFirstBatchDoesNotEnumerateLargerPartialBatches() {
        MaterialRef otherSeed = material("unseeded_reverse_other");
        RecipeNode first = recipe("unseeded_reverse_first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("unseeded_reverse_second", STICK, 1, ingredient(otherSeed, 1));
        var graph = new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second),
                LOG, List.of(recipe("unseeded_reverse_log", LOG, 1, ingredient(STICK, 1))),
                otherSeed, List.of(recipe("unseeded_reverse_other_seed", otherSeed, 1, ingredient(STICK, 1)))));
        var result = PureRecipePlanner.resolve(graph, Map.of(),
                List.of(new IngredientRef(List.of(STICK), 10_000_000L, NbtMatchMode.PARTIAL)),
                10, 100, 256);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status(), result.toString());
        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
        assertTrue(result.expandedStates() < 10, result.toString());
    }

    @Test
    void deferredCoProductCanAccumulateFromSeveralLaterDemands() {
        MaterialRef other = material("other");
        MaterialRef extra = material("extra");
        RecipeNode first = joint("first", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        RecipeNode second = joint("second", extra, Map.of(extra, 1L, STICK, 2L), ingredient(other, 1));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(PLANK, List.of(first), extra, List.of(second))),
                Map.of(LOG, 1, other, 1),
                List.of(ingredient(STICK, 3), ingredient(PLANK, 1), ingredient(extra, 1)), 10, 1000, 256);
        assertTrue(result.feasible(), result.toString());
        assertEquals(1L, executions(result, first));
        assertEquals(1L, executions(result, second));
        assertEquals(Map.of(), result.remaining());
    }

    @Test
    void deferredCoProductRollsBackLaterRecipeChoiceAndItsInventory() {
        MaterialRef other = material("other");
        MaterialRef ghost = material("ghost");
        RecipeNode bad = joint("a_bad", PLANK, Map.of(PLANK, 1L, STICK, 1L, ghost, 1L), ingredient(LOG, 1));
        RecipeNode good = joint("b_good", PLANK, Map.of(PLANK, 1L, STICK, 2L), ingredient(other, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(bad, good)));
        for (int memo : List.of(0, 256)) {
            var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 1, other, 1),
                    List.of(ingredient(STICK, 2), ingredient(PLANK, 1)), 10, 1000, memo);
            assertTrue(result.feasible(), result.toString());
            assertTrue(result.backtracks() > 0);
            assertEquals(List.of(new PureRecipePlanner.PlannedStep(good.recipeId(), 1)), result.steps());
            assertEquals(Map.of(LOG, 1L), result.remaining());
            assertTrue(result.materialFlow().events().stream().noneMatch(event ->
                    event instanceof PureRecipePlanner.Production p && p.recipe().recipeId().equals(bad.recipeId())));
            var impossible = PureRecipePlanner.resolve(graph, Map.of(LOG, 1, other, 1),
                    List.of(ingredient(STICK, 2), ingredient(PLANK, 1), ingredient(ghost, 1)), 10, 1000, memo);
            assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, impossible.status());
        }
    }

    @Test
    void deferralCannotCompleteARecipeBeforeItsInputsOrRotateWithoutProgress() {
        RecipeNode cyclic = joint("cyclic", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(STICK, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(cyclic)));
        for (var roots : List.of(List.of(ingredient(STICK, 1), ingredient(PLANK, 1)),
                List.of(ingredient(PLANK, 1), ingredient(STICK, 1)))) {
            var result = PureRecipePlanner.resolve(graph, Map.of(), roots, 10, 200, 0);
            assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status(), result.toString());
            assertTrue(result.expandedStates() < 30, result.toString());
            assertEquals(Map.of(), result.remaining());
        }
        RecipeNode missing = joint("missing", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        var noProgress = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(PLANK, List.of(missing))),
                Map.of(), List.of(ingredient(STICK, 1), ingredient(PLANK, 1)), 10, 200, 0);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, noProgress.status());
        assertTrue(noProgress.expandedStates() < 30, noProgress.toString());
    }

    @Test
    void deferralHonorsLaterDemandRecipeRestrictionsAndBudgets() {
        RecipeNode producer = joint("joint", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        RecipeNode plain = recipe("plain", PLANK, 1, ingredient(LOG, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(producer, plain)));
        var stock = Map.of(LOG, 1);
        var roots = List.of(ingredient(STICK, 1), ingredient(PLANK, 1));
        for (var preference : List.of(
                new PlanningPreferences(Map.of(), Map.of(), Set.of(producer.recipeId())),
                new PlanningPreferences(Map.of(PLANK.itemId().toString(), RecipeChoice.NoRecipe.INSTANCE), Map.of(), Set.of()))) {
            var result = PureRecipePlanner.resolve(graph, stock, roots, 10, 1000, 256,
                    Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), preference);
            assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        }
        var forced = PureRecipePlanner.resolve(graph, stock, roots, 10, 1000, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(PLANK.itemId(), plain.recipeId()));
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, forced.status());
        var stockOnly = new IngredientRef(List.of(PLANK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, PureRecipePlanner.resolve(graph, stock,
                List.of(ingredient(STICK, 1), stockOnly), 10, 1000, 256).status());
        var budget = PureRecipePlanner.resolve(graph, stock, roots, 10, 1, 256);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, budget.status());
        assertEquals(Map.of(LOG, 1L), budget.remaining());
        MaterialRef end = material("end");
        RecipeNode consumer = recipe("consumer", end, 1, ingredient(PLANK, 1));
        var stepLimit = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(
                        PLANK, List.of(producer), end, List.of(consumer))), stock,
                List.of(ingredient(STICK, 1), ingredient(end, 1)), 1, 1000, 256);
        assertEquals(PureRecipePlanner.Status.STEP_LIMIT, stepLimit.status());
    }

    @Test
    void deferredMatchingRespectsNbtAndStockOnlyConsumption() {
        MaterialRef red = new MaterialRef(STICK.itemId(), "{color:1}");
        MaterialRef blue = new MaterialRef(STICK.itemId(), "{color:2}");
        RecipeNode producer = joint("colored", PLANK, Map.of(PLANK, 1L, red, 2L), ingredient(LOG, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(producer)));
        var stockOnly = new IngredientRef(List.of(red), 2, NbtMatchMode.EXACT, DemandRole.CONSUMED, false);
        var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 1),
                List.of(stockOnly, ingredient(PLANK, 1)), 10, 1000, 256);
        assertTrue(result.feasible(), result.toString());
        assertEquals(Map.of(), result.remaining());
        var wrongNbt = PureRecipePlanner.resolve(graph, Map.of(LOG, 1),
                List.of(ingredient(blue, 1), ingredient(PLANK, 1)), 10, 1000, 256);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, wrongNbt.status());
    }

    @Test
    void coProductsShareExecutionsInEitherDemandOrderAndKeepBatchSurplus() {
        RecipeNode selected = joint("joint", PLANK, Map.of(PLANK, 2L, STICK, 1L), ingredient(LOG, 1));
        RecipeNode other = new RecipeNode(selected.recipeId(), STICK, 1L, selected.inputs(),
                selected.modTypeId(), selected.recipeTypeId(), selected.magicCosts(), false, false,
                selected.guaranteedOutputs());
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(selected), STICK, List.of(other)));
        for (List<IngredientRef> roots : List.of(
                List.of(ingredient(PLANK, 1), ingredient(STICK, 1)),
                List.of(ingredient(STICK, 1), ingredient(PLANK, 1)),
                List.of(ingredient(PLANK, 5), ingredient(STICK, 3)))) {
            long batches = roots.get(0).count() == 5 ? 3L : 1L;
            var result = PureRecipePlanner.resolve(graph, Map.of(LOG, batches), roots, 10);
            assertTrue(result.feasible(), result.toString());
            assertEquals(List.of(new PureRecipePlanner.PlannedStep(selected.recipeId(), batches)), result.steps());
            assertEquals(Map.of(PLANK, 1L), result.remaining());
            assertEquals(List.of(new MagicResourceCost(MagicResourceKind.MANA, 7L * batches)), result.magicCosts());
        }
    }

    @Test
    void failedCoProductBranchRestoresEveryOutputAndMaterialEvent() {
        MaterialRef spare = material("spare");
        MaterialRef finalItem = material("final");
        MaterialRef ghost = material("ghost");
        RecipeNode bad = joint("a_joint", PLANK, Map.of(PLANK, 1L, STICK, 1L, ghost, 1L), ingredient(LOG, 1));
        RecipeNode fallback = recipe("b_fallback", PLANK, 1, ingredient(spare, 1));
        RecipeNode last = recipe("last", finalItem, 1, ingredient(LOG, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(bad, fallback), finalItem, List.of(last)));
        var stock = Map.of(LOG, 1, spare, 1);
        var result = PureRecipePlanner.resolve(graph, stock,
                List.of(ingredient(PLANK, 1), ingredient(finalItem, 1)), 20);
        assertTrue(result.feasible(), result.toString());
        assertTrue(result.backtracks() > 0);
        assertEquals(Map.of(), result.remaining());
        assertTrue(result.materialFlow().events().stream().noneMatch(event ->
                event instanceof PureRecipePlanner.Production p && p.recipe().recipeId().equals(bad.recipeId())));
        var impossible = PureRecipePlanner.resolve(graph, stock,
                List.of(ingredient(PLANK, 1), ingredient(finalItem, 1), ingredient(STICK, 1)), 20);
        assertFalse(impossible.feasible(), impossible.toString());
    }

    @Test
    void splitsDemandBetweenRoutesInLargeChunks() {
        MaterialRef other = material("other");
        RecipeNode first = recipe("first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("second", STICK, 1, ingredient(other, 1));
        var graph = new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second)));
        for (long scale : List.of(1L, 100_000_000L)) {
            var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 6L * scale, other, 4L * scale),
                    List.of(ingredient(STICK, 10L * scale)), 20, 2000, 256);
            assertTrue(result.feasible(), result.toString());
            assertEquals(6L * scale, executions(result, first));
            assertEquals(4L * scale, executions(result, second));
            assertEquals(2, result.steps().size());
            assertEquals(Map.of(), result.remaining());
        }
        var single = PureRecipePlanner.resolve(graph, Map.of(LOG, 10, other, 4),
                List.of(ingredient(STICK, 10)), 20);
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(first.recipeId(), 10)), single.steps());
    }

    @Test
    void splitsLargeOrderAtTheCapacityOfARecursiveInput() {
        MaterialRef ore = material("capacity_ore");
        MaterialRef dust = material("capacity_dust");
        MaterialRef other = material("capacity_other");
        RecipeNode mill = recipe("capacity_mill", dust, 3, ingredient(ore, 2));
        RecipeNode press = recipe("capacity_press", LOG, 2, ingredient(dust, 3));
        RecipeNode first = recipe("capacity_first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("capacity_second", STICK, 1, ingredient(other, 1));
        var graph = new ImmutableRecipeGraph(Map.of(
                dust, List.of(mill), LOG, List.of(press), STICK, List.of(first, second)));
        long firstCapacity = 617_283_947L;
        long otherCapacity = 382_716_053L;

        var result = PureRecipePlanner.resolve(graph, Map.of(ore, firstCapacity - 1, LOG, 1L, other, otherCapacity),
                List.of(ingredient(STICK, firstCapacity + otherCapacity)), 30, 512, 128);

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
        assertEquals(firstCapacity, executions(result, first));
        assertEquals(otherCapacity, executions(result, second));
        assertEquals((firstCapacity - 1) / 2, executions(result, press));
        assertEquals(executions(result, press), executions(result, mill));
        assertEquals(Map.of(), result.remaining());
    }

    @Test
    void duplicateStockAllocationsDoNotRepeatAnImpossibleSuffix() {
        List<IngredientRef> roots = new ArrayList<>();
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int index = 0; index < 30; index++) {
            MaterialRef present = material("duplicate_stock_" + index);
            MaterialRef absent = material("absent_stock_" + index);
            roots.add(new IngredientRef(List.of(present, absent), 1L, NbtMatchMode.ANY));
            stock.put(present, 1L);
        }
        MaterialRef missing = material("duplicate_stock_missing");
        roots.add(ingredient(missing, 1));

        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()), stock,
                roots, 64, 64, 0, Long.MAX_VALUE, System::nanoTime, Set.of(),
                Map.of(), PlanningPreferences.empty(), false);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status(), result.toString());
        assertEquals(List.of(ingredient(missing, 1)), result.missing());
        assertEquals(31, result.expandedStates());
    }

    @Test
    void splitRoutesCanBacktrackForALaterDependentDemand() {
        MaterialRef other = material("other");
        MaterialRef finalItem = material("final");
        RecipeNode first = recipe("a_first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("b_second", STICK, 1, ingredient(other, 1));
        RecipeNode last = recipe("last", finalItem, 1, ingredient(LOG, 2));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(
                        STICK, List.of(first, second), finalItem, List.of(last))),
                Map.of(LOG, 6, other, 6), List.of(ingredient(STICK, 10), ingredient(finalItem, 1)),
                30, 20000, 2048);
        assertTrue(result.feasible(), result.toString());
        assertTrue(result.backtracks() > 0);
        assertEquals(4L, executions(result, first));
        assertEquals(6L, executions(result, second));
        assertEquals(Map.of(), result.remaining());
    }

    @Test
    void splitsRoutesWithRecursiveInputsAndDoesNotDoubleSpendCoProducts() {
        MaterialRef other = material("other");
        MaterialRef raw = material("raw");
        RecipeNode first = joint("first", STICK, Map.of(STICK, 1L, PLANK, 1L), ingredient(LOG, 1));
        RecipeNode second = joint("second", STICK, Map.of(STICK, 1L, PLANK, 1L), ingredient(other, 1));
        RecipeNode input = recipe("input", LOG, 1, ingredient(raw, 1));
        var graph = new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second), LOG, List.of(input)));
        var stock = Map.of(raw, 6, other, 4);
        for (var roots : List.of(List.of(ingredient(STICK, 10), ingredient(PLANK, 10)),
                List.of(ingredient(PLANK, 10), ingredient(STICK, 10)))) {
            var result = PureRecipePlanner.resolve(graph, stock, roots, 30, 20000, 2048);
            assertTrue(result.feasible(), result.toString());
            assertEquals(6L, executions(result, first));
            assertEquals(4L, executions(result, second));
            assertEquals(Map.of(), result.remaining());
        }
        for (var roots : List.of(List.of(ingredient(STICK, 10), ingredient(PLANK, 11)),
                List.of(ingredient(PLANK, 11), ingredient(STICK, 10)))) {
            var impossible = PureRecipePlanner.resolve(graph, stock, roots, 30, 20000, 2048);
            assertFalse(impossible.feasible(), impossible.toString());
        }
    }

    @Test
    void splitBatchesRespectInputAndOutputCountsAndInitialStock() {
        MaterialRef other = material("other");
        RecipeNode first = recipe("first", STICK, 3, ingredient(LOG, 2));
        RecipeNode second = recipe("second", STICK, 2, ingredient(other, 1));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second))),
                Map.of(LOG, 4, other, 2, STICK, 1), List.of(ingredient(STICK, 10)), 20);
        assertTrue(result.feasible(), result.toString());
        assertEquals(2L, executions(result, first));
        assertEquals(2L, executions(result, second));
        assertEquals(Map.of(STICK, 1L), result.remaining());
    }

    @Test
    void partialCoProductsCanUnlockAPreviouslyUnreachableRoute() {
        RecipeNode first = joint("first", STICK, Map.of(STICK, 1L, PLANK, 1L), ingredient(LOG, 1));
        RecipeNode second = recipe("second", STICK, 1, ingredient(PLANK, 1));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second))),
                Map.of(LOG, 6), List.of(ingredient(STICK, 10)), 20);
        assertTrue(result.feasible(), result.toString());
        assertEquals(6L, executions(result, first));
        assertEquals(4L, executions(result, second));
        assertEquals(Map.of(PLANK, 2L), result.remaining());
    }

    private static long executions(PureRecipePlanner.Result result, RecipeNode recipe) {
        return result.steps().stream().filter(step -> step.recipeId().equals(recipe.recipeId()))
                .mapToLong(PureRecipePlanner.PlannedStep::batches).sum();
    }

    @Test
    void partialSeededConversionsRemainUsableWithoutOpeningUnseededCycles() {
        MaterialRef other = material("other");
        RecipeNode first = recipe("first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("second", STICK, 1, ingredient(other, 1));
        var graph = new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second),
                LOG, List.of(recipe("reverse_first", LOG, 1, ingredient(STICK, 1))),
                other, List.of(recipe("reverse_second", other, 1, ingredient(STICK, 1)))));
        var result = PureRecipePlanner.resolve(graph, Map.of(LOG, 6, other, 4),
                List.of(ingredient(STICK, 10)), 30, 20000, 2048);
        assertTrue(result.feasible(), result.toString());
        assertEquals(6L, executions(result, first));
        assertEquals(4L, executions(result, second));
        assertFalse(PureRecipePlanner.resolve(graph, Map.of(), List.of(ingredient(STICK, 10)),
                30, 20000, 2048).feasible());
    }

    @Test
    void jointOutputsCountTogetherWhenCheckingBroadFamilyGrowth() {
        var producer = joint("growth", PLANK, Map.of(PLANK, 1L, STICK, 1L), ingredient(LOG, 1));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(PLANK, List.of(producer))),
                Map.of(LOG, 1), List.of(new IngredientRef(List.of(LOG, PLANK, STICK), 2)), 10);
        assertTrue(result.feasible(), result.toString());
        assertEquals(1L, executions(result, producer));
        assertEquals(Map.of(), result.remaining());
    }

    @Test
    void outputOverflowCannotLeaveAnyCoProductInStock() {
        var producer = joint("overflow", PLANK, Map.of(PLANK, 1L, STICK, Long.MAX_VALUE), ingredient(LOG, 1));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(PLANK, List.of(producer))),
                Map.of(LOG, 2), List.of(ingredient(PLANK, 2)), 10);
        assertFalse(result.feasible(), result.toString());
        assertEquals(Map.of(LOG, 2L), result.remaining());
    }

    @Test
    void partialProductionStillHonorsForcedExcludedAndPreferredRecipes() {
        MaterialRef other = material("other");
        RecipeNode first = recipe("first", STICK, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("second", STICK, 1, ingredient(other, 1));
        var graph = new ImmutableRecipeGraph(Map.of(STICK, List.of(first, second)));
        var roots = List.of(ingredient(STICK, 10));
        var stock = Map.of(LOG, 6, other, 4);
        var forced = PureRecipePlanner.resolve(graph, stock, roots, 20, 2000, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(STICK.itemId(), first.recipeId()));
        assertFalse(forced.feasible());
        var excluded = new PlanningPreferences(Map.of(), Map.of(), Set.of(second.recipeId()));
        assertFalse(PureRecipePlanner.resolve(graph, stock, roots, 20, 2000, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), excluded).feasible());
        var preferred = new PlanningPreferences(Map.of(STICK.itemId().toString(),
                new RecipeChoice.Normal(second.recipeId())), Map.of(), Set.of());
        var result = PureRecipePlanner.resolve(graph, stock, roots, 20, 2000, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), preferred);
        assertTrue(result.feasible(), result.toString());
        assertEquals(second.recipeId(), result.steps().get(0).recipeId());
        assertEquals(4L, executions(result, second));
        assertEquals(6L, executions(result, first));
    }

    private static RecipeNode joint(String name, MaterialRef selected, Map<MaterialRef, Long> outputs,
                                    IngredientRef... inputs) {
        return new RecipeNode(id(name), selected, outputs.get(selected), List.of(inputs), "generic",
                new ResourceLocation("minecraft", "crafting"),
                List.of(new MagicResourceCost(MagicResourceKind.MANA, 7)), false, false, outputs);
    }

    @Test
    void recursivelyPlansAndScalesBatchesWithoutMinecraftObjects() {
        RecipeNode planks = recipe("planks", PLANK, 4, ingredient(LOG, 1));
        RecipeNode sticks = recipe("sticks", STICK, 4, ingredient(PLANK, 2));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                PLANK, List.of(planks), STICK, List.of(sticks)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph, Map.of(LOG, 2),
                List.of(ingredient(STICK, 8)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("planks"), 1),
                new PureRecipePlanner.PlannedStep(id("sticks"), 2)), result.steps());
    }

    @Test
    void prefersDirectMetalIngotDecompositionOverEquivalentProcessingChain() {
        MaterialRef ingot = material("metal_ingot");
        MaterialRef nugget = material("metal_nugget");
        MaterialRef tool = material("metal_tool");

        RecipeNode direct = recipe("decompose_ingot", nugget, 9, ingredient(ingot, 1));
        RecipeNode makeTool = recipe("make_tool", tool, 1, ingredient(ingot, 1));
        RecipeNode processTool = recipe("process_tool", nugget, 1, ingredient(tool, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                nugget, List.of(processTool, direct), tool, List.of(makeTool)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(ingot, 1), List.of(ingredient(nugget, 1)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("decompose_ingot"), 1)),
                result.steps());
    }

    @Test
    void forcedRecipeWinsWithoutRemovingAlternativeFromTheGraph() {
        MaterialRef target = material("forced_target");
        MaterialRef firstInput = material("forced_input_a");
        MaterialRef secondInput = material("forced_input_b");
        RecipeNode first = recipe("forced_recipe_a", target, 1,
                ingredient(firstInput, 1));
        RecipeNode second = recipe("forced_recipe_b", target, 1,
                ingredient(secondInput, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(target, List.of(first, second)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(firstInput, 1, secondInput, 1),
                List.of(ingredient(target, 1)), 20, 1024, 100,
                Long.MAX_VALUE, System::nanoTime, Set.of(),
                Map.of(target.itemId(), id("forced_recipe_b")));

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("forced_recipe_b"), 1)), result.steps());
        assertEquals(2, graph.recipesByOutput().get(target).size());
    }

    @Test
    void forcedRecipeIsHardAndDoesNotSilentlyFallBackToAnotherCandidate() {
        MaterialRef target = material("hard_forced_target");
        MaterialRef availableInput = material("hard_forced_available_input");
        MaterialRef missingInput = material("hard_forced_missing_input");
        RecipeNode fallback = recipe("hard_forced_fallback", target, 1,
                ingredient(availableInput, 1));
        RecipeNode forced = recipe("hard_forced_selected", target, 1,
                ingredient(missingInput, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(target, List.of(fallback, forced)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(availableInput, 1), List.of(ingredient(target, 1)),
                20, 1024, 100, Long.MAX_VALUE, System::nanoTime, Set.of(),
                Map.of(target.itemId(), forced.recipeId()));

        assertFalse(result.feasible(), result.toString());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS,
                result.failureReason(), result.toString());
        assertTrue(result.steps().stream().noneMatch(step ->
                step.recipeId().equals(fallback.recipeId())), result.steps().toString());
    }

    @Test
    void noRecipeConsumesStockAndNeverFallsBackToARecursiveProducer() {
        MaterialRef target = material("stock_only_target");
        MaterialRef input = material("stock_only_input");
        RecipeNode producer = recipe("stock_only_producer", target, 1,
                ingredient(input, 1));
        PlanningPreferences preferences = new PlanningPreferences(
                Map.of(target.itemId().toString(), RecipeChoice.NoRecipe.INSTANCE),
                Map.of(), Set.of());

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(producer))),
                Map.of(target, 1, input, 1), List.of(ingredient(target, 2)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                preferences);

        assertFalse(result.feasible(), result.toString());
        assertTrue(result.steps().isEmpty(), result.steps().toString());
        assertEquals(1, result.missing().get(0).count());
    }

    @Test
    void savedNormalRecipeIsSoftAndFallsBackWhenItsInputsAreMissing() {
        MaterialRef target = material("saved_soft_target");
        MaterialRef availableInput = material("saved_soft_available");
        MaterialRef missingInput = material("saved_soft_missing");
        RecipeNode fallback = recipe("saved_soft_fallback", target, 1,
                ingredient(availableInput, 1));
        RecipeNode preferred = recipe("saved_soft_preferred", target, 1,
                ingredient(missingInput, 1));
        PlanningPreferences preferences = new PlanningPreferences(
                Map.of(target.itemId().toString(),
                        new RecipeChoice.Normal(preferred.recipeId())),
                Map.of(), Set.of());

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(fallback, preferred))),
                Map.of(availableInput, 1), List.of(ingredient(target, 1)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                preferences);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                fallback.recipeId(), 1)), result.steps());
    }

    @Test
    void savedExpensiveRecipeYieldsToSeededDuplicationAndRollsBackStock() {
        var fixture = preferredSearchFixture(1, 96);

        var result = fixture.resolve(Map.of(), Set.of());

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(fixture.fallback().recipeId(), 1)), result.steps());
        assertEquals(Map.of(fixture.target(), 1L, fixture.raw(), 1L), result.remaining());
        assertTrue(result.backtracks() > 0, result.toString());
        assertTrue(result.materialFlow().events().stream()
                .filter(PureRecipePlanner.Production.class::isInstance)
                .map(PureRecipePlanner.Production.class::cast)
                .allMatch(event -> event.recipe().recipeId().equals(fixture.fallback().recipeId())));
        assertTrue(result.expandedStates() <= 128);
    }

    @Test
    void savedRecipeStillWinsWhenItCanBeCompletedWithinItsBudget() {
        var fixture = preferredSearchFixture(1, 0);

        var result = fixture.resolve(Map.of(), Set.of());

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(fixture.preferred().recipeId(), 1)), result.steps());
    }

    @Test
    void nestedSavedRecipeYieldsWithoutAbandoningTheOuterSavedRecipe() {
        var fixture = preferredSearchFixture(1, 96);
        var product = material("preferred_search_product");
        // 精确栈身份需求绕开聚合，直接验证两层通用搜索各自的回退点。
        var nestedDemand = new IngredientRef(List.of(fixture.target()), 3, NbtMatchMode.STACK_IDENTITY);
        var root = new IngredientRef(List.of(product), 1, NbtMatchMode.STACK_IDENTITY);
        var preferred = recipe("preferred_search_parent", product, 1, nestedDemand);
        var fallback = recipe("preferred_search_parent_fallback", product, 1, ingredient(fixture.gel(), 1));
        var recipes = new HashMap<>(fixture.graph().recipesByOutput());
        recipes.put(product, List.of(fallback, preferred));
        var preferences = new PlanningPreferences(Map.of(
                product.itemId().toString(), new RecipeChoice.Normal(preferred.recipeId()),
                fixture.target().itemId().toString(), new RecipeChoice.Normal(fixture.preferred().recipeId())),
                Map.of(), Set.of());

        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(recipes),
                Map.of(fixture.target(), 1, fixture.raw(), 1, fixture.gel(), 1), List.of(root),
                256, 1024, 128, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), preferences);

        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(fixture.fallback().recipeId(), 1),
                new PureRecipePlanner.PlannedStep(preferred.recipeId(), 1)), result.steps());
        assertEquals(Map.of(fixture.target(), 1L, fixture.raw(), 1L), result.remaining());
    }

    @Test
    void explicitlySelectedExpensiveRecipeDoesNotYieldToSeededDuplication() {
        var fixture = preferredSearchFixture(1, 96);

        var result = fixture.resolve(Map.of(fixture.target().itemId(), fixture.preferred().recipeId()), Set.of());

        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status(), result.toString());
        assertTrue(result.steps().isEmpty());
    }

    @Test
    void savedExpensiveRecipeCannotFallBackToAnExcludedRecipe() {
        var fixture = preferredSearchFixture(1, 96);

        var result = fixture.resolve(Map.of(), Set.of(fixture.fallback().recipeId()));

        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status(), result.toString());
        assertTrue(result.steps().isEmpty());
    }

    @Test
    void exhaustedSavedRouteWithNoSuccessfulAlternativeIsNotAProvenShortage() {
        var fixture = preferredSearchFixture(2, 96);

        var result = fixture.resolve(Map.of(), Set.of());

        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status(), result.toString());
        assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, result.feasibility());
        assertEquals(PureRecipePlanner.FailureReason.NONE, result.failureReason());
        assertTrue(result.missing().isEmpty());
        assertTrue(result.expandedStates() <= 128, result.toString());
    }

    private static PreferredSearchFixture preferredSearchFixture(int gelPerCopy, int chainLength) {
        var target = material("preferred_search_target");
        var gel = material("preferred_search_gel");
        var raw = material("preferred_search_raw");
        Map<MaterialRef, List<RecipeNode>> recipes = new HashMap<>();
        MaterialRef previous = raw;
        for (int index = 0; index < chainLength; index++) {
            var intermediate = material("preferred_search_intermediate_" + index);
            recipes.put(intermediate, List.of(recipe("preferred_search_chain_" + index,
                    intermediate, 1, ingredient(previous, 1))));
            previous = intermediate;
        }
        var preferred = recipe("preferred_search_from_scratch", target, 3, ingredient(gel, 1), ingredient(previous, 1));
        var fallback = recipe("preferred_search_copy", target, 4, ingredient(gel, gelPerCopy), ingredient(target, 1));
        recipes.put(target, List.of(fallback, preferred));
        return new PreferredSearchFixture(target, raw, gel, preferred, fallback, new ImmutableRecipeGraph(recipes));
    }

    private record PreferredSearchFixture(MaterialRef target, MaterialRef raw, MaterialRef gel, RecipeNode preferred,
                                          RecipeNode fallback, ImmutableRecipeGraph graph) {
        private PureRecipePlanner.Result resolve(Map<ResourceLocation, ResourceLocation> forced,
                                                 Set<ResourceLocation> excluded) {
            var preferences = new PlanningPreferences(
                    Map.of(target.itemId().toString(), new RecipeChoice.Normal(preferred.recipeId())),
                    Map.of(), excluded);
            return PureRecipePlanner.resolve(graph, Map.of(target, 1, raw, 1, gel, 1), List.of(ingredient(target, 3)),
                    256, 128, 128, Long.MAX_VALUE, System::nanoTime, Set.of(), forced, preferences);
        }
    }

    @Test
    void excludedRecipeKeepsAlternativeAvailableToThePlanner() {
        MaterialRef target = material("excluded_target");
        MaterialRef input = material("excluded_input");
        RecipeNode excluded = recipe("excluded_recipe", target, 1,
                ingredient(input, 1));
        RecipeNode usable = recipe("usable_alternative", target, 1,
                ingredient(input, 1));
        PlanningPreferences preferences = new PlanningPreferences(Map.of(), Map.of(),
                Set.of(excluded.recipeId()));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(excluded, usable))),
                Map.of(input, 1), List.of(ingredient(target, 1)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                preferences);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(usable.recipeId(), 1)),
                result.steps());
    }

    @Test
    void missingFallbackIsNotReportedAsCycleBecauseAnExcludedRecipeWouldHaveLooped() {
        MaterialRef ingot = material("crystal_matrix_ingot");
        MaterialRef block = material("crystal_matrix");
        MaterialRef lattice = material("diamond_lattice");
        MaterialRef star = material("nether_star");
        RecipeNode excludedNormal = recipe("crystal_matrix_ingot_normal", ingot, 1,
                ingredient(lattice, 3), ingredient(star, 3));
        RecipeNode decompression = recipe("crystal_matrix_ingot_from_block", ingot, 9,
                ingredient(block, 1));
        RecipeNode compression = recipe("crystal_matrix", block, 1,
                ingredient(ingot, 9));
        RecipeNode tableFallback = recipe("crystal_matrix_ingot_table", ingot, 1,
                ingredient(lattice, 6), ingredient(star, 2));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                ingot, List.of(excludedNormal, decompression, tableFallback),
                block, List.of(compression)));
        PlanningPreferences preferences = new PlanningPreferences(
                Map.of(ingot.itemId().toString(),
                        new RecipeChoice.Normal(decompression.recipeId())),
                Map.of(), Set.of(excludedNormal.recipeId()));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(lattice, 6), List.of(ingredient(ingot, 1)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime,
                Set.of(), Map.of(), preferences);

        assertFalse(result.feasible(), result.toString());
        assertFalse(result.missing().isEmpty(), result.toString());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS,
                result.failureReason(), result.missing().toString());
    }

    @Test
    void valueOnlyDemandCanUseTaggedOutputVariant() {
        MaterialRef sword = material("awakened_sword");
        MaterialRef raw = material("sword_raw");
        MaterialRef taggedSword = new MaterialRef(sword.itemId(), "{Unbreakable:1b}");
        RecipeNode recipe = recipe("make_tagged_sword", taggedSword, 1, ingredient(raw, 1));
        IngredientRef valueOnlySword = new IngredientRef(List.of(sword), 1,
                NbtMatchMode.ANY, DemandRole.CONSUMED);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(taggedSword, List.of(recipe))),
                Map.of(raw, 1), List.of(valueOnlySword), 20);

        assertTrue(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("make_tagged_sword"), 1)), result.steps());
    }

    @Test
    void anyNbtInputConsumesConcreteTaggedStockWithoutGraphBinding() {
        MaterialRef target = material("tag_agnostic_result");
        MaterialRef input = material("tag_agnostic_input");
        MaterialRef enchanted = new MaterialRef(input.itemId(), "{Enchantments:[{lvl:1s}]}" );
        IngredientRef anyInput = new IngredientRef(List.of(input), 1,
                NbtMatchMode.ANY, DemandRole.CONSUMED);
        RecipeNode recipe = recipe("consume_tagged_input", target, 1, anyInput);
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(target, List.of(recipe)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(enchanted, 1), List.of(ingredient(target, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(0L, result.remaining().getOrDefault(enchanted, 0L));
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("consume_tagged_input"), 1)), result.steps());
    }

    @Test
    void taggedWoodenSwordCanTraverseSmithingUpgradeChain() {
        MaterialRef woodenSword = material("wooden_sword");
        MaterialRef taggedWoodenSword = new MaterialRef(woodenSword.itemId(), "{Unbreakable:1b}");
        MaterialRef stoneSword = material("stone_sword");
        MaterialRef ironSword = material("iron_sword");
        MaterialRef diamondSword = material("diamond_sword");
        MaterialRef netheriteSword = material("netherite_sword");
        MaterialRef immemorialSword = material("immemorialsword");
        MaterialRef soulBlade = material("soul_blade");
        MaterialRef template = material("upgrade_template");
        MaterialRef stone = material("stone");
        MaterialRef ironBlock = material("iron_block");
        MaterialRef diamondBlock = material("diamond_block");
        MaterialRef netheriteIngot = material("netherite_ingot");
        MaterialRef immemorialIngot = material("immemorial_ingot");
        MaterialRef soulIngot = material("soul_ingot");
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        recipes.put(stoneSword, List.of(smithing("wood_to_stone", stoneSword,
                ingredientAny(woodenSword), ingredient(stone, 1), ingredient(template, 1))));
        recipes.put(ironSword, List.of(smithing("stone_to_iron", ironSword,
                ingredientAny(stoneSword), ingredient(ironBlock, 1), ingredient(template, 1))));
        recipes.put(diamondSword, List.of(smithing("iron_to_diamond", diamondSword,
                ingredientAny(ironSword), ingredient(diamondBlock, 1), ingredient(template, 1))));
        recipes.put(netheriteSword, List.of(smithing("diamond_to_netherite", netheriteSword,
                ingredientAny(diamondSword), ingredient(netheriteIngot, 1), ingredient(template, 1))));
        recipes.put(immemorialSword, List.of(smithing("make_immemorial", immemorialSword,
                ingredientAny(netheriteSword), ingredient(immemorialIngot, 1), ingredient(template, 1))));
        recipes.put(soulBlade, List.of(smithing("make_soul_blade", soulBlade,
                ingredientAny(immemorialSword), ingredient(soulIngot, 1), ingredient(template, 1))));

        Map<MaterialRef, Integer> stock = Map.of(
                taggedWoodenSword, 1, stone, 1, ironBlock, 1, diamondBlock, 1,
                netheriteIngot, 1, immemorialIngot, 1, soulIngot, 1, template, 6);
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), stock,
                List.of(new IngredientRef(List.of(soulBlade), 1, NbtMatchMode.ANY)), 30);

        assertTrue(result.feasible(), result.toString());
        assertEquals(6, result.steps().size());
    }

    @Test
    void anyDemandConsumesTaggedStockVariant() {
        MaterialRef plain = material("plain_sword");
        MaterialRef tagged = new MaterialRef(plain.itemId(), "{Unbreakable:1b}");
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), Map.of(tagged, 1),
                List.of(new IngredientRef(List.of(plain), 1, NbtMatchMode.ANY)), 10);
        assertTrue(result.feasible(), result.toString());
    }

    @Test
    void reusableCatalystIsNotScaledOrConsumedAcrossBatches() {
        MaterialRef copper = material("copper");
        MaterialRef hammer = material("hammer");
        MaterialRef plate = material("plate");
        RecipeNode hammering = recipe("hammering", plate, 1,
                ingredient(copper, 1), catalyst(hammer, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(plate, List.of(hammering))),
                Map.of(copper, 10, hammer, 1), List.of(ingredient(plate, 10)), 20);

        assertTrue(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("hammering"), 10)),
                result.steps());
        assertEquals(1L, result.remaining().get(hammer));
    }

    @Test
    void oneCatalystCanBeSharedByDifferentRecipeSteps() {
        MaterialRef rawA = material("raw_a");
        MaterialRef rawB = material("raw_b");
        MaterialRef hammer = material("shared_hammer");
        MaterialRef partA = material("part_a");
        MaterialRef partB = material("part_b");
        MaterialRef resultMaterial = material("shared_result");
        RecipeNode makeA = recipe("make_a", partA, 1,
                ingredient(rawA, 1), catalyst(hammer, 1));
        RecipeNode makeB = recipe("make_b", partB, 1,
                ingredient(rawB, 1), catalyst(hammer, 1));
        RecipeNode assemble = recipe("assemble_shared", resultMaterial, 1,
                ingredient(partA, 1), ingredient(partB, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        partA, List.of(makeA), partB, List.of(makeB),
                        resultMaterial, List.of(assemble))),
                Map.of(rawA, 1, rawB, 1, hammer, 1),
                List.of(ingredient(resultMaterial, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(1L, result.remaining().get(hammer));
    }

    @Test
    void missingCatalystIsProducedOnceAndThenReused() {
        MaterialRef iron = material("hammer_iron");
        MaterialRef copper = material("hammer_copper");
        MaterialRef hammer = material("crafted_hammer");
        MaterialRef plate = material("crafted_plate");
        RecipeNode makeHammer = recipe("make_hammer", hammer, 1, ingredient(iron, 2));
        RecipeNode hammering = recipe("crafted_hammering", plate, 1,
                ingredient(copper, 1), catalyst(hammer, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        hammer, List.of(makeHammer), plate, List.of(hammering))),
                Map.of(iron, 2, copper, 10), List.of(ingredient(plate, 10)), 20);

        assertTrue(result.feasible());
        assertEquals(1L, result.steps().stream()
                .filter(step -> step.recipeId().equals(id("make_hammer"))).count());
        assertEquals(1L, result.remaining().get(hammer));
    }

    @Test
    void missingDurabilityToolIsProducedBeforeTheCuttingRecipe() {
        MaterialRef iron = material("cutting_tool_iron");
        MaterialRef carrot = material("cutting_tool_carrot");
        MaterialRef knife = material("cutting_tool_knife");
        MaterialRef slices = material("cutting_tool_slices");
        RecipeNode makeKnife = recipe("make_cutting_knife", knife, 1, ingredient(iron, 1));
        RecipeNode cutCarrot = recipe("cut_carrot", slices, 1,
                ingredient(carrot, 1), durability(knife, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                knife, List.of(makeKnife), slices, List.of(cutCarrot)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(iron, 1, carrot, 1),
                List.of(ingredient(slices, 1)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(id("make_cutting_knife"), id("cut_carrot")),
                result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
    }

    @Test
    void twoCatalystSlotsStillRequireTwoTools() {
        MaterialRef raw = material("double_tool_raw");
        MaterialRef tool = material("double_tool");
        MaterialRef output = material("double_tool_output");
        RecipeNode recipe = recipe("double_tool_recipe", output, 1,
                ingredient(raw, 1), catalyst(tool, 1), catalyst(tool, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(output, List.of(recipe)));

        assertFalse(PureRecipePlanner.resolve(graph, Map.of(raw, 1, tool, 1),
                List.of(ingredient(output, 1)), 20).feasible());
        assertTrue(PureRecipePlanner.resolve(graph, Map.of(raw, 1, tool, 2),
                List.of(ingredient(output, 1)), 20).feasible());
    }

    @Test
    void catalystTagCanCombineDifferentStockedVariants() {
        MaterialRef raw = material("tag_tool_raw");
        MaterialRef ironTool = material("iron_tool");
        MaterialRef goldTool = material("gold_tool");
        MaterialRef output = material("tag_tool_output");
        IngredientRef tools = new IngredientRef(List.of(ironTool, goldTool), 2,
                NbtMatchMode.EXACT, DemandRole.CATALYST);
        RecipeNode recipe = recipe("tag_tool_recipe", output, 1,
                ingredient(raw, 1), tools);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(output, List.of(recipe))),
                Map.of(raw, 1, ironTool, 1, goldTool, 1),
                List.of(ingredient(output, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(1L, result.remaining().get(ironTool));
        assertEquals(1L, result.remaining().get(goldTool));
    }

    @Test
    void amplifiesTemplateFromFiftyNineStockToSixtyFiveOutput() {
        MaterialRef template = material("template_with_large_seed_stock");
        MaterialRef stone = material("stone_for_large_seed_stock");
        RecipeNode duplicate = recipe("duplicate_template_large_seed_stock",
                template, 2, ingredient(template, 1), ingredient(stone, 7));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                template, List.of(duplicate)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(template, 59, stone, 49), List.of(ingredient(template, 65)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_large_seed_stock"), 6)),
                result.steps());
    }

    @Test
    void amplifiesTemplateFromTwoStockToSixtyFiveOutputInSeedStages() {
        MaterialRef template = material("template_with_small_seed_stock");
        MaterialRef stone = material("stone_for_small_seed_stock");
        RecipeNode duplicate = recipe("duplicate_template_small_seed_stock",
                template, 2, ingredient(template, 1), ingredient(stone, 7));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                template, List.of(duplicate)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(template, 2, stone, 441), List.of(ingredient(template, 65)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 2),
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 4),
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 8),
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 16),
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 32),
                new PureRecipePlanner.PlannedStep(
                        id("duplicate_template_small_seed_stock"), 1)),
                result.steps());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void runtimeNbtOutputStillRecognizesSmithingSelfAmplification() {
        SmithingTransformRecipe recipe = new SmithingTransformRecipe(
                id("runtime_template_duplicate"),
                Ingredient.of(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE),
                Ingredient.of(Items.NETHERRACK), Ingredient.of(Items.DIAMOND),
                new ItemStack(Items.NETHERITE_UPGRADE_SMITHING_TEMPLATE, 2));
        ItemStack outputStack = recipe.getResultItem(RegistryAccess.EMPTY);
        List<IngredientSpec> specs = new SmithingRecipeHandler().getIngredients(recipe);
        RecipeNode duplicate = ImmutableRecipeGraphProjector.projectRecipe(
                recipe, outputStack, specs, "smithing",
                new ResourceLocation("minecraft", "smithing"), false);

        assertFalse(duplicate.output().runtimeNbt());
        assertTrue(SelfAmplifyingRecipePolicy.isSelfAmplifying(duplicate));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(duplicate.output(), List.of(duplicate)));

        PureRecipePlanner.Result planningResult = PureRecipePlanner.resolve(graph,
                Map.of(duplicate.output(), 2,
                        minecraftMaterial("netherrack"), 512,
                        minecraftMaterial("diamond"), 512),
                SelfAmplifyingRecipePolicy.planningRoots(duplicate, 65, 2L), 20);

        assertTrue(planningResult.feasible(), planningResult.toString());
        assertTrue(planningResult.missing().isEmpty(), planningResult.toString());
        assertEquals(6, planningResult.steps().size());
        assertEquals(65L, planningResult.steps().stream()
                .mapToLong(PureRecipePlanner.PlannedStep::batches)
                .sum());
        assertEquals(3L, planningResult.steps().get(
                planningResult.steps().size() - 1).batches());
    }

    @Test
    void amplificationRecipeStillRequiresASeed() {
        MaterialRef template = material("template");
        MaterialRef stone = material("stone");
        RecipeNode duplicate = recipe("duplicate_template", template, 2,
                ingredient(template, 1), ingredient(stone, 7));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                template, List.of(duplicate)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(stone, 49), List.of(ingredient(template, 8)), 20);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(Map.of(stone, 49L), result.remaining());
    }

    @Test
    void selfAmplifyingIntermediateScalesOtherInputsAcrossNodes() {
        MaterialRef template = material("template_with_cost");
        MaterialRef stone = material("template_cost_stone");
        MaterialRef artifact = material("template_artifact");
        RecipeNode duplicate = recipe("duplicate_template_with_cost", template, 2,
                ingredient(template, 1), ingredient(stone, 7));
        RecipeNode assemble = recipe("assemble_template_artifact", artifact, 1,
                ingredient(template, 8));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                template, List.of(duplicate), artifact, List.of(assemble)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(template, 1, stone, 49), List.of(ingredient(artifact, 1)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("duplicate_template_with_cost"), 1),
                new PureRecipePlanner.PlannedStep(id("duplicate_template_with_cost"), 2),
                new PureRecipePlanner.PlannedStep(id("duplicate_template_with_cost"), 4),
                new PureRecipePlanner.PlannedStep(id("assemble_template_artifact"), 1)),
                result.steps());
        assertTrue(result.remaining().isEmpty());
        assertEquals(0L, result.remaining().getOrDefault(stone, 0L));
    }

    @Test
    void selfAmplifyingMaterialCanFeedASiblingIntermediateAndItsNestedRecipe() {
        MaterialRef archaicBrick = material("archaic_brick");
        MaterialRef soulSand = material("soul_sand");
        MaterialRef clay = material("clay");
        MaterialRef copper = material("copper");
        MaterialRef copperPlate = material("copper_plate");
        MaterialRef archaicCircuit = material("archaic_circuit");
        MaterialRef intelligentApparatus = material("intelligent_apparatus");
        MaterialRef controllerMatrix = material("controller_matrix");

        RecipeNode makeBrick = recipe("embers_alchemy_archaic_brick",
                archaicBrick, 5,
                ingredient(archaicBrick, 1),
                ingredient(soulSand, 1),
                ingredient(clay, 2));
        RecipeNode makeCircuit = recipe("archaic_circuit",
                archaicCircuit, 1,
                ingredient(archaicBrick, 4),
                ingredient(copper, 2));
        RecipeNode makeApparatus = recipe("intelligent_apparatus",
                intelligentApparatus, 4,
                ingredient(archaicCircuit, 2),
                ingredient(copper, 2),
                ingredient(copperPlate, 1));
        RecipeNode makeController = recipe("controller_matrix",
                controllerMatrix, 1,
                ingredient(intelligentApparatus, 1),
                ingredient(archaicBrick, 3));

        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                archaicBrick, List.of(makeBrick),
                archaicCircuit, List.of(makeCircuit),
                intelligentApparatus, List.of(makeApparatus),
                controllerMatrix, List.of(makeController)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph,
                Map.of(archaicBrick, 1L, soulSand, 3L, clay, 6L,
                        copper, 8L, copperPlate, 1L),
                List.of(ingredient(controllerMatrix, 1)), 20);

        assertTrue(result.feasible(), result.toString());
    }

    @Test
    void sharedSelfAmplifyingChainReportsItsBootstrapMaterial() {
        MaterialRef archaicBrick = material("archaic_brick_bootstrap");
        MaterialRef soulSand = material("soul_sand_bootstrap");
        MaterialRef clay = material("clay_bootstrap");
        MaterialRef copper = material("copper_bootstrap");
        MaterialRef copperPlate = material("copper_plate_bootstrap");
        MaterialRef archaicCircuit = material("archaic_circuit_bootstrap");
        MaterialRef intelligentApparatus = material("intelligent_apparatus_bootstrap");
        MaterialRef controllerMatrix = material("controller_matrix_bootstrap");

        RecipeNode makeBrick = recipe("embers_alchemy_archaic_brick_bootstrap",
                archaicBrick, 5,
                ingredient(archaicBrick, 1),
                ingredient(soulSand, 1),
                ingredient(clay, 2));
        RecipeNode makeCircuit = recipe("archaic_circuit_bootstrap",
                archaicCircuit, 1,
                ingredient(archaicBrick, 4),
                ingredient(copper, 2));
        RecipeNode makeApparatus = recipe("intelligent_apparatus_bootstrap",
                intelligentApparatus, 4,
                ingredient(archaicCircuit, 2),
                ingredient(copper, 2),
                ingredient(copperPlate, 1));
        RecipeNode makeController = recipe("controller_matrix_bootstrap",
                controllerMatrix, 1,
                ingredient(intelligentApparatus, 1),
                ingredient(archaicBrick, 3));

        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                archaicBrick, List.of(makeBrick),
                archaicCircuit, List.of(makeCircuit),
                intelligentApparatus, List.of(makeApparatus),
                controllerMatrix, List.of(makeController)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph,
                Map.of(soulSand, 3L, clay, 6L, copper, 8L, copperPlate, 1L),
                List.of(ingredient(controllerMatrix, 1)), 20);

        assertFalse(result.feasible(), result.toString());
        assertTrue(result.missing().stream().anyMatch(ingredient ->
                ingredient.alternatives().contains(archaicBrick)), result.toString());
    }

    @Test
    void cycleTerminatesAndReportsCycle() {
        RecipeNode logFromPlank = recipe("log", LOG, 1, ingredient(PLANK, 1));
        RecipeNode plankFromLog = recipe("plank", PLANK, 1, ingredient(LOG, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                LOG, List.of(logFromPlank), PLANK, List.of(plankFromLog)));
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph, Map.of(),
                List.of(ingredient(LOG, 1)), 20);
        assertFalse(result.feasible());
        assertEquals(1, result.missing().size());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
    }

    @Test
    void reverseCycleReportsTheUnsatisfiedInputInsteadOfTheStockedInput() {
        MaterialRef target = material("reverse_target");
        MaterialRef stocked = material("reverse_stocked");
        MaterialRef missing = material("reverse_missing");
        RecipeNode forward = recipe("reverse_forward", target, 1, ingredient(stocked, 1), ingredient(missing, 1));
        RecipeNode reverse = recipe("reverse_blocked", missing, 1, ingredient(target, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                target, List.of(forward),
                stocked, List.of(recipe("reverse_stocked", stocked, 1, ingredient(target, 1))),
                missing, List.of(reverse)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(stocked, 1L), List.of(ingredient(target, 1)), 20);

        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
        assertNotNull(result.cycleTrace());
        assertEquals(missing, result.cycleTrace().blockedMaterial());
        assertEquals(List.of(target, missing, target), result.cycleTrace().materialChain());
        assertEquals(List.of(reverse.recipeId(), forward.recipeId()), result.cycleTrace().involvedRecipes());
    }

    @Test
    void dependencyCycleDoesNotIncludeTheRecipeThatOnlyConsumesItsOutput() {
        MaterialRef outer = material("outer");
        RecipeNode outerRecipe = recipe("outer", outer, 1, ingredient(LOG, 1));
        RecipeNode log = recipe("log", LOG, 1, ingredient(PLANK, 1));
        RecipeNode plank = recipe("plank", PLANK, 1, ingredient(STICK, 1));
        RecipeNode stick = recipe("stick", STICK, 1, ingredient(LOG, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                outer, List.of(outerRecipe), LOG, List.of(log), PLANK, List.of(plank), STICK, List.of(stick)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph, Map.of(),
                List.of(ingredient(outer, 1)), 20);

        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason(), result.toString());
        assertNotNull(result.cycleTrace());
        assertEquals(List.of(LOG, PLANK, STICK, LOG), result.cycleTrace().materialChain());
        assertEquals(List.of(stick.recipeId(), plank.recipeId(), log.recipeId()),
                result.cycleTrace().involvedRecipes());
    }

    @Test
    void terminalDecompressionLoopIsReportedAsCycle() {
        MaterialRef ingot = material("cycle_ingot");
        MaterialRef block = material("cycle_block");
        RecipeNode decompress = recipe("cycle_decompress", ingot, 1,
                ingredient(block, 1));
        RecipeNode compress = recipe("cycle_compress", block, 1,
                ingredient(ingot, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                ingot, List.of(decompress),
                block, List.of(compress)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(), List.of(ingredient(block, 1)), 20,
                256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(ingot));

        assertFalse(result.feasible(), result.toString());
        assertEquals(PureRecipePlanner.FailureReason.CYCLE, result.failureReason());
    }

    @Test
    void reverseConversionCannotConsumeAnAncestorWhenForwardChainExists() {
        MaterialRef nineX = material("acacia_log_9x");
        MaterialRef eightX = material("acacia_log_8x");
        MaterialRef sevenX = material("acacia_log_7x");
        RecipeNode nineFromEight = recipe("compress_9x", nineX, 1, ingredient(eightX, 9));
        RecipeNode eightFromNine = recipe("decompress_9x", eightX, 9, ingredient(nineX, 1));
        RecipeNode eightFromSeven = recipe("compress_8x", eightX, 1, ingredient(sevenX, 9));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                nineX, List.of(nineFromEight),
                eightX, List.of(eightFromNine, eightFromSeven)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(sevenX, 81), List.of(ingredient(nineX, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("compress_8x"), 9),
                new PureRecipePlanner.PlannedStep(id("compress_9x"), 1)), result.steps());
    }

    @Test
    void fullCompressionChainNeverReturnsToAnAncestorTier() {
        List<MaterialRef> tiers = new ArrayList<>();
        for (int tier = 1; tier <= 9; tier++) {
            tiers.add(material("full_chain_log_" + tier + "x"));
        }

        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int tier = 1; tier < tiers.size(); tier++) {
            MaterialRef lower = tiers.get(tier - 1);
            MaterialRef higher = tiers.get(tier);
            recipes.computeIfAbsent(higher, ignored -> new ArrayList<>()).add(
                    recipe("full_chain_compress_" + (tier + 1) + "x",
                            higher, 1, ingredient(lower, 9)));
            recipes.computeIfAbsent(lower, ignored -> new ArrayList<>()).add(
                    recipe("full_chain_decompress_" + (tier + 1) + "x",
                            lower, 9, ingredient(higher, 1)));
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes),
                Map.of(tiers.get(6), 81),
                List.of(ingredient(tiers.get(7), 9)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime,
                Set.of(tiers.get(8)));

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("full_chain_compress_8x"), 9)),
                result.steps());
    }

    @Test
    void plansRawDemandAboveIntegerMaxWithoutTruncatingStock() {
        MaterialRef raw = material("large_chain_raw");
        List<MaterialRef> tiers = new ArrayList<>();
        tiers.add(raw);
        for (int tier = 1; tier <= 9; tier++) {
            tiers.add(material("large_chain_log_" + tier + "x"));
        }

        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int tier = 1; tier < tiers.size(); tier++) {
            MaterialRef lower = tiers.get(tier - 1);
            MaterialRef higher = tiers.get(tier);
            recipes.computeIfAbsent(higher, ignored -> new ArrayList<>()).add(
                    recipe("large_chain_compress_" + tier + "x",
                            higher, 1, ingredient(lower, 9)));
            recipes.computeIfAbsent(lower, ignored -> new ArrayList<>()).add(
                    recipe("large_chain_decompress_" + tier + "x",
                            lower, 9, ingredient(higher, 1)));
        }

        long requested = 6L;
        long targetInput = requested * 9L;
        long rawDemand = requested * 387_420_489L;
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes),
                Map.of(raw, 3_000_000_000L),
                List.of(ingredient(tiers.get(8), targetInput)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime,
                Set.of(tiers.get(9)));

        assertTrue(result.feasible(), result.toString());
        assertTrue(rawDemand > Integer.MAX_VALUE);
        assertEquals(rawDemand,
                result.steps().stream()
                        .filter(step -> step.recipeId().equals(id("large_chain_compress_1x")))
                        .mapToLong(step -> step.batches() * 9L)
                        .sum());
        assertEquals(3_000_000_000L - rawDemand, result.remaining().getOrDefault(raw, 0L));
    }

    @Test
    void targetOutputIsAncestorDuringRecursiveResolution() {
        MaterialRef nineX = material("active_root_log_9x");
        MaterialRef eightX = material("active_root_log_8x");
        MaterialRef sevenX = material("active_root_log_7x");
        RecipeNode nineFromEight = recipe("active_root_compress_9x", nineX, 1,
                ingredient(eightX, 9));
        RecipeNode eightFromNine = recipe("active_root_decompress_9x", eightX, 9,
                ingredient(nineX, 1));
        RecipeNode eightFromSeven = recipe("active_root_compress_8x", eightX, 1,
                ingredient(sevenX, 9));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                nineX, List.of(nineFromEight),
                eightX, List.of(eightFromNine, eightFromSeven)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(), List.of(ingredient(eightX, 9)),
                20, 256, 256, Long.MAX_VALUE, System::nanoTime, Set.of(nineX));

        assertFalse(result.feasible());
        assertTrue(result.steps().stream().noneMatch(step ->
                step.recipeId().equals(id("active_root_decompress_9x"))), result.steps().toString());
    }

    @Test
    void partialStockCannotBootstrapAZeroGainReverseCycle() {
        MaterialRef nineX = material("partial_acacia_log_9x");
        MaterialRef eightX = material("partial_acacia_log_8x");
        RecipeNode nineFromEight = recipe("partial_compress_9x", nineX, 1, ingredient(eightX, 9));
        RecipeNode eightFromNine = recipe("partial_decompress_9x", eightX, 9, ingredient(nineX, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                nineX, List.of(nineFromEight),
                eightX, List.of(eightFromNine)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(nineX, 1), List.of(ingredient(nineX, 2)), 20);

        assertFalse(result.feasible());
        assertTrue(result.steps().stream().noneMatch(step ->
                step.recipeId().equals(id("partial_decompress_9x"))), result.steps().toString());
    }

    @Test
    void reportsAllIndependentMissingLeavesFromTheSelectedPlan() {
        MaterialRef iron = material("missing_iron");
        MaterialRef gold = material("missing_gold");
        MaterialRef artifact = material("missing_artifact");
        RecipeNode assemble = recipe("assemble_missing_artifact", artifact, 1,
                ingredient(iron, 2), ingredient(gold, 3), ingredient(iron, 4));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(artifact, List.of(assemble))),
                Map.of(), List.of(ingredient(artifact, 1)), 20);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(ingredient(iron, 6), ingredient(gold, 3)), result.missing());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("assemble_missing_artifact"), 1)), result.steps());
    }

    @Test
    void doesNotBlameStockedInputWhenLaterRootFails() {
        MaterialRef raw = material("available_upstream_stock");
        MaterialRef part = material("satisfied_upstream_part");
        MaterialRef missing = material("unavailable_later_root");
        RecipeNode makePart = recipe("make_satisfied_upstream_part", part, 1, ingredient(raw, 1));

        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(part, List.of(makePart))),
                Map.of(raw, 1_000L), List.of(ingredient(part, 1), ingredient(missing, 1)),
                64, 1024, 0, Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                PlanningPreferences.empty(), false);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(ingredient(missing, 1)), result.missing());
    }

    @Test
    void skipsUnavailableRecipeBeforeExploringIndependentStockChoices() {
        MaterialRef part = material("part_with_missing_terminal_input");
        MaterialRef missing = material("unavailable_terminal_input");
        Map<MaterialRef, Long> stock = new HashMap<>();
        List<IngredientRef> inputs = new ArrayList<>();
        for (int slot = 0; slot < 10; slot++) {
            MaterialRef first = material("stock_choice_" + slot + "_a");
            MaterialRef second = material("stock_choice_" + slot + "_b");
            stock.put(first, 64L);
            stock.put(second, 64L);
            inputs.add(new IngredientRef(List.of(first, second), 1));
        }
        inputs.add(ingredient(missing, 1));
        RecipeNode recipe = recipe("part_with_missing_terminal_input", part, 1,
                inputs.toArray(IngredientRef[]::new));

        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(part, List.of(recipe))),
                stock, List.of(ingredient(part, 1)), 64, 128, 0, Long.MAX_VALUE, System::nanoTime,
                Set.of(), Map.of(), PlanningPreferences.empty(), false);

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status(), result.toString());
        assertEquals(List.of(ingredient(missing, 1)), result.missing());
    }

    @Test
    void requiredLaterRootDoesNotRevisitEarlierStockChoices() {
        var part = material("later_part");
        var component = material("later_component");
        var missing = material("later_missing");
        List<IngredientRef> roots = new ArrayList<>();
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int slot = 0; slot < 16; slot++) {
            var first = material("earlier_" + slot + "_a");
            var second = material("earlier_" + slot + "_b");
            roots.add(new IngredientRef(List.of(first, second), 1));
            stock.put(first, 1L);
            stock.put(second, 1L);
        }
        roots.add(ingredient(part, 1));
        var graph = new ImmutableRecipeGraph(Map.of(
                part, List.of(recipe("later_part", part, 1, ingredient(component, 1))),
                component, List.of(recipe("later_component", component, 1, ingredient(missing, 1)))));

        var shortage = PureRecipePlanner.resolve(graph, stock, roots, 64, 512, 0);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, shortage.status());
        assertEquals(List.of(ingredient(missing, 1)), shortage.missing());
        assertNotNull(shortage.previewTrace());
        assertEquals(2, shortage.steps().size());
        assertTrue(shortage.expandedStates() < 32);
        assertEquals(0, shortage.backtracks());

        stock.put(missing, 1L);
        var restocked = PureRecipePlanner.resolve(graph, stock, roots, 64, 512, 0);
        assertTrue(restocked.feasible(), restocked.toString());
        assertEquals(2, restocked.steps().size());
    }

    @Test
    void unseededConversionAndCopyDoNotHideALaterRootShortage() {
        var base = material("seed_base");
        var seed = material("seed_catalyst");
        var ingot = material("seed_ingot");
        var block = material("seed_block");
        var coProduct = material("seed_coproduct");
        var locked = material("seed_missing");
        var a = material("seed_a");
        var b = material("seed_b");
        var copy = recipe("seed_copy", seed, 4, ingredient(seed, 1), ingredient(base, 1));
        var synthesize = recipe("seed_from_missing", seed, 1, ingredient(locked, 1));
        var makeIngot = recipe("seed_make_ingot", ingot, 1, ingredient(seed, 2));
        var pack = recipe("seed_pack", block, 1, ingredient(ingot, 9));
        var unpack = recipe("seed_unpack", ingot, 9, ingredient(block, 1));
        var graph = new ImmutableRecipeGraph(Map.of(seed, List.of(copy, synthesize),
                ingot, List.of(unpack, makeIngot), block, List.of(pack)));
        var roots = List.of(new IngredientRef(List.of(a, b), 1), ingredient(ingot, 2), ingredient(seed, 1));
        var stock = Map.of(base, 4L, a, 1L, b, 1L);

        var result = PureRecipePlanner.resolve(graph, stock, roots, 64, 1024, 0);

        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, result.failureReason());
        assertEquals(0, result.expandedStates());
        assertEquals(0, result.backtracks());
        assertNotNull(result.previewTrace());
        assertEquals(roots, result.previewTrace().rootSpecs());

        var seeded = new HashMap<>(stock);
        seeded.put(seed, 1L);
        var available = PureRecipePlanner.resolve(graph, seeded, roots, 64, 1024, 0);
        assertTrue(available.feasible(), available.toString());
        assertTrue(available.steps().stream().anyMatch(step -> step.recipeId().equals(copy.recipeId())));

        var byProductSource = recipe("seed_source", coProduct, 1, ingredient(base, 1))
                .withAdditionalGuaranteedOutputs(Map.of(seed, 1L));
        var buckets = new HashMap<>(graph.recipesByOutput());
        buckets.put(coProduct, List.of(byProductSource));
        var coProductGraph = new ImmutableRecipeGraph(buckets);
        var rootsWithCoProduct = new ArrayList<>(roots);
        rootsWithCoProduct.add(0, ingredient(coProduct, 1));
        assertNull(PureSupplyProof.findMissingRoot(
                coProductGraph, stock, rootsWithCoProduct, 1024, () -> {}));
    }

    @Test
    void seededConversionBoundaryDoesNotEnumerateEveryPartialBatch() {
        var vertical = material("boundary_vertical");
        var wood = material("boundary_wood");
        var strippedLog = material("boundary_stripped_log");
        var strippedWood = material("boundary_stripped_wood");
        var giantLog = material("boundary_giant_log");
        var driftwood = material("boundary_driftwood");
        var stairs = material("boundary_stairs");
        var cut = recipe("boundary_cut", PLANK, 4,
                new IngredientRef(List.of(LOG, wood, strippedLog, strippedWood), 1));
        var target = recipe("boundary_stairs", stairs, 4,
                ingredient(PLANK, 1), ingredient(PLANK, 1), ingredient(PLANK, 1),
                ingredient(PLANK, 1), ingredient(PLANK, 1), ingredient(PLANK, 1));
        var graph = new ImmutableRecipeGraph(Map.of(
                stairs, List.of(target),
                PLANK, List.of(recipe("boundary_giant", PLANK, 64, ingredient(giantLog, 1)),
                        recipe("boundary_revert", PLANK, 1, ingredient(vertical, 1)),
                        cut, recipe("boundary_drift", PLANK, 4, ingredient(driftwood, 1))),
                vertical, List.of(recipe("boundary_vertical", vertical, 3,
                        ingredient(PLANK, 1), ingredient(PLANK, 1), ingredient(PLANK, 1))),
                wood, List.of(recipe("boundary_wood", wood, 3,
                        ingredient(LOG, 1), ingredient(LOG, 1), ingredient(LOG, 1), ingredient(LOG, 1))),
                strippedWood, List.of(recipe("boundary_stripped", strippedWood, 3,
                        ingredient(strippedLog, 4)))));

        var shortage = AsyncPurePlanningService.resolveInScope(graph, Map.of(LOG, 2246L), target,
                1498, 4096, 65536, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, shortage.status(), shortage.toString());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS, shortage.failureReason());
        assertTrue(shortage.expandedStates() <= 16, shortage.toString());
        assertEquals(0, shortage.backtracks());
        assertEquals(Map.of(LOG, 2246L), shortage.remaining());
        assertEquals(List.of(cut.inputs().get(0)), shortage.missing());
        for (int batches : List.of(1497, 1498)) {
            long logs = (6L * batches + 3L) / 4L;
            var available = AsyncPurePlanningService.resolveInScope(graph, Map.of(LOG, logs), target,
                    batches, 4096, 65536, 8192, Long.MAX_VALUE, Map.of(), PlanningPreferences.empty());

            assertTrue(available.feasible(), available.toString());
            assertEquals(List.of(new PureRecipePlanner.PlannedStep(cut.recipeId(), logs)), available.steps());
            assertEquals(0L, available.remaining().getOrDefault(LOG, 0L));
            assertEquals(logs * 4L - batches * 6L, available.remaining().getOrDefault(PLANK, 0L));
            assertNotNull(available.materialFlow());
            long rootConsumption = available.materialFlow().events().stream()
                    .filter(PureRecipePlanner.MaterialUse.class::isInstance)
                    .map(PureRecipePlanner.MaterialUse.class::cast)
                    .filter(use -> use.consumer() < 0)
                    .mapToLong(use -> use.materials().getOrDefault(PLANK, 0L)).sum();
            assertEquals(batches * 6L, rootConsumption);
        }
    }

    @Test
    void quantityProofIncludesAllProducerVariantsAndGuaranteedCoProducts() {
        var alternate = material("quantity_alternate");
        var side = material("quantity_side");
        var primary = recipe("quantity_primary", PLANK, 4, ingredient(LOG, 1));
        var unpack = recipe("quantity_unpack", PLANK, 3, ingredient(STICK, 1));
        var pack = recipe("quantity_pack", STICK, 1, ingredient(PLANK, 3));
        var roots = List.of(ingredient(PLANK, 9));
        var stock = Map.of(LOG, 2L, alternate, 1L);
        var base = new ImmutableRecipeGraph(Map.of(PLANK, List.of(primary, unpack), STICK, List.of(pack)));
        assertEquals(roots.get(0),
                PureSupplyProof.findQuantityShortage(base, stock, roots, 4096, () -> {}));

        var extra = recipe("quantity_extra", PLANK, 1, ingredient(alternate, 1));
        var external = new ImmutableRecipeGraph(Map.of(
                PLANK, List.of(primary, unpack, extra), STICK, List.of(pack)));
        assertNull(PureSupplyProof.findQuantityShortage(external, stock, roots, 4096, () -> {}));
        assertTrue(PureRecipePlanner.resolve(external, stock, roots, 64, 4096).feasible());

        var coProduct = recipe("quantity_side", side, 1, ingredient(alternate, 1))
                .withAdditionalGuaranteedOutputs(Map.of(PLANK, 1L));
        var withSide = new ImmutableRecipeGraph(Map.of(
                PLANK, List.of(primary, unpack), STICK, List.of(pack), side, List.of(coProduct)));
        var sideRoots = List.of(ingredient(side, 1), roots.get(0));
        assertNull(PureSupplyProof.findQuantityShortage(withSide, stock, sideRoots, 4096, () -> {}));
        assertTrue(PureRecipePlanner.resolve(withSide, stock, sideRoots, 64, 4096).feasible());
    }

    @Test
    void quantityProofFallsBackForGrowthFreeProductionAndReturnedInputs() {
        var root = ingredient(PLANK, 8);
        var copy = recipe("quantity_copy", PLANK, 2, ingredient(PLANK, 1));
        var growing = new ImmutableRecipeGraph(Map.of(PLANK, List.of(copy)));
        assertNull(PureSupplyProof.findQuantityShortage(growing, Map.of(PLANK, 1L), List.of(root), 4096, () -> {}));
        assertTrue(PureRecipePlanner.resolve(growing, Map.of(PLANK, 1L), List.of(root), 64, 4096).feasible());

        var free = recipe("quantity_free", PLANK, 1, catalyst(LOG, 1));
        var freeGraph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(free)));
        assertNull(PureSupplyProof.findQuantityShortage(freeGraph,
                Map.of(LOG, 1L, PLANK, 1L), List.of(root), 4096, () -> {}));

        var returnPlank = ingredient(LOG, 1).withTransition(
                new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(PLANK, 8)),
                DemandRole.CONSUMED);
        var returned = recipe("quantity_returned", STICK, 1, returnPlank);
        var returnedGraph = new ImmutableRecipeGraph(Map.of(STICK, List.of(returned)));
        var stock = Map.of(LOG, 1L, PLANK, 1L);
        var roots = List.of(ingredient(STICK, 1), root);
        assertNull(PureSupplyProof.findQuantityShortage(returnedGraph, stock, roots, 4096, () -> {}));
        assertTrue(PureRecipePlanner.resolve(returnedGraph, stock, roots, 64, 4096).feasible());
        assertNull(PureSupplyProof.findQuantityShortage(returnedGraph, stock, List.of(returnPlank, root),
                4096, () -> {}));
    }

    @Test
    void quantityProofKeepsNbtOptimisticKindsSeparateAndArithmeticExact() {
        var tagged = new MaterialRef(LOG.resourceId(), "{grade:1}");
        var otherTag = new MaterialRef(LOG.resourceId(), "{grade:2}");
        var fluid = MaterialRef.fluid(LOG.resourceId());
        var cut = recipe("quantity_kind", PLANK, 4, ingredient(tagged, 1));
        var graph = new ImmutableRecipeGraph(Map.of(PLANK, List.of(cut)));
        var root = ingredient(PLANK, 9);
        assertEquals(root, PureSupplyProof.findQuantityShortage(graph,
                Map.of(tagged, 2L, fluid, Long.MAX_VALUE), List.of(root), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(graph,
                Map.of(tagged, 2L, otherTag, 1L), List.of(root), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(graph,
                Map.of(tagged, Long.MAX_VALUE), List.of(ingredient(PLANK, Long.MAX_VALUE)), 4096, () -> {}));
        assertNull(PureSupplyProof.findQuantityShortage(graph,
                Map.of(tagged, 2L), List.of(root), 1, () -> {}));
        assertThrows(CancellationException.class, () -> PureSupplyProof.findQuantityShortage(
                graph, Map.of(tagged, 2L), List.of(root), 4096, () -> { throw new CancellationException(); }));
    }

    @Test
    void rootSupplyProofAllowsGuaranteedAndTransitionOutputsFromAnotherRoot() {
        var source = material("root_supply_source");
        var product = material("root_supply_product");
        var byproduct = material("root_supply_byproduct");
        var remainder = new MaterialRef(id("root_supply_remainder"), "{state:1}");
        var input = ingredient(source, 1).withTransition(
                new FrozenInputTransition.Replace(new FrozenInputTransition.Remainder(remainder, 1)),
                DemandRole.CONSUMED);
        var producer = new RecipeNode(id("root_supply_producer"), product, 1, List.of(input),
                "crafting", id("crafting"), List.of(), false, false,
                Map.of(product, 1L, byproduct, 1L));
        var graph = new ImmutableRecipeGraph(Map.of(product, List.of(producer)));
        var roots = List.of(ingredient(product, 1), ingredient(byproduct, 1), ingredient(remainder, 1));
        var result = PureRecipePlanner.resolve(graph, Map.of(source, 1L), roots, 64, 512);

        assertTrue(result.feasible(), result.toString());
        assertEquals(1, result.steps().size());
    }

    @Test
    void backtracksAcrossEarlierRootWhenItsFirstRecipeConsumesLaterMaterial() {
        MaterialRef ore = material("ore");
        MaterialRef fuel = material("fuel");
        MaterialRef gear = material("gear");
        RecipeNode gearFromFuel = recipe("gear_from_fuel", gear, 1, ingredient(fuel, 1));
        RecipeNode gearFromOre = recipe("gear_from_ore", gear, 1, ingredient(ore, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                gear, List.of(gearFromFuel, gearFromOre)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(ore, 1, fuel, 1),
                List.of(ingredient(gear, 1), ingredient(fuel, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("gear_from_ore"), 1)),
                result.steps());
        assertTrue(result.backtracks() > 0);
    }

    @Test
    void equalCoveragePrefersRecipeWithFewerIndependentInputGroups() {
        MaterialRef target = material("simple_route_target");
        MaterialRef simpleInput = material("simple_route_input");
        MaterialRef simpleSeed = material("simple_route_seed");
        MaterialRef blockedA = material("complex_route_a");
        MaterialRef blockedB = material("complex_route_b");
        MaterialRef complexSeedA = material("complex_route_seed_a");
        MaterialRef complexSeedB = material("complex_route_seed_b");
        RecipeNode complex = recipe("a_complex_route", target, 1,
                ingredient(blockedA, 4), ingredient(blockedB, 4));
        RecipeNode simple = recipe("z_simple_route", target, 1,
                ingredient(simpleInput, 8));
        RecipeNode makeSimple = recipe("make_simple_input", simpleInput, 8,
                ingredient(simpleSeed, 1));
        RecipeNode makeComplexA = recipe("make_complex_a", blockedA, 4,
                ingredient(complexSeedA, 1));
        RecipeNode makeComplexB = recipe("make_complex_b", blockedB, 4,
                ingredient(complexSeedB, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        target, List.of(complex, simple),
                        simpleInput, List.of(makeSimple),
                        blockedA, List.of(makeComplexA),
                        blockedB, List.of(makeComplexB))),
                Map.of(simpleSeed, 1, complexSeedA, 1, complexSeedB, 1),
                List.of(ingredient(target, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("make_simple_input"), 1),
                new PureRecipePlanner.PlannedStep(id("z_simple_route"), 1)), result.steps());
        assertEquals(0, result.backtracks());
    }

    @Test
    void wideStockedAlternativesKeepDependencyRankingWithinTheWorkBudget() {
        MaterialRef target = material("wide_stocked_target");
        List<IngredientRef> inputs = new ArrayList<>();
        Map<MaterialRef, Long> stock = new LinkedHashMap<>();
        for (int group = 0; group < 4; group++) {
            List<MaterialRef> alternatives = new ArrayList<>();
            for (int variant = 0; variant < 32; variant++) {
                MaterialRef material = new MaterialRef(id("wide_stocked_input_" + group),
                        "{variant:" + variant + "}");
                alternatives.add(material);
                stock.put(material, 1L);
            }
            inputs.add(new IngredientRef(alternatives, 1L, NbtMatchMode.ANY));
        }
        List<RecipeNode> producers = new ArrayList<>();
        for (int i = 0; i < 128; i++) {
            producers.add(new RecipeNode(id("wide_stocked_" + i), target, 1L, inputs));
        }
        AtomicLong work = new AtomicLong();

        // 用确定性预算计数防止排序恢复为逐 NBT 替代项构建完整选材索引。
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, producers)), stock,
                List.of(ingredient(target, 1)), 20, 65536, 8192,
                5_000L, work::incrementAndGet);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("wide_stocked_0"), 1)), result.steps());
        assertEquals(7, result.expandedStates());
        assertEquals(124L, result.remaining().values().stream().mapToLong(Long::longValue).sum());
    }

    @Test
    void dependencyRankingKeepsItemAndFluidStockSeparateForTheSameId() {
        MaterialRef target = material("stock_kind_target");
        MaterialRef sharedItem = material("stock_kind_shared");
        MaterialRef sharedFluid = MaterialRef.fluid(sharedItem.resourceId());
        MaterialRef fluidSeed = MaterialRef.fluid(id("stock_kind_seed"));
        MaterialRef fluidIntermediate = MaterialRef.fluid(id("stock_kind_fluid_intermediate"));
        MaterialRef stockedSeed = material("stock_kind_item_seed");
        MaterialRef unstockedItem = material("stock_kind_intermediate");
        RecipeNode fluidIntermediateProducer = recipe("make_stock_kind_fluid_intermediate",
                fluidIntermediate, 1, ingredient(fluidSeed, 1));
        RecipeNode fluidProducer = recipe("make_stock_kind_fluid", sharedFluid, 1,
                ingredient(fluidIntermediate, 1));
        RecipeNode itemProducer = recipe("make_stock_kind_item", unstockedItem, 1,
                ingredient(stockedSeed, 1));
        RecipeNode fluidRoute = recipe("a_stock_kind_fluid_route", target, 1,
                ingredient(sharedFluid, 1));
        RecipeNode itemRoute = recipe("z_stock_kind_item_route", target, 1,
                ingredient(unstockedItem, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                target, List.of(fluidRoute, itemRoute),
                fluidIntermediate, List.of(fluidIntermediateProducer),
                sharedFluid, List.of(fluidProducer),
                unstockedItem, List.of(itemProducer)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(sharedItem, 1, fluidSeed, 1, stockedSeed, 1),
                List.of(ingredient(target, 1)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(itemProducer.recipeId(), 1),
                new PureRecipePlanner.PlannedStep(itemRoute.recipeId(), 1)), result.steps());
        assertEquals(Map.of(sharedItem, 1L, fluidSeed, 1L), result.remaining());
    }

    @Test
    void uniqueDirectStockSkipsWideReachabilityWithoutChangingThePlan() {
        var target = new MaterialRef(id("wide_direct"), "{grade:1}");
        var producers = new ArrayList<RecipeNode>();
        for (int i = 0; i < 128; i++) {
            producers.add(recipe("empty_" + i, target, 1, ingredient(material("absent_" + i), 1)));
        }
        producers.add(recipe("stocked_last", target, 1, ingredient(LOG, 1)));
        var graph = new ImmutableRecipeGraph(Map.of(target, producers));
        var roots = List.of(ingredient(target, 8));
        var stock = Map.of(LOG, 8);
        var baselineClock = new AtomicLong();
        var directClock = new AtomicLong();
        var baseline = directOrder(graph, stock, roots, baselineClock, false);
        var direct = directOrder(graph, stock, roots, directClock, true);
        assertEquals(PureRecipePlanner.Status.SUCCESS, baseline.status());
        assertEquals(baseline, direct);
        assertTrue(directClock.get() < baselineClock.get(),
                () -> "预算检查次数：原搜索=" + baselineClock.get() + "，现货优先=" + directClock.get());
    }

    @Test
    void directStockFallsBackInTheSameFrameWhenASiblingNeedsItsInput() {
        var target = new MaterialRef(id("wide_shared"), "{grade:1}");
        var intermediate = material("unstocked_intermediate");
        var direct = recipe("shared", target, 1, ingredient(LOG, 1));
        var alternative = recipe("recursive", target, 1, ingredient(intermediate, 1));
        var upstream = recipe("upstream", intermediate, 1, ingredient(PLANK, 1));
        var producers = new ArrayList<>(List.of(direct));
        for (int i = 0; i < 6; i++) {
            producers.add(recipe("empty_" + i, target, 1, ingredient(material("absent_" + i), 1)));
        }
        producers.add(alternative);
        var graph = new ImmutableRecipeGraph(Map.of(target, producers, intermediate, List.of(upstream)));
        var roots = List.of(ingredient(target, 1),
                new IngredientRef(List.of(LOG, STICK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false));
        var stock = Map.of(LOG, 1, PLANK, 1);
        var baseline = directOrder(graph, stock, roots, new AtomicLong(), false);
        var result = directOrder(graph, stock, roots, new AtomicLong(), true);
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertTrue(result.backtracks() > 0);
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(upstream.recipeId(), 1),
                new PureRecipePlanner.PlannedStep(alternative.recipeId(), 1)), result.steps());
        assertEquals(baseline, result);
    }

    private static PureRecipePlanner.Result directOrder(ImmutableRecipeGraph graph,
                                                        Map<MaterialRef, Integer> stock, List<IngredientRef> roots,
                                                        AtomicLong work, boolean directStockFirst) {
        // 非无限截止值才会读取时钟；这里统计检查次数，不依赖测试机运行速度。
        return PureRecipePlanner.resolve(graph, stock, roots, 20, 4096, 256, Long.MAX_VALUE - 1,
                work::incrementAndGet, Set.of(), Map.of(), PlanningPreferences.empty(), false, false, directStockFirst);
    }

    @Test
    void wholeOrderStockRankingAvoidsTryingASingleBatchSeedFirst() {
        MaterialRef target = new MaterialRef(id("stock_rank_target"), "{grade:1}");
        RecipeNode scarce = recipe("a_scarce", target, 4, ingredient(LOG, 1), ingredient(LOG, 1));
        RecipeNode stocked = recipe("z_stocked", target, 4, ingredient(PLANK, 2), catalyst(STICK, 1));
        List<IngredientRef> roots = List.of(ingredient(target, 65));
        Map<MaterialRef, Integer> stock = Map.of(target, 1, LOG, 2, PLANK, 32, STICK, 1);
        for (List<RecipeNode> order : List.of(List.of(scarce, stocked), List.of(stocked, scarce))) {
            ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(target, order));
            var baseline = rankOrder(graph, stock, roots, false);
            var ranked = rankOrder(graph, stock, roots, true);
            assertEquals(PureRecipePlanner.Status.SUCCESS, baseline.status());
            assertEquals(baseline.steps(), ranked.steps());
            assertEquals(List.of(new PureRecipePlanner.PlannedStep(stocked.recipeId(), 16)), ranked.steps());
            assertEquals(1L, ranked.remaining().get(STICK));
            assertTrue(ranked.expandedStates() < baseline.expandedStates(),
                    () -> "旧排序=" + baseline.expandedStates() + "，整单排序=" + ranked.expandedStates());
        }
    }

    @Test
    void wholeOrderStockRankingCanRollBackAfterAnUnreservedSiblingFails() {
        MaterialRef target = new MaterialRef(id("stock_rank_rollback"), "{grade:1}");
        RecipeNode first = recipe("z_shared", target, 1, ingredient(LOG, 1));
        RecipeNode second = recipe("a_independent", target, 1, ingredientAny(PLANK));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(target, List.of(first, second)));
        List<IngredientRef> roots = List.of(ingredient(target, 8),
                new IngredientRef(List.of(LOG, STICK), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false));
        var stock = Map.of(LOG, 8, PLANK, 8);
        var baseline = rankOrder(graph, stock, roots, false);
        var result = rankOrder(graph, stock, roots, true);
        assertEquals(PureRecipePlanner.Status.SUCCESS, baseline.status());
        assertEquals(0, baseline.backtracks());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(second.recipeId(), 8)), result.steps());
        assertEquals(7L, result.remaining().get(LOG));
        assertEquals(baseline.materialFlow(), result.materialFlow());
        assertTrue(result.backtracks() > 0);

        var limited = PureRecipePlanner.resolve(graph, stock, roots, 20, baseline.expandedStates(), 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), false, true);
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, limited.status());
        assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, limited.feasibility());
        assertTrue(limited.steps().isEmpty());
    }

    @Test
    void wholeOrderStockRankingCannotOverrideALockOrExclusion() {
        MaterialRef target = new MaterialRef(id("stock_rank_lock"), "{grade:1}");
        RecipeNode scarce = recipe("a_scarce", target, 1, ingredient(LOG, 1));
        RecipeNode stocked = recipe("z_stocked", target, 1, ingredient(PLANK, 1));
        var graph = new ImmutableRecipeGraph(Map.of(target, List.of(scarce, stocked)));
        var stock = Map.of(LOG, 1, PLANK, 8);
        var roots = List.of(ingredient(target, 8));
        var forced = PureRecipePlanner.resolve(graph, stock, roots, 20, 4096, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(),
                Map.of(PlanningPreferences.preferenceKey(target), scarce.recipeId()),
                PlanningPreferences.empty(), false, true);
        var excluded = PureRecipePlanner.resolve(graph, stock, roots, 20, 4096, 256,
                Long.MAX_VALUE, System::nanoTime, Set.of(), Map.of(),
                new PlanningPreferences(Map.of(), Map.of(), Set.of(stocked.recipeId())), false, true);
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, forced.status());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, excluded.status());
    }

    @Test
    void wholeOrderStockRankingDeductsExactSiblingReservations() {
        MaterialRef target = new MaterialRef(id("reserved_target"), "{grade:1}");
        RecipeNode shared = recipe("a_reserved", target, 1, ingredient(LOG, 1));
        RecipeNode independent = recipe("z_unreserved", target, 1, ingredient(PLANK, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(target, List.of(shared, independent)));
        List<IngredientRef> roots = List.of(ingredient(target, 8), ingredient(LOG, 1));
        var stock = Map.of(LOG, 8, PLANK, 8);
        var baseline = rankOrder(graph, stock, roots, false);
        var ranked = rankOrder(graph, stock, roots, true);
        assertEquals(PureRecipePlanner.Status.SUCCESS, ranked.status());
        assertEquals(baseline.steps(), ranked.steps());
        assertTrue(baseline.backtracks() > 0);
        assertEquals(0, ranked.backtracks());
    }

    private static PureRecipePlanner.Result rankOrder(ImmutableRecipeGraph graph,
                                                       Map<MaterialRef, Integer> stock,
                                                       List<IngredientRef> roots, boolean enabled) {
        return PureRecipePlanner.resolve(graph, stock, roots, 20, 4096, 256, Long.MAX_VALUE,
                System::nanoTime, Set.of(), Map.of(), PlanningPreferences.empty(), true, enabled);
    }

    @Test
    void equalScoredCandidatesUseRecipeIdAsStableFinalTieBreaker() {
        MaterialRef target = material("stable_tie_target");
        MaterialRef input = material("stable_tie_input");
        RecipeNode laterId = recipe("tie_b", target, 1, ingredient(input, 1));
        RecipeNode earlierId = recipe("tie_a", target, 1, ingredient(input, 1));

        PureRecipePlanner.Result first = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(laterId, earlierId))),
                Map.of(input, 1), List.of(ingredient(target, 1)), 20);
        PureRecipePlanner.Result reversed = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(earlierId, laterId))),
                Map.of(input, 1), List.of(ingredient(target, 1)), 20);

        List<PureRecipePlanner.PlannedStep> expected =
                List.of(new PureRecipePlanner.PlannedStep(id("tie_a"), 1));
        assertEquals(expected, first.steps());
        assertEquals(expected, reversed.steps());
    }

    @Test
    void backtracksAcrossStockedIngredientAlternatives() {
        MaterialRef copper = material("copper");
        MaterialRef tin = material("tin");
        IngredientRef eitherMetal = new IngredientRef(List.of(copper, tin), 1);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), Map.of(copper, 1, tin, 1),
                List.of(eitherMetal, ingredient(copper, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(0, result.remaining().size());
        assertTrue(result.backtracks() > 0);
    }

    @Test
    void stockedFallbackVariantIsUsedWithoutCraftingPreferredVariant() {
        MaterialRef whiteWool = minecraftMaterial("white_wool");
        MaterialRef greenWool = minecraftMaterial("green_wool");
        MaterialRef string = minecraftMaterial("string");
        IngredientRef anyWool = new IngredientRef(List.of(whiteWool, greenWool), 1);
        RecipeNode makeWhite = recipe("make_white_wool", whiteWool, 1,
                ingredient(string, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(whiteWool, List.of(makeWhite))),
                Map.of(greenWool, 1, string, 1), List.of(anyWool), 20);

        assertTrue(result.feasible(), result.toString());
        assertTrue(result.steps().isEmpty());
        assertEquals(1L, result.remaining().get(string));
    }

    @Test
    void preferredVariantIsProducedFirstOnlyAfterAcceptedStockRunsOut() {
        MaterialRef whiteWool = minecraftMaterial("white_wool");
        MaterialRef greenWool = minecraftMaterial("green_wool");
        MaterialRef string = minecraftMaterial("string");
        MaterialRef dye = material("green_dye");
        IngredientRef anyWool = new IngredientRef(List.of(greenWool, whiteWool), 1);
        RecipeNode makeGreen = recipe("make_green_wool", greenWool, 1,
                ingredient(dye, 1));
        RecipeNode makeWhite = recipe("make_white_wool", whiteWool, 1,
                ingredient(string, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        greenWool, List.of(makeGreen), whiteWool, List.of(makeWhite))),
                Map.of(string, 1, dye, 1), List.of(anyWool), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("make_white_wool"), 1)), result.steps());
        assertEquals(1L, result.remaining().get(dye));
    }

    @Test
    void impossiblePreferredVariantFallsBackToAnotherProductiveVariant() {
        MaterialRef whiteWool = minecraftMaterial("white_wool");
        MaterialRef greenWool = minecraftMaterial("green_wool");
        MaterialRef missing = material("missing_white_input");
        MaterialRef dye = material("available_green_input");
        IngredientRef anyWool = new IngredientRef(List.of(whiteWool, greenWool), 1);
        RecipeNode makeWhite = recipe("blocked_white_wool", whiteWool, 1,
                ingredient(missing, 1));
        RecipeNode makeGreen = recipe("make_green_wool", greenWool, 1,
                ingredient(dye, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        whiteWool, List.of(makeWhite), greenWool, List.of(makeGreen))),
                Map.of(dye, 1), List.of(anyWool), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("make_green_wool"), 1)), result.steps());
    }

    @Test
    void preferredVariantDoesNotAuthorizeAZeroGainRecoloringChain() {
        MaterialRef whiteWool = minecraftMaterial("white_wool");
        MaterialRef greenWool = minecraftMaterial("green_wool");
        MaterialRef redWool = minecraftMaterial("red_wool");
        MaterialRef purpleWool = minecraftMaterial("purple_wool");
        IngredientRef anyWool = new IngredientRef(
                List.of(whiteWool, greenWool, redWool, purpleWool), 2);
        RecipeNode greenToRed = recipe("green_to_red", redWool, 1,
                ingredient(greenWool, 1));
        RecipeNode redToPurple = recipe("red_to_purple", purpleWool, 1,
                ingredient(redWool, 1));
        RecipeNode purpleToWhite = recipe("purple_to_white", whiteWool, 1,
                ingredient(purpleWool, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(
                        redWool, List.of(greenToRed),
                        purpleWool, List.of(redToPurple),
                        whiteWool, List.of(purpleToWhite))),
                Map.of(greenWool, 1), List.of(anyWool), 20);

        assertFalse(result.feasible());
        assertTrue(result.steps().isEmpty(), result.toString());
    }

    @Test
    void aggregatesTagVariantsWhilePreservingLaterExactDemand() {
        MaterialRef whiteWool = material("white_wool");
        MaterialRef blackWool = material("black_wool");
        IngredientRef anyWool = new IngredientRef(List.of(whiteWool, blackWool), 6);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), Map.of(whiteWool, 4, blackWool, 4),
                List.of(anyWool, ingredient(whiteWool, 2)), 20);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void producesOnlyTheUnreservedShortfallForAnyModeTagDemand() {
        MaterialRef whiteWool = minecraftMaterial("white_wool");
        MaterialRef greenWool = minecraftMaterial("green_wool");
        MaterialRef dye = material("spare_green_dye");
        IngredientRef anyWool = new IngredientRef(List.of(whiteWool, greenWool), 2,
                NbtMatchMode.ANY, DemandRole.CONSUMED);
        RecipeNode makeGreen = recipe("make_reserved_green_wool", greenWool, 1,
                ingredient(dye, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(greenWool, List.of(makeGreen))),
                Map.of(whiteWool, 2, greenWool, 1, dye, 1),
                List.of(anyWool, ingredient(whiteWool, 2)), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("make_reserved_green_wool"), 1)), result.steps());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void largeTagUsesAggregateStockWithoutRecipeSearch() {
        List<MaterialRef> fuels = new ArrayList<>();
        Map<MaterialRef, Integer> stock = new LinkedHashMap<>();
        for (int i = 0; i < 128; i++) {
            MaterialRef fuel = material("fuel_" + i);
            fuels.add(fuel);
            stock.put(fuel, 1);
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), stock,
                List.of(new IngredientRef(fuels, 96)), 20);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertTrue(result.expandedStates() <= 2);
    }

    @Test
    void mergesRepeatedEquivalentDemandsBeforeSearching() {
        MaterialRef token = material("token");

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), Map.of(token, 9),
                List.of(ingredient(token, 1), ingredient(token, 3), ingredient(token, 5)), 20);

        assertTrue(result.feasible());
        assertEquals(2, result.expandedStates());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void stockedTagVariantIsExpandedBeforeAbsentVariants() {
        MaterialRef plank = material("oak_plank");
        MaterialRef oakChest = material("oak_chest");
        List<MaterialRef> chestVariants = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int i = 0; i < 32; i++) {
            MaterialRef variant = material("absent_chest_" + i);
            MaterialRef missing = material("missing_input_" + i);
            chestVariants.add(variant);
            recipes.put(variant, List.of(recipe("absent_chest_" + i, variant, 1,
                    ingredient(missing, 1))));
        }
        chestVariants.add(oakChest);
        recipes.put(oakChest, List.of(recipe("oak_chest", oakChest, 1,
                ingredient(plank, 1))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(oakChest, 1, plank, 7),
                List.of(new IngredientRef(chestVariants, 8)), 20, 6);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("oak_chest"), 7)),
                result.steps());
    }

    @Test
    void prefabStyleCompressedTagSkipsUnseededVariants() {
        MaterialRef dirt = material("dirt");
        MaterialRef compressedDirt = material("compressed_dirt");
        MaterialRef prefabDoubleDirt = material("prefab_double_compressed_dirt");
        List<MaterialRef> doubleDirtVariants = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();

        for (int i = 0; i < 96; i++) {
            MaterialRef deadVariant = material("dead_double_dirt_" + i);
            MaterialRef missingCompressedVariant = material("missing_compressed_dirt_" + i);
            doubleDirtVariants.add(deadVariant);
            recipes.put(deadVariant, List.of(recipe("dead_double_dirt_" + i,
                    deadVariant, 1, ingredient(missingCompressedVariant, 9))));
        }
        doubleDirtVariants.add(prefabDoubleDirt);
        recipes.put(compressedDirt, List.of(recipe("compress_dirt", compressedDirt, 1,
                ingredient(dirt, 9))));
        recipes.put(prefabDoubleDirt, List.of(recipe("double_compress_dirt",
                prefabDoubleDirt, 1, ingredient(compressedDirt, 9))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(dirt, 243),
                List.of(new IngredientRef(doubleDirtVariants, 3)),
                20, 20);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("compress_dirt"), 27),
                new PureRecipePlanner.PlannedStep(id("double_compress_dirt"), 3)),
                result.steps());
        assertTrue(result.expandedStates() < 20);
    }

    @Test
    void prefabTimberChainDoesNotPrewalkEveryLogVariantRecipe() {
        List<MaterialRef> logs = new ArrayList<>();
        Map<MaterialRef, Integer> stock = new LinkedHashMap<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int species = 0; species < 67; species++) {
            MaterialRef log = material("log_species_" + species);
            logs.add(log);
            stock.put(log, species == 66 ? 3 : 11); // 66 * 11 + 3 = 729 logs

            MaterialRef previous = material("dead_log_input_" + species + "_0");
            recipes.put(log, List.of(recipe("dead_log_recipe_" + species, log, 1,
                    ingredient(previous, 1))));
            for (int depth = 1; depth < 128; depth++) {
                MaterialRef next = material("dead_log_input_" + species + "_" + depth);
                recipes.put(previous, List.of(recipe(
                        "dead_log_chain_" + species + "_" + depth,
                        previous, 1, ingredient(next, 1))));
                previous = next;
            }
        }

        MaterialRef bundle = material("bundle_of_timber");
        MaterialRef heap = material("heap_of_timber");
        MaterialRef ton = material("ton_of_timber");
        recipes.put(bundle, List.of(recipe("bundle_of_timber", bundle, 1,
                new IngredientRef(logs, 9))));
        recipes.put(heap, List.of(recipe("heap_of_timber", heap, 1,
                ingredient(bundle, 9))));
        recipes.put(ton, List.of(recipe("ton_of_timber", ton, 1,
                ingredient(heap, 9))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), stock, List.of(ingredient(ton, 1)),
                20, 1_000, 1_000, System.nanoTime() + 200_000_000L);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("bundle_of_timber"), 81),
                new PureRecipePlanner.PlannedStep(id("heap_of_timber"), 9),
                new PureRecipePlanner.PlannedStep(id("ton_of_timber"), 1)), result.steps());
        // 编译边界也计入工作量，但不能预遍历每个原木变体的生产链。
        assertTrue(result.expandedStates() < logs.size(), result.toString());
    }

    @Test
    void missingPrefabLogsStillReturnTheSelectedCompressionTrace() {
        List<MaterialRef> logs = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int species = 0; species < 67; species++) {
            logs.add(material("missing_log_" + species));
        }
        MaterialRef bundle = material("missing_bundle");
        MaterialRef heap = material("missing_heap");
        MaterialRef ton = material("missing_ton");
        recipes.put(bundle, List.of(recipe("missing_bundle", bundle, 1,
                new IngredientRef(logs, 9))));
        recipes.put(heap, List.of(recipe("missing_heap", heap, 1,
                ingredient(bundle, 9))));
        recipes.put(ton, List.of(recipe("missing_ton", ton, 1,
                ingredient(heap, 9))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(), List.of(ingredient(ton, 1)),
                20, 2_000, 1_000, System.nanoTime() + 200_000_000L);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(logs, result.missing().get(0).alternatives());
        assertEquals(729, result.missing().get(0).count());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("missing_bundle"), 81),
                new PureRecipePlanner.PlannedStep(id("missing_heap"), 9),
                new PureRecipePlanner.PlannedStep(id("missing_ton"), 1)), result.steps());
    }

    @Test
    void partialBroadWoodStockRejectsCrossVariantConversionRingWithinBudget() {
        List<MaterialRef> logs = new ArrayList<>();
        List<MaterialRef> boards = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int species = 0; species < 67; species++) {
            logs.add(material("ring_log_" + species));
            boards.add(material("ring_board_" + species));
        }
        for (int species = 0; species < logs.size(); species++) {
            MaterialRef log = logs.get(species);
            MaterialRef board = boards.get(species);
            MaterialRef nextLog = logs.get((species + 1) % logs.size());
            recipes.put(log, List.of(recipe("ring_log_" + species, log, 1,
                    ingredient(board, 1))));
            recipes.put(board, List.of(recipe("ring_board_" + species, board, 1,
                    ingredient(nextLog, 1))));
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(logs.get(0), 1),
                List.of(new IngredientRef(logs, 2)), 20, 20_000, 4_000,
                System.nanoTime() + 200_000_000L);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertTrue(result.expandedStates() < 1_000);
    }

    @Test
    void partialPrefabWoodStockRejectsDeepUnseededVariantsWithinBudget() {
        List<MaterialRef> logs = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int species = 0; species < 67; species++) {
            MaterialRef log = material("partial_log_" + species);
            logs.add(log);
            MaterialRef input = material("partial_input_" + species + "_0");
            recipes.put(log, List.of(recipe("partial_log_recipe_" + species, log, 1,
                    ingredient(input, 1))));
            for (int depth = 1; depth < 128; depth++) {
                MaterialRef next = material("partial_input_" + species + "_" + depth);
                recipes.put(input, List.of(recipe(
                        "partial_chain_" + species + "_" + depth,
                        input, 1, ingredient(next, 1))));
                input = next;
            }
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(logs.get(0), 1),
                List.of(new IngredientRef(logs, 729)), 20, 20_000, 4_000,
                System.nanoTime() + 200_000_000L);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(1, result.expandedStates());
    }

    @Test
    void broadFamilyGuardPreservesRealAmplification() {
        MaterialRef oak = material("amplify_oak");
        MaterialRef birch = material("amplify_birch");
        RecipeNode duplicate = recipe("duplicate_birch", birch, 2,
                ingredient(oak, 1));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(birch, List.of(duplicate))),
                Map.of(oak, 1), List.of(new IngredientRef(List.of(oak, birch), 2)), 20);

        assertTrue(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("duplicate_birch"), 1)), result.steps());
    }

    @Test
    void entirelyUnseededLargeTagFailsWithoutSearchingEveryVariant() {
        List<MaterialRef> variants = new ArrayList<>();
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        for (int i = 0; i < 96; i++) {
            MaterialRef variant = material("dead_variant_" + i);
            MaterialRef missing = material("missing_" + i);
            variants.add(variant);
            recipes.put(variant, List.of(recipe("dead_variant_" + i, variant, 1,
                    ingredient(missing, 1))));
        }

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(),
                List.of(new IngredientRef(variants, 1)), 20, 4);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(1, result.expandedStates());
    }

    @Test
    void exactCompressedDemandSkipsUnseededProducerChain() {
        MaterialRef timber = material("timber");
        MaterialRef compressedTimber = material("compressed_timber");
        MaterialRef tonOfTimber = material("ton_of_timber");
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                compressedTimber, List.of(recipe("compress_timber", compressedTimber, 1,
                        ingredient(timber, 9))),
                tonOfTimber, List.of(recipe("compress_ton_of_timber", tonOfTimber, 1,
                        ingredient(compressedTimber, 9)))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(), List.of(ingredient(tonOfTimber, 1)), 20, 2);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(1, result.expandedStates());
    }

    @Test
    void unseededReverseConversionIsPrunedWithoutExhaustingSearch() {
        MaterialRef compressed = material("compressed_stone");
        MaterialRef doubleCompressed = material("double_compressed_stone");
        RecipeNode decompress = recipe("decompress_double", compressed, 9,
                ingredient(doubleCompressed, 1));
        RecipeNode compress = recipe("compress_double", doubleCompressed, 1,
                ingredient(compressed, 9));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                compressed, List.of(decompress), doubleCompressed, List.of(compress)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(), List.of(ingredient(compressed, 9)), 20, 2);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(1, result.expandedStates());
    }

    @Test
    void stockedCompressedInputStillAllowsDecompression() {
        MaterialRef compressed = material("compressed_stone");
        MaterialRef doubleCompressed = material("double_compressed_stone");
        RecipeNode decompress = recipe("decompress_double", compressed, 9,
                ingredient(doubleCompressed, 1));
        RecipeNode compress = recipe("compress_double", doubleCompressed, 1,
                ingredient(compressed, 9));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                compressed, List.of(decompress), doubleCompressed, List.of(compress)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(doubleCompressed, 1),
                List.of(ingredient(compressed, 9)), 20, 6);

        assertTrue(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(id("decompress_double"), 1)),
                result.steps());
    }

    @Test
    void existingTargetSeedAllowsCrossMaterialAmplification() {
        MaterialRef shard = material("shard");
        MaterialRef cluster = material("cluster");
        RecipeNode unpack = recipe("unpack_cluster", shard, 2, ingredient(cluster, 1));
        RecipeNode pack = recipe("pack_cluster", cluster, 1, ingredient(shard, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                shard, List.of(unpack), cluster, List.of(pack)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(shard, 1), List.of(ingredient(shard, 2)), 20, 8);

        assertTrue(result.feasible());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("pack_cluster"), 1),
                new PureRecipePlanner.PlannedStep(id("unpack_cluster"), 1)), result.steps());
    }

    @Test
    void partialTraceRanksStockForTheOutstandingOrder() {
        MaterialRef target = material("partial_order"), rare = material("rare"), common = material("common");
        MaterialRef binder = material("binder");
        var rareRoute = recipe("a_rare", target, 1, ingredient(rare, 1), ingredient(binder, 1));
        var commonRoute = recipe("z_common", target, 1, ingredient(common, 2), ingredient(binder, 2));
        var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of(target, List.of(rareRoute, commonRoute))),
                Map.of(rare, 1, common, 16), List.of(ingredient(target, 10)), 20, 256);
        assertFalse(result.feasible());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(commonRoute.recipeId(), 10)), result.steps());
        assertTrue(result.missing().containsAll(List.of(ingredient(common, 4), ingredient(binder, 20))));
    }

    @Test
    void partialStockOnlyPlansRemainingProductionBatches() {
        MaterialRef ingot = material("partially_stocked_ingot");
        MaterialRef ore = material("partially_stocked_ore");
        RecipeNode smelt = recipe("smelt_remaining_ingots", ingot, 1, ingredient(ore, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(ingot, List.of(smelt)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(ingot, 77, ore, 7),
                List.of(ingredient(ingot, 84)), 20, 256);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("smelt_remaining_ingots"), 7)),
                result.steps());
    }

    @Test
    void quartzConversionsPruneReverseLoopInsteadOfReportingChiseledQuartzMissing() {
        MaterialRef quartz = material("quartz_block");
        MaterialRef slab = material("quartz_slab");
        MaterialRef chiseled = material("chiseled_quartz_block");
        MaterialRef stairs = material("quartz_stairs");

        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                slab, List.of(
                        recipe("slabs_from_chiseled", slab, 2, ingredient(chiseled, 1)),
                        recipe("slabs_from_quartz", slab, 2, ingredient(quartz, 1))),
                chiseled, List.of(recipe("chiseled_from_slabs", chiseled, 1,
                        ingredient(slab, 2))),
                stairs, List.of(recipe("stairs_from_chiseled", stairs, 4,
                        ingredient(chiseled, 6)))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph, Map.of(quartz, 8),
                List.of(ingredient(slab, 1), ingredient(stairs, 2), ingredient(chiseled, 1)), 20);

        assertTrue(result.feasible());
        assertEquals(PureRecipePlanner.Status.SUCCESS, result.status());
        assertEquals(0, result.backtracks());
        assertTrue(result.steps().stream().anyMatch(step ->
                step.recipeId().equals(id("slabs_from_quartz"))));
    }

    @Test
    void searchBudgetProducesExplicitNonSuccessStatus() {
        MaterialRef target = material("target");
        RecipeNode impossibleA = recipe("impossible_a", target, 1, ingredient(LOG, 1));
        RecipeNode impossibleB = recipe("impossible_b", target, 1, ingredient(PLANK, 1));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                target, List.of(impossibleA, impossibleB)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(LOG, 1, PLANK, 1),
                List.of(ingredient(target, 2)), 20, 1);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.SEARCH_LIMIT, result.status());
        assertTrue(result.expandedStates() > 1);
        assertTrue(result.steps().isEmpty());
        assertEquals(Map.of(LOG, 1L, PLANK, 1L), result.remaining());
    }

    @Test
    void stepBudgetProducesExplicitNonSuccessStatus() {
        MaterialRef board = material("board");
        MaterialRef handle = material("handle");
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                board, List.of(recipe("board", board, 1, ingredient(LOG, 1))),
                handle, List.of(recipe("handle", handle, 1, ingredient(board, 1)))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph, Map.of(LOG, 1), List.of(ingredient(handle, 1)), 1, 100);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.STEP_LIMIT, result.status());
        assertTrue(result.steps().isEmpty());
        assertEquals(Map.of(LOG, 1L), result.remaining());
    }

    @Test
    void expiredDeadlineProducesUnknownTimeLimit() {
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of()), Map.of(), List.of(ingredient(LOG, 1)),
                20, 100, 100, System.nanoTime() - 1L);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, result.feasibility());
        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, result.status());
    }

    @Test
    void expiredSearchStillBuildsABoundedMultiMissingTrace() {
        MaterialRef iron = material("timed_out_iron");
        MaterialRef gold = material("timed_out_gold");
        MaterialRef artifact = material("timed_out_artifact");
        RecipeNode assemble = recipe("assemble_timed_out_artifact", artifact, 1,
                ingredient(iron, 2), ingredient(gold, 3));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(artifact, List.of(assemble))),
                Map.of(), List.of(ingredient(artifact, 1)),
                20, 100, 100, System.nanoTime() - 1L);

        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, result.status());
        assertEquals(List.of(ingredient(iron, 2), ingredient(gold, 3)), result.missing());
        assertEquals(List.of(new PureRecipePlanner.PlannedStep(
                id("assemble_timed_out_artifact"), 1)), result.steps());
    }

    @Test
    void reachabilityIndexStopsAtTheSearchDeadline() {
        MaterialRef target = material("reachability_target");
        MaterialRef missing = material("reachability_missing");
        List<RecipeNode> targetProducers = new ArrayList<>();
        for (int index = 0; index < 5; index++) {
            targetProducers.add(recipe("reachability_producer_" + index, target, 1,
                    ingredient(missing, 1)));
        }
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        recipes.put(target, targetProducers);
        for (int index = 0; index < 128; index++) {
            MaterialRef output = material("reachability_output_" + index);
            recipes.put(output, List.of(recipe("reachability_recipe_" + index,
                    output, 1, ingredient(material("reachability_input_" + index), 1))));
        }
        AtomicLong clock = new AtomicLong();

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(),
                List.of(ingredient(target, 1)), 20, 100, 100, 32L,
                clock::incrementAndGet);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Feasibility.UNKNOWN, result.feasibility());
        assertEquals(PureRecipePlanner.Status.TIME_LIMIT, result.status());
    }

    @Test
    void singleProducerDoesNotScanUnrelatedGraphBeforeResolvingItsMissingInput() {
        MaterialRef target = material("focused_target");
        MaterialRef missing = material("focused_missing");
        Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
        recipes.put(target, List.of(recipe("focused_producer", target, 1,
                ingredient(missing, 1))));
        for (int index = 0; index < 128; index++) {
            MaterialRef output = material("unrelated_output_" + index);
            recipes.put(output, List.of(recipe("unrelated_recipe_" + index,
                    output, 1, ingredient(material("unrelated_input_" + index), 1))));
        }
        AtomicLong clock = new AtomicLong();

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(recipes), Map.of(),
                List.of(ingredient(target, 1)), 20, 100, 100, 20L,
                clock::incrementAndGet);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Feasibility.INFEASIBLE, result.feasibility());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(ingredient(missing, 1)), result.missing());
    }

    @Test
    void partialTraceTimeoutKeepsKnownUnresolvableResult() {
        MaterialRef target = material("partial_target");
        MaterialRef missing = material("partial_missing");
        RecipeNode producer = recipe("partial_producer", target, 1,
                ingredient(missing, 1));
        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(producer))), Map.of(),
                List.of(ingredient(target, 1)), 20, 100, 100, 1L,
                // 只让诊断阶段到期，不依赖求解内部调用时钟的次数。
                () -> StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                        frame.getClassName().endsWith("$PartialPlanBuilder"))) ? 2L : 0L);

        assertFalse(result.feasible());
        assertEquals(PureRecipePlanner.Status.UNRESOLVABLE, result.status());
        assertEquals(List.of(ingredient(missing, 1)), result.missing());
    }

    @Test
    void interruptedPlanningStopsCooperatively() {
        Thread.currentThread().interrupt();
        try {
            assertThrows(CancellationException.class, () -> PureRecipePlanner.resolve(
                    new ImmutableRecipeGraph(Map.of()), Map.of(), List.of(ingredient(LOG, 1)), 20));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void scaledRecipeFailurePreservesAnyNbtSemantics() {
        MaterialRef target = material("any_nbt_target");
        MaterialRef input = material("any_nbt_input");
        IngredientRef anyNbtInput = new IngredientRef(
                List.of(input), 2, NbtMatchMode.ANY);
        RecipeNode producer = recipe("any_nbt_producer", target, 1, anyNbtInput);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                new ImmutableRecipeGraph(Map.of(target, List.of(producer))), Map.of(),
                List.of(ingredient(target, 3)), 20);

        assertFalse(result.feasible());
        assertEquals(NbtMatchMode.ANY, result.missing().get(0).nbtMatchMode());
        assertEquals(6, result.missing().get(0).count());
    }

    @Test
    void candidateCoverageIsRecomputedAfterEarlierRecipeConsumesItsSeed() {
        MaterialRef rawA = material("score_raw_a");
        MaterialRef rawB = material("score_raw_b");
        MaterialRef intermediate = material("score_intermediate");
        MaterialRef first = material("score_first");
        MaterialRef second = material("score_second");
        List<RecipeNode> producers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            producers.add(recipe("a_seed_" + i, intermediate, 1, ingredient(rawA, 1)));
            producers.add(recipe("b_seed_" + i, intermediate, 1, ingredient(rawB, 1)));
        }
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                intermediate, producers,
                first, List.of(recipe("make_first", first, 1, ingredient(intermediate, 1))),
                second, List.of(recipe("make_second", second, 1, ingredient(intermediate, 1)))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(rawA, 1, rawB, 1), List.of(ingredient(first, 1), ingredient(second, 1)), 20);

        assertTrue(result.feasible(), result.toString());
        // 汇总边界现在可以由两条路线分担，先生产两份中间件再消费。
        assertEquals(List.of(id("a_seed_0"), id("b_seed_0"), id("make_first"), id("make_second")),
                result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void overlappingNbtAlternativesDoNotCountTheSameStockTwiceForCatalysts() {
        MaterialRef red = new MaterialRef(id("same_tool"), "{color:1}");
        MaterialRef blue = new MaterialRef(id("same_tool"), "{color:2}");
        IngredientRef tool = new IngredientRef(List.of(red, blue), 2,
                NbtMatchMode.ANY, DemandRole.CATALYST);

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(Map.of()),
                Map.of(red, 1), List.of(tool), 20);

        assertFalse(result.feasible());
        assertEquals(Map.of(red, 1L), result.remaining());
    }

    @Test
    void laterDemandSeesNbtVariantProducedAfterInitialStockMatching() {
        MaterialRef oldTool = new MaterialRef(id("evolving_tool"), "{version:1}");
        MaterialRef newTool = new MaterialRef(id("evolving_tool"), "{version:2}");
        MaterialRef raw = material("new_tool_seed");
        MaterialRef first = material("tool_first_result");
        IngredientRef anyTool = new IngredientRef(List.of(oldTool, newTool), 1, NbtMatchMode.ANY);
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                first, List.of(recipe("use_old_tool", first, 1, anyTool)),
                newTool, List.of(recipe("produce_new_tools", newTool, 2, ingredient(raw, 1)))));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(graph,
                Map.of(oldTool, 1, raw, 1),
                List.of(ingredient(first, 1), ingredient(newTool, 1), anyTool), 20);

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(id("use_old_tool"), id("produce_new_tools")),
                result.steps().stream().map(PureRecipePlanner.PlannedStep::recipeId).toList());
        assertTrue(result.remaining().isEmpty());
    }

    @Test
    void recursivelyPlansFluidProducersWithLongMillibucketAmounts() {
        MaterialRef ore = material("fluid_ore");
        MaterialRef molten = MaterialRef.fluid(id("molten_metal"));
        MaterialRef target = material("cast_plate");
        RecipeNode melt = recipe("melt_ore", molten, 750, ingredient(ore, 1));
        RecipeNode cast = recipe("cast_plate", target, 1,
                ingredient(molten, 1_500));
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                molten, List.of(melt),
                target, List.of(cast)
        ));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph,
                Map.of(ore, 2),
                List.of(ingredient(target, 1)),
                20
        );

        assertTrue(result.feasible(), result.toString());
        assertEquals(List.of(
                new PureRecipePlanner.PlannedStep(id("melt_ore"), 2),
                new PureRecipePlanner.PlannedStep(id("cast_plate"), 1)
        ), result.steps());
        assertTrue(result.remaining().isEmpty(), result.remaining().toString());
    }

    @Test
    void nonRecursiveFluidInputCannotUseAProducer() {
        MaterialRef ore = material("nonrecursive_fluid_ore");
        MaterialRef molten = MaterialRef.fluid(id("nonrecursive_molten"));
        MaterialRef target = material("nonrecursive_target");
        RecipeNode melt = recipe("nonrecursive_melt", molten, 1_000,
                ingredient(ore, 1));
        IngredientRef directOnly = new IngredientRef(
                List.of(molten), 1_000, NbtMatchMode.EXACT,
                DemandRole.CONSUMED, false);
        RecipeNode consumer = recipe(
                "nonrecursive_consumer", target, 1, directOnly);
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(Map.of(
                molten, List.of(melt),
                target, List.of(consumer)
        ));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph,
                Map.of(ore, 1),
                List.of(ingredient(target, 1)),
                20
        );

        assertFalse(result.feasible(), result.toString());
        assertEquals(PureRecipePlanner.FailureReason.MISSING_INPUTS,
                result.failureReason(), result.toString());
    }

    @Test
    void runtimeIdentityProducerCanSatisfyAnExplicitDynamicOutputTarget() {
        MaterialRef raw = material("dynamic_raw");
        MaterialRef runtimeOutput = new MaterialRef(
                id("dynamic_result"), "", true);
        MaterialRef exactTarget = new MaterialRef(
                id("dynamic_result"), "{query:\"ruby\"}");
        RecipeNode producer = new RecipeNode(
                id("dynamic_producer"),
                runtimeOutput,
                1,
                List.of(ingredient(raw, 1)),
                "generic",
                new ResourceLocation("minecraft", "crafting"),
                List.of(),
                false,
                true
        );
        ImmutableRecipeGraph graph = new ImmutableRecipeGraph(
                Map.of(runtimeOutput, List.of(producer)));

        PureRecipePlanner.Result result = PureRecipePlanner.resolve(
                graph,
                Map.of(raw, 1),
                List.of(new IngredientRef(
                        List.of(exactTarget), 1, NbtMatchMode.EXACT)),
                20
        );

        assertTrue(result.feasible(), result.toString());
        assertEquals(
                List.of(new PureRecipePlanner.PlannedStep(
                        id("dynamic_producer"), 1)),
                result.steps()
        );
    }

    private static RecipeNode recipe(String id, MaterialRef output, int count, IngredientRef... inputs) {
        return new RecipeNode(id(id), output, count, List.of(inputs));
    }

    private static IngredientRef ingredient(MaterialRef material, long count) {
        return new IngredientRef(List.of(material), count);
    }

    private static IngredientRef ingredientAny(MaterialRef material) {
        return new IngredientRef(List.of(material), 1, NbtMatchMode.ANY);
    }

    private static RecipeNode smithing(String id, MaterialRef output, IngredientRef... inputs) {
        return new RecipeNode(id(id), output, 1, List.of(inputs), "smithing",
                new ResourceLocation("minecraft", "smithing"));
    }

    private static IngredientRef catalyst(MaterialRef material, int count) {
        return new IngredientRef(List.of(material), count, NbtMatchMode.EXACT,
                DemandRole.CATALYST);
    }

    private static IngredientRef durability(MaterialRef material, int count) {
        return new IngredientRef(List.of(material), count, NbtMatchMode.EXACT,
                DemandRole.DURABILITY);
    }

    private static MaterialRef material(String path) {
        return new MaterialRef(id(path), "");
    }

    private static MaterialRef minecraftMaterial(String path) {
        return new MaterialRef(new ResourceLocation("minecraft", path), "");
    }

    private static ResourceLocation id(String path) {
        return new ResourceLocation("test", path);
    }
}
