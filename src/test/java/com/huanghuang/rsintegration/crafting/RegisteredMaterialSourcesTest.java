package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.PlanningSnapshot;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegisteredMaterialSourcesTest extends BootstrapTest {
    @BeforeAll
    static void initializeMod() {
        DeepPlanningFixture.initializeMod();
    }

    @Test
    void sharesOneBudgetAcrossItemsAndRestoresItOnCandidateRollback() {
        var iron = StackKey.of(new ItemStack(Items.IRON_INGOT), true);
        var gold = StackKey.of(new ItemStack(Items.GOLD_INGOT), true);
        var source = ResourceLocation.parse("test:materials");
        var pool = new RegisteredMaterialSources.Pool(source, ResourceLocation.parse("test:balance"));
        var stock = new RegisteredMaterialSources.StockSnapshot(Map.of(pool, BigInteger.TEN), Map.of(
                iron, List.of(new RegisteredMaterialSources.Stock(source, iron, pool, BigInteger.ONE, 10)),
                gold, List.of(new RegisteredMaterialSources.Stock(source, gold, pool, BigInteger.ONE, 10))));
        var plan = new ResolutionContext(null, Map.of(), Map.of(iron, 2L), null, false, null);
        plan.setExtensionStock(stock);

        var ironIngredient = Ingredient.of(Items.IRON_INGOT);
        var goldIngredient = Ingredient.of(Items.GOLD_INGOT);
        assertEquals(12L, plan.countMatching(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT)));
        plan.beginUndo();
        var mixed = plan.consumeMatchingDetailed(ironIngredient, 8L);
        assertTrue(mixed.complete());
        assertEquals(2L, mixed.slices().get(0).quantity());
        assertNull(((MaterialSource.InitialPool) mixed.slices().get(0).source()).extensionId());
        assertEquals(6L, mixed.slices().get(1).quantity());
        assertEquals(source, ((MaterialSource.InitialPool) mixed.slices().get(1).source()).extensionId());
        assertEquals(4L, plan.countMatching(goldIngredient));
        plan.rollback();
        assertEquals(10L, plan.countMatching(goldIngredient));
        assertEquals(12L, plan.countMatching(ironIngredient));

        assertTrue(stock.covers(Map.of(iron, 8L, gold, 4L), Map.of(iron, 2L)));
        assertFalse(stock.covers(Map.of(iron, 8L, gold, 5L), Map.of(iron, 2L)));
        var required = Map.of(iron, 8L, gold, 4L);
        var quoted = List.of(new RegisteredMaterialSources.Share(source, iron, 6),
                new RegisteredMaterialSources.Share(source, gold, 4));
        assertTrue(stock.matchesAllocation(required, Map.of(iron, 2L), quoted));
        assertFalse(stock.matchesAllocation(required, Map.of(iron, 3L), quoted));
        assertTrue(stock.covers(required, Map.of(iron, 3L)));
    }

    @Test
    void firstRouteChecksRootInputsAndDependenciesForRelevantOffers() {
        var targetId = ResourceLocation.parse("test:target");
        var sourceId = ResourceLocation.parse("test:materials");
        var compass = new ImmutableRecipeGraph.MaterialRef(ResourceLocation.parse("minecraft:compass"), "");
        var iron = new ImmutableRecipeGraph.MaterialRef(ResourceLocation.parse("minecraft:iron_ingot"), "");
        var quartz = new ImmutableRecipeGraph.MaterialRef(ResourceLocation.parse("minecraft:quartz"), "");
        var target = new ImmutableRecipeGraph.RecipeNode(targetId, compass, 1,
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(iron), 2)));
        var smelting = new ImmutableRecipeGraph.RecipeNode(ResourceLocation.parse("test:smelt"), iron, 1,
                List.of(new ImmutableRecipeGraph.IngredientRef(List.of(quartz), 1)));
        var graph = new ImmutableRecipeGraph(Map.of(compass, List.of(target), iron, List.of(smelting)));
        var snapshot = new PlanningSnapshot(UUID.randomUUID(), 1, 1, targetId, Map.of(), Map.of(),
                graph, "", "", false);
        var roots = List.of(ScaledIngredientSpec.of(new IngredientSpec(Ingredient.of(Items.IRON_INGOT), 2), 2));

        assertFalse(snapshot.mayUseExtensionStock(roots, Set.of()));
        assertFalse(snapshot.withExtensionStock(DeepPlanningFixture.paidOffer(sourceId, Items.GOLD_INGOT, 10))
                .mayUseExtensionStock(roots, Set.of()));
        assertTrue(snapshot.withExtensionStock(DeepPlanningFixture.paidOffer(sourceId, Items.IRON_INGOT, 10))
                .mayUseExtensionStock(roots, Set.of()));
        assertTrue(snapshot.withExtensionStock(DeepPlanningFixture.paidOffer(sourceId, Items.QUARTZ, 10))
                .mayUseExtensionStock(roots, Set.of()));
    }
}
