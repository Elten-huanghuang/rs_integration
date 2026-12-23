package com.huanghuang.rsintegration.mods.farmersdelight;

import com.google.gson.JsonParser;
import com.huanghuang.rsintegration.api.IntegrationResourceKey;
import com.huanghuang.rsintegration.crafting.ScaledIngredientSpec;
import com.huanghuang.rsintegration.crafting.consumption.InputConsumption;
import com.huanghuang.rsintegration.crafting.graph.MaterialSource;
import com.huanghuang.rsintegration.crafting.graph.CraftPlanValidator;
import com.huanghuang.rsintegration.crafting.graph.NodeOutputAccumulator;
import com.huanghuang.rsintegration.crafting.model.OutputKind;
import com.huanghuang.rsintegration.crafting.model.StackKey;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph;
import com.huanghuang.rsintegration.crafting.planning.model.ImmutableRecipeGraph.IngredientRef;
import com.huanghuang.rsintegration.crafting.planning.ImmutableRecipeGraphProjector;
import com.huanghuang.rsintegration.crafting.planning.PurePlanGraphAdapter;
import com.huanghuang.rsintegration.crafting.planning.PureRecipePlanner;
import com.huanghuang.rsintegration.testutil.BootstrapTest;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Nested;
import vectorwing.farmersdelight.common.crafting.CuttingBoardRecipe;
import vectorwing.farmersdelight.common.crafting.ingredient.ChanceResult;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 概率切板产物不能被当成必需次产物，否则没滚出来就判输出缺失。 */
class CuttingBoardProbabilisticOutputsTest extends BootstrapTest {
    @Nested
    class IntermediateProjection {
        @Test
        void twoCuttingStepsKeepBothProductsAndTheSameWornTool() {
            var firstId = ResourceLocation.parse("test:cutting_prism");
            var secondId = ResourceLocation.parse("test:cutting_cube");
            var first = new CuttingBoardRecipe(firstId, "", Ingredient.of(Items.AMETHYST_BLOCK),
                    Ingredient.of(Items.IRON_SWORD), NonNullList.of(ChanceResult.EMPTY,
                    new ChanceResult(new ItemStack(Items.AMETHYST_SHARD, 3), 1F)), "");
            var second = new CuttingBoardRecipe(secondId, "", Ingredient.of(Items.AMETHYST_SHARD),
                    Ingredient.of(Items.IRON_SWORD), NonNullList.of(ChanceResult.EMPTY,
                    new ChanceResult(new ItemStack(Items.BOWL, 4), 1F),
                    new ChanceResult(new ItemStack(Items.STICK, 4), 1F)), "");
            var handler = new CuttingBoardRecipeHandler();
            var byOutput = new HashMap<ImmutableRecipeGraph.MaterialRef, List<ImmutableRecipeGraph.RecipeNode>>();
            for (var recipe : List.of(first, second)) {
                for (var node : handler.projectImmutableRecipes(recipe)) {
                    byOutput.computeIfAbsent(node.output(), ignored -> new ArrayList<>()).add(node);
                }
            }
            var tool = new ItemStack(Items.IRON_SWORD);
            tool.setDamageValue(10);
            tool.getOrCreateTag().putString("owner", "cutting-test");
            var stock = Map.of(StackKey.of(new ItemStack(Items.AMETHYST_BLOCK), true), 1L,
                    StackKey.of(tool, true), 1L);
            var roots = List.of(new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.BOWL), true)), 4),
                    new IngredientRef(List.of(ImmutableRecipeGraphProjector.material(new ItemStack(Items.STICK), true)), 4));
            var result = PureRecipePlanner.resolve(new ImmutableRecipeGraph(byOutput),
                    ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20);
            assertTrue(result.feasible());
            var replay = PurePlanGraphAdapter.toInputGraph(result, stock, List.of(
                    new ScaledIngredientSpec(Ingredient.of(Items.BOWL), 4, InputConsumption.consumed()),
                    new ScaledIngredientSpec(Ingredient.of(Items.STICK), 4, InputConsumption.consumed())));
            CraftPlanValidator.validate(replay);
            assertEquals(2, replay.nodes().size());
            for (var node : replay.nodes()) {
                var actual = new ArrayList<ItemStack>();
                if (node.recipeId().equals(firstId)) {
                    actual.add(new ItemStack(Items.AMETHYST_SHARD, 3));
                    tool.setDamageValue(11);
                } else {
                    assertEquals(secondId, node.recipeId());
                    actual.add(new ItemStack(Items.BOWL, 4));
                    actual.add(new ItemStack(Items.STICK, 4));
                    tool.setDamageValue(12);
                }
                actual.add(tool.copy());
                var outputs = new NodeOutputAccumulator(node.outputs());
                outputs.add(actual);
                assertTrue(outputs.isComplete(), outputs::describeShortages);
                assertTrue(outputs.drainSurplus().isEmpty());
            }
            assertEquals(2, replay.allocations().stream().filter(allocation ->
                    allocation.source() instanceof MaterialSource.ProducerOutput).count());
        }

        @Test
        void torchflowerCuttingReusesTheSameGrindstoneAcrossIntermediateSteps() {
            // 复现千古乐事配方的输入和工具，用原版物品代替模组产物。
            var recipe = new CuttingBoardRecipe(ResourceLocation.parse("immortalers_delight:cutting/torchflower_mustard"), "",
                    Ingredient.of(Items.TORCHFLOWER), Ingredient.of(Items.GRINDSTONE),
                    NonNullList.of(ChanceResult.EMPTY, new ChanceResult(new ItemStack(Items.YELLOW_DYE), 1F)), "");
            var nodes = new CuttingBoardRecipeHandler().projectImmutableRecipes(recipe);
            assertEquals(1, nodes.size());
            var node = nodes.get(0);
            var graph = new ImmutableRecipeGraph(Map.of(node.output(), nodes));
            var roots = List.of(new IngredientRef(List.of(node.output()), 2));
            var flowers = StackKey.of(new ItemStack(Items.TORCHFLOWER), true);
            assertFalse(PureRecipePlanner.resolve(graph, ImmutableRecipeGraphProjector.projectAvailability(Map.of(flowers, 2L)),
                    roots, 20).feasible());

            var grindstone = new ItemStack(Items.GRINDSTONE);
            grindstone.getOrCreateTag().putString("tool_owner", "test");
            var stock = Map.of(flowers, 2L, StackKey.of(grindstone, true), 1L);
            var result = PureRecipePlanner.resolve(graph, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20);
            assertTrue(result.feasible());
            var replay = PurePlanGraphAdapter.toInputGraph(result, stock, List.of(
                    new ScaledIngredientSpec(Ingredient.of(Items.YELLOW_DYE), 2, InputConsumption.consumed())));
            var returns = replay.nodes().stream().flatMap(step -> step.outputs().stream())
                    .filter(output -> output.kind() == OutputKind.DURABILITY_RETURN).toList();
            assertEquals(2, returns.size());
            assertTrue(returns.stream().allMatch(output -> output.quantity() == 1
                    && ItemStack.isSameItemSameTags(grindstone, output.material().toStack(1))));
            assertTrue(replay.allocations().stream().anyMatch(allocation ->
                    allocation.source().equals(new MaterialSource.ProducerOutput(returns.get(0).id()))
                            && allocation.consumer().nodeId().equals(returns.get(1).id().nodeId())));
        }

        @Test
        void fixedShardsCanSupplyTwoOperationsWithTheSameWornPickaxe() {
            var recipe = new CuttingBoardRecipe(ResourceLocation.parse("farmersdelight:cutting/amethyst_block"), "",
                    Ingredient.of(Items.AMETHYST_BLOCK), Ingredient.of(Items.IRON_PICKAXE, Items.GRINDSTONE),
                    NonNullList.of(ChanceResult.EMPTY, new ChanceResult(new ItemStack(Items.AMETHYST_SHARD, 4), 1F),
                            new ChanceResult(new ItemStack(Items.ENDER_PEARL), 0.5F)), "");
            var node = new CuttingBoardRecipeHandler().projectImmutableRecipes(recipe).get(0);
            assertEquals(1, node.guaranteedOutputs().size());
            var graph = new ImmutableRecipeGraph(Map.of(node.output(), List.of(node)));
            var pickaxe = new ItemStack(Items.IRON_PICKAXE);
            pickaxe.setDamageValue(10);
            var stock = Map.of(StackKey.of(new ItemStack(Items.AMETHYST_BLOCK), true), 2L,
                    StackKey.of(pickaxe, true), 1L);
            var roots = List.of(new IngredientRef(List.of(node.output()), 8));
            var result = PureRecipePlanner.resolve(graph, ImmutableRecipeGraphProjector.projectAvailability(stock), roots, 20);
            assertTrue(result.feasible());
            var replay = PurePlanGraphAdapter.toInputGraph(result, stock, List.of(
                    new ScaledIngredientSpec(Ingredient.of(Items.AMETHYST_SHARD), 8, InputConsumption.consumed())));
            assertEquals(2, replay.nodes().size());
            var returnedTools = replay.nodes().stream().flatMap(step -> step.outputs().stream())
                    .filter(output -> output.kind() == OutputKind.DURABILITY_RETURN)
                    .map(output -> output.material().toStack(1).getDamageValue()).sorted().toList();
            assertEquals(List.of(11, 12), returnedTools);
            pickaxe.enchant(Enchantments.UNBREAKING, 1);
            var randomWearStock = Map.of(StackKey.of(new ItemStack(Items.AMETHYST_BLOCK), true), 2L,
                    StackKey.of(pickaxe, true), 1L);
            assertFalse(PureRecipePlanner.resolve(graph, ImmutableRecipeGraphProjector.projectAvailability(randomWearStock),
                    roots, 20).feasible());
        }
    }

    private static CuttingBoardRecipe recipe(ChanceResult... results) {
        return new CuttingBoardRecipe(
                new ResourceLocation("farmersdelight", "cutting/probabilistic_test"),
                "",
                Ingredient.of(Items.MELON_SLICE),
                Ingredient.of(Items.IRON_SWORD),
                NonNullList.of(ChanceResult.EMPTY, results),
                "");
    }

    @Test
    void fullyProbabilisticResultsDeclareNoRequiredSecondaryOutputs() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 0.35F),
                new ChanceResult(new ItemStack(Items.PUMPKIN_PIE), 0.35F),
                new ChanceResult(new ItemStack(Items.COOKIE), 0.35F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        List<ItemStack> secondaries = handler.getSecondaryOutputs(recipe, null);
        assertTrue(secondaries.isEmpty(), () -> "概率产物不应成为必需次产物: " + secondaries);
        assertTrue(handler.requiresTargetedProduction(recipe, new ItemStack(Items.MELON_SLICE)));
    }

    @Test
    void deterministicSecondaryOutputsStayRequired() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.BOWL), 1.0F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        List<ItemStack> secondaries = handler.getSecondaryOutputs(recipe, null);
        assertEquals(1, secondaries.size());
        assertEquals(Items.BOWL, secondaries.get(0).getItem());
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.BOWL)));
    }

    @Test
    void probabilisticByproductIsDroppedWhileDeterministicPrimaryStays() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.PUMPKIN_PIE), 0.35F),
                new ChanceResult(new ItemStack(Items.BOWL), 1.0F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        List<ItemStack> secondaries = handler.getSecondaryOutputs(recipe, null);
        assertEquals(1, secondaries.size());
        assertEquals(Items.BOWL, secondaries.get(0).getItem());
        // 主产物确定时不走按目标重试，避免无谓地反复消耗材料。
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.BOWL)));
    }

    @Test
    void deterministicCuttingUsesTheFrozenToolPrefixWithoutRetryingForOutput() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.BOWL), 1.0F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertTrue(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.hasRandomizedOutputs(recipe));
        assertFalse(handler.supportsTargetedProduction(recipe));
        assertTrue(handler.supportsDeterministicProjection(recipe));
        assertNull(handler.terminalMode(recipe));
        assertTrue(handler.usesFrozenTerminalPrefix(recipe));
    }

    @Test
    void guaranteedPrimaryWithRandomByproductCanBeAnIntermediateStep() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.PUMPKIN_PIE), 0.35F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        // 递归图只承诺必出产物，概率副产物不应阻止主产物递归。
        assertTrue(handler.hasRandomizedOutputs(recipe));
        assertTrue(handler.supportsDeterministicProjection(recipe));
        assertTrue(handler.supportsBackgroundPlanning(recipe));
        assertTrue(handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY).isEmpty());
    }

    @Test
    void probabilisticPrimaryRequiresTargetedRecursionInsteadOfDeterministicProjection() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE, 4), 0.35F),
                new ChanceResult(new ItemStack(Items.BOWL), 1.0F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.supportsDeterministicProjection(recipe));
        assertFalse(handler.supportsBackgroundPlanning(recipe));
        assertTrue(handler.requiresTargetedProduction(recipe, new ItemStack(Items.MELON_SLICE)));
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.BOWL)));
    }

    @Test
    void targetingRandomByproductDependsOnThatOutputRatherThanPrimary() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.PUMPKIN_PIE), 0.35F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.MELON_SLICE)));
        assertTrue(handler.requiresTargetedProduction(recipe, new ItemStack(Items.PUMPKIN_PIE)));
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.DIAMOND)));
    }

    @Test
    void randomExtraOfSameItemDoesNotEraseGuaranteedSecondary() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(new ItemStack(Items.BOWL, 2), 1.0F),
                new ChanceResult(new ItemStack(Items.BOWL, 3), 0.35F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();
        List<ItemStack> secondaries = handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY);

        assertEquals(1, secondaries.size());
        assertEquals(Items.BOWL, secondaries.get(0).getItem());
        assertEquals(2, secondaries.get(0).getCount());
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.BOWL)));
    }

    @Test
    void emptyResultBeforeRandomPrimaryDoesNotClaimGuaranteedProduction() {
        CuttingBoardRecipe recipe = recipe(
                ChanceResult.EMPTY,
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 0.35F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertEquals(Items.MELON_SLICE,
                handler.getResultItem(recipe, RegistryAccess.EMPTY).getItem());
        assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.supportsDeterministicProjection(recipe));
        assertTrue(handler.requiresTargetedProduction(recipe, new ItemStack(Items.MELON_SLICE)));
    }

    @Test
    void emptyRandomEntryDoesNotMakeFixedRecipeRandom() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(ItemStack.EMPTY, 0.35F),
                new ChanceResult(new ItemStack(Items.MELON_SLICE, 4), 1.0F));

        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertTrue(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.hasRandomizedOutputs(recipe));
        assertTrue(handler.supportsDeterministicProjection(recipe));
        assertEquals(4, handler.getResultItem(recipe, RegistryAccess.EMPTY).getCount());
    }

    @Test
    void emptyRecipeHasNoGuaranteedPrimary() {
        CuttingBoardRecipe recipe = recipe(ChanceResult.EMPTY);
        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertTrue(handler.getResultItem(recipe, RegistryAccess.EMPTY).isEmpty());
        assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.supportsDeterministicProjection(recipe));
    }

    @Test
    void nativeResultWithoutChanceIsGuaranteed() {
        ChanceResult result = ChanceResult.deserialize(JsonParser.parseString(
                "{\"item\":\"minecraft:melon_slice\",\"count\":4}"));
        CuttingBoardRecipe recipe = recipe(result);
        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertEquals(1.0F, result.getChance());
        assertEquals(4, handler.getResultItem(recipe, RegistryAccess.EMPTY).getCount());
        assertTrue(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.hasRandomizedOutputs(recipe));
        assertTrue(handler.supportsDeterministicProjection(recipe));
    }

    @Test
    void explicitNativeChanceRemainsProbabilistic() {
        ChanceResult result = ChanceResult.deserialize(JsonParser.parseString(
                "{\"item\":\"minecraft:melon_slice\",\"count\":4,\"chance\":0.35}"));
        CuttingBoardRecipe recipe = recipe(result);
        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertEquals(0.35F, result.getChance());
        assertFalse(handler.hasDeterministicPrimaryOutput(recipe));
        assertTrue(handler.hasRandomizedOutputs(recipe));
        assertTrue(handler.requiresTargetedProduction(recipe,
                IntegrationResourceKey.item(new ItemStack(Items.MELON_SLICE))));
        assertFalse(handler.supportsDeterministicProjection(recipe));
    }

    @Test
    void probabilitiesAtOrAboveOneGuaranteeEveryDeclaredUnit() {
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE, 4), 1.25F));
        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertTrue(handler.hasDeterministicPrimaryOutput(recipe));
        assertFalse(handler.hasRandomizedOutputs(recipe));
        assertFalse(handler.requiresTargetedProduction(recipe, new ItemStack(Items.MELON_SLICE)));
    }

    @Test
    void resourceTargetPreservesByproductNbtWhenCheckingProbability() {
        ItemStack guaranteed = new ItemStack(Items.BOWL);
        guaranteed.getOrCreateTag().putString("quality", "normal");
        ItemStack random = new ItemStack(Items.BOWL);
        random.getOrCreateTag().putString("quality", "rare");
        CuttingBoardRecipe recipe = recipe(
                new ChanceResult(new ItemStack(Items.MELON_SLICE), 1.0F),
                new ChanceResult(guaranteed, 1.0F),
                new ChanceResult(random, 0.35F));
        CuttingBoardRecipeHandler handler = new CuttingBoardRecipeHandler();

        assertFalse(handler.requiresTargetedProduction(recipe,
                IntegrationResourceKey.item(guaranteed)));
        assertTrue(handler.requiresTargetedProduction(recipe,
                IntegrationResourceKey.item(random)));
        List<ItemStack> secondaries = handler.getSecondaryOutputs(recipe, RegistryAccess.EMPTY);
        assertEquals(1, secondaries.size());
        assertTrue(ItemStack.isSameItemSameTags(guaranteed, secondaries.get(0)));
    }
}
