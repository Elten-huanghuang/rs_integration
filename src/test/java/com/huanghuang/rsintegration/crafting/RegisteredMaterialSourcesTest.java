package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegisteredMaterialSourcesTest extends BootstrapTest {
    @BeforeAll
    static void initializeMod() {
        DeepPlanningFixture.initializeMod();
    }

    @Test
    void sharesOneBudgetAcrossItemsWhenCheckingReservedShares() {
        var iron = StackKey.of(new ItemStack(Items.IRON_INGOT), true);
        var gold = StackKey.of(new ItemStack(Items.GOLD_INGOT), true);
        var source = ResourceLocation.parse("test:materials");
        var pool = new RegisteredMaterialSources.Pool(source, ResourceLocation.parse("test:balance"));
        var stock = new RegisteredMaterialSources.StockSnapshot(Map.of(pool, BigInteger.TEN), Map.of(
                iron, List.of(new RegisteredMaterialSources.Stock(source, iron, pool, BigInteger.ONE, 10)),
                gold, List.of(new RegisteredMaterialSources.Stock(source, gold, pool, BigInteger.ONE, 10))));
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

    @Test
    void supplyUpperBoundHandlesFreeSharedMissingPoolAndSaturation() {
        var iron = StackKey.of(new ItemStack(Items.IRON_INGOT), true);
        var gold = StackKey.of(new ItemStack(Items.GOLD_INGOT), true);
        var diamond = StackKey.of(new ItemStack(Items.DIAMOND), true);
        var sourceA = ResourceLocation.parse("test:source_a");
        var sourceB = ResourceLocation.parse("test:source_b");
        var sharedPool = new RegisteredMaterialSources.Pool(sourceA, ResourceLocation.parse("test:emc"));
        var missingPool = new RegisteredMaterialSources.Pool(sourceB, ResourceLocation.parse("test:missing"));

        var stock = new RegisteredMaterialSources.StockSnapshot(
                Map.of(sharedPool, BigInteger.valueOf(25)),
                Map.of(
                        iron, List.of(
                                new RegisteredMaterialSources.Stock(sourceA, iron, sharedPool, BigInteger.valueOf(10), 100),
                                new RegisteredMaterialSources.Stock(sourceB, iron, missingPool, BigInteger.ZERO, 3)),
                        gold, List.of(
                                new RegisteredMaterialSources.Stock(sourceA, gold, sharedPool, BigInteger.valueOf(5), 4),
                                new RegisteredMaterialSources.Stock(sourceB, gold, missingPool, BigInteger.ONE, 10)),
                        diamond, List.of(
                                new RegisteredMaterialSources.Stock(sourceA, diamond, sharedPool, BigInteger.ZERO, Long.MAX_VALUE - 5),
                                new RegisteredMaterialSources.Stock(sourceB, diamond, missingPool, BigInteger.ZERO, 20))));

        // 铁：共享池独立可买 25/10=2 + 免费源 3 = 5。
        assertEquals(5L, stock.supplyUpperBound(iron));
        // 金：共享池按限额封顶 min(4, 25/5)=4 + 缺失池余额安全返回 0 = 4。
        assertEquals(4L, stock.supplyUpperBound(gold));
        // 钻石：双免费源相加饱和至 Long.MAX_VALUE，不溢出为负数。
        assertEquals(Long.MAX_VALUE, stock.supplyUpperBound(diamond));
        // 未报价物品返回 0。
        assertEquals(0L, stock.supplyUpperBound(StackKey.of(new ItemStack(Items.COAL), true)));
    }
}
