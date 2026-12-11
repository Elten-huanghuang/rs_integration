package com.huanghuang.rsintegration.crafting;

import com.huanghuang.rsintegration.crafting.consumption.IngredientSpec;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.RSIntegrationMod;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.MaterialRef;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.RecipeNode;
import com.huanghuang.rsintegration.crafting.planning.PlanningPreferences;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

public final class DeepPlanningFixture {
    private final ImmutableRecipeGraph graph;
    private final List<ScaledIngredientSpec> demands;
    private final List<IngredientRef> pureDemands;
    private final long stock;


    public static RegisteredMaterialSources.StockSnapshot paidOffer(ResourceLocation source, Item item, long count) {
        var key = new StackKey(item, null);
        var pool = new RegisteredMaterialSources.Pool(source, source);
        return new RegisteredMaterialSources.StockSnapshot(Map.of(pool, BigInteger.valueOf(count)),
                Map.of(key, List.of(new RegisteredMaterialSources.Stock(source, key, pool, BigInteger.ONE, count))));
    }

    public static RegisteredMaterialSources.StockSnapshot sharedOffers(ResourceLocation source, long balance,
                                                                        long price, Item... items) {
        var pool = new RegisteredMaterialSources.Pool(source, source);
        Map<StackKey, List<RegisteredMaterialSources.Stock>> offers = new LinkedHashMap<>();
        for (Item item : items) {
            var key = new StackKey(item, null);
            offers.put(key, List.of(new RegisteredMaterialSources.Stock(source, key, pool, BigInteger.valueOf(price), 10)));
        }
        return new RegisteredMaterialSources.StockSnapshot(Map.of(pool, BigInteger.valueOf(balance)), offers);
    }

    public static void initializeMod() {
        var context = mock(FMLJavaModLoadingContext.class);
        when(context.getModEventBus()).thenReturn(mock(IEventBus.class));
        try (var loading = mockStatic(FMLJavaModLoadingContext.class)) {
            loading.when(FMLJavaModLoadingContext::get).thenReturn(context);
            RSIntegrationMod.modBus().getClass();
        }
    }

    public DeepPlanningFixture(int depth, int branches, boolean shared) {
        this(depth, branches, shared, false);
    }

    public DeepPlanningFixture(int depth, int branches, boolean shared, boolean mixed) {
        var items = BuiltInRegistries.ITEM.stream().filter(item -> item != Items.AIR && item != Items.STICK)
                .limit((long) depth * (shared ? 1 : branches) + branches).toList().iterator();
        Map<MaterialRef, List<RecipeNode>> outputs = new HashMap<>();
        Item sharedOutput = Items.STICK;
        if (shared) {
            for (int i = 0; i < depth; i++) sharedOutput = addRecipe(outputs, items.next(), sharedOutput, mixed);
        }
        List<Item> roots = new ArrayList<>();
        for (int branch = 0; branch < branches; branch++) {
            Item output = sharedOutput;
            for (int i = 0; i < (shared ? 1 : depth); i++) {
                output = addRecipe(outputs, items.next(), output, mixed);
            }
            roots.add(output);
        }
        demands = roots.stream().map(item -> ScaledIngredientSpec.of(
                new IngredientSpec(Ingredient.of(item), 1), 1)).toList();
        pureDemands = roots.stream().map(DeepPlanningFixture::need).toList();
        graph = new ImmutableRecipeGraph(outputs);
        stock = branches;
    }

    private static Item addRecipe(Map<MaterialRef, List<RecipeNode>> outputs, Item output, Item input, boolean mixed) {
        var id = ResourceLocation.fromNamespaceAndPath("test", "deep_" + outputs.size());
        var type = mixed && outputs.size() % 3 == 0 ? "test:machine" : "minecraft:crafting";
        var node = ImmutableRecipeGraphProjector.projectRecipe(id, new ItemStack(output),
                List.of(new IngredientSpec(Ingredient.of(input), 1)),
                type.equals("test:machine") ? "test_machine" : "generic", ResourceLocation.parse(type));
        outputs.put(material(output), List.of(node));
        return output;
    }

    private Map<StackKey, Long> available(boolean withStock) {
        return withStock ? Map.of(new StackKey(Items.STICK, null), stock) : Map.of();
    }

    public PureRecipePlanner.Result pure(boolean withStock) {
        return pure(withStock, 4096, Long.MAX_VALUE);
    }

    public PureRecipePlanner.Result pure(boolean withStock, int maxSteps, long deadline) {
        return PureRecipePlanner.resolveConfigured(graph, withStock ? Map.of(material(Items.STICK), stock) : Map.of(),
                pureDemands, maxSteps, 65_536, 8_192, deadline, Map.of(), PlanningPreferences.empty());
    }

    public CraftPlanGraph executionGraph(PureRecipePlanner.Result result) {
        return PurePlanGraphAdapter.toInputGraph(result, available(true), demands);
    }

    private static IngredientRef need(Item item) {
        return new IngredientRef(List.of(material(item)), 1);
    }

    private static MaterialRef material(Item item) {
        return new MaterialRef(BuiltInRegistries.ITEM.getKey(item), "");
    }
}
