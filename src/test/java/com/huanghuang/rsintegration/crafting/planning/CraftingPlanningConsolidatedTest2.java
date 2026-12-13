package com.huanghuang.rsintegration.crafting.planning;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.huanghuang.rsintegration.config.RSIntegrationConfig;
import com.huanghuang.rsintegration.crafting.consumption.DemandRole;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.NbtMatchMode;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.config.ModConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 合并同包小型回归测试，减少碎片测试类数量。 */
class CraftingPlanningConsolidatedTest2 {
    @Nested
    class PlanningHudConfigMigrationTest {
        @AfterEach void unload() { RSIntegrationConfig.CLIENT_SPEC.setConfig(null); }

        @Test void legacyCornerMovesOnceAndCanBeChosenAgainAfterward() {
            var config = load(0.0, 0.0);
            RSIntegrationConfig.migratePlanningHudLayout(config);
            assertEquals(1.0, RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.get());
            assertEquals(0.5, RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.get());
            RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.set(0.0);
            RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.set(0.0);
            RSIntegrationConfig.migratePlanningHudLayout(config);
            assertEquals(0.0, RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.get());
            assertEquals(0.0, RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.get());
            verify(config, times(1)).save();
        }

        @Test void customPositionIsPreserved() {
            var config = load(0.25, 0.75);
            RSIntegrationConfig.migratePlanningHudLayout(config);
            assertEquals(0.25, RSIntegrationConfig.PLANNING_HUD_HORIZONTAL_POSITION.get());
            assertEquals(0.75, RSIntegrationConfig.PLANNING_HUD_VERTICAL_POSITION.get());
        }

        private static ModConfig load(double horizontal, double vertical) {
            var values = CommentedConfig.inMemory();
            values.set("planningHud.horizontalPosition", horizontal);
            values.set("planningHud.verticalPosition", vertical);
            values.set("planningHud.layoutVersion", 0);
            RSIntegrationConfig.CLIENT_SPEC.setConfig(values);
            var config = mock(ModConfig.class);
            doReturn(RSIntegrationConfig.CLIENT_SPEC).when(config).getSpec();
            return config;
        }
    }

    @Nested
    class PureDemandNormalizerTest {
        @Test
        void mergesReorderedAlternativesAndKeepsFirstOccurrenceOrder() {
            var a = new MaterialRef(new ResourceLocation("test", "a"), "");
            var b = new MaterialRef(new ResourceLocation("test", "b"), "");
            var merged = PureDemandNormalizer.mergeEquivalent(List.of(
                    new IngredientRef(List.of(b, a, b), 2),
                    new IngredientRef(List.of(a, b), 3)));
            assertEquals(List.of(new IngredientRef(List.of(b, a), 5)), merged);
        }

        @Test
        void preservesInventoryOnlyDemandsWhenMerging() {
            MaterialRef material = new MaterialRef(new ResourceLocation("test", "inventory_only"), "");
            var stored = new IngredientRef(List.of(material), 1, NbtMatchMode.EXACT, DemandRole.CONSUMED, false);
            var recursive = new IngredientRef(List.of(material), 1);
            var merged = PureDemandNormalizer.mergeEquivalent(List.of(stored, stored, recursive));
            assertEquals(List.of(stored.withCount(2), recursive), merged);
        }

        @Test
        void preservesModeWhenMergingEquivalentDemands() {
            MaterialRef material = new MaterialRef(new ResourceLocation("test", "material"), "");

            List<IngredientRef> merged = PureDemandNormalizer.mergeEquivalent(List.of(
                    new IngredientRef(List.of(material), 2, NbtMatchMode.ANY),
                    new IngredientRef(List.of(material), 3, NbtMatchMode.ANY)));

            assertEquals(List.of(new IngredientRef(
                    List.of(material), 5, NbtMatchMode.ANY)), merged);
        }

        @Test
        void doesNotMergeDifferentNbtSemantics() {
            MaterialRef material = new MaterialRef(new ResourceLocation("test", "material"), "");

            List<IngredientRef> merged = PureDemandNormalizer.mergeEquivalent(List.of(
                    new IngredientRef(List.of(material), 2, NbtMatchMode.ANY),
                    new IngredientRef(List.of(material), 3, NbtMatchMode.EXACT)));

            assertEquals(2, merged.size());
            assertEquals(NbtMatchMode.ANY, merged.get(0).nbtMatchMode());
            assertEquals(NbtMatchMode.EXACT, merged.get(1).nbtMatchMode());
        }

        @Test
        void doesNotMergeCatalystAndConsumedDemands() {
            MaterialRef material = new MaterialRef(new ResourceLocation("test", "tool"), "");

            List<IngredientRef> merged = PureDemandNormalizer.mergeEquivalent(List.of(
                    new IngredientRef(List.of(material), 1, NbtMatchMode.ANY,
                            DemandRole.CATALYST),
                    new IngredientRef(List.of(material), 2, NbtMatchMode.ANY,
                            DemandRole.CONSUMED)));

            assertEquals(2, merged.size());
            assertEquals(DemandRole.CATALYST, merged.get(0).role());
            assertEquals(DemandRole.CONSUMED, merged.get(1).role());
        }
    }

    @Nested
    class RouteSearchPruningTest extends BootstrapTest {
        @Test
        void insufficientRawLeavesDoNotMultiplyRetriesOfEarlierSharedChoices() {
            var scarce = material("scarce");
            var other = material("other");
            var raw = material("raw");
            var shortLeaf = material("short");
            var first = material("first");
            var consumeScarce = recipe("a", first, need(scarce, 1));
            var saveScarce = recipe("b", first, need(other, 1));
            Map<MaterialRef, List<RecipeNode>> recipes = new LinkedHashMap<>();
            recipes.put(first, List.of(consumeScarce, saveScarce));
            List<IngredientRef> roots = new ArrayList<>(List.of(need(first, 1)));
            for (int index = 0; index < 6; index++) {
                var branch = material("part_" + index);
                recipes.put(branch, List.of(recipe("short_" + index, branch, need(raw, 1), need(shortLeaf, 2)),
                        recipe("good_" + index, branch, need(raw, 1))));
                roots.add(need(branch, 1));
            }
            roots.add(need(scarce, 1));
            var graph = new ImmutableRecipeGraph(recipes);
            var stock = Map.of(scarce, 1L, other, 1L, raw, 6L, shortLeaf, 1L);
            var cache = new DeterministicRecipePlanner.CompilationCache(graph, Map.of(),
                    PlanningPreferences.empty(), 65_536);
            var cursor = cache.routes(m -> graph.recipesByOutput().getOrDefault(m, List.of()),
                    check -> new PureRecipePlanner.SeededReachability(graph, stock, check));
            var work = new AtomicInteger();
            var attempts = 0;
            DeterministicRecipePlanner.Plan plan = null;
            while (plan == null) {
                var prepared = cursor.prepare(stock, roots, Set.of(), 20, 65_536, work::incrementAndGet);
                assertNotNull(prepared, "未找到保留稀缺材料的路线");
                attempts++;
                plan = prepared.plan();
            }
            assertEquals(Map.of(shortLeaf, 1L), plan.remaining());
            assertEquals(7, plan.steps().size());
            assertTrue(plan.steps().stream().anyMatch(step -> step.recipeId().equals(saveScarce.recipeId())));
            assertEquals(2, attempts);
            assertTrue(work.get() < 2_000, "路线试算工作量=" + work.get());
        }

        @Test
        void candidateCanUseAnUnstockedGuaranteedCoProduct() {
            var raw = material("raw");
            var both = material("both");
            var extra = material("extra");
            var missing = material("missing");
            var target = material("target");
            var produceBoth = new RecipeNode(material("joint").itemId(), both, 1, List.of(need(raw, 1)),
                    "generic", material("machine").itemId(), List.of(), false, false, Map.of(both, 1L, extra, 1L));
            var useExtra = recipe("use_extra", target, need(extra, 1), need(raw, 1));
            var impossible = recipe("impossible", target, need(missing, 1));
            var graph = new ImmutableRecipeGraph(Map.of(both, List.of(produceBoth),
                    target, List.of(impossible, useExtra)));
            var stock = Map.of(raw, 2L);
            var roots = List.of(need(both, 1), need(target, 1));
            var cache = new DeterministicRecipePlanner.CompilationCache(graph, Map.of(),
                    PlanningPreferences.empty(), 1000);
            var cursor = cache.routes(m -> graph.recipesByOutput().getOrDefault(m, List.of()),
                    check -> new PureRecipePlanner.SeededReachability(graph, stock, check));
            assertNotNull(cursor.prepare(stock, roots, Set.of(), 10, 1000, () -> {}));
            var result = PureRecipePlanner.resolve(graph, stock, roots, 10, 1000);
            assertTrue(result.feasible());
            assertEquals(List.of(produceBoth.recipeId(), useExtra.recipeId()), result.steps().stream()
                    .map(PureRecipePlanner.PlannedStep::recipeId).toList());
            assertTrue(result.remaining().isEmpty());
        }

        private static MaterialRef material(String name) {
            return new MaterialRef(new ResourceLocation("route_test", name), "");
        }

        private static IngredientRef need(MaterialRef material, long count) {
            return new IngredientRef(List.of(material), count);
        }

        private static RecipeNode recipe(String name, MaterialRef output, IngredientRef... inputs) {
            return new RecipeNode(new ResourceLocation("route_test", name), output, 1, List.of(inputs));
        }
    }

}
